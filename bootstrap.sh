#!/bin/sh
# ==========================================================
# vwhub — 车机功能管理入口
#   由开机脚本调用：  /data/vwhub/bootstrap.sh
#   也可手工执行做一次自检
#
# 设计要点：
#   1. 提权双路径（busybox.suid → python setuid）
#   2. OTA 守卫：手动执行时把 wlan_startup 里丢失的钩子补回
#   3. 插件目录隔离：只遍历 plugins/<id>/manifest
#   4. 每个插件交给 systemd 托管，崩了自动重拉
#   5. 状态快照守护
# 4445 兜底 shell 不在这里管，由 /data/lge/wlan/hook.sh 负责。
# ==========================================================
set -u

BASE=/data/vwhub
PLUGINS=$BASE/plugins
STATE=$BASE/state
LOG=$STATE/bootstrap.log

# btapp_boot 有可能比 /data 挂载更早触发，那时做什么都是徒劳，直接退
[ -d /data ] || exit 1

mkdir -p "$STATE" 2>/dev/null

# ---------- 日志（超过 128KB 轮转） ----------
if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -ge 131072 ]; then
  mv -f "$LOG" "$LOG.1" 2>/dev/null
fi
log() { echo "$(date '+%F %T') $*" >> "$LOG" 2>/dev/null; }

log "=== bootstrap start uid=$(id -u 2>/dev/null) ==="

# ---------- 1. 提权 ----------
if [ "$(id -u 2>/dev/null || echo 1)" != "0" ] && [ "${MEB_ROOT:-0}" != "1" ]; then
  log "非 root，尝试提权"
  if [ -x /bin/busybox.suid ]; then
    echo | MEB_ROOT=1 /bin/busybox.suid su root -c "MEB_ROOT=1 /bin/sh $BASE/bootstrap.sh" >>"$LOG" 2>&1
    rcA=$?
    log "路径A busybox.suid rc=$rcA"
    # su 起的是子进程，父进程 uid 不会变。不停在这里，下面路径B 的条件依然成立，
    # 会把整套流程再跑一遍 —— 有锁兜着不会写坏文件，但白跑一轮、日志也乱。
    [ "$rcA" = "0" ] && exit 0
  fi
  if [ "$(id -u 2>/dev/null || echo 1)" != "0" ] && [ -x /usr/bin/python ]; then
    MEB_ROOT=1 /usr/bin/python -c "import os;os.setgid(0);os.setgroups([]);os.setuid(0);os.execv('/bin/sh',['/bin/sh','$BASE/bootstrap.sh'])" >>"$LOG" 2>&1
    log "路径B python setuid 退出 rc=$?"
  fi
  exit 0
fi
log "root ok"

# ---------- 并发锁 ----------
# 两个入口（wlan_startup / btapp_boot）几乎同时调用时，只放一个进来。
# guard() 要 grep 再 cp 覆盖启动脚本，两个实例同时写会把文件写坏。
# 锁必须放在提权之后：提权是 exec 换进程，之前拿锁会自己挡住自己。
LOCK=$STATE/.lock
if ! mkdir "$LOCK" 2>/dev/null; then
  oldpid=$(cat "$LOCK/pid" 2>/dev/null)
  if [ -n "$oldpid" ] && kill -0 "$oldpid" 2>/dev/null; then
    log "另一个实例在跑(pid=$oldpid)，退出"
    exit 0
  fi
  # 上次被 kill -9 之类的，trap 没执行，锁留了下来 —— 不清掉就永远起不来
  log "僵尸锁(pid=${oldpid:-?})，接管"
  rm -rf "$LOCK" 2>/dev/null
  mkdir "$LOCK" 2>/dev/null || { log "抢锁失败，退出"; exit 0; }
fi
echo $$ > "$LOCK/pid" 2>/dev/null
trap 'rm -rf "$LOCK" 2>/dev/null' EXIT

# ---------- 2. OTA 守卫 ----------
# 检查 wlan_startup 里的钩子，被冲掉就插回。
# 注意：正常情况下这一支不会触发 —— 本脚本就是从那个钩子起来的，
# 钩子没了它也起不来。它真正有用的场合是"手动执行本脚本"（比如 OTA 之后）。
guard() {
  f=$1
  [ -f "$f" ] || return 0
  grep -q 'vwhub/bootstrap.sh' "$f" 2>/dev/null && return 0
  log "[guard] $f 里钩子丢失，重插"
  grep -v 'vwhub/bootstrap.sh' "$f" > /tmp/.gl1 2>/dev/null || return 0
  { head -1 /tmp/.gl1; echo "$BASE/bootstrap.sh >/dev/null 2>&1 &"; tail -n +2 /tmp/.gl1; } > /tmp/.gl2
  if sh -n /tmp/.gl2 2>/dev/null; then
    cp -f /tmp/.gl2 "$f" && chmod 755 "$f" && log "[guard] 已插回 $f"
  else
    log "[guard] !! 插回后语法不过，保持原样 $f"
  fi
}
# 只守 wlan_startup 一个点。btapp_boot 不参与，所以千万别去那里插钩子。
guard /lge/app_rw/wlan/wlan_startup.sh

# ---------- 3. 插件：目录隔离 + systemd 托管 ----------
for d in "$PLUGINS"/*/; do
  [ -d "$d" ] || continue
  mf="${d}manifest"
  [ -f "$mf" ] || continue

  # manifest 是纯 shell 变量文件（车机没有 jq，用 . 加载最省事）
  ID=""; NAME=""; ENABLED=1; TYPE=daemon; RUN=run.sh; RESTART=always
  . "$mf"
  [ -n "$ID" ] || { log "!! manifest 缺 ID: $mf"; continue; }
  [ "$ENABLED" = "1" ] || { log "跳过 $ID（已禁用）"; continue; }
  [ -x "${d}${RUN}" ] || { log "!! $ID 缺可执行 $RUN"; continue; }

  unit="vwhub-$ID"
  if systemctl is-active --quiet "$unit" 2>/dev/null; then
    log "$ID 已在运行"
    continue
  fi
  systemctl reset-failed "$unit" 2>/dev/null

  if [ "$TYPE" = "oneshot" ]; then
    systemd-run --no-block --unit="$unit" \
      --property=WorkingDirectory="$d" \
      --setenv=PLUGIN_ID="$ID" --setenv=PLUGIN_DIR="$d" \
      /bin/sh "${d}${RUN}" >/dev/null 2>&1
  else
    systemd-run --no-block --unit="$unit" \
      --property=Restart="$RESTART" --property=RestartSec=5s \
      --property=StartLimitBurst=5 --property=StartLimitIntervalSec=60 \
      --property=KillMode=process \
      --property=WorkingDirectory="$d" \
      --setenv=PLUGIN_ID="$ID" --setenv=PLUGIN_DIR="$d" \
      /bin/sh "${d}${RUN}" >/dev/null 2>&1
  fi
  log "拉起 $NAME($ID) -> $unit rc=$?"
done

# ---------- 4. 快照守护 ----------
if [ -x "$BASE/snapshot.sh" ]; then
  if ! systemctl is-active --quiet vwhub-snapshot 2>/dev/null; then
    systemctl reset-failed vwhub-snapshot 2>/dev/null
    systemd-run --no-block --unit=vwhub-snapshot \
      --property=Restart=always --property=RestartSec=10s --property=KillMode=process \
      /bin/sh "$BASE/snapshot.sh" >/dev/null 2>&1
    log "快照守护已起"
  fi
fi

log "=== bootstrap done ==="
exit 0