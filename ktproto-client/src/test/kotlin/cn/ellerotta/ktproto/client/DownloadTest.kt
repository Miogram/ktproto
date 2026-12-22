package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.ExportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.ImportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFile
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFileHashes
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.functions.upload.GetWebFile
import cn.ellerotta.ktproto.api.functions.upload.ReuploadCdnFile
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputGeoPoint
import cn.ellerotta.ktproto.api.types.InputWebFileGeoPointLocation
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.storage.FilePartial
import cn.ellerotta.ktproto.api.types.storage.FilePng
import cn.ellerotta.ktproto.api.types.upload.File as UploadFile
import cn.ellerotta.ktproto.api.types.upload.WebFile
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCdn
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DownloadTest {
    private val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")

    private fun test(
        homeDc: Int = 2,
        fileSize: Int = 7 * DOWNLOAD_PART_SIZE + 333_333,
        fileSessionIdleMillis: Long = 60_000,
        storage: SessionStorage = InMemorySessionStorage(),
        block: suspend CoroutineScope.(FakeCluster, TelegramClient) -> Unit,
    ) = runBlocking {
        FakeCluster(fileSize = fileSize).use { cluster ->
            withTimeout(120_000) {
                val client = TelegramClient(
                    ClientConfig(
                        apiId = 12345,
                        apiHash = "hash",
                        testMode = true,
                        dcs = cluster.servers.map { it.address },
                        serverKeys = listOf(FakeServerKey.shared.publicKey),
                        defaultDcId = homeDc,
                        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
                        fileSessionIdleMillis = fileSessionIdleMillis,
                        storage = storage,
                    ),
                )
                client.connect()
                val phone = "99966${homeDc}1234"
                val sent = client.invoke(SendCode(phone, 12345, "hash", CodeSettings())) as SentCode
                client.invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = homeDc.toString().repeat(5)))
                block(cluster, client)
                client.close()
            }
        }
    }

    private fun List<FilePart>.joined(): ByteArray = fold(ByteArray(0)) { acc, part -> acc + part.bytes }

    @Test
    fun premiumFloodWaitsAreAnnouncedOncePerDownload() = test { cluster, client ->
        // https://core.telegram.org/api/files: FLOOD_PREMIUM_WAIT_X slows down non-premium downloads
        val events = ConcurrentLinkedQueue<ClientEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { client.events.collect { events += it } }
        cluster.downloadPartErrors[0L] = ConcurrentLinkedQueue(List(2) { FakeAnswer.Error(420, "FLOOD_PREMIUM_WAIT_1") })
        cluster.downloadPartErrors[DOWNLOAD_PART_SIZE.toLong()] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(420, "FLOOD_PREMIUM_WAIT_1")))
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        client.downloadFile(location, dcId = 2, size = size).toList()
        collector.cancel()
        assertEquals(listOf(ClientEvent.PremiumSpeedLimited(upload = false, seconds = 1)), events.filterIsInstance<ClientEvent.PremiumSpeedLimited>())
    }

    @Test
    fun aPartWhoseAnswerNeverComesIsAskedAgain() = test(fileSize = 100_000) { cluster, client ->
        // a tester's vpn (journal 0268): the server took the part and its answer never came, the connection stayed open, and
        // the photo's ring spun for half an hour. the first ask of offset 0 is held on the server for good
        cluster.heldDownloadOffsets[0L] = CompletableDeferred()
        client.partDeadlineMillis = { 1_000L }
        val size = cluster.fileBytes.size.toLong()
        val parts = withTimeoutOrNull(15_000) { client.downloadFile(location, dcId = 2, size = size).toList() }
        assertNotNull(parts, "the part was never asked again")
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertTrue(cluster.downloadedOffsets.count { it == 0L } >= 1)
    }

    @Test
    fun parallelPartsAreEmittedInFileOrder() = test { cluster, client ->
        // the first part fails once, so later parts finish before it: it waits on the server until another part was
        // answered, so its retry comes after them however fast the other sessions are
        cluster.failDownloadOffsetsOnce += 0L
        val first = CompletableDeferred<Unit>()
        cluster.heldDownloadOffsets[0L] = first
        launch {
            while (cluster.downloadedOffsets.isEmpty()) delay(10)
            first.complete(Unit)
        }
        val size = cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(location, dcId = 2, size = size, parallel = 4).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertEquals(List(parts.size) { it.toLong() * DOWNLOAD_PART_SIZE }, parts.map { it.offset })
        assertEquals(size, parts.last().downloaded)
        // later parts were answered before the retried part 0, which still came out first; each part was answered once
        assertTrue(cluster.downloadedOffsets.first() != 0L)
        assertEquals(parts.size, cluster.downloadedOffsets.size)
    }

    @Test
    fun aDownloadsPartsTakeTheirPlacesInTheOrderOfTheFileWhateverOrderTheyStartIn() = test { cluster, client ->
        // the dc's window lets four parts of 128 kb out before its first answer. a pool that started the parts' coroutines in
        // another order (here the newest first) put later parts out before the first, which the collector emits before them,
        // so the start of the file came after them (journal 0256)
        val size = cluster.fileBytes.size.toLong()
        val held = (0L until size step DOWNLOAD_PART_SIZE.toLong()).associateWith { CompletableDeferred<Unit>() }
        cluster.heldDownloadOffsets += held
        NewestFirst().use { pool ->
            val download = async(pool) { client.downloadFile(location, dcId = 2, size = size).toList().joined() }
            try {
                while (held.size - cluster.heldDownloadOffsets.size < 4) delay(10)
                assertEquals(List(4) { it.toLong() * DOWNLOAD_PART_SIZE }, (held.keys - cluster.heldDownloadOffsets.keys).sorted())
                held.values.forEach { it.complete(Unit) }
                assertContentEquals(cluster.fileBytes, download.await())
            } finally {
                // while the pool still runs it, also after a timeout: a download left on a closed pool would never end
                withContext(NonCancellable) { download.cancelAndJoin() }
            }
        }
    }

    @Test
    fun aPartTimingOutAgainAndAgainIsAskedForUntilItComes() = test { cluster, client ->
        // the fourth -503 in a row failed the whole download before (three retries), with the other parts in flight dropped
        val second = DOWNLOAD_PART_SIZE.toLong()
        cluster.downloadPartErrors[second] = ConcurrentLinkedQueue(List(4) { FakeAnswer.Error(-503, "Timeout") })
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        assertTrue(cluster.downloadPartErrors.getValue(second).isEmpty())
        // every part came once: nothing was asked for twice
        assertEquals(List(((size + second - 1) / second).toInt()) { it * second }, cluster.downloadedOffsets.sorted())
    }

    @Test
    fun downloadsResumeAtAnOffset() = test { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        val seek = 700_000L
        val parts = client.downloadFile(location, dcId = 2, size = size, offset = seek).toList()
        assertEquals(seek, parts.first().offset)
        assertContentEquals(cluster.fileBytes.copyOfRange(seek.toInt(), size.toInt()), parts.joined())
        // without a size the parts come one by one until the short last part
        val resumed = client.downloadFile(location, dcId = 2, offset = 2L * DOWNLOAD_PART_SIZE).toList()
        assertContentEquals(cluster.fileBytes.copyOfRange(2 * DOWNLOAD_PART_SIZE, size.toInt()), resumed.joined())
        assertEquals(null, resumed.first().total)
        assertTrue(client.downloadFile(location, dcId = 2, size = size, offset = size).toList().isEmpty())
    }

    @Test
    fun fileMigrationMidDownloadMovesTheWorkers() = test(homeDc = 1) { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        // the parts after the first wait on dc 2 until the file moved: they meet FILE_MIGRATE_1 however late the first part
        // reaches the collector
        val held = (DOWNLOAD_PART_SIZE.toLong() until size step DOWNLOAD_PART_SIZE.toLong()).associateWith { CompletableDeferred<Unit>() }
        cluster.heldDownloadOffsets += held
        val parts = client.downloadFile(location, dcId = 2, size = size)
            .onEach {
                if (it.offset == 0L) {
                    cluster.fileDcId = 1
                    held.values.forEach { part -> part.complete(Unit) }
                }
            }
            .toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        // every part after the first came from dc 1, those out on dc 2 after its FILE_MIGRATE_1
        val fromDc1 = cluster.dc(1).executions[GetFile.CONSTRUCTOR_ID] ?: 0
        assertTrue(fromDc1 >= parts.size - 1, "upload.getFile on dc 1: $fromDc1 for ${parts.size} parts")
    }

    @Test
    fun parallelPartsOnAFreshDcImportTheAuthorizationOnce() = test(homeDc = 1) { cluster, client ->
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong(), parallel = 8).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertEquals(1, cluster.dc(1).executions[ExportAuthorization.CONSTRUCTOR_ID])
        assertEquals(1, cluster.dc(2).executions[ImportAuthorization.CONSTRUCTOR_ID])
    }

    @Test
    fun expiredFileReferencesAreRefreshedOnce() = test { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        // the parts after the first wait on the server until the reference expired: those out with the old one meet
        // FILE_REFERENCE_EXPIRED however late the first part reaches the collector
        val held = (DOWNLOAD_PART_SIZE.toLong() until size step DOWNLOAD_PART_SIZE.toLong()).associateWith { CompletableDeferred<Unit>() }
        cluster.heldDownloadOffsets += held
        var refreshes = 0
        val parts = client.downloadFile(
            location,
            dcId = 2,
            size = size,
            refresh = {
                refreshes++
                InputDocumentFileLocation(FakeCluster.FILE_ID, 1, cluster.fileReference, "")
            },
        ).onEach {
            if (it.offset == 0L) {
                cluster.expireFileReference()
                held.values.forEach { part -> part.complete(Unit) }
            }
        }.toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        // the parts in flight met FILE_REFERENCE_EXPIRED together and shared one refresh
        assertEquals(1, refreshes)
    }

    @Test
    fun fileReferenceErrorsFailWithoutAWorkingRefresh() = test { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        cluster.expireFileReference()
        val expired = assertFailsWith<RpcException> { client.downloadFile(location, dcId = 2, size = size).toList() }
        assertEquals("FILE_REFERENCE_EXPIRED", expired.errorMessage)
        var refreshes = 0
        val stale = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(1, 2, 3), "")
        val invalid = assertFailsWith<RpcException> {
            client.downloadFile(location, dcId = 2, size = size, parallel = 1, refresh = { refreshes++; stale }).toList()
        }
        assertEquals("FILE_REFERENCE_INVALID", invalid.errorMessage)
        assertEquals(2, refreshes)
    }


    @Test
    fun downloadsUseTheMediaAddress() = test { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, dc.mediaOption)
        client.connect()
        assertTrue("media connection" !in dc.events)
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        // only the download sessions went to the media address, one per download session the parts took turns on
        assertEquals(4, dc.events.count { it == "media connection" })
    }

    @Test
    fun onlyAFewFilesDownloadAtOnceFromADc() = test(fileSize = 2 * ONE_PART_SIZE) { cluster, client ->
        client.setDownloadQueueLimits(small = 2, large = 1)
        val size = cluster.fileBytes.size.toLong()
        val gate = CompletableDeferred<Unit>()
        val firsts = AtomicInteger()
        val bytes = java.util.concurrent.atomic.AtomicLong()
        // each collector holds its download open after the first part
        val downloads = List(3) {
            launch {
                var first = true
                client.downloadFile(location, dcId = 2, size = size).collect { part ->
                    bytes.addAndGet(part.bytes.size.toLong())
                    if (first) firsts.incrementAndGet()
                    first = false
                    gate.await()
                }
            }
        }
        while (firsts.get() < 2) delay(20)
        delay(500)
        assertEquals(2, firsts.get(), "the third file waits for a slot")
        gate.complete(Unit)
        downloads.joinAll()
        assertEquals(3 * size, bytes.get())
    }

    @Test
    fun aHighPriorityFileIsAskedForAheadOfTheWaitingOnesAndWhileOneIsOnItsWay() = test { cluster, client ->
        // one file at a time from dc 2: a document downloads (its collector holds it after the first part), another waits
        client.setDownloadQueueLimits(small = 1, large = 1)
        val size = cluster.fileBytes.size.toLong()
        val gate = CompletableDeferred<Unit>()
        val firsts = ConcurrentLinkedQueue<String>()
        fun download(name: String, priority: DownloadPriority, hold: Boolean = false) = launch(start = CoroutineStart.UNDISPATCHED) {
            var first = true
            client.downloadFile(location, dcId = 2, size = size, priority = priority).collect {
                if (first) firsts += name
                first = false
                if (hold) gate.await()
            }
        }
        val running = download("running", DownloadPriority.Normal, hold = true)
        while (firsts.isEmpty()) delay(20)
        // started undispatched, a download is in the queue once download() returns
        val waiting = download("waiting", DownloadPriority.Normal)
        // a thumbnail takes the slot at once, ahead of the waiting file, while the running one asks for no new part
        download("thumb", DownloadPriority.High).join()
        assertEquals(listOf("running", "thumb"), firsts.toList())
        gate.complete(Unit)
        joinAll(running, waiting)
        assertEquals(listOf("running", "thumb", "waiting"), firsts.toList())
    }

    @Test
    fun highFilesGetSlotsFirstTheNewestFirstAndNormalOnesPastTheLimitWait() {
        val queue = DownloadQueue { 2 }
        fun running(vararg turns: DownloadQueue.Turn) = turns.map { it.running.value }
        val first = queue.enter(DownloadPriority.Normal)
        val second = queue.enter(DownloadPriority.Normal)
        val third = queue.enter(DownloadPriority.Normal)
        assertEquals(listOf(true, true, false), running(first, second, third))
        // a thumbnail runs at once; the last normal file that ran waits before its next part
        val thumb = queue.enter(DownloadPriority.High)
        assertEquals(listOf(true, true, false, false), running(thumb, first, second, third))
        // the newest high one goes first: what the screen shows last is what the user waits for
        val sticker = queue.enter(DownloadPriority.High)
        assertEquals(listOf(true, true, false), running(sticker, thumb, first))
        queue.leave(sticker)
        queue.leave(thumb)
        assertEquals(listOf(true, true, false), running(first, second, third))
        queue.leave(first)
        assertEquals(listOf(true, true), running(second, third))
    }

    @Test
    fun lowFilesGetSlotsAfterEveryNormalOneAndWaitOnceNormalOnesComeOnTop() {
        val queue = DownloadQueue { 2 }
        fun running(vararg turns: DownloadQueue.Turn) = turns.map { it.running.value }
        val ahead = queue.enter(DownloadPriority.Low)
        val ahead2 = queue.enter(DownloadPriority.Low)
        assertEquals(listOf(true, true), running(ahead, ahead2))
        // a file on screen goes before the files fetched ahead, the last of them waits before its next part
        val shown = queue.enter(DownloadPriority.Normal)
        assertEquals(listOf(true, true, false), running(shown, ahead, ahead2))
        val shown2 = queue.enter(DownloadPriority.Normal)
        val ahead3 = queue.enter(DownloadPriority.Low)
        assertEquals(listOf(true, true, false, false, false), running(shown, shown2, ahead, ahead2, ahead3))
        val thumb = queue.enter(DownloadPriority.High)
        assertEquals(listOf(true, true, false), running(thumb, shown, shown2))
        listOf(thumb, shown, shown2).forEach(queue::leave)
        assertEquals(listOf(true, true, false), running(ahead, ahead2, ahead3))
    }

    @Test
    fun aFloodWaitOfOneDcHoldsNoFilePartsOfAnother() = test { cluster, client ->
        val other = kotlin.random.Random(3).nextBytes(200_000)
        cluster.extraFiles[5L] = other
        // the first part from dc 2 gets FLOOD_WAIT_5: the rest of that file waits for it on dc 2 only
        cluster.downloadPartErrors[0L] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(420, "FLOOD_WAIT_5")))
        val size = cluster.fileBytes.size.toLong()
        val flooded = async { client.downloadFile(location, dcId = 2, size = size).toList().joined() }
        while (cluster.downloadPartErrors.getValue(0L).isNotEmpty()) delay(10)
        val started = System.nanoTime()
        val bytes = client.downloadFile(InputDocumentFileLocation(5L, 1, byteArrayOf(), ""), dcId = 1, size = other.size.toLong()).toList().joined()
        val millis = (System.nanoTime() - started) / 1_000_000
        assertContentEquals(other, bytes)
        assertTrue(millis < 3_000, "the file from dc 1 waited $millis ms for the flood wait of dc 2")
        assertContentEquals(cluster.fileBytes, flooded.await())
    }

    @Test
    fun aPhotoUpTo512KbComesInOneCall() = test(fileSize = 400_000) { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        // one call of 512 kb, not four of 128 kb that each count against the dc's flood control
        assertEquals(listOf(0L), cluster.downloadedOffsets.toList())
        assertEquals(listOf(ONE_PART_SIZE), cluster.downloadedLimits.toList())
    }

    @Test
    fun aPartWaitingForItsDcsWindowKeepsNoSessionBusy() = test { cluster, client ->
        val photo = kotlin.random.Random(5).nextBytes(100_000)
        cluster.extraFiles[6L] = photo
        // a file fetched ahead with its two calls held on the server: its other parts wait for the window, on no session
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        cluster.heldDownloadOffsets[0L] = first
        cluster.heldDownloadOffsets[DOWNLOAD_PART_SIZE.toLong()] = second
        val size = cluster.fileBytes.size.toLong()
        val ahead = async { client.downloadFile(location, dcId = 2, size = size, priority = DownloadPriority.Low).toList().joined() }
        while (cluster.heldDownloadOffsets.isNotEmpty()) delay(10)
        delay(200)
        // the photo takes a session no held call is in front of: the fake answers a connection's calls one by one
        val bytes = withTimeoutOrNull(3_000) { client.downloadFile(InputDocumentFileLocation(6L, 1, byteArrayOf(), ""), dcId = 2, size = photo.size.toLong()).toList().joined() }
        first.complete(Unit)
        second.complete(Unit)
        assertContentEquals(photo, assertNotNull(bytes, "the photo waited behind the held calls"))
        assertContentEquals(cluster.fileBytes, ahead.await())
    }

    @Test
    fun downloadQueuesAreKeptPerDcAndSize() {
        val queues = DownloadQueues()
        assertTrue(queues.queue(1, large = false) !== queues.queue(2, large = false))
        assertTrue(queues.queue(2, large = false) === queues.queue(2, large = false))
        assertTrue(queues.queue(2, large = false) !== queues.queue(2, large = true))
        fun slots(large: Boolean): Int {
            val queue = queues.queue(3, large)
            val turns = List(10) { queue.enter(DownloadPriority.Normal) }
            return turns.count { it.running.value }.also { turns.forEach(queue::leave) }
        }
        assertEquals(DEFAULT_SMALL_DOWNLOADS, slots(large = false))
        assertEquals(DEFAULT_LARGE_DOWNLOADS, slots(large = true))
        // a new limit counts from the next start or end on the queue
        queues.small = 7
        assertEquals(7, slots(large = false))
    }

    @Test
    fun idleDownloadSessionsAreClosedAndOpenedAgain() = test(fileSessionIdleMillis = 500) { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, dc.mediaOption)
        client.connect()
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        // every download session dialed the media address; one whose parts were done may already be idle and closed
        // before the last lane's part arrives, so the open ones at this moment are no measure
        val opened = dc.events.count { it == "media connection" }
        assertTrue(opened >= 4, "media connections: $opened")
        // half a second without calls closes the download sessions; the main session stays
        while (dc.openMediaConnections() > 0) delay(50)
        assertEquals(1, dc.openConnections())
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        assertTrue(dc.events.count { it == "media connection" } >= opened + 4, "the next download dialed again")
    }

    @Test
    fun clusterInvalidFetchesTheConfigAndRedials() = test { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, dc.mediaOption)
        client.connect()
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        val configs = dc.executions.getValue(GetConfig.CONSTRUCTOR_ID)
        // the media address moves to another cluster while the download session is still open on it
        dc.moveMediaAddress()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size, parallel = 4).toList().joined())
        assertTrue("cluster invalid" in dc.events)
        assertEquals(configs + 1, dc.executions.getValue(GetConfig.CONSTRUCTOR_ID), "one help.getConfig for all parts")
    }

    @Test
    fun anExpiredConfigIsFetchedBeforeANewSession() = test { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, dc.mediaOption)
        dc.configSeconds = 1
        client.connect()
        val configs = dc.executions.getValue(GetConfig.CONSTRUCTOR_ID)
        dc.moveMediaAddress()
        delay(2_100)
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        // the timer may have fetched it already
        assertTrue(dc.executions.getValue(GetConfig.CONSTRUCTOR_ID) > configs)
        assertTrue("cluster invalid" !in dc.events, "the new download session dialed the new media address")
    }

    @Test
    fun aWebFileGoesToTheDcTheConfigNames() = test(homeDc = 1) { cluster, client ->
        cluster.servers.forEach { it.webfileDcId = 2 }
        val bytes = byteArrayOf(1, 2, 3)
        cluster.dc(2).rpc.on(GetWebFile.CONSTRUCTOR_ID) { FakeAnswer.Result(WebFile(bytes.size, "image/png", FilePng, 0, bytes)) }
        val config = client.connect()
        assertEquals(2, config.webfileDcId)
        val location = InputWebFileGeoPointLocation(InputGeoPoint(52.52, 13.405), 7, 264, 158, 15, 2)
        assertContentEquals(bytes, client.invokeOn(config.webfileDcId, GetWebFile(location, 0, 128 * 1024)).bytes)
        assertEquals(1, cluster.dc(2).executions.getValue(GetWebFile.CONSTRUCTOR_ID))
    }

    @Test
    fun fileSessionsStayOnTheMediaAddressesWhenTheDcHasSome() = test { cluster, client ->
        val dc = cluster.dc(2)
        // an unreachable media address is passed over for the next media one, never for the main dc's address
        dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = closedPort()), dc.mediaOption)
        client.connect()
        val accepted = dc.connectionsAccepted()
        val media = dc.events.count { it == "media connection" }
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertEquals(dc.events.count { it == "media connection" } - media, dc.connectionsAccepted() - accepted, "every file connection went to a media address")
    }

    @Test
    fun aMediaAddressThatEndsEveryConnectionAtOnceFallsBackToTheRegularOne() = test { cluster, client ->
        // a vpn that takes every connect to the media ip and closes it before a byte comes back, the main dc's address works
        LatencyProxy(cluster.dc(2).mediaPort, 0).use { media ->
            media.refuse = true
            assertDownloadsOverTheRegularAddress(cluster, client, media.port)
            assertTrue(media.accepted >= 2, "the media address was not tried first")
        }
    }

    @Test
    fun aMediaAddressThatRefusesEveryConnectFallsBackToTheRegularOne() = test { cluster, client ->
        assertDownloadsOverTheRegularAddress(cluster, client, closedPort())
    }

    private suspend fun assertDownloadsOverTheRegularAddress(cluster: FakeCluster, client: TelegramClient, mediaPort: Int) {
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = mediaPort))
        client.connect()
        val accepted = dc.connectionsAccepted()
        val media = dc.events.count { it == "media connection" }
        val bytes = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList().joined()
        assertContentEquals(cluster.fileBytes, bytes)
        assertEquals(media, dc.events.count { it == "media connection" })
        assertTrue(dc.connectionsAccepted() > accepted, "the file sessions did not go over the regular address")
    }

    @Test
    fun aDownloadGoesOnOverTheRegularAddressWhenTheMediaOneDiesUnderIt() {
        val storage = InMemorySessionStorage(keepsTemporaryKeys = true)
        test(storage = storage) { cluster, client ->
            val dc = cluster.dc(2)
            LatencyProxy(dc.mediaPort, 20).use { media ->
                dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media.port))
                client.connect()
                val size = cluster.fileBytes.size.toLong()
                // the parts after the first wait on the server until the media path died, so the rest of the download needs the
                // regular address however late the first part reaches the collector
                val held = (DOWNLOAD_PART_SIZE.toLong() until size step DOWNLOAD_PART_SIZE.toLong()).associateWith { CompletableDeferred<Unit>() }
                cluster.heldDownloadOffsets += held
                val accepted = dc.connectionsAccepted()
                val mediaBefore = dc.events.count { it == "media connection" }
                var keys: Map<Int, StoredTemporaryKey>? = null
                // after the first part the media ip goes dead: the path ends its connections and every one after them
                val bytes = client.downloadFile(location, dcId = 2, size = size).onEach { part ->
                    if (part.offset == 0L) {
                        // the media key is stored once its session reported it, which may come after the first part
                        while (storage.load()?.temporaryKeys?.containsKey(-10002) != true) delay(10)
                        keys = storage.load()?.temporaryKeys
                        media.refuse = true
                        media.dropLinks()
                        held.values.forEach { it.complete(Unit) }
                    }
                }.toList().joined()
                assertContentEquals(cluster.fileBytes, bytes)
                val mediaConnections = dc.events.count { it == "media connection" } - mediaBefore
                assertTrue(dc.connectionsAccepted() - accepted > mediaConnections, "the rest of the download did not go over the regular address")
                // the temporary keys of the test dc 2: 10002 for its regular addresses, -10002 for its media ones. the file
                // sessions went on with the regular key the main session had bound, so no new one replaced it (a store of a
                // new one comes once its session reported it)
                val before = assertNotNull(keys)
                delay(300)
                val after = assertNotNull(storage.load()).temporaryKeys
                assertContentEquals(before.getValue(10002).key, after[10002]?.key, "the regular address got a temporary key of its own")
                assertContentEquals(before.getValue(-10002).key, after.getValue(-10002).key, "the media key stays for the next session")
            }
        }
    }

    @Test
    fun aMediaFallbackGoesOnWithTheRegularKeyTheMainSessionBound() {
        // the generic, download and upload connections of a dc can share its bound temporary key: a file session that
        // leaves a dead media address takes the dc's bound regular key instead of a key exchange over a failing path, which
        // took a tester 84 to 91 s (four round trips with a 15 s timeout each and the backoff after it)
        val storage = InMemorySessionStorage(keepsTemporaryKeys = true)
        test(storage = storage) { cluster, client ->
            val dc = cluster.dc(2)
            LatencyProxy(dc.mediaPort, 0).use { media ->
                media.refuse = true
                dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media.port))
                client.connect()
                while (storage.load()?.temporaryKeys?.get(10002) == null) delay(10)
                val exchanges = dc.events.count { it == "req_pq_multi" }
                val bytes = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList().joined()
                assertContentEquals(cluster.fileBytes, bytes)
                assertTrue(media.accepted >= 2, "the media address was not tried first")
                assertEquals(exchanges, dc.events.count { it == "req_pq_multi" }, "a file session made a temporary key for the regular address")
                assertEquals(1, dc.boundKeys().size, "every session runs on the main session's key")
            }
        }
    }

    @Test
    fun aMediaAddressThatWorksBetweenSilentConnectionsKeepsTheFileSessions() = test { cluster, client ->
        val dc = cluster.dc(2)
        LatencyProxy(dc.mediaPort, 20).use { media ->
            dc.dcOptions = listOf(dc.option, DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media.port))
            client.connect()
            val accepted = dc.connectionsAccepted()
            val mediaBefore = dc.events.count { it == "media connection" }
            // twice during the download the path ends every media connection and closes the next one of each session before a
            // byte comes back; the connection after it answers, so no session counts two failures in a row
            val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).onEach { part ->
                if (part.offset == 2L * DOWNLOAD_PART_SIZE || part.offset == 5L * DOWNLOAD_PART_SIZE) {
                    val open = media.openLinks
                    media.refuseNext.set(open)
                    media.dropLinks()
                    while (media.refuseNext.get() > 0) delay(2)
                    // a connection the path ends within a round trip reads nothing either: the next drop waits for the answers
                    while (media.openLinks < open || media.quietLinks > 0) delay(2)
                }
            }.toList()
            assertContentEquals(cluster.fileBytes, parts.joined())
            val mediaConnections = dc.events.count { it == "media connection" } - mediaBefore
            assertTrue(media.accepted - mediaConnections >= 2, "the path closed ${media.accepted - mediaConnections} connection(s) at once")
            assertEquals(mediaConnections, dc.connectionsAccepted() - accepted, "every file connection went to the media address")
        }
    }

    @Test
    fun ipv6IsTriedWhenIpv4Fails() = test { cluster, client ->
        val dc = cluster.dc(2)
        // the fake listens on ipv4 loopback only; the client goes by the ipv6 flag of the option
        dc.dcOptions = listOf(
            DcOption(ipv6 = true, id = 2, ipAddress = "127.0.0.1", port = dc.port),
            DcOption(id = 2, ipAddress = "127.0.0.1", port = closedPort()),
        )
        client.connect()
        assertEquals(listOf(true, false), client.dcs.filter { it.id == 2 }.map { it.ipv6 })
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
    }

    @Test
    fun aServerListThatLeadsNowhereFallsBackToTheBuiltInAddresses() = test { cluster, client ->
        // the stored list replaced the built-in addresses, so the session dialed a dead port until storage was cleared
        val dc = cluster.dc(2)
        val dead = closedPort()
        dc.dcOptions = listOf(DcOption(id = 2, ipAddress = "127.0.0.1", port = dead))
        client.connect()
        assertEquals(listOf(dead), client.dcs.filter { it.id == 2 }.map { it.port })
        dc.dropConnections()
        client.invoke(GetConfig)
    }

    @Test
    fun addressesAreTriedIpv4FirstAndMediaFirstForDownloads() {
        val options = listOf(
            DcOption(ipv6 = true, id = 2, ipAddress = "::2", port = 1),
            DcOption(ipv6 = true, mediaOnly = true, id = 2, ipAddress = "::3", port = 1),
            DcOption(id = 2, ipAddress = "2.2.2.2", port = 1),
            DcOption(mediaOnly = true, id = 2, ipAddress = "3.3.3.3", port = 1),
            DcOption(cdn = true, id = 203, ipAddress = "4.4.4.4", port = 1),
            DcOption(tcpoOnly = true, id = 2, ipAddress = "5.5.5.5", port = 1),
        )
        val known = dcAddresses(options, test = false)
        assertEquals(listOf("3.3.3.3", "2.2.2.2", "::3", "::2"), candidates(known, 2, media = true).map { it.host })
        assertEquals(listOf("2.2.2.2", "::2"), candidates(known, 2, media = false).map { it.host })
        assertEquals(listOf("4.4.4.4"), dcAddresses(options, test = false, cdn = true).map { it.host })
    }

    @Test
    fun tcpoOnlyOptionsAreDroppedAndEveryOtherAddressIsKept() {
        // a tcpo_only option needs its secret, which the client does not support; listed first it hid the regular address
        val options = listOf(
            DcOption(tcpoOnly = true, id = 2, ipAddress = "5.5.5.5", port = 1, secret = ByteArray(16)),
            DcOption(id = 2, ipAddress = "2.2.2.2", port = 1),
            DcOption(id = 2, ipAddress = "2.2.2.3", port = 443),
            DcOption(id = 2, ipAddress = "2.2.2.2", port = 1),
            DcOption(static = true, id = 2, ipAddress = "2.2.2.4", port = 1),
        )
        val known = dcAddresses(options, test = false)
        assertEquals(listOf("2.2.2.2:1", "2.2.2.3:443", "2.2.2.4:1"), candidates(known, 2, media = false).map { "${it.host}:${it.port}" })
    }

    @Test
    fun optionsThatAreNoIpLiteralAreDropped() {
        // a name with a `:` went to the local resolver even behind a socks5 proxy (review L11 of 18 november)
        val options = listOf(
            DcOption(ipv6 = true, id = 2, ipAddress = "dc2.evil.example:1", port = 1),
            DcOption(id = 2, ipAddress = "dc2.evil.example", port = 1),
            DcOption(id = 2, ipAddress = "2.2.2.2", port = 1),
            DcOption(ipv6 = true, id = 2, ipAddress = "2001:67c:4e8:f002::a", port = 1),
        )
        assertEquals(listOf("2.2.2.2", "2001:67c:4e8:f002::a"), candidates(dcAddresses(options, test = false), 2, media = false).map { it.host })
    }

    @Test
    fun everyAddressOfADcIsAFallback() = test { cluster, client ->
        val dc = cluster.dc(2)
        dc.dcOptions = listOf(DcOption(id = 2, ipAddress = "127.0.0.1", port = closedPort()), dc.option)
        client.connect()
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
    }

    private fun closedPort(): Int = java.net.ServerSocket(0).use { it.localPort }

    @Test
    fun redirectedFilesComeFromTheCdnAndAreChecked() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        val size = cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(location, dcId = 2, size = size).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        // every byte came from the cdn; the master dc gave the redirect and the hashes beyond its first 1 mb
        assertEquals(((size + DOWNLOAD_PART_SIZE - 1) / DOWNLOAD_PART_SIZE).toInt(), cdn.servedOffsets.size)
        assertTrue(cluster.downloadedOffsets.isEmpty())
        assertTrue((cluster.dc(2).executions[GetCdnFileHashes.CONSTRUCTOR_ID] ?: 0) > 0)
        // the cdn got its own key and no authorization
        assertEquals(null, cdn.server.executions[ImportAuthorization.CONSTRUCTOR_ID])
        // without a size the short last part is checked to be the end with the master's hashes
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2).toList().joined())
        // a caller can turn redirects off
        cdn.servedOffsets.clear()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size, cdn = false).toList().joined())
        assertTrue(cdn.servedOffsets.isEmpty())
    }

    @Test
    fun aBigRedirectedFileComesFromTheCdnInLargeCheckedParts() = test(fileSize = BIG_FILE) { cluster, client ->
        val cdn = cluster.enableCdn()
        // 1 mb parts once the first part came: large parts do not wait for half a second of them to judge the link fast enough
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val size = cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(location, dcId = 2, size = size).toList()
        assertContentEquals(cluster.fileBytes, parts.assembled())
        // all of it from the cdn in 1 mb parts, each checked against the master's 128 kb hashes
        assertTrue(cluster.downloadedOffsets.isEmpty())
        assertTrue(cdn.servedOffsets.size < ((size + DOWNLOAD_PART_SIZE - 1) / DOWNLOAD_PART_SIZE).toInt(), "cdn parts: ${cdn.servedOffsets.size}")
        assertTrue(cdn.servedOffsets.sorted().zipWithNext().any { (a, b) -> b - a == MAX_DOWNLOAD_PART_SIZE.toLong() }, "no 1 mb part")
    }

    @Test
    fun idleCdnSessionsAreClosedAndKeepTheirKey() = test(fileSessionIdleMillis = 500) { cluster, client ->
        val cdn = cluster.enableCdn()
        val size = cluster.fileBytes.size.toLong()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        // one session per lane; one whose parts were done may already be idle and closed, so the open ones are no measure
        assertEquals(4, cdn.server.events.count { it == "new_session_created" })
        // half a second without calls closes the cdn sessions too
        while (cdn.server.openConnections() > 0) delay(50)
        // the next download connects again on the key it made before
        cdn.servedOffsets.clear()
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        assertEquals(((size + DOWNLOAD_PART_SIZE - 1) / DOWNLOAD_PART_SIZE).toInt(), cdn.servedOffsets.size)
        assertEquals(1, cdn.server.events.count { it == "req_pq_multi" })
    }

    @Test
    fun missingCdnPartsAreReuploadedByTheMasterDc() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        cdn.missingRanges += 5L * FakeCdn.HASH_RANGE
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertEquals(1, cdn.reuploads.get())
        assertTrue(cluster.downloadedOffsets.isEmpty())
    }

    @Test
    fun partsMissingOnTheCdnTogetherShareOneReupload() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        // the cdn lost the whole file: every part in flight meets upload.cdnFileReuploadNeeded
        cdn.missingRanges += (0 until cluster.fileBytes.size step FakeCdn.HASH_RANGE).map { it.toLong() }
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        // one reupload on the master's main session brought the file back for all of them
        assertEquals(1, cdn.reuploads.get())
        assertTrue(cluster.downloadedOffsets.isEmpty())
    }

    @Test
    fun anOversizedCdnRequestTokenIsRefused() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        cdn.missingRanges += 0L
        cdn.requestTokenSize = CdnDownload.MAX_REQUEST_TOKEN_BYTES + 1
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        // the token never went to the master dc's main session; the download went on there instead
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertEquals(0, cdn.reuploads.get())
        assertEquals(null, cluster.dc(2).executions[ReuploadCdnFile.CONSTRUCTOR_ID])
        assertTrue(0L in cluster.downloadedOffsets)
    }

    @Test
    fun aPartLongerThanAskedForOrShortBeforeTheEndIsRefused() = test { cluster, client ->
        val size = cluster.fileBytes.size.toLong()
        var longAt = 2L * DOWNLOAD_PART_SIZE
        var shortAt = -1L
        cluster.dc(2).rpc.on(GetFile.CONSTRUCTOR_ID) { request ->
            val call = GetFile.decode(request)
            val start = call.offset.toInt()
            val extra = when (call.offset) {
                longAt -> 4096
                shortAt -> -4096
                else -> 0
            }
            FakeAnswer.Result(UploadFile(FilePartial, 0, cluster.fileBytes.copyOfRange(start, minOf(start + call.limit + extra, size.toInt()))))
        }
        val long = assertFailsWith<MtProtoException> { client.downloadFile(location, dcId = 2, size = size).toList() }
        assertTrue("longer than" in long.message.orEmpty(), long.message)
        longAt = -1L
        shortAt = 3L * DOWNLOAD_PART_SIZE
        val short = assertFailsWith<MtProtoException> { client.downloadFile(location, dcId = 2, size = size).toList() }
        assertTrue("ends before" in short.message.orEmpty(), short.message)
        // without a size a short part is the end of the file, as before
        assertEquals(shortAt + DOWNLOAD_PART_SIZE - 4096, client.downloadFile(location, dcId = 2).toList().last().downloaded)
    }

    @Test
    fun tamperedCdnPartsAreRejected() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        val tampered = 2L * DOWNLOAD_PART_SIZE
        cdn.tamperedOffsets += tampered
        val parts = client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
        // the tampered bytes were never emitted: the part and the rest came from the master dc
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertTrue(tampered in cdn.servedOffsets)
        assertTrue(tampered in cluster.downloadedOffsets)
    }

    @Test
    fun anExpiredCdnTokenMovesTheDownloadToTheMasterDc() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        val size = cluster.fileBytes.size.toLong()
        // the parts after the first wait on the cdn until the token expired: they meet FILE_TOKEN_INVALID however late the
        // first part reaches the collector
        val held = (DOWNLOAD_PART_SIZE.toLong() until size step DOWNLOAD_PART_SIZE.toLong()).associateWith { CompletableDeferred<Unit>() }
        cdn.heldOffsets += held
        val parts = client.downloadFile(location, dcId = 2, size = size)
            .onEach {
                if (it.offset == 0L) {
                    cdn.expireFileToken()
                    held.values.forEach { part -> part.complete(Unit) }
                }
            }
            .toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertTrue(cluster.downloadedOffsets.isNotEmpty())
    }

    @Test
    fun aCdnThatNeverAnswersMovesTheDownloadToTheMasterDc() = test { cluster, client ->
        val cdn = cluster.enableCdn()
        val size = cluster.fileBytes.size.toLong()
        // a first download makes the cdn's key and sessions, so the deadline below covers the unanswered calls alone
        assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().joined())
        val asked = cdn.server.executions[GetCdnFile.CONSTRUCTOR_ID] ?: 0
        cdn.servedOffsets.clear()
        // from now on upload.getCdnFile is never answered
        cdn.server.rpc.on(GetCdnFile.CONSTRUCTOR_ID) { awaitCancellation() }
        client.cdnConnections().callTimeoutMillis = 2_000
        // without a deadline the download waited for the cdn for good
        val parts = client.downloadFile(location, dcId = 2, size = size).toList()
        assertContentEquals(cluster.fileBytes, parts.joined())
        assertTrue((cdn.server.executions[GetCdnFile.CONSTRUCTOR_ID] ?: 0) > asked)
        assertTrue(cdn.servedOffsets.isEmpty())
        assertEquals(((size + DOWNLOAD_PART_SIZE - 1) / DOWNLOAD_PART_SIZE).toInt(), cluster.downloadedOffsets.distinct().size)
    }

    @Test
    fun theServerRejectsRangesThatBreakTheRules() = test { _, client ->
        suspend fun error(offset: Long, limit: Int, precise: Boolean = false) =
            assertFailsWith<RpcException> { client.invokeOn(2, GetFile(precise = precise, location = location, offset = offset, limit = limit)) }.errorMessage
        assertEquals("OFFSET_INVALID", error(1024, 4096))
        assertEquals("LIMIT_INVALID", error(0, 3 * 4096))
        // a part may not cross a 1 mb boundary
        assertEquals("LIMIT_INVALID", error(1024L * 1024 - 4096, 2 * 4096))
        assertEquals("LIMIT_INVALID", error(0, 2 * 1024 * 1024, precise = true))
        assertEquals(1024, client.invokeOn(2, GetFile(precise = true, location = location, offset = 1024, limit = 1024)).let {
            (it as cn.ellerotta.ktproto.api.types.upload.File).bytes.size
        })
    }

    private fun List<FilePart>.assembled(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var at = first().offset
        forEach { part ->
            assertEquals(at, part.offset, "parts follow each other without a gap or an overlap")
            out.write(part.bytes)
            at += part.bytes.size
        }
        return out.toByteArray()
    }

    @Test
    fun aBigFileComesInLargePartsOverFourSessionsAtOnce() = test(fileSize = BIG_FILE) { cluster, client ->
        // the first part of each download session waits on the server until all four are being answered at once
        val firstOfEach = List(4) { it.toLong() * DOWNLOAD_PART_SIZE }.associateWith { CompletableDeferred<Unit>() }
        cluster.heldDownloadOffsets += firstOfEach
        launch {
            while (cluster.maxActiveDownloads.get() < 4) delay(10)
            firstOfEach.values.forEach { it.complete(Unit) }
        }
        val size = cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(location, dcId = 2, size = size).toList()
        assertContentEquals(cluster.fileBytes, parts.assembled())
        assertEquals(size, parts.last().downloaded)
        // small parts first; once they came fast enough, 512 kb and 1 mb parts, each from a boundary of its size on
        assertEquals(DOWNLOAD_PART_SIZE, cluster.downloadedLimits.first())
        val large = cluster.downloadedOffsets.zip(cluster.downloadedLimits).filter { it.second > DOWNLOAD_PART_SIZE }
        assertTrue(large.size >= 8, "large parts: ${large.size}")
        assertTrue(large.all { (offset, limit) -> offset % limit == 0L && MAX_DOWNLOAD_PART_SIZE % limit == 0 })
        // the parts took turns on the four download sessions of the dc, which the server answered at the same time
        assertEquals(4, cluster.downloadSessions.size)
        assertTrue(cluster.maxActiveDownloads.get() >= 4, "parts answered at once: ${cluster.maxActiveDownloads.get()}")
        // every byte was asked for once: the parts asked for tile the file
        var end = 0L
        cluster.downloadedOffsets.zip(cluster.downloadedLimits).sortedBy { it.first }.forEach { (offset, limit) ->
            assertEquals(end, offset)
            end = offset + limit
        }
        assertTrue(end in size until size + MAX_DOWNLOAD_PART_SIZE)
    }

    @Test
    fun aBigDownloadThatFailsOnTheWayStillAssemblesTheFile() = test(fileSize = BIG_FILE) { cluster, client ->
        cluster.downloadPartDelayMillis = 60
        val mb = 1024L * 1024
        cluster.failDownloadOffsetsOnce += 4 * mb
        cluster.downloadPartErrors[6 * mb] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(-503, "Timeout"), FakeAnswer.Error(420, "FLOOD_WAIT_1")))
        cluster.downloadPartErrors[9 * mb] = ConcurrentLinkedQueue(listOf(FakeAnswer.Error(500, "INTERNAL")))
        val size = cluster.fileBytes.size.toLong()
        // the connections break while the 3 mb part waits on the server, and the file reference expires while the 9 mb part
        // does, so both meet the download in the middle however fast the parts before them came
        val atThree = CompletableDeferred<Unit>()
        val atNine = CompletableDeferred<Unit>()
        cluster.heldDownloadOffsets[3 * mb] = atThree
        cluster.heldDownloadOffsets[9 * mb] = atNine
        launch {
            while (3 * mb in cluster.heldDownloadOffsets) delay(10)
            cluster.dc(2).dropConnections()
            atThree.complete(Unit)
        }
        launch {
            while (9 * mb in cluster.heldDownloadOffsets) delay(10)
            cluster.expireFileReference()
            atNine.complete(Unit)
        }
        val parts = client.downloadFile(location, dcId = 2, size = size, refresh = {
            InputDocumentFileLocation(FakeCluster.FILE_ID, 1, cluster.fileReference, "")
        }).toList()
        assertContentEquals(cluster.fileBytes, parts.assembled())
        assertTrue(cluster.failDownloadOffsetsOnce.isEmpty())
        assertTrue(cluster.downloadPartErrors.values.all { it.isEmpty() })
    }

    @Test
    fun aSlowPartDoesNotHoldUpThePartsAfterIt() = test(fileSize = BIG_FILE) { cluster, client ->
        // the first part waits on the server, like a part caught in a stalled tcp stream
        val first = CompletableDeferred<Unit>()
        cluster.heldDownloadOffsets[0L] = first
        val size = cluster.fileBytes.size.toLong()
        val download = async { client.downloadFile(location, dcId = 2, size = size).toList() }
        // the other parts go on past the stalled one, on the other sessions, instead of waiting with 7 of 8 parts done
        val passed = withTimeoutOrNull(30_000) { while (cluster.downloadedOffsets.count { it != 0L } <= MAX_PARALLEL_DOWNLOADS) delay(10) }
        first.complete(Unit)
        assertNotNull(passed, "parts answered past the stalled first one: ${cluster.downloadedOffsets.size}")
        assertContentEquals(cluster.fileBytes, download.await().assembled())
    }

    @Test
    fun theDownloadPaceGrowsThePartsWithTheRateAndShrinksThemBelowAQuarter() {
        var now = 0L
        val pace = DownloadPace(now = { now })
        val ms = 1_000_000L
        // 128 kb every 200 ms is 640 kb/s: small parts
        repeat(5) {
            pace.arrived(DOWNLOAD_PART_SIZE)
            now += 200 * ms
        }
        assertEquals(DOWNLOAD_PART_SIZE, pace.partSize)
        // 128 kb every 100 ms is 1.25 mb/s: 512 kb parts once the window holds only them
        repeat(25) {
            pace.arrived(DOWNLOAD_PART_SIZE)
            now += 100 * ms
        }
        assertEquals(LARGE_DOWNLOAD_PART_SIZE, pace.partSize)
        // 512 kb every 200 ms is 2.5 mb/s: 1 mb parts, asked for only at 1 mb boundaries
        repeat(15) {
            now += 200 * ms
            pace.arrived(LARGE_DOWNLOAD_PART_SIZE)
        }
        assertEquals(MAX_DOWNLOAD_PART_SIZE, pace.partSize)
        assertEquals(listOf(DOWNLOAD_PART_SIZE, LARGE_DOWNLOAD_PART_SIZE, MAX_DOWNLOAD_PART_SIZE), listOf(1L, 4L, 8L).map { pace.limitAt(it * DOWNLOAD_PART_SIZE) })
        // 128 kb every 300 ms is 427 kb/s: below a quarter of 2 mb/s, above a quarter of 1 mb/s, so 512 kb parts
        repeat(10) {
            now += 300 * ms
            pace.arrived(DOWNLOAD_PART_SIZE)
        }
        assertEquals(LARGE_DOWNLOAD_PART_SIZE, pace.partSize)
        // 128 kb every second is 128 kb/s: small again
        repeat(6) {
            now += 1_000 * ms
            pace.arrived(DOWNLOAD_PART_SIZE)
        }
        assertEquals(DOWNLOAD_PART_SIZE, pace.partSize)
    }

    @Test
    fun aBigFileJudgesItsPaceFromItsFirstPart() {
        // 1 mb in flight answered after 400 ms is 2.5 mb/s: 1 mb parts after one round trip, not after half a second of small ones
        val early = DownloadPace(early = true, now = { 0L })
        early.arrived(DOWNLOAD_PART_SIZE, inFlight = 1024L * 1024, latency = 400_000_000L)
        assertEquals(MAX_DOWNLOAD_PART_SIZE, early.partSize)
        // a small file waits for half a second of parts, so it keeps the part sizes it always had
        val late = DownloadPace(now = { 0L })
        late.arrived(DOWNLOAD_PART_SIZE, inFlight = 1024L * 1024, latency = 400_000_000L)
        assertEquals(DOWNLOAD_PART_SIZE, late.partSize)
        // 1 mb in flight answered after 10 s, a slow link shared by the four sessions, keeps small parts
        val slow = DownloadPace(early = true, now = { 0L })
        slow.arrived(DOWNLOAD_PART_SIZE, inFlight = 1024L * 1024, latency = 10_000_000_000L)
        assertEquals(DOWNLOAD_PART_SIZE, slow.partSize)
    }

    @Test
    fun anUnthrottledDownloadAsksForOneMbPartsOverEightSessions() = test(fileSize = HUGE_FILE) { cluster, client ->
        client.setTransferOptions(TransferOptions(unthrottled = true))
        cluster.downloadPartDelayMillis = 300
        val size = cluster.fileBytes.size.toLong()
        // the caller's parallel does not hold an unthrottled download back
        val parts = client.downloadFile(location, dcId = 2, size = size, parallel = 2).toList()
        assertContentEquals(cluster.fileBytes, parts.assembled())
        // small parts first, so the beginning of the file is there at once, 1 mb ones as soon as the link proved fast, each
        // within the rules of upload.getFile
        val asked = parts.dropLast(1)
        assertEquals(DOWNLOAD_PART_SIZE, asked.first().bytes.size)
        assertTrue(asked.all { it.offset % it.bytes.size == 0L }, "a part off its boundary")
        assertTrue(asked.filter { it.offset >= 8L * MAX_DOWNLOAD_PART_SIZE }.all { it.bytes.size == MAX_DOWNLOAD_PART_SIZE }, "parts under 1 mb past 8 mb")
        // once the first answers told how fast the dc's answers come, eight download sessions answered at once (the fake server
        // answers one call of a connection at a time), and more parts in flight than a throttled download's eight
        assertEquals(UNTHROTTLED_FILE_SESSIONS, cluster.downloadSessions.size)
        assertEquals(UNTHROTTLED_FILE_SESSIONS, cluster.maxActiveDownloads.get())
        assertTrue(parts.maxOf { it.inFlight } > MAX_PARALLEL_DOWNLOADS, "parts in flight: ${parts.maxOf { it.inFlight }}")
    }

    @Test
    fun anUnthrottledDownloadKeepsTheOffsetRulesWhenResumedAndWithoutASize() = test(fileSize = BIG_FILE) { cluster, client ->
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val size = cluster.fileBytes.size.toLong()
        val mb = 1024L * 1024
        // resumed at 1.5 mb: small parts first, then each from the next boundary of its size, so none crosses a 1 mb one (the
        // fake server refuses such a range like telegram), 1 mb parts at the end
        val resumed = client.downloadFile(location, dcId = 2, size = size, offset = 3 * mb / 2).toList()
        assertContentEquals(cluster.fileBytes.copyOfRange((3 * mb / 2).toInt(), size.toInt()), resumed.assembled())
        val asked = cluster.downloadedOffsets.zip(cluster.downloadedLimits)
        assertTrue(asked.all { (at, limit) -> at % limit == 0L }, "$asked")
        assertEquals(DOWNLOAD_PART_SIZE, asked.minBy { it.first }.second)
        assertEquals(MAX_DOWNLOAD_PART_SIZE, asked.maxBy { it.first }.second)
        // without a size the parts still go one at a time, 1 mb each, until the short one
        cluster.downloadedLimits.clear()
        val unknown = client.downloadFile(location, dcId = 2).toList()
        assertContentEquals(cluster.fileBytes, unknown.assembled())
        assertEquals(setOf(MAX_DOWNLOAD_PART_SIZE), cluster.downloadedLimits.toSet())
        // switched back, a download starts with small parts again
        client.setTransferOptions(TransferOptions())
        cluster.downloadedLimits.clear()
        client.downloadFile(location, dcId = 2, size = size).toList()
        assertEquals(DOWNLOAD_PART_SIZE, cluster.downloadedLimits.first())
    }

    @Test
    fun anUnthrottledPaceGrowsWithWhatEachPartAloneShows() {
        val ms = 1_000_000L
        val asked = 16L * DOWNLOAD_PART_SIZE
        // 128 kb after 50 ms: the link carries 2.5 mb/s at least, 1 mb parts at once
        val fast = DownloadPace(now = { 0L }, alone = true)
        assertEquals(DOWNLOAD_PART_SIZE, fast.partSize)
        fast.arrived(DOWNLOAD_PART_SIZE, inFlight = asked, latency = 50 * ms)
        assertEquals(MAX_DOWNLOAD_PART_SIZE, fast.partSize)
        // the parts that waited for their place took longer and say nothing against it
        fast.arrived(DOWNLOAD_PART_SIZE, inFlight = asked, latency = 900 * ms)
        assertEquals(MAX_DOWNLOAD_PART_SIZE, fast.partSize)
        // 128 kb after 0.6 s, a 2 mbit/s vpn, with fourteen parts still waiting for their place: small parts, though the bytes
        // asked for over that time look like 3 mb/s
        var now = 0L
        val slow = DownloadPace(now = { now }, alone = true)
        repeat(8) {
            slow.arrived(DOWNLOAD_PART_SIZE, inFlight = asked, latency = 600 * ms)
            assertEquals(DOWNLOAD_PART_SIZE, slow.partSize)
            now += 520 * ms
        }
        // a far but fast dc, a 0.3 s round trip: half a second of parts tells
        now = 0L
        val far = DownloadPace(now = { now }, alone = true)
        repeat(3) {
            repeat(8) { far.arrived(DOWNLOAD_PART_SIZE, inFlight = asked, latency = 300 * ms) }
            now += 300 * ms
        }
        assertEquals(MAX_DOWNLOAD_PART_SIZE, far.partSize)
    }

    @Test
    fun aPartOfAStoppedDownloadKeepsItsPlaceUntilItsAnswerCame() = test(fileSize = 400_000) { cluster, client ->
        // a tile scrolled away stops its picture while the call is out: the dc sends the answer all the same, so a picture asked
        // for next goes once it came, not on top of it on the link
        val held = CompletableDeferred<Unit>()
        cluster.heldDownloadOffsets[0L] = held
        val stopped = launch { client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).collect {} }
        while (cluster.heldDownloadOffsets.isNotEmpty()) delay(10)
        stopped.cancelAndJoin()
        val next = kotlin.random.Random(9).nextBytes(100_000)
        cluster.extraFiles[8L] = next
        val asked = async { client.downloadFile(InputDocumentFileLocation(8L, 1, byteArrayOf(), ""), dcId = 2, size = next.size.toLong()).toList().joined() }
        delay(500)
        assertFalse(asked.isCompleted, "the next picture went out on top of the stopped one's answer")
        held.complete(Unit)
        assertContentEquals(next, withTimeout(3_000) { asked.await() })
    }

    @Test
    fun aFileFetchedAheadAsksForSmallPartsAlsoWithoutSpeedLimits() = test(fileSize = 2 * 1024 * 1024 + 77_777) { cluster, client ->
        // the debug switch that lifts the client's limits must not give a file fetched ahead 1 mb parts: two of them in flight
        // were 8 s of a 2 mbit/s link ahead of every picture a screen asked for
        client.setTransferOptions(TransferOptions(unthrottled = true))
        val size = cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(location, dcId = 2, size = size, priority = DownloadPriority.Low).toList()
        assertContentEquals(cluster.fileBytes, parts.assembled())
        assertEquals(setOf(DOWNLOAD_PART_SIZE), cluster.downloadedLimits.toSet())
    }

    private companion object {
        const val BIG_FILE = 12 * 1024 * 1024 + 77_777
        const val HUGE_FILE = 30 * 1024 * 1024 + 77_777
    }
}

/** a dispatcher of one thread that runs the coroutine dispatched last first, as a busy pool may start coroutines in any order */
private class NewestFirst : CoroutineDispatcher(), Closeable {
    private val tasks = LinkedBlockingDeque<Runnable>()
    private val runner = thread(isDaemon = true, name = "newest first") {
        try {
            while (true) tasks.takeLast().run()
        } catch (_: InterruptedException) {
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) = tasks.putLast(block)

    override fun close() = runner.interrupt()
}
