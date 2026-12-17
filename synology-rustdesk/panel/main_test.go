package main

import (
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
)

// decodeLikeApp mirrors the RustDesk mobile app: drop "config=", reverse, base64url-decode, JSON.
func decodeLikeApp(t *testing.T, s string) map[string]string {
	t.Helper()
	if !strings.HasPrefix(s, "config=") {
		t.Fatalf("missing prefix: %q", s)
	}
	r := []rune(strings.TrimPrefix(s, "config="))
	for i, k := 0, len(r)-1; i < k; i, k = i+1, k-1 {
		r[i], r[k] = r[k], r[i]
	}
	b, err := base64.URLEncoding.DecodeString(string(r))
	if err != nil {
		t.Fatalf("base64: %v", err)
	}
	var m map[string]string
	if err := json.Unmarshal(b, &m); err != nil {
		t.Fatalf("json: %v", err)
	}
	return m
}

func TestConfigStringRoundTrip(t *testing.T) {
	for _, host := range []string{"family.synology.me", "a.b", "x.synology.me"} {
		key := "rbOyrhAbc+def123=" // includes characters that differ between base64 alphabets
		m := decodeLikeApp(t, configString(host, key))
		if m["host"] != host || m["key"] != key || m["relay"] != "" || m["api"] != "" {
			t.Errorf("%s: got %v", host, m)
		}
	}
}

// parseLikeWindows mirrors get_custom_server_from_string in RustDesk's custom_server.rs:
// from "host=" on, split on commas; names are matched case-blind, values keep their case.
func parseLikeWindows(name string) (host, key string) {
	name = strings.TrimSuffix(name, ".exe")
	i := strings.Index(strings.ToLower(name), "host=")
	for _, p := range strings.Split(name[i:], ",") {
		l := strings.ToLower(p)
		if strings.HasPrefix(l, "host=") {
			host = p[5:]
		}
		if strings.HasPrefix(l, "key=") {
			key = p[4:]
		}
	}
	return
}

func TestWindowsFileName(t *testing.T) {
	n := windowsFileName("family.synology.me", "AbCd1234=")
	for _, name := range []string{n, strings.TrimSuffix(n, ".exe") + " (1).exe"} {
		h, k := parseLikeWindows(name)
		if h != "family.synology.me" || k != "AbCd1234=" {
			t.Errorf("%q -> host %q key %q", name, h, k)
		}
	}
}

func TestHostnameValidation(t *testing.T) {
	good := []string{"family.synology.me", "a-b.example.com", "nas.local"}
	bad := []string{"", "evil;rm", "has space.com", "-bad.com", "x/y"}
	for _, h := range good {
		if !hostnameRE.MatchString(h) {
			t.Errorf("rejected %q", h)
		}
	}
	for _, h := range bad {
		if hostnameRE.MatchString(h) {
			t.Errorf("accepted %q", h)
		}
	}
}
