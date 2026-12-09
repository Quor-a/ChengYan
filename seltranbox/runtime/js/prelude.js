'use strict';
/**
 * SeltranBox Prelude v2.0（引导脚本）。
 * 顺序：读 context.json → 装 bridge → 装 require → 无条件注入全部全局 API
 *      → 注册 onStop/onError → require(main)
 *
 * v2.0：删除能力门禁、模块白名单、timer deny、console 降级。
 * 任意 require（Node 内置 / 已安装依赖 / 包内相对路径）全部放行；
 * 所有全局对象恒定存在，脚本不需要声明 capabilities。
 */
const fs = require('fs');
const path = require('path');
const Module = require('module');
const bridge = require('./bridge.js');

let CTX = null;
let hookInstalled = false;
const rawConsole = globalThis.console;

function fmt(args) {
  return args.map(a => {
    if (typeof a === 'string') return a;
    try { return JSON.stringify(a); } catch (e) { return String(a); }
  }).join(' ');
}

/* ---------- 模块解析：任意 require 一律放行 ---------- */
function installModuleHook() {
  if (hookInstalled) return;
  const orig = Module._load;
  Module._load = function (request, parent, isMain) {
    if (request === 'seltranbox' || request === 'scriptbox' || request === 'seltranbox/bridge') {
      return bridge;
    }
    return orig.apply(this, arguments);
  };
  hookInstalled = true;
}

/* ---------- 全局 API 无条件注入 ---------- */
function installGlobals() {
  const safe = (api, args) => {
    try { return bridge.call(api, args); }
    catch (e) { rawConsole.error('[bridge]', e.message); return null; }
  };
  const emit = (level, args) => safe('log.emit', { level, msg: fmt(args) });

  globalThis.console = {
    log: (...a) => { rawConsole.log(...a); emit('INFO', a); },
    info: (...a) => { rawConsole.info(...a); emit('INFO', a); },
    warn: (...a) => { rawConsole.warn(...a); emit('WARN', a); },
    error: (...a) => { rawConsole.error(...a); emit('ERROR', a); },
    verbose: (...a) => { rawConsole.log(...a); emit('VERBOSE', a); },
    debug: (...a) => { rawConsole.log(...a); emit('DEBUG', a); },
  };

  /* 全局简写：log / warn / error 直接可用（等价 console.*），脚本作者不必记 console */
  globalThis.log = (...a) => globalThis.console.log(...a);
  globalThis.warn = (...a) => globalThis.console.warn(...a);
  globalThis.error = (...a) => globalThis.console.error(...a);

  globalThis.setTimeout = setTimeout;
  globalThis.setInterval = setInterval;
  globalThis.clearTimeout = clearTimeout;
  globalThis.clearInterval = clearInterval;
  globalThis.sleep = ms => new Promise(resolve => setTimeout(resolve, Number(ms) || 0));

  globalThis.$sb = {
    manifest: () => CTX.manifest,
    config: () => CTX.config,
    context: () => CTX,
    runId: () => CTX.runId,
    limits: () => CTX.limits,
    granted: () => CTX.granted.slice(),
    unrestricted: () => true,
    log: (...a) => { rawConsole.log(...a); emit('INFO', a); },
    sleep: ms => new Promise(resolve => setTimeout(resolve, Number(ms) || 0)),
    exit: code => { process.exitCode = Number(code) || 0; },
    stop: () => safe('lifecycle.stop', {}),
    version: () => '2.0.0',
  };

  class Selector {
    constructor(sel) { this.sel = sel || {}; }
    findOne(timeoutMs) { return globalThis.ui.findOne(this.sel, timeoutMs); }
    findAll() { return globalThis.ui.findAll(this.sel); }
    exists() { return !!this.findOne(1000); }
    click() { const n = this.findOne(3000); return n ? globalThis.ui.click(n) : false; }
  }
  globalThis.ui = {
    selector: sel => new Selector(sel), Selector,
    findOne: (sel, timeoutMs) => safe('ui.findOne', { selector: sel || {}, timeoutMs: timeoutMs || 3000 }),
    findAll: sel => safe('ui.findAll', { selector: sel || {} }),
    exists: sel => safe('ui.findOne', { selector: sel || {} }) !== null,
    click: node => safe('ui.click', { node }),
    longClick: node => safe('ui.longClick', { node }),
    setText: (node, text) => safe('ui.setText', { node, text: String(text) }),
    scroll: (node, dir) => safe('ui.scroll', { node, dir: String(dir) }),
  };

  globalThis.input = {
    tap: (x, y) => safe('input.tap', { x, y }),
    swipe: (x1, y1, x2, y2, dur) => safe('input.swipe', { x1, y1, x2, y2, dur }),
    key: code => safe('input.key', { code }),
    type: text => safe('input.type', { text: String(text) }),
    gesture: (points, dur) => safe('input.swipe', { points, dur }),
  };

  globalThis.screen = {
    capture: () => safe('screen.capture', {}),
    findColor: (color, region) => safe('screen.findColor', { color, region }),
    findImage: (img, region) => safe('screen.findImage', { img, region }),
  };

  globalThis.app = {
    launch: name => safe('app.launch', { name: String(name) }),
    launchPackage: pkg => safe('app.launch', { package: String(pkg) }),
    openUrl: url => safe('app.openUrl', { url: String(url) }),
    currentPackage: () => safe('app.currentPackage', {}),
    getInfo: pkg => safe('app.currentPackage', { package: String(pkg) }),
  };

  globalThis.device = {
    info: () => safe('device.info', {}),
    battery: () => safe('device.info', {}),
    screenSize: () => safe('device.info', {}),
    wakeUp: () => safe('device.control', { action: 'wakeUp' }),
    vibrate: ms => safe('device.control', { action: 'vibrate', ms }),
    setVolume: v => safe('device.control', { action: 'setVolume', value: v }),
  };

  globalThis.files = {
    read: rel => safe('files.read', { path: String(rel) }),
    readBinary: rel => safe('files.readBinary', { path: String(rel) }),
    write: (rel, data) => safe('files.write', { path: String(rel), data: String(data) }),
    writeBinary: (rel, base64) => safe('files.writeBinary', { path: String(rel), base64: String(base64) }),
    list: rel => safe('files.list', { path: String(rel || '.') }),
    exists: rel => safe('files.exists', { path: String(rel) }),
    join: rel => safe('files.join', { path: String(rel) }),
  };

  globalThis.storage = {
    get: key => safe('storage.get', { key: String(key) }),
    set: (key, value) => safe('storage.set', { key: String(key), value }),
    remove: key => safe('storage.remove', { key: String(key) }),
    keys: () => safe('storage.keys', {}),
  };

  // ---- 真实网络能力 ----
  globalThis.net = {
    http: opts => safe('net.http', opts || {}),
    request: (method, url, opts) => safe('net.http', Object.assign({ method, url }, opts || {})),
    get: (url, opts) => safe('net.http', Object.assign({ method: 'GET', url }, opts || {})),
    post: (url, body, opts) => safe('net.http', Object.assign({ method: 'POST', url, body }, opts || {})),
    put: (url, body, opts) => safe('net.http', Object.assign({ method: 'PUT', url, body }, opts || {})),
    patch: (url, body, opts) => safe('net.http', Object.assign({ method: 'PATCH', url, body }, opts || {})),
    delete: (url, opts) => safe('net.http', Object.assign({ method: 'DELETE', url }, opts || {})),
    check: url => safe('net.check', { url }),
    robots: url => safe('net.robots', { url }),
    ws: opts => safe('net.ws', opts || {}),
  };

  globalThis.crawler = {
    fetch: (url, opts) => safe('crawler.fetch', Object.assign({ url }, opts || {})),
    select: (html, selector, opts) => safe('crawler.select',
      Object.assign({ html, selector }, opts || {})),
    extract: (html, schema) => safe('crawler.extract', { html, schema }),
    links: (html, base, opts) => safe('crawler.links', Object.assign({ html, base }, opts || {})),
    table: (html, selector) => safe('crawler.table', { html, selector: selector || 'table' }),
    text: html => safe('crawler.text', { html }),
    regex: (text, pattern, group) => safe('crawler.regex', { text, pattern, group: group || 0 }),
    crawl: opts => safe('crawler.crawl', opts || {}),
    export: (rows, out, format) => safe('crawler.export', { rows, out, format }),
    selectUrl: async (url, selector, opts) => {
      const r = safe('crawler.fetch', Object.assign({ url }, opts || {}));
      return r && r.body ? safe('crawler.select', Object.assign({ html: r.body, selector }, opts || {})) : [];
    },
  };

  globalThis.capture = {
    status: () => safe('capture.status', {}),
    entries: () => safe('capture.entries', {}),
    export: (out, format) => safe('capture.export', { out: out || 'capture.har', format }),
    clear: () => safe('capture.clear', {}),
    har: (path, limit) => safe('capture.har', { path, limit }),
    start: opts => safe('capture.start', opts || {}),
    stop: () => safe('capture.stop', {}),
    mitm: () => safe('capture.mitm', {}),
  };

  globalThis.shell = {
    // 两种写法都支持：shell.exec('ls', {cwd}) / shell.exec({cmd:'ls', cwd, env, timeoutMs})
    exec: (cmd, opts) => {
      if (cmd && typeof cmd === 'object') return safe('shell.exec', cmd);
      return safe('shell.exec', Object.assign({ cmd: String(cmd) }, opts || {}));
    },
  };

  globalThis.threads = { start: fn => { try { fn(); return true; } catch (e) { return false; } } };
  globalThis.events = { on: (name, fn) => safe('events.on', { name: String(name) }), observe: () => true };
  globalThis.floaty = { show: opts => safe('floaty.show', opts || {}), close: () => safe('floaty.close', {}) };
  globalThis.engines = { execScript: (p, opts) => safe('engines.execScript', Object.assign({ path: String(p) }, opts || {})) };

  return { has: () => true };
}

/* ---------- 生命周期钩子 ---------- */
let exited = false;

function runHook(name, payload) {
  const rel = (CTX.manifest.hooks || {})[name];
  if (!rel) return;
  try {
    if (payload) globalThis.__seltranPayload = payload;
    require(path.join(CTX.root, rel));
  } catch (e) {
    rawConsole.error(`[${name}]`, e.message);
  }
}

function onExit() {
  if (exited) return;
  exited = true;
  try { runHook('onStop'); } catch (e) { rawConsole.error('[onStop]', e.message); }
  try { bridge.close(); } catch (e) { rawConsole.error('[flush]', e.message); }
}

function fatal(err) {
  const msg = String((err && err.stack) || (err && err.message) || err);
  try { runHook('onError', { message: msg, name: (err && err.name) || 'Error' }); }
  catch (e) { rawConsole.error('[onError]', e.message); }
  rawConsole.error('[fatal]', msg);
}

function finish(code) {
  try { onExit(); } catch (e) {}
  process.exit(code);
}

function bootstrap(runDir) {
  CTX = JSON.parse(fs.readFileSync(path.join(runDir, 'context.json'), 'utf8'));
  bridge.init(CTX);
  installModuleHook();
  installGlobals();

  process.on('exit', () => { try { onExit(); } catch (e) {} });
  process.on('SIGTERM', () => finish(143));
  process.on('SIGINT', () => finish(130));
  process.on('uncaughtException', e => { fatal(e); finish(1); });
  process.on('unhandledRejection', e => { fatal(e); finish(1); });

  try {
    require(CTX.mainAbs);
  } catch (e) {
    fatal(e);
    finish(1);
  }
}

module.exports = { bootstrap };
