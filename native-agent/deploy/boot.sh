#!/bin/sh
# VW HUB 原生页面注入器（oneshot）：等待 HMI java 启动后 attach 到 MIBMain，注册「VW HUB」入口。
DIR=/data/vwhub-agent
LOG=$DIR/boot.log
JAR=$DIR/vwhub-agent.jar

[ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -ge 131072 ] && mv -f "$LOG" "$LOG.1" 2>/dev/null
log() { echo "$(date '+%F %T') $*" >> "$LOG" 2>/dev/null; }

log "=== vwhub-agent boot start ==="

i=0
pid=""
while [ "$i" -lt 180 ]; do
  pid=$(ps -eo pid,args 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
  [ -z "$pid" ] && pid=$(ps 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
  [ -n "$pid" ] && break
  sleep 1
  i=$((i + 1))
done
if [ -z "$pid" ]; then
  log "no MIBMain after 180s"
  exit 1
fi
log "hmi pid=$pid"
sleep 8

reply=/tmp/vwhub-agent.reply
rm -f "$reply" /tmp/vwhub-agent.reply.pending
tries=0
while [ "$tries" -lt 8 ]; do
  tries=$((tries + 1))
  opts=$(printf 'install\n%s\n%s' "$reply" "$JAR")
  out=$(/lge/hmi/jvm/bin/java -cp "/lge/hmi/jvm/lib/tools.jar:$DIR/attach-loader.jar" \
      carplay.loader.AttachLoader --pid "$pid" --agent "$JAR" --options "$opts" 2>&1)
  rc=$?
  log "try=$tries attach_rc=$rc out=$(printf '%s' "$out" | tr '\n' ' ')"
  r=0
  while [ "$r" -lt 20 ]; do
    [ -s "$reply" ] && break
    sleep 1
    r=$((r + 1))
  done
  if [ -s "$reply" ]; then
    res=$(cat "$reply" | tr '\n' ' ')
    log "reply=$res"
    case "$res" in
      MENU_REGISTERED*)
        echo "$res" > /tmp/vwhub-agent.done
        log "=== vwhub-agent installed ==="
        exit 0
        ;;
      *ERROR*) log "agent error, retry" ;;
    esac
  else
    log "no reply"
  fi
  sleep 3
done
log "failed after $tries tries"
exit 1