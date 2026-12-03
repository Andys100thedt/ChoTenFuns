package io.github.zzzyyylllty.chotenfun.util

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.dataformat.toml.TomlFactory
// import com.fasterxml.jackson.dataformat.hocon.HoconFactory
import com.fasterxml.jackson.module.kotlin.*
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.type.TypeReference
import io.github.zzzyyylllty.chotenfun.logger.warningS
import java.util.concurrent.ConcurrentHashMap

/** 按 JsonFactory 类型缓存 ObjectMapper, 避免每次调用重建 */
private val mapperCache = ConcurrentHashMap<Class<out JsonFactory>, ObjectMapper>()

fun parseToMap(data: String, format: String): Map<String, Any?>? {
    val factory: JsonFactory = when (format.lowercase()) {
        "json" -> null // Use default JsonFactory
        "yaml" -> YAMLFactory()
        "toml" -> TomlFactory()
        // "hocon" -> HoconFactory()
        else -> throw IllegalArgumentException("Unsupported format: $format")
    } ?: JsonFactory() // Default to JSON if format is not specified

    return try {
        val mapper = mapperCache.getOrPut(factory.javaClass) {
            ObjectMapper(factory).registerKotlinModule()
        }
        mapper.readValue(data, object : TypeReference<Map<String, Any?>>() {})
    } catch (e: Exception) {
        warningS("Error parsing $format: ${e.message}")
        null
    }
}