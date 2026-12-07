package uuidx

import (
	"crypto/sha1" // UUID v5 is defined with SHA-1.
	"encoding/hex"
	"errors"
	"fmt"
	"strings"
)

type UUID [16]byte

var Nil UUID

func MustParse(value string) UUID {
	id, err := Parse(value)
	if err != nil {
		panic(err)
	}
	return id
}

func Parse(value string) (UUID, error) {
	var id UUID
	compact := strings.ReplaceAll(strings.TrimSpace(value), "-", "")
	if len(compact) != 32 {
		return id, errors.New("UUID must contain 32 hexadecimal digits")
	}
	decoded, err := hex.DecodeString(compact)
	if err != nil {
		return id, fmt.Errorf("decode UUID: %w", err)
	}
	copy(id[:], decoded)
	return id, nil
}

func NewV5(namespace UUID, name string) UUID {
	digest := sha1.New() //nolint:gosec // SHA-1 is mandated by RFC 9562 UUIDv5, not used for security.
	_, _ = digest.Write(namespace[:])
	_, _ = digest.Write([]byte(name))
	sum := digest.Sum(nil)
	var id UUID
	copy(id[:], sum[:16])
	id[6] = (id[6] & 0x0f) | 0x50
	id[8] = (id[8] & 0x3f) | 0x80
	return id
}

func (u UUID) IsNil() bool { return u == Nil }

func (u UUID) String() string {
	return fmt.Sprintf("%08x-%04x-%04x-%04x-%012x",
		u[0:4], u[4:6], u[6:8], u[8:10], u[10:16])
}
