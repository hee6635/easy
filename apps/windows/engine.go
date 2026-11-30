package main

// 동기화 엔진: 서랍에 새로 들어온 걸 받아 클립보드에 넣고, PC에서 보낸 걸 올린다.
// 화면 · 클립보드 · 알림은 Platform이 맡는다(윈도우 쪽 파일). 그래서 이 파일은 어디서나 시험된다.

import (
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	_ "image/gif"
	_ "image/jpeg"
	"image/png"
	"mime"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	_ "golang.org/x/image/webp"
)

type Config struct {
	URL      string   `json:"url"`
	Key      string   `json:"key"`
	Code     string   `json:"code"`
	Device   string   `json:"device"`
	Skip     []string `json:"skip"` // 같은 PC의 웹앱이 보낸 건 다시 복사하지 않음
	Session  Session  `json:"session"`
	AutoCopy bool     `json:"auto_copy"`
	Notify   bool     `json:"notify"`
}

func (c Config) Ready() bool { return c.URL != "" && c.Key != "" && c.Code != "" }

type Platform interface {
	Status(text string)
	CopyText(s string) error
	CopyImage(png []byte) error
	SaveFile(name string, data []byte) (string, error)
	Notify(title, body string)
}

type Engine struct {
	mu     sync.Mutex
	cfg    Config
	save   func(Config)
	plat   Platform
	client *Client
	drawer string
	queue  chan Item
	lastAt string
	lastOK time.Time
}

func NewEngine(cfg Config, save func(Config), plat Platform) *Engine {
	if cfg.Device == "" {
		cfg.Device = "pc-" + randHex(4)
		save(cfg)
	}
	return &Engine{cfg: cfg, save: save, plat: plat, queue: make(chan Item, 200)}
}

func (e *Engine) Config() Config {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.cfg
}

func (e *Engine) Update(f func(*Config)) {
	e.mu.Lock()
	f(&e.cfg)
	c := e.cfg
	e.mu.Unlock()
	e.save(c)
}

func randHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// ---------- 연결 링크 ----------
// 웹앱의 "자동 복사 앱 연결"이 여는 phonedrawer://join?d=… 또는 "링크 복사"의 …#join=… 를 읽는다.
type JoinInfo struct {
	U   string `json:"u"`
	K   string `json:"k"`
	C   string `json:"c"`
	Dev string `json:"dev"`
}

var joinRe = regexp.MustCompile(`(?:[?&]d=|#join=)([A-Za-z0-9_\-]+)`)

func ParseJoin(s string) (JoinInfo, error) {
	s = strings.TrimSpace(s)
	m := joinRe.FindStringSubmatch(s)
	if m == nil {
		return JoinInfo{}, errors.New("연결 링크가 아니에요")
	}
	raw, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(m[1], "="))
	if err != nil {
		return JoinInfo{}, errors.New("연결 링크를 읽지 못했어요")
	}
	var j JoinInfo
	if err := json.Unmarshal(raw, &j); err != nil || j.U == "" || j.K == "" || j.C == "" {
		return JoinInfo{}, errors.New("연결 링크에 필요한 값이 없어요")
	}
	return j, nil
}

func (e *Engine) ApplyJoin(j JoinInfo) {
	e.Update(func(c *Config) {
		if c.URL != j.U {
			c.Session = Session{} // 다른 서버면 로그인도 새로
		}
		c.URL, c.Key, c.Code = j.U, j.K, j.C
		if j.Dev != "" {
			c.Skip = []string{j.Dev}
		}
		if !c.AutoCopy && !c.Notify && len(c.Skip) <= 1 {
			c.AutoCopy, c.Notify = true, true
		}
	})
}

// ---------- 받기 ----------

// Run: 연결이 끊기면 다시 잇는다. stop이 닫히면 끝난다. changed에 신호가 오면 설정을 다시 읽어 새로 잇는다.
func (e *Engine) Run(stop <-chan struct{}, changed <-chan struct{}) {
	go e.worker(stop)
	wait := 2 * time.Second
	for {
		cfg := e.Config()
		if !cfg.Ready() {
			e.plat.Status("연결 안 됨")
			select {
			case <-stop:
				return
			case <-changed:
				continue
			}
		}
		e.plat.Status("연결 중…")
		// 연결 하나를 연다. 끝내라는 신호(stop)나 설정 바뀜(changed)이 오면 닫고 다시 돈다
		sessStop := make(chan struct{})
		var once sync.Once
		closeS := func() { once.Do(func() { close(sessStop) }) }
		watchDone := make(chan struct{})
		go func() {
			select {
			case <-stop:
				closeS()
			case <-changed:
				closeS()
			case <-watchDone:
			}
		}()
		err := e.session(cfg, sessStop)
		close(watchDone)
		closeS()
		select {
		case <-stop:
			return
		default:
		}
		if err == nil {
			wait = 2 * time.Second
			continue
		}
		e.plat.Status("다시 연결 중… (" + truncate(err.Error(), 60) + ")")
		select {
		case <-stop:
			return
		case <-changed:
			wait = 2 * time.Second
		case <-time.After(wait):
			if wait < 60*time.Second {
				wait *= 2
			}
		}
	}
}

func (e *Engine) session(cfg Config, stop <-chan struct{}) error {
	cl := NewClient(cfg.URL, cfg.Key, cfg.Session, func(s Session) { e.Update(func(c *Config) { c.Session = s }) })
	if err := cl.EnsureSession(); err != nil {
		return err
	}
	drawer, err := cl.JoinDrawer(cfg.Code)
	if err != nil {
		if strings.Contains(err.Error(), "bad code") {
			e.plat.Status("연결 코드가 맞지 않아요")
		}
		return err
	}
	e.mu.Lock()
	e.client, e.drawer = cl, drawer
	resume := e.lastAt != "" && time.Since(e.lastOK) < 3*time.Minute
	if e.lastAt == "" {
		e.lastAt = time.Now().UTC().Format(time.RFC3339Nano)
	}
	e.mu.Unlock()

	// 토큰은 한 시간짜리라 50분마다 새로 받는다
	go func() {
		t := time.NewTicker(50 * time.Minute)
		defer t.Stop()
		for {
			select {
			case <-stop:
				return
			case <-t.C:
				_ = cl.RefreshSession()
			}
		}
	}()

	ready := func() {
		e.plat.Status("동기화됨")
		e.mu.Lock()
		e.lastOK = time.Now()
		e.mu.Unlock()
		if resume { // 잠깐 끊긴 사이에 들어온 것 챙기기
			if list, err := cl.ItemsSince(drawer, e.lastAtValue()); err == nil {
				for _, it := range list {
					e.enqueue(it)
				}
			}
		}
	}
	return Listen(cfg.URL, cfg.Key, drawer, cl.token, e.enqueue, ready, stop)
}

func (e *Engine) lastAtValue() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.lastAt
}

func (e *Engine) enqueue(it Item) {
	e.mu.Lock()
	if it.CreatedAt > e.lastAt {
		e.lastAt = it.CreatedAt
	}
	e.lastOK = time.Now()
	e.mu.Unlock()
	select {
	case e.queue <- it:
	default:
	}
}

// worker: 하나씩 차례로. 사이를 0.7초 띄워야 윈도우 클립보드 기록(Win+V)에 하나하나 남는다.
func (e *Engine) worker(stop <-chan struct{}) {
	for {
		select {
		case <-stop:
			return
		case it := <-e.queue:
			e.handle(it)
			time.Sleep(700 * time.Millisecond)
		}
	}
}

func (e *Engine) skip(it Item) bool {
	cfg := e.Config()
	if it.Device == cfg.Device {
		return true
	}
	for _, d := range cfg.Skip {
		if d != "" && it.Device == d {
			return true
		}
	}
	return false
}

func (e *Engine) handle(it Item) {
	if e.skip(it) {
		return
	}
	cfg := e.Config()
	if !cfg.AutoCopy {
		return
	}
	e.mu.Lock()
	cl := e.client
	e.mu.Unlock()
	if cl == nil {
		return
	}
	if it.Kind == "text" {
		if err := e.plat.CopyText(it.Text); err != nil {
			e.note("복사하지 못했어요", err.Error())
			return
		}
		e.note("복사됨", preview(it.Text))
		return
	}
	data, err := e.downloadAll(cl, it)
	if err != nil {
		e.note("파일을 받지 못했어요", it.Name)
		return
	}
	if strings.HasPrefix(it.Mime, "image/") {
		if img, _, err := image.Decode(bytes.NewReader(data)); err == nil {
			var buf bytes.Buffer
			if err := png.Encode(&buf, img); err == nil {
				if err := e.plat.CopyImage(buf.Bytes()); err == nil {
					e.note("사진 복사됨", it.Name)
					return
				}
			}
		}
	}
	where, err := e.plat.SaveFile(it.Name, data)
	if err != nil {
		e.note("파일을 저장하지 못했어요", it.Name)
		return
	}
	e.note("파일 받음", where)
}

func (e *Engine) note(title, body string) {
	if e.Config().Notify {
		e.plat.Notify(title, body)
	}
}

func preview(s string) string {
	s = strings.Join(strings.Fields(s), " ")
	r := []rune(s)
	if len(r) > 60 {
		return string(r[:60]) + "…"
	}
	return s
}

func (e *Engine) downloadAll(cl *Client, it Item) ([]byte, error) {
	var buf bytes.Buffer
	for _, p := range it.PartPaths() {
		b, err := cl.Download(p)
		if err != nil {
			return nil, err
		}
		buf.Write(b)
	}
	return buf.Bytes(), nil
}

// ---------- 보내기 (PC → 서랍) ----------

func (e *Engine) ready() (*Client, string, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.client == nil || e.drawer == "" {
		return nil, "", errors.New("아직 서랍에 연결되지 않았어요")
	}
	return e.client, e.drawer, nil
}

func (e *Engine) SendText(s string) error {
	cl, drawer, err := e.ready()
	if err != nil {
		return err
	}
	_, err = cl.InsertItem(map[string]any{"drawer_id": drawer, "kind": "text", "text": s, "device": e.Config().Device})
	return err
}

// SendFile: 파일 하나를 올린다(크면 40MB 조각). 자리가 없으면 오래된 파일부터 지운다.
func (e *Engine) SendFile(name string, data []byte, mimeType string) (removed int, err error) {
	cl, drawer, err := e.ready()
	if err != nil {
		return 0, err
	}
	if len(data) > maxFile {
		return 0, fmt.Errorf("%s · 200MB까지만 돼요", name)
	}
	if mimeType == "" {
		mimeType = mime.TypeByExtension(strings.ToLower(filepath.Ext(name)))
	}
	if mimeType == "" {
		mimeType = "application/octet-stream"
	}
	removed, err = cl.MakeRoom(drawer, int64(len(data)))
	if err != nil {
		return removed, err
	}
	ext := strings.TrimPrefix(strings.ToLower(filepath.Ext(name)), ".")
	if len(ext) > 5 || strings.ContainsAny(ext, "/\\ ") {
		ext = ""
	}
	path := drawer + "/" + time.Now().Format("20060102") + "-" + randHex(12) // 한글 이름은 경로에서 거부돼서 영문 경로, 원래 이름은 표에
	if ext != "" {
		path += "." + ext
	}
	parts := (len(data) + chunk - 1) / chunk
	if parts < 1 {
		parts = 1
	}
	it := Item{Path: path, Parts: parts}
	done := []string{}
	for i, p := range it.PartPaths() {
		end := (i + 1) * chunk
		if end > len(data) {
			end = len(data)
		}
		ct := mimeType
		if parts > 1 {
			ct = "application/octet-stream"
		}
		if err := cl.Upload(p, data[i*chunk:end], ct); err != nil {
			if len(done) > 0 {
				_ = cl.RemoveFiles(done)
			}
			return removed, err
		}
		done = append(done, p)
	}
	_, err = cl.InsertItem(map[string]any{"drawer_id": drawer, "kind": "file", "name": name, "size": len(data), "mime": mimeType, "path": path, "parts": parts, "device": e.Config().Device})
	if err != nil {
		_ = cl.RemoveFiles(done)
	}
	return removed, err
}

func (e *Engine) SendPaths(paths []string) (sent int, removed int, err error) {
	for _, p := range paths {
		st, e1 := os.Stat(p)
		if e1 != nil || st.IsDir() {
			continue
		}
		if st.Size() > maxFile {
			err = fmt.Errorf("%s · 200MB까지만 돼요", filepath.Base(p))
			continue
		}
		data, e2 := os.ReadFile(p)
		if e2 != nil {
			err = e2
			continue
		}
		r, e3 := e.SendFile(filepath.Base(p), data, "")
		removed += r
		if e3 != nil {
			err = e3
			continue
		}
		sent++
	}
	return
}
