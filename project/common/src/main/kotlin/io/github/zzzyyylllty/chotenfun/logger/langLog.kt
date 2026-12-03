package io.github.zzzyyylllty.chotenfun.logger

import io.github.zzzyyylllty.chotenfun.ChoTenFun
import io.github.zzzyyylllty.chotenfun.util.minimessage.legacyToMiniMessage
import io.github.zzzyyylllty.chotenfun.util.mmUtil
import net.kyori.adventure.audience.Audience
import org.bukkit.command.CommandSender
import taboolib.common.platform.function.submit
import taboolib.module.lang.asLangText

val prefix = "[<gradient:#c4797a:#d6c68a:#7289b5>ChoTenFun</gradient>]"



fun infoL(node: String,vararg args: Any) {
    infoS(ChoTenFun.console.asLangText(node,*args))
}
fun severeL(node: String,vararg args: Any) {
    severeS(ChoTenFun.console.asLangText(node,*args))
}
fun warningL(node: String,vararg args: Any) {
    warningS(ChoTenFun.console.asLangText(node,*args))
}

// 日志一律走**主线程** `submit` (而不是 submitAsync):
//  - 控制台输出本身很快, 没有必要为了它把消息丢到线程池;
//  - submitAsync 会让同一段代码里先后打印的多条日志在控制台上乱序
//    (启动摘要、reload 各阶段结果尤其明显);
//  - 关服流程里 (DISABLE) 异步任务可能已经不再被调度, 关键的错误信息会
//    直接丢在队列里没打出来。
// 消息字符串在调用线程就已求值完毕, 切线程不会改变内容。

// 已在主线程时直接发送: DISABLE 阶段 Bukkit 拒绝调度新任务 (抛
// IllegalPluginAccessException), 走 submit 会让关服日志全部被吞掉。
// 只有异步线程才切回主线程。
private fun emit(text: String) {
    runCatching {
        if (org.bukkit.Bukkit.isPrimaryThread()) {
            ChoTenFun.consoleSender.sendStringAsComponent(text)
        } else {
            submit { ChoTenFun.consoleSender.sendStringAsComponent(text) }
        }
    }
}

fun fineS(message: String) {
    val text = "<#9a9aa2>$prefix [<#6fb3b0>FINE</#6fb3b0>]</gray> <reset>$message"
    emit(text)
}

fun debugS(message: String) {
    val text = "<#9a9aa2>$prefix [<#9a9aa2>DEBUG</#9a9aa2>]</gray> <#9a9aa2>$message"
    emit(text)
}

fun infoS(message: String) {
    val text = "<#9a9aa2>$prefix [<#6fb3b0>INFO</#6fb3b0>]</gray> <reset>$message"
    emit(text)
}

fun warningS(message: String) {
    val text = "<#9a9aa2>$prefix [<#d6c68a>WARN</#d6c68a>]</gray> <#d6c68a>$message"
    emit(text)
}

fun severeS(message: String) {
    val text = "<#9a9aa2>$prefix [<#c2a06a>ERROR</#c2a06a>]</gray> <#e4e4e8>$message"
    emit(text)
}

fun CommandSender.sendStringAsComponent(message: String) {
    val sender = this
    val audience = sender as? Audience
    if (audience != null) {
        audience.sendMessage(mmUtil.deserialize(message.legacyToMiniMessage()))
    } else {
        // 非 Adventure 平台 (如原生 Bukkit): 回退为纯文本发送, 不做强转
        sender.sendMessage(message.legacyToMiniMessage().replace(Regex("<[^>]+>"), ""))
    }
}
