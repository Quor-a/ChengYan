// 异常时执行：错误信息通过 __seltranPayload 传入
console.error('[onError] ' + (globalThis.__seltranPayload || {}).message);
