package agent.spigot.manager

/**
 * 按服务端实现反查 CraftBukkit 内部类的真实包路径。
 *
 * 原代码把 `org.bukkit.craftbukkit.util.CraftMagicNumbers` 写死，1.17 之后包名带版本
 * （如 `org.bukkit.craftbukkit.v1_20_R1.util.CraftMagicNumbers`），Arclight/Mohist 这类
 * 混合端还可能挂在别的包下，写死必然 ClassNotFound。
 *
 * 这里从服务端主类的包名反推，再逐个候选查找，找不到就返回 null 让调用方降级。
 */
object NmsClasses {

    /** 缓存 server 包名，例如 `org.bukkit.craftbukkit.v1_20_R1`。 */
    @Volatile
    private var serverPackage: String? = null

    private fun resolveServerPackage(): String? {
        serverPackage?.let { return it }
        val pkg = runCatching {
            val name = org.bukkit.Bukkit.getServer().javaClass.name
            // org.bukkit.craftbukkit.v1_20_R1.CraftServer -> org.bukkit.craftbukkit.v1_20_R1
            name.substringBeforeLast('.')
        }.getOrNull()?.takeIf { it.startsWith("org.bukkit.craftbukkit") || it.startsWith("org.cardboardpowered") }
        serverPackage = pkg
        return pkg
    }

    /**
     * 查找内部类：先在 server 包下找，再退回无版本的旧包名。
     *
     * @param simpleNames 不含包名的类名，按优先级排列
     */
    fun find(vararg simpleNames: String): Class<*>? {
        val packages = buildList {
            resolveServerPackage()?.let { add(it) }
            add("org.bukkit.craftbukkit")
        }
        for (pkg in packages) {
            for (simple in simpleNames) {
                val loaded = runCatching { Class.forName("$pkg.$simple") }.getOrNull()
                if (loaded != null) return loaded
            }
        }
        return null
    }

    /** `CraftMagicNumbers`：`util` 子包。 */
    fun magicNumbers(): Class<*>? = find("util.CraftMagicNumbers", "CraftMagicNumbers")

    /** 1.20.2+ 的 `NbtIo` 与 `NbtAccounter`，旧版本用 `NBTCompressedStreamTools`。 */
    fun nbtIo(): Class<*>? = find(
        "nbt.NbtIo", "nbt.NBTCompressedStreamTools"
    )

    fun nbtAccounter(): Class<*>? = find(
        "nbt.NbtAccounter", "nbt.NBTReadLimiter"
    )
}