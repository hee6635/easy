//go:build windows

package main

// 윈도우 앱: 시계 옆 아이콘으로 떠 있으면서
//  - 폰에서 올린 글자 · 사진을 자동으로 클립보드에 넣고(Win+V 기록에 쌓임), 다른 파일은 다운로드\폰 서랍 에 저장
//  - Ctrl+Alt+V 를 누르면 지금 클립보드(글자 · 사진 · 탐색기에서 복사한 파일)를 서랍으로 보낸다

import (
	_ "embed"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"fyne.io/systray"
	"golang.design/x/clipboard"
	"golang.design/x/hotkey"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

//go:embed icon.ico
var iconICO []byte

const (
	appName  = "폰 서랍"
	webURL   = "https://hee6635.github.io/easy/"
	scheme   = "phonedrawer"
	runKey   = `Software\Microsoft\Windows\CurrentVersion\Run`
	runValue = "PhoneDrawer"
)

var (
	cfgDir   string
	cfgPath  string
	joinPath string
	clipMu   sync.Mutex
	eng      *Engine
	changed  = make(chan struct{}, 1)
	mStatus  *systray.MenuItem
)

func main() {
	dir, _ := os.UserConfigDir()
	cfgDir = filepath.Join(dir, "PhoneDrawer")
	_ = os.MkdirAll(cfgDir, 0o700)
	cfgPath = filepath.Join(cfgDir, "config.json")
	joinPath = filepath.Join(cfgDir, "join.txt")

	link := ""
	for _, a := range os.Args[1:] {
		if strings.HasPrefix(strings.ToLower(a), scheme+":") || strings.Contains(a, "#join=") {
			link = a
		}
	}

	// 하나만 실행. 이미 떠 있으면 연결 링크만 넘기고 끝낸다
	name, _ := windows.UTF16PtrFromString(`Local\PhoneDrawerSingle`)
	h, err := windows.CreateMutex(nil, false, name)
	if err == windows.ERROR_ALREADY_EXISTS {
		if link != "" {
			_ = os.WriteFile(joinPath, []byte(link), 0o600)
		} else {
			toast(appName, "이미 켜져 있어요. 시계 옆 아이콘을 눌러 보세요")
		}
		return
	}
	defer windows.CloseHandle(h)

	registerScheme()
	cfg := loadConfig()
	firstRun := cfg.Device == ""
	if firstRun {
		cfg.AutoCopy, cfg.Notify = true, true
		setStartup(true)
	}
	eng = NewEngine(cfg, saveConfig, winPlat{})
	if link != "" {
		if j, err := ParseJoin(link); err == nil {
			eng.ApplyJoin(j)
		}
	}
	if err := clipboard.Init(); err != nil {
		toast(appName, "클립보드를 쓸 수 없어요: "+err.Error())
	}
	systray.Run(onReady, func() {})
}

func onReady() {
	systray.SetIcon(iconICO)
	systray.SetTitle(appName)
	systray.SetTooltip(appName)

	mStatus = systray.AddMenuItem("연결 중…", "")
	mStatus.Disable()
	systray.AddSeparator()
	mSend := systray.AddMenuItem("지금 클립보드 보내기   Ctrl+Alt+V", "복사해 둔 글자 · 사진 · 파일을 서랍으로")
	mOpen := systray.AddMenuItem("서랍 열기", "브라우저에서 폰 서랍 열기")
	mPaste := systray.AddMenuItem("복사한 연결 링크로 연결", "웹앱의 '다른 폰 연결 → 링크 복사'로 복사한 링크")
	systray.AddSeparator()
	cfg := eng.Config()
	mAuto := systray.AddMenuItemCheckbox("받으면 자동 복사", "", cfg.AutoCopy)
	mNote := systray.AddMenuItemCheckbox("알림 보이기", "", cfg.Notify)
	mStart := systray.AddMenuItemCheckbox("윈도우 켤 때 시작", "", startupOn())
	systray.AddSeparator()
	mLeave := systray.AddMenuItem("이 PC 연결 끊기", "")
	mQuit := systray.AddMenuItem("끝내기", "")

	stop := make(chan struct{})
	go eng.Run(stop, changed)
	go watchJoinFile()
	go listenHotkey()

	if !cfg.Ready() {
		toast(appName, "웹앱에서 '자동 복사 앱 연결'을 누르거나, 연결 링크를 복사한 뒤 아이콘 메뉴의 '복사한 연결 링크로 연결'을 눌러 주세요")
	}

	go func() {
		for {
			select {
			case <-mSend.ClickedCh:
				go sendClipboard()
			case <-mOpen.ClickedCh:
				openURL(webURL)
			case <-mPaste.ClickedCh:
				clipMu.Lock()
				txt := string(clipboard.Read(clipboard.FmtText))
				clipMu.Unlock()
				if j, err := ParseJoin(txt); err == nil {
					eng.ApplyJoin(j)
					signalChanged()
					toast(appName, "서랍에 연결했어요")
				} else {
					toast(appName, "클립보드에 연결 링크가 없어요. 웹앱의 '다른 폰 연결 → 링크 복사'를 먼저 눌러 주세요")
				}
			case <-mAuto.ClickedCh:
				on := !mAuto.Checked()
				eng.Update(func(c *Config) { c.AutoCopy = on })
				setCheck(mAuto, on)
			case <-mNote.ClickedCh:
				on := !mNote.Checked()
				eng.Update(func(c *Config) { c.Notify = on })
				setCheck(mNote, on)
			case <-mStart.ClickedCh:
				on := !mStart.Checked()
				setStartup(on)
				setCheck(mStart, on)
			case <-mLeave.ClickedCh:
				eng.Update(func(c *Config) { c.Code = ""; c.Session = Session{} })
				signalChanged()
				toast(appName, "이 PC 연결을 끊었어요")
			case <-mQuit.ClickedCh:
				close(stop)
				systray.Quit()
				return
			}
		}
	}()
}

func setCheck(m *systray.MenuItem, on bool) {
	if on {
		m.Check()
	} else {
		m.Uncheck()
	}
}

func signalChanged() {
	select {
	case changed <- struct{}{}:
	default:
	}
}

// 두 번째로 실행된 쪽(웹앱의 연결 버튼)이 남긴 링크를 읽는다
func watchJoinFile() {
	for {
		time.Sleep(1500 * time.Millisecond)
		b, err := os.ReadFile(joinPath)
		if err != nil {
			continue
		}
		_ = os.Remove(joinPath)
		if j, err := ParseJoin(string(b)); err == nil {
			eng.ApplyJoin(j)
			signalChanged()
			toast(appName, "서랍에 연결했어요")
		}
	}
}

func listenHotkey() {
	hk := hotkey.New([]hotkey.Modifier{hotkey.ModCtrl, hotkey.ModAlt}, hotkey.KeyV)
	if err := hk.Register(); err != nil {
		toast(appName, "Ctrl+Alt+V 를 쓸 수 없어요. 메뉴의 '지금 클립보드 보내기'를 써 주세요")
		return
	}
	for range hk.Keydown() {
		go sendClipboard()
	}
}

var sending sync.Mutex

func sendClipboard() {
	if !sending.TryLock() {
		return
	}
	defer sending.Unlock()
	clipMu.Lock()
	files := readDropFiles()
	var img, txt []byte
	if len(files) == 0 {
		img = clipboard.Read(clipboard.FmtImage)
		if len(img) == 0 {
			txt = clipboard.Read(clipboard.FmtText)
		}
	}
	clipMu.Unlock()

	switch {
	case len(files) > 0:
		toast(appName, fmt.Sprintf("파일 %d개 보내는 중…", len(files)))
		sent, removed, err := eng.SendPaths(files)
		msg := fmt.Sprintf("파일 %d개를 보냈어요", sent)
		if removed > 0 {
			msg += fmt.Sprintf(" (자리가 모자라 오래된 파일 %d개를 지웠어요)", removed)
		}
		if err != nil {
			msg += " · " + err.Error()
		}
		toast(appName, msg)
	case len(img) > 0:
		removed, err := eng.SendFile("PC 캡처 "+time.Now().Format("01-02 150405")+".png", img, "image/png")
		if err != nil {
			toast(appName, "사진을 보내지 못했어요: "+err.Error())
			return
		}
		msg := "사진을 보냈어요"
		if removed > 0 {
			msg += fmt.Sprintf(" (오래된 파일 %d개를 지웠어요)", removed)
		}
		toast(appName, msg)
	case strings.TrimSpace(string(txt)) != "":
		if err := eng.SendText(string(txt)); err != nil {
			toast(appName, "보내지 못했어요: "+err.Error())
			return
		}
		toast(appName, "보냈어요: "+preview(string(txt)))
	default:
		toast(appName, "클립보드가 비어 있어요")
	}
}

// ---------- 플랫폼 ----------

type winPlat struct{}

func (winPlat) Status(s string) {
	if mStatus != nil {
		mStatus.SetTitle(s)
	}
	systray.SetTooltip(appName + " · " + s)
}

func (winPlat) CopyText(s string) error {
	clipMu.Lock()
	defer clipMu.Unlock()
	clipboard.Write(clipboard.FmtText, []byte(s))
	return nil
}

func (winPlat) CopyImage(png []byte) error {
	clipMu.Lock()
	defer clipMu.Unlock()
	clipboard.Write(clipboard.FmtImage, png)
	return nil
}

func (winPlat) SaveFile(name string, data []byte) (string, error) {
	dl, err := windows.KnownFolderPath(windows.FOLDERID_Downloads, 0)
	if err != nil {
		home, _ := os.UserHomeDir()
		dl = filepath.Join(home, "Downloads")
	}
	dir := filepath.Join(dl, appName)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", err
	}
	name = strings.Map(func(r rune) rune {
		if strings.ContainsRune(`<>:"/\|?*`, r) || r < 32 {
			return '_'
		}
		return r
	}, name)
	if name == "" {
		name = "파일"
	}
	p := filepath.Join(dir, name)
	ext := filepath.Ext(name)
	base := strings.TrimSuffix(name, ext)
	for i := 1; ; i++ {
		if _, err := os.Stat(p); os.IsNotExist(err) {
			break
		}
		p = filepath.Join(dir, fmt.Sprintf("%s (%d)%s", base, i, ext))
	}
	if err := os.WriteFile(p, data, 0o644); err != nil {
		return "", err
	}
	return `다운로드\` + appName + `\` + filepath.Base(p), nil
}

func (winPlat) Notify(title, body string) { toast(title, body) }

// 윈도우 알림(토스트). 따로 설치할 것 없이 PowerShell로 띄운다.
func toast(title, body string) {
	q := func(s string) string { return strings.ReplaceAll(strings.ReplaceAll(s, "'", "''"), "\n", " ") }
	script := `[Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] > $null;` +
		`$x = [Windows.UI.Notifications.ToastNotificationManager]::GetTemplateContent([Windows.UI.Notifications.ToastTemplateType]::ToastText02);` +
		`$t = $x.GetElementsByTagName('text'); $t.Item(0).AppendChild($x.CreateTextNode('` + q(title) + `')) > $null; $t.Item(1).AppendChild($x.CreateTextNode('` + q(body) + `')) > $null;` +
		`$a = $x.CreateElement('audio'); $a.SetAttribute('silent','true'); $x.DocumentElement.AppendChild($a) > $null;` +
		`[Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\WindowsPowerShell\v1.0\powershell.exe').Show([Windows.UI.Notifications.ToastNotification]::new($x))`
	cmd := exec.Command("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: 0x08000000}
	_ = cmd.Start()
	go func() { _ = cmd.Wait() }()
}

func openURL(u string) {
	cmd := exec.Command("rundll32", "url.dll,FileProtocolHandler", u)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	_ = cmd.Start()
}

// ---------- 탐색기에서 복사한 파일 (CF_HDROP) ----------

var (
	user32          = windows.NewLazySystemDLL("user32.dll")
	shell32         = windows.NewLazySystemDLL("shell32.dll")
	pOpenClipboard  = user32.NewProc("OpenClipboard")
	pCloseClipboard = user32.NewProc("CloseClipboard")
	pIsFmtAvailable = user32.NewProc("IsClipboardFormatAvailable")
	pGetClipData    = user32.NewProc("GetClipboardData")
	pDragQueryFileW = shell32.NewProc("DragQueryFileW")
)

const cfHDROP = 15

func readDropFiles() []string {
	if r, _, _ := pIsFmtAvailable.Call(cfHDROP); r == 0 {
		return nil
	}
	var ok uintptr
	for i := 0; i < 10; i++ {
		if ok, _, _ = pOpenClipboard.Call(0); ok != 0 {
			break
		}
		time.Sleep(30 * time.Millisecond)
	}
	if ok == 0 {
		return nil
	}
	defer pCloseClipboard.Call()
	h, _, _ := pGetClipData.Call(cfHDROP)
	if h == 0 {
		return nil
	}
	n, _, _ := pDragQueryFileW.Call(h, 0xFFFFFFFF, 0, 0)
	out := make([]string, 0, n)
	for i := uintptr(0); i < n; i++ {
		l, _, _ := pDragQueryFileW.Call(h, i, 0, 0)
		buf := make([]uint16, l+1)
		pDragQueryFileW.Call(h, i, uintptr(unsafe.Pointer(&buf[0])), l+1)
		out = append(out, windows.UTF16ToString(buf))
	}
	return out
}

// ---------- 설정 · 레지스트리 ----------

func loadConfig() Config {
	var c Config
	if b, err := os.ReadFile(cfgPath); err == nil {
		_ = json.Unmarshal(b, &c)
	}
	return c
}

var saveMu sync.Mutex

func saveConfig(c Config) {
	saveMu.Lock()
	defer saveMu.Unlock()
	b, _ := json.MarshalIndent(c, "", "  ")
	tmp := cfgPath + ".tmp"
	if os.WriteFile(tmp, b, 0o600) == nil {
		_ = os.Rename(tmp, cfgPath)
	}
}

func exePath() string {
	p, _ := os.Executable()
	return p
}

// 웹앱의 "자동 복사 앱 연결" 버튼(phonedrawer://…)이 이 앱을 열게 등록 (관리자 권한 필요 없음)
func registerScheme() {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, `Software\Classes\`+scheme, registry.ALL_ACCESS)
	if err != nil {
		return
	}
	_ = k.SetStringValue("", "URL:"+appName+" 연결")
	_ = k.SetStringValue("URL Protocol", "")
	k.Close()
	c, _, err := registry.CreateKey(registry.CURRENT_USER, `Software\Classes\`+scheme+`\shell\open\command`, registry.ALL_ACCESS)
	if err != nil {
		return
	}
	_ = c.SetStringValue("", `"`+exePath()+`" "%1"`)
	c.Close()
}

func startupOn() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	_, _, err = k.GetStringValue(runValue)
	return err == nil
}

func setStartup(on bool) {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.ALL_ACCESS)
	if err != nil {
		return
	}
	defer k.Close()
	if on {
		_ = k.SetStringValue(runValue, `"`+exePath()+`" --background`)
	} else {
		_ = k.DeleteValue(runValue)
	}
}
