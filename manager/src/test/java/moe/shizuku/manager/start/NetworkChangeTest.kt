package moe.shizuku.manager.start

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkChangeTest {

    @Test
    fun `a wireless start switches USB debugging on unless somebody wants it off`() {
        assertTrue(NetworkChange.wantsUsbDebugging(keep = true, offAfterStart = false, hiddenFromApps = false))
        assertFalse(NetworkChange.wantsUsbDebugging(keep = false, offAfterStart = false, hiddenFromApps = false))
        assertFalse(NetworkChange.wantsUsbDebugging(keep = true, offAfterStart = true, hiddenFromApps = false))
        assertFalse(NetworkChange.wantsUsbDebugging(keep = true, offAfterStart = false, hiddenFromApps = true))
    }
}
