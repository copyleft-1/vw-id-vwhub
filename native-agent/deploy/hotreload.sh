#!/bin/sh
# VW HUB 热更新：重新 attach 当前 jar。
# 新版 agent 收到 reload 指令后会按 Intent 名注销旧 CIO 条目、按控件名摘掉旧页面/8点热区，再重新注册入口。
# 不重启 HMI；页面下一次点网格图标打开的就是新版。
DIR=/data/vwhub-agent
AGENT=$DIR/vwhub-agent.jar
pid=$(ps -eo pid,args 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
[ -z "$pid" ] && pid=$(ps 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
[ -z "$pid" ] && { echo "HMI MIBMain 未运行"; exit 1; }
reply=/tmp/vwhub-agent.reload.reply
rm -f "$reply" "${reply}.pending"
opts=$(printf 'reload\n%s\n%s' "$reply" "$AGENT")
out=$(/lge/hmi/jvm/bin/java -cp "/lge/hmi/jvm/lib/tools.jar:$DIR/attach-loader.jar" \
    carplay.loader.AttachLoader --pid "$pid" --agent "$AGENT" --options "$opts" 2>&1)
echo "attach: $(printf '%s' "$out" | tr '\n' ' ')"
i=0
while [ "$i" -lt 30 ]; do
  [ -s "$reply" ] && break
  sleep 1
  i=$((i + 1))
done
if [ -s "$reply" ]; then
  res=$(cat "$reply" | tr '\n' ' ')
  echo "reply: $res"
  echo "$(date '+%F %T') hotreload pid=$pid result=$res" >> /tmp/vwhub-agent.log
  case "$res" in
    MENU_REGISTERED*) echo "热更新完成：VW HUB 已是新版（无需重启 HMI）"; exit 0 ;;
  esac
else
  echo "未收到 reply（30 秒超时）"
fi
exit 1