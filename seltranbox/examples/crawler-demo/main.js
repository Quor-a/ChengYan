// 爬虫示例：默认用内置 HTML 离线演示解析；配置 start 后可跑真实队列爬取
// 运行：seltranbox run crawler-demo.sbox --allow-crawl
const cfg = $sb.config();

const html = `
<html><body>
  <h1>脚本匣商店</h1>
  <ul class="items">
    <li class="item" data-id="a1"><a href="/a1">定时签到</a><span class="price">9.9</span></li>
    <li class="item" data-id="a2"><a href="/a2">表单填充</a><span class="price">19.9</span></li>
    <li class="item" data-id="a3"><a href="/a3">报表导出</a><span class="price">29.9</span></li>
  </ul>
  <table id="stat"><tr><th>名称</th><th>数量</th></tr>
  <tr><td>已安装</td><td>3</td></tr><tr><td>运行中</td><td>1</td></tr></table>
  <a href="https://example.org/docs">跨站文档</a>
</body></html>`;

console.log('标题：' + crawler.select(html, 'h1')[0]);
console.log('商品名：' + JSON.stringify(crawler.select(html, '.item a')));
console.log('价格（属性模式）：' + JSON.stringify(
  crawler.select(html, '.item', { mode: 'attr', attr: 'data-id' })));

const items = crawler.extract(html, {
  names:  { selector: '.item a', multiple: true },
  prices: { selector: '.price', multiple: true },
  first:  { selector: '.item' },
  ids:    { selector: '.item', mode: 'attr', attr: 'data-id', multiple: true },
});
console.log('结构化抽取：' + JSON.stringify(items));
console.log('链接（同域）：' + JSON.stringify(crawler.links(html, 'https://example.com/')));
console.log('表格：' + JSON.stringify(crawler.table(html, '#stat')));
console.log('纯文本：' + crawler.text(html).slice(0, 80));

files.write('./out/items.json', JSON.stringify(items, null, 2));
const exported = crawler.export(items.prices, 'prices.jsonl', 'jsonl');
console.log('已导出：' + JSON.stringify(exported));

// 可选：配置 start 后跑真实队列爬取（需要目标在 allowHosts 白名单内且遵守 robots.txt）
if (cfg.start) {
  console.log('开始队列爬取：' + cfg.start);
  try {
    const res = crawler.crawl({
      start: cfg.start,
      select: cfg.select || 'h1, h2',
      maxPages: cfg.maxPages || 3,
      depth: cfg.depth || 1,
      out: 'pages.jsonl',
      format: 'jsonl',
    });
    console.log('爬取结果：' + JSON.stringify({
      pages: res.pages, items: res.items, out: res.out, truncated: res.truncated,
    }));
  } catch (e) {
    console.log('真实爬取未完成（离线环境常见）：' + e.message);
  }
}

console.log('完成。抓包录制需 capture.self / capture.proxy 能力（见 capture-demo）。');
$sb.exit(0);
