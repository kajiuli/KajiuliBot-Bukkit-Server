# KajiuliBot-Bukkit-Server

KajiuliBot 的 **Bukkit 系**适配仓库（v0.1.7）—— 把 QQ 群接进 Minecraft 服务端：群聊/游戏双向转发、QQ 侧执行服务器命令、玩家上下线播报、白名单/绑定/拉黑、WebUI 面板。

本仓库自包含，clone 下来直接能编，不需要其它仓库。代理端（Velocity / BungeeCord）在 [KajiuliBot_Proxy](https://github.com/kajiuli/KajiuliBot_Proxy)。

## 覆盖平台

一个 jar 通吃（`api-version: 1.17`，1.16.5 ～ 1.21.x，Folia 已开）：

- Paper / Purpur / Leaf / Spigot / Banner
- Mohist / Youer / Arclight-forge / Arclight-neoforge / Arclight-fabric
- 其它 Bukkit API 派生端

## 构建

JDK 17 跑 Gradle，JDK 8 做模块 toolchain（产物要兼容 1.16.5）。

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew :server-Spigot:shadowJar \
  -Dorg.gradle.java.installations.paths=/path/to/jdk-17,/path/to/jdk-8
```

产物：`server/Spigot/build/libs/KajiuliBot-0.1.7.jar`

## 安装

1. jar 放进 `plugins/`，启动一次生成配置。
2. 二选一：
   - 独立模式：填 `appid` / `secret`，扫码授权，服务端自己登录 QQ。
   - 子服模式（推荐）：填代理端同一套 Redis，机器人由代理端统一登录，本服只收发、不弹扫码。
3. 重启生效。

## 配置

只走 Redis，不落 yml：`huhobot:config`、`huhobot:servers`、`huhobot:server:<服名>`、`huhobot:groups:main`。
前缀沿用 `huhobot:` 仅为兼容已有数据。

## 游戏内命令

| 命令 | 说明 |
| --- | --- |
| `/kajiuli reload\|info\|password\|webui\|scripts` | 管理（别名 `/kb`） |
| `/at <昵称> <消息>` | 往 QQ 群发 @ 消息 |
| `/qqbind <验证码>` | 用群里的验证码完成绑定 |
| `/send <消息>` | 直接发群消息 |

## 更新检查

按平台读取本仓库 Releases：`https://github.com/kajiuli/KajiuliBot-Bukkit-Server/releases`。

## 许可

AGPL-3.0，见 `LICENSE`（继承自 HuHoBot-Penguin / qqpd-bot-java 上游）。
