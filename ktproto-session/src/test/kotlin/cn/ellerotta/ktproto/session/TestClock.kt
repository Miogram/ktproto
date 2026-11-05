package cn.ellerotta.ktproto.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

/** a clock that stands still until the test moves it; whoever waits on it wakes once it passes their time */
class TestClock(start: Long = System.currentTimeMillis()) : Clock {
    private val now = MutableStateFlow(start)

    /** how often the time was read, which shows whether a session woke up */
    val reads = AtomicInteger()

    override fun nowMillis(): Long {
        reads.incrementAndGet()
        return now.value
    }

    fun advance(millis: Long) = now.update { it + millis }

    override suspend fun delayUntil(millis: Long) {
        now.first { it >= millis }
    }
}
