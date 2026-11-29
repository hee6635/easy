// 선 아이콘 한 종류로 통일 (24칸 · 1.8 굵기). 새 아이콘도 여기에 같은 방식으로.
(function () {
  const P = {
    plus: '<path d="M12 6.5v11M6.5 12h11"/>',
    up: '<path d="M12 18.5V6M6.5 11.5 12 6l5.5 5.5"/>',
    copy: '<rect x="8.5" y="8.5" width="11" height="11" rx="2.5"/><path d="M5 15.5V7a2 2 0 0 1 2-2h8.5"/>',
    check: '<path d="m5.5 12.5 4.2 4.2 8.8-9"/>',
    save: '<path d="M12 4.5v10.5M7.5 10.5 12 15l4.5-4.5M5 19.5h14"/>',
    open: '<path d="M14 5h5v5M19 5l-7.5 7.5M17 14v3.5a2 2 0 0 1-2 2H6.5a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2H10"/>',
    trash: '<path d="M4.5 7h15M9.5 7V5h5v2M6.5 7l1 12.5h9l1-12.5"/>',
    text: '<path d="M6 7h12M6 12h12M6 17h7.5"/>',
    file: '<path d="M7 3.5h6.5L18 8v12.5H7z"/><path d="M13 3.5V8h5"/>',
    image: '<rect x="4" y="5" width="16" height="14" rx="2.5"/><circle cx="9" cy="10" r="1.6"/><path d="m4.5 17 4.5-4.5 3.5 3.5 2.5-2.5 4.5 4.5"/>',
    video: '<rect x="3.5" y="6" width="12" height="12" rx="2.5"/><path d="m15.5 10.5 5-3v9l-5-3"/>',
    chev: '<path d="m6.5 9.5 5.5 5.5 5.5-5.5"/>',
    x: '<path d="M6.5 6.5l11 11M17.5 6.5l-11 11"/>',
    cloud: '<path d="M7.5 18.5h9.5a4 4 0 0 0 .5-7.97A5.5 5.5 0 0 0 7 11a3.75 3.75 0 0 0 .5 7.5z"/>',
    out: '<path d="M14 4.5h4.5v15H14M10 8l-4 4 4 4M6 12h9"/>',
    alert: '<circle cx="12" cy="12" r="8.5"/><path d="M12 8v4.5M12 15.8v.2"/>',
    inbox: '<path d="M4 13.5 6.5 5.5h11l2.5 8v5H4z"/><path d="M4 13.5h4.5l1 2h5l1-2H20"/>',
    link: '<path d="M10.5 13.5a4 4 0 0 0 5.66 0l2.84-2.84a4 4 0 0 0-5.66-5.66l-1.2 1.2"/><path d="M13.5 10.5a4 4 0 0 0-5.66 0L5 13.34A4 4 0 0 0 10.66 19l1.2-1.2"/>',
    clip: '<path d="M9 4.5H7.5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h9a2 2 0 0 0 2-2v-12a2 2 0 0 0-2-2H15"/><rect x="9" y="3" width="6" height="3.2" rx="1.2"/><path d="M9 12.5h6M9 16h4"/>',
    user: '<circle cx="12" cy="8.5" r="3.5"/><path d="M5 19.5a7 7 0 0 1 14 0"/>',
    bug: '<rect x="7" y="8" width="10" height="11" rx="5"/><path d="M12 12v7M4 13h3M17 13h3M5 8l2.5 1.5M19 8l-2.5 1.5M9.5 6.5 9 4.5M14.5 6.5 15 4.5"/>',
  };
  window.icon = (n) => '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + (P[n] || '') + '</svg>';
  document.querySelectorAll('[data-icon]').forEach((e) => e.insertAdjacentHTML('afterbegin', window.icon(e.dataset.icon)));
})();
