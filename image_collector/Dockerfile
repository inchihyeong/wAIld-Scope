FROM golang:1.26.5-alpine AS build

RUN apk add --no-cache ca-certificates
WORKDIR /src

COPY go.mod ./
RUN go mod download

COPY . .
RUN go mod tidy && CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/collector ./cmd/server

FROM scratch

COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /out/collector /collector

USER 65532:65532
EXPOSE 8080
ENTRYPOINT ["/collector"]
