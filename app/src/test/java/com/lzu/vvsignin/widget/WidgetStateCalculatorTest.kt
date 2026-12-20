package com.lzu.vvsignin.widget

import com.lzu.vvsignin.data.storage.SignLogStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetStateCalculatorTest {

    @Test
    fun pendingStateAllowsDirectSignInOnBoth1x1And2x1() {
        val state = WidgetStateCalculator.compute(
            isLoggedIn = true,
            lastSuccessDate = "2026-12-19",
            lastSuccessTime = "21:05",
            todayDate = "2026-12-20",
            scheduleTime = "21:05",
            isRunning = false,
            latestTodayStatus = null,
        )
        assertEquals(WidgetVisualMode.PENDING, state.mode)
        assertEquals("点我签到", state.label1x1)
        assertEquals("今日未签", state.title2x1)
        assertTrue(state.click1x1TriggersSignIn)
        assertTrue(state.action2x1TriggersSignIn)
    }

    @Test
    fun signedTodaySwitches1x1ToOpenAppAndShowsTimestampOn2x1() {
        val state = WidgetStateCalculator.compute(
            isLoggedIn = true,
            lastSuccessDate = "2026-12-20",
            lastSuccessTime = "21:05",
            todayDate = "2026-12-20",
            scheduleTime = "21:05",
            isRunning = false,
            latestTodayStatus = SignLogStatus.SUCCESS,
        )
        assertEquals(WidgetVisualMode.SIGNED_TODAY, state.mode)
        assertEquals("已签到 ✓", state.label1x1)
        assertEquals("今日已签 ✓", state.title2x1)
        assertEquals("已签 21:05", state.subtitle2x1)
        assertFalse("Signed 1x1 widget opens app instead of re-triggering", state.click1x1TriggersSignIn)
        assertTrue(state.action2x1TriggersSignIn)
    }

    @Test
    fun runningAndNeedAttentionStatesBlockRedundantClicks() {
        val running = WidgetStateCalculator.compute(
            isLoggedIn = true,
            lastSuccessDate = "",
            lastSuccessTime = "",
            todayDate = "2026-12-20",
            scheduleTime = "21:05",
            isRunning = true,
            latestTodayStatus = null,
        )
        assertEquals(WidgetVisualMode.RUNNING, running.mode)
        assertFalse(running.click1x1TriggersSignIn)
        assertFalse(running.action2x1TriggersSignIn)

        val needCas = WidgetStateCalculator.compute(
            isLoggedIn = true,
            lastSuccessDate = "",
            lastSuccessTime = "",
            todayDate = "2026-12-20",
            scheduleTime = "21:05",
            isRunning = false,
            latestTodayStatus = SignLogStatus.NEED_CAS_RELOGIN,
        )
        assertEquals(WidgetVisualMode.NEED_ATTENTION, needCas.mode)
        assertEquals("需处理", needCas.label1x1)
        assertFalse(needCas.click1x1TriggersSignIn)
        assertFalse(needCas.action2x1TriggersSignIn)
    }
}
