package main

// Supabase 연결: 익명 로그인 · 서랍 들어가기 · 글/파일 넣고 빼기 · 실시간(새 항목 알림).
// 웹앱(js/app.js)과 같은 표 · 같은 규칙을 쓴다. 윈도우 전용 코드가 없어서 리눅스에서도 시험할 수 있다.

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const (
	bucket   = "files"
	chunk    = 40 << 20  // Supabase 무료 플랜은 객체 하나 50MB까지라 40MB 조각으로 나눈다
	maxFile  = 200 << 20 // 파일 하나 최대
	limitAll = 900 << 20 // 넘으면 오래된 파일부터 지움
)

type Session struct {
	Access  string    `json:"access_token"`
	Refresh string    `json:"refresh_token"`
	Expires time.Time `json:"expires_at_time"`
}

type Client struct {
	URL, Key string
	http     *http.Client
	mu       sync.Mutex
	sess     Session
	onSess   func(Session) // 새 토큰을 받으면 저장
}

func NewClient(baseURL, key string, sess Session, onSess func(Session)) *Client {
	return &Client{URL: strings.TrimRight(baseURL, "/"), Key: key, http: &http.Client{Timeout: 120 * time.Second}, sess: sess, onSess: onSess}
}

type apiError struct {
	Status int
	Body   string
}

func (e *apiError) Error() string { return fmt.Sprintf("HTTP %d: %s", e.Status, truncate(e.Body, 200)) }

func truncate(s string, n int) string {
	if len(s) > n {
		return s[:n] + "…"
	}
	return s
}

// do: 요청 하나. auth=true 이면 로그인 토큰을 붙인다.
func (c *Client) do(method, path string, body io.Reader, headers map[string]string, auth bool) ([]byte, error) {
	req, err := http.NewRequest(method, c.URL+path, body)
	if err != nil {
		return nil, err
	}
	req.Header.Set("apikey", c.Key)
	if auth {
		req.Header.Set("Authorization", "Bearer "+c.token())
	} else {
		req.Header.Set("Authorization", "Bearer "+c.Key)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	res, err := c.http.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	b, err := io.ReadAll(res.Body)
	if err != nil {
		return nil, err
	}
	if res.StatusCode >= 300 {
		return nil, &apiError{res.StatusCode, string(b)}
	}
	return b, nil
}

func (c *Client) doJSON(method, path string, in any, out any, headers map[string]string) error {
	var body io.Reader
	if in != nil {
		b, _ := json.Marshal(in)
		body = bytes.NewReader(b)
	}
	h := map[string]string{"Content-Type": "application/json"}
	for k, v := range headers {
		h[k] = v
	}
	b, err := c.do(method, path, body, h, true)
	if err != nil {
		return err
	}
	if out != nil && len(b) > 0 {
		return json.Unmarshal(b, out)
	}
	return nil
}

func (c *Client) token() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.sess.Access
}

func (c *Client) Session() Session {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.sess
}

type authResp struct {
	Access    string `json:"access_token"`
	Refresh   string `json:"refresh_token"`
	ExpiresIn int    `json:"expires_in"`
}

func (c *Client) setSession(a authResp) {
	s := Session{Access: a.Access, Refresh: a.Refresh, Expires: time.Now().Add(time.Duration(a.ExpiresIn) * time.Second)}
	c.mu.Lock()
	c.sess = s
	c.mu.Unlock()
	if c.onSess != nil {
		c.onSess(s)
	}
}

// EnsureSession: 저장된 토큰을 새로 고치고, 없거나 안 되면 익명으로 새로 로그인한다.
func (c *Client) EnsureSession() error {
	s := c.Session()
	if s.Refresh != "" {
		if err := c.RefreshSession(); err == nil {
			return nil
		}
	}
	var a authResp
	b, _ := json.Marshal(map[string]any{"data": map[string]any{}})
	raw, err := c.do("POST", "/auth/v1/signup", bytes.NewReader(b), map[string]string{"Content-Type": "application/json"}, false)
	if err != nil {
		return fmt.Errorf("익명 로그인: %w", err)
	}
	if err := json.Unmarshal(raw, &a); err != nil || a.Access == "" {
		return errors.New("익명 로그인 응답을 읽지 못했어요")
	}
	c.setSession(a)
	return nil
}

func (c *Client) RefreshSession() error {
	s := c.Session()
	b, _ := json.Marshal(map[string]string{"refresh_token": s.Refresh})
	raw, err := c.do("POST", "/auth/v1/token?grant_type=refresh_token", bytes.NewReader(b), map[string]string{"Content-Type": "application/json"}, false)
	if err != nil {
		return err
	}
	var a authResp
	if err := json.Unmarshal(raw, &a); err != nil || a.Access == "" {
		return errors.New("토큰을 새로 받지 못했어요")
	}
	c.setSession(a)
	return nil
}

// JoinDrawer: 연결 코드로 서랍에 들어가고 서랍 번호를 돌려준다. (켤 때마다 불러도 된다)
func (c *Client) JoinDrawer(code string) (string, error) {
	var id string
	err := c.doJSON("POST", "/rest/v1/rpc/join_drawer", map[string]string{"code": code}, &id, nil)
	return id, err
}

type Item struct {
	ID        string `json:"id"`
	DrawerID  string `json:"drawer_id"`
	Kind      string `json:"kind"`
	Text      string `json:"text"`
	Name      string `json:"name"`
	Size      int64  `json:"size"`
	Mime      string `json:"mime"`
	Path      string `json:"path"`
	Parts     int    `json:"parts"`
	Device    string `json:"device"`
	CreatedAt string `json:"created_at"`
}

func (it Item) PartPaths() []string {
	if it.Parts > 1 {
		out := make([]string, it.Parts)
		for i := range out {
			out[i] = fmt.Sprintf("%s.p%d", it.Path, i)
		}
		return out
	}
	return []string{it.Path}
}

func (c *Client) InsertItem(it map[string]any) (Item, error) {
	var out []Item
	err := c.doJSON("POST", "/rest/v1/items", it, &out, map[string]string{"Prefer": "return=representation"})
	if err != nil {
		return Item{}, err
	}
	if len(out) == 0 {
		return Item{}, errors.New("넣은 항목을 돌려받지 못했어요")
	}
	return out[0], nil
}

func (c *Client) ItemsSince(drawer, since string) ([]Item, error) {
	var out []Item
	q := url.Values{}
	q.Set("select", "*")
	q.Set("drawer_id", "eq."+drawer)
	q.Set("created_at", "gt."+since)
	q.Set("order", "created_at.asc")
	err := c.doJSON("GET", "/rest/v1/items?"+q.Encode(), nil, &out, nil)
	return out, err
}

func storagePath(p string) string {
	segs := strings.Split(p, "/")
	for i, s := range segs {
		segs[i] = url.PathEscape(s)
	}
	return strings.Join(segs, "/")
}

func (c *Client) Download(path string) ([]byte, error) {
	return c.do("GET", "/storage/v1/object/authenticated/"+bucket+"/"+storagePath(path), nil, nil, true)
}

func (c *Client) Upload(path string, data []byte, mime string) error {
	_, err := c.do("POST", "/storage/v1/object/"+bucket+"/"+storagePath(path), bytes.NewReader(data), map[string]string{"Content-Type": mime, "x-upsert": "false"}, true)
	return err
}

func (c *Client) RemoveFiles(paths []string) error {
	return c.doJSON("DELETE", "/storage/v1/object/"+bucket, map[string]any{"prefixes": paths}, nil, nil)
}

func (c *Client) DeleteItem(id string) error {
	return c.doJSON("DELETE", "/rest/v1/items?id=eq."+url.QueryEscape(id), nil, nil, nil)
}

// MakeRoom: 새 파일이 들어갈 자리가 없으면 가장 오래된 파일부터 지운다. 지운 개수를 돌려준다.
func (c *Client) MakeRoom(drawer string, need int64) (int, error) {
	var files []Item
	q := url.Values{}
	q.Set("select", "id,path,parts,size")
	q.Set("drawer_id", "eq."+drawer)
	q.Set("kind", "eq.file")
	q.Set("order", "created_at.asc")
	if err := c.doJSON("GET", "/rest/v1/items?"+q.Encode(), nil, &files, nil); err != nil {
		return 0, err
	}
	var total int64
	for _, f := range files {
		total += f.Size
	}
	removed := 0
	for _, f := range files {
		if total+need <= limitAll {
			break
		}
		_ = c.RemoveFiles(f.PartPaths())
		if err := c.DeleteItem(f.ID); err != nil {
			return removed, err
		}
		total -= f.Size
		removed++
	}
	return removed, nil
}
