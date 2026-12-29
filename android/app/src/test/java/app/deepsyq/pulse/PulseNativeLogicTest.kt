package app.deepsyq.pulse

import app.deepsyq.pulse.offline.CacheStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseNativeLogicTest {

    @Test
    fun cacheStatsCalculatesMegabytesAccurately() {
        val stats = CacheStats(
            count = 5,
            usedBytes = 25L * 1024L * 1024L,
            maxBytes = 500L * 1024L * 1024L
        )
        assertEquals(5, stats.count)
        assertEquals(25.0, stats.usedMB, 0.01)
        assertEquals(500, stats.maxMB)
    }

    @Test
    fun nativeConstantsUseHttpsPulseOrigin() {
        assertTrue(BuildConfig.PULSE_ORIGIN.startsWith("https://pulse.deepsyq.app"))
    }
}
