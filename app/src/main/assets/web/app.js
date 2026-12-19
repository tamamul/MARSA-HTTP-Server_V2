(() => {
  'use strict';
  const $ = s => document.querySelector(s);
  history.replaceState(null, '', location.pathname + location.hash);

  const THEMES = [
    { id: 'acid', label: 'ACID' },
    { id: 'tangerine', label: 'STREET' },
    { id: 'cobalt', label: 'COBALT' },
    { id: 'paper', label: 'PAPER' }
  ];

  const S = {
    path: '',
    items: [],
    V: [],
    view: localStorage.getItem('marsa_v') || 'grid',
    sort: 'name',
    asc: true,
    filter: 'all',
    q: '',
    theme: localStorage.getItem('marsa_theme') || 'acid'
  };

  const list = $('#list');

  // ----- Dynamic Theme Engine -----
  function applyTheme(id) {
    const t = THEMES.find(x => x.id === id) || THEMES[0];
    S.theme = t.id;
    document.documentElement.setAttribute('data-theme', t.id);
    $('#themeName').textContent = t.label;
    localStorage.setItem('marsa_theme', t.id);
  }
  applyTheme(S.theme);

  $('#themeBtn').onclick = () => {
    const idx = (THEMES.findIndex(x => x.id === S.theme) + 1) % THEMES.length;
    applyTheme(THEMES[idx].id);
    toast(`Tema: ${THEMES[idx].label}`);
  };

  // Ekstrak warna cerah dinamis dari nama file atau thumbnail media
  function dynamicColorFromString(str) {
    let hash = 0;
    for (let i = 0; i < str.length; i++) {
      hash = str.charCodeAt(i) + ((hash << 5) - hash);
    }
    const hue = Math.abs(hash) % 360;
    return `hsl(${hue}, 88%, 62%)`;
  }

  function applyDynamicPlayerColor(it) {
    const playerEl = $('#player');
    const fallback = dynamicColorFromString(it.name);
    playerEl.style.setProperty('--dyn', fallback);

    if (kind(it) === 'video') {
      const img = new Image();
      img.crossOrigin = 'Anonymous';
      img.src = url('thumb', { path: it.path });
      img.onload = () => {
        try {
          const c = document.createElement('canvas');
          c.width = 16;
          c.height = 16;
          const ctx = c.getContext('2d');
          ctx.drawImage(img, 0, 0, 16, 16);
          const data = ctx.getImageData(0, 0, 16, 16).data;
          let r = 0, g = 0, b = 0, n = 0;
          for (let i = 0; i < data.length; i += 4) {
            const lum = (data[i] + data[i + 1] + data[i + 2]) / 3;
            if (lum > 35 && lum < 235) {
              r += data[i];
              g += data[i + 1];
              b += data[i + 2];
              n++;
            }
          }
          if (n > 0) {
            playerEl.style.setProperty('--dyn', `rgb(${Math.round(r / n)}, ${Math.round(g / n)}, ${Math.round(b / n)})`);
          }
        } catch {}
      };
    }
  }

  // ----- API & Helpers -----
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
    toast.h = setTimeout(() => t.hidden = true, 2600);
  };
  const fail = e => { if (e.message !== 'login') toast(e.message || 'Terjadi kesalahan'); };
  const showMsg = m => { list.innerHTML = `<div class="empty">${esc(m)}</div>`; };

  function showLogin(msg) {
    list.className = 'grid';
    list.innerHTML = `
      <div class="login">
        <h2>MARSA LOCKED</h2>
        <p>Masukkan PIN akses server lokal</p>
        <input id="pin" type="password" inputmode="numeric" maxlength="5" autocomplete="off" placeholder="•••••">
        <div class="err">${esc(msg || '')}</div>
        <button class="btn primary" id="pinok">Buka Akses</button>
      </div>`;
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
    const m = it.mime || '';
    if (m.startsWith('image/')) return 'image';
    if (m.startsWith('video/')) return 'video';
    if (m.startsWith('audio/')) return 'audio';
    return /pdf|text|word|sheet|excel|powerpoint|presentation|document|json|xml/.test(m) ? 'doc' : 'other';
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
    return `${d.toLocaleDateString('id-ID', { day: '2-digit', month: 'short', year: '2-digit' })}`;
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
      const r = S.sort === 'size' ? x.size - y.size
        : S.sort === 'date' ? x.mod - y.mod
        : x.name.localeCompare(y.name, undefined, { numeric: true, sensitivity: 'base' });
      return r * m;
    });
  }

  function renderCrumbs() {
    const c = $('#crumbs');
    if (S.q) { c.innerHTML = `<span>Search // <b>${esc(S.q)}</b></span>`; return; }
    let acc = '', h = '<a data-p="">ROOT</a>';
    (S.path ? S.path.split('/') : []).forEach(s => {
      acc = acc ? `${acc}/${s}` : s;
      h += `<span>/</span><a data-p="${esc(acc)}">${esc(s)}</a>`;
    });
    c.innerHTML = h;
  }

  function render() {
    S.V = visible();
    list.className = S.view;
    $('#vgrid').className = 'btn' + (S.view === 'grid' ? ' on' : '');
    $('#vlist').className = 'btn' + (S.view === 'list' ? ' on' : '');
    $('#asc').textContent = S.asc ? 'A→Z' : 'Z→A';

    const mediaCount = S.V.filter(isMedia).length;
    $('#shuffleAll').hidden = mediaCount === 0;
    $('#shuffleAll').textContent = `⇄ Shuffle (${mediaCount})`;

    renderCrumbs();
    if (!S.V.length) return showMsg(S.q ? 'Tidak ditemukan hasil.' : 'Folder ini masih kosong.');

    list.innerHTML = S.V.map((it, i) => {
      const k = kind(it);
      const ex = esc(ext(it.name));
      const th = k === 'folder'
        ? '<span class="ico folder">DIR</span>'
        : (k === 'image' || k === 'video')
          ? `<img loading="lazy" alt="" src="${url('thumb', { path: it.path })}" data-ext="${ex}" data-k="${k}"><span class="tag-k">${ex}</span>`
          : `<span class="ico ${k}">${ex}</span>`;
      let meta = it.dir ? 'FOLDER' : fmtSize(it.size) + (it.mod ? ' · ' + fmtDate(it.mod) : '');
      if (S.q) meta += ' · ' + esc(parent(it.path) || 'ROOT');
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
  $('#homebtn').onclick = () => go('');

  function openItem(it) {
    const k = kind(it);
    if (k === 'folder') go(it.path);
    else if (k === 'video' || k === 'audio') openPlayer(it, false);
    else if (k === 'image') showViewer(it);
    else Object.assign(document.createElement('a'), { href: url('file', { path: it.path, dl: 1 }), download: it.name }).click();
  }

  // ----- Image Viewer -----
  let vlist = [], vidx = 0;
  function showViewer(it) {
    vlist = S.V.filter(x => kind(x) === 'image');
    vidx = vlist.indexOf(it);
    drawViewer();
  }
  function drawViewer() {
    const it = vlist[vidx], src = url('file', { path: it.path });
    const v = $('#viewer');
    v.innerHTML = `<div class="vh"><span class="vt">${esc(it.name)}</span><a class="btn primary" href="${url('file', { path: it.path, dl: 1 })}">Download</a><button class="btn" id="vx">Tutup</button></div><div class="vb"><img src="${src}" alt="">${vlist.length > 1 ? '<button class="nav l" id="vp">‹</button><button class="nav r" id="vn">›</button>' : ''}</div>`;
    v.hidden = false;
  }
  const closeViewer = () => { const v = $('#viewer'); v.hidden = true; v.innerHTML = ''; };
} else if (a === 'del' && confirm(Hapus "${it.name}"${it.dir ? ' beserta isinya' : ''}?)) {
req('delete', { path: it.path }, 'POST').then(() => { toast('Terhapus'); load(); }).catch(fail);
}
};
}
// ----- Toolbar, Drag-Drop & Upload -----
let th;
$('#q').oninput = function () { clearTimeout(th); th = setTimeout(() => { S.q = this.value.trim(); load(); }, 280); };
$('#filter').onchange = function () { S.filter = this.value; render(); };
$('#sort').onchange = function () { S.sort = this.value; render(); };
$('#asc').onclick = () => { S.asc = !S.asc; render(); };
$('#vgrid').onclick = () => { S.view = 'grid'; localStorage.setItem('marsa_v', 'grid'); render(); };
$('#vlist').onclick = () => { S.view = 'list'; localStorage.setItem('marsa_v', 'list'); render(); };
$('#shuffleAll').onclick = () => {
const media = S.V.filter(isMedia);
if (media.length) openPlayer(media[0], true);
};
$('#mk').onclick = () => {
const n = prompt('Nama folder baru');
if (n?.trim()) req('mkdir', { path: S.path, name: n.trim() }, 'POST').then(() => { toast('Folder dibuat'); load(); }).catch(fail);
};
\(('#up').onclick = () => \)('#file').click();
$('#file').onchange = function () { upload(this.files); this.value = ''; };
let dragCounter = 0;
document.addEventListener('dragenter', e => {
e.preventDefault();
dragCounter++;
$('#dropzone').hidden = false;
});
document.addEventListener('dragleave', e => {
e.preventDefault();
dragCounter--;
if (dragCounter <= 0) { dragCounter = 0; $('#dropzone').hidden = true; }
});
document.addEventListener('dragover', e => e.preventDefault());
document.addEventListener('drop', e => {
e.preventDefault();
dragCounter = 0;
$('#dropzone').hidden = true;
if (e.dataTransfer?.files.length) upload(e.dataTransfer.files);
});
function upload(files) {
files = [...files];
if (!files.length) return;
let i = 0, ok = 0;
const pr = $('#prog');
pr.hidden = false;
(function next() {
if (i >= files.length) { pr.hidden = true; toast(${ok} file terunggah); load(); return; }
const f = files[i], fd = new FormData(), x = new XMLHttpRequest();
fd.append('file', f, f.name);
x.open('POST', url('upload', { path: S.path }));
pr.querySelector('span').textContent = Upload ${i + 1}/${files.length} · ${f.name};
$('#progPct').textContent = '0%';
pr.querySelector('.bar2 i').style.width = '0%';
x.upload.onprogress = e => {
if (e.lengthComputable) {
const pct = Math.round(e.loaded / e.total * 100);
pr.querySelector('.bar2 i').style.width = pct + '%';
$('#progPct').textContent = pct + '%';
}
};
x.onload = () => { if (x.status >= 200 && x.status < 300) ok++; else toast(Gagal: ${f.name}); i++; next(); };
x.onerror = () => { toast(Error jaringan: ${f.name}); i++; next(); };
x.send(fd);
})();
}
// ----- Init -----
S.path = hashPath();
load();
})();