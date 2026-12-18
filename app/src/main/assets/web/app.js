(function () {
  'use strict';
  var $ = function (s) {
    return document.querySelector(s);
  };

  history.replaceState(
    null,
    '',
    location.pathname + location.hash
  );

  var S = { path: '', items: [], V: [], view: localStorage.getItem('marsa_v') || 'grid', sort: 'name', asc: true, filter: 'all', q: '' };
  var list = $('#list');

  function url(p, o) {
    var u = new URLSearchParams();
    o = o || {};
    for (var k in o) u.set(k, o[k]);

    return '/api/' + p + '?' + u.toString();
  }
  function req(p, o, m) {
    return fetch(url(p, o), { method: m || 'GET' }).then(function (r) {
      if (r.status === 401) { showLogin(); throw new Error('login'); }
      if (!r.ok) return r.text().then(function (t) { throw new Error(t || ('Error ' + r.status)); });
      return r.json();
    });
  }
  function esc(s) {
    return String(s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function toast(m) {
    var t = $('#toast');
    t.textContent = m;
    t.hidden = false;
    clearTimeout(toast.h);
    toast.h = setTimeout(function () { t.hidden = true; }, 2800);
  }
  function fail(e) { if (e.message !== 'login') toast(e.message || 'Terjadi kesalahan'); }
  function showMsg(m) { list.innerHTML = '<div class="empty">' + esc(m) + '</div>'; }

  function showLogin(msg) {
    list.className = 'grid';
    list.innerHTML = '<div class="login"><h2>Masukkan PIN</h2>' +
      '<input id="pin" type="password" inputmode="numeric" maxlength="5" autocomplete="off">' +
      '<div class="err">' + esc(msg || '') + '</div><button class="btn primary" id="pinok">Masuk</button></div>';
    var inp = $('#pin');
    function submit() {
      fetch('/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: 'pin=' + encodeURIComponent(inp.value)
      }).then(function (r) {
        if (r.ok) load(); else return r.text().then(function (t) { showLogin(t); });
      });
    }
    $('#pinok').onclick = submit;
    inp.addEventListener('input', function () {
      inp.value = inp.value.replace(/\D/g, '');
      if (inp.value.length === 5) submit();
    });
    inp.focus();
  }
  
  function kind(it) {
    if (it.dir) return 'folder';
    var m = it.mime || '';
    if (m.indexOf('image/') === 0) return 'image';
    if (m.indexOf('video/') === 0) return 'video';
    if (m.indexOf('audio/') === 0) return 'audio';
    if (/pdf|text|word|sheet|excel|powerpoint|presentation|document|json|xml/.test(m)) return 'doc';
    return 'other';
  }
  function ext(n) { var i = n.lastIndexOf('.'); return i > 0 ? n.slice(i + 1, i + 5).toUpperCase() : 'FILE'; }
  function parent(p) { return p.split('/').slice(0, -1).join('/'); }
  function fmtSize(n) {
    if (n < 0) return '';
    var u = ['B', 'KB', 'MB', 'GB', 'TB'], i = 0;
    while (n >= 1024 && i < 4) { n /= 1024; i++; }
    return (i ? n.toFixed(n < 10 ? 1 : 0) : n) + ' ' + u[i];
  }
  function fmtDate(ms) {
    if (!ms) return '';
    var d = new Date(ms);
    return d.toLocaleDateString('id-ID', { day: '2-digit', month: 'short', year: 'numeric' }) + ' ' +
      d.toLocaleTimeString('id-ID', { hour: '2-digit', minute: '2-digit' });
  }

  function load() {
    var p = S.q ? req('search', { q: S.q }) : req('list', { path: S.path });
    p.then(function (d) { S.items = d.items; render(); }).catch(function (e) { if (e.message !== 'login') showMsg(e.message); });
  }

  function visible() {
    var a = S.items.filter(function (it) { return S.filter === 'all' || kind(it) === S.filter; });
    var m = S.asc ? 1 : -1;
    a.sort(function (x, y) {
      if (x.dir !== y.dir) return x.dir ? -1 : 1;
      var r;
      if (S.sort === 'size') r = x.size - y.size;
      else if (S.sort === 'date') r = x.mod - y.mod;
      else r = x.name.localeCompare(y.name, undefined, { numeric: true, sensitivity: 'base' });
      return r * m;
    });
    return a;
  }

  function renderCrumbs() {
    var c = $('#crumbs');
    if (S.q) { c.innerHTML = '<span>Hasil pencarian: <b>' + esc(S.q) + '</b></span>'; return; }
    var segs = S.path ? S.path.split('/') : [], acc = '', h = '<a data-p="">Beranda</a>';
    segs.forEach(function (s) {
      acc = acc ? acc + '/' + s : s;
      h += ' <i>/</i> <a data-p="' + esc(acc) + '">' + esc(s) + '</a>';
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
    if (!S.V.length) { showMsg(S.q ? 'Tidak ada hasil.' : 'Folder kosong.'); return; }
    list.innerHTML = S.V.map(function (it, i) {
      var k = kind(it), th;
      if (k === 'folder') th = '<span class="ico folder"></span>';
      else if (k === 'image' || k === 'video') th = '<img loading="lazy" alt="" src="' + url('thumb', { path: it.path }) + '" data-ext="' + esc(ext(it.name)) + '" data-k="' + k + '">';
      else th = '<span class="ico ' + k + '">' + esc(ext(it.name)) + '</span>';
      var meta = it.dir ? 'Folder' : fmtSize(it.size) + (it.mod ? ' · ' + fmtDate(it.mod) : '');
      if (S.q) meta += ' · ' + esc(parent(it.path) || 'Beranda');
      return '<div class="it" data-i="' + i + '"><div class="th">' + th + '</div>' +
        '<div class="nm" title="' + esc(it.name) + '">' + esc(it.name) + '</div>' +
        '<div class="mt">' + meta + '</div>' +
        '<button class="mo" aria-label="Menu">⋯</button></div>';
    }).join('');
  }

  list.addEventListener('error', function (e) {
    var t = e.target;
    if (t && t.tagName === 'IMG') {
      var s = document.createElement('span');
      s.className = 'ico ' + (t.getAttribute('data-k') || 'image');
      s.textContent = t.getAttribute('data-ext') || 'IMG';
      t.replaceWith(s);
    }
  }, true);

  list.addEventListener('click', function (e) {
    var el = e.target.closest('.it');
    if (!el) return;
    var it = S.V[+el.getAttribute('data-i')];
    if (!it) return;
    if (e.target.closest('.mo')) sheet(it); else openItem(it);
  });

  function enc(p) { return p.split('/').filter(Boolean).map(encodeURIComponent).join('/'); }
  function hashPath() {
    var h = location.hash.replace(/^#\/?/, '');
    try { return h.split('/').filter(Boolean).map(decodeURIComponent).join('/'); } catch (e) { return ''; }
  }
  function go(p) {
    S.q = ''; $('#q').value = '';
    var h = '#/' + enc(p);
    if (location.hash === h || (!p && !location.hash)) { S.path = p; load(); }
    else location.hash = h;
  }
  window.addEventListener('hashchange', function () {
    S.q = ''; $('#q').value = '';
    S.path = hashPath();
    load();
  });
  $('#crumbs').addEventListener('click', function (e) {
    var a = e.target.closest('a');
    if (a) go(a.getAttribute('data-p'));
  });

  function openItem(it) {
    var k = kind(it);
    if (k === 'folder') go(it.path);
    else if (k === 'video' || k === 'audio') openPlayer(it);
    else if (k === 'image') showViewer(it);
    else {
      var a = document.createElement('a');
      a.href = url('file', { path: it.path, dl: 1 });
      a.download = it.name;
      document.body.appendChild(a); a.click(); a.remove();
    }
  }

  // ----- viewer -----
  var vlist = [], vidx = 0;
  function showViewer(it) {
    vlist = kind(it) === 'image' ? S.V.filter(function (x) { return kind(x) === 'image'; }) : [it];
    vidx = vlist.indexOf(it);
    drawViewer();
  }
  function drawViewer() {
    var it = vlist[vidx], k = kind(it), src = url('file', { path: it.path }), box;
    if (k === 'image') box = '<img src="' + src + '" alt="">';
    else if (k === 'video') box = '<video src="' + src + '" controls autoplay playsinline></video>';
    else box = '<audio src="' + src + '" controls autoplay></audio>';
    var v = $('#viewer');
    v.innerHTML = '<div class="vh"><span class="vt">' + esc(it.name) + '</span>' +
      '<a class="btn" href="' + url('file', { path: it.path, dl: 1 }) + '">Download</a>' +
      '<button class="btn" id="vx">Tutup</button></div>' +
      '<div class="vb">' + box +
      (vlist.length > 1 ? '<button class="nav l" id="vp">‹</button><button class="nav r" id="vn">›</button>' : '') + '</div>';
    v.hidden = false;
  }
  function closeViewer() { var v = $('#viewer'); v.hidden = true; v.innerHTML = ''; }
  function stepViewer(d) { vidx = (vidx + d + vlist.length) % vlist.length; drawViewer(); }
  $('#viewer').addEventListener('click', function (e) {
    var id = e.target.id;
    if (id === 'vx' || e.target.classList.contains('vb')) closeViewer();
    else if (id === 'vp') stepViewer(-1);
    else if (id === 'vn') stepViewer(1);
  });
  document.addEventListener('keydown', function (e) {
    if ($('#viewer').hidden) return;
    if (e.key === 'Escape') closeViewer();
    else if (vlist.length > 1 && e.key === 'ArrowLeft') stepViewer(-1);
    else if (vlist.length > 1 && e.key === 'ArrowRight') stepViewer(1);
  });

  // ----- media player -----
  var pl = [], pi = 0;
  function isMedia(x) { var k = kind(x); return k === 'video' || k === 'audio'; }
  function fmtT(s) {
    if (!isFinite(s)) return '0:00';
    s = Math.floor(s);
    var h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), c = s % 60;
    return (h ? h + ':' + (m < 10 ? '0' : '') : '') + m + ':' + (c < 10 ? '0' : '') + c;
  }
  function openPlayer(it) {
    pl = S.V.filter(isMedia);
    pi = pl.indexOf(it);
    var multi = pl.length > 1;
    var p = $('#player');
    p.className = 'player hide';
    p.innerHTML =
      '<div class="pm-main">' +
        '<div class="pm-top"><span id="pmt" class="pm-title"></span>' +
          (multi ? '<button class="pb" id="pmlist" title="Daftar putar">☰</button>' : '') +
          '<button class="pb" id="pmx" title="Tutup">✕</button></div>' +
        '<div class="pm-stage" id="pmstage"><video id="pm" playsinline></video>' +
          '<div class="pm-art" id="pmart"><div class="eq"><i></i><i></i><i></i><i></i><i></i></div></div></div>' +
        '<div class="pm-ctl"><input type="range" id="pmseek" min="0" max="1000" value="0">' +
          '<div class="pm-row">' +
            (multi ? '<button class="pb" id="pmprev">⏮</button>' : '') +
            '<button class="pb big" id="pmplay">▶</button>' +
            (multi ? '<button class="pb" id="pmnext">⏭</button>' : '') +
            '<span class="pm-time"><span id="pmcur">0:00</span> / <span id="pmdur">0:00</span></span><span class="sp"></span>' +
            '<button class="pb txt" id="pmspd">1x</button>' +
            '<button class="pb" id="pmmute">🔊</button><input type="range" id="pmvol" min="0" max="1" step="0.05" value="1">' +
            '<button class="pb" id="pmfs">⛶</button>' +
          '</div></div></div>' +
      (multi ? '<aside class="pm-side" id="pmside"></aside>' : '');
    p.hidden = false;
    bindPlayer();
    playAt(pi);
  }
  function playAt(i) {
    pi = (i + pl.length) % pl.length;
    var it = pl[pi], v = $('#pm');
    var saved = +localStorage.getItem('pos:' + it.path) || 0;
    v.src = url('file', { path: it.path });
    v.onloadedmetadata = function () { if (saved > 5 && saved < v.duration - 5) v.currentTime = saved; };
    $('#pmstage').className = 'pm-stage ' + kind(it);
    $('#pmt').textContent = it.name;
    v.play().catch(function () {});
    var side = $('#pmside');
    if (side) {
      side.innerHTML = pl.map(function (x, n) {
        return '<div class="pi' + (n === pi ? ' cur' : '') + '" data-n="' + n + '">' + esc(x.name) + '</div>';
      }).join('');
    }
    if ('mediaSession' in navigator) {
      navigator.mediaSession.metadata = new MediaMetadata({ title: it.name, artist: 'MARSA HTTP Server' });
    }
  }
  function toggleFs() {
    var m = document.querySelector('.pm-main'), v = $('#pm');
    if (document.fullscreenElement) document.exitFullscreen();
    else if (m.requestFullscreen) m.requestFullscreen();
    else if (v.webkitEnterFullscreen) v.webkitEnterFullscreen();
  }
  function closePlayer() {
    var v = $('#pm'), p = $('#player');
    if (v) { v.pause(); v.removeAttribute('src'); v.load(); }
    if (document.fullscreenElement) document.exitFullscreen();
    p.hidden = true;
    p.innerHTML = '';
  }
  function bindPlayer() {
    var v = $('#pm'), m = document.querySelector('.pm-main'), p = $('#player'), last = 0, hideT, spd = [1, 1.25, 1.5, 2, 0.75], si = 0;
    function poke() {
      m.classList.remove('idle');
      clearTimeout(hideT);
      if (!v.paused && $('#pmstage').classList.contains('video')) {
        hideT = setTimeout(function () { m.classList.add('idle'); }, 3000);
      }
    }
    function sync() {
      $('#pmplay').textContent = v.paused ? '▶' : '❚❚';
      $('#pmart').classList.toggle('on', !v.paused);
      poke();
    }
    v.onplay = sync;
    v.onpause = sync;
    v.ontimeupdate = function () {
      if (v.duration) $('#pmseek').value = v.currentTime / v.duration * 1000;
      $('#pmcur').textContent = fmtT(v.currentTime);
      var n = Date.now();
      if (n - last > 3000) {
        last = n;
        try { localStorage.setItem('pos:' + pl[pi].path, v.currentTime); } catch (e) {}
      }
    };
    v.ondurationchange = function () { $('#pmdur').textContent = fmtT(v.duration); };
    v.onended = function () {
      localStorage.removeItem('pos:' + pl[pi].path);
      if (pi < pl.length - 1) playAt(pi + 1);
    };
    v.onerror = function () { toast('Format file ini tidak bisa diputar di browser'); };
    v.onvolumechange = function () {
      $('#pmmute').textContent = (v.muted || v.volume === 0) ? '🔇' : '🔊';
      $('#pmvol').value = v.muted ? 0 : v.volume;
    };
    $('#pmseek').oninput = function () { if (v.duration) v.currentTime = this.value / 1000 * v.duration; };
    $('#pmplay').onclick = function () { v.paused ? v.play() : v.pause(); };
    $('#pmstage').onclick = function () { v.paused ? v.play() : v.pause(); };
    $('#pmstage').ondblclick = toggleFs;
    $('#pmfs').onclick = toggleFs;
    $('#pmx').onclick = closePlayer;
    $('#pmmute').onclick = function () { v.muted = !v.muted; };
    $('#pmvol').oninput = function () { v.muted = false; v.volume = +this.value; };
    $('#pmspd').onclick = function () { si = (si + 1) % spd.length; v.playbackRate = spd[si]; this.textContent = spd[si] + 'x'; };
    if ($('#pmprev')) {
      $('#pmprev').onclick = function () { playAt(pi - 1); };
      $('#pmnext').onclick = function () { playAt(pi + 1); };
      $('#pmlist').onclick = function () { p.classList.toggle('hide'); p.classList.toggle('open'); };
      $('#pmside').onclick = function (e) {
        var el = e.target.closest('.pi');
        if (el) playAt(+el.getAttribute('data-n'));
      };
    }
    m.addEventListener('mousemove', poke);
    m.addEventListener('touchstart', poke);
    if ('mediaSession' in navigator) {
      try {
        navigator.mediaSession.setActionHandler('play', function () { v.play(); });
        navigator.mediaSession.setActionHandler('pause', function () { v.pause(); });
        navigator.mediaSession.setActionHandler('previoustrack', function () { playAt(pi - 1); });
        navigator.mediaSession.setActionHandler('nexttrack', function () { playAt(pi + 1); });
      } catch (e) {}
    }
  }
  document.addEventListener('keydown', function (e) {
    var p = $('#player');
    if (p.hidden) return;
    var v = $('#pm'), k = e.key;
    if (!v) return;
    if (k === ' ') { e.preventDefault(); v.paused ? v.play() : v.pause(); }
    else if (k === 'ArrowRight') v.currentTime = Math.min(v.duration || 0, v.currentTime + 10);
    else if (k === 'ArrowLeft') v.currentTime = Math.max(0, v.currentTime - 10);
    else if (k === 'ArrowUp') { e.preventDefault(); v.volume = Math.min(1, v.volume + 0.1); }
    else if (k === 'ArrowDown') { e.preventDefault(); v.volume = Math.max(0, v.volume - 0.1); }
    else if (k === 'm') v.muted = !v.muted;
    else if (k === 'f') toggleFs();
    else if (k === 'n' && pl.length > 1) playAt(pi + 1);
    else if (k === 'p' && pl.length > 1) playAt(pi - 1);
    else if (k === 'Escape' && !document.fullscreenElement) closePlayer();
    document.querySelector('.pm-main').dispatchEvent(new Event('mousemove'));
  });
  
  // ----- menu aksi -----
  function sheet(it) {
    var s = $('#sheet');
    s.innerHTML = '<div class="card"><h3>' + esc(it.name) + '</h3>' +
      (it.dir ? '' : '<a class="row" href="' + url('file', { path: it.path, dl: 1 }) + '">Download</a>') +
      '<button class="row" data-a="rename">Ganti nama</button>' +
      '<button class="row danger" data-a="del">Hapus</button>' +
      '<button class="row" data-a="x">Batal</button></div>';
    s.hidden = false;
    s.onclick = function (e) {
      var a = e.target.getAttribute('data-a');
      if (e.target === s || a === 'x' || e.target.tagName === 'A') { s.hidden = true; return; }
      if (a === 'rename') {
        s.hidden = true;
        var n = prompt('Nama baru', it.name);
        if (n && n.trim() && n !== it.name) req('rename', { path: it.path, name: n.trim() }, 'POST').then(function () { toast('Nama diganti'); load(); }).catch(fail);
      } else if (a === 'del') {
        s.hidden = true;
        if (confirm('Hapus "' + it.name + '"' + (it.dir ? ' beserta isinya' : '') + '?')) {
          req('delete', { path: it.path }, 'POST').then(function () { toast('Terhapus'); load(); }).catch(fail);
        }
      }
    };
  }

  // ----- toolbar -----
  var th;
  $('#q').addEventListener('input', function () {
    var v = this.value.trim();
    clearTimeout(th);
    th = setTimeout(function () { S.q = v; load(); }, 300);
  });
  $('#filter').addEventListener('change', function () { S.filter = this.value; render(); });
  $('#sort').addEventListener('change', function () { S.sort = this.value; render(); });
  $('#asc').addEventListener('click', function () { S.asc = !S.asc; render(); });
  $('#vgrid').addEventListener('click', function () { S.view = 'grid'; localStorage.setItem('marsa_v', 'grid'); render(); });
  $('#vlist').addEventListener('click', function () { S.view = 'list'; localStorage.setItem('marsa_v', 'list'); render(); });
  $('#mk').addEventListener('click', function () {
    var n = prompt('Nama folder baru');
    if (n && n.trim()) req('mkdir', { path: S.path, name: n.trim() }, 'POST').then(function () { toast('Folder dibuat'); load(); }).catch(fail);
  });
  $('#up').addEventListener('click', function () { $('#file').click(); });
  $('#file').addEventListener('change', function () { upload(this.files); this.value = ''; });
  document.addEventListener('dragover', function (e) { e.preventDefault(); });
  document.addEventListener('drop', function (e) {
    e.preventDefault();
    if (e.dataTransfer && e.dataTransfer.files.length) upload(e.dataTransfer.files);
  });

  function upload(files) {
    files = [].slice.call(files);
    if (!files.length) return;
    var i = 0, ok = 0, pr = $('#prog');
    pr.hidden = false;
    (function next() {
      if (i >= files.length) { pr.hidden = true; toast(ok + ' file terunggah'); load(); return; }
      var f = files[i], fd = new FormData();
      fd.append('file', f, f.name);
      var x = new XMLHttpRequest();
      x.open('POST', url('upload', { path: S.path }));
      pr.querySelector('span').textContent = 'Mengunggah ' + (i + 1) + '/' + files.length + ' — ' + f.name;
      pr.querySelector('.bar2 i').style.width = '0%';
      x.upload.onprogress = function (e) {
        if (e.lengthComputable) pr.querySelector('.bar2 i').style.width = (e.loaded / e.total * 100) + '%';
      };
      x.onload = function () { if (x.status === 200) ok++; else toast('Gagal: ' + f.name); i++; next(); };
      x.onerror = function () { toast('Gagal: ' + f.name); i++; next(); };
      x.send(fd);
    })();
  }

  S.path = hashPath();
  load();
})();
