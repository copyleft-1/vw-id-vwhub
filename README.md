> **使用提示**：请先阅读 [DISCLAIMER.md](DISCLAIMER.md)。本项目仅用于个人学习与自有车辆实验，部署、备份和风险由使用者自行承担。

# vwhub — VW HUB 插件框架 + 原生车机页面

## VW HUB 原生页面（`native-agent/`）

本仓库除插件管理框架外，还包含 VW HUB 的车机原生页面（`native-agent/src/vwhub/`）。它通过 Java agent 注入 HMI，在应用网格注册「VW HUB」入口，页面负责显示车辆状态、极智灯光设置和功能插件开关。

### 数据来源声明

**原生页面本身不直接读取车机文件或总线数据**，而是作为本地 `lamp-panel` 网页服务的客户端，默认请求：

```
http://127.0.0.1:8080
```

| 接口 | 用途 |
| --- | --- |
| `GET /api/state` | 功能插件列表与开关状态 |
| `POST /api/toggle?id=<id>&action=on/off/pause` | 切换插件开关 / 全部暂停 |
| `GET /api/charging` | 动力电池电量、充电状态、充电功率 |
| `GET /api/vehicle` | 剩余续航、总里程、方位等 |
| `GET /api/brightness` / `POST /api/brightness?v=<n>` | 极智灯光灯带亮度 |
| `GET /api/minlimit` / `POST /api/minlimit?v=<n>` | 超速提醒门槛 |
| `GET /api/scanms` / `POST /api/scanms?v=<n>` | 白框修复扫描周期 |
| `GET /api/version` | 服务版本 |

`lamp-panel` 负责从车机本地配置/状态接口采集这些数据。对应网页控制台源码仓库：<https://github.com/copyleft-1/vw-id-lamp-panel>。如果 `lamp-panel` 没有启动或接口不可达，原生页面会保持空值/演示状态，不会伪造实时车况。

### 编译原生页面

需要自行准备对应车机版本的 `hmi.jar` 与 `osgi.jar`（不随仓库提供）：

```powershell
javac --release 8 -encoding UTF-8 -cp "hmi.jar;osgi.jar" -d native-agent/build/classes native-agent/src/vwhub/*.java
jar cfm native-agent/vwhub-agent.jar native-agent/MANIFEST.MF -C native-agent/build/classes .
```

部署时把 `vwhub-agent.jar`、`plugin-manager.png`、`attach-loader.jar` 和 `native-agent/deploy/boot.sh` 放到车机 `/data/vwhub-agent/`，按自己的车机方式开机执行；注入后需要 HMI 重启才会生效。`lamp-panel` 需单独部署并监听 `127.0.0.1:8080`。

也可以直接在车机 root 执行单文件自包含安装脚本 `native-agent/deploy/install-vwhub-native.sh`：

```sh
sh install-vwhub-native.sh
```

脚本会备份旧文件，把运行文件放到 `/data/vwhub-agent/`，并注册 `/data/vwhub/plugins/90-vwhub-native/{manifest,run.sh}`；加 `--start` 可在安装后立即执行注入器。它不包含 `lamp-panel` 网页服务和车辆数据采集配置，后者仍需单独部署。

如果想把 `lamp-panel` 和 VW HUB 原生页面一次性装好，可直接执行组合脚本 `native-agent/deploy/install-vwhub-suite.sh`：

```sh
sh install-vwhub-suite.sh
```

它会同时安装 `/data/lamp-panel/`（含编译好的 ARM64 二进制和默认示例 `functions.json`）与 `/data/vwhub-agent/`，并注册 `60-lamp-panel`、`90-vwhub-native` 两个 vwhub 插件；支持的参数有 `--no-plugin`、`--reset-config`、`--start`。首次部署后仍需按自己车机环境调整 `functions.json` 里的插件/服务路径。

### 灯光精灵原生安装包

灯光精灵主体位于车机 `/lge/app_rw/smartlight/smartlight-agl/`。在已安装好该功能的车机上以 root 执行：

```sh
sh plugins/20-smartlight/make-installer.sh
```

会生成自包含单文件 `/tmp/install-smartlight-native.sh`，可直接发给其他同平台车机执行安装；它会备份旧目录并注册 `/data/vwhub/plugins/20-smartlight/`。

---


> **部署状态（2026-12-13）**：已上线 `/data/vwhub`，整机冷启动验证通过。
> 开头"没有实车验证过"的说明已过期，实际情况见文末《部署记录》。

> 只取思路，不搬整套。目标是把现在 " 功能全塞
> `hook.sh`
> " 的状态，改成
> **分层、隔离、能自愈**
> 。
> 所有脚本都是骨架，
> **上车前必须先在车机上&#x20;**
> `sh -n`
> **&#x20;和手工跑一次**
> ，没有实车验证过。



***

## 一句话原则

**通道层和功能层分开。**



* 通道层（SSH / 4445）继续由现有的 `/data/lge/wlan/hook.sh` 负责，**不动**。它已经跑得好好的，重写它等于自找麻烦。

* 功能层（灯光精灵、白框、以后的盲区联动）交给 `vwhub`。

这样即使 `vwhub` 写坏了，SSH 一定还在 —— 最坏情况是 "功能没了"，不是 "车连不上"。



***

## 目录结构



```
/data/vwhub/
├── bootstrap.sh             入口，开机调用
├── snapshot.sh              状态快照（黑匣子）
├── state/
│   ├── bootstrap.log        每次启动的记录
│   ├── snapshot.log         每 60 秒一行
│   └── status.txt           最新一条状态
└── plugins/
    ├── 20-smartlight/
    │   ├── manifest         插件定义
    │   └── run.sh           启动脚本
    └── 30-borderfix/        白框修复（监控+内存改，暂不换实现）
        ├── manifest
        └── run.sh
```

新增功能 = 新建一个目录 + 写一个 `manifest` + 一个 `run.sh`。**不用再碰&#x20;**`bootstrap.sh`**。**



***

## 设计要点

### 1. 目录隔离 + manifest

`manifest` 是纯 shell 变量文件（车机没有 `jq`，用 `.` 加载最省事）：



```
ID=smartlight          # 唯一名，unit 会成为 vwhub-smartlight
NAME=灯光精灵
ENABLED=1              # 0 就跳过，不用删文件
TYPE=daemon            # daemon=常驻，崩了重拉；oneshot=跑完就完
RUN=run.sh
RESTART=always
```

好处很直接：某个插件坏了，只影响它自己；想临时关掉，改 `ENABLED=0` 即可，不用动别人的代码。

### 2. 单一入口 + OTA 守卫

只在 `wlan_startup.sh` 里插一句：

```
/data/vwhub/bootstrap.sh >/dev/null 2>&1 &
```

`bootstrap.sh` 里带 `guard()`，检查这个文件里的钩子还在不在，被冲掉就插回去。

注意 `guard()` 正常开机时其实不会触发——本脚本就是从那个钩子起来的，钩子没了它自己也起不来。它真正有用的场景是**手动执行 bootstrap**（比如 OTA 之后），那时它会把丢掉的钩子补回来。

`btapp_boot.sh` 不参与，所以 `guard()` 里只有 `wlan_startup.sh` 一个目标，**不能去 btapp 插钩子**，否则等于偷偷加了个你不想要的入口。

注意：校验用 `sh -n`，**不要用&#x20;**`bash -n`—— 车机未必有 bash，失败了会静默跳过，钩子挂不上你还以为装成功了。

### 3. 状态快照（黑匣子）

`snapshot.sh` 每 60 秒追加一行：



```
时间  uptime  boot_id  ssh  fb  hmi:pid  wlan/ip  网关  bt  rfk  插件数  存活  load  mem
```

专治你这几天遇到的几类问题：



| 症状          | 看哪一列                               |
| ----------- | ---------------------------------- |
| 车机莫名重启      | `boot_id` 或 `up` 突然归零              |
| HMI 卡死 / 重开 | `hmi:pid` 变了                       |
| 蓝牙变灰点不动     | `bt` 变 down、`rfk` 变 1（被 rfkill 屏蔽） |
| 掉网          | `wl` 变 down、`ip` 变 none、`gw` 空     |

这个比任何事后回忆都可靠 —— 出事时翻时间点，前后几行就是现场。

### 4. systemd 托管

每个插件不再是 `&` 一扔了事，而是：



```
systemd-run --unit=vwhub-smartlight \
  --property=Restart=always --property=RestartSec=5s \
  --property=StartLimitBurst=5 --property=StartLimitIntervalSec=60 \
  --working-directory=... /bin/sh run.sh
```



* `Restart=always`：崩了 5 秒后自动重拉；

* `StartLimitBurst=5 / IntervalSec=60`：**防止疯狂重启**—— 一分钟内崩 5 次就停手，不会变成死循环；

* `reset-failed`：上一次失败残留的同名 unit 会让 `systemd-run` 静默失败，必须先清。



***

## 迁移：从现在的 hook.sh 换过来

**目标：SSH 不动，只把功能摘出来。**

### 第 1 步：部署文件



```
# 在电脑上
scp -r vwhub root@$CAR_IP:/data/
chmod 755 /data/vwhub/bootstrap.sh /data/vwhub/snapshot.sh
chmod 755 /data/vwhub/plugins/*/run.sh
```

### 第 2 步：先数清楚里面有几段启动

已知**两段**，都要摘：



| 段    | 关键词                        | 漏摘的后果               |
| ---- | -------------------------- | ------------------- |
| 灯光精灵 | `smartlight`               | 两个进程抢同一灯效队列，灯带乱闪    |
| 白框修复 | `border` / `fix` / `watch` | 两个监控同时改布局，画面抖动、互相覆盖 |



```
grep -n -i -E "smartlight|border|fix|watch|monitor|mount" /data/lge/wlan/hook.sh
```

把命中的行号记下来。如果还冒出你没意料到的第三条，**先弄清它是什么再决定**—— 有些行只是定义变量，不是启动。

对应到的插件目录：灯光精灵是 `plugins/20-smartlight/`，白框是 `plugins/30-borderfix/`，后者的 `RUN` 要指向你 grep 出来的那个脚本。

### 第 3 步：手工跑一次新入口



```
sh -n /data/vwhub/bootstrap.sh && echo 语法OK
/data/vwhub/bootstrap.sh
cat /data/vwhub/state/bootstrap.log
systemctl status 'vwhub-*' --no-pager
```

确认插件起来了、日志没报错。

### 第 4 步：摘掉旧的，避免双启

第 2 步命中的**每一段**都要从 `/data/lge/wlan/hook.sh` 里摘掉（删掉或 `#` 注释）。

双启不是 "多跑一份无所谓"，两段的后果还不一样：



* **smartlight 双启**：两个进程往同一个队列 `POST /queuedpurposes/`，互相顶掉对方的 purpose，表现为灯带乱闪 —— 你会误以为是新代码写错了。

* **borderfix 双启**：两个监控同时改同一块布局，谁后写谁生效，画面会抖。这种闪烁极难归因，因为单独跑一份都正常。

摘完立刻校验，确认 SSH 没断再往下走：



```
sh -n /data/lge/wlan/hook.sh && echo 语法OK
systemctl restart sshd-persistent.service
```

### 第 4.5 步：双启自检

这步别省，能当场抓出漏摘：



```
# ① 旧入口里应该已经搜不到了
grep -n -i -E 'smartlight|border' /data/lge/wlan/hook.sh

# ② 进程各只应有一份
ps | grep -i -E 'smartlight|border' | grep -v grep
```

① 无输出、② 各只有一行，才算干净。② 里出现两行同名进程，就是旧段没摘干净。

### 第 5 步：挂入口

只挂一个位置，`wlan_startup.sh` 第 3 行（SSH 钩子之后）：

```
/data/vwhub/bootstrap.sh >/dev/null 2>&1 &
```

`btapp_boot.sh` 不动。

顺序上 SSH 钩子在前、bootstrap 在后，让通道先通。

**代价要说清楚**：OTA 把 `wlan_startup.sh` 整个还原时，SSH 钩子和 bootstrap 钩子会一起消失，功能不会自动恢复。那时得 SSH 或 4445 进去手动跑一次：

```
/data/vwhub/bootstrap.sh
```

`guard()` 会把钩子补回来。要是 SSH 和 4445 都没了，就只能走 U 盘加键盘的老路。

**不要把 bootstrap 放进 hook.sh 里调用**，那样变成串联，hook 一挂功能全挂。

### 第 6 步：重启验证



```
reboot
```

起来后：



```
cat /data/vwhub/state/status.txt                    # 最新快照
tail -20 /data/vwhub/state/bootstrap.log            # 启动记录
systemctl status 'vwhub-*' --no-pager               # 插件状态

# 入口在，应为 1
grep -c vwhub /lge/app_rw/wlan/wlan_startup.sh
# btapp_boot 里不该有，应为 0
grep -c vwhub /lge/app_rw/bt/btapp_boot.sh

# 锁不该残留（残留会让下次开机全部跳过）
ls /data/vwhub/state/.lock 2>/dev/null
```



***

## 风险与回滚

**三个前提没确认之前别上车：**



1. 车机上有没有 `systemd-run`（`command -v systemd-run`）；

2. 提权链通不通 ——`su -s /bin/sh sint_sec_wlanmgr -c 'id -u'`，看能不能到 0；

3. `wlan_startup.sh` / `btapp_boot.sh` 是否可写。

**回滚只要三步：**



```
# 1. 停所有插件
for u in $(systemctl list-units 'vwhub-*' --plain --no-legend | awk '{print $1}'); do
  systemctl stop "$u"; systemctl reset-failed "$u"
done
# 2. 摘掉启动钩子
sed -i '/vwhub\/bootstrap.sh/d' /lge/app_rw/wlan/wlan_startup.sh
# 3. 校验
sh -n /lge/app_rw/wlan/wlan_startup.sh && echo OK
# 4. 清锁（免得下次手工跑被僵尸锁挡住）
rm -rf /data/vwhub/state/.lock
```

`/data/vwhub/` 目录可以留着，不影响任何东西。

**部署记录（2026-12-13）**：已上线 `/data/vwhub`，整机冷启动验证通过。

- SSH / 4445 / ADB 5555 正常，4445 绑本机热点网关（示例为 `10.173.189.1`，以你的车机为准），守护循环 PPID=1
- 两个插件 `rc=0`；smartlight 单实例，杀掉后 8 秒自愈
- borderfix 注入成功，`/tmp/borderfix.done` 每次开机重建
- 快照 60 秒一行，`wl` 字段正确

**实车才暴露的三个坑**：

1. **systemd 239 不支持 `systemd-run --working-directory`**（v240 才加），插件全部 `rc=1`。改用 `--property=WorkingDirectory=`。
2. **WiFi 接口叫 `wlap` 不是 `wlan0`**，快照的 `wl` 一直采空。
3. **`wlap` 是 wlanmgr 开机后动态创建的**，脚本启动那一刻还不存在。探测必须放在循环里每轮重做，不能只在开头判断一次。

**HMI 单独重启的补注**：borderfix 的 agent 挂在 HMI 的 JVM 里。整机重启会重注入，但 HMI 进程自己崩了重启时 agent 会丢，白框回来。快照里加了 `boot_id + pid` 检测，同一开机内 pid 变化就删 mark 重跑 `boot.sh`，记录在 `state/heal.log`。