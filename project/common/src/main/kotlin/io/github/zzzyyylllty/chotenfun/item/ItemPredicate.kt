package io.github.zzzyyylllty.chotenfun.item

import io.github.zzzyyylllty.chotenfun.logger.warningS

/**
 * 物品判定配置 (config.yml `item-predicate`)
 *
 * 决定"这件物品是不是 ChoTenFuns 物品"如何判定:
 *
 * ```yaml
 * item-predicate:
 *   # 依次读取这些 NBT 键, 第一个非空值即物品 ID (顺序 = 优先级)
 *   id:
 *     - sertraline_id    # 外部物品库写入的扁平键
 *     - chotenfuns.id    # 本插件自己的复合标签
 *   # 本插件生成物品时是否额外写入 chotenfuns.id
 *   write-builtin-id: true
 * ```
 *
 * 设计意图: 让外部物品库 (Sertraline 等) 生成的物品能被 ChoTenFuns 直接识别并使用。
 */
object ItemPredicate {

    /** 默认读取顺序, 见 [ItemTagKeys.DEFAULT_ID_KEYS] */
    val DEFAULT_ID_KEYS: List<String> = ItemTagKeys.DEFAULT_ID_KEYS

    /**
     * 按配置初始化判定规则。
     *
     * @param idKeys 读取键顺序; 空列表或全部非法时回退默认值
     * @param writeBuiltinId 生成物品时是否写入 `chotenfuns.id`
     */
    fun load(idKeys: List<String>?, writeBuiltinId: Boolean = true) {
        val cleaned = idKeys
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()

        if (cleaned.isEmpty()) {
            if (!idKeys.isNullOrEmpty()) {
                safeWarn("item-predicate.id 中没有任何有效键, 已回退默认顺序: ${DEFAULT_ID_KEYS.joinToString()}")
            }
            ItemTagKeys.idKeys = DEFAULT_ID_KEYS
        } else {
            ItemTagKeys.idKeys = cleaned
        }

        ItemTagKeys.writeBuiltinId = writeBuiltinId
    }

    /**
     * 记录告警。
     *
     * 日志栈依赖 TabooLib 平台服务, 在单元测试等无平台环境下不可用 ——
     * 配置问题绝不能因为"报错时把日志也写挂了"而升级成异常。
     */
    private fun safeWarn(message: String) {
        runCatching { warningS(message) }
    }

    /** 恢复默认 (供测试/重载使用) */
    fun reset() {
        ItemTagKeys.idKeys = DEFAULT_ID_KEYS
        ItemTagKeys.writeBuiltinId = true
    }
}
