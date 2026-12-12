package agent.spigot.manager

import org.bukkit.Bukkit
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.LogRecord

/**
 * 抓取一小段时间内控制台输出。
 *
 * `Bukkit.dispatchCommand` 只返回"命令是否存在/有没有权限"，
 * `/tp 不存在的玩家`、`/give 参数不对` 这类运行期失败它照样返回 true，
 * 于是 QQ 里就出现了"执行成功"的假回执。这里在命令执行前后挂一个临时的
 * 日志捕获器（log4j2 优先，退化为 java.util.logging），把这段输出收集起来，
 * 交给调用方按关键字判断到底是成功还是失败。
 *
 * 全程反射 + try/catch：日志框架不认、或者插件被重载时，只会抓不到内容，不会抛异常。
 */
object ConsoleCapture {

    /** 一次抓取会话，收集到的行按顺序保存。 */
    class Session internal constructor() {
        internal val lines = CopyOnWriteArrayList<String>()
    }

    private val sessions = CopyOnWriteArrayList<Session>()
    private val attachLock = Any()

    private var log4jAppender: Any? = null
    private var log4jRoot: Any? = null
    private var julHandler: Handler? = null
    private var julLogger: java.util.logging.Logger? = null

    /** 开始抓取；必须与 [stop] 成对调用。 */
    fun start(): Session {
        val session = Session()
        sessions += session
        ensureAttached()
        return session
    }

    /** 结束抓取并返回这次抓到的所有行。 */
    fun stop(session: Session): List<String> {
        sessions -= session
        if (sessions.isEmpty()) detach()
        return session.lines.toList()
    }

    /**
     * 从抓到的输出里挑出"这条命令失败了"的证据。
     * 命中一条就够，调用方拿它当回执里的原因。
     */
    fun failureReason(lines: List<String>): String? {
        for (raw in lines) {
            val line = raw
                .replace(Regex("\u001B\\[[0-9;]*m"), "")
                .replace(Regex("§[0-9a-fk-orA-FK-OR]"), "")
                .trim()
            if (line.isEmpty()) continue
            if (FAILURE_PATTERNS.any { it.containsMatchIn(line) }) return line
        }
        return null
    }

    private fun dispatchLine(line: String?) {
        if (line.isNullOrBlank()) return
        if (sessions.isEmpty()) return
        sessions.forEach { it.lines += line }
    }

    private fun ensureAttached() {
        if (log4jAppender != null && julHandler != null) return
        synchronized(attachLock) {
            if (log4jAppender == null) attachLog4j2()
            if (julHandler == null) attachJul()
        }
    }

    /** 没有正在抓取的任务时把临时挂载的 appender/handler 摘掉，避免一直吃日志。 */
    private fun detach() {
        synchronized(attachLock) {
            val appender = log4jAppender
            val root = log4jRoot
            if (appender != null && root != null) {
                runCatching {
                    root.javaClass.methods
                        .firstOrNull { it.name == "removeAppender" && it.parameterCount == 1 }
                        ?.invoke(root, appender)
                }
            }
            log4jAppender = null
            log4jRoot = null

            val handler = julHandler
            val logger = julLogger
            if (handler != null && logger != null) {
                runCatching { logger.removeHandler(handler) }
            }
            julHandler = null
            julLogger = null
        }
    }

    /** log4j2（Paper / Arclight / Forge 都是它）：动态代理 Appender，只收消息文本。 */
    private fun attachLog4j2() {
        runCatching {
            val root = Class.forName("org.apache.logging.log4j.LogManager")
                .getMethod("getRootLogger")
                .invoke(null) ?: return
            val appenderType = Class.forName("org.apache.logging.log4j.core.Appender")
            val appender = Proxy.newProxyInstance(appenderType.classLoader, arrayOf(appenderType)) { proxy, method, args ->
                when (method.name) {
                    "append" -> {
                        captureLog4jEvent(args?.firstOrNull())
                        null
                    }
                    "isStarted" -> true
                    "isStopped" -> false
                    "getName" -> "KajiuliConsoleCapture"
                    "ignoreExceptions" -> false
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "KajiuliConsoleCapture"
                    else -> null
                }
            }
            val added = root.javaClass.methods
                .firstOrNull { it.name == "addAppender" && it.parameterCount == 1 }
                ?.invoke(root, appender) != null
            if (!added) return
            log4jRoot = root
            log4jAppender = appender
        }
    }

    private fun captureLog4jEvent(event: Any?) {
        if (event == null) return
        val text = runCatching {
            val message = event.javaClass.getMethod("getMessage").invoke(event)
            val formatted = message?.javaClass
                ?.methods
                ?.firstOrNull { it.name == "getFormattedMessage" && it.parameterCount == 0 }
                ?.invoke(message) as? String
            formatted ?: message?.toString()
        }.getOrNull()
        dispatchLine(text)
    }

    /** 纯 Spigot / 老平台：挂到 Bukkit 的 java.util.logging 根 logger 上。 */
    private fun attachJul() {
        runCatching {
            val logger = Bukkit.getLogger()
            val handler = object : Handler() {
                override fun publish(record: LogRecord?) {
                    dispatchLine(record?.message)
                }

                override fun flush() {}

                override fun close() {}
            }
            logger.addHandler(handler)
            julLogger = logger
            julHandler = handler
        }
    }

    private val FAILURE_KEYWORDS = listOf(
        "unknown player", "player not found", "no player was found", "player is not online",
        "not online", "unknown command", "unknown or incomplete", "incorrect argument",
        "invalid argument", "no entity was found", "does not exist", "cannot find",
        "you do not have permission", "do not have permission", "lacks permission",
        "only players", "cannot teleport", "can't teleport", "unable to",
        "usage:", "incomplete command",
        "未知", "不存在", "不在线", "无法", "失败", "参数", "用法", "没有权限", "错误的"
    )

    private val FAILURE_PATTERNS = FAILURE_KEYWORDS.map { Regex(Regex.escape(it), RegexOption.IGNORE_CASE) }
}