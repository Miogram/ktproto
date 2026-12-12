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

    // the calls acquired by [acquire] and not released yet, oldest first
    private val calls = ArrayList<FileWindow.Call>()

    private suspend fun acquire(count: Int, priority: DownloadPriority = DownloadPriority.Normal, bytes: Int = 0) =
        repeat(count) { calls += window.acquire(priority, LIMIT, bytes) }

    // the oldest call of [priority] ends, with an answer of [bytes]
    private fun release(floodMillis: Long = 0, priority: DownloadPriority = DownloadPriority.Normal, bytes: Int = 0) {
        val call = calls.first { it.priority == priority }
        calls.remove(call)
        window.release(call, LIMIT, floodMillis, bytes)
    }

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
            calls += window.acquire(priority, LIMIT)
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
        release()
        yield()
        assertEquals(listOf("high"), order)
        // the other files wait while the picture is on its way, though the window has room
        release()
        yield()
        assertEquals(listOf("high"), order)
        release(priority = DownloadPriority.High)
        yield()
        repeat(2) {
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
            calls += window.acquire(DownloadPriority.Low, LIMIT)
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
            calls += window.acquire(DownloadPriority.Normal, LIMIT)
            went = true
        }
        cancelled.cancel()
        release()
        next.join()
        assertEquals(true, went)
    }

    @Test
    fun theBytesOnTheirWayStayWithinWhatTheDcBringsInASecondAndAHalf() = runBlocking {
        // four parts of 128 kb before any answer told how fast the dc's answers come, the fifth waits
        acquire(4, bytes = PART)
        var fifth = false
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            calls += window.acquire(DownloadPriority.Normal, LIMIT, PART)
            fifth = true
        }
        assertEquals(INITIAL_FILE_BYTES, window.budget)
        assertEquals(false, fifth)
        // the first answer took a second with 128 kb ahead of it: 128 kb/s, so a second and a half are the least, 256 kb
        now += 1_000
        release(bytes = PART)
        assertEquals(MIN_FILE_BYTES, window.budget)
        yield()
        assertEquals(false, fifth, "three parts of 128 kb are on their way")
        // half a second later the next: 256 kb/s over the answers, 384 kb on their way may take a second and a half
        now += 500
        release(bytes = PART)
        assertEquals(384L * 1024, window.budget)
        waiting.join()
        assertEquals(true, fifth)
        // a fast link, 128 kb every 32 ms: 6 mb on their way
        repeat(3) { release() }
        now += PACE_WINDOW_MILLIS + 1
        repeat(20) {
            acquire(1, bytes = PART)
            now += 32
            release(bytes = PART)
        }
        assertEquals(6_144_000L, window.budget)
    }

    @Test
    fun theFirstAnswerTellsTheRateByTheBytesThatCameWhicheverCallTheDcAnsweredFirst() = runBlocking {
        // four parts of 128 kb went out together and the dc answered the last of them first, after a second: 128 kb came in
        // that second, not the 512 kb that went out before that call, so the fifth waits
        acquire(4, bytes = PART)
        var fifth = false
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            calls += window.acquire(DownloadPriority.Normal, LIMIT, PART)
            fifth = true
        }
        now += 1_000
        window.release(calls.removeAt(calls.lastIndex), LIMIT, bytes = PART)
        assertEquals(MIN_FILE_BYTES, window.budget)
        yield()
        assertEquals(false, fifth, "three parts of 128 kb are on their way")
        // the next half a second later: 256 kb/s, the fifth goes
        now += 500
        release(bytes = PART)
        assertEquals(384L * 1024, window.budget)
        waiting.join()
        assertEquals(true, fifth)
    }

    @Test
    fun aPictureGoesPastTheBytesOfOtherFilesAndKeepsItsOwnWithinTheBudget() = runBlocking {
        // a video's parts took the 512 kb before the first answer
        acquire(1, bytes = INITIAL_FILE_BYTES.toInt())
        val order = ArrayList<String>()
        fun wait(name: String, priority: DownloadPriority, bytes: Int) = launch(start = CoroutineStart.UNDISPATCHED) {
            calls += window.acquire(priority, LIMIT, bytes)
            order += name
        }
        // the pictures of three tiles go past them, two within the budget, the newest first
        val pictures = listOf(wait("tile 1", DownloadPriority.High, 200_000), wait("tile 2", DownloadPriority.High, 200_000))
        assertEquals(listOf("tile 1", "tile 2"), order)
        val later = listOf(wait("tile 3", DownloadPriority.High, 200_000), wait("video", DownloadPriority.Normal, PART), wait("tile 4", DownloadPriority.High, 200_000))
        yield()
        assertEquals(listOf("tile 1", "tile 2"), order)
        // the video's part ending makes no room for its next one while pictures are on their way
        release()
        yield()
        assertEquals(listOf("tile 1", "tile 2"), order)
        release(priority = DownloadPriority.High)
        yield()
        assertEquals(listOf("tile 1", "tile 2", "tile 4"), order)
        repeat(3) {
            release(priority = DownloadPriority.High)
            yield()
        }
        assertEquals(listOf("tile 1", "tile 2", "tile 4", "tile 3", "video"), order)
        (pictures + later).forEach { it.join() }
    }

    private companion object {
        const val LIMIT = 12
        const val PART = DOWNLOAD_PART_SIZE
    }
}
