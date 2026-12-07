package sqsclient

import (
	"bytes"
	"context"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"waildscope/telemetry-ingestion/internal/awscred"
	"waildscope/telemetry-ingestion/internal/sigv4"
)

type Message struct {
	MessageID     string
	ReceiptHandle string
	Body          string
	ReceiveCount  string
}

type Client struct {
	queueURL    *url.URL
	region      string
	httpClient  *http.Client
	credentials *awscred.Provider
	now         func() time.Time
}

func New(queueURL, region string, httpClient *http.Client, credentials *awscred.Provider) (*Client, error) {
	parsed, err := url.Parse(queueURL)
	if err != nil {
		return nil, fmt.Errorf("parse queue URL: %w", err)
	}
	if parsed.Scheme != "https" && parsed.Scheme != "http" {
		return nil, errors.New("queue URL must use http or https")
	}
	if parsed.Host == "" || parsed.Path == "" {
		return nil, errors.New("queue URL must include host and queue path")
	}
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 30 * time.Second}
	}
	if credentials == nil {
		credentials = awscred.NewProvider(httpClient)
	}
	return &Client{queueURL: parsed, region: region, httpClient: httpClient, credentials: credentials, now: time.Now}, nil
}

func (c *Client) Receive(ctx context.Context, maxMessages int, waitTime, visibility time.Duration) ([]Message, error) {
	values := url.Values{
		"Action":              {"ReceiveMessage"},
		"Version":             {"2012-11-05"},
		"MaxNumberOfMessages": {strconv.Itoa(maxMessages)},
		"WaitTimeSeconds":     {strconv.Itoa(int(waitTime / time.Second))},
		"VisibilityTimeout":   {strconv.Itoa(int(visibility / time.Second))},
		"AttributeName.1":     {"ApproximateReceiveCount"},
	}
	responseBody, err := c.request(ctx, values)
	if err != nil {
		return nil, err
	}

	var response struct {
		Result struct {
			Messages []struct {
				MessageID     string `xml:"MessageId"`
				ReceiptHandle string `xml:"ReceiptHandle"`
				Body          string `xml:"Body"`
				Attributes    []struct {
					Name  string `xml:"Name"`
					Value string `xml:"Value"`
				} `xml:"Attribute"`
			} `xml:"Message"`
		} `xml:"ReceiveMessageResult"`
	}
	if err := xml.Unmarshal(responseBody, &response); err != nil {
		return nil, fmt.Errorf("decode ReceiveMessage response: %w", err)
	}

	messages := make([]Message, 0, len(response.Result.Messages))
	for _, source := range response.Result.Messages {
		message := Message{MessageID: source.MessageID, ReceiptHandle: source.ReceiptHandle, Body: source.Body}
		for _, attribute := range source.Attributes {
			if attribute.Name == "ApproximateReceiveCount" {
				message.ReceiveCount = attribute.Value
			}
		}
		messages = append(messages, message)
	}
	return messages, nil
}

func (c *Client) Delete(ctx context.Context, receiptHandle string) error {
	values := url.Values{
		"Action":        {"DeleteMessage"},
		"Version":       {"2012-11-05"},
		"ReceiptHandle": {receiptHandle},
	}
	_, err := c.request(ctx, values)
	return err
}

func (c *Client) request(ctx context.Context, values url.Values) ([]byte, error) {
	body := []byte(values.Encode())
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.queueURL.String(), bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")

	credentials, err := c.credentials.Get(ctx)
	if err != nil {
		return nil, err
	}
	sigv4.Sign(req, body, credentials, c.region, "sqs", c.now())

	response, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("SQS request: %w", err)
	}
	defer response.Body.Close()
	responseBody, readErr := io.ReadAll(io.LimitReader(response.Body, 2<<20))
	if readErr != nil {
		return nil, fmt.Errorf("read SQS response: %w", readErr)
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		return nil, parseError(response.StatusCode, responseBody)
	}
	return responseBody, nil
}

func parseError(status int, body []byte) error {
	var response struct {
		Error struct {
			Type    string `xml:"Type"`
			Code    string `xml:"Code"`
			Message string `xml:"Message"`
		} `xml:"Error"`
		RequestID string `xml:"RequestId"`
	}
	if err := xml.Unmarshal(body, &response); err == nil && response.Error.Code != "" {
		return fmt.Errorf("SQS HTTP %d %s: %s (request_id=%s)", status, response.Error.Code, response.Error.Message, response.RequestID)
	}
	compact := strings.TrimSpace(string(body))
	if len(compact) > 1024 {
		compact = compact[:1024] + "..."
	}
	return fmt.Errorf("SQS HTTP %d: %s", status, compact)
}
