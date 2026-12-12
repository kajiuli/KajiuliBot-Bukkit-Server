package agent.spigot.manager

import agent.spigot.HuHoBotSpigot
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.scheduler.BukkitTask
import java.io.File

/**
 * 拉黑检测：玩家在子服被封禁时通知代理端，由代理端把绑定的 QQ 号踢出该服的群。
 *
 * Bukkit 没有标准的"封禁事件"，这里两路兜底：
 *  1. 拦截 `/ban`、`/minecraft:ban` 命令，命中就上报（及时）；
 *  2. 每 60 秒比对 `banned-players.json` 的新增条目（应对控制台、面板、其它插件封禁）。
 *
 * 目前只处理"新增封禁"，解封不做反向操作。
 */
object BanWatcher : Listener {

    private var task: BukkitTask? = null
    private var known: MutableSet<String> = mutableSetOf()
    private var plugin: HuHoBotSpigot? = null

    fun start(plugin: HuHoBotSpigot) {
        stop()
        this.plugin = plugin
        known = readBannedNames().toMutableSet()
        // 每秒拦一次 ban 命令，第一优先级，不取消事件
        Bukkit.getPluginManager().registerEvents(this, plugin)
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, Runnable {
            runCatching { poll() }
        }, 20L * 60, 20L * 60)
    }

    fun stop() {
        task?.cancel()
        task = null
        runCatching { org.bukkit.event.HandlerList.unregisterAll(this) }
        plugin = null
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        val parts = event.message.trim().removePrefix("/").split(Regex("\\s+"))
        if (parts.isEmpty()) return
        val name = parts[0].substringAfterLast(':').lowercase()
        if (name != "ban") return
        val target = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (target.startsWith("-")) return
        report(target)
    }

    private fun poll() {
        val current = readBannedNames()
        val added = current - known
        known = current.toMutableSet()
        added.forEach(::report)
    }

    private fun report(playerName: String) {
        val owner = plugin ?: return
        val server = owner.getServerName()
        RemoteCommandBridge.publishEvent("ban", "$server|$playerName")
        owner.log_info("检测到玩家 $playerName 被封禁，已通知代理端处理其 QQ 群成员身份")
    }

    /** 读原版 `banned-players.json`，只取 name 字段。 */
    private fun readBannedNames(): Set<String> {
        val file = File("banned-players.json")
        if (!file.isFile) return emptySet()
        return runCatching {
            val text = file.readText(Charsets.UTF_8)
            Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toSet()
        }.getOrDefault(emptySet())
    }
}