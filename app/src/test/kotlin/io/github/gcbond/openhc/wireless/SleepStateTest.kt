package io.github.gcbond.openhc.wireless

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 车机「休眠」不是关机：熄火后系统还在跑。所以灭屏或外部供电断掉任一命中就要停播，
 * 锁车以后手机上不该再弹出「要连 HiCar」。
 */
class SleepStateTest {
    @Test
    fun screenOffIsAsleepEvenWhileStillPowered() {
        assertTrue(SleepState(screenOn = false, powered = true).asleep, "熄火后屏幕先灭，这时就该停播")
    }

    @Test
    fun powerCutIsAsleepEvenIfScreenLooksOn() {
        assertTrue(SleepState(screenOn = true, powered = false).asleep, "车上断电（ACC 掉电）也是休眠")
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
