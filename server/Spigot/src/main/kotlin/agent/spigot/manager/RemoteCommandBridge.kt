package agent.spigot.manager

import agent.spigot.HuHoBotSpigot
import org.bukkit.Bukkit
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisPoolConfig
import java.time.Duration

/**
 * 子服侧 Redis 命令桥。
 *
 * 代理端（Velocity / BungeeCord）把 `服务器名|命令` 发布到 `redis.channel`，
 * 但 2.1.0 之前只有代理端有 Jedis 订阅者，子服侧完全没人接，于是
 * `/执行`、`ALL:whitelist add {name}` 这类命令到不了 Paper —— 表现就是
 * 「桥接开了也控制不了」。
 *
 * 本类补上子服侧的订阅与执行：
 *  - 订阅 `channel`，解析 `服务器名|命令` 与 `服务器名|任务ID|命令`；
 *  - 只执行点名本服的命令；`ALL` 视为全部子服都执行；
 *  - 带任务 ID 的命令执行后向 `channel_callback` 回 `任务ID|[OUTPUT]|[COMPLETE]`，
 *    与代理端 CommandCallback 的协议一致。
 *
 * 通道由代理端与子服各自连 Redis，不需要额外插件。
 */
object RemoteCommandBridge {

    @Volatile private var pool: JedisPool? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var pubSub: JedisPubSubAdapter? = null
    @Volatile private var running = false

    private var plugin: HuHoBotSpigot? = null
    private var channel: String = "HuHoBotChannel"
    private var names: Set<String> = emptySet()
    private var acceptAll = true

    /** 按当前配置重建连接；配置未启用时只做关闭。 */
    @Synchronized
    fun initialize(plugin: HuHoBotSpigot, config: ConfigManager) {
        shutdown()
        this.plugin = plugin
        if (!config.redisBridgeEnabled()) {
            plugin.log_info("跨服命令桥未启用（redis-bridge.enabled=false），代理端的远程命令不会在本服执行")
            return
        }

        channel = config.redisBridgeChannel().ifBlank { "HuHoBotChannel" }
        val configured = config.redisBridgeServers()
            .split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        names = configured.toSet()
        acceptAll = configured.isEmpty()

        val poolConfig = JedisPoolConfig().apply {
            maxTotal = 4
            maxIdle = 2
            minIdle = 1
            testOnBorrow = true
            setMaxWait(Duration.ofSeconds(3))
        }
        val host = config.redisBridgeHost()
        val port = config.redisBridgePort()
        val password = config.redisBridgePassword()
        val created = try {
            if (password.isEmpty()) JedisPool(poolConfig, host, port)
            else JedisPool(poolConfig, host, port, 2_000, password)
        } catch (error: Exception) {
            plugin.log_error("跨服命令桥连接 Redis 失败: ${error.message}")
            return
        }
        pool = created
        try {
            created.resource.use { it.ping() }
        } catch (error: Exception) {
            plugin.log_error("跨服命令桥连接 Redis 失败: ${error.message}")
            created.close()
            pool = null
            return
        }

        running = true
        val listener = JedisPubSubAdapter()
        pubSub = listener
        worker = Thread({ subscribeLoop(host, port, password, listener) }, "Kajiuli-RedisBridge").apply {
            isDaemon = true
            start()
        }
        plugin.log_info(
            "跨服命令桥已连接 $host:$port，频道 $channel，接受服务器名：" +
                (if (acceptAll) "全部（未配置 redis-bridge.server-name，多子服请务必填写）" else names.joinToString("/"))
        )
    }

    @Synchronized
    fun shutdown() {
        running = false
        runCatching { pubSub?.unsubscribe() }
        pubSub = null
        worker?.interrupt()
        worker = null
        runCatching { pool?.close() }
        pool = null
    }

    private fun subscribeLoop(host: String, port: Int, password: String, listener: JedisPubSubAdapter) {
        while (running) {
            try {
                Jedis(host, port).use { jedis ->
                    if (password.isNotEmpty()) jedis.auth(password)
                    jedis.subscribe(listener, channel, "${channel}_config")
                }
            } catch (_: InterruptedException) {
                return
            } catch (error: Exception) {
                if (!running) return
                plugin?.log_warning("跨服命令桥订阅中断（${error.message}），5 秒后重连")
                try {
                    Thread.sleep(5_000L)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    /** 解析并执行一条频道消息；协议与代理端 RedisManager 一致。 */
    private fun handleMessage(message: String) {
        val parts = message.split("|", limit = 3)
        if (parts.isEmpty()) return
        val target = parts[0].trim()
        if (target.isEmpty()) return
        if (!acceptAll && target != "ALL" && names.none { it.equals(target, ignoreCase = true) }) return

        val taskId: String?
        val command: String
        if (parts.size == 2) {
            taskId = null
            command = parts[1]
        } else if (parts.size == 3) {
            taskId = parts[1]
            command = parts[2]
        } else {
            return
        }
        if (command.isBlank()) return

        val owner = plugin ?: return
        val cleaned = command.trim().removePrefix("/")
        val display = if (target == "ALL") owner.getServerName() else target
        owner.log_info("跨服命令桥执行：[$display] /$cleaned")

        Bukkit.getScheduler().runTask(owner, Runnable {
            // 抓这段时间的控制台输出：dispatchCommand 只告诉我们"命令存在"，
            // 真正的失败（玩家不存在、参数不对）只会打在控制台里。
            val capture = ConsoleCapture.start()
            val ok = runCatching { Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cleaned) }
                .getOrDefault(false)
            if (taskId.isNullOrBlank()) {
                ConsoleCapture.stop(capture)
                return@Runnable
            }
            // 日志框架可能是异步的，等一小会儿再读，别把输出读空。
            Bukkit.getScheduler().runTaskLater(owner, Runnable {
                val lines = ConsoleCapture.stop(capture)
                val failure = ConsoleCapture.failureReason(lines)
                when {
                    !ok -> {
                        // 命令不存在、没有权限，或者根本没有这条命令
                        publish(
                            "$taskId|[ERROR]|${owner.getServerName()} 执行失败" +
                                "（命令不存在或没有权限）：/$cleaned"
                        )
                    }
                    failure != null -> {
                        publish("$taskId|[ERROR]|${owner.getServerName()} 执行失败：$failure（命令：/$cleaned）")
                    }
                    else -> {
                        publish("$taskId|[OUTPUT]|${owner.getServerName()} 执行成功：/$cleaned")
                        publish("$taskId|[COMPLETE]|")
                    }
                }
            }, CAPTURE_DELAY_TICKS)
        })
    }

    /** 代理端是否已连上 Redis，即 /qqbind 转发通道是否可用。 */
    fun isConnected(): Boolean = pool != null

    /**
     * 把子服的 `/qqbind` 转给代理端校验。
     *
     * 验证码由代理端的 QQ 命令生成，只存在于代理进程内存里；子服本地查不到
     * 时走这条通道，由代理消费验证码、写绑定库并直接私聊玩家结果。
     */
    fun forwardQqBind(playerName: String, code: String): Boolean {
        val current = pool ?: return false
        val safeName = playerName.replace("|", "").trim()
        val safeCode = code.replace("|", "").trim()
        if (safeName.isEmpty() || safeCode.isEmpty()) return false
        return runCatching {
            current.resource.use { it.publish("${channel}_qqbind", "$safeName|$safeCode") }
            true
        }.getOrElse {
            plugin?.log_warning("转发 /qqbind 到代理端失败：${it.message}")
            false
        }
    }

    /**
     * 把自己的服名注册到代理端的子服注册表（`huhobot:servers` + `huhobot:server:<服名>`）。
     *
     * 子服模式里 QQ 只登录在代理端，子服自己的服名是「这个服在群里的身份」；
     * 面板「子服务器」页靠它列出该服，再给它绑定专属的群 ID。
     * 桥刚连上时可能还没就绪，所以延迟 + 重试几次。
     */
    fun registerSelf(plugin: HuHoBotSpigot, attempts: Int = 5) {
        val name = runCatching { plugin.getServerName() }.getOrDefault("").trim()
        if (name.isEmpty()) return
        val thread = Thread({
            repeat(attempts) { attempt ->
                if (publishEvent("register", name)) {
                    plugin.log_info("已向代理端注册子服身份：$name")
                    return@Thread
                }
                try {
                    Thread.sleep(2_000L + attempt * 1_000L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            plugin.log_warning("向代理端注册子服身份失败（$name）：跨服桥未就绪")
        }, "Kajiuli-ServerRegister")
        thread.isDaemon = true
        thread.start()
    }

    /** 向代理端的事件频道上报（`type|data`），当前用于封禁通知。 */
    fun publishEvent(type: String, data: String): Boolean {
        val current = pool ?: return false
        return runCatching {
            current.resource.use { it.publish("${channel}_event", "$type|$data") }
            true
        }.getOrElse {
            plugin?.log_warning("上报事件 $type 失败：${it.message}")
            false
        }
    }

    private fun publish(message: String) {
        val current = pool ?: return
        runCatching {
            current.resource.use { it.publish("${channel}_callback", message) }
        }.onFailure { plugin?.log_warning("跨服命令桥回传结果失败：${it.message}") }
    }

    /** 命令执行后等多久再读取控制台捕获（tick）：给异步日志框架一点落盘时间。 */
    private const val CAPTURE_DELAY_TICKS = 6L

    /**
     * 代理面板保存时下发的配置项（不属于代理端的那些），落到本服 config.yml。
     *
     * 消息格式：`ALL|<json>` 或 `<服务器名>|<json>`，json 是 dotted path → 值的映射。
     * 本服 config.yml 里没有的键直接跳过，免得多服共用一份面板时互相写脏数据。
     */
    private fun handleConfigMessage(message: String) {
        val owner = plugin ?: return
        val cut = message.indexOf('|')
        if (cut <= 0) return
        val target = message.substring(0, cut).trim()
        if (target != "ALL" && names.none { it.equals(target, ignoreCase = true) }) return

        val payload = message.substring(cut + 1)
        val received = runCatching {
            com.alibaba.fastjson.JSON.parseObject(payload) ?: return
        }.getOrElse {
            owner.log_warning("配置下发内容解析失败: ${it.message}")
            return
        }
        val accepted = com.alibaba.fastjson.JSONObject()
        var skipped = 0
        for (key in received.keys) {
            if (owner.config.contains(key, true)) accepted[key] = received[key] else skipped++
        }
        if (accepted.isEmpty()) {
            owner.log_info("收到代理下发的 ${received.size} 项配置，本服都不使用，已跳过")
            return
        }
        val ok = owner.applyWebUiConfigChanges(accepted)
        owner.log_info(
            "已应用代理下发的 ${accepted.size} 项配置" +
                (if (skipped > 0) "（另有 $skipped 项本服不使用）" else "") +
                "，结果：" + if (ok) "成功" else "失败"
        )
    }

    private class JedisPubSubAdapter : redis.clients.jedis.JedisPubSub() {
        override fun onMessage(channel: String, message: String) {
            if (channel.endsWith("_config")) handleConfigMessage(message) else handleMessage(message)
        }
    }
}