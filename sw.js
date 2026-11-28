// 폰 서랍 서비스 워커
// 하는 일은 하나: 안드로이드에서 "공유 → 폰 서랍"으로 온 글자 · 파일을 잠깐 받아 두고 앱을 연다.
// (화면 파일은 저장해 두지 않는다. 그래서 새로 올린 버전이 늘 바로 보인다.)
const INBOX = 'share-inbox';

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method === 'POST' && url.pathname.endsWith('/share')) e.respondWith(receive(e.request));
});

async function receive(req) {
  const back = new URL('./?shared=1', self.registration.scope).href;
  try {
    const form = await req.formData();
    // 제목 · 글 · 주소를 합치되, 다른 칸에 이미 들어 있는 건 빼서 같은 줄이 두 번 들어가지 않게
    const parts = ['title', 'text', 'url'].map((k) => String(form.get(k) || '').trim()).filter(Boolean);
    const text = parts.filter((t, i) => parts.indexOf(t) === i && !parts.some((o, j) => j !== i && o.length > t.length && o.includes(t))).join('\n');
    const files = form.getAll('files').filter((f) => f && typeof f === 'object' && f.size > 0);
    const stamp = Date.now() + '-' + Math.random().toString(36).slice(2, 7);
    const meta = { text, files: files.map((f, i) => ({ key: '/share-inbox/' + stamp + '-' + i, name: f.name || '파일', type: f.type || '' })) };
    const cache = await caches.open(INBOX);
    for (let i = 0; i < files.length; i++) {
      await cache.put(meta.files[i].key, new Response(files[i], { headers: { 'content-type': files[i].type || 'application/octet-stream' } }));
    }
    if (text || files.length) await cache.put('/share-inbox/' + stamp + '-meta', new Response(JSON.stringify(meta), { headers: { 'content-type': 'application/json' } }));
  } catch (_) { /* 받기 실패해도 앱은 연다 */ }
  return Response.redirect(back, 303);
}
