package main

// 가짜 Supabase(로그인 · 표 · 저장소 · 실시간)를 띄워서 엔진을 끝까지 돌려 본다.

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

type fakeSB struct {
	mu       sync.Mutex
	items    []Item
	objects  map[string][]byte
	sockets  []*websocket.Conn
	joins    int
	signups  int
	lastJoin map[string]any
}

func newFake() (*fakeSB, *httptest.Server) {
	f := &fakeSB{objects: map[string][]byte{}}
	up := websocket.Upgrader{}
	mux := http.NewServeMux()
	auth := func(w http.ResponseWriter, r *http.Request) bool {
		if r.Header.Get("apikey") != "KEY" {
			http.Error(w, "no apikey", 401)
			return false
		}
		return true
	}
	mux.HandleFunc("/auth/v1/signup", func(w http.ResponseWriter, r *http.Request) {
		if !auth(w, r) {
			return
		}
		f.mu.Lock()
		f.signups++
		f.mu.Unlock()
		json.NewEncoder(w).Encode(map[string]any{"access_token": "AT1", "refresh_token": "RT1", "expires_in": 3600})
	})
	mux.HandleFunc("/auth/v1/token", func(w http.ResponseWriter, r *http.Request) {
		var b map[string]string
		json.NewDecoder(r.Body).Decode(&b)
		if b["refresh_token"] != "RT1" && b["refresh_token"] != "RT2" {
			http.Error(w, `{"error":"invalid"}`, 400)
			return
		}
		json.NewEncoder(w).Encode(map[string]any{"access_token": "AT2", "refresh_token": "RT2", "expires_in": 3600})
	})
	mux.HandleFunc("/rest/v1/rpc/join_drawer", func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.Header.Get("Authorization"), "Bearer AT") {
			http.Error(w, "auth", 401)
			return
		}
		var b map[string]string
		json.NewDecoder(r.Body).Decode(&b)
		if b["code"] != "goodcode" {
			http.Error(w, `{"message":"bad code"}`, 400)
			return
		}
		f.mu.Lock()
		f.joins++
		f.mu.Unlock()
		w.Write([]byte(`"d1"`))
	})
	mux.HandleFunc("/rest/v1/items", func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		switch r.Method {
		case "POST":
			var it Item
			json.NewDecoder(r.Body).Decode(&it)
			it.ID = "i" + time.Now().Format("150405.000000")
			it.CreatedAt = time.Now().UTC().Format(time.RFC3339Nano)
			if it.Parts == 0 {
				it.Parts = 1
			}
			f.items = append(f.items, it)
			json.NewEncoder(w).Encode([]Item{it})
		case "GET":
			q := r.URL.Query()
			out := []Item{}
			for _, it := range f.items {
				if q.Get("kind") == "eq.file" && it.Kind != "file" {
					continue
				}
				if g := strings.TrimPrefix(q.Get("created_at"), "gt."); g != "" && !(it.CreatedAt > g) {
					continue
				}
				out = append(out, it)
			}
			json.NewEncoder(w).Encode(out)
		case "DELETE":
			id := strings.TrimPrefix(r.URL.Query().Get("id"), "eq.")
			for i, it := range f.items {
				if it.ID == id {
					f.items = append(f.items[:i], f.items[i+1:]...)
					break
				}
			}
		}
	})
	mux.HandleFunc("/storage/v1/object/", func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		p := strings.TrimPrefix(r.URL.Path, "/storage/v1/object/")
		switch {
		case r.Method == "POST" && strings.HasPrefix(p, "files/"):
			b, _ := io.ReadAll(r.Body)
			f.objects[strings.TrimPrefix(p, "files/")] = b
			w.Write([]byte(`{"Key":"ok"}`))
		case r.Method == "GET" && strings.HasPrefix(p, "authenticated/files/"):
			b, ok := f.objects[strings.TrimPrefix(p, "authenticated/files/")]
			if !ok {
				http.Error(w, "nf", 404)
				return
			}
			w.Write(b)
		case r.Method == "DELETE":
			var b struct{ Prefixes []string }
			json.NewDecoder(r.Body).Decode(&b)
			for _, x := range b.Prefixes {
				delete(f.objects, x)
			}
			w.Write([]byte(`[]`))
		default:
			http.Error(w, "?", 400)
		}
	})
	mux.HandleFunc("/realtime/v1/websocket", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("apikey") != "KEY" || r.URL.Query().Get("vsn") != "1.0.0" {
			http.Error(w, "bad", 400)
			return
		}
		c, err := up.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		f.mu.Lock()
		f.sockets = append(f.sockets, c)
		f.mu.Unlock()
		for {
			var m phxMsg
			if err := c.ReadJSON(&m); err != nil {
				return
			}
			if m.Event == "phx_join" {
				var p map[string]any
				json.Unmarshal(m.Payload, &p)
				f.mu.Lock()
				f.lastJoin = p
				f.mu.Unlock()
				resp, _ := json.Marshal(map[string]any{"status": "ok", "response": map[string]any{"postgres_changes": []any{}}})
				f.mu.Lock()
				c.WriteJSON(phxMsg{Topic: m.Topic, Event: "phx_reply", Payload: resp, Ref: m.Ref})
				f.mu.Unlock()
			}
		}
	})
	return f, httptest.NewServer(mux)
}

// push: 다른 기기가 넣은 것처럼 실시간으로 알린다
func (f *fakeSB) push(it Item) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if it.CreatedAt == "" {
		it.CreatedAt = time.Now().UTC().Format(time.RFC3339Nano)
	}
	f.items = append(f.items, it)
	p, _ := json.Marshal(map[string]any{"ids": []int{1}, "data": map[string]any{"type": "INSERT", "schema": "public", "table": "items", "record": it}})
	for _, c := range f.sockets {
		c.WriteJSON(phxMsg{Topic: "realtime:drawer-d1", Event: "postgres_changes", Payload: p})
	}
}

type fakePlat struct {
	mu     sync.Mutex
	status []string
	texts  []string
	images [][]byte
	saved  []string
	notes  []string
}

func (p *fakePlat) Status(s string) { p.mu.Lock(); p.status = append(p.status, s); p.mu.Unlock() }
func (p *fakePlat) CopyText(s string) error {
	p.mu.Lock()
	p.texts = append(p.texts, s)
	p.mu.Unlock()
	return nil
}
func (p *fakePlat) CopyImage(b []byte) error {
	p.mu.Lock()
	p.images = append(p.images, b)
	p.mu.Unlock()
	return nil
}
func (p *fakePlat) SaveFile(n string, d []byte) (string, error) {
	p.mu.Lock()
	p.saved = append(p.saved, n)
	p.mu.Unlock()
	return "다운로드/" + n, nil
}
func (p *fakePlat) Notify(t, b string) {
	p.mu.Lock()
	p.notes = append(p.notes, t+": "+b)
	p.mu.Unlock()
}

func waitFor(t *testing.T, what string, cond func() bool) {
	t.Helper()
	for i := 0; i < 100; i++ {
		if cond() {
			return
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatalf("기다렸는데 안 됨: %s", what)
}

func joinLink(u string) string {
	b, _ := json.Marshal(map[string]string{"u": u, "k": "KEY", "c": "goodcode", "dev": "webdev"})
	return "phonedrawer://join?d=" + base64.RawURLEncoding.EncodeToString(b)
}

func TestParseJoin(t *testing.T) {
	j, err := ParseJoin(joinLink("https://x.supabase.co"))
	if err != nil || j.C != "goodcode" || j.Dev != "webdev" {
		t.Fatal(j, err)
	}
	b, _ := json.Marshal(map[string]string{"u": "https://x", "k": "KEY", "c": "cc"})
	if j, err := ParseJoin("https://hee6635.github.io/easy/#join=" + base64.RawURLEncoding.EncodeToString(b)); err != nil || j.C != "cc" {
		t.Fatal("web link", j, err)
	}
	if _, err := ParseJoin("안녕"); err == nil {
		t.Fatal("garbage accepted")
	}
}

func TestEngineEndToEnd(t *testing.T) {
	f, srv := newFake()
	defer srv.Close()
	plat := &fakePlat{}
	var saved Config
	var smu sync.Mutex
	e := NewEngine(Config{}, func(c Config) { smu.Lock(); saved = c; smu.Unlock() }, plat)
	j, _ := ParseJoin(joinLink(srv.URL))
	e.ApplyJoin(j)
	if c := e.Config(); !c.AutoCopy || c.Skip[0] != "webdev" {
		t.Fatal("join not applied", c)
	}
	stop := make(chan struct{})
	changed := make(chan struct{}, 1)
	go e.Run(stop, changed)
	defer close(stop)

	waitFor(t, "동기화됨", func() bool {
		plat.mu.Lock()
		defer plat.mu.Unlock()
		return len(plat.status) > 0 && plat.status[len(plat.status)-1] == "동기화됨"
	})
	f.mu.Lock()
	cfgJoin := f.lastJoin
	f.mu.Unlock()
	if cfgJoin["access_token"] != "AT1" {
		t.Fatal("join without token", cfgJoin)
	}
	smu.Lock()
	if saved.Session.Refresh != "RT1" {
		t.Fatal("session not saved", saved.Session)
	}
	smu.Unlock()

	// 1) 다른 폰의 글자 → 복사. 이 PC · 같은 PC 웹앱이 보낸 건 건너뜀
	f.push(Item{ID: "a", Kind: "text", Text: "안녕 폰에서", Device: "phone1"})
	f.push(Item{ID: "b", Kind: "text", Text: "내가 보낸 것", Device: e.Config().Device})
	f.push(Item{ID: "c", Kind: "text", Text: "같은 PC 웹앱", Device: "webdev"})
	f.push(Item{ID: "d", Kind: "text", Text: "둘째 글", Device: "phone1"})
	waitFor(t, "글자 2개 복사", func() bool { plat.mu.Lock(); defer plat.mu.Unlock(); return len(plat.texts) == 2 })
	time.Sleep(900 * time.Millisecond)
	plat.mu.Lock()
	if plat.texts[0] != "안녕 폰에서" || plat.texts[1] != "둘째 글" || len(plat.texts) != 2 {
		t.Fatal("texts", plat.texts)
	}
	plat.mu.Unlock()

	// 2) 다른 폰의 JPEG 사진 → PNG로 바꿔 클립보드에
	img := image.NewRGBA(image.Rect(0, 0, 20, 10))
	img.Set(1, 1, color.RGBA{255, 0, 0, 255})
	var jb bytes.Buffer
	jpeg.Encode(&jb, img, nil)
	f.mu.Lock()
	f.objects["d1/p1.jpg"] = jb.Bytes()
	f.mu.Unlock()
	f.push(Item{ID: "e", Kind: "file", Name: "사진.jpg", Mime: "image/jpeg", Path: "d1/p1.jpg", Parts: 1, Size: int64(jb.Len()), Device: "phone1"})
	waitFor(t, "사진 복사", func() bool { plat.mu.Lock(); defer plat.mu.Unlock(); return len(plat.images) == 1 })
	plat.mu.Lock()
	if _, err := png.Decode(bytes.NewReader(plat.images[0])); err != nil {
		t.Fatal("not png", err)
	}
	plat.mu.Unlock()

	// 3) 조각 2개짜리 PDF → 합쳐서 저장
	f.mu.Lock()
	f.objects["d1/p2.pdf.p0"] = []byte("%PDF-1.4 앞")
	f.objects["d1/p2.pdf.p1"] = []byte(" 뒤")
	f.mu.Unlock()
	f.push(Item{ID: "g", Kind: "file", Name: "계약서.pdf", Mime: "application/pdf", Path: "d1/p2.pdf", Parts: 2, Device: "phone1"})
	waitFor(t, "파일 저장", func() bool { plat.mu.Lock(); defer plat.mu.Unlock(); return len(plat.saved) == 1 })

	// 4) PC에서 보내기: 글자 · 41MB 파일(조각 2개)
	if err := e.SendText("PC에서 보냄"); err != nil {
		t.Fatal(err)
	}
	big := bytes.Repeat([]byte{7}, 41<<20)
	if _, err := e.SendFile("큰 영상.mp4", big, ""); err != nil {
		t.Fatal(err)
	}
	f.mu.Lock()
	var bigItem Item
	for _, it := range f.items {
		if it.Name == "큰 영상.mp4" {
			bigItem = it
		}
	}
	p0, p1 := f.objects[bigItem.Path+".p0"], f.objects[bigItem.Path+".p1"]
	f.mu.Unlock()
	if bigItem.Parts != 2 || bigItem.Mime != "video/mp4" || len(p0) != chunk || len(p1) != (41<<20)-chunk || !strings.HasPrefix(bigItem.Path, "d1/") || !strings.HasSuffix(bigItem.Path, ".mp4") {
		t.Fatalf("big upload wrong: %+v %d %d", bigItem, len(p0), len(p1))
	}

	// 5) 자리 정리: 이미 880MB가 차 있으면 가장 오래된 것부터 지움
	f.mu.Lock()
	f.items = append([]Item{{ID: "old1", Kind: "file", Size: 600 << 20, Path: "d1/o1"}, {ID: "old2", Kind: "file", Size: 300 << 20, Path: "d1/o2"}}, f.items...)
	f.mu.Unlock()
	removed, err := e.SendFile("새 사진.png", bytes.Repeat([]byte{1}, 30<<20), "image/png")
	if err != nil || removed != 1 {
		t.Fatal("makeRoom", removed, err)
	}
	f.mu.Lock()
	for _, it := range f.items {
		if it.ID == "old1" {
			t.Fatal("oldest not removed")
		}
	}
	f.mu.Unlock()

	// 6) 연결이 끊겨도 다시 잇고, 그사이 들어온 것도 받는다
	f.mu.Lock()
	for _, c := range f.sockets {
		c.Close()
	}
	f.sockets = nil
	f.items = append(f.items, Item{ID: "h", Kind: "text", Text: "끊긴 사이에 온 글", Device: "phone1", CreatedAt: time.Now().UTC().Add(time.Second).Format(time.RFC3339Nano)})
	f.mu.Unlock()
	waitFor(t, "다시 연결", func() bool { f.mu.Lock(); defer f.mu.Unlock(); return len(f.sockets) == 1 })
	waitFor(t, "끊긴 사이 글", func() bool {
		plat.mu.Lock()
		defer plat.mu.Unlock()
		for _, s := range plat.texts {
			if s == "끊긴 사이에 온 글" {
				return true
			}
		}
		return false
	})
	f.mu.Lock()
	if f.signups != 1 {
		t.Fatal("re-signed up instead of refreshing", f.signups)
	}
	f.mu.Unlock()

	// 7) 자동 복사를 끄면 복사하지 않음
	e.Update(func(c *Config) { c.AutoCopy = false })
	plat.mu.Lock()
	n := len(plat.texts)
	plat.mu.Unlock()
	f.push(Item{ID: "i", Kind: "text", Text: "꺼짐", Device: "phone1"})
	time.Sleep(600 * time.Millisecond)
	plat.mu.Lock()
	if len(plat.texts) != n {
		t.Fatal("copied while off")
	}
	plat.mu.Unlock()
}

func TestBadCode(t *testing.T) {
	_, srv := newFake()
	defer srv.Close()
	plat := &fakePlat{}
	e := NewEngine(Config{URL: srv.URL, Key: "KEY", Code: "wrong", AutoCopy: true}, func(Config) {}, plat)
	stop := make(chan struct{})
	go e.Run(stop, make(chan struct{}))
	waitFor(t, "코드 오류 표시", func() bool {
		plat.mu.Lock()
		defer plat.mu.Unlock()
		for _, s := range plat.status {
			if s == "연결 코드가 맞지 않아요" {
				return true
			}
		}
		return false
	})
	close(stop)
}
