// 공통 모션. 원칙: transform · opacity 만 움직인다 (높이는 짧게만 예외).
(function () {
  const EASE = 'cubic-bezier(.2,.9,.25,1)';
  const RM = matchMedia('(prefers-reduced-motion: reduce)');

  function anim(el, kf, o) {
    const opt = Object.assign({ duration: 320, easing: EASE }, o || {});
    if (RM.matches) opt.duration = 1;
    return el.animate(kf, opt);
  }
  const done = (a) => a.finished.catch(() => {});

  // 누르면 눌리고, 떼면 스프링으로 돌아옴 (CSS .pressed)
  document.addEventListener('pointerdown', (e) => {
    const b = e.target.closest('button');
    if (b && !b.disabled) b.classList.add('pressed');
  }, { passive: true });
  const release = () => document.querySelectorAll('.pressed').forEach((b) => b.classList.remove('pressed'));
  ['pointerup', 'pointercancel', 'blur'].forEach((ev) => window.addEventListener(ev, release, { passive: true }));

  function pop(el) {
    return anim(el, [{ transform: 'scale(1)' }, { transform: 'scale(.9)', offset: .3 }, { transform: 'scale(1.06)', offset: .65 }, { transform: 'scale(1)' }], { duration: 420 });
  }

  // 목록 맞추기: 남는 칸은 미끄러져 자리 잡고, 새 칸은 커지며 톡, 없어지는 칸은 줄어들며 쏙.
  function reconcile(box, nodes, o) {
    o = o || {};
    const enter = o.enter || [{ opacity: 0, transform: 'scale(.9)' }, { opacity: 1, transform: 'scale(1)' }];
    const exit = o.exit || [{ opacity: 1, transform: 'scale(1)' }, { opacity: 0, transform: 'scale(.88)' }];
    const cur = [...box.children].filter((c) => !c._leaving);
    const keep = new Set(nodes);
    const bRect = box.getBoundingClientRect();
    const before = new Map(cur.map((c) => [c, c.getBoundingClientRect()]));
    cur.forEach((c) => {
      if (keep.has(c)) return;
      const r = before.get(c);
      c._leaving = true;
      Object.assign(c.style, { position: 'absolute', left: (r.left - bRect.left) + 'px', top: (r.top - bRect.top) + 'px', width: r.width + 'px', margin: '0', pointerEvents: 'none', zIndex: '0' });
      c._exit = anim(c, exit, { duration: 260 });
      done(c._exit).then(() => { if (c._leaving) c.remove(); });
    });
    // 나가던 칸이 바로 다시 들어오면 (고르기를 빠르게 바꿀 때) 나가기를 취소하고 원래 자리로
    nodes.forEach((n) => {
      if (!n._leaving) return;
      n._leaving = false;
      if (n._exit) n._exit.cancel();
      ['position', 'left', 'top', 'width', 'margin', 'pointerEvents', 'zIndex'].forEach((k) => { n.style[k] = ''; });
    });
    nodes.forEach((n) => { if (n.parentNode !== box || n !== box.lastElementChild) box.appendChild(n); });
    let k = 0;
    nodes.forEach((n) => {
      const old = before.get(n);
      if (old) {
        const r = n.getBoundingClientRect();
        const dy = old.top - r.top;
        if (Math.abs(dy) > .5) anim(n, [{ transform: 'translateY(' + dy + 'px)' }, { transform: 'none' }], { duration: 400 });
      } else if (box._ready || o.always) {
        anim(n, enter, { duration: 360, delay: Math.min(k++, 6) * 30, fill: 'backwards' });
      }
    });
    box._ready = true;
  }

  // 높이 스르르 (짧게)
  function morphHeight(el, change, ms) {
    const h0 = el.getBoundingClientRect().height;
    change();
    const h1 = el.getBoundingClientRect().height;
    if (Math.abs(h1 - h0) < 1) return;
    el.style.overflow = 'hidden';
    done(anim(el, [{ height: h0 + 'px' }, { height: h1 + 'px' }], { duration: ms || 320 })).then(() => { el.style.overflow = ''; });
  }
  function growIn(el) {
    const h = el.getBoundingClientRect().height;
    return anim(el, [{ height: '0px', opacity: 0, transform: 'scale(.96)' }, { height: h + 'px', opacity: 1, transform: 'none' }], { duration: 320 });
  }
  function shrinkOut(el) {
    const h = el.getBoundingClientRect().height;
    return done(anim(el, [{ height: h + 'px', opacity: 1 }, { height: '0px', opacity: 0 }], { duration: 300 })).then(() => el.remove());
  }

  // 겹쳐 뜨는 창: 뒤로가기는 가장 위에 보이는 것부터 닫는다
  const layers = [];
  function pushLayer(close) {
    layers.push(close);
    history.pushState({ drawerLayer: layers.length }, '');
  }
  function closeTop() { if (layers.length) history.back(); }
  window.addEventListener('popstate', () => { const c = layers.pop(); if (c) c(); });

  // 창이 열리는 동안 · 열린 직후에는 뒤 작업(다시 그리기)을 미룬다
  let busyUntil = 0;
  const hold = (ms) => { busyUntil = Math.max(busyUntil, performance.now() + ms); };

  window.motion = { EASE, anim, done, pop, reconcile, morphHeight, growIn, shrinkOut, pushLayer, closeTop, hold, get busyUntil() { return busyUntil; } };
})();
