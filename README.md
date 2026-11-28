# 폰 서랍

두 폰 사이에 글자와 파일을 주고받는 개인용 웹앱이에요. 같은 와이파이가 아니어도, LTE를 써도 됩니다.

- 한쪽 폰에 글자를 붙여넣고 **글자 보내기**를 누르면, 다른 폰에 바로 떠요. **복사**를 누르면 끝이에요.
- **파일 올리기**로 사진, 동영상, 문서, 압축파일 등 아무 파일이나 올릴 수 있어요. 한 개에 200MB까지예요.
- 받는 폰에서 **폰에 저장**이나 **열어보기**를 누르면 돼요.

구성은 이렇게 돼요.

- **Supabase** (무료): 글자 목록과 파일을 저장하고, 실시간으로 동기화해요.
- **GitHub Pages** (무료): 웹 주소를 만들어줘요.
- 서버 코드는 없어요. 이 폴더의 파일이 전부예요.

## 설정 (처음 한 번, 10분 정도)

### 1. Supabase 프로젝트 만들기
1. https://supabase.com 에 가입하고 **New project**를 누르세요. Region은 `Northeast Asia (Seoul)`이 좋아요.
2. 왼쪽 메뉴 **SQL Editor**에 [`supabase/setup.sql`](supabase/setup.sql) 내용을 통째로 붙여넣고 **Run**을 누르세요.

### 2. 내 계정 만들기
1. **Authentication → Users → Add user → Create new user**를 누르세요.
2. 이메일과 비밀번호를 넣고, **Auto Confirm User**를 체크하세요.
3. 다른 사람이 가입하지 못하게 막아주세요. **Authentication → Sign In / Providers**에서 **Allow new users to sign up**을 끄면 돼요.

### 3. 키 넣기
1. **Project Settings → API**에서 `Project URL`과 `anon public` 키를 복사하세요.
2. [`config.js`](config.js)에 붙여넣으세요.

anon 키는 공개돼도 괜찮은 키예요. 데이터는 로그인과 보안 규칙(RLS)으로 보호돼서, 내 계정으로 로그인해야만 보여요.

### 4. GitHub Pages로 주소 만들기
1. 이 코드가 `main` 브랜치에 있어야 해요.
2. 저장소 **Settings → Pages**에서 Source를 **Deploy from a branch**로, 브랜치를 `main`, 폴더를 `/ (root)`로 정하고 저장하세요.
3. 1~2분 뒤에 `https://<깃허브아이디>.github.io/easy/` 주소가 생겨요.

무료 GitHub 계정은 저장소가 **공개(Public)**여야 Pages를 쓸 수 있어요. 코드만 공개되고, 주고받은 글자나 파일은 Supabase에 있어서 공개되지 않아요.

### 5. 두 폰에서 열기
1. 두 폰에서 위 주소를 열고, 같은 계정으로 로그인하세요. 한 번 로그인하면 계속 유지돼요.
2. 홈 화면에 추가하면 앱처럼 쓸 수 있어요.
   - 아이폰: Safari에서 공유 버튼 → **홈 화면에 추가**
   - 안드로이드: Chrome 메뉴 → **홈 화면에 추가** 또는 **앱 설치**

## 무료 한도 (Supabase Free 기준)
- 파일 저장 공간은 1GB예요. 앱은 900MB까지 쓰고, 새 파일이 들어갈 자리가 없으면 **가장 오래된 파일부터 자동으로 지워요**. 지우면 몇 개 지웠는지 알려줘요. 글자는 용량을 거의 안 써서 지우지 않아요.
- 파일은 한 개에 200MB까지 올릴 수 있어요. 40MB보다 크면 40MB 조각으로 나눠 올리고, 받을 때 폰 안에서 다시 합쳐요.
- 원래는 일주일 동안 안 쓰면 프로젝트가 일시정지돼요. 데이터는 지워지지 않아요.
  이 저장소에는 3일마다 자동으로 접속해서 깨워두는 GitHub Actions(`.github/workflows/keepalive.yml`)가 들어 있어서, 안 쓰셔도 멈추지 않아요.
  - 코드가 `main` 브랜치에 있어야 돌아가요.
  - 저장소 **Actions** 탭에서 "Supabase 깨워두기"를 직접 한 번 실행해 볼 수 있어요.
  - 혹시 멈췄다면 Supabase 대시보드에서 **Restore**를 누르면 다시 켜져요.

## 파일 구성
| 파일 | 내용 |
|---|---|
| `index.html` | 뼈대 |
| `app.css` | 화면 모양 (색 · 모서리 · 곡선 변수는 맨 위) |
| `js/app.js` | 동작 (불러오기 · 보내기 · 올리기 · 삭제) |
| `js/motion.js` | 공통 모션 |
| `js/icons.js` | 선 아이콘 |
| `js/devlog.js` | 개발자 기록 (제목을 빠르게 5번 누르기) |
| `design/demo.mp4` | 화면 · 모션 시안 영상 |
| `design/screens.png` | 주요 화면 시안 (밝은 · 어두운) |
| `CLAUDE.md` | 작업 규칙 |
| `config.js` | Supabase 주소와 키 |
| `supabase/setup.sql` | 테이블, 보안 규칙, 파일 저장소 설정 |
| `.github/workflows/keepalive.yml` | 3일마다 Supabase를 깨워두는 자동 작업 |
| `manifest.webmanifest`, `icon.svg` | 홈 화면 추가용 이름과 아이콘 |
| `claude-artifact/` | 이전에 만든 Claude 전용 버전 (안 써도 됨) |
