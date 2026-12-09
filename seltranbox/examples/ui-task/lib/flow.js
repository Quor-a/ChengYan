function summary(steps, name) {
  const names = steps.map(s => s.name).join(' → ');
  return '流程[' + name + ']：' + names;
}
module.exports = { summary };
