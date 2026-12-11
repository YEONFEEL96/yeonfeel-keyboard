package dev.badalab.yeonfeel.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class KoreanLayoutTypeTest {

    @Test
    fun `3x4 자판은 천지인과 나랏글 계열이다`() {
        assertEquals(
            setOf(KoreanLayoutType.CHUNJIIN, KoreanLayoutType.NARATGUL, KoreanLayoutType.NARATGUL_CENTER),
            KoreanLayoutType.entries.filter { it.is3x4 }.toSet(),
        )
    }
}
