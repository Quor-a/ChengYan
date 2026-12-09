#!/usr/bin/env bash
#
# 把 app/src/main/java/com/seltran/server/*.java 编成 assets/seltran-server.dex。
#
# ── 为什么要 dex，不是编进 APK ──
#
# 这个服务端要在设备上以 **shell UID(2000)** 运行：
#
#     CLASSPATH=<dex> app_process /system/bin com.seltran.server.ServerMain
#
# 它不在 zygote 沙箱里、不是本 App 的进程，所以**不能**用 App 的 classes.dex。
# app_process 只认独立的 dex，这正是 scrcpy-server 的做法。
#
# dex 作为资产存在 assets 里（约 280KB），App 运行期拷到外部私有目录再由用户
# 授权的 shell 通道搬到 /data/local/tmp —— 见 shell/ShellUidServer.kt。
#
# ── 为什么用 SDK 的 android.jar 就够 ──
#
# 上游原始版本用了 `ActivityThread.systemMain()`（@hide），必须配一份自己编的
# 完整 framework.jar。这里已改成反射（ServerMain.systemContext()），所以
# **只依赖 SDK 的 android.jar**，克隆下来即可构建，不需要额外下载框架。
#
# ── 两个编译期坑（已修，别再踩）──
#
# 1. FieldTargets：3343 条数组一次性初始化会让 <clinit> 超过 65535 字节上限，
#    javac 报 `code too large`。现已拆成 12 段 build()/segN()。
# 2. javac 默认按平台编码读源文件（Windows 是 GBK），中文注释直接报
#    `unmappable character`。必须带 -encoding UTF-8。
#
# 用法：
#   ./tools/build-shell-server.sh            # 构建
#   ./tools/build-shell-server.sh --check    # 只比对源码与 dex 是否同步
#
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/app/src/main/java/com/seltran/server"
OUT_DEX="$ROOT/app/src/main/assets/seltran-server.dex"
BUILD="$ROOT/build/shell-server"

ANDROID_JAR="${ANDROID_JAR:-${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-34/android.jar}"
# Windows 上 SDK 常装在 D:/Android/Sdk
for c in "/d/Android/Sdk/platforms/android-34/android.jar" \
         "D:/Android/Sdk/platforms/android-34/android.jar" \
         "$HOME/AppData/Local/Android/Sdk/platforms/android-34/android.jar"; do
    [ -f "$ANDROID_JAR" ] || [ -f "$c" ] && ANDROID_JAR="$c" && break
done

D8="${D8:-}"
if [ -z "$D8" ]; then
    for c in "/d/Android/Sdk/build-tools/36.0.0/d8" \
             "/d/Android/Sdk/build-tools/35.0.0/d8" \
             "$HOME/AppData/Local/Android/Sdk/build-tools/36.0.0/d8"; do
        [ -f "$c.bat" ] && D8="$c.bat" && break
        [ -f "$c" ] && D8="$c" && break
    done
fi

# ---------- --check：只判断 dex 是否落后于源码 ----------
if [ "${1:-}" = "--check" ]; then
    [ -f "$OUT_DEX" ] || { echo "✘ 缺 $OUT_DEX"; exit 1; }
    newer=$(find "$SRC" -name '*.java' -newer "$OUT_DEX" | head -5)
    if [ -n "$newer" ]; then
        echo "✘ 以下源码比 dex 新，需要重新构建："
        echo "$newer" | sed 's/^/    /'
        exit 1
    fi
    echo "✔ dex 与源码同步（$(wc -c < "$OUT_DEX") 字节）"
    exit 0
fi

[ -f "$ANDROID_JAR" ] || { echo "✘ 找不到 android.jar：设 ANDROID_JAR 环境变量"; exit 1; }
[ -n "$D8" ] && [ -e "$D8" ] || { echo "✘ 找不到 d8：设 D8 环境变量"; exit 1; }

echo "==> 1/3 清理"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes"

echo "==> 2/3 javac（全量 $SRC）"
javac -encoding UTF-8 -source 8 -target 8 \
      -bootclasspath "$ANDROID_JAR" \
      -d "$BUILD/classes" \
      "$SRC"/*.java 2>&1 | grep -vE "警告|warning|^注:|^Note:" || true

n=$(find "$BUILD/classes" -name '*.class' | wc -l)
[ "$n" -gt 0 ] || { echo "✘ 没有产出 class，检查上面的编译错误"; exit 1; }
echo "    class: $n 个"

echo "==> 3/3 d8 → $OUT_DEX"
"$D8" --min-api 26 --lib "$ANDROID_JAR" \
      --output "$BUILD/dex" \
      $(find "$BUILD/classes" -name '*.class')

cp "$BUILD/dex/classes.dex" "$OUT_DEX"
echo "    完成: $(wc -c < "$OUT_DEX") 字节"
echo
echo "下一步：重新构建 APK 即可（dex 会打进 assets）。"
echo "设备侧：在 App 里执行  shelluid deploy  由用户授权的通道自动搬运并启动。"
