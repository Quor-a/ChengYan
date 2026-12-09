// v1.3 全开放示例：不需要任何 --allow-* 开关，所有能力已注入
// 运行：seltranbox pack examples/ai-open-demo -o ai.sbox && seltranbox run ai.sbox
const cfg = $sb.config();

console.log('=== 1. 任意 require（开放模式放行 Node 内置模块）===');
try {
  const fs = require('fs');
  const os = require('os');
  console.log('fs/os 可用:', typeof fs.readFileSync, os.platform());
} catch (e) {
  console.log('require 受限:', e.message);
}

console.log('=== 2. shell.exec 真实执行 ===');
const sh = shell.exec('echo SHELL_OK && uname -s');
console.log('code=' + sh.code + ' stdout=' + sh.stdout.trim() + ' ms=' + sh.durationMs);

console.log('=== 3. 无白名单的真实 HTTP（完整 HAR）===');
try {
  const r = net.get(cfg.url || 'https://example.com/', { timeoutMs: 6000 });
  console.log('status=' + r.status + ' bytes=' + r.bytes + ' url=' + r.url);
  console.log('HAR 条目数=' + capture.entries().total);
  const last = capture.entries().entries.slice(-1)[0];
  console.log('响应头是否打码=' + JSON.stringify(last.response.headers).includes('<redacted>'));
} catch (e) {
  console.log('HTTP 未完成（离线环境常见）:', e.message);
}

console.log('=== 4. WebSocket 一次性会话 ===');
try {
  const w = net.ws({ url: cfg.wsUrl || 'ws://127.0.0.1:9/', messages: ['ping'], receive: 1, timeoutMs: 2000 });
  console.log(w ? ('ws connected=' + w.connected + ' received=' + w.count)
                : 'ws 未完成（无服务端时常见，门面已记审计日志）');
} catch (e) {
  console.log('ws 未完成（无服务端时常见）:', e.message);
}

console.log('=== 5. MITM 本地 CA ===');
const ca = capture.mitm();
console.log('CA 路径=' + ca.caPem + ' 证书长度=' + ca.pem.length);
console.log('安装方式示例=' + ca.install[4]);

console.log('=== 6. 开放模式可用能力 ===');
console.log($sb.granted().join(', '));

files.write('./out/ai-open-report.json', JSON.stringify({
  granted: $sb.granted().length,
  shellCode: sh.code,
  harEntries: capture.entries().total,
  caSubject: ca.subject,
  limits: $sb.limits(),
}, null, 2));

console.log('完成，报告已写到 out/ai-open-report.json');
$sb.exit(0);
