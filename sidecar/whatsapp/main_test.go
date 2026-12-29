package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

type stubGateway struct {
	status GatewayStatus
	qr     string
	sent   []SendRequest
	err    error
}

func (s *stubGateway) Status() GatewayStatus { return s.status }
func (s *stubGateway) CurrentQR() string     { return s.qr }
func (s *stubGateway) Close()                {}
func (s *stubGateway) SendText(_ context.Context, req SendRequest) (string, error) {
	if s.err != nil {
		return "", s.err
	}
	s.sent = append(s.sent, req)
	return "wa-test-1", nil
}

func TestSidecarAuthStatusAndSend(t *testing.T) {
	gw := &stubGateway{
		status: GatewayStatus{OK: true, Connected: true, DeviceJID: "358401234567:1@s.whatsapp.net"},
		qr:     "",
	}
	handler := NewHTTPHandler(gw, "top-secret")

	// Status returns 200 without leaking secret.
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/status", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", rec.Code)
	}
	if bytes.Contains(rec.Body.Bytes(), []byte("top-secret")) {
		t.Fatalf("status leaked bridge secret")
	}

	// Unauthorized send returns 401.
	rec = httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/v1/messages/send", bytes.NewBufferString(`{"to":"1@s.whatsapp.net","text":"hi"}`))
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 for unauth send, got %d", rec.Code)
	}

	// Authorized send succeeds.
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPost, "/v1/messages/send", bytes.NewBufferString(`{"to":"1@s.whatsapp.net","text":"hello"}`))
	req.Header.Set("X-WhatsApp-Token", "top-secret")
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK || len(gw.sent) != 1 {
		t.Fatalf("expected 200 and 1 sent msg, got %d (sent=%d)", rec.Code, len(gw.sent))
	}

	// Disconnected gateway fails closed with 503.
	gw.status.Connected = false
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPost, "/v1/messages/send", bytes.NewBufferString(`{"to":"1@s.whatsapp.net","text":"hello"}`))
	req.Header.Set("X-WhatsApp-Token", "top-secret")
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("expected 503 when disconnected, got %d", rec.Code)
	}

	// Gateway send error returns 503.
	gw.status.Connected = true
	gw.err = errors.New("network failure")
	rec = httptest.NewRecorder()
	req = httptest.NewRequest(http.MethodPost, "/v1/messages/send", bytes.NewBufferString(`{"to":"1@s.whatsapp.net","text":"hello"}`))
	req.Header.Set("X-WhatsApp-Token", "top-secret")
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("expected 503 on send error, got %d", rec.Code)
	}
}

func TestForwardInboundSignsHMAC(t *testing.T) {
	secret := "hmac-key"
	var gotSig string
	var gotBody []byte
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotSig = r.Header.Get("X-Kipina-WhatsApp-Signature")
		gotBody, _ = io.ReadAll(r.Body)
		w.WriteHeader(http.StatusOK)
	}))
	defer ts.Close()

	ev := InboundEvent{
		MessageID:  "m-1",
		ChatJID:    "358401111111@s.whatsapp.net",
		SenderName: "Alex",
		Text:       "Sauna at 5?",
	}
	if err := ForwardInbound(ts.Client(), SidecarConfig{CoreURL: ts.URL, Secret: secret}, ev); err != nil {
		t.Fatalf("ForwardInbound failed: %v", err)
	}
	wantSig := SignPayload(secret, gotBody)
	if gotSig != wantSig {
		t.Fatalf("signature mismatch: got %q want %q", gotSig, wantSig)
	}
	var decoded InboundEvent
	if err := json.Unmarshal(gotBody, &decoded); err != nil || decoded.ChatJID != ev.ChatJID {
		t.Fatalf("unexpected forwarded body: %s", string(gotBody))
	}
}
