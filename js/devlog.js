// 개발자 기록: 켠 뒤 12초 + 창 열 때 3초 동안 멈춤(프레임 간격 40ms 넘음) · 긴 프레임 이유 · 손가락 닿음/뗌.
// 제목 "폰 서랍"을 빠르게 5번 누르면 열림. 복사 버튼으로 보내주면 됨.
(function () {
  const T0 = performance.now();
  const log = [];
  let until = 12000;
  const now = () => performance.now() - T0;
  const watching = () => now() < until;
  function add(s) { log.push((now() / 1000).toFixed(2) + 's  ' + s); if (log.length > 400) log.shift(); }

  let last = performance.now();
  (function tick(t) {
    if (watching()) { const gap = t - last; if (gap > 40) add('멈춤 ' + gap.toFixed(0) + 'ms'); }
    last = t;
    requestAnimationFrame(tick);
  })(last);

  try {
    new PerformanceObserver((list) => {
      for (const e of list.getEntries()) {
        if (e.duration < 50) continue;
        const end = e.startTime + e.duration;
        const js = (e.scripts || []).reduce((s, x) => s + x.duration, 0);
        const layout = e.styleAndLayoutStart ? end - e.styleAndLayoutStart : 0;
        const who = (e.scripts || []).slice().sort((a, b) => b.duration - a.duration).slice(0, 2)
          .map((x) => (x.sourceFunctionName || x.invoker || '?') + ' ' + x.duration.toFixed(0)).join(', ');
        add('긴 프레임 ' + e.duration.toFixed(0) + 'ms · 계산 ' + js.toFixed(0) + ' · 배치 ' + layout.toFixed(0) + ' · 그 밖 ' + Math.max(0, e.duration - js - layout).toFixed(0) + (who ? ' (' + who + ')' : ''));
      }
    }).observe({ type: 'long-animation-frame', buffered: true });
  } catch (e) { add('long-animation-frame 기록 없음 (이 브라우저 미지원)'); }

  addEventListener('pointerdown', (e) => { if (watching()) add('닿음 ' + (e.target.id || e.target.className || e.target.tagName)); }, { passive: true, capture: true });
  addEventListener('pointerup', () => { if (watching()) add('뗌'); }, { passive: true, capture: true });

  window.devlog = { add, watch(ms) { until = Math.max(until, now() + (ms || 3000)); }, text: () => (navigator.userAgent + '\n' + innerWidth + 'x' + innerHeight + ' @' + devicePixelRatio + '\n\n' + log.join('\n')) };
})();
