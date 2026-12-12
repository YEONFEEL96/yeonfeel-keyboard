package dev.badalab.yeonfeel.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonWakerTest {

    /** 예약은 한 번에 하나만 남는다. [fire]가 남은 예약을 돌린다. */
    private class FakeClock : TimeoutClock {
        var scheduled: Pair<Long, () -> Unit>? = null
        val delays = mutableListOf<Long>()

        override fun schedule(token: Any, delayMs: Long, action: () -> Unit) {
            scheduled = delayMs to action
            delays += delayMs
        }

        override fun cancel(token: Any) {
            scheduled = null
        }

        fun fire() {
            val action = checkNotNull(scheduled).second
            scheduled = null
            action()
        }
    }

    private val clock = FakeClock()
    private var wakes = 0
    private var wakeSent = true
    private var bindsLeftToRefuse = Int.MAX_VALUE
    private var binds = 0
    private val results = mutableListOf<Boolean>()

    private val waker = AddonWaker(
        clock,
        wake = { wakes++; wakeSent },
        bind = { binds++; bindsLeftToRefuse-- <= 0 },
        onResult = { results += it },
    )

    @Test
    fun `신호를 보내고 정해진 간격으로 다시 바인드한다`() {
        bindsLeftToRefuse = 2

        assertTrue(waker.start())
        assertTrue(waker.active)
        repeat(3) { clock.fire() }

        assertEquals(1, wakes)
        assertEquals(3, binds)
        assertEquals(listOf(true), results)
        assertFalse(waker.active)
        assertEquals(WAKE_RETRY_DELAYS_MS.take(3), clock.delays)
    }

    @Test
    fun `끝까지 바인드되지 않으면 실패를 한 번 알린다`() {
        waker.start()
        while (clock.scheduled != null) clock.fire()

        assertEquals(WAKE_RETRY_DELAYS_MS.size, binds)
        assertEquals(listOf(false), results)
        assertFalse(waker.active)
        assertEquals(2_500L, clock.delays.sum())
    }

    @Test
    fun `신호를 보내지 못하면 시작하지 않고 결과도 알리지 않는다`() {
        wakeSent = false

        assertFalse(waker.start())
        assertFalse(waker.active)
        assertEquals(null, clock.scheduled)
        assertEquals(emptyList<Boolean>(), results)
    }

    @Test
    fun `깨우는 중에 다시 시작해도 신호를 또 보내지 않는다`() {
        waker.start()
        assertTrue(waker.start())

        assertEquals(1, wakes)
    }

    @Test
    fun `취소하면 예약을 지우고 결과를 알리지 않는다`() {
        waker.start()
        val pending = checkNotNull(clock.scheduled).second
        waker.cancel()
        // 지워지기 전에 이미 꺼낸 예약이 늦게 돌아도 아무 일도 하지 않는다.
        pending()

        assertEquals(null, clock.scheduled)
        assertEquals(0, binds)
        assertEquals(emptyList<Boolean>(), results)
        assertFalse(waker.active)
    }
}
