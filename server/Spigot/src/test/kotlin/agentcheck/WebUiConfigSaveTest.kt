package agentcheck

import agent.adapter.config.YamlTextPatch
import agent.spigot.manager.ConfigUpgrade
import org.yaml.snakeyaml.Yaml
import kotlin.test.*

/**
 * 面板「保存更改」把同一段下的多个新键一次性写回时，不能出现
 * 「请先将内联配置段改为多行 YAML 后再新增子项」这种整页保存失败。
 */
class WebUiConfigSaveTest {

    private val base = """
        serverName: 测试服
        server-notify:
          # 是否启用「server-notify」功能。
          enabled: true
          shutdown:
            enabled: true
            message: 服务器已正常关闭
          restart-window: 180
        # 末尾注释要保留
    """.trimIndent()

    private fun load(text: String): Map<String, Any?> = Yaml().load(text)

    private fun assertPatch(raw: String, changes: Map<String, Any?>, block: (String) -> Unit) {
        val next = YamlTextPatch.patch(raw, changes)
        block(next)
    }

    @Test
    fun newSubtreeWithSeveralKeysIsWrittenAsBlockForBothEntries() {
        val changes = linkedMapOf<String, Any?>(
            "server-notify.start.enabled" to true,
            "server-notify.start.message" to "服务器已开启"
        )
        assertPatch(base, changes) { next ->
            val loaded = load(next)
            @Suppress("UNCHECKED_CAST")
            val notify = loaded["server-notify"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val start = notify["start"] as Map<String, Any?>
            assertEquals(true, start["enabled"])
            assertEquals("服务器已开启", start["message"])
            // 原有内容与注释一行不少
            assertTrue(next.contains("# 是否启用「server-notify」功能。"))
            assertTrue(next.contains("# 末尾注释要保留"))
            assertEquals(180, notify["restart-window"])
            // 新段是块写法，不是内联 JSON
            assertTrue(next.contains("  start:"), next)
            assertFalse(next.contains("{\"enabled\""), next)
        }
    }

    @Test
    fun reverseOrderAlsoSucceeds() {
        val changes = linkedMapOf<String, Any?>(
            "server-notify.start.message" to "服务器已开启",
            "server-notify.start.enabled" to true
        )
        assertPatch(base, changes) { next ->
            @Suppress("UNCHECKED_CAST")
            val start = (load(next)["server-notify"] as Map<String, Any?>)["start"] as Map<String, Any?>
            assertEquals("服务器已开启", start["message"])
            assertEquals(true, start["enabled"])
        }
    }

    /** 有人手写成 `start: {enabled: true}` 时也要能自动展开，而不是整次保存失败。 */
    @Test
    fun inlineParentIsExpandedInsteadOfFailing() {
        val raw = base.replace(
            "  restart-window: 180",
            "  restart-window: 180\n  start: {enabled: true}"
        )
        assertPatch(raw, mapOf("server-notify.start.message" to "服务器已开启")) { next ->
            @Suppress("UNCHECKED_CAST")
            val start = (load(next)["server-notify"] as Map<String, Any?>)["start"] as Map<String, Any?>
            assertEquals(true, start["enabled"])
            assertEquals("服务器已开启", start["message"])
            assertFalse(next.contains("{enabled"), next)
        }
    }

    @Test
    fun keyWithTrailingCommentIsNotTreatedAsInline() {
        val raw = base.replace("server-notify:", "server-notify: # 状态通知")
        assertPatch(raw, mapOf("server-notify.start.enabled" to true)) { next ->
            @Suppress("UNCHECKED_CAST")
            val start = (load(next)["server-notify"] as Map<String, Any?>)["start"] as Map<String, Any?>
            assertEquals(true, start["enabled"])
        }
    }

    @Test
    fun nestedNewSectionKeepsParentCommentAndSiblings() {
        val raw = base.replace(
            "  restart-window: 180",
            "  restart-window: 180\n  crash:\n    enabled: true\n    message: 崩溃了"
        )
        assertPatch(raw, mapOf("server-notify.start.enabled" to false)) { next ->
            @Suppress("UNCHECKED_CAST")
            val notify = load(next)["server-notify"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            assertEquals("崩溃了", (notify["crash"] as Map<String, Any?>)["message"])
            @Suppress("UNCHECKED_CAST")
            assertEquals(false, (notify["start"] as Map<String, Any?>)["enabled"])
        }
    }

    /** 服务端侧的 ConfigUpgrade 是同一套算法的副本，必须一起修好。 */
    @Test
    fun serverSideCopyBehavesTheSame() {
        val next = ConfigUpgrade.patch(
            base,
            linkedMapOf<String, Any?>(
                "server-notify.start.enabled" to true,
                "server-notify.start.message" to "服务器已开启"
            )
        )
        @Suppress("UNCHECKED_CAST")
        val start = (load(next)["server-notify"] as Map<String, Any?>)["start"] as Map<String, Any?>
        assertEquals(true, start["enabled"])
        assertEquals("服务器已开启", start["message"])
        assertTrue(next.contains("  start:"), next)
    }

    @Test
    fun listsOfScalarsStayInlineAndReadable() {
        val raw = "bot:\n  groups: []\n"
        val next = YamlTextPatch.patch(raw, mapOf("bot.groups" to listOf("10001", "10002")))
        @Suppress("UNCHECKED_CAST")
        val groups = (load(next)["bot"] as Map<String, Any?>)["groups"] as List<Any?>
        assertEquals(listOf<Any?>("10001", "10002"), groups)
    }
}