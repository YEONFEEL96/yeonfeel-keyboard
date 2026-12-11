package dev.badalab.yeonfeel.translate

import android.os.Handler
import android.os.SystemClock

/** 제한 시간 콜백을 [token]으로 예약하고 지운다. */
internal interface TimeoutClock {
    fun schedule(token: Any, delayMs: Long, action: () -> Unit)

    fun cancel(token: Any)
}

/** [handler]의 스레드에서 제한 시간 콜백을 돌린다. */
internal class HandlerTimeoutClock(private val handler: Handler) : TimeoutClock {
    override fun schedule(token: Any, delayMs: Long, action: () -> Unit) {
        handler.postAtTime(action, token, SystemClock.uptimeMillis() + delayMs)
    }

    override fun cancel(token: Any) = handler.removeCallbacksAndMessages(token)
}

/**
 * 결과와 제한 시간 중 먼저 온 것 하나만 [callback]에 넘긴다. 결과가 먼저 오면 제한 시간 콜백을 지우고,
 * 제한 시간이 먼저 오면 [onTimeout]을 부른 뒤 [timeoutResult]를 넘긴다. 늦게 온 결과는 버리고,
 * [isClosed]가 참이 된 뒤에는 아무것도 넘기지 않는다. 제한 시간 콜백과 같은 스레드에서만 쓴다.
 */
internal class OnceWithTimeout<T>(
    private val clock: TimeoutClock,
    timeoutMs: Long,
    private val timeoutResult: T,
    private val isClosed: () -> Boolean,
    private val callback: (T) -> Unit,
) : (T) -> Unit {
    private var done = false

    /** 결과보다 제한 시간이 먼저 왔을 때 할 정리. */
    var onTimeout: (() -> Unit)? = null

    init {
        clock.schedule(this, timeoutMs) {
            if (!done && !isClosed()) onTimeout?.invoke()
            invoke(timeoutResult)
        }
    }

    override fun invoke(result: T) {
        if (done || isClosed()) return
        done = true
        clock.cancel(this)
        callback(result)
    }
}
