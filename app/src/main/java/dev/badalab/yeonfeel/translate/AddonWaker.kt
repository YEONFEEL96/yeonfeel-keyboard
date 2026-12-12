package dev.badalab.yeonfeel.translate

/**
 * 꺼진 애드온을 깨운다. 꺼진 애드온으로의 바인드를 거절하는 휴대폰이 있다 (vivo에서 확인, 자동 시작을 허용한
 * 경우에만 깨워진다). [wake]로 애드온 프로세스를 띄우는 신호를 보내고, [WAKE_RETRY_DELAYS_MS] 간격으로
 * [bind]를 다시 시도한다. 바인드되면 [onResult](true), 끝까지 안 되면 [onResult](false)를 한 번 부른다.
 * 프로세스가 뜨는 데 걸리는 시간이 매번 달라 한 번이 아니라 여러 번 시도한다.
 *
 * 메인 스레드에서만 쓴다. [cancel] 뒤에는 [onResult]를 부르지 않는다.
 */
internal class AddonWaker(
    private val clock: TimeoutClock,
    private val wake: () -> Boolean,
    private val bind: () -> Boolean,
    private val onResult: (Boolean) -> Unit,
) {
    /** 깨우는 중인지. 이 동안 새 요청은 다시 바인드하지 않고 결과를 기다린다. */
    var active = false
        private set

    /** 깨우기를 시작한다. 신호를 보내지 못했으면 false이고, 이때는 [onResult]를 부르지 않는다. */
    fun start(): Boolean {
        if (active) return true
        if (!wake()) return false
        active = true
        retry(0)
        return true
    }

    fun cancel() {
        active = false
        clock.cancel(this)
    }

    private fun retry(attempt: Int) {
        clock.schedule(this, WAKE_RETRY_DELAYS_MS[attempt]) {
            if (!active) return@schedule
            when {
                bind() -> finish(true)
                attempt + 1 < WAKE_RETRY_DELAYS_MS.size -> retry(attempt + 1)
                else -> finish(false)
            }
        }
    }

    private fun finish(bound: Boolean) {
        active = false
        onResult(bound)
    }
}

/**
 * 깨우기 신호 뒤 바인드를 다시 시도하는 간격. 휴대폰 실험에서 신호 직후는 들쭉날쭉했고 300ms 뒤에는 매번
 * 바인드됐다. 깨울 수 없는 휴대폰에서 사용자가 기다리는 시간은 모두 합해 2.5초다.
 */
internal val WAKE_RETRY_DELAYS_MS = longArrayOf(150, 250, 600, 1_500)
