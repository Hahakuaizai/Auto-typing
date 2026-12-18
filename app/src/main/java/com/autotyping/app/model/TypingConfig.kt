package com.autotyping.app.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

enum class TypingMode(val label: String) {
    CHAR_BY_CHAR("逐字输入"),
    LINE_BY_LINE("逐行输入"),
    PASTE_FALLBACK("粘贴兜底");

    companion object {
        fun fromName(name: String?): TypingMode {
            return entries.firstOrNull { it.name == name } ?: CHAR_BY_CHAR
        }
    }
}

enum class TypingStatus {
    IDLE,
    COUNTDOWN,
    TYPING,
    PAUSED,
    COMPLETED,
    ERROR
}

data class TypingConfig(
    val text: String = "",
    val mode: TypingMode = TypingMode.CHAR_BY_CHAR,
    val charDelayMs: Long = 120L,
    val jitterMs: Long = 40L,
    val startDelaySec: Int = 3,
    val repeatCount: Int = 1,
    val repeatIntervalMs: Long = 800L,
    val clearBeforeStart: Boolean = false,
    val autoClickSend: Boolean = false,
    val sendButtonKeywords: String = DEFAULT_SEND_KEYWORDS
) {
    fun sanitized(): TypingConfig = copy(
        charDelayMs = charDelayMs.coerceIn(MIN_CHAR_DELAY_MS, MAX_CHAR_DELAY_MS),
        jitterMs = jitterMs.coerceIn(0L, MAX_JITTER_MS),
        startDelaySec = startDelaySec.coerceIn(0, MAX_START_DELAY_SEC),
        repeatCount = repeatCount.coerceIn(1, MAX_REPEAT_COUNT),
        repeatIntervalMs = repeatIntervalMs.coerceIn(0L, MAX_REPEAT_INTERVAL_MS),
        sendButtonKeywords = sendButtonKeywords.ifBlank { DEFAULT_SEND_KEYWORDS }
    )

    companion object {
        const val MIN_CHAR_DELAY_MS = 20L
        const val MAX_CHAR_DELAY_MS = 2000L
        const val MAX_JITTER_MS = 500L
        const val MAX_START_DELAY_SEC = 15
        const val MAX_REPEAT_COUNT = 999
        const val MAX_REPEAT_INTERVAL_MS = 10_000L
        const val DEFAULT_SEND_KEYWORDS = "发送,Send,提交"
    }
}

data class TypingPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val text: String,
    val updatedAt: Long = System.currentTimeMillis()
)

data class TypingState(
    val status: TypingStatus = TypingStatus.IDLE,
    val currentStep: Int = 0,
    val totalSteps: Int = 0,
    val currentRound: Int = 0,
    val totalRounds: Int = 0,
    val countdownSec: Int = 0,
    val message: String = "就绪"
) {
    val progressPercent: Int
        get() {
            if (totalSteps <= 0) return if (status == TypingStatus.COMPLETED) 100 else 0
            return ((currentStep.toDouble() / totalSteps.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }

    val isActive: Boolean
        get() = status == TypingStatus.COUNTDOWN ||
            status == TypingStatus.TYPING ||
            status == TypingStatus.PAUSED
}

/**
 * Pure Kotlin planning & timing helpers with no Android framework dependency,
 * keeping unit tests fast and deterministic on JVM.
 */
object TypingPlanner {

    fun splitIntoCodePoints(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<String>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            result.add(text.substring(i, i + charCount))
            i += charCount
        }
        return result
    }

    fun splitLines(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return text.replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .filter { it.isNotEmpty() }
    }

    fun buildSteps(config: TypingConfig): List<String> {
        return when (config.mode) {
            TypingMode.CHAR_BY_CHAR -> splitIntoCodePoints(config.text)
            TypingMode.LINE_BY_LINE -> splitLines(config.text)
            TypingMode.PASTE_FALLBACK -> splitIntoCodePoints(config.text)
        }
    }

    fun computeDelayMs(baseMs: Long, jitterMs: Long, randomUnit: Double): Long {
        val safeBase = max(10L, baseMs)
        val safeJitter = max(0L, jitterMs)
        if (safeJitter == 0L) return safeBase
        val unit = randomUnit.coerceIn(0.0, 1.0)
        val offset = ((unit * 2.0 - 1.0) * safeJitter).toLong()
        return max(10L, safeBase + offset)
    }

    fun parseKeywords(raw: String): List<String> {
        return raw.split(',', '，', ';', '；', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}

class ConfigStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREF_NAME,
        Context.MODE_PRIVATE
    )

    fun loadConfig(): TypingConfig {
        return TypingConfig(
            text = prefs.getString(KEY_TEXT, DEFAULT_SAMPLE_TEXT) ?: DEFAULT_SAMPLE_TEXT,
            mode = TypingMode.fromName(prefs.getString(KEY_MODE, TypingMode.CHAR_BY_CHAR.name)),
            charDelayMs = prefs.getLong(KEY_CHAR_DELAY, 120L),
            jitterMs = prefs.getLong(KEY_JITTER, 40L),
            startDelaySec = prefs.getInt(KEY_START_DELAY, 3),
            repeatCount = prefs.getInt(KEY_REPEAT_COUNT, 1),
            repeatIntervalMs = prefs.getLong(KEY_REPEAT_INTERVAL, 800L),
            clearBeforeStart = prefs.getBoolean(KEY_CLEAR_BEFORE, false),
            autoClickSend = prefs.getBoolean(KEY_AUTO_SEND, false),
            sendButtonKeywords = prefs.getString(KEY_SEND_KEYWORDS, TypingConfig.DEFAULT_SEND_KEYWORDS)
                ?: TypingConfig.DEFAULT_SEND_KEYWORDS
        ).sanitized()
    }

    fun saveConfig(config: TypingConfig) {
        val clean = config.sanitized()
        prefs.edit()
            .putString(KEY_TEXT, clean.text)
            .putString(KEY_MODE, clean.mode.name)
            .putLong(KEY_CHAR_DELAY, clean.charDelayMs)
            .putLong(KEY_JITTER, clean.jitterMs)
            .putInt(KEY_START_DELAY, clean.startDelaySec)
            .putInt(KEY_REPEAT_COUNT, clean.repeatCount)
            .putLong(KEY_REPEAT_INTERVAL, clean.repeatIntervalMs)
            .putBoolean(KEY_CLEAR_BEFORE, clean.clearBeforeStart)
            .putBoolean(KEY_AUTO_SEND, clean.autoClickSend)
            .putString(KEY_SEND_KEYWORDS, clean.sendButtonKeywords)
            .apply()
    }

    fun loadPresets(): List<TypingPreset> {
        val raw = prefs.getString(KEY_PRESETS, null)
        if (raw == null) {
            val defaults = defaultPresets()
            writePresets(defaults)
            return defaults
        }
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        TypingPreset(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            name = obj.optString("name", "未命名模板"),
                            text = obj.optString("text", ""),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )
                }
            }
        }.getOrElse { emptyList() }
    }

    fun savePreset(name: String, text: String): List<TypingPreset> {
        val trimmedName = name.trim().ifBlank { "模板 ${loadPresets().size + 1}" }
        val current = loadPresets().toMutableList()
        val existingIdx = current.indexOfFirst { it.name == trimmedName }
        val item = TypingPreset(
            id = if (existingIdx >= 0) current[existingIdx].id else UUID.randomUUID().toString(),
            name = trimmedName,
            text = text,
            updatedAt = System.currentTimeMillis()
        )
        if (existingIdx >= 0) {
            current[existingIdx] = item
        } else {
            current.add(0, item)
        }
        writePresets(current)
        return current
    }

    fun deletePreset(id: String): List<TypingPreset> {
        val updated = loadPresets().filterNot { it.id == id }
        writePresets(updated)
        return updated
    }

    private fun writePresets(presets: List<TypingPreset>) {
        val arr = JSONArray()
        presets.forEach { preset ->
            arr.put(
                JSONObject().apply {
                    put("id", preset.id)
                    put("name", preset.name)
                    put("text", preset.text)
                    put("updatedAt", preset.updatedAt)
                }
            )
        }
        prefs.edit().putString(KEY_PRESETS, arr.toString()).apply()
    }

    private fun defaultPresets(): List<TypingPreset> = listOf(
        TypingPreset(
            id = "preset-hello",
            name = "打招呼测试",
            text = "你好，这是一条来自 AutoTyping 的自动打字测试消息！"
        ),
        TypingPreset(
            id = "preset-lines",
            name = "多行逐句示例",
            text = "第一行测试消息\n第二行测试消息\n第三行测试消息"
        )
    )

    companion object {
        private const val PREF_NAME = "auto_typing_prefs"
        private const val KEY_TEXT = "text"
        private const val KEY_MODE = "mode"
        private const val KEY_CHAR_DELAY = "char_delay_ms"
        private const val KEY_JITTER = "jitter_ms"
        private const val KEY_START_DELAY = "start_delay_sec"
        private const val KEY_REPEAT_COUNT = "repeat_count"
        private const val KEY_REPEAT_INTERVAL = "repeat_interval_ms"
        private const val KEY_CLEAR_BEFORE = "clear_before_start"
        private const val KEY_AUTO_SEND = "auto_click_send"
        private const val KEY_SEND_KEYWORDS = "send_keywords"
        private const val KEY_PRESETS = "presets_json"
        private const val DEFAULT_SAMPLE_TEXT = "你好，这是一条自动打字测试文本。"
    }
}
