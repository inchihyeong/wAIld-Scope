package awscred

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

type Credentials struct {
	AccessKeyID     string
	SecretAccessKey string
	SessionToken    string
	Expiration      time.Time
}

func (c Credentials) Valid() bool {
	return c.AccessKeyID != "" && c.SecretAccessKey != ""
}

func (c Credentials) ExpiringSoon(now time.Time) bool {
	return !c.Expiration.IsZero() && now.Add(5*time.Minute).After(c.Expiration)
}

type Provider struct {
	client *http.Client
	mu     sync.Mutex
	cached Credentials
}

func NewProvider(client *http.Client) *Provider {
	if client == nil {
		client = &http.Client{Timeout: 3 * time.Second}
	}
	return &Provider{client: client}
}

func (p *Provider) Get(ctx context.Context) (Credentials, error) {
	p.mu.Lock()
	defer p.mu.Unlock()

	now := time.Now()
	if p.cached.Valid() && !p.cached.ExpiringSoon(now) {
		return p.cached, nil
	}

	providers := []func(context.Context) (Credentials, error){
		p.fromEnvironment,
		p.fromECS,
		p.fromSharedCredentials,
	}
	var errs []error
	for _, load := range providers {
		creds, err := load(ctx)
		if err == nil && creds.Valid() {
			p.cached = creds
			return creds, nil
		}
		if err != nil {
			errs = append(errs, err)
		}
	}
	return Credentials{}, fmt.Errorf("no AWS credentials available: %w", errors.Join(errs...))
}

func (p *Provider) fromEnvironment(context.Context) (Credentials, error) {
	accessKey := strings.TrimSpace(os.Getenv("AWS_ACCESS_KEY_ID"))
	secretKey := strings.TrimSpace(os.Getenv("AWS_SECRET_ACCESS_KEY"))
	if accessKey == "" && secretKey == "" {
		return Credentials{}, errors.New("environment credentials not configured")
	}
	if accessKey == "" || secretKey == "" {
		return Credentials{}, errors.New("both AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY are required")
	}
	return Credentials{
		AccessKeyID:     accessKey,
		SecretAccessKey: secretKey,
		SessionToken:    strings.TrimSpace(os.Getenv("AWS_SESSION_TOKEN")),
	}, nil
}

func (p *Provider) fromECS(ctx context.Context) (Credentials, error) {
	relative := strings.TrimSpace(os.Getenv("AWS_CONTAINER_CREDENTIALS_RELATIVE_URI"))
	full := strings.TrimSpace(os.Getenv("AWS_CONTAINER_CREDENTIALS_FULL_URI"))
	var endpoint string
	switch {
	case relative != "":
		if !strings.HasPrefix(relative, "/") {
			return Credentials{}, errors.New("AWS_CONTAINER_CREDENTIALS_RELATIVE_URI must begin with /")
		}
		endpoint = "http://169.254.170.2" + relative
	case full != "":
		parsed, err := url.Parse(full)
		if err != nil {
			return Credentials{}, fmt.Errorf("parse AWS_CONTAINER_CREDENTIALS_FULL_URI: %w", err)
		}
		if !safeCredentialHost(parsed.Hostname()) {
			return Credentials{}, fmt.Errorf("unsafe ECS credential host %q", parsed.Hostname())
		}
		endpoint = parsed.String()
	default:
		return Credentials{}, errors.New("ECS task credentials not configured")
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return Credentials{}, err
	}
	token := strings.TrimSpace(os.Getenv("AWS_CONTAINER_AUTHORIZATION_TOKEN"))
	if token == "" {
		if tokenFile := strings.TrimSpace(os.Getenv("AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE")); tokenFile != "" {
			value, err := os.ReadFile(tokenFile)
			if err != nil {
				return Credentials{}, fmt.Errorf("read ECS credential authorization token: %w", err)
			}
			token = strings.TrimSpace(string(value))
		}
	}
	if token != "" {
		req.Header.Set("Authorization", token)
	}

	response, err := p.client.Do(req)
	if err != nil {
		return Credentials{}, fmt.Errorf("fetch ECS task credentials: %w", err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return Credentials{}, fmt.Errorf("fetch ECS task credentials: HTTP %d", response.StatusCode)
	}

	var payload struct {
		AccessKeyID     string `json:"AccessKeyId"`
		SecretAccessKey string `json:"SecretAccessKey"`
		Token           string `json:"Token"`
		Expiration      string `json:"Expiration"`
	}
	if err := json.NewDecoder(response.Body).Decode(&payload); err != nil {
		return Credentials{}, fmt.Errorf("decode ECS task credentials: %w", err)
	}
	expiration, err := time.Parse(time.RFC3339, payload.Expiration)
	if err != nil {
		return Credentials{}, fmt.Errorf("parse ECS task credential expiration: %w", err)
	}
	creds := Credentials{
		AccessKeyID:     payload.AccessKeyID,
		SecretAccessKey: payload.SecretAccessKey,
		SessionToken:    payload.Token,
		Expiration:      expiration,
	}
	if !creds.Valid() {
		return Credentials{}, errors.New("ECS credential response omitted access key or secret key")
	}
	return creds, nil
}

func (p *Provider) fromSharedCredentials(context.Context) (Credentials, error) {
	path := strings.TrimSpace(os.Getenv("AWS_SHARED_CREDENTIALS_FILE"))
	if path == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			return Credentials{}, fmt.Errorf("resolve home directory: %w", err)
		}
		path = filepath.Join(home, ".aws", "credentials")
	}
	profile := strings.TrimSpace(os.Getenv("AWS_PROFILE"))
	if profile == "" {
		profile = "default"
	}

	file, err := os.Open(path)
	if err != nil {
		return Credentials{}, fmt.Errorf("open shared credentials file: %w", err)
	}
	defer file.Close()

	current := ""
	values := map[string]string{}
	scanner := bufio.NewScanner(file)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, ";") {
			continue
		}
		if strings.HasPrefix(line, "[") && strings.HasSuffix(line, "]") {
			current = strings.TrimSpace(strings.TrimSuffix(strings.TrimPrefix(line, "["), "]"))
			continue
		}
		if current != profile {
			continue
		}
		key, value, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		values[strings.TrimSpace(key)] = strings.TrimSpace(value)
	}
	if err := scanner.Err(); err != nil {
		return Credentials{}, fmt.Errorf("read shared credentials file: %w", err)
	}

	creds := Credentials{
		AccessKeyID:     values["aws_access_key_id"],
		SecretAccessKey: values["aws_secret_access_key"],
		SessionToken:    values["aws_session_token"],
	}
	if !creds.Valid() {
		return Credentials{}, fmt.Errorf("profile %q not found or incomplete in %s", profile, path)
	}
	return creds, nil
}

func safeCredentialHost(host string) bool {
	if host == "localhost" {
		return true
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return false
	}
	return ip.IsLoopback() || ip.String() == "169.254.170.2"
}
