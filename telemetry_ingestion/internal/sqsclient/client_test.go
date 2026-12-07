package sqsclient

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"waildscope/telemetry-ingestion/internal/awscred"
)

func TestReceiveAndDeleteQueryProtocol(t *testing.T) {
	t.Setenv("AWS_ACCESS_KEY_ID", "AKIDEXAMPLE")
	t.Setenv("AWS_SECRET_ACCESS_KEY", "secret")
	t.Setenv("AWS_SESSION_TOKEN", "token")

	actions := []string{}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/123456789012/telemetry-queue" {
			t.Errorf("path=%s", r.URL.Path)
		}
		body, _ := io.ReadAll(r.Body)
		values, _ := url.ParseQuery(string(body))
		actions = append(actions, values.Get("Action"))
		if !strings.HasPrefix(r.Header.Get("Authorization"), "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/") {
			t.Errorf("missing signature: %s", r.Header.Get("Authorization"))
		}
		if r.Header.Get("X-Amz-Security-Token") != "token" {
			t.Errorf("missing session token")
		}
		w.Header().Set("Content-Type", "text/xml")
		if values.Get("Action") == "ReceiveMessage" {
			_, _ = io.WriteString(w, `<ReceiveMessageResponse><ReceiveMessageResult><Message><MessageId>m-1</MessageId><ReceiptHandle>rh-1</ReceiptHandle><Body>{"deviceId":"D"}</Body><Attribute><Name>ApproximateReceiveCount</Name><Value>2</Value></Attribute></Message></ReceiveMessageResult></ReceiveMessageResponse>`)
			return
		}
		_, _ = io.WriteString(w, `<DeleteMessageResponse/>`)
	}))
	defer server.Close()

	provider := awscred.NewProvider(server.Client())
	client, err := New(server.URL+"/123456789012/telemetry-queue", "ap-northeast-2", server.Client(), provider)
	if err != nil {
		t.Fatal(err)
	}
	messages, err := client.Receive(context.Background(), 10, 0, 60*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	if len(messages) != 1 || messages[0].ReceiveCount != "2" || messages[0].Body != `{"deviceId":"D"}` {
		t.Fatalf("messages=%+v", messages)
	}
	if err := client.Delete(context.Background(), messages[0].ReceiptHandle); err != nil {
		t.Fatal(err)
	}
	if strings.Join(actions, ",") != "ReceiveMessage,DeleteMessage" {
		t.Fatalf("actions=%v", actions)
	}
}
