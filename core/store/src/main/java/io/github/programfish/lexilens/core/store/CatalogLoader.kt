package io.github.programfish.lexilens.core.store

import kotlinx.serialization.json.Json
import java.io.InputStream

/**
 * models.json 加载与解析。
 *
 * 来源优先级：
 *  1. **远程清单**（可选，用于后续更新模型列表）—— E 阶段先不做，留接口
 *  2. **内置 assets**（APK 打包，保证离线可用）
 */
object CatalogLoader {

    private val json = Json {
        ignoreUnknownKeys = true       // 向后兼容：新清单加字段不炸旧版本
        isLenient = true
        coerceInputValues = true
    }

    /** 从 assets 的 models.json 解析 */
    fun fromAsset(openAsset: (String) -> InputStream): Catalog {
        openAsset(ASSET_NAME).use { ins ->
            return json.decodeFromString(Catalog.serializer(), ins.readBytes().decodeToString())
        }
    }

    /** 从字符串解析（测试用） */
    fun fromJson(text: String): Catalog =
        json.decodeFromString(Catalog.serializer(), text)

    const val ASSET_NAME = "models.json"
}