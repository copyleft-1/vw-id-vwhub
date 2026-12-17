#!/bin/sh
# 在当前车机上导出「灯光精灵（CarPlay/CarLife 导航联动）」单文件原生安装脚本。
# 运行前提：车机 root，存在 /lge/app_rw/smartlight/smartlight-agl。
# 用法：
#   sh make-installer.sh [--src /lge/app_rw/smartlight/smartlight-agl] [--out /tmp/install-smartlight-native.sh]
# 生成的 install-smartlight-native.sh 是自包含脚本（tar.gz + base64 内嵌主体文件），
# 可直接发给别人的车机/豆包，按脚本内用法安装。
set -eu
SRC=/lge/app_rw/smartlight/smartlight-agl
OUT=/tmp/install-smartlight-native.sh

while [ $# -gt 0 ]; do
  case "$1" in
    --src) [ $# -ge 2 ] || { echo "缺少 --src 的值"; exit 2; }; SRC=$2; shift 2 ;;
    --out) [ $# -ge 2 ] || { echo "缺少 --out 的值"; exit 2; }; OUT=$2; shift 2 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
done

[ -d "$SRC" ] || { echo "找不到灯光精灵目录: $SRC"; exit 1; }
[ -f "$SRC/boot-start.sh" ] || echo "警告：$SRC/boot-start.sh 不存在，确认路径是否正确"

TMPTAR=/tmp/smartlight-agl-$$.tar.gz
TMPB64=/tmp/smartlight-agl-$$.b64
TMPOUT=/tmp/install-smartlight-native-$$.sh
cleanup() { rm -f "$TMPTAR" "$TMPB64" "$TMPOUT"; }
trap cleanup EXIT INT TERM

tar -czf "$TMPTAR" -C "$SRC" .
if command -v base64 >/dev/null 2>&1; then
  base64 "$TMPTAR" > "$TMPB64"
elif command -v openssl >/dev/null 2>&1; then
  openssl base64 -in "$TMPTAR" -out "$TMPB64"
else
  echo "缺少 base64/openssl，无法导出"
  exit 1
fi

cat > "$TMPOUT" <<'HEADER'
#!/bin/sh
# 灯光精灵（CarPlay/CarLife 导航联动）原生安装脚本（自包含，内置主体文件）
#
# 适用：已安装 /data/vwhub 插件框架、已有 /lge/app_rw/smartlight 目录的 VW MIB3 车机
# 用法（root）：
#   sh install-smartlight-native.sh
# 可选：
#   --dir DIR          主体安装目录（默认 /lge/app_rw/smartlight/smartlight-agl）
#   --plugin-dir DIR   vwhub 插件目录（默认 /data/vwhub/plugins/20-smartlight）
#   --no-plugin        只安装主体文件，不注册 vwhub 插件
#   --start            安装后立即执行一次 vwhub 插件 run.sh
set -u
DIR=/lge/app_rw/smartlight/smartlight-agl
PLUGIN_DIR=/data/vwhub/plugins/20-smartlight
START=0
REGISTER=1
while [ $# -gt 0 ]; do
  case "$1" in
    --dir) [ $# -ge 2 ] || { echo "缺少 --dir 的值"; exit 2; }; DIR=$2; shift 2 ;;
    --plugin-dir) [ $# -ge 2 ] || { echo "缺少 --plugin-dir 的值"; exit 2; }; PLUGIN_DIR=$2; shift 2 ;;
    --no-plugin) REGISTER=0; shift ;;
    --start) START=1; shift ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
done

if [ "$(id -u 2>/dev/null || echo 1)" != "0" ]; then
  echo "请用 root 执行"
  exit 1
fi

TMPTGZ=/tmp/smartlight-install-$$.tar.gz
TMPB64=/tmp/smartlight-install-$$.b64
cleanup() { rm -f "$TMPTGZ" "$TMPB64"; }
trap cleanup EXIT INT TERM

cat > "$TMPB64" <<'B64_SMARTLIGHT_TAR'
HEADER
cat "$TMPB64" >> "$TMPOUT"
cat >> "$TMPOUT" <<'FOOTER'
B64_SMARTLIGHT_TAR
if command -v base64 >/dev/null 2>&1; then
  base64 -d "$TMPB64" > "$TMPTGZ" 2>/dev/null || base64 -D "$TMPB64" > "$TMPTGZ" 2>/dev/null
elif command -v openssl >/dev/null 2>&1; then
  openssl base64 -d -in "$TMPB64" -out "$TMPTGZ"
else
  echo "缺少 base64/openssl，无法解码内置文件"
  exit 1
fi
[ -s "$TMPTGZ" ] || { echo "内置压缩包解码失败"; exit 1; }

if [ -d "$DIR" ]; then
  BACKUP="$DIR.bak.$(date '+%Y%m%d-%H%M%S')"
  cp -a "$DIR" "$BACKUP" 2>/dev/null || true
  echo "已备份旧目录到 $BACKUP"
fi
mkdir -p "$DIR" || { echo "无法创建 $DIR"; exit 1; }
tar -xzf "$TMPTGZ" -C "$DIR" || { echo "解压失败"; exit 1; }
find "$DIR" -type f -name '*.sh' -exec chmod 755 {} \; 2>/dev/null || true
chmod 755 "$DIR" 2>/dev/null || true

if [ ! -f "$DIR/boot-start.sh" ]; then
  echo "警告：$DIR/boot-start.sh 不存在，安装包内容可能不完整"
fi

if [ "$REGISTER" = "1" ]; then
  mkdir -p "$PLUGIN_DIR" || exit 1
  cat > "$PLUGIN_DIR/manifest" <<'EOF_MANIFEST'
ID=smartlight
NAME=灯光精灵
ENABLED=1
TYPE=oneshot
RUN=run.sh
RESTART=always
EOF_MANIFEST
  cat > "$PLUGIN_DIR/run.sh" <<'EOF_RUN'
#!/bin/sh
# 灯光精灵：不直接跑 carplay_light.sh。
# boot-start.sh 自己会创建 /run/systemd/system/smartlight-carplay.service
# 并用 systemctl 启动（Restart=on-failure），unit 已在运行就直接退出。
# 所以这里只做"确保它被拉起"，不要绕开它自己 exec 二进制，否则会出现双实例抢同一个 --state-dir。
exec /bin/sh /lge/app_rw/smartlight/smartlight-agl/boot-start.sh
EOF_RUN
  chmod 755 "$PLUGIN_DIR/run.sh"
  chmod 644 "$PLUGIN_DIR/manifest"
  echo "已注册 vwhub 插件: $PLUGIN_DIR"
  if [ ! -f /data/vwhub/bootstrap.sh ]; then
    echo "注意：未找到 /data/vwhub/bootstrap.sh，请确认真机已安装 vwhub"
  fi
fi

sh -n "$PLUGIN_DIR/run.sh" 2>/dev/null || true
echo "安装完成：$DIR"

if [ "$START" = "1" ]; then
  nohup /bin/sh "$PLUGIN_DIR/run.sh" >/dev/null 2>&1 &
  echo "已启动灯光精灵服务"
else
  echo "下一步：重启车机，或执行 /bin/sh $PLUGIN_DIR/run.sh"
fi
exit 0
FOOTER

chmod 755 "$TMPOUT"
mv -f "$TMPOUT" "$OUT"
echo "已生成: $OUT ($(wc -c < "$OUT" 2>/dev/null || echo 0) bytes)"