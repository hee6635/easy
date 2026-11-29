# 폰 서랍

두 폰 사이에 글자와 파일을 주고받는 개인용 웹앱이에요. 같은 와이파이가 아니어도, LTE를 써도 돼요. 로그인은 없고, 연결 코드(QR)로 폰을 이어요.

- 한쪽 폰에 붙여넣고 보내면 다른 폰에 바로 떠요. **복사**를 누르면 끝이에요.
- **최근 복사한 것 붙여넣기 버튼**(+ 옆, 클립보드 모양)이나 **+**로 고른 사진 · 파일은 붙여넣기 칸 안에 먼저 미리보기로 들어가요. 뭘 올리는지 보고 ✕로 뺄 수 있고, **보내기**를 누르면 올라가요. 클립보드 글자는 칸에 들어가요. 처음 한 번 "클립보드 보기 허용"을 눌러주세요.
- 파일은 아무 종류나 한 개에 200MB까지 올릴 수 있어요. 큰 파일은 40MB 조각으로 나눠 올리고, 받을 때 다시 합쳐요.
- 저장 공간이 차면 오래된 파일부터 자동으로 지워져요(900MB까지).

## 설정 (처음 한 번)

### 1. Supabase
1. https://supabase.com 에서 **Start your project** → **Continue with GitHub**를 누르세요.
2. Organization은 Free 그대로 **Create organization**을 누르세요.
3. 새 프로젝트를 만드세요.
   - 이름은 `easy`로 하세요.
   - **Database Password**는 **Generate a password**를 누르세요.
   - Region은 **Northeast Asia (Seoul)**을 고르세요.
4. 왼쪽 **SQL Editor**에 [`supabase/setup.sql`](supabase/setup.sql)을 통째로 붙여넣고 **Run**을 누르세요.
5. **Authentication → Sign In / Providers**에서 **Allow anonymous sign-ins**를 켜고 저장하세요.
6. **Authentication → URL Configuration**의 **Site URL**에 앱 주소(`https://<아이디>.github.io/easy/`)를 넣고 저장하세요. 계정 만들기 확인 메일의 링크가 이 주소로 열려요.

### 2. 주소와 키 넣기
1. **Project Settings → API**(또는 **Data API**)에서 `Project URL`과 `anon public` 키를 복사하세요.
2. GitHub에서 [`config.js`](config.js)를 열고 연필 아이콘을 눌러 붙여넣은 뒤 **Commit**하세요.
   - 앱 첫 화면의 "새 서랍 만들기"에 넣어도 되지만, `config.js`에 넣어야 자동 깨우기(아래)가 돌아가요.

### 3. 웹 주소 만들기 (GitHub Pages)
1. 저장소 **Settings → General** 맨 아래에서 저장소를 **Public**으로 바꾸세요. 무료 계정은 공개여야 Pages를 쓸 수 있어요. 주고받은 글자와 파일은 공개되지 않아요.
2. **Settings → Pages**에서 **Deploy from a branch**, `main`, `/ (root)`를 고르고 저장하세요.
3. 1~2분 뒤에 `https://<아이디>.github.io/easy/` 주소가 생겨요.

### 4. 폰 연결
1. 첫 폰에서 주소를 열고 **새 서랍 만들기**를 누르세요.
2. 아래쪽 **다른 폰 연결**을 누르면 QR이 나와요.
3. 두 번째 폰 카메라로 QR을 찍으면 바로 연결돼요. 카메라를 못 쓰면 **링크 복사**를 눌러 카톡 등으로 보낸 뒤 열거나, 첫 화면 칸에 붙여넣으세요.
4. 두 폰 다 **홈 화면에 추가**하면 앱처럼 쓸 수 있어요.

연결 링크를 아는 사람은 누구나 서랍을 열 수 있어요. 남에게 보내지 마세요.

### 공유로 보내기 (안드로이드)
- 크롬에서 **홈 화면에 추가**(앱 설치)를 하면, 사진첩이나 다른 앱의 **공유** 목록에 **폰 서랍**이 생겨요.
- 고르면 앱이 열리면서 글자 · 링크 · 파일이 서랍에 바로 들어가요.
- 아이폰은 사파리가 웹앱을 공유 목록에 못 넣게 해서 안 돼요.

### 계정 (선택)
- 로그인 없이도 쓸 수 있어요. 계정을 만들어 두면 폰을 바꾸거나 앱 정보가 지워져도 **로그인**만으로 내 서랍을 되찾아요.
- 첫 화면이나 서랍 아래쪽의 **계정** 줄에서 이메일과 비밀번호를 넣고 **계정 만들기**를 누르세요. 메일함에서 확인을 누른 뒤 **로그인**하면 돼요.
- 로그인하면, 계정에 이미 서랍이 있으면 그 서랍으로 가고, 없으면 지금 이 폰의 서랍이 계정에 붙어요.
- 다른 사람도 같은 주소에서 자기 계정이나 새 서랍을 만들어 따로 쓸 수 있어요. 서로의 서랍은 보이지 않아요.
- Supabase 무료 플랜의 기본 메일은 한 시간에 몇 통만 보낼 수 있어요.

## 무료 한도 (Supabase Free)
- 저장 공간은 1GB예요. 앱은 900MB까지 쓰고, 넘으면 오래된 파일부터 자동으로 지워요.
- 원래 일주일 동안 안 쓰면 프로젝트가 일시정지돼요(데이터는 남아요). 이 저장소의 GitHub Actions(`.github/workflows/keepalive.yml`)가 3일마다 접속해서 깨워 둬요.
  - 코드가 `main`에 있고, `config.js`에 주소와 키가 있어야 돌아가요.
  - 혹시 멈췄다면 Supabase 대시보드에서 **Restore**를 누르세요.

## 파일 구성
| 파일 | 내용 |
|---|---|
| `index.html` | 뼈대 |
| `app.css` | 화면 모양 (색 · 모서리 · 곡선 변수는 맨 위) |
| `js/app.js` | 동작 (연결 · 불러오기 · 보내기 · 올리기 · 삭제) |
| `js/motion.js` | 공통 모션 |
| `js/icons.js` | 선 아이콘 |
| `js/devlog.js` | 개발자 기록 (제목을 빠르게 5번 누르기) |
| `js/qrcode.js` | QR 만들기 (qrcode-generator 1.4.4, MIT) |
| `config.js` | Supabase 주소와 키 |
| `supabase/setup.sql` | 표 · 보안 규칙 · 연결 코드 함수 · 파일 저장소 |
| `.github/workflows/keepalive.yml` | 3일마다 Supabase 깨워 두기 |
| `design/` | 시안 (영상 · 화면 사진) |
| `manifest.webmanifest`, `icon.svg`, `icon-*.png` | 홈 화면 추가용 이름 · 아이콘 · 공유 받기 설정 |
| `sw.js` | 공유로 온 것을 받아 두는 서비스 워커 |
| `CLAUDE.md` | 작업 규칙 |
| `claude-artifact/` | 예전 Claude 전용 버전 (안 써도 됨) |
