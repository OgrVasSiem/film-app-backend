package database.importer

import kotlin.test.Test
import kotlin.test.assertFailsWith

class PosterHostTest {
    @Test
    fun rejectsNonPublicAddresses() {
        for (host in listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.1.1", "0.0.0.0", "::1", "fd00::1")) {
            assertFailsWith<IllegalArgumentException>("allowed $host") { requirePublicHost(host) }
        }
    }

    @Test
    fun acceptsPublicLiteralAddress() {
        requirePublicHost("8.8.8.8")
    }
}
