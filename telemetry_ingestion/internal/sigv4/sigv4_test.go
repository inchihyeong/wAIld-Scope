package sigv4

import (
	"bytes"
	"net/http"
	"testing"
	"time"

	"waildscope/telemetry-ingestion/internal/awscred"
)

func TestSignKnownSQSRequest(t *testing.T) {
	body := []byte("Action=ReceiveMessage&AttributeName.1=ApproximateReceiveCount&MaxNumberOfMessages=10&Version=2012-11-05&VisibilityTimeout=60&WaitTimeSeconds=20")
	req, err := http.NewRequest(http.MethodPost, "https://sqs.ap-northeast-2.amazonaws.com/354551173765/telemetry-queue", bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
	now := time.Date(2026, 8, 5, 7, 0, 0, 0, time.UTC)
	Sign(req, body, awscred.Credentials{AccessKeyID: "AKIDEXAMPLE", SecretAccessKey: "secret", SessionToken: "token"}, "ap-northeast-2", "sqs", now)
	const want = "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20260805/ap-northeast-2/sqs/aws4_request, SignedHeaders=content-type;host;x-amz-date;x-amz-security-token, Signature=3e3583bb6f387fed8a1423a73054303cde198f10c3c4017f3a859fa880952f71"
	if got := req.Header.Get("Authorization"); got != want {
		t.Fatalf("authorization=\n%s\nwant=\n%s", got, want)
	}
}
