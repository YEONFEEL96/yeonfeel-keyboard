package dev.badalab.yeonfeel.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnceWithTimeoutTest {

    private class FakeClock : TimeoutClock {
        val scheduled = mutableMapOf<Any, Pair<Long, () -> Unit>>()

        override fun schedule(token: Any, delayMs: Long, action: () -> Unit) {
            scheduled[token] = delayMs to action
        }

        override fun cancel(token: Any) {
            scheduled.remove(token)
        }

        fun fireAll() = scheduled.values.toList().forEach { (_, action) -> action() }
    }

    private val clock = FakeClock()
    private val delivered = mutableListOf<String>()
    private var closed = false

    private fun once() = OnceWithTimeout(clock, 30_000L, "timeout", { closed }, { delivered += it })

    @Test
    fun `제한 시간을 예약한다`() {
        once()

        assertEquals(listOf(30_000L), clock.scheduled.values.map { it.first })
    }

    @Test
    fun `결과가 먼저 오면 제한 시간을 지우고 한 번만 넘긴다`() {
        val once = once()

        once("ok")
        once("again")
        clock.fireAll()

        assertEquals(listOf("ok"), delivered)
        assertTrue(clock.scheduled.isEmpty())
    }

    @Test
    fun `제한 시간이 먼저 오면 한 번만 넘기고 늦은 결과는 버린다`() {
        val once = once()
        var timedOut = 0
        once.onTimeout = { timedOut++ }

        clock.fireAll()
        clock.fireAll()
        once("late")

        assertEquals(listOf("timeout"), delivered)
        assertEquals(1, timedOut)
    }

    @Test
    fun `결과가 먼저 오면 제한 시간 정리를 부르지 않는다`() {
        val once = once()
        var timedOut = 0
        once.onTimeout = { timedOut++ }

        once("ok")
        clock.fireAll()

        assertEquals(0, timedOut)
    }

    @Test
    fun `닫힌 뒤에는 결과도 제한 시간도 넘기지 않는다`() {
        val once = once()
        var timedOut = 0
        once.onTimeout = { timedOut++ }

        closed = true
        clock.fireAll()
        once("ok")

        assertTrue(delivered.isEmpty())
        assertEquals(0, timedOut)
    }
}
