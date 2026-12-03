// 폰 서랍 — 화면과 동작
(function () {
  const $ = (id) => document.getElementById(id);
  const M = window.motion;
  const BUCKET = 'files';
  const MAX = 200 * 1024 * 1024;   // 파일 하나 최대
  const CHUNK = 40 * 1024 * 1024;  // Supabase 무료 플랜은 객체 하나 50MB까지라 40MB 조각으로 나눔
  const LIMIT = 900 * 1024 * 1024; // 넘으면 오래된 파일부터 자동 삭제
  const partPaths = (it) => (it.parts || 1) > 1 ? Array.from({ length: it.parts }, (_, i) => it.path + '.p' + i) : [it.path];

  let me = null, items = [], filter = 'all', seen = null, channel = null;
  const thumbs = new Map(), cards = new Map();

  let myId = '';
  try { myId = localStorage.getItem('drawer.device') || ''; if (!myId) { myId = Math.random().toString(36).slice(2, 10); localStorage.setItem('drawer.device', myId); } } catch (e) { myId = 'x'; }
  try { filter = localStorage.getItem('drawer.filter') || 'all'; } catch (e) {}

  // ---------- 작은 도구 ----------
  function setStatus(s, t) { $('status').dataset.s = s || ''; $('statusText').textContent = t; }
  function fmtSize(n) { return n < 1024 ? n + ' B' : n < 1048576 ? Math.round(n / 1024) + ' KB' : (n / 1048576).toFixed(n < 10485760 ? 1 : 0) + ' MB'; }
  function fmtTime(iso) {
    const d = new Date(iso), now = new Date();
    const hm = d.toLocaleTimeString('ko-KR', { hour: 'numeric', minute: '2-digit' });
    return d.toDateString() === now.toDateString() ? hm : (d.getMonth() + 1) + '/' + d.getDate() + ' ' + hm;
  }
  function ext(name) { const m = /\.([^.]{1,5})$/.exec(name || ''); return m ? m[1].toLowerCase() : ''; }
  // 예전 폰 브라우저 · http 에는 crypto.randomUUID 가 없어서 대신 만듦
  const uid = () => (crypto.randomUUID ? crypto.randomUUID() : Date.now().toString(36) + '-' + Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) => b.toString(16).padStart(2, '0')).join(''));
  function h(tag, cls, html) { const e = document.createElement(tag); if (cls) e.className = cls; if (html) e.innerHTML = html; return e; }

  // 토스트: 위에서 뒤집히며 내려오고, 새 것이 오면 기존 것 위로 쌓임
  function toast(msg, ic) {
    const box = $('toasts');
    const t = h('div', 'toast', ic ? icon(ic) : '');
    const s = h('span'); s.textContent = msg; t.append(s);
    const rest = [...box.children].filter((c) => !c._leaving);
    M.reconcile(box, [t, ...rest].slice(0, 3), {
      always: true,
      enter: [{ opacity: 0, transform: 'translateY(-26px) rotateX(-80deg)' }, { opacity: 1, transform: 'none' }],
      exit: [{ opacity: 1 }, { opacity: 0, transform: 'translateY(-10px) scale(.94)' }],
    });
    setTimeout(() => M.reconcile(box, [...box.children].filter((c) => !c._leaving && c !== t), { exit: [{ opacity: 1 }, { opacity: 0, transform: 'translateY(-10px) scale(.94)' }] }), 2200);
  }

  async function copyText(text) {
    try { await navigator.clipboard.writeText(text); return true; }
    catch (e) {
      const ta = document.createElement('textarea'); ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0'; document.body.appendChild(ta); ta.select();
      let ok = false; try { ok = document.execCommand('copy'); } catch (_) {}
      ta.remove(); return ok;
    }
  }

  // ---------- 연결 (로그인 없음 · 연결 코드 방식) ----------
  // 폰마다 익명 로그인 → 연결 코드로 같은 서랍에 들어감. 코드는 이 폰에 저장해 두고, 켤 때마다 다시 들어감(로그인 정보가 사라져도 복구).
  const ls = {
    get(k) { try { return localStorage.getItem(k); } catch (_) { return null; } },
    set(k, v) { try { if (v == null) localStorage.removeItem(k); else localStorage.setItem(k, v); } catch (_) {} },
  };
  const fileCfg = window.DRAWER_CONFIG || {};
  const hasFileCfg = !!(fileCfg.SUPABASE_URL && !fileCfg.SUPABASE_URL.includes('YOUR-PROJECT') && fileCfg.SUPABASE_ANON_KEY && !fileCfg.SUPABASE_ANON_KEY.includes('YOUR-'));
  function getCfg() {
    if (hasFileCfg) return { u: fileCfg.SUPABASE_URL, k: fileCfg.SUPABASE_ANON_KEY };
    try { return JSON.parse(ls.get('drawer.cfg') || 'null'); } catch (_) { return null; }
  }
  const b64e = (s) => btoa(unescape(encodeURIComponent(s))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  const b64d = (s) => decodeURIComponent(escape(atob(s.replace(/-/g, '+').replace(/_/g, '/'))));
  // 연결 링크(…#join=…) 또는 코드(32자리)를 읽음
  function parseJoin(text) {
    text = (text || '').trim();
    const m = /#join=([\w-]+)/.exec(text) || (/^[\w-]{40,}$/.test(text) ? [0, text] : null);
    if (m) { try { const o = JSON.parse(b64d(m[1])); if (o && o.c) return o; } catch (_) {} }
    const c = text.replace(/[^0-9a-f]/gi, '').toLowerCase();
    return c.length === 32 ? { c } : null;
  }
  function joinLink() {
    const c = getCfg();
    return location.origin + location.pathname + '#join=' + b64e(JSON.stringify({ u: c.u, k: c.k, c: ls.get('drawer.code') }));
  }

  let sb = null, drawer = null;
  function client() {
    const c = getCfg();
    if (!c || !window.supabase) throw new Error('no config');
    if (!sb || sb._u !== c.u) { sb = supabase.createClient(c.u, c.k); sb._u = c.u; }
    return sb;
  }
  function errMsg(e) {
    const m = (e && (e.message || e.error_description)) || '';
    if (/no config/.test(m)) return 'Supabase 주소와 키를 넣어주세요';
    if (/anonymous/i.test(m)) return 'Supabase에서 익명 로그인을 켜주세요';
    if (/bad code/i.test(m)) return '연결 코드가 맞지 않아요';
    if (/function|relation|schema|does not exist/i.test(m)) return 'setup.sql을 먼저 실행해 주세요';
    if (/fetch|network|Failed/i.test(m)) return '인터넷이나 Supabase 주소를 확인해 주세요';
    return '연결하지 못했어요';
  }
  async function connect(mode, code) {
    client();
    const s = await sb.auth.getSession();
    if (!s.data.session) { const r = await sb.auth.signInAnonymously(); if (r.error) throw r.error; }
    if (mode === 'create') {
      const r = await sb.rpc('create_drawer'); if (r.error) throw r.error;
      ls.set('drawer.code', r.data.code); drawer = r.data.drawer;
    } else {
      const r = await sb.rpc('join_drawer', { code }); if (r.error) throw r.error;
      ls.set('drawer.code', code); drawer = r.data;
    }
  }
  async function tryConnect(mode, code, btn) {
    if (btn) btn.disabled = true;
    setStatus('', '연결 중');
    try { await connect(mode, code); enter(); }
    catch (e) { setStatus('off', '연결 안 됨'); toast(errMsg(e), 'alert'); if (!drawer) showStart(); }
    if (btn) btn.disabled = false;
  }

  function showView(el) { el.hidden = false; M.anim(el, [{ opacity: 0, transform: 'translateY(12px)' }, { opacity: 1, transform: 'none' }], { duration: 360 }); }
  function showStart() {
    if (!$('start').hidden) return;
    $('main').hidden = true; showView($('start'));
    if (getCfg()) setStatus('', '연결 전'); else setStatus('off', '설정 필요');
  }
  function enter() {
    me = { id: drawer };
    $('start').hidden = true;
    if ($('main').hidden) showView($('main'));
    setStatus('', '불러오는 중'); load(); subscribe(); refreshAcct();
    setTimeout(consumeShared, 700);
  }

  // ---------- 데이터 ----------
  let loading = null;
  async function load() {
    if (loading) { loading.again = true; return; }
    loading = { again: false };
    try {
      do {
        loading.again = false;
        const { data, error } = await sb.from('items').select('*').eq('drawer_id', drawer).order('created_at', { ascending: false }).limit(300);
        if (error) { setStatus('off', '불러오기 실패'); break; }
        items = data;
        await loadThumbs();
        render();
        setStatus('on', '동기화됨');
      } while (loading.again);
    } finally { loading = null; }
  }
  async function loadThumbs() {
    const need = items.filter((i) => i.kind === 'file' && (i.parts || 1) === 1 && /^image\//.test(i.mime || '') && !thumbs.has(i.path)).map((i) => i.path);
    if (!need.length) return;
    const { data } = await sb.storage.from(BUCKET).createSignedUrls(need, 60 * 60 * 6);
    (data || []).forEach((r) => { if (r.signedUrl) thumbs.set(r.path, r.signedUrl); });
  }
  function subscribe() {
    if (channel) sb.removeChannel(channel);
    channel = sb.channel('items-' + me.id)
      .on('postgres_changes', { event: '*', schema: 'public', table: 'items', filter: 'drawer_id=eq.' + drawer }, () => load())
      .subscribe((s) => { if (s === 'CHANNEL_ERROR' || s === 'TIMED_OUT') setStatus('off', '다시 연결 중'); });
  }
  // 폰은 앱을 내렸다 올리면 연결이 끊겨 있을 수 있어서, 돌아올 때 새로 불러옴
  document.addEventListener('visibilitychange', () => { if (!document.hidden && me) { load(); subscribe(); } });

  // ---------- 화면 ----------
  let emptyEl = null;
  function render() {
    const wait = M.busyUntil - performance.now();
    if (wait > 0) { clearTimeout(render._t); render._t = setTimeout(render, wait + 16); return; }
    segUpdate(false);
    const ids = new Set(items.map((i) => i.id));
    for (const id of [...cards.keys()]) if (!ids.has(id)) cards.delete(id);
    const shown = items.filter((it) => filter === 'all' || it.kind === filter);
    const nodes = shown.map((it) => { let el = cards.get(it.id); if (!el) { el = card(it); cards.set(it.id, el); } return el; });
    if (!nodes.length) {
      if (!emptyEl) { emptyEl = h('div', 'card empty'); }
      emptyEl.innerHTML = '<span class="tile">' + icon('inbox') + '</span>';
      emptyEl.append(document.createTextNode(items.length ? (filter === 'text' ? '글자가 없어요' : '파일이 없어요') : '서랍이 비어 있어요'));
      nodes.push(emptyEl);
    }
    M.reconcile($('list'), nodes);
    if (!seen) seen = new Set(); items.forEach((i) => seen.add(i.id));
    const used = items.reduce((s, i) => s + (i.kind === 'file' ? i.size || 0 : 0), 0);
    $('usageText').textContent = fmtSize(used) + ' / ' + fmtSize(LIMIT);
    $('usageBar').style.transform = 'scaleX(' + Math.min(1, used / LIMIT) + ')';
  }

  function card(it) {
    const el = h('article', 'card item');
    if (seen && seen.size && !seen.has(it.id) && it.device !== myId) el.classList.add('fresh');
    const head = h('div', 'head');
    const main = h('div', 'head-main');
    const meta = h('span', 'meta'); meta.textContent = (it.device === myId ? '이 폰' : '다른 폰') + ' · ' + fmtTime(it.created_at);
    const actions = h('div', 'actions');

    if (it.kind === 'text') {
      head.append(h('span', 'tile blue', icon('text')));
      main.append(meta); head.append(main); el.append(head);
      const t = it.text || '';
      const p = h('p', 'text'); p.textContent = t; el.append(p);
      if (t.length > 220 || t.split('\n').length > 5) {
        p.classList.add('clamp');
        const more = h('button', 'more'); more.type = 'button';
        const lbl = h('span'); lbl.textContent = '펼치기'; more.append(lbl); more.insertAdjacentHTML('beforeend', icon('chev'));
        more.onclick = () => {
          const open = !more.classList.contains('open');
          M.morphHeight(el, () => { p.classList.toggle('clamp', !open); more.classList.toggle('open', open); lbl.textContent = open ? '접기' : '펼치기'; });
        };
        el.append(more);
      }
      const c = h('button', 'pill primary grow'); c.type = 'button';
      c.innerHTML = '<span class="swap"><span class="a">' + icon('copy') + '복사</span><span class="b">' + icon('check') + '복사됨</span></span>';
      c.onclick = async () => {
        const ok = await copyText(t);
        if (!ok) { toast('길게 눌러 직접 복사해 주세요', 'alert'); return; }
        c.classList.add('done'); M.pop(c);
        clearTimeout(c._t); c._t = setTimeout(() => c.classList.remove('done'), 1500);
      };
      actions.append(c);
    } else {
      const thumb = thumbs.get(it.path);
      if (thumb) {
        const img = h('img', 'thumb'); img.alt = it.name || ''; img.src = thumb; img.decoding = 'async';
        img.onclick = () => openViewer(img, it);
        head.append(img);
      } else {
        const kind = /^image\//.test(it.mime || '') ? 'image' : /^video\//.test(it.mime || '') ? 'video' : 'file';
        head.append(h('span', 'tile blue', icon(kind)));
      }
      const n = h('span', 'name'); n.textContent = it.name || '파일';
      meta.textContent = fmtSize(it.size || 0) + ' · ' + meta.textContent;
      main.append(n, meta); head.append(main); el.append(head);
      const isImg = /^image\//.test(it.mime || '');
      if (isImg && navigator.clipboard && window.ClipboardItem) {
        const c = h('button', 'pill primary', '<span class="swap"><span class="a">' + icon('copy') + '복사</span><span class="b">' + icon('check') + '복사됨</span></span>'); c.type = 'button';
        c.onclick = () => copyImage(it, c);
        actions.append(c);
      }
      const s = h('button', isImg ? 'pill' : 'pill primary grow', icon('save') + '저장'); s.type = 'button';
      s.onclick = () => getFile(it, true, s);
      actions.append(s);
      if (/^(image|video)\/|pdf$/.test(it.mime || '')) {
        const o = h('button', 'pill', icon('open') + '열기'); o.type = 'button';
        o.onclick = () => { const img = el.querySelector('.thumb'); img ? openViewer(img, it) : getFile(it, false, o); };
        actions.append(o);
      }
    }
    const del = h('button', 'circle ghost', icon('trash')); del.type = 'button'; del.setAttribute('aria-label', '삭제');
    del.onclick = () => confirmPop(del, '삭제할까요?', '삭제', () => removeItem(it));
    actions.append(del);
    el.append(actions);
    return el;
  }

  // 고르기: 흰 판이 늘어나며 미끄러짐
  function segUpdate(animate) {
    const btns = [...$('seg').querySelectorAll('button')];
    const i = Math.max(0, btns.findIndex((b) => b.dataset.f === filter));
    btns.forEach((b, k) => b.setAttribute('aria-selected', String(k === i)));
    const board = $('segBoard');
    const from = board._i == null ? i : board._i;
    board._i = i;
    board.style.transform = 'translateX(' + (i * 100) + '%)';
    if (animate && from !== i) {
      M.anim(board, [
        { transform: 'translateX(' + (from * 100) + '%) scaleX(1)' },
        { transform: 'translateX(' + ((from + i) * 50) + '%) scaleX(1.22)', offset: .45 },
        { transform: 'translateX(' + (i * 100) + '%) scaleX(1)' },
      ], { duration: 420 });
    }
  }
  $('seg').addEventListener('click', (e) => {
    const b = e.target.closest('button'); if (!b || b.dataset.f === filter) return;
    filter = b.dataset.f; try { localStorage.setItem('drawer.filter', filter); } catch (_) {}
    segUpdate(true); render();
  });

  // ---------- 떠 있는 창 ----------
  // 삭제 확인: 누른 자리에서 커져 나오고, 닫으면 그 자리로 쏙
  // 확인 창: 누른 자리에서 커져 나오고, 닫으면 그 자리로 쏙
  function confirmPop(anchor, question, okLabel, onOk) {
    const r = anchor.getBoundingClientRect();
    const back = h('div', 'backdrop');
    const pop = h('div', 'pop');
    const title = h('div', 'pop-title'); title.textContent = question;
    const row = h('div', 'actions');
    const no = h('button', 'pill', '취소'); no.type = 'button';
    const yes = h('button', 'pill danger'); yes.type = 'button'; yes.textContent = okLabel;
    row.append(no, yes); pop.append(title, row);
    const below = innerHeight - r.bottom > 170;
    const fromLeft = r.right < 260;
    if (fromLeft) pop.style.left = Math.max(12, r.left) + 'px'; else pop.style.right = Math.max(12, innerWidth - r.right) + 'px';
    if (below) pop.style.top = (r.bottom + 6) + 'px'; else pop.style.bottom = (innerHeight - r.top + 6) + 'px';
    pop.style.transformOrigin = (fromLeft ? 'left ' : 'right ') + (below ? 'top' : 'bottom');
    document.body.append(back, pop);
    const shut = [{ opacity: 1, transform: 'scale(1)' }, { opacity: 0, transform: 'scale(.4)' }];
    M.anim(pop, shut.slice().reverse(), { duration: 300 });
    let closed = false;
    const close = () => { if (closed) return; closed = true; back.remove(); M.done(M.anim(pop, shut, { duration: 220 })).then(() => pop.remove()); };
    M.pushLayer(close);
    back.onclick = no.onclick = () => M.closeTop();
    yes.onclick = () => { M.closeTop(); onOk(); };
  }

  // 사진 크게 보기: 작은 사진 자리에서 커져 나오고, 닫으면 그 자리로
  function openViewer(thumb, it) {
    devlog.watch(3000); M.hold(1200);
    const r = thumb.getBoundingClientRect();
    const nw = thumb.naturalWidth || r.width, nh = thumb.naturalHeight || r.height;
    const s = Math.min((innerWidth - 24) / nw, (innerHeight - 170) / nh);
    const w = nw * s, hh = nh * s, x = (innerWidth - w) / 2, y = Math.max(20, (innerHeight - 90 - hh) / 2);
    const shade = h('div', 'viewer-shade');
    const big = h('img', 'viewer-img'); big.src = thumb.src; big.alt = '';
    Object.assign(big.style, { left: x + 'px', top: y + 'px', width: w + 'px', height: hh + 'px' });
    const bar = h('div', 'viewer-bar');
    const save = h('button', 'pill primary', icon('save') + '저장'); save.type = 'button';
    const x2 = h('button', 'circle', icon('x')); x2.type = 'button'; x2.setAttribute('aria-label', '닫기');
    bar.append(save, x2);
    document.body.append(shade, big, bar);
    const k = Math.max(r.width / w, r.height / hh);
    const fromT = 'translate(' + (r.left + r.width / 2 - k * w / 2 - x) + 'px,' + (r.top + r.height / 2 - k * hh / 2 - y) + 'px) scale(' + k + ')';
    thumb.style.visibility = 'hidden';
    M.anim(big, [{ transform: fromT, opacity: .6 }, { transform: 'none', opacity: 1 }], { duration: 380 });
    M.anim(shade, [{ opacity: 0 }, { opacity: 1 }], { duration: 300 });
    M.anim(bar, [{ opacity: 0, transform: 'translateY(30px)' }, { opacity: 1, transform: 'none' }], { duration: 360, delay: 120, fill: 'backwards' });
    let closed = false;
    const close = () => {
      if (closed) return; closed = true;
      const r2 = thumb.isConnected ? thumb.getBoundingClientRect() : r;
      const k2 = Math.max(r2.width / w, r2.height / hh);
      const toT = 'translate(' + (r2.left + r2.width / 2 - k2 * w / 2 - x) + 'px,' + (r2.top + r2.height / 2 - k2 * hh / 2 - y) + 'px) scale(' + k2 + ')';
      M.anim(shade, [{ opacity: 1 }, { opacity: 0 }], { duration: 280 });
      M.anim(bar, [{ opacity: 1 }, { opacity: 0, transform: 'translateY(30px)' }], { duration: 220, fill: 'forwards' });
      M.done(M.anim(big, [{ transform: 'none' }, { transform: toT }], { duration: 320 })).then(() => {
        thumb.style.visibility = ''; shade.remove(); big.remove(); bar.remove();
      });
    };
    M.pushLayer(close);
    shade.onclick = big.onclick = x2.onclick = () => M.closeTop();
    save.onclick = () => getFile(it, true, save);
  }

  // 개발자 기록 창 (제목 5번 누르기): 아래에서 올라오고 아래로 내려감
  function bindDev() {
    let taps = [];
    $('title').addEventListener('click', () => {
      const t = performance.now(); taps = taps.filter((x) => t - x < 2000); taps.push(t);
      if (taps.length < 5) return; taps = [];
      const back = h('div', 'backdrop dim');
      const sheet = h('div', 'sheet');
      const pre = h('pre'); pre.textContent = devlog.text();
      const row = h('div', 'actions');
      const cp = h('button', 'pill primary grow', '<span class="swap"><span class="a">' + icon('copy') + '기록 복사</span><span class="b">' + icon('check') + '복사됨</span></span>'); cp.type = 'button';
      const x = h('button', 'circle', icon('x')); x.type = 'button'; x.setAttribute('aria-label', '닫기');
      row.append(cp, x); sheet.append(pre, row);
      document.body.append(back, sheet);
      M.anim(sheet, [{ transform: 'translateY(100%)' }, { transform: 'none' }], { duration: 380 });
      M.anim(back, [{ opacity: 0 }, { opacity: 1 }], { duration: 300 });
      let closed = false;
      const close = () => {
        if (closed) return; closed = true;
        M.done(M.anim(back, [{ opacity: 1 }, { opacity: 0 }], { duration: 260 })).then(() => back.remove());
        M.done(M.anim(sheet, [{ transform: 'none' }, { transform: 'translateY(100%)' }], { duration: 300 })).then(() => sheet.remove());
      };
      M.pushLayer(close);
      back.onclick = x.onclick = () => M.closeTop();
      cp.onclick = async () => { if (await copyText(pre.textContent)) { cp.classList.add('done'); M.pop(cp); } };
    });
  }
  bindDev();

  // ---------- 동작 ----------
  // 붙여넣기 칸은 contenteditable(사진도 받음). 나머지 코드는 input.value 로 글자만 다룬다
  const editor = $('input');
  const input = {
    get value() { return (editor.innerText || '').replace(/\u00a0/g, ' ').replace(/\n$/, ''); },
    set value(v) { editor.textContent = v; markFilled(); },
    focus(o) {
      editor.focus(o);
      try { const r = document.createRange(); r.selectNodeContents(editor); r.collapse(false); const sel = getSelection(); sel.removeAllRanges(); sel.addRange(r); } catch (_) {}
    },
  };
  function markFilled() { editor.closest('.field').classList.toggle('filled', !!editor.textContent.trim()); }
  // 보낼 파일 미리보기: 클립보드 · + · 칸에 붙여넣기로 고른 파일은 칸 안에 먼저 보이고, 보내기를 눌러야 올라간다
  let pending = [];
  function syncSend() { $('sendBtn').classList.toggle('ready', !!input.value.trim() || pending.length > 0); }
  editor.addEventListener('input', () => { sweepImages(); markFilled(); syncSend(); try { localStorage.setItem('drawer.draft', input.value); } catch (_) {} });
  // 칸에 붙여넣기: 사진 · 파일은 미리보기로, 글자는 서식 없이
  editor.addEventListener('paste', (e) => {
    const dt = e.clipboardData; if (!dt) return;
    const fs = Array.from(dt.files || []);
    e.preventDefault();
    if (fs.length) { addPending(fs); return; }
    const t = dt.getData('text/plain');
    if (t) document.execCommand('insertText', false, t);
  });
  // 키보드(삼성 · Gboard)의 클립보드 내역에서 사진을 고르면 오는 길
  editor.addEventListener('beforeinput', (e) => {
    const fs = Array.from((e.dataTransfer && e.dataTransfer.files) || []);
    if (fs.length) { e.preventDefault(); addPending(fs); }
  });
  editor.addEventListener('drop', (e) => {
    const fs = Array.from((e.dataTransfer && e.dataTransfer.files) || []);
    if (fs.length) { e.preventDefault(); addPending(fs); }
  });
  // 그래도 칸 안에 그림이 끼어들면 꺼내서 미리보기로 옮긴다
  function sweepImages() {
    editor.querySelectorAll('img').forEach(async (img) => {
      const src = img.getAttribute('src') || ''; img.remove();
      try {
        const b = await (await fetch(src)).blob();
        if (!/^image\//.test(b.type)) throw new Error('not image');
        addPending([new File([b], clipName(b.type), { type: b.type })]);
      } catch (_) { toast('그 사진은 넣지 못했어요. + 로 골라 주세요', 'alert'); }
    });
  }
  try { input.value = localStorage.getItem('drawer.draft') || ''; } catch (_) {}
  markFilled(); syncSend();

  function pendingChip(p) {
    const f = p.file;
    const isImg = /^image\//.test(f.type);
    const el = h('div', isImg ? 'chip chip-img' : 'chip');
    const x = h('button', 'chip-x', icon('x')); x.type = 'button'; x.setAttribute('aria-label', (f.name || '파일') + ' 빼기');
    x.onclick = () => removePending(p);
    const fallback = () => {
      el.className = 'chip'; el.textContent = '';
      el.insertAdjacentHTML('beforeend', '<span class="tile blue">' + icon(isImg ? 'image' : /^video\//.test(f.type) ? 'video' : 'file') + '</span>');
      const info = h('span', 'chip-info');
      const n = h('span', 'chip-name'); n.textContent = f.name || '파일';
      const z = h('span', 'chip-size'); z.textContent = fmtSize(f.size);
      info.append(n, z); el.append(info, x);
    };
    if (isImg) {
      p.url = URL.createObjectURL(f);
      const img = h('img'); img.alt = f.name || ''; img.src = p.url; img.onerror = fallback;
      el.append(img, x);
    } else fallback();
    return el;
  }
  function showPending() {
    const card = $('pending').closest('.card');
    M.morphHeight(card, () => { $('pending').hidden = !pending.length && !$('pending').children.length; M.reconcile($('pending'), pending.map((p) => p.el), { always: true }); });
    if (!pending.length) setTimeout(() => { if (!pending.length) $('pending').hidden = true; }, 300);
    syncSend();
  }
  function addPending(files) {
    let added = 0;
    for (const f of files) {
      if (f.size > MAX) { toast((f.name || '파일') + ' · 200MB까지만 돼요', 'alert'); continue; }
      const p = { file: f }; p.el = pendingChip(p); pending.push(p); added++;
    }
    if (added) { showPending(); M.pop($('sendBtn')); }
  }
  function removePending(p) {
    pending = pending.filter((q) => q !== p);
    if (p.url) setTimeout(() => URL.revokeObjectURL(p.url), 400);
    showPending();
  }
  function takePending() {
    const files = pending.map((p) => p.file);
    pending.forEach((p) => { if (p.url) setTimeout(() => URL.revokeObjectURL(p.url), 400); });
    pending = []; showPending();
    return files;
  }

  // 글자 하나를 서랍에 넣음. 성공하면 true
  async function sendValue(v) {
    const { data, error } = await sb.from('items').insert({ drawer_id: drawer, kind: 'text', text: v, device: myId }).select().single();
    if (error) return false;
    if (!items.some((i) => i.id === data.id)) items.unshift(data);
    if (filter === 'file') { filter = 'all'; segUpdate(true); }
    render();
    return true;
  }
  $('sendBtn').onclick = async () => {
    const btn = $('sendBtn');
    const v = input.value;
    if (!v.trim() && !pending.length) { M.anim(btn, [{ transform: 'translateX(0)' }, { transform: 'translateX(-5px)' }, { transform: 'translateX(5px)' }, { transform: 'translateX(0)' }], { duration: 260 }); return; }
    btn.disabled = true;
    if (v.trim()) {
      const ok = await sendValue(v);
      if (!ok) { btn.disabled = false; toast('못 보냈어요. 다시 눌러주세요', 'alert'); return; }
      input.value = ''; try { localStorage.removeItem('drawer.draft'); } catch (_) {}
    }
    M.pop(btn);
    const files = pending.length ? takePending() : [];
    syncSend(); btn.disabled = false;
    if (files.length) await uploadFiles(files);
  };

  // 클립보드에서 넣기: 사진은 칸 안 미리보기로, 글자는 칸에 (보내기는 직접)
  function putText(t) {
    input.value = input.value.trim() ? input.value + '\n' + t : t;
    syncSend(); input.focus({ preventScroll: true });
    try { localStorage.setItem('drawer.draft', input.value); } catch (_) {}
    M.pop($('sendBtn'));
  }
  function clipName(type) {
    const d = new Date(), z = (n) => String(n).padStart(2, '0');
    const ext = (type.split('/')[1] || 'png').replace('jpeg', 'jpg').replace(/[^a-z0-9]/g, '');
    return '클립보드 ' + (d.getMonth() + 1) + '-' + d.getDate() + ' ' + z(d.getHours()) + z(d.getMinutes()) + z(d.getSeconds()) + '.' + ext;
  }
  $('clipBtn').onclick = async () => {
    const cb = navigator.clipboard;
    if (!cb) { toast('이 브라우저는 클립보드를 못 읽어요', 'alert'); return; }
    try {
      if (cb.read) {
        const files = []; let text = '';
        for (const it of await cb.read()) {
          const img = it.types.find((t) => t.startsWith('image/'));
          if (img) { const b = await it.getType(img); files.push(new File([b], clipName(img), { type: img })); continue; }
          if (it.types.includes('text/plain')) text += await (await it.getType('text/plain')).text();
        }
        if (files.length) { addPending(files); return; }
        if (text.trim()) { putText(text); return; }
      } else {
        const t = await cb.readText();
        if (t && t.trim()) { putText(t); return; }
      }
      toast('클립보드가 비어 있어요', 'alert');
    } catch (e) {
      toast(e && e.name === 'NotAllowedError' ? '클립보드 보기를 허용해 주세요' : '클립보드를 읽지 못했어요', 'alert');
    }
  };

  $('fileBtn').onclick = () => $('fileInput').click();
  $('fileInput').onchange = (e) => { const fs = Array.from(e.target.files || []); e.target.value = ''; addPending(fs); };
  // 칸에 길게 눌러 붙여넣기 했을 때 사진 · 파일이 섞여 오면 미리보기로
  document.addEventListener('paste', (e) => {
    if (!me || e.target === editor || editor.contains(e.target)) return;
    const fs = Array.from((e.clipboardData && e.clipboardData.files) || []);
    if (fs.length) { e.preventDefault(); addPending(fs); }
  });

  // 새 파일이 들어갈 자리가 없으면 가장 오래된 파일부터 지움
  async function makeRoom(need) {
    const { data, error } = await sb.from('items').select('id,path,parts,size').eq('drawer_id', drawer).eq('kind', 'file').order('created_at', { ascending: true });
    if (error) throw error;
    let total = data.reduce((s, r) => s + (r.size || 0), 0), removed = 0;
    for (const r of data) {
      if (total + need <= LIMIT) break;
      await sb.storage.from(BUCKET).remove(partPaths(r));
      const del = await sb.from('items').delete().eq('id', r.id);
      if (del.error) throw del.error;
      items = items.filter((i) => i.id !== r.id);
      total -= r.size || 0; removed++;
    }
    if (removed) render();
    return removed;
  }

  function uploadRow(file) {
    const row = h('div', 'up');
    row.innerHTML = '<span class="tile blue">' + icon(/^image\//.test(file.type) ? 'image' : /^video\//.test(file.type) ? 'video' : 'file') + '</span>';
    const main = h('div', 'up-main');
    const name = h('div', 'up-name'); name.textContent = file.name;
    const bar = h('div', 'bar wait'); const fill = h('i'); bar.append(fill);
    main.append(name, bar);
    const val = h('span', 'up-val'); val.textContent = fmtSize(file.size);
    row.append(main, val);
    $('uploads').append(row); M.growIn(row);
    return {
      progress(i, n) { if (n > 1) { bar.classList.remove('wait'); fill.style.transform = 'scaleX(' + (i / n) + ')'; val.textContent = (i + 1) + '/' + n; } },
      end() { bar.classList.remove('wait'); fill.style.transform = 'scaleX(1)'; setTimeout(() => M.shrinkOut(row), 350); },
      fail() { M.shrinkOut(row); },
    };
  }

  async function uploadFiles(files) {
    let cleaned = 0, bad = 0;
    for (const file of files) {
      if (file.size > MAX) { toast(file.name + ' · 200MB까지만 돼요', 'alert'); bad++; continue; }
      const ui = uploadRow(file);
      try { cleaned += await makeRoom(file.size); }
      catch (e) { ui.fail(); toast('저장 공간을 정리하지 못했어요', 'alert'); return false; }
      const e2 = ext(file.name);
      const path = drawer + '/' + uid() + (e2 ? '.' + e2 : ''); // 한글 파일명은 경로에서 거부돼서 영문 경로 + 원래 이름은 표에
      const mime = file.type || 'application/octet-stream';
      const parts = Math.max(1, Math.ceil(file.size / CHUNK));
      const paths = partPaths({ path, parts });
      const doneP = [];
      let failed = false;
      for (let i = 0; i < parts; i++) {
        ui.progress(i, parts);
        const body = parts > 1 ? file.slice(i * CHUNK, (i + 1) * CHUNK) : file;
        const up = await sb.storage.from(BUCKET).upload(paths[i], body, { contentType: parts > 1 ? 'application/octet-stream' : mime, upsert: false });
        if (up.error) { failed = true; break; }
        doneP.push(paths[i]);
      }
      if (!failed) {
        const { data, error } = await sb.from('items').insert({ drawer_id: drawer, kind: 'file', name: file.name || '파일', size: file.size, mime, path, parts, device: myId }).select().single();
        if (error) failed = true;
        else {
          ui.end();
          if (!items.some((i) => i.id === data.id)) items.unshift(data);
          await loadThumbs();
          if (filter === 'text') { filter = 'all'; segUpdate(true); }
          render();
        }
      }
      if (failed) { if (doneP.length) await sb.storage.from(BUCKET).remove(doneP); ui.fail(); toast(file.name + ' · 올리지 못했어요', 'alert'); bad++; }
    }
    if (cleaned) toast('오래된 파일 ' + cleaned + '개를 지웠어요', 'trash');
    return bad === 0;
  }

  async function getFile(it, asDownload, btn) {
    btn.disabled = true;
    const win = asDownload ? null : window.open('', '_blank'); // 사파리는 기다린 뒤 여는 새 창을 막아서 먼저 열어 둠
    try {
      let url;
      if ((it.parts || 1) > 1) {
        const pieces = [];
        const paths = partPaths(it);
        for (let i = 0; i < paths.length; i++) {
          const { data, error } = await sb.storage.from(BUCKET).download(paths[i]);
          if (error) throw error;
          pieces.push(data);
        }
        url = URL.createObjectURL(new Blob(pieces, { type: it.mime || 'application/octet-stream' }));
        setTimeout(() => URL.revokeObjectURL(url), 5 * 60 * 1000);
      } else {
        const { data, error } = await sb.storage.from(BUCKET).createSignedUrl(it.path, 600, asDownload ? { download: it.name || true } : undefined);
        if (error) throw error;
        url = data.signedUrl;
      }
      if (win) win.location.href = url;
      else { const a = document.createElement('a'); a.href = url; if ((it.parts || 1) > 1) a.download = it.name || 'file'; document.body.appendChild(a); a.click(); a.remove(); }
    } catch (e) {
      if (win) win.close();
      toast('파일을 가져오지 못했어요', 'alert');
    }
    btn.disabled = false;
  }

  // 받은 사진을 클립보드로: 다른 앱에 바로 붙여넣을 수 있게. 브라우저는 PNG만 받아서 PNG로 바꿔 넣는다.
  // ClipboardItem에 Promise를 넘겨야 누른 순간의 허락이 유지된다(받아 오는 동안 기다려도 됨)
  async function toPng(blob) {
    if (blob.type === 'image/png') return blob;
    const bmp = await createImageBitmap(blob);
    const c = document.createElement('canvas'); c.width = bmp.width; c.height = bmp.height;
    c.getContext('2d').drawImage(bmp, 0, 0);
    return await new Promise((r, j) => c.toBlob((b) => (b ? r(b) : j(new Error('png'))), 'image/png'));
  }
  async function copyImage(it, btn) {
    btn.disabled = true;
    const png = (async () => {
      const parts = [];
      for (const p of partPaths(it)) { const { data, error } = await sb.storage.from(BUCKET).download(p); if (error) throw error; parts.push(data); }
      return toPng(new Blob(parts, { type: it.mime || 'image/png' }));
    })();
    try {
      await navigator.clipboard.write([new ClipboardItem({ 'image/png': png })]);
      btn.classList.add('done'); M.pop(btn);
      clearTimeout(btn._t); btn._t = setTimeout(() => btn.classList.remove('done'), 1500);
    } catch (e) {
      toast(/heic|heif/i.test(it.mime || '') ? '이 사진 형식은 복사가 안 돼요. 저장을 써주세요' : '사진을 복사하지 못했어요', 'alert');
    }
    btn.disabled = false;
  }

  async function removeItem(it) {
    items = items.filter((i) => i.id !== it.id);
    setTimeout(render, 230); // 확인 창이 닫힌 뒤 칸이 쏙
    if (it.kind === 'file' && it.path) await sb.storage.from(BUCKET).remove(partPaths(it));
    const { error } = await sb.from('items').delete().eq('id', it.id);
    if (error) { toast('삭제하지 못했어요', 'alert'); load(); }
  }

  // ---------- 처음 화면 · 연결 관리 ----------
  $('joinForm').onsubmit = (e) => {
    e.preventDefault();
    const o = parseJoin($('joinInput').value);
    if (!o) { toast('연결 링크나 코드를 확인해 주세요', 'alert'); M.anim($('joinForm'), [{ transform: 'translateX(0)' }, { transform: 'translateX(-6px)' }, { transform: 'translateX(6px)' }, { transform: 'translateX(0)' }], { duration: 280 }); return; }
    if (o.u && !hasFileCfg) ls.set('drawer.cfg', JSON.stringify({ u: o.u, k: o.k }));
    tryConnect('join', o.c, $('joinBtn'));
  };
  $('newBtn').onclick = () => {
    if (getCfg()) { tryConnect('create', null, $('newBtn')); return; }
    const card = $('newCard'), form = $('newForm');
    M.morphHeight(card, () => { form.hidden = !form.hidden; $('newBtn').classList.toggle('open', !form.hidden); });
  };
  $('createBtn').onclick = () => {
    const u = $('cfgUrl').value.trim().replace(/\/+$/, ''), k = $('cfgKey').value.trim();
    if (!/^https:\/\/.+/.test(u) || k.length < 20) { toast('주소와 키를 확인해 주세요', 'alert'); return; }
    ls.set('drawer.cfg', JSON.stringify({ u, k })); sb = null;
    tryConnect('create', null, $('createBtn'));
  };

  // 다른 폰 연결: 아래에서 올라오는 창 (QR + 링크 복사)
  $('shareBtn').onclick = () => {
    devlog.watch(3000); M.hold(1200);
    const link = joinLink();
    const back = h('div', 'backdrop dim');
    const sheet = h('div', 'sheet');
    const title = h('div', 'sheet-title'); title.textContent = '다른 폰 연결';
    const qr = h('div', 'qr');
    try { const q = qrcode(0, 'M'); q.addData(link); q.make(); qr.innerHTML = q.createSvgTag({ cellSize: 4, margin: 0, scalable: true }); } catch (_) { qr.hidden = true; }
    const row = h('div', 'actions');
    const cp = h('button', 'pill primary grow', '<span class="swap"><span class="a">' + icon('link') + '링크 복사</span><span class="b">' + icon('check') + '복사됨</span></span>'); cp.type = 'button';
    const x = h('button', 'circle', icon('x')); x.type = 'button'; x.setAttribute('aria-label', '닫기');
    // 카메라 · 긴 링크가 불편한 기기(크레마 등): 10분짜리 6자리 번호
    const pinBtn = h('button', 'pill', '6자리 번호로 연결'); pinBtn.type = 'button';
    const pinBox = h('div', 'pin-box'); pinBox.hidden = true;
    pinBtn.onclick = async () => {
      pinBtn.disabled = true;
      const r = await sb.rpc('make_pin');
      pinBtn.disabled = false;
      if (r.error || !r.data || !r.data.pin) { toast('번호를 만들지 못했어요. setup.sql을 다시 실행해 주세요', 'alert'); return; }
      const pin = r.data.pin, until = Date.now() + (r.data.expires_in || 600) * 1000;
      const digits = h('div', 'pin-digits'); digits.textContent = pin.slice(0, 3) + ' ' + pin.slice(3);
      const left = h('div', 'pin-left');
      pinBox.textContent = ''; pinBox.append(digits, left);
      const tick = () => {
        const s = Math.max(0, Math.round((until - Date.now()) / 1000));
        left.textContent = s ? Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0') + ' 동안 쓸 수 있어요' : '시간이 지났어요. 다시 눌러 주세요';
        if (s && pinBox.isConnected) setTimeout(tick, 1000);
      };
      tick();
      M.morphHeight(sheet, () => { qr.hidden = true; pinBox.hidden = false; pinBtn.textContent = '새 번호 받기'; });
      M.pop(digits);
    };
    row.append(cp, x); sheet.append(title, qr, pinBox, pinBtn, row);
    document.body.append(back, sheet);
    M.anim(sheet, [{ transform: 'translateY(100%)' }, { transform: 'none' }], { duration: 380 });
    M.anim(back, [{ opacity: 0 }, { opacity: 1 }], { duration: 300 });
    let closed = false;
    const close = () => {
      if (closed) return; closed = true;
      M.done(M.anim(back, [{ opacity: 1 }, { opacity: 0 }], { duration: 260 })).then(() => back.remove());
      M.done(M.anim(sheet, [{ transform: 'none' }, { transform: 'translateY(100%)' }], { duration: 300 })).then(() => sheet.remove());
    };
    M.pushLayer(close);
    back.onclick = x.onclick = () => M.closeTop();
    cp.onclick = async () => { if (await copyText(link)) { cp.classList.add('done'); M.pop(cp); clearTimeout(cp._t); cp._t = setTimeout(() => cp.classList.remove('done'), 1500); } };
  };

  $('leaveBtn').onclick = () => confirmPop($('leaveBtn').querySelector('.tile'), '이 폰 연결을 끊을까요?', '끊기', async () => {
    ls.set('drawer.code', null);
    if (channel) { sb.removeChannel(channel); channel = null; }
    try { await sb.auth.signOut(); } catch (_) {}
    drawer = null; resetList(); closeAcct();
    showStart();
  });

  // ---------- 계정 (선택) ----------
  // 로그인하면 폰을 바꾸거나 앱 정보가 지워져도 계정으로 내 서랍을 되찾음. 코드(QR) 연결은 그대로.
  const isAnon = (u) => !u || u.is_anonymous || !u.email;
  async function sessionUser() { try { client(); return (await sb.auth.getSession()).data.session?.user || null; } catch (_) { return null; } }
  function authMsg(e) {
    const m = (e && e.message) || '';
    if (/not confirmed/i.test(m)) return '메일함에서 확인을 먼저 눌러주세요';
    if (/invalid login/i.test(m)) return '이메일이나 비밀번호가 맞지 않아요';
    if (/already registered|already exists/i.test(m)) return '이미 있는 계정이에요. 로그인을 눌러주세요';
    if (/at least|password.*(short|weak)|weak password/i.test(m)) return '비밀번호는 6자 넘게 해주세요';
    if (/rate limit|too many/i.test(m)) return '메일을 너무 자주 보냈어요. 잠시 뒤에 해주세요';
    if (/valid email|invalid.*email/i.test(m)) return '이메일 주소를 확인해 주세요';
    if (/signups not allowed|signup.*disabled/i.test(m)) return 'Supabase에서 가입이 꺼져 있어요';
    return errMsg(e);
  }
  // 로그인 뒤: 계정에 서랍이 있으면 그 서랍으로, 없으면 이 폰 서랍을 계정에 붙이고, 그것도 없으면 새로 만듦
  async function afterLogin() {
    const m = await sb.rpc('my_drawer'); if (m.error) throw m.error;
    if (m.data && m.data.drawer) {
      drawer = m.data.drawer; if (m.data.code) ls.set('drawer.code', m.data.code);
    } else if (ls.get('drawer.code')) {
      const j = await sb.rpc('join_drawer', { code: ls.get('drawer.code') }); if (j.error) throw j.error; drawer = j.data;
    } else {
      const c = await sb.rpc('create_drawer'); if (c.error) throw c.error; drawer = c.data.drawer; ls.set('drawer.code', c.data.code);
    }
  }
  function resetList() { me = null; items = []; seen = null; cards.clear(); $('list').textContent = ''; $('list')._ready = false; if (channel && sb) { sb.removeChannel(channel); channel = null; } }

  function field(id, type, label, ac) {
    const f = h('div', 'field');
    const i = h('input'); i.id = id; i.type = type; i.placeholder = ' '; i.autocomplete = ac; i.setAttribute('autocapitalize', 'off'); i.spellcheck = false;
    const l = h('label'); l.htmlFor = id; l.textContent = label;
    f.append(i, l); return { f, i };
  }
  function buildAcct(box, user) {
    box.textContent = '';
    if (!isAnon(user)) {
      const out = h('button', 'pill', icon('out') + '로그아웃'); out.type = 'button';
      out.onclick = () => confirmPop(out, '로그아웃할까요?', '로그아웃', async () => {
        try { await sb.auth.signOut(); } catch (_) {}
        ls.set('drawer.code', null); drawer = null; resetList(); closeAcct(); showStart();
      });
      box.append(out); return;
    }
    const e = field(box.id + 'Email', 'email', '이메일', 'username');
    const p = field(box.id + 'Pw', 'password', '비밀번호', 'current-password');
    const row = h('div', 'actions');
    const join = h('button', 'pill', '계정 만들기'); join.type = 'button';
    const login = h('button', 'pill primary grow', '로그인'); login.type = 'button';
    row.append(join, login);
    box.append(e.f, p.f, row);
    const read = () => {
      const email = e.i.value.trim(), pw = p.i.value;
      if (!/^\S+@\S+\.\S+$/.test(email)) { toast('이메일 주소를 확인해 주세요', 'alert'); return null; }
      if (pw.length < 6) { toast('비밀번호는 6자 넘게 해주세요', 'alert'); return null; }
      return { email, pw };
    };
    login.onclick = async () => {
      const v = read(); if (!v) return;
      login.disabled = join.disabled = true;
      try {
        client();
        const r = await sb.auth.signInWithPassword({ email: v.email, password: v.pw }); if (r.error) throw r.error;
        const before = drawer;
        await afterLogin();
        toast('로그인했어요', 'check');
        closeAcct();
        if (before !== drawer) resetList();
        enter(); refreshAcct();
      } catch (err) { toast(authMsg(err), 'alert'); }
      login.disabled = join.disabled = false;
    };
    join.onclick = async () => {
      const v = read(); if (!v) return;
      login.disabled = join.disabled = true;
      try {
        client();
        const r = await sb.auth.signUp({ email: v.email, password: v.pw, options: { emailRedirectTo: location.origin + location.pathname } });
        if (r.error) throw r.error;
        if (r.data.user && r.data.user.identities && r.data.user.identities.length === 0) toast('이미 있는 계정이에요. 로그인을 눌러주세요', 'alert');
        else if (r.data.session) { const before = drawer; await afterLogin(); toast('계정을 만들었어요', 'check'); closeAcct(); if (before !== drawer) resetList(); enter(); refreshAcct(); }
        else toast('메일함에서 확인을 누른 뒤 로그인하세요', 'check');
      } catch (err) { toast(authMsg(err), 'alert'); }
      login.disabled = join.disabled = false;
    };
  }
  function toggleAcct(row, box) {
    const card = row.closest('.card');
    M.morphHeight(card, () => { box.hidden = !box.hidden; row.classList.toggle('open', !box.hidden); });
    if (!box.hidden) { const i = box.querySelector('input'); if (i) i.focus({ preventScroll: true }); }
  }
  function closeAcct() {
    [['acctRowStart', 'acctStart'], ['acctRow', 'acctMain']].forEach(([r, b]) => { $(b).hidden = true; $(r).classList.remove('open'); });
  }
  async function refreshAcct() {
    const u = await sessionUser();
    const v = $('acctValue');
    v.textContent = isAnon(u) ? '로그인 안 함' : u.email;
    v.classList.toggle('muted', isAnon(u));
    if ($('acctMain').hidden) buildAcct($('acctMain'), u);
  }
  $('acctRowStart').onclick = () => { if ($('acctStart').hidden) buildAcct($('acctStart'), null); toggleAcct($('acctRowStart'), $('acctStart')); };
  $('acctRow').onclick = async () => { if ($('acctMain').hidden) buildAcct($('acctMain'), await sessionUser()); toggleAcct($('acctRow'), $('acctMain')); };

  // ---------- 공유로 받기 (안드로이드: 다른 앱의 공유 → 폰 서랍) ----------
  // sw.js가 받아 둔 글자 · 파일을 서랍에 연결된 뒤 넣는다. 넣은 것만 지워서, 실패하면 다음에 다시 시도.
  let sharing = false;
  async function consumeShared() {
    if (sharing || !drawer || !('caches' in window)) return;
    sharing = true;
    try {
      const cache = await caches.open('share-inbox');
      const metas = (await cache.keys()).filter((r) => r.url.endsWith('-meta'));
      for (const k of metas) {
        const meta = await (await cache.match(k)).json();
        if (meta.text && !meta.textDone) {
          if (!(await sendValue(meta.text))) throw new Error('text');
          meta.textDone = true; await cache.put(k, new Response(JSON.stringify(meta)));
        }
        const files = [];
        for (const f of meta.files) { const r = await cache.match(f.key); if (r) files.push(new File([await r.blob()], f.name, { type: f.type })); }
        if (files.length && !(await uploadFiles(files))) throw new Error('files');
        for (const f of meta.files) await cache.delete(f.key);
        await cache.delete(k);
        toast('공유받은 걸 넣었어요', 'check');
      }
    } catch (_) { toast('공유받은 걸 넣지 못했어요. 다시 열면 다시 해볼게요', 'alert'); }
    sharing = false;
    if (/[?&]shared=1/.test(location.search)) history.replaceState(null, '', location.pathname + location.hash);
  }
  if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});

  // ---------- 자동 복사 앱 (안드로이드 APK · 윈도우 EXE) ----------
  // 앱이 뒤에서 대기하다 받은 걸 바로 클립보드에 넣는다. 연결은 phonedrawer://join?d=… 로 넘긴다
  // (dev: 이 기기의 웹앱이 보낸 건 같은 기기 앱이 다시 복사하지 않게)
  $('appsRow').onclick = () => {
    const card = $('appsRow').closest('.card'), box = $('appsBox');
    const ua = navigator.userAgent;
    $('getApk').hidden = /Windows/.test(ua) && !/Android/.test(ua);
    $('getExe').hidden = /Android|iPhone|iPad/.test(ua);
    M.morphHeight(card, () => { box.hidden = !box.hidden; $('appsRow').classList.toggle('open', !box.hidden); });
  };
  $('linkApp').onclick = () => {
    const c = getCfg(); if (!c || !ls.get('drawer.code')) { toast('먼저 서랍에 연결해 주세요', 'alert'); return; }
    const link = 'phonedrawer://join?d=' + b64e(JSON.stringify({ u: c.u, k: c.k, c: ls.get('drawer.code'), dev: myId }));
    let left = false;
    const onHide = () => { if (document.hidden) left = true; };
    document.addEventListener('visibilitychange', onHide);
    location.href = link;
    setTimeout(() => {
      document.removeEventListener('visibilitychange', onHide);
      if (!left) toast('앱이 안 열리면 먼저 앱을 받아 설치해 주세요', 'alert');
    }, 1800);
  };

  // ---------- 시작 ----------
  (function boot() {
    const m = /#join=([\w-]+)/.exec(location.hash);
    if (m) {
      history.replaceState(null, '', location.pathname + location.search); // 코드가 주소창 기록에 남지 않게
      const o = parseJoin('#join=' + m[1]);
      if (o) { if (o.u && !hasFileCfg) ls.set('drawer.cfg', JSON.stringify({ u: o.u, k: o.k })); tryConnect('join', o.c); return; }
    }
    const code = ls.get('drawer.code');
    if (code && getCfg()) { tryConnect('join', code); return; }
    if (getCfg()) {
      sessionUser().then(async (u) => {
        if (isAnon(u)) { showStart(); return; }
        try { await afterLogin(); enter(); } catch (e) { toast(errMsg(e), 'alert'); showStart(); }
      });
      return;
    }
    showStart();
  })();
})();
