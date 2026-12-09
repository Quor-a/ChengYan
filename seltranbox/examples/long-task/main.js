// 长任务：演示跨终端 ps / stop，以及 SIGTERM 后 onStop 钩子仍能执行
const cfg = $sb.config();
const total = cfg.rounds || 60;

(async () => {
  console.log('长任务启动，共 ' + total + ' 轮；另开终端执行：seltranbox stop ' + $sb.runId());
  for (let i = 1; i <= total; i++) {
    await $sb.sleep(500);
    files.write('./out/progress.txt', `round ${i}/${total} at ${new Date().toISOString()}`);
    console.log(`round ${i}/${total}`);
  }
  console.log('长任务自然结束');
  $sb.exit(0);
})().catch(e => {
  console.error('失败：' + e.message);
  $sb.exit(1);
});
