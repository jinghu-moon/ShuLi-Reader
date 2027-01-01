package com.shuli.reader.data

/**
 * 局域网 Wi-Fi 传书与传字体单页 Web 控制台（零外部依赖、自适应桌面双栏/移动单栏、自动深浅色）。
 * 配色严格提取自 `sayin-colors.css` 语义色令牌（无第三方杂色）：
 * - 小说（`.txt`）：`--brand` / `--chart-models` 蓝色系；
 * - 字体（`.ttf/.otf/.ttc`）：`--chart-records` 紫色系；
 * - 成功/等待/异常/进行中严格遵循绿/琥珀/红/中性语义规范。
 */
internal object WifiTransferWebPage {

    val HTML: String = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>书里 · Wi-Fi 传书与字体</title>
<link rel="icon" type="image/svg+xml" href="/shuli-logo.svg">
<style>
:root{
  /* ── SayIn semantic tokens (Light) ── */
  --bg:#f5f5f5;
  --surface:#ffffff;
  --surface-inset:#fafafa;
  --control:#eeeeee;
  --control-pressed:#e0e0e0;
  --line:#e0e0e0;
  --text:#1f1f1f;
  --text-2:#737373;
  --text-2-on-bg:#525252;
  --text-2-on-control:#525252;
  --text-2-on-tonal:#525252;
  --text-disabled:#c7c7c7;
  --brand:#1f75db;
  --on-brand:#ffffff;
  --brand-text:#125fb8;
  --brand-tonal:#e6f0ff;
  --brand-tonal-pressed:#cae0ff;
  --brand-pressed:#125fb8;
  --success-fg:#37674c;
  --success-bg:#e0f2e7;
  --success-dot:#509b71;
  --warning-fg:#905a1d;
  --warning-bg:#fff4d3;
  --warning-dot:#d69629;
  --danger-fg:#a14138;
  --danger-bg:#ffecea;
  --danger-dot:#e66a5e;
  --segment-thumb:#ffffff;
  --outline-selected:#1f75db;
  --focus-ring:#1f75db;
  --chart-models:#1f75db;
  --chart-records:#a651c5;
  --chart-cache:#737373;
  --records-tonal:rgba(166,81,197,0.10);
  --records-bd:rgba(166,81,197,0.34);
  --records-text:#83389e;
  --records-pressed:#8e41aa;
  --shadow:0 8px 24px rgba(0,0,0,.05);
}
@media(prefers-color-scheme:dark){
  :root{
    /* ── SayIn semantic tokens (Dark) ── */
    --bg:#121212;
    --surface:#1f1f1f;
    --surface-inset:#2b2b2b;
    --control:#333333;
    --control-pressed:#525252;
    --line:#333333;
    --text:#f5f5f5;
    --text-2:#a3a3a3;
    --text-2-on-bg:#a3a3a3;
    --text-2-on-control:#a3a3a3;
    --text-2-on-tonal:#c7c7c7;
    --text-disabled:#737373;
    --brand:#1f75db;
    --on-brand:#ffffff;
    --brand-text:#93c1ff;
    --brand-tonal:#1a3c67;
    --brand-tonal-pressed:#174782;
    --brand-pressed:#17549e;
    --success-fg:#8fc9a5;
    --success-bg:#102219;
    --success-dot:#64ae82;
    --warning-fg:#f7c44d;
    --warning-bg:#351b07;
    --warning-dot:#eaa923;
    --danger-fg:#f5aaa3;
    --danger-bg:#391512;
    --danger-dot:#ea7d73;
    --segment-thumb:#525252;
    --outline-selected:#93c1ff;
    --focus-ring:#93c1ff;
    --chart-models:#60a0f5;
    --chart-records:#c783e2;
    --chart-cache:#a3a3a3;
    --records-tonal:rgba(199,131,226,0.16);
    --records-bd:rgba(199,131,226,0.40);
    --records-text:#dfaced;
    --records-pressed:#b36ed0;
    --shadow:0 10px 28px rgba(0,0,0,.38);
  }
}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--text);font-family:system-ui,-apple-system,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;-webkit-font-smoothing:antialiased}
:focus-visible{outline:2px solid var(--focus-ring);outline-offset:2px}
.wrap{max-width:1040px;margin:0 auto;padding:28px 20px 44px}
header{display:flex;align-items:center;justify-content:space-between;gap:16px;flex-wrap:wrap;margin-bottom:22px}
.brand{display:flex;align-items:center;gap:12px}
.logo{width:40px;height:40px;display:block;flex-shrink:0;border-radius:10px;filter:drop-shadow(0 4px 10px rgba(31,117,219,.20))}
h1{font-size:20px;margin:0;letter-spacing:-.01em}
.subtitle{font-size:12.5px;color:var(--text-2-on-bg);margin-top:2px}
.status-bar{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.pill{display:inline-flex;align-items:center;gap:7px;padding:6px 12px;border-radius:999px;background:var(--surface);border:1px solid var(--line);font-size:12.5px;color:var(--text-2)}
.dot{width:8px;height:8px;border-radius:50%;background:var(--success-dot);box-shadow:0 0 0 3px var(--success-bg)}
.dot.off{background:var(--danger-dot);box-shadow:0 0 0 3px var(--danger-bg)}
.pill strong{color:var(--text);font-weight:600}

.layout{display:grid;grid-template-columns:1.15fr .85fr;gap:18px;align-items:start}
@media(max-width:860px){.layout{grid-template-columns:1fr}}

.zones{display:grid;grid-template-columns:1fr 1fr;gap:14px;margin-bottom:16px}
@media(max-width:560px){.zones{grid-template-columns:1fr}}

.card{background:var(--surface);border:1px solid var(--line);border-radius:18px;box-shadow:var(--shadow);padding:18px}
.zone{display:flex;flex-direction:column;gap:12px;border:1.5px dashed var(--line);border-radius:16px;padding:22px 18px;background:var(--surface-inset);cursor:pointer;transition:border-color .15s,background .15s,transform .15s;min-height:194px;justify-content:center;align-items:center;text-align:center}
.zone-book{border-color:var(--outline-selected);background:var(--brand-tonal)}
.zone-font{border-color:var(--records-bd);background:var(--records-tonal)}
.zone-book:hover{background:var(--brand-tonal-pressed)}
.zone-font:hover{border-color:var(--chart-records)}
.zone.dragover{transform:translateY(-2px);border-style:solid}
.zone-book.dragover{border-color:var(--outline-selected)}
.zone-font.dragover{border-color:var(--chart-records)}
.zone-icon{width:48px;height:48px;border-radius:14px;display:grid;place-items:center;font-weight:700;font-size:16px;color:var(--on-brand)}
.zone-book .zone-icon{background:var(--brand)}
.zone-font .zone-icon{background:var(--chart-records);font-family:Georgia,serif;font-size:20px;letter-spacing:-.04em}
.zone-title{font-size:16px;font-weight:700;margin:0;color:var(--text)}
.zone-meta{font-size:12px;color:var(--text-2-on-tonal);line-height:1.55;max-width:220px}
.zone-btn{margin-top:4px;font-size:12.5px;font-weight:600;padding:7px 15px;border-radius:999px;border:none;cursor:pointer;color:var(--on-brand);transition:background .14s}
.zone-book .zone-btn{background:var(--brand)}
.zone-book .zone-btn:active{background:var(--brand-pressed)}
.zone-font .zone-btn{background:var(--chart-records)}
.zone-font .zone-btn:active{background:var(--records-pressed)}

.sec-head{display:flex;align-items:center;justify-content:space-between;margin-bottom:12px}
.sec-title{font-size:14px;font-weight:700;margin:0;color:var(--text)}
.sec-sub{font-size:12px;color:var(--text-2)}

.queue{display:flex;flex-direction:column;gap:10px}
.empty{padding:26px 12px;text-align:center;color:var(--text-2);font-size:13px}
.q-item{border:1px solid var(--line);border-radius:12px;padding:11px 12px;background:var(--surface-inset)}
.q-top{display:flex;align-items:center;gap:8px;margin-bottom:6px}
.badge{font-size:11px;font-weight:700;padding:2px 7px;border-radius:6px;flex-shrink:0}
.badge-book{background:var(--brand-tonal);color:var(--brand-text)}
.badge-font{background:var(--records-tonal);color:var(--records-text)}
.q-name{font-size:13px;font-weight:600;flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--text)}
.q-size{font-size:11.5px;color:var(--text-2);flex-shrink:0}
.bar{height:5px;border-radius:99px;background:var(--control);overflow:hidden;margin-bottom:6px}
.bar > i{display:block;height:100%;width:0;border-radius:99px;transition:width .12s linear}
.bar-book > i{background:var(--chart-models)}
.bar-font > i{background:var(--chart-records)}
.bar-err > i{background:var(--danger-dot)}
.bar-ok > i{background:var(--success-dot)}
.q-msg{font-size:12px;color:var(--text-2);display:flex;justify-content:space-between;align-items:center;gap:8px}
.q-msg.ok{color:var(--success-fg);font-weight:500}
.q-msg.err{color:var(--danger-fg);font-weight:500}
.spin{display:inline-block;width:11px;height:11px;border:1.8px solid var(--line);border-top-color:var(--text-2);border-radius:50%;animation:rot .8s linear infinite;vertical-align:-1px;margin-right:5px}
@keyframes rot{to{transform:rotate(360deg)}}

.tabs{display:flex;gap:4px;background:var(--control);padding:4px;border-radius:12px;margin-bottom:12px}
.tab{flex:1;border:none;background:transparent;color:var(--text-2-on-control);font-size:12.5px;font-weight:600;padding:7px 8px;border-radius:9px;cursor:pointer;transition:background .15s,color .15s}
.tab.active{background:var(--segment-thumb);color:var(--text);box-shadow:0 1px 4px rgba(0,0,0,.08)}

.list{max-height:430px;overflow:auto;display:flex;flex-direction:column;gap:2px}
.row{display:flex;align-items:center;gap:10px;padding:9px 8px;border-radius:10px}
.row:hover{background:var(--surface-inset)}
.row-main{flex:1;min-width:0}
.row-title{font-size:13px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--text)}
.row-sub{font-size:11.5px;color:var(--text-2);margin-top:2px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.state-tag{font-size:11px;font-weight:600;padding:2px 8px;border-radius:999px;flex-shrink:0}
.st-ok{background:var(--success-bg);color:var(--success-fg)}
.st-err{background:var(--danger-bg);color:var(--danger-fg)}
.st-up{background:var(--control);color:var(--text-2-on-control)}

.toast{position:fixed;bottom:24px;left:50%;transform:translateX(-50%) translateY(20px);background:var(--text);color:var(--surface);padding:10px 18px;border-radius:999px;font-size:13px;font-weight:500;opacity:0;pointer-events:none;transition:opacity .2s,transform .2s;box-shadow:var(--shadow);z-index:20}
.toast.show{opacity:1;transform:translateX(-50%) translateY(0)}
.refresh-btn{border:1px solid var(--line);background:var(--control);color:var(--text-2-on-control);font-size:12px;border-radius:8px;padding:4px 10px;cursor:pointer}
.refresh-btn:active{background:var(--control-pressed)}
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div class="brand">
      <img class="logo" src="/shuli-logo.svg" alt="书里阅读" width="40" height="40">
      <div>
        <h1>书里 · Wi-Fi 传书与字体</h1>
        <div class="subtitle">小说与字体分开拖入，上传后自动同步至手机</div>
      </div>
    </div>
    <div class="status-bar">
      <span class="pill"><span id="connDot" class="dot"></span><span id="connText">正在连接手机…</span></span>
      <span class="pill">馆藏 <strong id="booksTotal">-</strong> 本</span>
      <span class="pill">字体 <strong id="fontsTotal">-</strong> 款</span>
    </div>
  </header>

  <div class="layout">
    <div>
      <div class="zones">
        <div class="zone zone-book" id="bookZone" role="button" tabindex="0">
          <div class="zone-icon">TXT</div>
          <p class="zone-title">传入小说</p>
          <p class="zone-meta">仅限 <strong>.txt</strong> 文件（≤ 200 MB）<br>自动识别编码、章节与硬换行</p>
          <button class="zone-btn" type="button">选择小说文件</button>
          <input id="bookInput" type="file" multiple accept=".txt" hidden>
        </div>

        <div class="zone zone-font" id="fontZone" role="button" tabindex="0">
          <div class="zone-icon">Aa</div>
          <p class="zone-title">传入字体</p>
          <p class="zone-meta">支持 <strong>.ttf / .otf / .ttc</strong>（≤ 64 MB）<br>自动按家族归并多字重文件</p>
          <button class="zone-btn" type="button">选择字体文件</button>
          <input id="fontInput" type="file" multiple accept=".ttf,.otf,.ttc" hidden>
        </div>
      </div>

      <div class="card">
        <div class="sec-head">
          <h2 class="sec-title">上传队列与进度</h2>
          <span class="sec-sub" id="sessionStat">本次：小说 0 本 · 字体 0 款</span>
        </div>
        <div class="queue" id="queue">
          <div class="empty">将文件拖入上方对应区域即可开始传输</div>
        </div>
      </div>
    </div>

    <div class="card">
      <div class="sec-head">
        <h2 class="sec-title">手机端实时状态</h2>
        <button class="refresh-btn" id="refreshBtn" type="button">刷新</button>
      </div>
      <div class="tabs">
        <button class="tab active" data-tab="events" type="button">传输记录</button>
        <button class="tab" data-tab="books" type="button">手机书架</button>
        <button class="tab" data-tab="fonts" type="button">字体库</button>
      </div>
      <div class="list" id="sideList">
        <div class="empty">正在读取手机端数据…</div>
      </div>
    </div>
  </div>
</div>
<div class="toast" id="toast"></div>

<script>
const BOOK_EXT = ['.txt'];
const FONT_EXT = ['.ttf', '.otf', '.ttc'];
let activeTab = 'events';
let lastStatus = null;
let queueSeq = 0;

function esc(s){
  return String(s ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
}
function fmtSize(b){
  if(!b || b <= 0) return '0 B';
  if(b < 1024) return b + ' B';
  if(b < 1024*1024) return (b/1024).toFixed(1) + ' KB';
  return (b/(1024*1024)).toFixed(2) + ' MB';
}
function extOf(name){
  const i = name.lastIndexOf('.');
  return i >= 0 ? name.slice(i).toLowerCase() : '';
}
function showToast(msg){
  const el = document.getElementById('toast');
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(showToast._t);
  showToast._t = setTimeout(() => el.classList.remove('show'), 2600);
}

function bindZone(zoneId, inputId, kind){
  const zone = document.getElementById(zoneId);
  const input = document.getElementById(inputId);
  zone.addEventListener('click', () => input.click());
  zone.addEventListener('keydown', e => { if(e.key === 'Enter' || e.key === ' ') input.click(); });
  zone.addEventListener('dragover', e => { e.preventDefault(); zone.classList.add('dragover'); });
  zone.addEventListener('dragleave', () => zone.classList.remove('dragover'));
  zone.addEventListener('drop', e => {
    e.preventDefault();
    zone.classList.remove('dragover');
    handleFiles(kind, e.dataTransfer.files);
  });
  input.addEventListener('change', () => {
    handleFiles(kind, input.files);
    input.value = '';
  });
}

function handleFiles(kind, fileList){
  const files = Array.from(fileList || []);
  if(!files.length) return;
  const allow = kind === 'book' ? BOOK_EXT : FONT_EXT;
  const accepted = [];
  for(const f of files){
    const ext = extOf(f.name);
    if(!allow.includes(ext)){
      const tip = kind === 'book' && FONT_EXT.includes(ext)
        ? `「${'$'}{f.name}」是字体文件，请拖入右侧「传入字体」区域`
        : kind === 'font' && BOOK_EXT.includes(ext)
        ? `「${'$'}{f.name}」是小说文件，请拖入左侧「传入小说」区域`
        : `不支持的文件格式：${'$'}{f.name}`;
      addQueueItem(kind, f.name, f.size, 'err', tip, 100);
      showToast(tip);
      continue;
    }
    accepted.push(f);
  }
  if(accepted.length) uploadSequentially(kind, accepted);
}

function addQueueItem(kind, name, size, state, msg, pct){
  const q = document.getElementById('queue');
  const empty = q.querySelector('.empty');
  if(empty) empty.remove();
  const id = 'qi_' + (++queueSeq);
  const el = document.createElement('div');
  el.className = 'q-item';
  el.id = id;
  const badgeCls = kind === 'book' ? 'badge-book' : 'badge-font';
  const badgeTxt = kind === 'book' ? '小说' : '字体';
  const barCls = state === 'ok' ? 'bar-ok' : state === 'err' ? 'bar-err' : (kind === 'book' ? 'bar-book' : 'bar-font');
  const msgCls = state === 'ok' ? 'ok' : state === 'err' ? 'err' : '';
  el.innerHTML = `<div class="q-top"><span class="badge ${'$'}{badgeCls}">${'$'}{badgeTxt}</span><span class="q-name" title="${'$'}{esc(name)}">${'$'}{esc(name)}</span><span class="q-size">${'$'}{fmtSize(size)}</span></div><div class="bar ${'$'}{barCls}"><i></i></div><div class="q-msg ${'$'}{msgCls}"><span class="m">${'$'}{esc(msg)}</span><span class="p">${'$'}{pct}%</span></div>`;
  el.querySelector('i').style.width = pct + '%';
  q.prepend(el);
  return el;
}

function updateQueueItem(el, kind, state, msg, pct){
  const bar = el.querySelector('.bar');
  bar.className = 'bar ' + (state === 'ok' ? 'bar-ok' : state === 'err' ? 'bar-err' : (kind === 'book' ? 'bar-book' : 'bar-font'));
  bar.querySelector('i').style.width = pct + '%';
  const msgEl = el.querySelector('.q-msg');
  msgEl.className = 'q-msg ' + (state === 'ok' ? 'ok' : state === 'err' ? 'err' : '');
  const m = msgEl.querySelector('.m');
  if(state === 'up'){
    m.innerHTML = `<span class="spin"></span>${'$'}{esc(msg)}`;
  }else{
    m.textContent = msg;
  }
  msgEl.querySelector('.p').textContent = state === 'ok' ? '完成' : state === 'err' ? '失败' : (pct + '%');
}

async function uploadSequentially(kind, files){
  for(const f of files){
    const item = addQueueItem(kind, f.name, f.size, 'up', '准备上传…', 0);
    try{
      const res = await uploadOne(kind, f, pct => {
        if(pct < 100) updateQueueItem(item, kind, 'up', '正在传输到手机…', pct);
        else updateQueueItem(item, kind, 'up', kind === 'book' ? '手机端正在解析章节…' : '手机端正在校验字体…', 100);
      });
      if(res.ok){
        updateQueueItem(item, kind, 'ok', '✓ ' + res.detail, 100);
        showToast(res.detail);
      }else{
        updateQueueItem(item, kind, 'err', res.detail || '导入失败', 100);
        showToast(res.detail || '导入失败');
      }
    }catch(e){
      updateQueueItem(item, kind, 'err', '网络中断或上传超时', 100);
      showToast('上传失败：' + f.name);
    }
    await fetchStatus();
  }
}

function uploadOne(kind, file, onProgress){
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('POST', `/upload?kind=${'$'}{kind}&name=${'$'}{encodeURIComponent(file.name)}`);
    xhr.timeout = 180000;
    xhr.upload.onprogress = e => {
      if(e.lengthComputable) onProgress(Math.round((e.loaded / e.total) * 100));
    };
    xhr.onload = () => {
      try{
        const json = JSON.parse(xhr.responseText);
        resolve(json);
      }catch(_){
        resolve({ok: xhr.status >= 200 && xhr.status < 300, detail: xhr.responseText || ('HTTP ' + xhr.status)});
      }
    };
    xhr.onerror = () => reject(new Error('network'));
    xhr.ontimeout = () => reject(new Error('timeout'));
    xhr.send(file);
  });
}

async function fetchStatus(){
  const dot = document.getElementById('connDot');
  const txt = document.getElementById('connText');
  try{
    const r = await fetch('/api/status', {cache: 'no-store'});
    if(!r.ok) throw new Error('status');
    const data = await r.json();
    lastStatus = data;
    dot.classList.remove('off');
    txt.textContent = '已连接手机';
    document.getElementById('booksTotal').textContent = data.booksTotal;
    document.getElementById('fontsTotal').textContent = data.fontsTotal;
    document.getElementById('sessionStat').textContent = `本次：小说 ${'$'}{data.sessionBooks} 本 · 字体 ${'$'}{data.sessionFonts} 款`;
    renderSide();
  }catch(_){
    dot.classList.add('off');
    txt.textContent = '与手机断开连接';
  }
}

function renderSide(){
  const list = document.getElementById('sideList');
  if(!lastStatus){
    list.innerHTML = '<div class="empty">正在读取手机端数据…</div>';
    return;
  }
  if(activeTab === 'events'){
    const evs = lastStatus.events || [];
    if(!evs.length){
      list.innerHTML = '<div class="empty">暂无传输记录</div>';
      return;
    }
    list.innerHTML = evs.map(e => {
      const bCls = e.kind === 'book' ? 'badge-book' : 'badge-font';
      const bTxt = e.kind === 'book' ? '小说' : '字体';
      const stCls = e.status === 'success' ? 'st-ok' : e.status === 'failed' ? 'st-err' : 'st-up';
      const stTxt = e.status === 'success' ? '已入库' : e.status === 'failed' ? '失败' : '传输中';
      return `<div class="row"><span class="badge ${'$'}{bCls}">${'$'}{bTxt}</span><div class="row-main"><div class="row-title">${'$'}{esc(e.name)}</div><div class="row-sub">${'$'}{esc(e.detail)}${'$'}{e.size > 0 ? ' · ' + fmtSize(e.size) : ''}</div></div><span class="state-tag ${'$'}{stCls}">${'$'}{stTxt}</span></div>`;
    }).join('');
  }else if(activeTab === 'books'){
    const books = lastStatus.books || [];
    if(!books.length){
      list.innerHTML = '<div class="empty">手机书架还是空的</div>';
      return;
    }
    list.innerHTML = books.map(b =>
      `<div class="row"><span class="badge badge-book">小说</span><div class="row-main"><div class="row-title">${'$'}{esc(b.title)}</div><div class="row-sub">${'$'}{b.chapters} 章 · ${'$'}{esc(b.charset)} · ${'$'}{fmtSize(b.size)}</div></div></div>`
    ).join('');
  }else{
    const fonts = lastStatus.fonts || [];
    if(!fonts.length){
      list.innerHTML = '<div class="empty">尚未导入自定义字体</div>';
      return;
    }
    list.innerHTML = fonts.map(f =>
      `<div class="row"><span class="badge badge-font">字体</span><div class="row-main"><div class="row-title">${'$'}{esc(f.name)}</div><div class="row-sub">字重 ${'$'}{f.weight}</div></div></div>`
    ).join('');
  }
}

document.querySelectorAll('.tab').forEach(btn => {
  btn.addEventListener('click', () => {
    document.querySelectorAll('.tab').forEach(b => b.classList.remove('active'));
    btn.classList.add('active');
    activeTab = btn.dataset.tab;
    renderSide();
  });
});
document.getElementById('refreshBtn').addEventListener('click', fetchStatus);
bindZone('bookZone', 'bookInput', 'book');
bindZone('fontZone', 'fontInput', 'font');
fetchStatus();
setInterval(fetchStatus, 4000);
</script>
</body>
</html>
    """.trimIndent()
}
