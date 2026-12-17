#!/bin/sh
# ==========================================================
# vwhub — 状态快照（黑匣子）
#   每 60 秒一行，只追加、不做判断，用于事后定位
#   专治：蓝牙变灰 / 掉网 / 车机莫名重启 / HMI 卡死
#
#   关键设计：记 HMI 的 pid 和 boot_id
#     pid 变了     -> HMI 进程重启过
#     boot_id 变了 -> 整机重启过
#   翻日志一眼就能看出"什么时候、发生了什么"
# ==========================================================
BASE=/data/vwhub
STATE=$BASE/state
LOG=$STATE/snapshot.log
LAST=$STATE/status.txt
TICK=${TICK:-60}

mkdir -p "$STATE" 2>/dev/null

# 端口在监听的数量（0/1 就够，不用精确）
cnt_port() {
  netstat -ltn 2>/dev/null | grep -c ":$1 "
}

while true; do
  # wlap 是 wlanmgr 在开机稍后创建的虚拟接口，启动那一刻还不存在，
  # 所以必须每一轮重新探测，不能只在脚本开头判断一次。
  WIF=${WIF_FORCE:-wlap}
  [ -d "/sys/class/net/$WIF" ] || WIF=wlan0
  # 日志超过 1MB 轮转一次
  if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 1048576 ]; then
    mv -f "$LOG" "$LOG.old" 2>/dev/null
  fi

  ts=$(date '+%Y-%m-%d %H:%M:%S')
  up=$(cut -d. -f1 /proc/uptime 2>/dev/null)
  boot=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null | cut -c1-8)

  ssh_n=$(cnt_port 22)
  fb_n=$(cnt_port 4445)

  # HMI：服务名按实际改，pgrep 兜底
  hmi_s=$(systemctl is-active vw-hmi 2>/dev/null || echo '?')
  hmi_p=$(pgrep -f 'vw-hmi|/vw/hmi' 2>/dev/null | head -1)
  [ -n "$hmi_p" ] || hmi_p=-

  # borderfix 的 agent 是挂在 HMI 的 JVM 里的。整机重启会由 bootstrap 重新注入，
  # 但 HMI 进程自己崩了又起来时，agent 跟着消失，白框会回来，直到下次开机。
  # 这里记下 boot_id + pid，只在"同一次开机内 HMI pid 变了"时补注一次。
  HMI_PIDFILE=$STATE/hmi.pid
  if [ "$hmi_p" != "-" ]; then
    prev=$(cat "$HMI_PIDFILE" 2>/dev/null)
    prev_pid=${prev%% *}
    prev_boot=${prev#* }
    if [ -n "$prev" ] && [ "$prev_boot" = "$boot" ] && [ "$prev_pid" != "$hmi_p" ] && ! grep -q "^ENABLED=0" /data/vwhub/plugins/30-borderfix/manifest 2>/dev/null; then
      echo "$(date '+%F %T') HMI pid $prev_pid -> $hmi_p (same boot)，重新注入 borderfix" >> "$STATE/heal.log"
      rm -f /tmp/borderfix.done
      if [ -x /lge/app_rw/borderfix/boot.sh ]; then
        setsid /bin/sh /lge/app_rw/borderfix/boot.sh >/dev/null 2>&1 &
      fi
    fi
    echo "$hmi_p $boot" > "$HMI_PIDFILE"
  fi

  # 网络
  wl=$(cat /sys/class/net/$WIF/operstate 2>/dev/null || echo '?')
  ip=$(ip -4 addr show $WIF 2>/dev/null | awk '/inet /{print $2; exit}')
  [ -n "$ip" ] || ip=none
  gw=$(ip route 2>/dev/null | awk '/^default/{print $3; exit}')

  # 蓝牙：服务名因固件而异，多路探测
  bt=$(systemctl is-active bluetooth 2>/dev/null)
  [ "$bt" = "active" ] || bt=$(systemctl is-active bluez 2>/dev/null)
  [ "$bt" = "active" ] || bt=$(systemctl is-active btapp 2>/dev/null)
  [ "$bt" = "active" ] || bt=down
  # rfkill 被 block 是"图标变灰"最直接的证据
  rfk=$(rfkill list bluetooth 2>/dev/null | grep -c 'Soft blocked: yes')

  load=$(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null)
  mem=$(awk '/MemTotal/{t=$2} /MemAvailable/{a=$2} END{if(t)printf "%d/%dM",(t-a)/1024,t/1024}' /proc/meminfo 2>/dev/null)

  plugins=$(ls -d "$BASE"/plugins/*/ 2>/dev/null | wc -l)
  alive=$(systemctl list-units --state=active "vwhub-*" --no-pager --no-legend 2>/dev/null | wc -l)

  line="$ts up=${up}s boot=$boot ssh=$ssh_n fb=$fb_n hmi=$hmi_s:$hmi_p wl=$wl/$ip gw=${gw:-none} bt=$bt rfk=$rfk plug=$plugins alive=$alive load=$load mem=$mem"

  echo "$line" >> "$LOG"
  echo "$line" > "$LAST"

  sleep "$TICK"
done