package cn.ellerotta.ktproto.client

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

class FileWindowTest {
    private var now = 1_000L
    private val window = FileWindow { now }

    private suspend fun acquire(count: Int, priority: DownloadPriority = DownloadPriority.Normal) = repeat(count) { window.acquire(priority, LIMIT) }

    private fun release(floodMillis: Long = 0, priority: DownloadPriority = DownloadPriority.Normal) = window.release(priority, LIMIT, floodMillis)

    // calls answered one after another
    private suspend fun answered(count: Int) = repeat(count) {
        acquire(1)
        release()
    }

    @Test
    fun aFloodWaitHalvesTheCallsInFlightOnceAndTheyGrowBackBelowWhatBroughtIt() = runBlocking {
        acquire(LIMIT)
        assertEquals(LIMIT, window.size)
        // ten calls in flight brought the wait: five go from now on, the other calls on their way that get it cut no more
        repeat(LIMIT - 10) { release() }
        release(floodMillis = 2_000)
        assertEquals(5, window.size)
        now += 500
        repeat(3) { release(floodMillis = 1_500) }
        assertEquals(5, window.size)
        // the parts held at the flood gate meanwhile cut nothing either, for as long as the wait lasts
        now += 1_000
        release(floodMillis = 500)
        assertEquals(5, window.size)
        // one more for every window of parts answered, up to the nine in flight below the ten that flooded
        repeat(5) { release() }
        assertEquals(6, window.size)
        answered(40)
        assertEquals(9, window.size)
        // a minute on the window may grow to the limit again
        now += FLOOD_CEILING_MILLIS
        answered(40)
        assertEquals(LIMIT, window.size)
    }

    @Test
    fun aFloodWaitAfterTheLastOneWasOverCutsAgainDownToTheLeast() = runBlocking {
        acquire(4)
        release(floodMillis = 1_000)
        assertEquals(2, window.size)
        now += 1_000 + FLOOD_CUT_MILLIS
        release(floodMillis = 1_000)
        assertEquals(MIN_FILE_WINDOW, window.size)
    }

    @Test
    fun waitingCallsGoAsTheWindowLetsThemHighOnesFirst() = runBlocking {
        acquire(LIMIT)
        val order = ArrayList<String>()
        fun wait(name: String, priority: DownloadPriority) = launch(start = CoroutineStart.UNDISPATCHED) {
            window.acquire(priority, LIMIT)
            order += name
        }
        val waiting = listOf(wait("low", DownloadPriority.Low), wait("normal", DownloadPriority.Normal), wait("high", DownloadPriority.High), wait("normal 2", DownloadPriority.Normal))
        // a flood wait leaves room for none of them until the calls in flight are down to half
        release(floodMillis = 1_000)
        yield()
        assertEquals(emptyList(), order)
        repeat(LIMIT / 2 - 1) { release() }
        yield()
        assertEquals(emptyList(), order)
        repeat(4) {
            release()
            yield()
        }
        assertEquals(listOf("high", "normal", "normal 2", "low"), order)
        waiting.forEach { it.join() }
    }

    @Test
    fun filesFetchedAheadKeepTwoCallsInFlightWhateverTheWindow() = runBlocking {
        acquire(LOW_FILE_CALLS, DownloadPriority.Low)
        var third = false
        val low = launch(start = CoroutineStart.UNDISPATCHED) {
            window.acquire(DownloadPriority.Low, LIMIT)
            third = true
        }
        // a file a screen asks for goes past it at once
        acquire(LIMIT - LOW_FILE_CALLS)
        assertEquals(false, third)
        release()
        yield()
        assertEquals(false, third, "a normal call's end leaves the low ones at two")
        release(priority = DownloadPriority.Low)
        low.join()
        assertEquals(true, third)
    }

    @Test
    fun aCancelledWaiterGivesItsTurnToTheNext() = runBlocking {
        acquire(LIMIT)
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { window.acquire(DownloadPriority.High, LIMIT) }
        var went = false
        val next = launch(start = CoroutineStart.UNDISPATCHED) {
            window.acquire(DownloadPriority.Normal, LIMIT)
            went = true
        }
        cancelled.cancel()
        release()
        next.join()
        assertEquals(true, went)
    }

    private companion object {
        const val LIMIT = 12
    }
}
