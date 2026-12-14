package agentcheck

import agent.adapter.config.PushGroupResolver
import kotlin.test.*

/** 主动推送的群选择顺序：config → 注册表绑定 → 最近有消息往来的群。 */
class PushGroupResolverTest {

    @Test
    fun configuredGroupsWin() {
        val result = PushGroupResolver.resolve(
            configured = listOf("cfg-group"),
            mainGroups = listOf("main-group"),
            serverGroups = mapOf("ih" to listOf("ih-group")),
            seenGroups = listOf("seen-group")
        )
        assertEquals(listOf("cfg-group"), result)
    }

    @Test
    fun fallsBackToRegistryWhenConfigEmpty() {
        val result = PushGroupResolver.resolve(
            configured = emptyList(),
            mainGroups = listOf("main-group"),
            serverGroups = mapOf("ih" to listOf("ih-group"), "mc" to listOf("mc-group")),
            seenGroups = listOf("seen-group")
        )
        assertEquals(listOf("main-group", "ih-group", "mc-group"), result)
    }

    /** 群一个都没配时的核心场景：必须还能发出去，否则进服/开服提示全部静默。 */
    @Test
    fun fallsBackToRecentlyActiveGroup() {
        val result = PushGroupResolver.resolve(
            configured = emptyList(),
            mainGroups = emptyList(),
            serverGroups = emptyMap(),
            seenGroups = listOf("seen-group")
        )
        assertEquals(listOf("seen-group"), result)
    }

    @Test
    fun duplicateAndBlankEntriesAreDropped() {
        val result = PushGroupResolver.resolve(
            configured = listOf("g1", " g1 ", "", "  "),
            mainGroups = emptyList(),
            serverGroups = emptyMap(),
            seenGroups = emptyList()
        )
        assertEquals(listOf("g1"), result)
    }

    @Test
    fun nothingAnywhereYieldsEmpty() {
        assertTrue(
            PushGroupResolver.resolve(emptyList(), emptyList(), emptyMap(), emptyList()).isEmpty()
        )
    }
}