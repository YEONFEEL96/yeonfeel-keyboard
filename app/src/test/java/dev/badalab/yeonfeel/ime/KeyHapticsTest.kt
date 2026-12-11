package dev.badalab.yeonfeel.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyHapticsTest {

    @Test
    fun `API 26~28 진폭은 세기 단계를 따른다`() {
        assertEquals(listOf(40, 80, 120, 160, 200), (1..5).map(KeyHaptics::oneShotAmplitude))
    }

    @Test
    fun `프리미티브 세기는 세기 단계를 따른다`() {
        assertEquals(listOf(0.2f, 0.4f, 0.6f, 0.8f, 1.0f), (1..5).map(KeyHaptics::primitiveScale))
    }

    @Test
    fun `범위 밖 단계는 끝값으로 맞춘다`() {
        assertEquals(40, KeyHaptics.oneShotAmplitude(0))
        assertEquals(200, KeyHaptics.oneShotAmplitude(9))
        assertEquals(0.2f, KeyHaptics.primitiveScale(-1), 0f)
        assertEquals(1.0f, KeyHaptics.primitiveScale(6), 0f)
    }
}
