// 最小脚本包：演示模块、配置、资源读取、写出、正常退出
const { greet } = require('./lib/greet.js');
const cfg = $sb.config();

console.log('脚本：' + $sb.manifest().name);
console.log('运行 ID：' + $sb.runId());
console.log(greet(cfg.who || '世界'));

$sb.log('这是一条结构化日志');
console.log('资源内容：' + files.read('./assets/banner.txt').trim());

storage.set('lastWho', cfg.who);
files.write('./out/result.txt', 'hello done at ' + new Date().toISOString());
console.log('已写出 out/result.txt');

$sb.exit(0);
