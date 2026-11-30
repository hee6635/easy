package main

// 실시간: Supabase Realtime(Phoenix 방식 웹소켓)으로 서랍에 새로 들어온 항목을 바로 받는다.

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

type phxMsg struct {
	Topic   string          `json:"topic"`
	Event   string          `json:"event"`
	Payload json.RawMessage `json:"payload"`
	Ref     *string         `json:"ref"`
	JoinRef *string         `json:"join_ref,omitempty"`
}

type Realtime struct {
	conn   *websocket.Conn
	topic  string
	mu     sync.Mutex
	ref    int
	closed chan struct{}
}

func realtimeURL(base, key string) string {
	u := strings.Replace(strings.TrimRight(base, "/"), "https://", "wss://", 1)
	u = strings.Replace(u, "http://", "ws://", 1)
	return u + "/realtime/v1/websocket?apikey=" + url.QueryEscape(key) + "&vsn=1.0.0"
}

func (r *Realtime) send(topic, event string, payload any) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.ref++
	ref := strconv.Itoa(r.ref)
	p, _ := json.Marshal(payload)
	m := phxMsg{Topic: topic, Event: event, Payload: p, Ref: &ref}
	if event == "phx_join" {
		m.JoinRef = &ref
	}
	_ = r.conn.SetWriteDeadline(time.Now().Add(15 * time.Second))
	return r.conn.WriteJSON(m)
}

// Listen: 서랍의 INSERT를 듣는다. 새 항목마다 onItem, 연결이 끊기면 에러를 돌려준다.
// token()은 매번 최신 로그인 토큰을 준다(한 시간마다 바뀜).
func Listen(base, key, drawer string, token func() string, onItem func(Item), onReady func(), stop <-chan struct{}) error {
	conn, _, err := websocket.DefaultDialer.Dial(realtimeURL(base, key), nil)
	if err != nil {
		return fmt.Errorf("실시간 연결: %w", err)
	}
	r := &Realtime{conn: conn, topic: "realtime:drawer-" + drawer, closed: make(chan struct{})}
	defer conn.Close()

	join := map[string]any{
		"config": map[string]any{
			"broadcast": map[string]any{"self": false},
			"presence":  map[string]any{"key": ""},
			"postgres_changes": []map[string]any{
				{"event": "INSERT", "schema": "public", "table": "items", "filter": "drawer_id=eq." + drawer},
			},
		},
		"access_token": token(),
	}
	if err := r.send(r.topic, "phx_join", join); err != nil {
		return err
	}

	// 25초마다 살아 있다고 알리고, 토큰이 바뀌면 새 토큰을 보낸다
	go func() {
		t := time.NewTicker(25 * time.Second)
		defer t.Stop()
		last := token()
		for {
			select {
			case <-stop:
				_ = conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseNormalClosure, ""), time.Now().Add(time.Second))
				conn.Close()
				return
			case <-r.closed:
				return
			case <-t.C:
				if err := r.send("phoenix", "heartbeat", map[string]any{}); err != nil {
					conn.Close()
					return
				}
				if now := token(); now != last {
					last = now
					_ = r.send(r.topic, "access_token", map[string]any{"access_token": now})
				}
			}
		}
	}()
	defer close(r.closed)

	_ = conn.SetReadDeadline(time.Now().Add(70 * time.Second))
	conn.SetPongHandler(func(string) error { return conn.SetReadDeadline(time.Now().Add(70 * time.Second)) })
	for {
		var m phxMsg
		if err := conn.ReadJSON(&m); err != nil {
			select {
			case <-stop:
				return nil
			default:
			}
			return fmt.Errorf("실시간 끊김: %w", err)
		}
		_ = conn.SetReadDeadline(time.Now().Add(70 * time.Second))
		switch m.Event {
		case "phx_reply":
			if m.Topic != r.topic {
				continue
			}
			var rep struct {
				Status   string          `json:"status"`
				Response json.RawMessage `json:"response"`
			}
			_ = json.Unmarshal(m.Payload, &rep)
			if rep.Status != "ok" {
				return errors.New("실시간 참여 거절: " + truncate(string(rep.Response), 200))
			}
			if onReady != nil {
				onReady()
				onReady = nil
			}
		case "phx_error", "phx_close":
			if m.Topic == r.topic {
				return errors.New("실시간 채널 닫힘")
			}
		case "system":
			var s struct {
				Status  string `json:"status"`
				Message string `json:"message"`
			}
			_ = json.Unmarshal(m.Payload, &s)
			if s.Status == "error" {
				return errors.New("실시간 오류: " + s.Message)
			}
		case "postgres_changes":
			var p struct {
				Data struct {
					Type   string `json:"type"`
					Record Item   `json:"record"`
				} `json:"data"`
			}
			if err := json.Unmarshal(m.Payload, &p); err == nil && p.Data.Type == "INSERT" && p.Data.Record.ID != "" {
				onItem(p.Data.Record)
			}
		}
	}
}
