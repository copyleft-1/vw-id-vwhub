#!/bin/sh
# 灯光精灵：不直接跑 carplay_light.sh。
# boot-start.sh 自己会创建 /run/systemd/system/smartlight-carplay.service
# 并用 systemctl 启动（Restart=on-failure），unit 已在运行就直接退出。
# 所以这里只做"确保它被拉起"，不要绕开它自己 exec 二进制，否则会出现双实例抢同一个 --state-dir。
exec /bin/sh /lge/app_rw/smartlight/smartlight-agl/boot-start.sh