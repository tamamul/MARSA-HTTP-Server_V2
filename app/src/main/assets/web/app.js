(() => {
  'use strict';
  const $ = s => document.querySelector(s);
  history.replaceState(null, '', location.pathname + location.hash);

  const S = { path: '', items: [], V: [], view: localStorage.getItem('marsa_v') || 'grid', sort: 'name', asc: true, filter: 'all', q: '' };
  const list = $('#list');

  const url = (p, o = {}) => `/api/${p}?${new URLSearchParams(o)}`;
  const req = (p, o, m = 'GET') => fetch(url(p, o), { method: m }).then(async r => {
    if (r.status === 401) { showLogin(); throw new Error('login'); }
    if (!r.ok) throw new Error(await r.text() || `Error ${r.status}`);
    return r.json();
  });

  const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const toast = m => {
    const t = $('#toast');
    t.textContent = m;
    t.hidden = false;
    clearTimeout(toast.h);
    toast.h = setTimeout(() => t.hidden = true, 2800);
  };
  const fail = e => { if (e.message !== 'login') toast(e.message || 'Terjadi kesalahan'); };
  const showMsg = m => { list.innerHTML = `<div class="empty">${esc(m)}</div>`; };

  function showLogin(msg) {
    list.className = 'grid';
    list.innerHTML = `<div class="login"><h2>Masukkan PIN</h2><input id="pin" type="password" inputmode="numeric" maxlength="5" autocomplete="off"><div class="err">${esc(msg || '')}</div><button class="btn primary" id="pinok">Masuk</button></div>`;
    const inp = $('#pin');
    const submit = () => fetch('/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: 'pin=' + encodeURIComponent(inp.value)
    }).then(async r => r.ok ? load() : showLogin(await r.text()));

    $('#pinok').onclick = submit;
    inp.oninput = () => {
      inp.value = inp.value.replace(/\D/g, '');
      if (inp.value.length === 5) submit();
    };
    inp.focus();
  }

  function kind(it) {
    if (it.dir) return 'folder';
    const m = String(it.mime || '').toLowerCase().split(';', 1)[0].trim();
    if (m.startsWith('image/')) return 'image';
    if (m.startsWith('video/')) return 'video';
    if (m.startsWith('audio/')) return 'audio';
    const e = it.name.split('.').pop().toLowerCase();
    if (/^(avif|bmp|gif|jpe?g|png|svg|tiff?|webp)$/.test(e)) return 'image';
    if (/^(3gp|avi|m4v|mkv|mov|mp4|mpeg|mpg|ogv|webm|wmv)$/.test(e)) return 'video';
    if (/^(aac|aiff?|flac|m4a|mid|midi|mp3|oga|ogg|opus|wav|wma)$/.test(e)) return 'audio';
    return /pdf|text|word|sheet|excel|powerpoint|presentation|document|json|xml/.test(m) ||
      /^(csv|docx?|od[st]|pdf|pptx?|rtf|txt|xlsx?)$/.test(e) ? 'doc' : 'other';
  }
  const ext = n => { const i = n.lastIndexOf('.'); return i > 0 ? n.slice(i + 1, i + 5).toUpperCase() : 'FILE'; };
  const parent = p => p.split('/').slice(0, -1).join('/');
  const fmtSize = n => {
    if (n < 0) return '';
    const u = ['B', 'KB', 'MB', 'GB', 'TB'];
    let i = 0;
    while (n >= 1024 && i < 4) { n /= 1024; i++; }
    return `${i ? n.toFixed(n < 10 ? 1 : 0) : n} ${u[i]}`;
  };
  const fmtDate = ms => {
    if (!ms) return '';
    const d = new Date(ms);
    return `${d.toLocaleDateString('id-ID', { day: '2-digit', month: 'short', year: 'numeric' })} ${d.toLocaleTimeString('id-ID', { hour: '2-digit', minute: '2-digit' })}`;
  };

  function load() {
    (S.q ? req('search', { q: S.q }) : req('list', { path: S.path }))
      .then(d => { S.items = d.items; render(); })
      .catch(e => { if (e.message !== 'login') showMsg(e.message); });
  }

  function visible() {
    const a = S.items.filter(it => S.filter === 'all' || kind(it) === S.filter);
    const m = S.asc ? 1 : -1;
    return a.sort((x, y) => {
      if (x.dir !== y.dir) return x.dir ? -1 : 1;
      const r = S.sort === 'size' ? x.size - y.size : S.sort === 'date' ? x.mod - y.mod : x.name.localeCompare(y.name, undefined, { numeric: true, sensitivity: 'base' });
      return r * m;
    });
  }

  function renderCrumbs() {
    const c = $('#crumbs');
    if (S.q) { c.innerHTML = `<span>Hasil pencarian: <b>${esc(S.q)}</b></span>`; return; }
    let acc = '', h = '<a data-p="">Beranda</a>';
    (S.path ? S.path.split('/') : []).forEach(s => {
      acc = acc ? `${acc}/${s}` : s;
      h += ` <i>/</i> <a data-p="${esc(acc)}">${esc(s)}</a>`;
    });
    c.innerHTML = h;
  }

  function render() {
    S.V = visible();
    list.className = S.view;
    $('#vgrid').className = 'btn' + (S.view === 'grid' ? ' on' : '');
    $('#vlist').className = 'btn' + (S.view === 'list' ? ' on' : '');
    $('#asc').textContent = S.asc ? 'A→Z' : 'Z→A';
    renderCrumbs();
    if (!S.V.length) return showMsg(S.q ? 'Tidak ada hasil.' : 'Folder kosong.');

    list.innerHTML = S.V.map((it, i) => {
      const k = kind(it);
      const th = k === 'folder' ? '<span class="ico folder"></span>'
        : (k === 'image' || k === 'video') ? `<img loading="lazy" alt="" src="${url('thumb', { path: it.path })}" data-ext="${esc(ext(it.name))}" data-k="${k}">`
        : `<span class="ico ${k}">${esc(ext(it.name))}</span>`;
      let meta = it.dir ? 'Folder' : fmtSize(it.size) + (it.mod ? ' · ' + fmtDate(it.mod) : '');
      if (S.q) meta += ' · ' + esc(parent(it.path) || 'Beranda');
      return `<div class="it" data-i="${i}"><div class="th">${th}</div><div class="nm" title="${esc(it.name)}">${esc(it.name)}</div><div class="mt">${meta}</div><button class="mo" aria-label="Menu">⋯</button></div>`;
    }).join('');
  }

  list.addEventListener('error', e => {
    const t = e.target;
    if (t?.tagName === 'IMG') {
      const s = document.createElement('span');
      s.className = 'ico ' + (t.dataset.k || 'image');
      s.textContent = t.dataset.ext || 'IMG';
      t.replaceWith(s);
    }
  }, true);

  list.onclick = e => {
    const el = e.target.closest('.it');
    const it = el && S.V[+el.dataset.i];
    if (it) e.target.closest('.mo') ? sheet(it) : openItem(it);
  };

  const enc = p => p.split('/').filter(Boolean).map(encodeURIComponent).join('/');
  const hashPath = () => {
    try { return location.hash.replace(/^#\/?/, '').split('/').filter(Boolean).map(decodeURIComponent).join('/'); }
    catch { return ''; }
  };
  function go(p) {
    S.q = ''; $('#q').value = '';
    const h = '#/' + enc(p);
    if (location.hash === h || (!p && !location.hash)) { S.path = p; load(); }
    else location.hash = h;
  }
  window.onhashchange = () => { S.q = ''; $('#q').value = ''; S.path = hashPath(); load(); };
  $('#crumbs').onclick = e => { const a = e.target.closest('a'); if (a) go(a.dataset.p); };

  function openItem(it) {
    const k = kind(it);
    if (k === 'folder') go(it.path);
    else if (k === 'video' || k === 'audio') openPlayer(it);
    else if (k === 'image') showViewer(it);
    else Object.assign(document.createElement('a'), { href: url('file', { path: it.path, dl: 1 }), download: it.name }).click();
  }

  // ----- viewer -----
  let vlist = [], vidx = 0;
  function showViewer(it) {
    vlist = kind(it) === 'image' ? S.V.filter(x => kind(x) === 'image') : [it];
    vidx = vlist.indexOf(it);
    drawViewer();
  }
  function drawViewer() {
    const it = vlist[vidx], k = kind(it), src = url('file', { path: it.path });
    const box = k === 'image' ? `<img src="${src}" alt="">` : k === 'video' ? `<video src="${src}" controls autoplay playsinline></video>` : `<audio src="${src}" controls autoplay></audio>`;
    const v = $('#viewer');
    v.innerHTML = `<div class="vh"><span class="vt">${esc(it.name)}</span><a class="btn" href="${url('file', { path: it.path, dl: 1 })}">Download</a><button class="btn" id="vx">Tutup</button></div><div class="vb">${box}${vlist.length > 1 ? '<button class="nav l" id="vp">‹</button><button class="nav r" id="vn">›</button>' : ''}</div>`;
    v.querySelector('.vb img')?.addEventListener('error', e => {
      e.currentTarget.replaceWith(Object.assign(document.createElement('div'), {
        className: 'empty',
        textContent: 'Gambar gagal dimuat.'
      }));
      toast('Gambar tidak dapat dimuat');
    }, { once: true });
    v.hidden = false;
  }
  const closeViewer = () => { const v = $('#viewer'); v.hidden = true; v.innerHTML = ''; };
  const stepViewer = d => { vidx = (vidx + d + vlist.length) % vlist.length; drawViewer(); };
  $('#viewer').onclick = e => {
    const id = e.target.id;
    if (id === 'vx' || e.target.classList.contains('vb')) closeViewer();
    else if (id === 'vp') stepViewer(-1);
    else if (id === 'vn') stepViewer(1);
  };

  // ----- media player -----
  const IC = {
    play: '<svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg>',
    pause: '<svg viewBox="0 0 24 24"><path d="M6 5h4v14H6zM14 5h4v14h-4z"/></svg>',
    prev: '<svg viewBox="0 0 24 24"><path d="M6 6h2v12H6zM9.5 12 18 18V6z"/></svg>',
    next: '<svg viewBox="0 0 24 24"><path d="M16 6h2v12h-2zM6 18l8.5-6L6 6z"/></svg>',
    back: '<svg viewBox="0 0 24 24"><path d="M11 18V6l-8.5 6zM21 18V6l-8.5 6z"/></svg>',
    fwd: '<svg viewBox="0 0 24 24"><path d="M13 6v12l8.5-6zM3 6v12l8.5-6z"/></svg>',
    vol: '<svg viewBox="0 0 24 24"><path d="M3 9v6h4l5 5V4L7 9zM16.5 12A4.5 4.5 0 0 0 14 8v8a4.5 4.5 0 0 0 2.5-4z"/></svg>',
    mute: '<svg viewBox="0 0 24 24"><path d="M3 9v6h4l5 5V4L7 9z"/><path d="M16 9l5 6m0-6l-5 6" stroke="currentColor" stroke-width="2" fill="none"/></svg>',
    fs: '<svg viewBox="0 0 24 24"><path d="M5 5h5v2H7v3H5zM14 5h5v5h-2V7h-3zM5 14h2v3h3v2H5zM17 14h2v5h-5v-2h3z"/></svg>',
    list: '<svg viewBox="0 0 24 24"><path d="M4 6h16v2H4zM4 11h16v2H4zM4 16h10v2H4z"/></svg>',
    close: '<svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" fill="none"/></svg>'
  };
  let pl = [], pi = 0, pctl = null;
  const isMedia = x => ['video', 'audio'].includes(kind(x));
  const fmtT = s => {
    if (!isFinite(s)) return '0:00';
    s = Math.floor(s);
    const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), c = s % 60;
    return `${h ? `${h}:${m < 10 ? '0' : ''}` : ''}${m}:${c < 10 ? '0' : ''}${c}`;
  };

  function openPlayer(it) {
    pl = S.V.filter(isMedia);
    pi = pl.indexOf(it);
    const multi = pl.length > 1, p = $('#player');
    const mediaTag = pl.every(x => kind(x) === 'audio') ? 'audio' : 'video';
    p.className = 'player' + (multi && window.innerWidth > 800 ? '' : ' hide');
    p.innerHTML = `<div class="pm-main"><div class="pm-top"><span id="pmt" class="pm-title"></span><span id="pmcount" class="pm-count"></span>${multi ? `<button class="pb" id="pmlist" title="Daftar putar">${IC.list}</button>` : ''}<button class="pb" id="pmx" title="Tutup">${IC.close}</button></div><div class="pm-stage" id="pmstage"><${mediaTag} id="pm" playsinline></${mediaTag}><div class="pm-art" id="pmart"><div class="eq"><i></i><i></i><i></i><i></i><i></i></div></div><div class="pm-cap"><h2 id="pmcap"></h2><p id="pmsub"></p></div><div class="pm-spin" id="pmspin"></div><div class="pm-flash" id="pmflash"></div></div><div class="pm-ctl"><input type="range" id="pmseek" min="0" max="1000" step="0.1" value="0"><div class="pm-row">${multi ? `<button class="pb" id="pmprev" title="Sebelumnya (p)">${IC.prev}</button>` : ''}<button class="pb" id="pmback" title="-10 detik">${IC.back}</button><button class="pb big" id="pmplay" title="Putar / jeda (spasi)"></button><button class="pb" id="pmfwd" title="+10 detik">${IC.fwd}</button>${multi ? `<button class="pb" id="pmnext" title="Berikutnya (n)">${IC.next}</button>` : ''}<span class="pm-time"><span id="pmcur">0:00</span> / <span id="pmdur">0:00</span></span><span class="sp"></span><button class="pb txt" id="pmspd" title="Kecepatan">1x</button><button class="pb" id="pmmute" title="Bisu (m)"></button><input type="range" id="pmvol" min="0" max="1" step="0.05" value="1"><button class="pb" id="pmfs" title="Layar penuh (f)">${IC.fs}</button></div></div></div>${multi ? '<aside class="pm-side" id="pmside"></aside>' : ''}`;
    p.hidden = false;
    if ($('#pmside')) {
      $('#pmside').innerHTML = `<div class="ph">Daftar putar <span>${pl.length} file</span></div>` + pl.map((x, n) => `<div class="pi" data-n="${n}"><div class="pt">${kind(x) === 'video' ? `<img loading="lazy" alt="" src="${url('thumb', { path: x.path })}">` : IC.vol}</div><div class="px">${esc(x.name)}</div></div>`).join('');
    }
    bindPlayer();
    playAt(pi);
  }

  function playAt(i) {
    pi = (i + pl.length) % pl.length;
    const it = pl[pi], v = $('#pm'), k = kind(it), saved = +localStorage.getItem('pos:' + it.path) || 0;
    v.src = url('file', { path: it.path });
    v.onloadedmetadata = () => { if (saved > 5 && saved < v.duration - 5) v.currentTime = saved; };
    $('#pmstage').className = 'pm-stage ' + k;
    $('#pmt').textContent = $('#pmcap').textContent = it.name;
    $('#pmsub').textContent = fmtSize(it.size);
    $('#pmcount').textContent = pl.length > 1 ? `${pi + 1} / ${pl.length}` : '';
    document.querySelectorAll('.pi').forEach((el, n) => el.classList.toggle('cur', n === pi));
    document.querySelector('.pi.cur')?.scrollIntoView({ block: 'nearest' });
    v.play()?.catch(() => {});
    if ('mediaSession' in navigator) navigator.mediaSession.metadata = new MediaMetadata({ title: it.name, artist: 'MARSA HTTP Server' });
  }

  function toggleFs() {
    const m = document.querySelector('.pm-main'), v = $('#pm');
    if (document.fullscreenElement) document.exitFullscreen();
    else if (m.requestFullscreen) m.requestFullscreen();
    else if (v.webkitEnterFullscreen) v.webkitEnterFullscreen();
  }

  function closePlayer() {
    const v = $('#pm'), p = $('#player');
    if (v) { v.pause(); v.removeAttribute('src'); v.load(); }
    if (document.fullscreenElement) document.exitFullscreen();
    pctl = null; p.hidden = true; p.innerHTML = '';
  }

  function bindPlayer() {
    const v = $('#pm'), m = document.querySelector('.pm-main'), p = $('#player'), st = $('#pmstage'), s = $('#pmseek');
    let last = 0, hideT, ct = null, si = 0;
    const spd = [1, 1.25, 1.5, 2, 0.75];

    const flash = html => {
      const f = $('#pmflash');
      f.innerHTML = html;
      f.classList.remove('show');
      void f.offsetWidth;
      f.classList.add('show');
    };
    const poke = () => {
      m.classList.remove('idle');
      clearTimeout(hideT);
      if (!v.paused && st.classList.contains('video')) hideT = setTimeout(() => m.classList.add('idle'), 3000);
    };
    const paint = () => {
      const d = v.duration || 0, pc = d ? v.currentTime / d * 100 : 0;
      let b = 0;
      for (let i = 0; d && i < v.buffered.length; i++) {
        if (v.buffered.start(i) <= v.currentTime && v.buffered.end(i) >= v.currentTime) b = v.buffered.end(i) / d * 100;
      }
      s.style.setProperty('--p', pc + '%');
      s.style.setProperty('--bf', Math.max(b, pc) + '%');
      s.value = pc * 10;
      $('#pmcur').textContent = fmtT(v.currentTime);
    };
    const sync = () => {
      $('#pmplay').innerHTML = v.paused ? IC.play : IC.pause;
      $('#pmart').classList.toggle('on', !v.paused);
      poke();
    };
    const toggle = () => {
      if (v.paused) { v.play()?.catch(() => {}); flash(IC.play); }
      else { v.pause(); flash(IC.pause); }
    };
    const skip = d => {
      v.currentTime = Math.max(0, Math.min(v.duration || 0, v.currentTime + d));
      flash((d > 0 ? '+' : '−') + Math.abs(d) + ' dtk');
    };

    pctl = { toggle, skip };
    $('#pmmute').innerHTML = IC.vol;
    sync();

    v.onplay = v.onpause = sync;
    v.onwaiting = () => $('#pmspin').classList.add('on');
    v.oncanplay = v.onplaying = () => $('#pmspin').classList.remove('on');
    v.onprogress = paint;
    v.ontimeupdate = () => {
      paint();
      const n = Date.now();
      if (n - last > 3000) {
        last = n;
        try { localStorage.setItem('pos:' + pl[pi].path, v.currentTime); } catch {}
      }
    };
    v.ondurationchange = () => $('#pmdur').textContent = fmtT(v.duration);
    v.onended = () => {
      try { localStorage.removeItem('pos:' + pl[pi].path); } catch {}
      if (pi < pl.length - 1) playAt(pi + 1);
    };
    v.onerror = () => { $('#pmspin').classList.remove('on'); toast('Format file ini tidak bisa diputar di browser'); };
    v.onvolumechange = () => {
      $('#pmmute').innerHTML = (v.muted || v.volume === 0) ? IC.mute : IC.vol;
      $('#pmvol').value = v.muted ? 0 : v.volume;
    };

    s.oninput = function () { if (v.duration) { v.currentTime = this.value / 1000 * v.duration; paint(); } };
    $('#pmplay').onclick = toggle;
    $('#pmback').onclick = () => skip(-10);
    $('#pmfwd').onclick = () => skip(10);
    $('#pmfs').onclick = toggleFs;
    $('#pmx').onclick = closePlayer;
    $('#pmmute').onclick = () => v.muted = !v.muted;
    $('#pmvol').oninput = function () { v.muted = false; v.volume = +this.value; };
    $('#pmspd').onclick = function () { si = (si + 1) % spd.length; v.playbackRate = spd[si]; this.textContent = spd[si] + 'x'; };

    st.onclick = e => {
      const r = st.getBoundingClientRect(), x = (e.clientX - r.left) / r.width;
      if (ct) {
        clearTimeout(ct); ct = null;
        return x < 0.33 ? skip(-10) : x > 0.67 ? skip(10) : toggleFs();
      }
      ct = setTimeout(() => { ct = null; toggle(); }, 260);
    };

    if ($('#pmprev')) {
      $('#pmprev').onclick = () => playAt(pi - 1);
      $('#pmnext').onclick = () => playAt(pi + 1);
      $('#pmlist').onclick = () => { p.classList.toggle('hide'); p.classList.toggle('open'); };
      $('#pmside').onclick = e => { const el = e.target.closest('.pi'); if (el) playAt(+el.dataset.n); };
    }
    m.onmousemove = m.ontouchstart = poke;
    if ('mediaSession' in navigator) {
      try {
        navigator.mediaSession.setActionHandler('play', () => v.play());
        navigator.mediaSession.setActionHandler('pause', () => v.pause());
        navigator.mediaSession.setActionHandler('previoustrack', () => playAt(pi - 1));
        navigator.mediaSession.setActionHandler('nexttrack', () => playAt(pi + 1));
      } catch {}
    }
  }

  // ----- YouTube -----
  function openYt() {
    const y = $('#ytview');
    y.innerHTML = '<div class="yt-top"><b>YouTube</b><form id="ytf"><input id="ytq" type="search" placeholder="Cari video di YouTube..." autocomplete="off"><button class="btn primary">Cari</button></form><button class="btn" id="ytx">Tutup</button></div><div id="ytplay" class="yt-play" hidden></div><div id="ytres" class="yt-res"><div class="empty">Ketik kata kunci lalu tekan Cari.</div></div>';
    y.hidden = false;
    $('#ytq').focus();
    $('#ytx').onclick = closeYt;
    $('#ytf').onsubmit = e => { e.preventDefault(); ytFind($('#ytq').value.trim()); };
    $('#ytres').onclick = e => { const c = e.target.closest('.yc'); if (c) ytPlay(c.dataset.id, c.dataset.t); };
  }
  const closeYt = () => { const y = $('#ytview'); y.hidden = true; y.innerHTML = ''; };
  function ytFind(q) {
    if (!q) return;
    const r = $('#ytres');
    r.innerHTML = '<div class="empty">Mencari...</div>';
    req('yt/search', { q }).then(d => {
      r.innerHTML = !d.items.length ? '<div class="empty">Tidak ada hasil.</div>'
        : d.items.map(v => `<div class="yc" data-id="${esc(v.id)}" data-t="${esc(v.title)}"><div class="yth"><img loading="lazy" alt="" src="${esc(v.thumb)}"></div><div class="ytt">${esc(v.title)}</div><div class="ytc">${esc(v.channel)}</div></div>`).join('');
    }).catch(e => { if (e.message !== 'login') r.innerHTML = `<div class="empty">${esc(e.message)}</div>`; });
  }
  function ytPlay(id, title) {
    const p = $('#ytplay');
    p.innerHTML = `<div class="yt-frame"><iframe src="https://www.youtube-nocookie.com/embed/${encodeURIComponent(id)}?autoplay=1&rel=0&playsinline=1" allow="autoplay; encrypted-media; picture-in-picture; fullscreen" allowfullscreen referrerpolicy="strict-origin-when-cross-origin"></iframe></div><div class="yt-pt"></div>`;
    p.querySelector('.yt-pt').textContent = title;
    p.hidden = false;
  }
  $('#yt').onclick = openYt;

  // ----- Global Keyboard Shortcuts -----
  document.addEventListener('keydown', e => {
    const k = e.key;
    if (!$('#viewer').hidden) {
      if (k === 'Escape') closeViewer();
      else if (vlist.length > 1 && k === 'ArrowLeft') stepViewer(-1);
      else if (vlist.length > 1 && k === 'ArrowRight') stepViewer(1);
    } else if (!$('#player').hidden && pctl) {
      const v = $('#pm');
      if (k === ' ') { e.preventDefault(); pctl.toggle(); }
      else if (k === 'ArrowRight') pctl.skip(10);
      else if (k === 'ArrowLeft') pctl.skip(-10);
      else if (k === 'ArrowUp') { e.preventDefault(); v.volume = Math.min(1, v.volume + 0.1); }
      else if (k === 'ArrowDown') { e.preventDefault(); v.volume = Math.max(0, v.volume - 0.1); }
      else if (k === 'm') v.muted = !v.muted;
      else if (k === 'f') toggleFs();
      else if (k === 'n' && pl.length > 1) playAt(pi + 1);
      else if (k === 'p' && pl.length > 1) playAt(pi - 1);
      else if (k === 'Escape' && !document.fullscreenElement) closePlayer();
      document.querySelector('.pm-main')?.dispatchEvent(new Event('mousemove'));
    } else if (k === 'Escape' && !$('#ytview').hidden && document.activeElement.id !== 'ytq') {
      closeYt();
    }
  });

  // ----- menu aksi -----
  function sheet(it) {
    const s = $('#sheet');
    s.innerHTML = `<div class="card"><h3>${esc(it.name)}</h3>${it.dir ? '' : `<a class="row" href="${url('file', { path: it.path, dl: 1 })}">Download</a>`}<button class="row" data-a="rename">Ganti nama</button><button class="row danger" data-a="del">Hapus</button><button class="row" data-a="x">Batal</button></div>`;
    s.hidden = false;
    s.onclick = e => {
      const a = e.target.dataset.a;
      if (e.target === s || a === 'x' || e.target.tagName === 'A') { s.hidden = true; return; }
      s.hidden = true;
      if (a === 'rename') {
        const n = prompt('Nama baru', it.name);
        if (n?.trim() && n !== it.name) req('rename', { path: it.path, name: n.trim() }, 'POST').then(() => { toast('Nama diganti'); load(); }).catch(fail);
      } else if (a === 'del' && confirm(`Hapus "${it.name}"${it.dir ? ' beserta isinya' : ''}?`)) {
        req('delete', { path: it.path }, 'POST').then(() => { toast('Terhapus'); load(); }).catch(fail);
      }
    };
  }

  // ----- toolbar & upload -----
  let th;
  $('#q').oninput = function () { clearTimeout(th); th = setTimeout(() => { S.q = this.value.trim(); load(); }, 300); };
  $('#filter').onchange = function () { S.filter = this.value; render(); };
  $('#sort').onchange = function () { S.sort = this.value; render(); };
  $('#asc').onclick = () => { S.asc = !S.asc; render(); };
  $('#vgrid').onclick = () => { S.view = 'grid'; localStorage.setItem('marsa_v', 'grid'); render(); };
  $('#vlist').onclick = () => { S.view = 'list'; localStorage.setItem('marsa_v', 'list'); render(); };
  $('#mk').onclick = () => {
    const n = prompt('Nama folder baru');
    if (n?.trim()) req('mkdir', { path: S.path, name: n.trim() }, 'POST').then(() => { toast('Folder dibuat'); load(); }).catch(fail);
  };
  $('#up').onclick = () => $('#file').click();
  $('#file').onchange = function () { upload(this.files); this.value = ''; };
  document.ondragover = e => e.preventDefault();
  document.ondrop = e => { e.preventDefault(); if (e.dataTransfer?.files.length) upload(e.dataTransfer.files); };

  function upload(files) {
    files = [...files];
    if (!files.length) return;
    let i = 0, ok = 0;
    const pr = $('#prog');
    pr.hidden = false;
    (function next() {
      if (i >= files.length) { pr.hidden = true; toast(`${ok} file terunggah`); load(); return; }
      const f = files[i], fd = new FormData(), x = new XMLHttpRequest();
      fd.append('file', f, f.name);
      x.open('POST', url('upload', { path: S.path }));
      pr.querySelector('span').textContent = `Mengunggah ${i + 1}/${files.length} — ${f.name}`;
      pr.querySelector('.bar2 i').style.width = '0%';
      x.upload.onprogress = e => { if (e.lengthComputable) pr.querySelector('.bar2 i').style.width = (e.loaded / e.total * 100) + '%'; };
      x.onload = () => { if (x.status >= 200 && x.status < 300) ok++; else toast(`Gagal: ${f.name}`); i++; next(); };
      x.onerror = () => { toast(`Error jaringan: ${f.name}`); i++; next(); };
      x.send(fd);
    })();
  }

  // ----- init -----
  S.path = hashPath();
  load();
})();
