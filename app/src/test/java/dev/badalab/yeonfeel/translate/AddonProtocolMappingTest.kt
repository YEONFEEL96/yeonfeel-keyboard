package dev.badalab.yeonfeel.translate

import dev.badalab.yeonfeel.translate.protocol.AvailabilityCode
import dev.badalab.yeonfeel.translate.protocol.AvailabilityResponse
import dev.badalab.yeonfeel.translate.protocol.FailureCode
import dev.badalab.yeonfeel.translate.protocol.TranslateProtocol
import dev.badalab.yeonfeel.translate.protocol.TranslateResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class AddonProtocolMappingTest {

    @Test
    fun `실패 코드와 실패 이유는 이름이 같은 것끼리 1대1로 대응한다`() {
        // Reason에 값을 더하면 FailureCode에도 같은 이름으로 더해야 한다 (애드온이 보낼 수 있도록).
        assertEquals(
            TranslationResult.Reason.entries.map { it.name },
            FailureCode.entries.map { it.name },
        )
        FailureCode.entries.forEach { assertEquals(it.name, it.toReason().name) }
        assertEquals(FailureCode.entries.size, FailureCode.entries.map { it.toReason() }.toSet().size)
    }

    @Test
    fun `성공 응답은 번역문 그대로 옮긴다`() {
        assertEquals(TranslationResult.Success("Hello"), TranslateResponse.Success("Hello").toTranslationResult())
    }

    @Test
    fun `실패 응답은 이유와 상세 메시지를 옮긴다`() {
        assertEquals(
            TranslationResult.Failure(TranslationResult.Reason.NEEDS_WIFI, null),
            TranslateResponse.Failure(FailureCode.NEEDS_WIFI).toTranslationResult(),
        )
        assertEquals(
            TranslationResult.Failure(TranslationResult.Reason.ERROR, "download failed: x"),
            TranslateResponse.Failure(FailureCode.ERROR, "download failed: x").toTranslationResult(),
        )
    }

    @Test
    fun `상태 값은 이름이 같은 Availability로 옮겨지고 키보드에서만 쓰는 값은 애드온 꺼짐뿐이다`() {
        AvailabilityCode.entries.forEach { assertEquals(it.name, it.toAvailability().name) }
        assertEquals(
            listOf(Availability.ADDON_NOT_RUNNING),
            Availability.entries - AvailabilityCode.entries.map { it.toAvailability() }.toSet(),
        )
    }

    @Test
    fun `상태 조회의 답은 상태 값을 옮긴다`() {
        AvailabilityCode.entries.forEach { code ->
            assertEquals(code.toAvailability(), availabilityFromReply(TranslateProtocol.MSG_AVAILABILITY) { AvailabilityResponse(code) })
        }
    }

    @Test
    fun `조회를 모르는 옛 애드온의 답은 쓸 수 없음이 아니라 확인하지 못함이다`() {
        // 옛 애드온은 모르는 메시지에 MSG_RESULT와 버전 불일치로 답한다. UNAVAILABLE로 읽으면 엔진을 고를 수 없게 된다.
        val old = availabilityFromReply(TranslateProtocol.MSG_RESULT) { error("상태 응답으로 읽으면 안 된다") }
        assertEquals(Availability.UNKNOWN, old)
    }

    @Test
    fun `조회가 실패로 끝나면 확인하지 못함이다`() {
        listOf(
            TranslationResult.Reason.ADDON_NOT_INSTALLED,
            TranslationResult.Reason.ERROR,
            TranslationResult.Reason.BUSY,
        ).forEach { assertEquals(it.name, Availability.UNKNOWN, Availability.fromFailure(it)) }
    }

    @Test
    fun `깨우지 못한 애드온은 확인하지 못함이 아니라 애드온 꺼짐이다`() {
        assertEquals(Availability.ADDON_NOT_RUNNING, Availability.fromFailure(TranslationResult.Reason.ADDON_NOT_RUNNING))
    }
}
