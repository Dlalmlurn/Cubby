package cn.cubby.kiosk

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTest {
    @Test
    fun routesAreDistinctAndStartAtEntry() {
        assertEquals(4, pages.size)
        assertEquals(pages.size, pages.distinctBy { it.route }.size)
        assertEquals("pickup", pages.first().route)
    }
}
