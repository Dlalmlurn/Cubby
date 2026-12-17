package cn.cubby.student

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTest {
    @Test
    fun routesAreDistinctAndStartAtEntry() {
        assertEquals(13, pages.size)
        assertEquals(pages.size, pages.distinctBy { it.route }.size)
        assertEquals("login", pages.first().route)
    }
}
