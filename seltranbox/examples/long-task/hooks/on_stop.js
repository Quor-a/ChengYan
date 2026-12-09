// 停止/退出时执行：宿主给 3 秒宽限，超时会强杀
console.log('[onStop] 已收到停止信号，保存进度快照');
files.write('./out/stopped.txt', 'stopped at ' + new Date().toISOString());
if (globalThis.__seltranPayload) {
  console.log('[onStop] 最近错误：' + __seltranPayload.message);
}
