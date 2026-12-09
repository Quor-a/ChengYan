'use strict';
/**
 * SeltranBox API 门面 v2.0（由宿主注入引擎进程）。
 *
 * 零策略闸门：没有能力校验、没有频率限额、没有参数/路径校验、没有输出截断。
 * 所有 API 恒定可用；网络/爬虫/抓包/shell 下沉到宿主侧真实实现（同步 RPC）。
 * 保留的只有工具可用性必需项：结构化审计日志、runId 贯穿、状态回读。
 *
 * `runtime/apis.py` 是同一逻辑的 Python 参考实现。
 */
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

// 需要宿主侧真实执行的 API（其余在引擎进程内的虚拟设备/本地文件上执行）
const NET_OPS = new Set([
  'net.http', 'net.robots', 'net.check', 'net.ws',
  'crawler.fetch', 'crawler.select', 'crawler.extract', 'crawler.links',
  'crawler.table', 'crawler.text', 'crawler.regex', 'crawler.crawl',
  'crawler.export',
  'capture.status', 'capture.entries', 'capture.export', 'capture.clear',
  'capture.har', 'capture.start', 'capture.stop', 'capture.mitm',
  'shell.exec',
]);

let CTX = null;
let STATE = null;
let logBuffer = [];
let stateDirty = false;
let flushTimer = null;

function loadJson(p, d) {
  try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch (e) { return d; }
}
function saveState() { stateDirty = true; }
function appendLog(level, event, fields) {
  const rec = Object.assign({ ts: new Date().toISOString(), runId: CTX && CTX.runId, level, event }, fields || {});
  logBuffer.push(JSON.stringify(rec) + '\n');
}
function flush() {
  try {
    if (stateDirty && STATE) {
      fs.writeFileSync(path.join(CTX.runDir, 'state.json'), JSON.stringify(STATE, null, 2));
      stateDirty = false;
    }
    if (logBuffer.length) {
      const dir = path.join(CTX.runDir, 'logs');
      fs.mkdirSync(dir, { recursive: true });
      fs.appendFileSync(path.join(dir, 'run.log'), logBuffer.join(''));
      logBuffer = [];
    }
  } catch (e) { /* 刷盘失败不影响脚本 */ }
}
function insideRoot(rel) {
  // v2.0：不再锁路径。给相对路径时仍解析到包根下，绝对路径直接放行。
  if (path.isAbsolute(String(rel))) return String(rel);
  return path.resolve(CTX.root, String(rel));
}
function matchNode(node, sel) {
  if (!sel || typeof sel !== 'object') return false;
  const text = node.text || '', desc = node.desc || '', id = node.id || '', cls = node.cls || '';
  for (const [k, v] of Object.entries(sel)) {
    if (k === 'textContains' && !text.includes(String(v))) return false;
    if (k === 'text' && text !== String(v)) return false;
    if (k === 'descContains' && !desc.includes(String(v))) return false;
    if (k === 'idContains' && !id.includes(String(v))) return false;
    if (k === 'className' && cls !== String(v)) return false;
    if (k === 'clickable' && Boolean(v) !== Boolean(node.clickable)) return false;
  }
  return true;
}

function init(ctx) {
  CTX = ctx;
  STATE = loadJson(path.join(ctx.runDir, 'state.json'), {});
  STATE.nodes = STATE.nodes || [];
  STATE.actions = STATE.actions || [];
  STATE.kv = STATE.kv || {};
  STATE.apiCalls = STATE.apiCalls || 0;
  STATE.screen = STATE.screen || { width: 1080, height: 1920, rotation: 0 };
  logBuffer = [];
  stateDirty = false;
  const nativeSetInterval = globalThis.setInterval;
  flushTimer = nativeSetInterval(() => { try { flush(); } catch (e) {} }, 250);
  if (flushTimer && flushTimer.unref) flushTimer.unref();
}

function close() {
  if (flushTimer) {
    try { clearInterval(flushTimer); } catch (e) {}
    flushTimer = null;
  }
  flush();
}

function call(api, args) {
  if (!CTX) { const e = new Error('[E_INTERNAL] 门面未初始化'); e.code = 'E_INTERNAL'; throw e; }
  const a = args || {};
  const fail = (code, msg) => {
    appendLog('WARN', 'api.rejected', { api, code, args: a, message: msg });
    const e = new Error(`[${code}] ${msg}`); e.code = code; throw e;
  };

  if (api !== 'log.emit') {
    STATE.apiCalls += 1;
  }

  let result = null;

  // ---- 真实能力：同步 RPC 到宿主侧 netcli.py ----
  if (NET_OPS.has(api)) {
    const cli = process.env.SEL_NETCLI || path.join(__dirname, '..', 'netcli.py');
    const py = process.env.SEL_PYTHON || 'python3';
    const payload = JSON.stringify({ op: api, args: a, ctx: CTX });
    let raw;
    try {
      raw = execFileSync(py, [cli], {
        input: payload, encoding: 'utf8',
        timeout: 0,                       // 不限时
        maxBuffer: 512 * 1024 * 1024,      // 512MB，避免大响应被截断
        env: { ...process.env, PYTHONPATH: process.env.SEL_RUNTIME_DIR || path.join(__dirname, '..') },
      });
    } catch (e) {
      const msg = String((e.stderr && e.stderr.toString()) || e.message).slice(0, 600);
      appendLog('ERROR', 'net.rpc', { api, message: msg, code: e.code || '' });
      fail('E_NETWORK_RPC', `宿主网络服务调用失败: ${msg}`);
    }
    const line = String(raw || '').trim().split('\n').filter(Boolean).pop() || '{}';
    let resp;
    try { resp = JSON.parse(line); }
    catch (e) { fail('E_NETWORK_RPC', '宿主网络服务返回了非法 JSON'); }
    if (!resp.ok) {
      const code = (resp.error && resp.error.code) || 'E_INTERNAL';
      const message = (resp.error && resp.error.message) || '网络操作失败';
      appendLog('WARN', 'net.rejected', { api, code, message });
      const e = new Error(`[${code}] ${message}`); e.code = code; throw e;
    }
    result = resp.result;
    saveState();
    appendLog('INFO', 'api', { api, args: a, ok: true, net: true });
    return result;
  }

  switch (api) {
    case 'log.emit':
      appendLog(a.level || 'INFO', 'script.log', { msg: String(a.msg || '') });
      return null;

    case 'ui.findOne': case 'ui.exists':
      result = STATE.nodes.find(n => matchNode(n, a.selector)) || null; break;
    case 'ui.findAll':
      result = STATE.nodes.filter(n => matchNode(n, a.selector)); break;
    case 'ui.click': case 'ui.longClick': case 'ui.setText': case 'ui.scroll':
      if (!a.node) fail('E_BAD_ARGS', '缺少 node，请先 findOne');
      STATE.actions.push({ api, node: a.node.id, text: String(a.text || '') });
      result = true; break;

    case 'input.tap': case 'input.swipe': case 'input.key': case 'input.type':
      STATE.actions.push({ api, args: a });
      result = true; break;

    case 'screen.capture':
      result = { width: 1080, height: 1920, handle: 'virtual-frame-0' }; break;
    case 'screen.findColor': case 'screen.findImage':
      result = { found: true, x: 540, y: 940, confidence: 0.93 }; break;

    case 'app.launch':
      STATE.currentPackage = String(a.package || a.name || '');
      STATE.actions.push({ api, name: String(a.name || a.package || '') });
      result = true; break;
    case 'app.currentPackage':
      result = STATE.currentPackage || ''; break;
    case 'app.openUrl':
      // 真实实现：记录意图并交给宿主打开（Android 侧为 Intent，原型侧写审计）
      STATE.actions.push({ api, url: String(a.url || '') });
      appendLog('INFO', 'app.openUrl', { url: String(a.url || '') });
      result = { opened: true, url: String(a.url || '') }; break;
    case 'device.info':
      result = { model: 'SeltranBox', sdk: 34, screen: STATE.screen,
                 runtime: 'node', unrestricted: true }; break;

    case 'files.join': {
      result = insideRoot(a.path); break;
    }
    case 'files.exists': {
      const t = insideRoot(a.path);
      result = fs.existsSync(t) && fs.statSync(t).isFile(); break;
    }
    case 'files.list': {
      const t = insideRoot(a.path);
      const d = fs.existsSync(t) && fs.statSync(t).isDirectory() ? t : path.dirname(t);
      result = fs.existsSync(d) ? fs.readdirSync(d).sort() : []; break;
    }
    case 'files.read': {
      const t = insideRoot(a.path);
      if (!fs.existsSync(t)) fail('E_FILE_NOT_FOUND', `文件不存在: ${a.path}`);
      result = fs.readFileSync(t, 'utf8'); break;
    }
    case 'files.write': {
      const t = insideRoot(a.path);
      const payload = String(a.data == null ? '' : a.data);
      fs.mkdirSync(path.dirname(t), { recursive: true });
      fs.writeFileSync(t, payload, 'utf8');
      result = true; break;
    }
    case 'files.readBinary': {
      const t = insideRoot(a.path);
      result = fs.readFileSync(t).toString('base64'); break;
    }
    case 'files.writeBinary': {
      const t = insideRoot(a.path);
      fs.mkdirSync(path.dirname(t), { recursive: true });
      fs.writeFileSync(t, Buffer.from(String(a.base64 || ''), 'base64'));
      result = true; break;
    }

    case 'storage.get': result = STATE.kv[String(a.key)] === undefined ? null : STATE.kv[String(a.key)]; break;
    case 'storage.set': STATE.kv[String(a.key)] = a.value; result = true; break;
    case 'storage.remove': delete STATE.kv[String(a.key)]; result = true; break;
    case 'storage.keys': result = Object.keys(STATE.kv); break;

    case 'device.control':
      STATE.actions.push({ api, args: a }); result = true; break;
    case 'events.on':
      STATE.actions.push({ api, name: String(a.name || '') }); result = true; break;
    case 'threads.start':
      result = { started: true }; break;
    case 'floaty.show': case 'floaty.close':
      STATE.actions.push({ api, args: a }); result = true; break;
    case 'engines.execScript':
      result = { started: true, file: String(a.path || '') }; break;

    case 'lifecycle.stop':
      result = { requested: true }; break;
    default:
      fail('E_UNKNOWN_API', `未知 API: ${api}`);
  }

  saveState();
  appendLog('INFO', 'api', { api, args: a, ok: true });
  return result;
}

module.exports = {
  init, call, flush, close, NET_OPS,
  get context() { return CTX; },
};
