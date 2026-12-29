package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/store/sqlstore"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	waLog "go.mau.fi/whatsmeow/util/log"
	"google.golang.org/protobuf/proto"
	_ "modernc.org/sqlite"
)

const (
	maxBodyBytes     = 131072
	webhookTimeout   = 5 * time.Second
	defaultBindAddr  = "0.0.0.0:18950"
	defaultCoreURL   = "http://kipina-core:8921"
	defaultStorePath = "/data/whatsapp.sqlite"
)

// SidecarConfig holds runtime bindings for the local WhatsApp gateway.
type SidecarConfig struct {
	BindAddr string
	CoreURL  string
	Secret   string
	DBPath   string
}

// GatewayStatus summarizes Linked-Device connectivity without exposing secrets.
type GatewayStatus struct {
	OK        bool   `json:"ok"`
	Connected bool   `json:"connected"`
	DeviceJID string `json:"deviceJid,omitempty"`
	QRPending bool   `json:"qrPending"`
}

// SendRequest represents an authenticated outbound message command from Kipinä Core.
type SendRequest struct {
	To        string `json:"to"`
	Text      string `json:"text"`
	ReplyToID string `json:"reply_to_id,omitempty"`
}

// InboundEvent is pushed HMAC-signed to Kipinä Core when a WhatsApp message arrives.
type InboundEvent struct {
	MessageID  string `json:"message_id"`
	ChatJID    string `json:"chat_jid"`
	SenderJID  string `json:"sender_jid"`
	SenderName string `json:"sender_name"`
	Text       string `json:"text"`
	Timestamp  string `json:"timestamp"`
}

// WhatsAppGateway abstracts live whatsmeow transport for deterministic unit testing.
type WhatsAppGateway interface {
	Status() GatewayStatus
	CurrentQR() string
	SendText(ctx context.Context, req SendRequest) (string, error)
	Close()
}

// SignPayload returns the canonical "sha256=<hex>" HMAC header value.
func SignPayload(secret string, payload []byte) string {
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write(payload)
	return "sha256=" + hex.EncodeToString(mac.Sum(nil))
}

func tokenValid(expected string, provided string) bool {
	if expected == "" {
		return true
	}
	a := []byte(strings.TrimSpace(provided))
	b := []byte(strings.TrimSpace(expected))
	if len(a) != len(b) {
		return false
	}
	return subtle.ConstantTimeCompare(a, b) == 1
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	body, err := json.Marshal(payload)
	if err != nil {
		http.Error(w, `{"error":"marshal_failed"}`, http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_, _ = w.Write(body)
}

// ForwardInbound delivers an HMAC-SHA256-signed inbound WhatsApp event to Kipinä Core.
func ForwardInbound(client *http.Client, cfg SidecarConfig, ev InboundEvent) error {
	raw, err := json.Marshal(ev)
	if err != nil {
		return err
	}
	endpoint := strings.TrimRight(cfg.CoreURL, "/") + "/api/bridge/whatsapp/inbound"
	req, err := http.NewRequest(http.MethodPost, endpoint, bytes.NewReader(raw))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	if cfg.Secret != "" {
		req.Header.Set("X-Kipina-WhatsApp-Signature", SignPayload(cfg.Secret, raw))
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("core inbound webhook returned HTTP %d", resp.StatusCode)
	}
	return nil
}

type apiHandler struct {
	gw     WhatsAppGateway
	secret string
}

func (h *apiHandler) handleStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "Method not allowed"})
		return
	}
	writeJSON(w, http.StatusOK, h.gw.Status())
}

func (h *apiHandler) handleQR(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "Method not allowed"})
		return
	}
	if !tokenValid(h.secret, r.Header.Get("X-WhatsApp-Token")) {
		writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "Unauthorized WhatsApp sidecar request"})
		return
	}
	qr := h.gw.CurrentQR()
	writeJSON(w, http.StatusOK, map[string]any{
		"qrPending": qr != "",
		"qr":        qr,
		"connected": h.gw.Status().Connected,
	})
}

func decodeSendRequest(r *http.Request) (SendRequest, error) {
	var reqBody SendRequest
	limited := io.LimitReader(r.Body, maxBodyBytes)
	if err := json.NewDecoder(limited).Decode(&reqBody); err != nil {
		return reqBody, errors.New("Invalid JSON payload")
	}
	reqBody.To = strings.TrimSpace(reqBody.To)
	reqBody.Text = strings.TrimSpace(reqBody.Text)
	if reqBody.To == "" || reqBody.Text == "" {
		return reqBody, errors.New("Both to and text are required")
	}
	return reqBody, nil
}

func (h *apiHandler) handleSend(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "Method not allowed"})
		return
	}
	if !tokenValid(h.secret, r.Header.Get("X-WhatsApp-Token")) {
		writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "Unauthorized WhatsApp sidecar request"})
		return
	}
	reqBody, err := decodeSendRequest(r)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}
	if !h.gw.Status().Connected {
		writeJSON(w, http.StatusServiceUnavailable, map[string]string{"error": "WhatsApp sidecar is not connected (QR pairing required)"})
		return
	}
	msgID, err := h.gw.SendText(r.Context(), reqBody)
	if err != nil {
		writeJSON(w, http.StatusServiceUnavailable, map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"messageId": msgID,
		"status":    "sent",
	})
}

// NewHTTPHandler constructs the loopback/internal REST API for the sidecar.
func NewHTTPHandler(gw WhatsAppGateway, secret string) http.Handler {
	h := &apiHandler{gw: gw, secret: secret}
	mux := http.NewServeMux()
	mux.HandleFunc("/health", h.handleStatus)
	mux.HandleFunc("/v1/status", h.handleStatus)
	mux.HandleFunc("/v1/qr", h.handleQR)
	mux.HandleFunc("/v1/messages/send", h.handleSend)
	return mux
}

type liveGateway struct {
	mu         sync.RWMutex
	client     *whatsmeow.Client
	cfg        SidecarConfig
	httpClient *http.Client
	currentQR  string
	connected  bool
}

func extractMessageText(msg *waE2E.Message) string {
	if msg == nil {
		return ""
	}
	if txt := strings.TrimSpace(msg.GetConversation()); txt != "" {
		return txt
	}
	if ext := msg.GetExtendedTextMessage(); ext != nil {
		return strings.TrimSpace(ext.GetText())
	}
	return ""
}

func newLiveGateway(ctx context.Context, cfg SidecarConfig) (*liveGateway, error) {
	if err := os.MkdirAll(filepath.Dir(cfg.DBPath), 0o700); err != nil {
		return nil, err
	}
	dsn := fmt.Sprintf("file:%s?_pragma=foreign_keys(1)&_pragma=busy_timeout(5000)", cfg.DBPath)
	container, err := sqlstore.New(ctx, "sqlite", dsn, waLog.Noop)
	if err != nil {
		return nil, err
	}
	deviceStore, err := container.GetFirstDevice(ctx)
	if err != nil {
		return nil, err
	}
	client := whatsmeow.NewClient(deviceStore, waLog.Noop)
	gw := &liveGateway{
		client:     client,
		cfg:        cfg,
		httpClient: &http.Client{Timeout: webhookTimeout},
	}
	client.AddEventHandler(gw.onEvent)
	if err := gw.start(ctx); err != nil {
		return nil, err
	}
	return gw, nil
}

func (g *liveGateway) start(ctx context.Context) error {
	if g.client.Store.ID == nil {
		qrChan, err := g.client.GetQRChannel(ctx)
		if err != nil {
			return err
		}
		if err := g.client.Connect(); err != nil {
			return err
		}
		go g.watchQR(qrChan)
		return nil
	}
	return g.client.Connect()
}

func (g *liveGateway) watchQR(qrChan <-chan whatsmeow.QRChannelItem) {
	for item := range qrChan {
		g.mu.Lock()
		switch item.Event {
		case "code":
			g.currentQR = item.Code
			log.Printf("whatsapp-sidecar: QR pairing code updated (fetch authenticated GET /v1/qr to pair)")
		case "success":
			g.currentQR = ""
			g.connected = true
			log.Printf("whatsapp-sidecar: Linked Device paired successfully")
		default:
			g.currentQR = ""
		}
		g.mu.Unlock()
	}
}

func (g *liveGateway) handleIncomingMessage(ev *events.Message) {
	if ev.Info.IsFromMe {
		return
	}
	text := extractMessageText(ev.Message)
	if text == "" {
		return
	}
	in := InboundEvent{
		MessageID:  ev.Info.ID,
		ChatJID:    ev.Info.Chat.ToNonAD().String(),
		SenderJID:  ev.Info.Sender.ToNonAD().String(),
		SenderName: strings.TrimSpace(ev.Info.PushName),
		Text:       text,
		Timestamp:  ev.Info.Timestamp.UTC().Format(time.RFC3339),
	}
	go func() {
		if err := ForwardInbound(g.httpClient, g.cfg, in); err != nil {
			log.Printf("whatsapp-sidecar: inbound forward error: %v", err)
		}
	}()
}

func (g *liveGateway) onEvent(raw any) {
	switch ev := raw.(type) {
	case *events.Connected:
		g.mu.Lock()
		g.connected = true
		g.currentQR = ""
		g.mu.Unlock()
	case *events.Disconnected, *events.LoggedOut:
		g.mu.Lock()
		g.connected = false
		g.mu.Unlock()
	case *events.Message:
		g.handleIncomingMessage(ev)
	}
}

func (g *liveGateway) Status() GatewayStatus {
	g.mu.RLock()
	defer g.mu.RUnlock()
	conn := g.connected && g.client.IsConnected() && g.client.Store.ID != nil
	jid := ""
	if g.client.Store.ID != nil {
		jid = g.client.Store.ID.String()
	}
	return GatewayStatus{
		OK:        true,
		Connected: conn,
		DeviceJID: jid,
		QRPending: g.currentQR != "",
	}
}

func (g *liveGateway) CurrentQR() string {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.currentQR
}

func (g *liveGateway) SendText(ctx context.Context, req SendRequest) (string, error) {
	jid, err := types.ParseJID(req.To)
	if err != nil {
		return "", errors.New("invalid WhatsApp JID")
	}
	resp, err := g.client.SendMessage(ctx, jid, &waE2E.Message{
		Conversation: proto.String(req.Text),
	})
	if err != nil {
		return "", err
	}
	return resp.ID, nil
}

func (g *liveGateway) Close() {
	g.client.Disconnect()
}

func envOr(key string, fallback string) string {
	if val := strings.TrimSpace(os.Getenv(key)); val != "" {
		return val
	}
	return fallback
}

func loadConfig() SidecarConfig {
	return SidecarConfig{
		BindAddr: envOr("WHATSAPP_BIND", defaultBindAddr),
		CoreURL:  envOr("KIPINA_CORE_URL", defaultCoreURL),
		Secret:   strings.TrimSpace(os.Getenv("KIPINA_WHATSAPP_BRIDGE_SECRET")),
		DBPath:   envOr("WHATSAPP_DB_PATH", defaultStorePath),
	}
}

func main() {
	cfg := loadConfig()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	gw, err := newLiveGateway(ctx, cfg)
	if err != nil {
		log.Fatalf("whatsapp-sidecar init failed: %v", err)
	}
	defer gw.Close()

	srv := &http.Server{
		Addr:              cfg.BindAddr,
		Handler:           NewHTTPHandler(gw, cfg.Secret),
		ReadHeaderTimeout: 5 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutCtx)
	}()

	log.Printf("whatsapp-sidecar listening on %s (core=%s)", cfg.BindAddr, cfg.CoreURL)
	if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatalf("whatsapp-sidecar server failed: %v", err)
	}
}
