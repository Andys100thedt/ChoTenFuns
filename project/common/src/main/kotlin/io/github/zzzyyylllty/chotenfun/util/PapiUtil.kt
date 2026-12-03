package io.github.zzzyyylllty.chotenfun.util

import io.github.zzzyyylllty.chotenfun.logger.severeS
import me.clip.placeholderapi.PlaceholderAPI
import org.bukkit.entity.Player
import java.util.concurrent.atomic.AtomicBoolean

/** 最多记录一次 PAPI 缺失日志, 之后静默返回原文 */
private val papiMissingLogged = AtomicBoolean(false)

private fun logPapiMissingOnce() {
    if (papiMissingLogged.compareAndSet(false, true)) {
        severeS("PlaceholderAPI Not Found")
    }
}

fun String.replacePlaceholderSafety(player: Player?): String {
    if (!DependencyHelper.papi) {
        logPapiMissingOnce()
        return this
    }
    return try {
        PlaceholderAPI.setPlaceholders(player, this)
    } catch (ex: NoClassDefFoundError) {
        logPapiMissingOnce()
        this
    } catch (ex: Throwable) {
        // Placeholder expansions run third-party code; a broken expansion must
        // not take down the calling feature. Return the original text.
        severeS("PlaceholderAPI expansion failed: ${ex.javaClass.simpleName}: ${ex.message}")
        this
    }
}
fun List<String>.replacePlaceholderSafety(player: Player?): List<String> {
    if (!DependencyHelper.papi) {
        logPapiMissingOnce()
        return this
    }
    return try {
        PlaceholderAPI.setPlaceholders(player, this)
    } catch (ex: NoClassDefFoundError) {
        logPapiMissingOnce()
        this
    } catch (ex: Throwable) {
        severeS("PlaceholderAPI expansion failed: ${ex.javaClass.simpleName}: ${ex.message}")
        this
    }
}