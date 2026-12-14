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

    /**
     * 回归测试（0.1.7 线上事故）：取群列表的链路若被接成环
     * （resolve → getServerGroups → groupsOf → allGroups → resolve），
     * 以前会无限递归直接 StackOverflowError，整个插件的事件回调全废。
     * 这里让「取子服群」的时候又回来调一次 resolve，验证外层只进一次、内层立刻退化。
     */
    @Test
    fun reentrantResolveDegradesInsteadOfRecursing() {
        var serverGroupLookups = 0
        var nested: List<String>? = null

        val result = PushGroupResolver.resolve(
            configured = emptyList(),
            mainGroups = { emptyList() },
            serverGroups = {
                serverGroupLookups++
                nested = PushGroupResolver.resolve(
                    configured = listOf("cfg"),
                    mainGroups = { error("重入时不允许再取主群") },
                    serverGroups = { error("重入时不允许再取子服群") },
                    seenGroups = { error("重入时不允许再取活跃群") }
                )
                mapOf("s" to listOf("g1"))
            },
            seenGroups = { emptyList() }
        )

        assertEquals(1, serverGroupLookups, "重入时必须立刻退化，不允许再往下递归")
        assertEquals(listOf("cfg"), nested, "重入时只能拿到配置里的群")
        assertEquals(listOf("g1"), result)
    }

    /** 保护逻辑不能把正常配置丢掉：重入退化时仍要用 configured。 */
    @Test
    fun reentrantResolveStillUsesConfiguredGroups() {
        var nested: List<String>? = null
        PushGroupResolver.resolve(
            configured = emptyList(),
            mainGroups = { emptyList() },
            serverGroups = {
                nested = PushGroupResolver.resolve(
                    configured = listOf("cfg"),
                    mainGroups = { emptyList() },
                    serverGroups = { emptyMap() },
                    seenGroups = { emptyList() }
                )
                emptyMap()
            },
            seenGroups = { emptyList() }
        )
        assertEquals(listOf("cfg"), nested)
    }

    /** 保护用完必须复位，否则同一线程后面所有推送都会退化成只用配置。 */
    @Test
    fun guardIsReleasedAfterResolve() {
        PushGroupResolver.resolve(
            configured = emptyList(),
            mainGroups = { emptyList() },
            serverGroups = { emptyMap() },
            seenGroups = { listOf("seen") }
        )
        val result = PushGroupResolver.resolve(
            configured = emptyList(),
            mainGroups = { listOf("main") },
            serverGroups = { mapOf("ih" to listOf("ih-group")) },
            seenGroups = { emptyList() }
        )
        assertEquals(listOf("main", "ih-group"), result)
    }
}