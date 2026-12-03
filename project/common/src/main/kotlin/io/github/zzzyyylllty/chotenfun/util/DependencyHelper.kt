package io.github.zzzyyylllty.chotenfun.util

import org.bukkit.Bukkit


object DependencyHelper {

    /** 每次都查询当前启用状态, 不缓存 —— 插件可能在运行时被装载/卸载 */
    val wg: Boolean
        get() = isPluginInstalled("WorldGuard")

    val papi: Boolean
        get() = isPluginInstalled("PlaceholderAPI")

    val sertraline: Boolean
        get() = isPluginInstalled("Sertraline")

    fun isPluginInstalled(name: String): Boolean {
        return Bukkit.getPluginManager().getPlugin(name)?.isEnabled == true
    }

}


