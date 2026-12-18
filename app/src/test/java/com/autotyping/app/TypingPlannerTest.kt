package com.autotyping.app

import com.autotyping.app.model.TypingConfig
import com.autotyping.app.model.TypingMode
import com.autotyping.app.model.TypingPlanner
import com.autotyping.app.model.TypingState
import com.autotyping.app.model.TypingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingPlannerTest {

    @Test
    fun splitIntoCodePoints_handlesAsciiChineseAndEmoji() {
        val parts = TypingPlanner.splitIntoCodePoints("Hi你好😀!")
        assertEquals(listOf("H", "i", "你", "好", "😀", "!"), parts)
    }

    @Test
    fun splitLines_normalizesCrlfAndSkipsEmptyLines() {
        val lines = TypingPlanner.splitLines("第一行\r\n\r\n第二行\n第三行\r")
        assertEquals(listOf("第一行", "第二行", "第三行"), lines)
    }

    @Test
    fun buildSteps_switchesByTypingMode() {
        val text = "AB\nCD"
        val charSteps = TypingPlanner.buildSteps(TypingConfig(text = text, mode = TypingMode.CHAR_BY_CHAR))
        val lineSteps = TypingPlanner.buildSteps(TypingConfig(text = text, mode = TypingMode.LINE_BY_LINE))
        val pasteSteps = TypingPlanner.buildSteps(TypingConfig(text = text, mode = TypingMode.PASTE_FALLBACK))

        assertEquals(listOf("A", "B", "\n", "C", "D"), charSteps)
        assertEquals(listOf("AB", "CD"), lineSteps)
        assertEquals(listOf("A", "B", "\n", "C", "D"), pasteSteps)
    }

    @Test
    fun computeDelayMs_respectsJitterBoundsAndMinimum() {
        assertEquals(100L, TypingPlanner.computeDelayMs(100L, 0L, 0.5))
        assertEquals(60L, TypingPlanner.computeDelayMs(100L, 40L, 0.0))
        assertEquals(140L, TypingPlanner.computeDelayMs(100L, 40L, 1.0))
        assertEquals(10L, TypingPlanner.computeDelayMs(20L, 100L, 0.0))
    }

    @Test
    fun parseKeywords_supportsMixedDelimitersAndDeduplicates() {
        val keywords = TypingPlanner.parseKeywords("发送, Send，提交; 发送\n确认 ")
        assertEquals(listOf("发送", "Send", "提交", "确认"), keywords)
    }

    @Test
    fun configSanitized_clampsOutOfRangeValues() {
        val cfg = TypingConfig(
            charDelayMs = 1L,
            jitterMs = 9999L,
            startDelaySec = -5,
            repeatCount = 0,
            repeatIntervalMs = -100L,
            sendButtonKeywords = "   "
        ).sanitized()

        assertEquals(TypingConfig.MIN_CHAR_DELAY_MS, cfg.charDelayMs)
        assertEquals(TypingConfig.MAX_JITTER_MS, cfg.jitterMs)
        assertEquals(0, cfg.startDelaySec)
        assertEquals(1, cfg.repeatCount)
        assertEquals(0L, cfg.repeatIntervalMs)
        assertEquals(TypingConfig.DEFAULT_SEND_KEYWORDS, cfg.sendButtonKeywords)
    }

    @Test
    fun typingState_progressAndActiveFlags() {
        val active = TypingState(status = TypingStatus.TYPING, currentStep = 3, totalSteps = 6)
        assertTrue(active.isActive)
        assertEquals(50, active.progressPercent)

        val done = TypingState(status = TypingStatus.COMPLETED, currentStep = 0, totalSteps = 0)
        assertFalse(done.isActive)
        assertEquals(100, done.progressPercent)
    }
}
