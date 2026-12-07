package storage

import (
	"context"
	"errors"
	"fmt"
	"io"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/service/s3"
	smithyhttp "github.com/aws/smithy-go/transport/http"
)

var (
	ErrAlreadyExists = errors.New("object already exists")
	ErrWriteConflict = errors.New("conditional write conflict")
)

type PutImageInput struct {
	Bucket        string
	Key           string
	Body          io.Reader
	ContentLength int64
	ContentType   string
	Metadata      map[string]string
}

type PutImageOutput struct {
	ETag string
}

type S3Store struct {
	client *s3.Client
}

func NewS3Store(client *s3.Client) *S3Store {
	return &S3Store{client: client}
}

func (s *S3Store) PutImage(ctx context.Context, input PutImageInput) (PutImageOutput, error) {
	result, err := s.client.PutObject(ctx, &s3.PutObjectInput{
		Bucket:        aws.String(input.Bucket),
		Key:           aws.String(input.Key),
		Body:          input.Body,
		ContentLength: aws.Int64(input.ContentLength),
		ContentType:   aws.String(input.ContentType),
		Metadata:      input.Metadata,
		IfNoneMatch:   aws.String("*"),
	})
	if err != nil {
		var responseErr *smithyhttp.ResponseError
		if errors.As(err, &responseErr) {
			switch responseErr.HTTPStatusCode() {
			case 412:
				return PutImageOutput{}, ErrAlreadyExists
			case 409:
				return PutImageOutput{}, ErrWriteConflict
			}
		}
		return PutImageOutput{}, fmt.Errorf("put S3 object: %w", err)
	}

	return PutImageOutput{ETag: aws.ToString(result.ETag)}, nil
}
