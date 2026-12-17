#!/bin/sh
# 投屏白框修复：boot.sh 是一次性注入器
#   等 HMI java 起来（最多 180s）-> sleep 6 -> 把 agent 挂进 HMI JVM
#   -> 写 /tmp/borderfix.done -> 退出
# agent 本身常驻在 HMI 进程里，本脚本不需要常驻，所以 manifest 用 TYPE=oneshot。
exec /bin/sh /lge/app_rw/borderfix/boot.sh