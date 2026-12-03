/* Speaker attributes adapted from OmniVoice's Apache-2.0 voice_design.py.
 * Copyright 2026 Xiaomi Corp. (author: Han Zhu)
 */
package dev.renakoni.voicebox.model.omnivoice

import java.util.Locale

internal class OmniInstruction(value: String) {
    private data class Attribute(val group: Int, val english: String?, val chinese: String?) {
        fun display(chinesePreferred: Boolean) =
            if (chinesePreferred) chinese ?: requireNotNull(english) else english ?: requireNotNull(chinese)
    }

    private companion object {
        val bilingual = listOf(
            mapOf("male" to "男", "female" to "女"),
            mapOf("child" to "儿童", "teenager" to "少年", "young adult" to "青年", "middle-aged" to "中年", "elderly" to "老年"),
            mapOf("very low pitch" to "极低音调", "low pitch" to "低音调", "moderate pitch" to "中音调",
                "high pitch" to "高音调", "very high pitch" to "极高音调"),
            mapOf("whisper" to "耳语"),
        )
        const val ACCENT = 4
        const val DIALECT = 5
        val accents = listOf("american", "british", "australian", "chinese", "canadian", "indian", "korean", "portuguese",
            "russian", "japanese")
        val dialects = listOf("河南话", "陕西话", "四川话", "贵州话", "云南话", "桂林话", "济南话", "石家庄话",
            "甘肃话", "宁夏话", "青岛话", "东北话")
        val tags = buildMap {
            bilingual.forEachIndexed { group, translations ->
                translations.forEach { (english, chinese) ->
                    val attribute = Attribute(group, english, chinese)
                    put(english, attribute)
                    put(chinese, attribute)
                }
            }
            accents.forEach { name -> "$name accent".let { put(it, Attribute(ACCENT, it, null)) } }
            dialects.forEach { put(it, Attribute(DIALECT, null, it)) }
        }
    }

    private val attributes = value.split(',', '，').map(String::trim).filter(String::isNotEmpty).map { item ->
        requireNotNull(tags[item.lowercase(Locale.ROOT)]) { "Unsupported instruct attribute: ${item.take(80)}" }
    }
    private val hasAccent = attributes.any { it.group == ACCENT }
    private val hasDialect = attributes.any { it.group == DIALECT }

    init {
        require(!(hasAccent && hasDialect)) { "instruct cannot combine an English accent and a Chinese dialect" }
        val conflict = attributes.groupBy { it.group }.values.firstOrNull { it.size > 1 }
        require(conflict == null) {
            "Conflicting instruct attributes: ${conflict.orEmpty().joinToString { it.display(hasDialect) }}"
        }
    }

    fun forText(text: String): String {
        if (attributes.isEmpty()) return "None"
        val chinese = hasDialect || (!hasAccent && text.any { it in '\u4e00'..'\u9fff' })
        return attributes.joinToString(if (chinese) "，" else ", ") { it.display(chinese) }
    }
}
