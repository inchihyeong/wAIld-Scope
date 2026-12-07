package uuidx

import "testing"

func TestParseStringRoundTrip(t *testing.T) {
	value := "7d9a4248-c00e-4c19-ab43-1966129b7f1b"
	id, err := Parse(value)
	if err != nil {
		t.Fatal(err)
	}
	if got := id.String(); got != value {
		t.Fatalf("String()=%q want %q", got, value)
	}
}

func TestUUIDV5MatchesPythonImplementation(t *testing.T) {
	namespace := MustParse("7d9a4248-c00e-4c19-ab43-1966129b7f1b")
	got := NewV5(namespace, "JIRI-CAM-01:0:2026-07-31T12:57:00+09:00").String()
	const want = "f5678942-ea0e-5002-b445-d1ed476c462a"
	if got != want {
		t.Fatalf("NewV5()=%s want %s", got, want)
	}
}
