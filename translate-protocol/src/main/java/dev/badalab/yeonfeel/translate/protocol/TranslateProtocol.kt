package dev.badalab.yeonfeel.translate.protocol

/**
 * 키보드 ↔ ML Kit 애드온 번역 IPC 프로토콜 (Messenger + Bundle).
 *
 * - 키보드는 명시적 인텐트([ADDON_PACKAGE]/[SERVICE_CLASS])로 애드온의 서비스에 바인드한다.
 *   서비스는 서명 권한 `dev.badalab.yeonfeel.permission.TRANSLATE`로 보호돼 같은 키로 서명한 앱(키보드)만
 *   바인드할 수 있다. 두 앱 매니페스트에 protectionLevel="signature"로 선언한다.
 * - 요청: `what` = [MSG_TRANSLATE], `arg1` = 요청 번호, `replyTo` = 키보드의 응답 Messenger,
 *   `data` = [TranslateRequest.encode]로 채운 Bundle.
 * - 응답: `what` = [MSG_RESULT], `arg1` = 같은 요청 번호, `data` = [TranslateResponse.encode].
 * - 상태 조회: `what` = [MSG_CHECK], `data` = [AvailabilityRequest.encode]. 원문은 담지 않고, 애드온은
 *   모델을 받지 않고 지금 상태만 [MSG_AVAILABILITY]와 [AvailabilityResponse.encode]로 답한다.
 *   조회를 모르는 옛 애드온은 [MSG_RESULT]와 [PROTOCOL_MISMATCH]로 답하므로, 키보드는 이를
 *   [AvailabilityCode.UNKNOWN]으로 읽는다.
 * - 깨우기: 꺼진 애드온으로의 바인드를 거절하는 휴대폰이 있다. 그때 키보드는 [WAKE_RECEIVER_CLASS]에 데이터 없는
 *   명시적 브로드캐스트를 보내 애드온 프로세스를 띄운 뒤 다시 바인드한다. 리시버도 같은 서명 권한으로 보호한다.
 *
 * 필드를 더하는 호환 변경은 버전을 올리지 않는다(모르는 키는 무시한다). 기존 필드의 뜻이 바뀌는
 * 호환되지 않는 변경만 [PROTOCOL_VERSION]을 올리고, 받는 쪽은 [isSupportedVersion]으로 거른다.
 */
object TranslateProtocol {
    /** 현재 프로토콜 버전. 호환되지 않는 변경일 때만 올린다. */
    const val PROTOCOL_VERSION = 1

    /** 이 빌드가 받아들이는 가장 낮은 버전. */
    const val MIN_SUPPORTED_VERSION = 1

    const val ADDON_PACKAGE = "dev.badalab.yeonfeel.translate.mlkit"
    const val SERVICE_CLASS = "dev.badalab.yeonfeel.translate.mlkit.TranslateService"
    const val WAKE_RECEIVER_CLASS = "dev.badalab.yeonfeel.translate.mlkit.WakeReceiver"

    /**
     * 요청 하나의 제한 시간. 키보드는 이 시간 안에 답이 없으면 요청을 끝내고, 애드온도 이 시간이 지나면
     * 자리를 비우고 "timeout"으로 답한다.
     */
    const val REQUEST_TIMEOUT_MS = 30_000L

    const val MSG_TRANSLATE = 1
    const val MSG_RESULT = 2
    const val MSG_CHECK = 3
    const val MSG_AVAILABILITY = 4

    /**
     * 원문 최대 길이(UTF-16 단위). 키보드 입력으로는 넉넉하고, Binder 트랜잭션 한도(1MB)보다
     * 훨씬 작다. 넘으면 잘라 보내지 않고 [FailureCode.TEXT_TOO_LONG]으로 거절한다.
     */
    const val MAX_TEXT_LENGTH = 5_000

    /** 실패 상세 메시지 최대 길이. 원문·번역문은 절대 담지 않는다 (라이브러리 오류 메시지만). */
    const val MAX_DETAIL_LENGTH = 200

    /** 언어 코드 최대 길이 (BCP-47 기본 태그면 충분하다). */
    const val MAX_LANGUAGE_LENGTH = 35

    internal const val KEY_VERSION = "v"
    internal const val KEY_TEXT = "text"
    internal const val KEY_SOURCE = "source"
    internal const val KEY_TARGET = "target"
    internal const val KEY_ALLOW_METERED = "allowMetered"
    internal const val KEY_STATUS = "status"
    internal const val KEY_DETAIL = "detail"

    /** 응답 [KEY_STATUS]의 성공 값. 실패는 [FailureCode.code]. */
    internal const val STATUS_OK = 0

    fun isSupportedVersion(version: Int): Boolean = version in MIN_SUPPORTED_VERSION..PROTOCOL_VERSION

    private val LANGUAGE_PATTERN = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*")

    /** BCP-47 형태의 언어 코드인지 (예: "ko", "zh", "zh-Hant"). */
    fun isValidLanguageCode(code: String?): Boolean =
        code != null && code.length <= MAX_LANGUAGE_LENGTH && LANGUAGE_PATTERN.matches(code)

    internal fun clipDetail(detail: String?): String? = detail?.take(MAX_DETAIL_LENGTH)
}

/**
 * 실패 코드. 이름과 순서가 키보드의 `TranslationResult.Reason`과 1:1로 대응한다
 * (키보드 단위 테스트가 확인한다). [code]는 전송값이라 한번 정하면 바꾸지 않는다.
 */
enum class FailureCode(val code: Int) {
    ENGINE_UNAVAILABLE(1),
    LANGUAGE_UNSUPPORTED(2),
    NEEDS_DOWNLOAD(3),
    NEEDS_WIFI(4),
    DOWNLOADING(5),
    BLOCKED_IN_BACKGROUND(6),
    ADDON_NOT_INSTALLED(7),

    /** 애드온은 설치돼 있지만 꺼져 있고 깨우지 못했다. 키보드가 정하는 값이라 애드온은 보내지 않는다. */
    ADDON_NOT_RUNNING(12),
    BUSY(8),
    TEXT_TOO_LONG(9),
    CANCELLED(10),
    ERROR(11),
    ;

    companion object {
        fun fromCode(code: Int): FailureCode? = entries.firstOrNull { it.code == code }
    }
}

/** Bundle 같은 키-값 저장소 읽기. 없거나 타입이 다르면 null. */
interface FieldReader {
    fun string(key: String): String?
    fun int(key: String): Int?
    fun boolean(key: String): Boolean?
}

/** Bundle 같은 키-값 저장소 쓰기. */
interface FieldWriter {
    fun putString(key: String, value: String)
    fun putInt(key: String, value: Int)
    fun putBoolean(key: String, value: Boolean)
}

/** 번역 요청. [source]·[target]은 BCP-47 언어 코드. */
data class TranslateRequest(
    val text: String,
    val source: String,
    val target: String,
    val allowMeteredDownload: Boolean,
) {
    fun encode(out: FieldWriter) {
        out.putInt(TranslateProtocol.KEY_VERSION, TranslateProtocol.PROTOCOL_VERSION)
        out.putString(TranslateProtocol.KEY_TEXT, text)
        out.putString(TranslateProtocol.KEY_SOURCE, source)
        out.putString(TranslateProtocol.KEY_TARGET, target)
        out.putBoolean(TranslateProtocol.KEY_ALLOW_METERED, allowMeteredDownload)
    }

    /** 디코드 결과: 올바른 요청이거나, 그대로 돌려보낼 실패 응답. */
    sealed interface Decoded {
        data class Valid(val request: TranslateRequest) : Decoded
        data class Invalid(val response: TranslateResponse.Failure) : Decoded
    }

    companion object {
        fun decode(fields: FieldReader): Decoded {
            val version = fields.int(TranslateProtocol.KEY_VERSION)
            if (version == null || !TranslateProtocol.isSupportedVersion(version)) {
                return invalid(FailureCode.ENGINE_UNAVAILABLE, PROTOCOL_MISMATCH)
            }
            val text = fields.string(TranslateProtocol.KEY_TEXT)
            val source = fields.string(TranslateProtocol.KEY_SOURCE)
            val target = fields.string(TranslateProtocol.KEY_TARGET)
            val allowMetered = fields.boolean(TranslateProtocol.KEY_ALLOW_METERED)
            if (text == null || allowMetered == null) return invalid(FailureCode.ERROR, MALFORMED)
            if (source == null || target == null ||
                !TranslateProtocol.isValidLanguageCode(source) || !TranslateProtocol.isValidLanguageCode(target)
            ) {
                return invalid(FailureCode.LANGUAGE_UNSUPPORTED, null)
            }
            if (text.length > TranslateProtocol.MAX_TEXT_LENGTH) return invalid(FailureCode.TEXT_TOO_LONG, null)
            return Decoded.Valid(TranslateRequest(text, source, target, allowMetered))
        }

        private fun invalid(code: FailureCode, detail: String?) =
            Decoded.Invalid(TranslateResponse.Failure(code, detail))
    }

    /** 원문이 로그·예외 메시지에 새지 않도록 문자열 표현에서 뺀다. */
    override fun toString(): String =
        "TranslateRequest(length=${text.length}, source=$source, target=$target, " +
            "allowMeteredDownload=$allowMeteredDownload)"
}

/** 번역 응답. */
sealed interface TranslateResponse {
    fun encode(out: FieldWriter)

    data class Success(val text: String) : TranslateResponse {
        override fun encode(out: FieldWriter) {
            out.putInt(TranslateProtocol.KEY_VERSION, TranslateProtocol.PROTOCOL_VERSION)
            out.putInt(TranslateProtocol.KEY_STATUS, TranslateProtocol.STATUS_OK)
            out.putString(TranslateProtocol.KEY_TEXT, text)
        }

        /** 번역문이 로그에 새지 않도록 문자열 표현에서 뺀다. */
        override fun toString(): String = "Success(length=${text.length})"
    }

    data class Failure(val code: FailureCode, val detail: String? = null) : TranslateResponse {
        override fun encode(out: FieldWriter) {
            out.putInt(TranslateProtocol.KEY_VERSION, TranslateProtocol.PROTOCOL_VERSION)
            out.putInt(TranslateProtocol.KEY_STATUS, code.code)
            TranslateProtocol.clipDetail(detail)?.let { out.putString(TranslateProtocol.KEY_DETAIL, it) }
        }
    }

    companion object {
        /**
         * 응답을 읽는다. 버전이 맞지 않으면 [FailureCode.ENGINE_UNAVAILABLE], 형식이 깨졌으면
         * [FailureCode.ERROR]. 모르는 실패 코드(더 새 애드온)도 [FailureCode.ERROR]로 읽는다.
         */
        fun decode(fields: FieldReader): TranslateResponse {
            val version = fields.int(TranslateProtocol.KEY_VERSION)
            if (version == null || !TranslateProtocol.isSupportedVersion(version)) {
                return Failure(FailureCode.ENGINE_UNAVAILABLE, PROTOCOL_MISMATCH)
            }
            val status = fields.int(TranslateProtocol.KEY_STATUS) ?: return Failure(FailureCode.ERROR, MALFORMED)
            if (status == TranslateProtocol.STATUS_OK) {
                val text = fields.string(TranslateProtocol.KEY_TEXT) ?: return Failure(FailureCode.ERROR, MALFORMED)
                return Success(text)
            }
            val detail = TranslateProtocol.clipDetail(fields.string(TranslateProtocol.KEY_DETAIL))
            val code = FailureCode.fromCode(status) ?: return Failure(FailureCode.ERROR, detail ?: "unknown status $status")
            return Failure(code, detail)
        }
    }
}

/**
 * 언어 쌍의 지금 상태. 이름과 순서가 키보드의 `Availability`와 1:1로 대응한다 (키보드 단위 테스트가
 * 확인한다). [code]는 전송값이라 한번 정하면 바꾸지 않는다.
 */
enum class AvailabilityCode(val code: Int) {
    READY(1),
    NEEDS_DOWNLOAD(2),
    DOWNLOADING(3),
    LANGUAGE_UNSUPPORTED(4),
    UNAVAILABLE(5),
    UNKNOWN(6),
    ;

    companion object {
        fun fromCode(code: Int): AvailabilityCode? = entries.firstOrNull { it.code == code }
    }
}

/** 상태 조회 요청. [source]·[target]은 BCP-47 언어 코드. 원문은 담지 않는다. */
data class AvailabilityRequest(
    val source: String,
    val target: String,
) {
    fun encode(out: FieldWriter) {
        out.putInt(TranslateProtocol.KEY_VERSION, TranslateProtocol.PROTOCOL_VERSION)
        out.putString(TranslateProtocol.KEY_SOURCE, source)
        out.putString(TranslateProtocol.KEY_TARGET, target)
    }

    /** 디코드 결과: 올바른 요청이거나, 그대로 돌려보낼 응답. */
    sealed interface Decoded {
        data class Valid(val request: AvailabilityRequest) : Decoded
        data class Invalid(val response: AvailabilityResponse) : Decoded
    }

    companion object {
        fun decode(fields: FieldReader): Decoded {
            val version = fields.int(TranslateProtocol.KEY_VERSION)
            if (version == null || !TranslateProtocol.isSupportedVersion(version)) {
                return Decoded.Invalid(AvailabilityResponse(AvailabilityCode.UNKNOWN))
            }
            val source = fields.string(TranslateProtocol.KEY_SOURCE)
            val target = fields.string(TranslateProtocol.KEY_TARGET)
            if (!TranslateProtocol.isValidLanguageCode(source) || !TranslateProtocol.isValidLanguageCode(target)) {
                return Decoded.Invalid(AvailabilityResponse(AvailabilityCode.LANGUAGE_UNSUPPORTED))
            }
            return Decoded.Valid(AvailabilityRequest(source!!, target!!))
        }
    }
}

/** 상태 조회 응답. */
data class AvailabilityResponse(val code: AvailabilityCode) {
    fun encode(out: FieldWriter) {
        out.putInt(TranslateProtocol.KEY_VERSION, TranslateProtocol.PROTOCOL_VERSION)
        out.putInt(TranslateProtocol.KEY_STATUS, code.code)
    }

    companion object {
        /** 버전이 맞지 않거나, 형식이 깨졌거나, 모르는 값(더 새 애드온)이면 [AvailabilityCode.UNKNOWN]. */
        fun decode(fields: FieldReader): AvailabilityResponse {
            val version = fields.int(TranslateProtocol.KEY_VERSION)
            val status = fields.int(TranslateProtocol.KEY_STATUS)
            if (version == null || !TranslateProtocol.isSupportedVersion(version) || status == null) {
                return AvailabilityResponse(AvailabilityCode.UNKNOWN)
            }
            return AvailabilityResponse(AvailabilityCode.fromCode(status) ?: AvailabilityCode.UNKNOWN)
        }
    }
}

/** 프로토콜 버전이 맞지 않을 때의 상세 메시지 — 키보드나 애드온을 업데이트해야 한다. */
const val PROTOCOL_MISMATCH = "protocol version mismatch"

/** 요청·응답 형식이 깨졌을 때의 상세 메시지. */
const val MALFORMED = "malformed message"
