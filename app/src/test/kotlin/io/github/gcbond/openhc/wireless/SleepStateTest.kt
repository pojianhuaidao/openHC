package io.github.gcbond.openhc.wireless

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 车机「休眠」不是关机：熄火后系统还在跑。判据只看屏幕——
 * 车机是整车供电、没有电池，`isCharging` 常年报 false，拿它判定会让应用开机就自认熄火、把广播停掉。
 */
class SleepStateTest {
    @Test
    fun screenOffIsAsleep() {
        assertTrue(SleepState(screenOn = false, powered = true).asleep, "熄火后屏幕先灭，这时就该停播")
    }

    @Test
    fun screenOnStaysAwakeEvenWithoutCharging() {
        assertFalse(
            SleepState(screenOn = true, powered = false).asleep,
            "车机没有电池，供电位常年是 false；亮着屏就是还在用，不能自认熄火",
        )
    }

    @Test
    fun bothSignalsDownIsAsleep() {
        assertTrue(SleepState(screenOn = false, powered = false).asleep)
    }

    @Test
    fun screenOnAndPoweredStaysAwake() {
        assertFalse(SleepState(screenOn = true, powered = true).asleep, "开着屏、供着电就该正常邀请手机")
    }

    @Test
    fun unknownPowerFallsBackToScreenState() {
        assertFalse(SleepState(screenOn = true, powered = null).asleep, "读不到供电状态时，亮屏就当没睡")
        assertTrue(SleepState(screenOn = false, powered = null).asleep)
    }
}
