#!/bin/sh
# 打开热点网段到 8080 的访问，然后启动面板
iptables -C INPUT -s ${CAR_NET:-10.173.189.0/24} -p tcp --dport 8080 -j ACCEPT 2>/dev/null \
  || iptables -I INPUT -s ${CAR_NET:-10.173.189.0/24} -p tcp --dport 8080 -j ACCEPT
iptables -C INPUT -s ${CAR_NET:-10.173.189.0/24} -p tcp --dport 8443 -j ACCEPT 2>/dev/null || iptables -I INPUT 1 -s ${CAR_NET:-10.173.189.0/24} -p tcp --dport 8443 -j ACCEPT
cd /data/lamp-panel || exit 1
exec ./lamp-panel /data/lamp-panel/functions.json