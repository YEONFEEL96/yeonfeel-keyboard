package dev.badalab.yeonfeel.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyGeometryTest {

    @Test
    fun `가로 높이 상한은 화면 높이의 40%다`() {
        assertEquals(160, KeyGeometry.landscapeMaxHeightDp(400))
        // 정수 나눗셈으로 내림한다.
        assertEquals(144, KeyGeometry.landscapeMaxHeightDp(361))
    }

    @Test
    fun `가로 높이 상한은 120dp 아래로 내려가지 않는다`() {
        assertEquals(120, KeyGeometry.landscapeMaxHeightDp(200))
        assertEquals(120, KeyGeometry.landscapeMaxHeightDp(300))
        assertEquals(120, KeyGeometry.landscapeMaxHeightDp(0))
    }

    @Test
    fun `좌우 여백 상한은 화면 폭의 4분의 1이다`() {
        assertEquals(90, KeyGeometry.maxSideMarginDp(360))
        assertEquals(102, KeyGeometry.maxSideMarginDp(411))
    }

    @Test
    fun `한 손 모드 빈 영역은 화면 폭의 4분의 1이다`() {
        assertEquals(90, KeyGeometry.oneHandStripDp(360))
        assertEquals(102, KeyGeometry.oneHandStripDp(411))
    }

    @Test
    fun `분할 가장자리 여백은 전체 폭의 3%다`() {
        assertEquals(0.03f, KeyGeometry.SPLIT_SIDE_MARGIN_RATIO, 0f)
        assertEquals(30f, KeyGeometry.splitSideMargin(1000f), 1e-4f)
        assertEquals(0f, KeyGeometry.splitSideMargin(0f), 0f)
    }
}
