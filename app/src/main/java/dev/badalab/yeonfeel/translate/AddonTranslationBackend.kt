package dev.badalab.yeonfeel.translate

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import dev.badalab.yeonfeel.translate.protocol.AvailabilityCode
import dev.badalab.yeonfeel.translate.protocol.AvailabilityRequest
import dev.badalab.yeonfeel.translate.protocol.AvailabilityResponse
import dev.badalab.yeonfeel.translate.protocol.BundleFields
import dev.badalab.yeonfeel.translate.protocol.FailureCode
import dev.badalab.yeonfeel.translate.protocol.FieldWriter
import dev.badalab.yeonfeel.translate.protocol.MALFORMED
import dev.badalab.yeonfeel.translate.protocol.TranslateProtocol
import dev.badalab.yeonfeel.translate.protocol.TranslateRequest
import dev.badalab.yeonfeel.translate.protocol.TranslateResponse

/**
 * ML Kit 애드온 앱에 번역을 맡긴다. 키보드는 INTERNET 권한이 없고, 네트워크(언어 모델 다운로드)와
 * ML Kit 네이티브 엔진은 같은 키로 서명한 애드온([TranslateProtocol.ADDON_PACKAGE])이 가진다.
 * 애드온 서비스는 서명 권한으로 보호돼, 입력 문장은 우리가 서명한 애드온에만 건너간다.
 *
 * - 첫 요청 때 명시적 인텐트로 바인드하고 [close]에서 푼다. 연결되기 전 요청은 모아 두었다가 보낸다.
 * - 애드온이 없거나 키보드와 다른 인증서로 서명됐으면 [TranslationResult.Reason.ADDON_NOT_INSTALLED].
 *   서명은 바인드 전과 연결 직후에 확인하고, 확인되지 않은 앱에는 입력 문장을 보내지 않는다.
 * - 설치된 애드온이 바인드를 거절하면(꺼진 애드온을 막는 휴대폰) [AddonWaker]로 깨워 다시 바인드한다.
 *   그래도 안 되면 [TranslationResult.Reason.ADDON_NOT_RUNNING]. 이 실패는 다음 요청에서 다시 시도한다.
 * - 애드온 프로세스가 죽으면 답을 기다리던 요청은 한 번씩 [TranslationResult.Reason.ERROR]로 끝난다.
 *   시스템이 다시 연결해 주면 이후 요청은 그대로 이어진다.
 * - 응답이 오지 않는 경우는 [TimeoutBackend]가 끝낸다.
 * - 상태 조회([checkAvailability])도 같은 연결, 같은 요청 번호, 같은 대기열을 쓴다. 조회는 원문을 담지 않고,
 *   조회를 모르는 옛 애드온의 답이나 실패는 [Availability.UNKNOWN]이 된다.
 *
 * 메인 스레드에서만 쓰므로 동기화가 필요 없다 (ServiceConnection 콜백과 응답 Handler도 메인 스레드).
 */
internal class AddonTranslationBackend(
    context: Context,
    private val allowMeteredDownload: Boolean,
) : TranslationBackend {

    /** 애드온에 보낼 요청 하나. 답이나 실패로 정확히 한 번 끝난다. */
    private sealed class Outgoing(val id: Int) {
        val queuedAt: Long = SystemClock.uptimeMillis()
        abstract val what: Int
        abstract fun encode(out: FieldWriter)

        /** 애드온의 답([TranslateProtocol.MSG_RESULT] 또는 [TranslateProtocol.MSG_AVAILABILITY]). */
        abstract fun answer(message: Message)

        /** 답을 받지 못하고 끝낸다. */
        abstract fun fail(result: TranslationResult.Failure)
    }

    private class TranslateCall(
        id: Int,
        val request: TranslateRequest,
        val callback: (TranslationResult) -> Unit,
    ) : Outgoing(id) {
        override val what = TranslateProtocol.MSG_TRANSLATE
        override fun encode(out: FieldWriter) = request.encode(out)
        override fun answer(message: Message) = callback(
            if (message.what == TranslateProtocol.MSG_RESULT) {
                TranslateResponse.decode(BundleFields(message.data)).toTranslationResult()
            } else {
                TranslationResult.Failure(TranslationResult.Reason.ERROR, MALFORMED)
            },
        )
        override fun fail(result: TranslationResult.Failure) = callback(result)
    }

    private class CheckCall(
        id: Int,
        val request: AvailabilityRequest,
        val callback: (Availability) -> Unit,
    ) : Outgoing(id) {
        override val what = TranslateProtocol.MSG_CHECK
        override fun encode(out: FieldWriter) = request.encode(out)
        override fun answer(message: Message) = callback(availabilityFromReply(message.what) {
            AvailabilityResponse.decode(BundleFields(message.data))
        })
        override fun fail(result: TranslationResult.Failure) = callback(Availability.fromFailure(result.reason))
    }

    private val appContext = context.applicationContext
    private val replies = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            onReply(message)
            true
        },
    )
    private var connection: Connection? = null
    private var service: Messenger? = null
    private val handler = Handler(Looper.getMainLooper())

    /** 깨웠는데도 바인드되지 않으면 연결을 기다리던 요청을 끝낸다. 바인드되면 연결 콜백이 요청을 보낸다. */
    private val waker = AddonWaker(HandlerTimeoutClock(handler), ::sendWake, ::bind) { bound ->
        if (!bound) failPending(TranslationResult.Failure(TranslationResult.Reason.ADDON_NOT_RUNNING), andWaiting = true)
    }

    /** 애드온에 보내고 답을 기다리는 요청. */
    private val pending = LinkedHashMap<Int, Outgoing>()

    /** 연결되기를 기다리는 요청. */
    private val waiting = mutableListOf<Outgoing>()
    private var lastId = 0
    private var closed = false

    override fun translate(
        text: String,
        source: TranslationLanguage,
        target: TranslationLanguage,
        callback: (TranslationResult) -> Unit,
    ) {
        if (closed) return
        if (source == target) return callback(TranslationResult.Success(text))
        // 잘라 보내지 않는다 — 끝부분이 말없이 사라지므로. 애드온도 같은 한도로 거절한다.
        if (text.length > TranslateProtocol.MAX_TEXT_LENGTH) {
            return callback(TranslationResult.Failure(TranslationResult.Reason.TEXT_TOO_LONG))
        }
        enqueue(TranslateCall(nextId(), TranslateRequest(text, source.code, target.code, allowMeteredDownload), callback))
    }

    /** 애드온에 언어 쌍의 상태를 묻는다. 애드온은 모델을 받지 않고 지금 상태만 답한다. */
    override fun checkAvailability(
        source: TranslationLanguage,
        target: TranslationLanguage,
        callback: (Availability) -> Unit,
    ) {
        if (closed) return
        if (source == target) return callback(Availability.READY)
        enqueue(CheckCall(nextId(), AvailabilityRequest(source.code, target.code), callback))
    }

    private fun nextId(): Int {
        lastId = if (lastId == Int.MAX_VALUE) 1 else lastId + 1
        return lastId
    }

    private fun enqueue(outgoing: Outgoing) {
        service?.let { return send(it, outgoing) }
        if (connection == null && !waker.active) {
            // 같은 패키지 이름의 다른 앱(다른 키로 서명)에 입력 문장을 보내지 않도록 바인드 전에 서명을 확인한다.
            // 서명 권한은 애드온 서비스를 다른 앱으로부터 지킬 뿐, 애드온이 진짜인지는 보장하지 않는다.
            val trust = addonTrust(appContext)
            if (trust != AddonTrust.TRUSTED) {
                return outgoing.fail(TranslationResult.Failure(TranslationResult.Reason.ADDON_NOT_INSTALLED, trust.detail))
            }
            if (!bind() && !waker.start()) {
                return outgoing.fail(TranslationResult.Failure(TranslationResult.Reason.ADDON_NOT_RUNNING))
            }
        }
        // 애드온이 연결되지 않은 채 오래가도 원문을 붙든 요청이 쌓이지 않게 한다 — 가장 오래된 요청부터
        // 끝낸다 (TimeoutBackend가 이미 답했다면 이 콜백은 무시된다).
        while (waiting.size >= MAX_WAITING) {
            fail(waiting.removeAt(0), TranslationResult.Failure(TranslationResult.Reason.BUSY))
            if (closed) return
        }
        waiting += outgoing
    }

    /**
     * 애드온 프로세스를 띄우는 신호를 보낸다. 데이터는 담지 않고, 서명을 확인한 애드온의 리시버에만 보낸다.
     * 한 번도 열지 않았거나 강제 중지한 애드온에도 닿도록 멈춘 패키지를 포함한다.
     */
    private fun sendWake(): Boolean = try {
        appContext.sendBroadcast(
            Intent()
                .setComponent(ComponentName(TranslateProtocol.ADDON_PACKAGE, TranslateProtocol.WAKE_RECEIVER_CLASS))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
        )
        true
    } catch (_: RuntimeException) {
        false
    }

    /**
     * 애드온 서비스에 바인드한다. 패키지가 없거나 휴대폰이 꺼진 애드온을 막으면(바인드 false),
     * 권한이 없으면(SecurityException) false.
     */
    private fun bind(): Boolean {
        val intent = Intent().setComponent(ComponentName(TranslateProtocol.ADDON_PACKAGE, TranslateProtocol.SERVICE_CLASS))
        val created = Connection()
        val bound = try {
            appContext.bindService(intent, created, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        }
        if (!bound) {
            // bindService가 false여도 연결 기록이 남을 수 있어 풀어 둔다.
            runCatching { appContext.unbindService(created) }
            return false
        }
        connection = created
        return true
    }

    private fun send(target: Messenger, outgoing: Outgoing) {
        val message = Message.obtain(null, outgoing.what, outgoing.id, 0).apply {
            data = Bundle().also { outgoing.encode(BundleFields(it)) }
            replyTo = replies
        }
        pending[outgoing.id] = outgoing
        try {
            target.send(message)
        } catch (_: RemoteException) {
            // 애드온 프로세스가 막 죽었다. 연결 끊김 콜백이 뒤따른다.
            pending.remove(outgoing.id)
            fail(outgoing, TranslationResult.Failure(TranslationResult.Reason.ERROR, "add-on unreachable"))
        }
    }

    private fun onReply(message: Message) {
        if (closed) return
        if (message.what != TranslateProtocol.MSG_RESULT && message.what != TranslateProtocol.MSG_AVAILABILITY) return
        pending.remove(message.arg1)?.answer(message)
    }

    /** [close] 뒤에는 부르지 않는다 — 앞선 콜백 안에서 닫혔을 수 있다. */
    private fun fail(outgoing: Outgoing, result: TranslationResult.Failure) {
        if (!closed) outgoing.fail(result)
    }

    /** 답을 기다리던 요청을 한 번씩 실패로 끝낸다. [andWaiting]이면 연결을 기다리던 요청도. */
    private fun failPending(result: TranslationResult.Failure, andWaiting: Boolean) {
        val calls = pending.values.toList()
        pending.clear()
        val queued = if (andWaiting) waiting.toList().also { waiting.clear() } else emptyList()
        (calls + queued).forEach { fail(it, result) }
    }

    /** 연결을 버린다. 다음 요청이 다시 바인드한다. */
    private fun dropConnection(dead: Connection) {
        runCatching { appContext.unbindService(dead) }
        connection = null
        service = null
    }

    companion object {
        /**
         * 애드온이 설치돼 있고 키보드와 같은 인증서로 서명됐는지. 패키지 이름만 보면 다른 사람이 같은 이름으로
         * 만든 앱을 애드온으로 착각한다 — 설정 화면의 '설치됨' 표시도 이 확인을 쓴다.
         */
        fun isTrustedAddonInstalled(context: Context): Boolean = addonTrust(context) == AddonTrust.TRUSTED
    }

    override fun close() {
        closed = true
        waker.cancel()
        handler.removeCallbacksAndMessages(null)
        pending.clear()
        waiting.clear()
        connection?.let { runCatching { appContext.unbindService(it) } }
        connection = null
        service = null
    }

    /** 바인드마다 새로 만든다 — 버린 연결의 늦은 콜백은 무시한다. */
    private inner class Connection : ServiceConnection {
        private val current get() = !closed && connection === this

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (!current || binder == null) return
            // 바인드와 연결 사이에 패키지가 바뀌었을 수 있다 — 원문을 보내기 전에 한 번 더 확인한다.
            val trust = addonTrust(appContext)
            if (name?.packageName != TranslateProtocol.ADDON_PACKAGE || trust != AddonTrust.TRUSTED) {
                dropConnection(this)
                failPending(
                    TranslationResult.Failure(
                        TranslationResult.Reason.ADDON_NOT_INSTALLED,
                        (if (trust == AddonTrust.TRUSTED) AddonTrust.UNTRUSTED else trust).detail,
                    ),
                    andWaiting = true,
                )
                return
            }
            val connected = Messenger(binder)
            service = connected
            val queued = waiting.toList()
            waiting.clear()
            // 제한 시간이 지난 요청은 이미 시간 초과로 끝났다 — 원문을 애드온에 보내지 않는다.
            val now = SystemClock.uptimeMillis()
            queued.forEach {
                if (closed) return
                if (now - it.queuedAt >= TranslateProtocol.REQUEST_TIMEOUT_MS) {
                    fail(it, TranslationResult.Failure(TranslationResult.Reason.ERROR, "timeout"))
                } else {
                    send(connected, it)
                }
            }
        }

        /** 애드온 프로세스가 죽었다. 바인드는 남아 있어 시스템이 다시 띄우면 onServiceConnected가 온다. */
        override fun onServiceDisconnected(name: ComponentName?) {
            if (!current) return
            service = null
            failPending(TranslationResult.Failure(TranslationResult.Reason.ERROR, "add-on disconnected"), andWaiting = false)
        }

        /** 애드온이 업데이트·삭제돼 이 바인드는 다시 이어지지 않는다. */
        override fun onBindingDied(name: ComponentName?) {
            if (!current) return
            dropConnection(this)
            failPending(TranslationResult.Failure(TranslationResult.Reason.ERROR, "add-on binding died"), andWaiting = true)
        }

        /** 서비스가 바인더를 주지 않았다 — 번역을 제공하지 않는 패키지다. */
        override fun onNullBinding(name: ComponentName?) {
            if (!current) return
            dropConnection(this)
            failPending(TranslationResult.Failure(TranslationResult.Reason.ADDON_NOT_INSTALLED), andWaiting = true)
        }
    }
}

/** 애드온 서명 확인 결과. [detail]은 실패 상세 메시지. */
internal enum class AddonTrust(val detail: String?) {
    TRUSTED(null),
    NOT_INSTALLED(null),
    UNTRUSTED("add-on signature mismatch"),
}

/**
 * 애드온 패키지가 키보드와 같은 인증서로 서명됐는지 확인한다. API 28+의 checkSignatures는 키 교체(rotation)
 * 이력도 따진다. 패키지 가시성은 매니페스트의 `<queries>`가 연다.
 */
internal fun addonTrust(context: Context): AddonTrust {
    val result = try {
        context.packageManager.checkSignatures(context.packageName, TranslateProtocol.ADDON_PACKAGE)
    } catch (_: RuntimeException) {
        return AddonTrust.UNTRUSTED
    }
    return when (result) {
        PackageManager.SIGNATURE_MATCH -> AddonTrust.TRUSTED
        PackageManager.SIGNATURE_UNKNOWN_PACKAGE -> AddonTrust.NOT_INSTALLED
        else -> AddonTrust.UNTRUSTED
    }
}

/** 연결을 기다리며 모아 둘 최대 요청 수. 입력마다 요청하므로 넘치면 가장 오래된 것부터 끝낸다. */
private const val MAX_WAITING = 8

/** 애드온 응답을 키보드 결과로. */
internal fun TranslateResponse.toTranslationResult(): TranslationResult = when (this) {
    is TranslateResponse.Success -> TranslationResult.Success(text)
    is TranslateResponse.Failure -> TranslationResult.Failure(code.toReason(), detail)
}

/**
 * 상태 조회의 답을 옮긴다. 조회를 모르는 옛 애드온은 [TranslateProtocol.MSG_RESULT]와 버전 불일치로 답한다 —
 * 엔진을 쓸 수 없다는 뜻이 아니므로 [Availability.UNKNOWN]이다 (UNAVAILABLE이면 설정 화면이 고를 수 없게 막는다).
 */
internal fun availabilityFromReply(what: Int, decode: () -> AvailabilityResponse): Availability =
    if (what == TranslateProtocol.MSG_AVAILABILITY) decode().code.toAvailability() else Availability.UNKNOWN

/** 상태 값은 [Availability]와 1:1로 대응한다 (같은 이름). */
internal fun AvailabilityCode.toAvailability(): Availability = when (this) {
    AvailabilityCode.READY -> Availability.READY
    AvailabilityCode.NEEDS_DOWNLOAD -> Availability.NEEDS_DOWNLOAD
    AvailabilityCode.DOWNLOADING -> Availability.DOWNLOADING
    AvailabilityCode.LANGUAGE_UNSUPPORTED -> Availability.LANGUAGE_UNSUPPORTED
    AvailabilityCode.UNAVAILABLE -> Availability.UNAVAILABLE
    AvailabilityCode.UNKNOWN -> Availability.UNKNOWN
}

/** 실패 코드는 [TranslationResult.Reason]과 1:1로 대응한다 (같은 이름). */
internal fun FailureCode.toReason(): TranslationResult.Reason = when (this) {
    FailureCode.ENGINE_UNAVAILABLE -> TranslationResult.Reason.ENGINE_UNAVAILABLE
    FailureCode.LANGUAGE_UNSUPPORTED -> TranslationResult.Reason.LANGUAGE_UNSUPPORTED
    FailureCode.NEEDS_DOWNLOAD -> TranslationResult.Reason.NEEDS_DOWNLOAD
    FailureCode.NEEDS_WIFI -> TranslationResult.Reason.NEEDS_WIFI
    FailureCode.DOWNLOADING -> TranslationResult.Reason.DOWNLOADING
    FailureCode.BLOCKED_IN_BACKGROUND -> TranslationResult.Reason.BLOCKED_IN_BACKGROUND
    FailureCode.ADDON_NOT_INSTALLED -> TranslationResult.Reason.ADDON_NOT_INSTALLED
    FailureCode.ADDON_NOT_RUNNING -> TranslationResult.Reason.ADDON_NOT_RUNNING
    FailureCode.BUSY -> TranslationResult.Reason.BUSY
    FailureCode.TEXT_TOO_LONG -> TranslationResult.Reason.TEXT_TOO_LONG
    FailureCode.CANCELLED -> TranslationResult.Reason.CANCELLED
    FailureCode.ERROR -> TranslationResult.Reason.ERROR
}
