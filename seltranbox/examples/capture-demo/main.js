// 抓包示例：自录模式 + 本地代理 + HAR 导出
// 运行：seltranbox run capture-demo.sbox --allow-net --allow-capture
// 代理起来后，可把浏览器/应用的 HTTP 代理指向 127.0.0.1:<port> 观察 HAR
const cfg = $sb.config();
const port = cfg.port || 18899;

console.log('抓包状态（初始）：' + JSON.stringify(capture.status()));
console.log('白名单预检：' + JSON.stringify(net.check('https://example.com/')));
console.log('未授权域名预检：' + JSON.stringify(net.check('https://not-allowed.test/')));

// 自录模式：引擎自己发出的请求自动进 HAR（真实请求，离线时会失败但不影响演示）
try {
  const r = net.get('https://example.com/', { timeoutMs: 5000 });
  console.log('自录请求：' + r.status + ' ' + r.bytes + ' bytes');
} catch (e) {
  console.log('自录请求未完成（离线环境常见）：' + e.message);
}
console.log('自录条目数：' + capture.entries().total);

// 代理模式：本地 HTTP 明文代理 + HTTPS CONNECT 隧道（不解密）
let proxy;
try {
  proxy = capture.start({ port });
  console.log('代理已启动：' + JSON.stringify(proxy));
} catch (e) {
  console.log('代理启动失败：' + e.message);
}

if (proxy) {
  (async () => {
    await $sb.sleep(800);
    console.log('代理运行中状态：' + JSON.stringify(capture.status()));
    const stopped = capture.stop();
    console.log('代理已停止：' + JSON.stringify(stopped));
    const exported = capture.export('capture.har');
    console.log('HAR 导出：' + JSON.stringify(exported));
    files.write('./out/capture-summary.json', JSON.stringify({
      proxy, stopped, exported, allowHosts: $sb.manifest().network.allowHosts,
    }, null, 2));
    $sb.exit(0);
  })().catch(e => { console.error(e.message); $sb.exit(1); });
} else {
  const exported = capture.export('capture.har');
  files.write('./out/capture-summary.json', JSON.stringify(exported, null, 2));
  $sb.exit(0);
}
