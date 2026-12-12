package dev.badalab.yeonfeel.translate.mlkit

import android.app.Service
import android.content.Intent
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
import dev.badalab.yeonfeel.translate.protocol.PROTOCOL_MISMATCH
import dev.badalab.yeonfeel.translate.protocol.TranslateProtocol
import dev.badalab.yeonfeel.translate.protocol.TranslateRequest
import dev.badalab.yeonfeel.translate.protocol.TranslateResponse

/**
 * 키보드 전용 번역 서비스 ([TranslateProtocol] 참고). 매니페스트에서 서명 권한
 * `dev.badalab.yeonfeel.permission.TRANSLATE`로 보호돼, 같은 키로 서명한 앱만 바인드해 Messenger를 얻는다.
 *
 * 메시지는 메인 스레드에서 처리한다 — ML Kit Task 리스너도 메인 스레드에서 불린다.
 * 요청마다 응답은 정확히 한 번 보낸다(서비스가 끝나면 보내지 않는다). 원문·번역문은 로그에 남기지 않는다.
 */
class TranslateService : Service() {

    private val handler = Handler(Looper.getMainLooper()) { message ->
        handle(message)
        true
    }
    private val messenger = Messenger(handler)
    private var engine: MlKitEngine? = null
    private var inFlight = 0
    private var destroyed = false
    private val onModelsChanged: () -> Unit = { engine?.invalidateModels() }

    override fun onCreate() {
        super.onCreate()
        MlKitSetup.addModelListener(onModelsChanged)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        MlKitSetup.removeModelListener(onModelsChanged)
        engine?.close()
        engine = null
        super.onDestroy()
    }

    private fun handle(message: Message) {
        if (destroyed) return
        val replyTo = message.replyTo ?: return
        val requestId = message.arg1
        if (message.what == TranslateProtocol.MSG_CHECK) return check(replyTo, requestId, message)
        // 더 새 키보드가 보낸 모르는 메시지 — 시간 초과를 기다리게 하지 않고 곧바로 버전 불일치로 답한다.
        if (message.what != TranslateProtocol.MSG_TRANSLATE) {
            return reply(replyTo, requestId, TranslateResponse.Failure(FailureCode.ENGINE_UNAVAILABLE, PROTOCOL_MISMATCH))
        }
        val request = when (val decoded = TranslateRequest.decode(BundleFields(message.data))) {
            is TranslateRequest.Decoded.Invalid -> return reply(replyTo, requestId, decoded.response)
            is TranslateRequest.Decoded.Valid -> decoded.request
        }
        val timeout: TranslateResponse = TranslateResponse.Failure(FailureCode.ERROR, "timeout")
        val finish = slot(TranslateProtocol.REQUEST_TIMEOUT_MS, timeout) {
            reply(replyTo, requestId, it)
        } ?: return reply(replyTo, requestId, TranslateResponse.Failure(FailureCode.BUSY))
        val translator = engine ?: MlKitEngine(this).also { engine = it }
        translator.translate(request.text, request.source, request.target, request.allowMeteredDownload, finish)
    }

    /** 언어 쌍의 지금 상태만 답한다. 모델을 받지 않는다. */
    private fun check(replyTo: Messenger, requestId: Int, message: Message) {
        val request = when (val decoded = AvailabilityRequest.decode(BundleFields(message.data))) {
            is AvailabilityRequest.Decoded.Invalid -> return replyAvailability(replyTo, requestId, decoded.response)
            is AvailabilityRequest.Decoded.Valid -> decoded.request
        }
        val unknown = AvailabilityResponse(AvailabilityCode.UNKNOWN)
        val finish = slot(CHECK_TIMEOUT_MS, unknown) { replyAvailability(replyTo, requestId, it) }
            ?: return replyAvailability(replyTo, requestId, unknown)
        val translator = engine ?: MlKitEngine(this).also { engine = it }
        translator.checkAvailability(request.source, request.target) { code -> finish(AvailabilityResponse(code)) }
    }

    /**
     * 요청 하나의 자리를 잡고, 답하는 함수를 돌려준다. 그 함수는 처음 한 번만 [answer]를 부르고, [timeoutMs]가
     * 지나도록 답이 없으면 [timeoutAnswer]로 대신 답한다. 라이브러리 호출이 끝나지 않아도 자리는 비워진다.
     *
     * 키보드는 입력할 때마다 요청하지만 결과를 기다리는 요청은 몇 개뿐이다 — 멈춘 라이브러리 호출이 쌓여
     * 메모리를 잡아먹지 않도록 동시 요청 수를 [MAX_IN_FLIGHT]로 제한한다. 자리가 없으면 null.
     */
    private fun <T> slot(timeoutMs: Long, timeoutAnswer: T, answer: (T) -> Unit): ((T) -> Unit)? {
        if (inFlight >= MAX_IN_FLIGHT) return null
        inFlight++
        var answered = false
        val token = Any()
        val finish: (T) -> Unit = { result ->
            if (!answered) {
                answered = true
                inFlight--
                handler.removeCallbacksAndMessages(token)
                answer(result)
            }
        }
        handler.postAtTime({ finish(timeoutAnswer) }, token, SystemClock.uptimeMillis() + timeoutMs)
        return finish
    }

    private fun reply(replyTo: Messenger, requestId: Int, response: TranslateResponse) =
        send(replyTo, TranslateProtocol.MSG_RESULT, requestId, response::encode)

    private fun replyAvailability(replyTo: Messenger, requestId: Int, response: AvailabilityResponse) =
        send(replyTo, TranslateProtocol.MSG_AVAILABILITY, requestId, response::encode)

    private fun send(replyTo: Messenger, what: Int, requestId: Int, encode: (FieldWriter) -> Unit) {
        if (destroyed) return
        val message = Message.obtain(null, what, requestId, 0).apply {
            data = Bundle().also { encode(BundleFields(it)) }
        }
        try {
            replyTo.send(message)
        } catch (_: RemoteException) {
            // 키보드 프로세스가 사라졌다 — 받을 쪽이 없으니 버린다.
        }
    }

    private companion object {
        const val MAX_IN_FLIGHT = 16

        /** 상태 조회의 제한 시간. 조회는 모델 파일만 확인하므로 번역보다 훨씬 짧게 잡는다. */
        const val CHECK_TIMEOUT_MS = 10_000L
    }
}
