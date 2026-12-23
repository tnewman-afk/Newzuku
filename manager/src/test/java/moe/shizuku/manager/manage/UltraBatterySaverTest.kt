package moe.shizuku.manager.manage

import moe.shizuku.manager.manage.UltraBatterySaver.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class UltraBatterySaverTest {

    private fun decide(level: Int, charging: Boolean = false, spent: Boolean = false) =
        UltraBatterySaver.decide(level, charging, spent)

    @Test
    fun `nothing happens until HyperOS offers the button, and the saver comes on at four`() {
        assertEquals(Step.RESET, decide(100))
        assertEquals(Step.RESET, decide(6))
        assertEquals(Step.PREPARE, decide(5))
        assertEquals(Step.ENTER, decide(4))
    }

    @Test
    fun `a level that was skipped does not skip the saver`() {
        assertEquals(Step.ENTER, decide(3))
        assertEquals(Step.ENTER, decide(0))
    }

    @Test
    fun `leaving the saver at three percent is respected`() {
        assertEquals(Step.WAIT, decide(3, spent = true))
        assertEquals(Step.WAIT, decide(5, spent = true))
    }

    @Test
    fun `charging makes the next run down count again`() {
        assertEquals(Step.RESET, decide(3, charging = true))
        assertEquals(Step.RESET, decide(3, charging = true, spent = true))
        assertEquals(Step.RESET, decide(6, spent = true))
    }

    @Test
    fun `a reading without a level is ignored`() {
        assertEquals(Step.WAIT, decide(-1))
    }
}
