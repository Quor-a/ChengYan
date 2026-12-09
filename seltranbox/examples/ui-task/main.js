// 完整示例：控件选择器、配置覆盖、包内资源、挂起式等待、停止钩子
const flow = require('./lib/flow.js');
const cfg = $sb.config();
const steps = JSON.parse(files.read('./assets/steps.json'));

(async () => {
  console.log('任务：' + cfg.taskName + '（共 ' + steps.length + ' 步）');
  app.launch(cfg.appName);
  await $sb.sleep(50);                       // 挂起式等待，不占死线程

  // 链式选择器与 findOne 两种写法
  const viaSelector = ui.selector({ textContains: cfg.buttonText }).findOne(3000);
  const btn = viaSelector || ui.findOne({ idContains: 'signin' }, 3000);

  if (btn) {
    ui.click(btn);
    console.log('已点击控件：' + btn.text + ' @ ' + btn.id);
    ui.setText(btn, '已处理');
  } else {
    console.warn('没找到按钮，改用坐标兜底');
    input.tap(540, 940);
  }

  const frame = screen.capture();
  console.log('截图：' + frame.width + 'x' + frame.height + ' handle=' + frame.handle);

  storage.set('lastRun', new Date().toISOString());
  files.write('./out/report.json', JSON.stringify({
    task: cfg.taskName,
    steps: steps.length,
    package: app.currentPackage(),
    buttonFound: !!btn,
  }, null, 2));

  console.log(flow.summary(steps, cfg.taskName));
  $sb.exit(0);
})().catch(e => {
  console.error('执行失败：' + e.message);
  $sb.exit(1);
});
