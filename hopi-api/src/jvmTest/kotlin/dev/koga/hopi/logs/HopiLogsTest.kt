package dev.koga.hopi.logs

import dev.koga.hopi.api.HopiRuntimes
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HopiLogsTest {
    @BeforeTest
    @AfterTest
    fun reset() = HopiRuntimes.resetForTests()

    @Test
    fun withoutARuntimeNothingHappensAndWithOneTheLineReachesIt() {
        HopiLogs.log(HopiLogLevel.INFO, "App", "dropped")
        assertFalse(HopiLogs.isActive)
        val lines = mutableListOf<String>()
        HopiRuntimes.registerLogs(object : HopiLogsRuntime {
            override fun log(level: HopiLogLevel, tag: String, message: String, throwable: Throwable?) {
                lines += "$level $tag $message ${throwable?.message}"
            }
        })
        assertTrue(HopiLogs.isActive)
        HopiLogs.log(HopiLogLevel.ERROR, "App", "failed", IllegalStateException("why"))
        assertEquals(listOf("ERROR App failed why"), lines)
    }
}
