package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.ExportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.NearestDc
import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.api.types.UpdatesTooLong
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.LoggedOut
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.auth.SentCodeSuccess
import cn.ellerotta.ktproto.session.AuthKeyExchangeException
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.MtProtoSession
import cn.ellerotta.ktproto.session.ProtocolLogger
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionClosedException
import cn.ellerotta.ktproto.session.SessionState
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeRpcHandler
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TelegramClientTest {
    private fun config(cluster: FakeCluster, storage: SessionStorage = InMemorySessionStorage(), defaultDc: Int = 2) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        defaultDcId = defaultDc,
        storage = storage,
        session = cn.ellerotta.ktproto.session.SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
    )

    private fun test(dcs: Int = 2, block: suspend CoroutineScope.(FakeCluster) -> Unit) = runBlocking {
        FakeCluster(dcs).use { cluster -> withTimeout(90_000) { block(cluster) } }
    }

    private suspend fun TelegramClient.login(phone: String): User {
        val sent = invoke(SendCode(phone, config.apiId, config.apiHash, CodeSettings()))
        assertIs<SentCode>(sent)
        val code = phone[5].toString().repeat(5)
        val authorization = invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = code))
        return assertIs<User>((authorization as cn.ellerotta.ktproto.api.types.auth.Authorization).user)
    }

    @Test
    fun connectFetchesConfigAndWrapsTheFirstCall() = test { cluster ->
        val client = TelegramClient(config(cluster))
        val config = client.connect()
        assertEquals(2, config.thisDc)
        assertEquals(ClientState.Ready, client.state.value)
        assertTrue(cluster.dc(2).events.contains("initConnection 12345"))
        assertTrue(cluster.dc(2).events.contains("invokeWithLayer ${cn.ellerotta.ktproto.api.LAYER}"))
        // the dc list now comes from help.getConfig
        assertEquals(setOf(1, 2), client.dcs.map { it.id }.toSet())
        // later calls are not wrapped again
        client.invoke(GetNearestDc)
        assertEquals(1, cluster.dc(2).events.count { it.startsWith("initConnection") })
        client.close()
        assertEquals(ClientState.Closed, client.state.value)
    }

    @Test
    fun anExpiredConfigIsFetchedAgainWithoutAnyCall() = test { cluster ->
        val dc = cluster.dc(2)
        dc.configSeconds = 1
        val client = TelegramClient(config(cluster))
        client.connect()
        fun configs() = dc.executions[GetConfig.CONSTRUCTOR_ID] ?: 0
        // no call and no new session: the timer fetches it each time it expires
        val first = configs()
        withTimeout(10_000) { while (configs() < first + 2) delay(50) }
        // a disconnected client fetches nothing, connect starts the timer again
        client.disconnect()
        // a fetch sent just before still counts: the server's connection ends after it
        while (dc.openConnections() > 0) delay(20)
        val offline = configs()
        delay(2_500)
        assertEquals(offline, configs())
        client.connect()
        withTimeout(10_000) { while (configs() < offline + 2) delay(50) }
        client.close()
    }

    @Test
    fun aConfigLivesASecondToADayWhateverItsExpires() = test { cluster ->
        val dc = cluster.dc(2)
        // before, an `expires` years after `date` kept the server's dc list and limits for good
        val lifetimes = listOf(3600 to 3600L, 30 * 86_400 to 86_400L, Int.MAX_VALUE / 2 to 86_400L, 0 to 1L, -60 to 1L)
        for ((seconds, lifetime) in lifetimes) {
            dc.configSeconds = seconds
            assertEquals(lifetime, FakeRpcHandler.fakeConfig(dc).lifetimeSeconds(), "expires $seconds s after date")
        }
    }

    @Test
    fun aServerClockBehindTheDeviceFetchesTheConfigOnce() = test { cluster ->
        val dc = cluster.dc(2)
        // the config of a server two hours behind expired an hour ago by the device's clock: it was fetched every second
        dc.clockOffsetSeconds = -7200
        val client = TelegramClient(config(cluster))
        client.connect()
        delay(3_000)
        assertEquals(1, dc.executions[GetConfig.CONSTRUCTOR_ID])
        client.close()
    }

    @Test
    fun theTimeOffsetIsTheHomeSessionsAndZeroBeforeOne() = test { cluster ->
        // the home dc's clock 90 s ahead of the device's
        cluster.dc(2).clockOffsetSeconds = 90
        val client = TelegramClient(config(cluster))
        assertEquals(0L, client.timeOffsetMillis)
        client.connect()
        assertTrue(abs(client.timeOffsetMillis - 90_000) < 5_000, "offset ${client.timeOffsetMillis}")
        client.invoke(GetNearestDc)
        assertTrue(abs(client.timeOffsetMillis - 90_000) < 5_000, "offset ${client.timeOffsetMillis} after an answer")
        // kept while the client has no session
        client.disconnect()
        withTimeout(10_000) { while (cluster.dc(2).openConnections() > 0) delay(20) }
        assertTrue(abs(client.timeOffsetMillis - 90_000) < 5_000, "offset ${client.timeOffsetMillis} after the disconnect")
        client.close()
    }

    @Test
    fun aCallWaitsWhileTheNetworkIsCutAndGoesOutOnceItIsBack() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        client.invoke(GetNearestDc)
        val accepted = cluster.connectionsAccepted()
        cluster.cut()
        // idle, with no call out: the client sees its connection go, and its attempts (a second apart) never make it ready
        withTimeout(10_000) { client.state.first { it != ClientState.Ready } }
        val readyAgain = async { withTimeoutOrNull(3_000) { client.state.first { it == ClientState.Ready } } }
        val call = async { client.invoke(GetNearestDc) }
        assertNull(readyAgain.await(), "ready while the network is cut")
        assertTrue(call.isActive, "answered while every connection is refused")
        assertEquals(accepted, cluster.connectionsAccepted(), "a connection accepted while the network is cut")
        cluster.restore()
        assertEquals(2, withTimeout(20_000) { call.await() }.thisDc)
        client.close()
    }

    @Test
    fun disconnectDuringConnectFailsItAndAWaitingCallGoesOutAfterTheNextConnect() = test { cluster ->
        // a first connect without a stored config waits for help.getConfig, which the test holds up
        val client = TelegramClient(config(cluster))
        val gate = CompletableDeferred<Unit>()
        cluster.dc(2).rpc.on(GetConfig.CONSTRUCTOR_ID) {
            gate.await()
            FakeAnswer.Error(400, "LATE")
        }
        val connecting = async { runCatching { client.connect() } }
        withTimeout(10_000) { while (cluster.dc(2).executions[GetConfig.CONSTRUCTOR_ID] != 1) delay(20) }
        client.disconnect()
        assertIs<SessionClosedException>(withTimeout(10_000) { connecting.await() }.exceptionOrNull())
        val waiting = async { client.invoke(GetNearestDc) }
        delay(300)
        assertTrue(waiting.isActive, "a call waits while the client is offline")
        gate.complete(Unit)
        assertEquals("LATE", assertFailsWith<RpcException> { client.connect() }.errorMessage)
        assertEquals(2, withTimeout(10_000) { waiting.await() }.thisDc)
        client.close()
    }

    @Test
    fun aSessionOpenedAsTheClientDisconnectsIsNotWatchedAfterwards() = test { cluster ->
        val client = TelegramClient(config(cluster))
        val opened = CompletableDeferred<MtProtoSession>()
        // the disconnect comes once the home session joined the open sessions, before connect gets it
        client.sessionOpened = { session -> if (opened.complete(session)) client.disconnect() }
        assertIs<SessionClosedException>(runCatching { client.connect() }.exceptionOrNull())
        val session = opened.await()
        withTimeout(10_000) { session.state.first { it == SessionState.Closed } }
        // its watcher and the following of its pushes start together: a follow after the disconnect is a watcher it left
        assertNull(session.onUnhandled, "the disconnect left the closed session watched")
        client.close()
    }

    @Test
    fun aNewHomeDcsSessionClosedAsTheClientDisconnectsIsNotFollowed() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        val found = CompletableDeferred<MtProtoSession>()
        // the phone migrates to dc 1; the disconnect comes once the client found dc 1's main session, before it goes on
        client.newHomeFound = { session -> if (found.complete(session)) client.disconnect() }
        assertIs<SentCode>(client.invoke(SendCode("9996611234", client.config.apiId, client.config.apiHash, CodeSettings())))
        assertEquals(1, client.homeDcId)
        val session = found.await()
        withTimeout(10_000) { session.state.first { it == SessionState.Closed } }
        assertNull(session.onUnhandled, "the disconnect left the closed session of the new home dc followed")
        client.close()
    }

    @Test
    fun aCallHandedTheClientOnAThreadThatRunsNothingHoldsUpNoClose() = test { cluster ->
        // journal 0236: an app's test closed its client from the main thread, which runs nothing else until the close returns.
        // a read asked again on that thread waited for the client's lock behind a call on another thread; the lock went to it
        // as that call let go, it never ran to give it back, and the close waited behind it for good
        val loading = CompletableDeferred<Unit>()
        val inLoad = CompletableDeferred<Unit>()
        val storage = object : SessionStorage by InMemorySessionStorage() {
            override suspend fun load(): StoredSession? {
                inLoad.complete(Unit)
                loading.await()
                return null
            }
        }
        val client = TelegramClient(config(cluster, storage))
        // the first call holds the client up while the stored session loads
        val first = launch(Dispatchers.Default) { runCatching { client.connect() } }
        inLoad.await()
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { blocked ->
            // the second waits for it from a thread that blocks next, as the main thread does in a close
            val gate = CountDownLatch(1)
            blocked.executor.execute { gate.await() }
            val second = CoroutineScope(blocked).launch(start = CoroutineStart.UNDISPATCHED) { runCatching { client.connect() } }
            loading.complete(Unit)
            val closed = withTimeoutOrNull(10_000) { client.close() } != null
            gate.countDown()
            second.join()
            first.join()
            client.close()
            assertTrue(closed, "the close waited for a call whose thread ran nothing")
        }
    }

    @Test
    fun aCloseEndsWhileAnotherSaveOfTheSessionDoesNot() = test { cluster ->
        // a save that does not end (a busy key store, or one whose turn went to a caller that never runs again) holds up the
        // saves after it, not the close: the close leaves out the save it would make
        val saving = CompletableDeferred<Unit>()
        val inSave = CompletableDeferred<Unit>()
        val held = AtomicBoolean()
        val kept = InMemorySessionStorage(keepsTemporaryKeys = true)
        val storage = object : SessionStorage by kept {
            override suspend fun save(session: StoredSession) {
                if (held.get()) {
                    inSave.complete(Unit)
                    saving.await()
                }
                kept.save(session)
            }
        }
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        client.login("9996621234")
        // the main session's temporary key is not stored, so the close keeps it, a change it saves
        client.amendSession { it.copy(temporaryKeys = emptyMap()) }
        held.set(true)
        val stuck = launch(Dispatchers.Default) { client.setPushSecret(ByteArray(32)) }
        inSave.await()
        val closed = withTimeoutOrNull(10_000) { client.close() } != null
        saving.complete(Unit)
        stuck.join()
        assertTrue(closed, "the close waited for a save that did not end")
    }

    @Test
    fun aStorageThatTakesNoWriteEndsNoLoginAndGetsItOnceItDoes() = test { cluster ->
        // a phone whose disk is full (journal 0279)
        val full = AtomicBoolean(true)
        val kept = InMemorySessionStorage(keepsTemporaryKeys = true)
        val storage = object : SessionStorage by kept {
            override suspend fun save(session: StoredSession) {
                if (full.get()) throw IOException("No space left on device")
                kept.save(session)
            }
        }
        val client = TelegramClient(config(cluster, storage))
        // the new auth key, its salts, the config and the login all fail to save
        client.connect()
        val user = client.login("9996625555")
        assertEquals(user.id, client.userId)
        assertEquals(user.id, (client.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id)
        assertNull(kept.load(), "nothing was written while the disk was full")
        full.set(false)
        // nothing else changes the session: it is saved again by itself
        withTimeout(20_000) { while (kept.load()?.userId != user.id) delay(50) }
        client.close()
        val next = TelegramClient(config(cluster, storage))
        next.connect()
        assertEquals(user.id, (next.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id, "the login lasts to the next start")
        next.close()
    }

    @Test
    fun aCloseSavesWhatTheStorageRefusedBefore() = test { cluster ->
        val full = AtomicBoolean(true)
        val kept = InMemorySessionStorage()
        val storage = object : SessionStorage by kept {
            override suspend fun save(session: StoredSession) {
                if (full.get()) throw IOException("No space left on device")
                kept.save(session)
            }
        }
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val user = client.login("9996625555")
        full.set(false)
        client.close()
        assertEquals(user.id, kept.load()?.userId)
    }

    @Test
    fun theNextStartGoesOnWithTheStoredTemporaryKeyAndConfig() = test { cluster ->
        val storage = InMemorySessionStorage(keepsTemporaryKeys = true)
        val first = TelegramClient(config(cluster, storage))
        first.connect()
        val user = first.login("9996625555")
        // the process dies without closing anything: only what the storage held then goes on. a process that died holds no
        // main session, so the first client closes here and the storage is put back as it was
        val held = assertNotNull(storage.load())
        first.close()
        storage.save(held)
        val home = cluster.dc(2)
        val mark = home.events.size
        val configs = home.executions.getValue(GetConfig.CONSTRUCTOR_ID)
        val second = TelegramClient(config(cluster, storage))
        second.connect()
        assertEquals(configs, home.executions.getValue(GetConfig.CONSTRUCTOR_ID), "connect returned the stored config without asking")
        assertEquals(user.id, (second.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id)
        // no round trip before the first call: no key exchange, no binding, no salt correction, no
        // help.getConfig; initConnection goes along with the call (https://core.telegram.org/api/invoking)
        val after = home.events.drop(mark)
        assertTrue(after.none { it.startsWith("req_pq_multi") }, "no key exchange: $after")
        assertTrue(after.none { it.startsWith("bound temporary key") }, "no binding: $after")
        assertTrue(after.none { it.startsWith("bad_server_salt") }, "the stored salt is current: $after")
        assertTrue(after.any { it.startsWith("initConnection") }, "the first call carries initConnection: $after")
        assertEquals(configs, home.executions.getValue(GetConfig.CONSTRUCTOR_ID))
        second.close()
    }

    @Test
    fun expiredAndOverlongTemporaryKeysAreNeitherUsedNorWritten() = test { cluster ->
        val storage = InMemorySessionStorage(keepsTemporaryKeys = true)
        val first = TelegramClient(config(cluster, storage))
        first.connect()
        first.login("9996625555")
        first.close()
        val saved = assertNotNull(storage.load())
        val (dc, key) = saved.temporaryKeys.entries.single()
        val now = System.currentTimeMillis()
        fun expiring(at: Long) = StoredTemporaryKey(key.permanentKeyId, key.key, at, at - 3_600_000, key.bindExpiresAt, key.salts)
        // made under a clock 10 days ahead, and one that expired
        storage.save(saved.copy(temporaryKeys = mapOf(dc to expiring(now + 10L * 86_400_000), 99 to expiring(now - 1_000))))
        val mark = cluster.dc(2).events.size
        val second = TelegramClient(config(cluster, storage))
        second.connect()
        second.invoke(GetUsers(listOf(InputUserSelf)))
        assertTrue(cluster.dc(2).events.drop(mark).any { it == "req_pq_multi" }, "the overlong key was not used")
        while (assertNotNull(storage.load()).temporaryKeys[dc]?.key?.contentEquals(key.key) != false) delay(20)
        val written = assertNotNull(storage.load()).temporaryKeys
        assertNull(written[99], "the expired key left the storage")
        assertTrue(written.values.all { it.expiresAtMillis - System.currentTimeMillis() <= 86_400_000L + 60_000 }, "only keys within their lifetime are written")
        second.close()
    }

    @Test
    fun aStorageThatDoesNotKeepTemporaryKeysGetsNone() = test { cluster ->
        val saves = CopyOnWriteArrayList<StoredSession>()
        val storage = object : SessionStorage {
            @Volatile var session: StoredSession? = null

            override suspend fun load(): StoredSession? = session

            override suspend fun save(session: StoredSession) {
                this.session = session
                saves += session
            }

            override suspend fun clear() {
                session = null
            }
        }
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        client.login("9996625555")
        client.invoke(GetUsers(listOf(InputUserSelf)))
        client.close()
        assertTrue(saves.isNotEmpty())
        assertTrue(saves.all { it.temporaryKeys.isEmpty() }, "a custom storage did not opt in")
    }

    @Test
    fun aStoredTemporaryKeyTheServerLostIsReplaced() = test { cluster ->
        val storage = InMemorySessionStorage(keepsTemporaryKeys = true)
        val first = TelegramClient(config(cluster, storage))
        first.connect()
        val user = first.login("9996625555")
        first.close()
        val stored = assertNotNull(storage.load()).temporaryKeys.values.single()
        // the server restarted: its temporary keys are gone (https://core.telegram.org/api/pfs)
        cluster.dc(2).forgetTemporaryKeys()
        val second = TelegramClient(config(cluster, storage))
        second.connect()
        assertEquals(user.id, (second.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id)
        assertEquals(user.id, second.userId, "a lost temporary key is no lost login")
        while (assertNotNull(storage.load()).temporaryKeys.values.singleOrNull()?.key?.contentEquals(stored.key) != false) delay(20)
        assertEquals(stored.permanentKeyId, assertNotNull(storage.load()).temporaryKeys.values.single().permanentKeyId)
        second.invoke(LogOut)
        assertTrue(assertNotNull(storage.load()).temporaryKeys.isEmpty(), "a logout takes the temporary keys along")
        second.close()
    }

    @Test
    fun aPlaintextFileKeepsNoTemporaryKey() = test { cluster ->
        val file = Files.createTempFile("ktproto", ".session").toFile()
        val storage = FileSessionStorage(file)
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        client.login("9996625555")
        client.close()
        val saved = assertNotNull(storage.load())
        assertTrue(saved.authKeys.containsKey(2))
        assertTrue(saved.temporaryKeys.isEmpty())
        assertNotNull(saved.config, "the config is no secret and goes on")
        file.delete()
    }

    @Test
    fun aDeadFirstAddressDoesNotHoldUpTheConnection() = test { cluster ->
        // 192.0.2.1 (test-net-1, rfc 5737) black-holes the syns where a route exists, or fails at once without one
        val dead = cn.ellerotta.ktproto.session.DcAddress(2, "192.0.2.1", 443, test = true)
        val client = TelegramClient(config(cluster).copy(dcs = listOf(dead) + cluster.servers.map { it.address }))
        val started = System.nanoTime() / 1_000_000
        assertEquals(2, client.connect().thisDc)
        // the connect timeout is 5 s: the next address starts after 250 ms (happy eyeballs, rfc 8305). measured to the
        // server's accept, so the key exchange after it does not count
        val dialed = cluster.dc(2).acceptTimes.first() - started
        assertTrue(dialed < 5_000, "the live address was dialed after $dialed ms")
        client.close()
    }

    @Test
    fun phoneMigrationMovesTheHomeDcAndLogsIn() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        val changed = async { client.events.first { it is ClientEvent.HomeDcChanged } }
        val user = client.login("9996611234")
        assertEquals(1, client.homeDcId)
        assertEquals(ClientEvent.HomeDcChanged(1), changed.await())
        assertEquals(user.id, client.userId)
        // calls now go to dc 1 where the key is logged in
        val users = client.invoke(GetUsers(listOf(InputUserSelf)))
        assertEquals(user.id, (users.single() as User).id)
        // dc 1's session was opened before it became home: its pushes and state are the client's all the same
        assertEquals(ClientState.Ready, client.state.value)
        val update = async { client.updates().first() }
        delay(200)
        cluster.dc(1).push(UpdatesTooLong)
        assertEquals(UpdatesTooLong, withTimeout(10_000) { update.await() })
        client.close()
    }

    @Test
    fun aMigrationToADcThatCannotBeReachedLeavesTheHomeDc() = test { cluster ->
        // a server naming a dc without an address used to leave the session there, also after a restart
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val changes = CopyOnWriteArrayList<ClientEvent>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { client.events.collect { if (it is ClientEvent.HomeDcChanged) changes += it } }
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(303, "NETWORK_MIGRATE_999") }
        assertContains(assertFailsWith<MtProtoException> { client.invoke(GetNearestDc) }.message.orEmpty(), "999")
        assertEquals(2, client.homeDcId)
        assertEquals(2, storage.load()?.homeDcId)
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Result(NearestDc("NL", 2, 2)) }
        assertEquals(2, client.invoke(GetNearestDc).thisDc)
        assertEquals(emptyList(), changes)
        watcher.cancel()
        client.close()
    }

    @Test
    fun aMigrationMovesTheHomeDcOnceTheNewDcAnswered() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(303, "NETWORK_MIGRATE_1") }
        cluster.dc(1).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "SOMETHING_INVALID") }
        // an error of the new dc proves it as well (SESSION_PASSWORD_NEEDED after USER_MIGRATE must go on there)
        assertEquals("SOMETHING_INVALID", assertFailsWith<RpcException> { client.invoke(GetNearestDc) }.errorMessage)
        assertEquals(1, client.homeDcId)
        assertEquals(1, storage.load()?.homeDcId)
        client.close()
    }

    // a caller of the client: its frame is what a report of telegram's answer must show
    private suspend fun nearestDcOfTheCaller(client: TelegramClient): Int = client.invoke(GetNearestDc).thisDc.also { check(it > 0) }

    @Test
    fun telegramsAnswerNamesTheCallAndCarriesTheCallersStack() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(400, "CHANNEL_PRIVATE") }
        val e = assertFailsWith<RpcException> { nearestDcOfTheCaller(client) }
        assertEquals("400 CHANNEL_PRIVATE (help.getNearestDc)", e.message)
        assertEquals("help.getNearestDc", e.method)
        val frames = e.stackTrace.toList()
        val trace = frames.joinToString("\n")
        // the suspended callers come first: the client's call, then the function that called it, then where the thread's stack starts
        val boundary = frames.indexOfFirst { it.className == "_COROUTINE._BOUNDARY" }
        assertTrue(boundary > 0, trace)
        assertEquals(TelegramClient::class.java.name, frames.first().className, trace)
        val caller = frames.indexOfFirst { it.methodName == "nearestDcOfTheCaller" }
        assertTrue(caller in 1 until boundary, trace)
        // nothing of the session's actor, which completed the call
        assertTrue(frames.none { it.className.startsWith("cn.ellerotta.ktproto.session.MtProtoSession") }, trace)
        // a flood wait the client answers itself from its gate is named as well, and keeps its type
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(420, "FLOOD_WAIT_1000") }
        assertEquals("help.getNearestDc", assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }.method)
        assertEquals("help.getNearestDc", assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }.method)
        client.close()
    }

    @Test
    fun twoSavesLandInTheOrderOfTheirSnapshots() = runBlocking {
        val saving = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val saved = CopyOnWriteArrayList<Long?>()
        val storage = object : SessionStorage {
            override suspend fun load(): StoredSession? = null

            override suspend fun save(session: StoredSession) {
                // the first save is slow, e.g. a keystore operation
                if (session.userId == 1L) {
                    saving.complete(Unit)
                    gate.await()
                }
                saved += session.userId
            }

            override suspend fun clear() {}
        }
        val client = TelegramClient(ClientConfig(apiId = 1, apiHash = "hash", testMode = true, storage = storage))
        val first = launch { client.amendSession { it.copy(userId = 1) } }
        saving.await()
        val second = launch { client.amendSession { it.copy(userId = 2) } }
        delay(300)
        gate.complete(Unit)
        withTimeout(10_000) { listOf(first, second).forEach { it.join() } }
        // the older snapshot used to land last and put the old state back on disk
        assertEquals(listOf<Long?>(1, 2), saved)
        client.close()
    }

    @Test
    fun authorizationIsImportedForFilesOnAnotherDc() = test { cluster ->
        val client = TelegramClient(config(cluster, defaultDc = 1))
        client.connect()
        client.login("9996612345")
        val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")
        val out = ByteArrayOutputStream()
        val parts = client.downloadFile(location, size = cluster.fileBytes.size.toLong()).toList()
        parts.forEach { out.write(it.bytes) }
        assertContentEquals(cluster.fileBytes, out.toByteArray())
        assertEquals(List((cluster.fileBytes.size + DOWNLOAD_PART_SIZE - 1) / DOWNLOAD_PART_SIZE) { it.toLong() * DOWNLOAD_PART_SIZE }, parts.map { it.offset })
        assertEquals(cluster.fileBytes.size.toLong(), parts.last().downloaded)
        // dc 1 answered FILE_MIGRATE_2, the client exported the authorization and imported it on dc 2
        assertTrue(cluster.dc(2).events.any { it.startsWith("initConnection") })
        client.close()
    }

    @Test
    fun shortFloodWaitsAreWaitedOut() = test { cluster ->
        var first = true
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            if (first) {
                first = false
                FakeAnswer.Error(420, "FLOOD_WAIT_1")
            } else {
                FakeAnswer.Result(cn.ellerotta.ktproto.api.types.NearestDc("NL", 2, 2))
            }
        }
        val client = TelegramClient(config(cluster))
        client.connect()
        val started = System.currentTimeMillis()
        assertEquals(2, client.invoke(GetNearestDc).thisDc)
        assertTrue(System.currentTimeMillis() - started >= 900)
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) { FakeAnswer.Error(420, "FLOOD_WAIT_600") }
        assertEquals(600, assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }.seconds)
        client.close()
    }

    @Test
    fun aFloodWaitHoldsBackEveryCallOfTheMethod() = test { cluster ->
        // a tester's log: a second channels.getParticipants 0.3 s after FLOOD_WAIT_6 was answered FLOOD_WAIT_5
        val sent = CopyOnWriteArrayList<Long>()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            sent += System.nanoTime()
            if (sent.size == 1) FakeAnswer.Error(420, "FLOOD_WAIT_2") else FakeAnswer.Result(NearestDc("NL", 2, 2))
        }
        val log = CopyOnWriteArrayList<String>()
        val client = TelegramClient(config(cluster).copy(logger = ProtocolLogger { log += it }))
        client.connect()
        val first = async { client.invoke(GetNearestDc) }
        // the first call waits at the gate: from now on the method is closed for the others too
        while (log.none { it.startsWith("flood wait") }) delay(10)
        val others = List(3) { async { client.invoke(GetNearestDc) } }
        // other methods go on
        client.invoke(GetConfig)
        assertEquals(List(4) { 2 }, (listOf(first) + others).awaitAll().map { it.thisDc })
        assertTrue(log.filter { it.startsWith("flood wait") }.all { it.endsWith(" for GetNearestDc") }, "only the flooded method waits: $log")
        // the flooded call once more and the three others, all after the wait: nothing was sent during it
        assertEquals(5, sent.size)
        assertTrue(sent.drop(1).all { it - sent[0] >= 1_900_000_000L }, "every call waited for the end of the wait")
        client.close()
    }

    @Test
    fun callsInALongFloodWaitFailWithoutBeingSent() = test { cluster ->
        val calls = AtomicInteger()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            calls.incrementAndGet()
            FakeAnswer.Error(420, "FLOOD_WAIT_600")
        }
        val client = TelegramClient(config(cluster))
        client.connect()
        assertEquals(600, assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }.seconds)
        val held = assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }
        assertTrue(held.seconds in 599..600, "the rest of the wait: ${held.seconds}")
        assertEquals("FLOOD_WAIT_${held.seconds}", held.errorMessage)
        assertEquals(1, calls.get())
        client.close()
    }

    @Test
    fun floodWaitsOverTheThresholdInTotalGoToTheCaller() = test { cluster ->
        val calls = AtomicInteger()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            calls.incrementAndGet()
            FakeAnswer.Error(420, "FLOOD_WAIT_2")
        }
        val client = TelegramClient(config(cluster).copy(floodWaitThresholdSeconds = 3))
        client.connect()
        val started = System.nanoTime()
        // 2 s waited, a second 2 s would make 4
        assertEquals(2, assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }.seconds)
        assertTrue(System.nanoTime() - started >= 1_900_000_000L)
        assertEquals(2, calls.get())
        client.close()
    }

    @Test
    fun aHugeFloodWaitAfterAShortOneGoesToTheCaller() = test { cluster ->
        // 1 + 2147483647 wrapped below the threshold, and the call slept for the rest of the wait
        val calls = AtomicInteger()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            if (calls.incrementAndGet() == 1) FakeAnswer.Error(420, "FLOOD_WAIT_1") else FakeAnswer.Error(420, "FLOOD_WAIT_2147483647")
        }
        val client = TelegramClient(config(cluster))
        client.connect()
        val error = assertFailsWith<FloodWaitException> { withTimeout(10_000) { client.invoke(GetNearestDc) } }
        assertEquals(Int.MAX_VALUE, error.seconds)
        assertEquals(2, calls.get())
        client.close()
    }

    @Test
    fun slowmodeWaitsGoToTheCallerAndHoldNothingBack() = test { cluster ->
        val calls = AtomicInteger()
        cluster.dc(2).rpc.on(GetNearestDc.CONSTRUCTOR_ID) {
            calls.incrementAndGet()
            FakeAnswer.Error(420, "SLOWMODE_WAIT_5")
        }
        val log = CopyOnWriteArrayList<String>()
        val client = TelegramClient(config(cluster).copy(logger = ProtocolLogger { log += it }))
        client.connect()
        repeat(2) { assertEquals("SLOWMODE_WAIT_5", assertFailsWith<FloodWaitException> { client.invoke(GetNearestDc) }.errorMessage) }
        // none of the two waited at the method's gate, and neither was sent again after a wait
        assertTrue(log.none { it.startsWith("flood wait") }, "a slowmode wait held a call back: $log")
        assertEquals(2, calls.get())
        client.close()
    }

    @Test
    fun sessionIsRestoredFromStorage() = test { cluster ->
        val file = Files.createTempFile("ktproto", ".session").toFile()
        file.delete()
        val storage = FileSessionStorage(file)
        val first = TelegramClient(config(cluster, storage))
        first.connect()
        val user = first.login("9996625555")
        first.close()
        val saved = assertNotNull(storage.load())
        assertEquals(2, saved.homeDcId)
        assertEquals(user.id, saved.userId)
        assertTrue(saved.authKeys.containsKey(2))

        val handshakes = cluster.dc(2).events.count { it.startsWith("dh_gen_ok") }
        val second = TelegramClient(config(cluster, FileSessionStorage(file)))
        second.connect()
        assertEquals(handshakes, cluster.dc(2).events.count { it.startsWith("dh_gen_ok") }, "no new permanent key")
        assertEquals(user.id, second.userId)
        val users = second.invoke(GetUsers(listOf(InputUserSelf)))
        assertEquals(user.id, (users.single() as User).id)
        second.invoke(LogOut)
        assertNull(second.userId)
        second.close()
        file.delete()
    }

    @Test
    fun rejectedKeyIsReplaced() = test { cluster ->
        // without pfs the permanent key is used directly and its loss shows as transport error -404
        val client = TelegramClient(config(cluster).copy(perfectForwardSecrecy = false))
        client.connect()
        cluster.dc(2).authKeys.clear()
        val reset = async { client.events.first { it is ClientEvent.AuthKeyReset } }
        assertEquals(2, client.invoke(GetNearestDc).thisDc)
        assertEquals(ClientEvent.AuthKeyReset(2), reset.await())
        assertEquals(2, cluster.dc(2).events.count { it.startsWith("dh_gen_ok") })
        client.close()
    }

    @Test
    fun singleNotFoundKeepsTheKey() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage).copy(perfectForwardSecrecy = false))
        client.connect()
        val user = client.login("9996621234")
        // -404 for a malformed packet, not a lost key: the next connection starts a new session
        cluster.dc(2).behaviour.notFoundOnce = true
        assertEquals(user.id, (client.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id)
        assertEquals(1, cluster.dc(2).events.count { it.startsWith("dh_gen_ok") })
        assertEquals(user.id, assertNotNull(storage.load()).userId)
        client.close()
    }

    @Test
    fun permanentKeyExchangeIsRetriedAfterTransportErrors() = test { cluster ->
        // -429 and a closed connection for the first two attempts, as on too many connections
        cluster.dc(2).floodHandshakes.set(2)
        val client = TelegramClient(config(cluster))
        assertEquals(2, client.connect().thisDc)
        assertEquals(2, cluster.dc(2).events.count { it == "transport flood" })
        assertEquals(1, cluster.dc(2).events.count { it.startsWith("dh_gen_ok") })
        client.close()
    }

    @Test
    fun failedKeyExchangeChecksAreNotRetried() = test { cluster ->
        // the server offers a key the client does not know: a failed check, not a network error
        val client = TelegramClient(config(cluster).copy(serverKeys = listOf(FakeServerKey.generate().publicKey)))
        assertFailsWith<AuthKeyExchangeException> { client.connect() }
        assertEquals(1, cluster.dc(2).events.count { it == "req_pq_multi" })
        client.close()
    }

    @Test
    fun errorsAreTyped() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        val error = assertFailsWith<RpcException> { client.invoke(SendCode("12345", 1, "x", CodeSettings())) }
        assertEquals(400, error.code)
        assertEquals("PHONE_NUMBER_INVALID", error.errorMessage)
        client.close()
    }

    /** user ids of the [ClientEvent.AuthorizationChanged] events from now on */
    private class AuthEvents(scope: CoroutineScope, client: TelegramClient) {
        val seen = CopyOnWriteArrayList<Long?>()
        private val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { if (it is ClientEvent.AuthorizationChanged) seen += it.userId }
        }

        suspend fun settle(count: Int): List<Long?> {
            while (seen.size < count) delay(20)
            delay(300)
            return seen.toList()
        }

        fun stop() = job.cancel()
    }

    private suspend fun keyId(storage: SessionStorage, dcId: Int): Long? =
        storage.load()?.authKeys?.get(dcId)?.let { cn.ellerotta.ktproto.crypto.AuthKey(it).id }

    @Test
    fun sessionEndedElsewhereLogsOut() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val user = client.login("9996621234")
        val self = GetUsers(listOf(InputUserSelf))
        assertEquals(user.id, (client.invokeOn(1, self).single() as User).id)
        val home = assertNotNull(keyId(storage, 2))
        val events = AuthEvents(this, client)
        // the home dc ends the authorization; the import on dc 1 is still accepted by its server
        cluster.revokeAuthorization(user.id, "SESSION_REVOKED", dcId = 2)
        val error = assertFailsWith<RpcException> { client.invoke(self) }
        assertEquals(401, error.code)
        assertEquals("SESSION_REVOKED", error.errorMessage)
        assertNull(client.userId)
        val saved = assertNotNull(storage.load())
        assertNull(saved.userId)
        assertEquals(emptySet(), saved.authorizedDcs)
        assertEquals(emptySet(), saved.authKeys.keys, "a revoked home key and the imported keys are dropped")
        // another dc does not answer for the old account any more
        assertEquals("AUTH_KEY_UNREGISTERED", assertFailsWith<RpcException> { client.invokeOn(1, self) }.errorMessage)
        // later 401s are what a logged out key gets: no second event
        assertFailsWith<RpcException> { client.invoke(self) }
        assertEquals(listOf<Long?>(null), events.settle(1))
        // a new key logs in again
        assertEquals(user.id, client.login("9996621234").id)
        assertNotEquals(home, keyId(storage, 2))
        assertEquals(listOf(null, user.id), events.settle(2))
        events.stop()
        client.close()
    }

    @Test
    fun authKeyDuplicatedEndsTheLoginAndDropsTheKey() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val user = client.login("9996621234")
        val self = GetUsers(listOf(InputUserSelf))
        client.invokeOn(1, self)
        val home = assertNotNull(keyId(storage, 2))
        val events = AuthEvents(this, client)
        // telegram saw the login's main session twice at once: the key is dead for good, not only logged out
        cluster.revokeAuthorization(user.id, "AUTH_KEY_DUPLICATED", dcId = 2)
        val error = assertFailsWith<RpcException> { client.invoke(self) }
        assertEquals(406, error.code)
        assertEquals("AUTH_KEY_DUPLICATED", error.errorMessage)
        assertNull(client.userId)
        val saved = assertNotNull(storage.load())
        assertNull(saved.userId)
        assertEquals(emptySet(), saved.authKeys.keys, "the dead home key and the imported keys are dropped")
        assertEquals(emptyMap(), saved.temporaryKeys)
        assertEquals(listOf<Long?>(null), events.settle(1))
        // the next call goes out on a new key, which can log in again
        assertEquals(user.id, client.login("9996621234").id)
        assertNotEquals(home, keyId(storage, 2))
        events.stop()
        client.close()
    }

    @Test
    fun authKeyDuplicatedOnceOnATemporaryKeyBindsANewOneAndKeepsTheLogin() = test { cluster ->
        // a tester was logged out by one 406 that came on a file session's temporary key (dc -2) while the duplicated use was
        // on the regular one (dc 2), right after every session dialed again: a false alarm of a reconnect race. the
        // temporary keys go, the call runs again on a new one, and the login and the permanent key stay
        val storage = InMemorySessionStorage(keepsTemporaryKeys = true)
        val log = CopyOnWriteArrayList<String>()
        val client = TelegramClient(config(cluster, storage).copy(logger = ProtocolLogger { log += it }))
        client.connect()
        val user = client.login("9996621234")
        val self = GetUsers(listOf(InputUserSelf))
        assertEquals(user.id, (client.invoke(self).single() as User).id)
        val home = assertNotNull(keyId(storage, 2))
        // the session keeps its bound key for the next one as its event comes, under the test dc's handshake id (10002)
        val handshake = cluster.dc(2).address.handshakeDcId
        suspend fun storedKey(): ByteArray? = storage.load()?.temporaryKeys?.get(handshake)?.key
        val refusedKey = withTimeout(5_000) { var k = storedKey(); while (k == null) { delay(20); k = storedKey() }; k }
        val events = AuthEvents(this, client)
        val dc = cluster.dc(2)
        val answer = assertNotNull(dc.rpc.handler(GetUsers.CONSTRUCTOR_ID))
        val refused = AtomicInteger()
        dc.rpc.on(GetUsers.CONSTRUCTOR_ID) { request ->
            if (refused.getAndIncrement() == 0) FakeAnswer.Error(406, "AUTH_KEY_DUPLICATED") else with(answer) { handle(request) }
        }
        val bound = dc.events.count { it == "bound temporary key" }
        assertEquals(user.id, (client.invoke(self).single() as User).id)
        assertEquals(2, refused.get())
        assertEquals(user.id, client.userId)
        assertEquals(home, keyId(storage, 2), "the permanent key stays")
        assertEquals(bound + 1, dc.events.count { it == "bound temporary key" }, "the call went again on a newly bound key")
        withTimeout(5_000) { while (storedKey()?.contentEquals(refusedKey) != false) delay(20) }
        assertTrue(log.any { it.startsWith("AUTH_KEY_DUPLICATED for GetUsers on the temporary key ") && "of the permanent key ${home.toULong().toString(16)}" in it }, log.toString())
        assertEquals(emptyList(), events.settle(0))
        events.stop()
        client.close()
    }

    @Test
    fun unregisteredHomeKeyStaysAfterALogoutElsewhere() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val user = client.login("9996621234")
        val self = GetUsers(listOf(InputUserSelf))
        client.invokeOn(1, self)
        val home = keyId(storage, 2)
        val other = assertNotNull(keyId(storage, 1))
        cluster.revokeAuthorization(user.id, "AUTH_KEY_UNREGISTERED", dcId = 2)
        assertEquals("AUTH_KEY_UNREGISTERED", assertFailsWith<RpcException> { client.invoke(self) }.errorMessage)
        assertNull(client.userId)
        assertEquals(home, keyId(storage, 2), "a key that is only not logged in can log in again")
        assertNull(keyId(storage, 1))
        assertEquals("AUTH_KEY_UNREGISTERED", assertFailsWith<RpcException> { client.invokeOn(1, self) }.errorMessage)
        assertNotEquals(other, keyId(storage, 1))
        assertEquals(user.id, client.login("9996621234").id)
        assertEquals(home, keyId(storage, 2))
        client.close()
    }

    @Test
    fun logOutDropsTheKeysOfOtherDcs() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val user = client.login("9996621234")
        val self = GetUsers(listOf(InputUserSelf))
        assertEquals(user.id, (client.invokeOn(1, self).single() as User).id)
        val home = keyId(storage, 2)
        client.invoke(LogOut)
        assertNull(client.userId)
        assertEquals(home, keyId(storage, 2))
        assertNull(keyId(storage, 1), "the key with the imported authorization is gone")
        // dc 1 still knows the imported authorization of its old key; the new key is not logged in
        assertEquals("AUTH_KEY_UNREGISTERED", assertFailsWith<RpcException> { client.invokeOn(1, self) }.errorMessage)
        // another account logs in and gets its own import on dc 1
        val other = client.login("9996625678")
        assertEquals(other.id, (client.invokeOn(1, self).single() as User).id)
        client.close()
    }

    @Test
    fun aFutureAuthTokenLogsInWithoutACode() = test { cluster ->
        cluster.futureAuthTokens = true
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val changes = CopyOnWriteArrayList<Long?>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { if (it is ClientEvent.AuthorizationChanged) changes += it.userId }
        }
        val phone = "9996611234" // dc 1, not the default one
        val user = client.login(phone)
        val token = assertNotNull(assertIs<LoggedOut>(client.invoke(LogOut)).futureAuthToken)
        assertNull(client.userId)
        fun ask(vararg tokens: ByteArray) = SendCode(phone, client.config.apiId, client.config.apiHash, CodeSettings(logoutTokens = tokens.toList()))
        assertIs<SentCode>(client.invoke(ask("another".encodeToByteArray())))
        assertNull(client.userId)
        assertIs<SentCodeSuccess>(client.invoke(ask(token)))
        assertEquals(user.id, client.userId)
        assertEquals(user.id, (client.invoke(GetUsers(listOf(InputUserSelf))).single() as User).id)
        withTimeout(10_000) { while (changes.size < 3) delay(20) }
        assertEquals(listOf<Long?>(user.id, null, user.id), changes.toList())
        client.close()
        // the login is the stored one: the next client goes on with it
        val stored = assertNotNull(storage.load())
        assertEquals(user.id to 1, stored.userId to stored.homeDcId)
        watcher.cancel()
    }

    @Test
    fun logOutForgetsTheConfigWithItsAutologinToken() = test { cluster ->
        val dc = cluster.dc(2)
        dc.autologinToken = "token-of-the-first-user"
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        client.login("9996621234")
        assertNotNull(storage.load()?.config)
        client.invoke(LogOut)
        assertNull(storage.load()?.config)
        // the next user's connect gets a config of its own, not the one kept in memory
        dc.autologinToken = null
        client.disconnect()
        assertNull(client.connect().autologinToken)
        client.close()
    }

    @Test
    fun importedAuthorizationIsRenewedAfterA401() = test { cluster ->
        val client = TelegramClient(config(cluster, defaultDc = 1))
        client.connect()
        val user = client.login("9996612345")
        val events = AuthEvents(this, client)
        val self = GetUsers(listOf(InputUserSelf))
        assertEquals(user.id, (client.invokeOn(2, self).single() as User).id)
        val exports = { cluster.dc(1).executions[ExportAuthorization.CONSTRUCTOR_ID] }
        assertEquals(1, exports())
        // only the authorization imported on dc 2 is gone: import it again, the login stays
        cluster.revokeAuthorization(user.id, dcId = 2)
        assertEquals(user.id, (client.invokeOn(2, self).single() as User).id)
        assertEquals(2, exports())
        assertEquals(user.id, client.userId)
        // the whole authorization is gone: dc 2 fails, the export on the home dc fails, logged out
        cluster.revokeAuthorization(user.id)
        val error = assertFailsWith<RpcException> { client.invokeOn(2, self) }
        assertEquals(401, error.code)
        assertNull(client.userId)
        assertEquals(listOf<Long?>(null), events.settle(1))
        events.stop()
        client.close()
    }

    @Test
    fun updatesAreDecoded() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        val update = async { client.updates().first() }
        delay(200)
        cluster.dc(2).push(UpdatesTooLong)
        assertEquals(UpdatesTooLong, withTimeout(10_000) { update.await() })
        client.close()
    }

    @Test
    fun updatesReachTheClientAgainAfterAReconnectWithoutAnAppCall() = test { cluster ->
        val client = TelegramClient(config(cluster))
        client.connect()
        client.login("9996621234")
        val home = cluster.dc(2)
        val received = CopyOnWriteArrayList<TypeUpdates>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { client.updates().collect { received += it } }
        // the server closes the connection, then the app asks for a reconnect (network change)
        for (reconnect in listOf({ home.dropConnections() }, { client.reconnectNow() })) {
            val states = cluster.updates.stateRequests.get()
            reconnect()
            // telegram pushes to the connection that last carried an api call; the client makes one itself
            val count = received.size
            withTimeout(10_000) {
                while (received.size == count) {
                    home.push(UpdatesTooLong)
                    delay(200)
                }
            }
            // a push can reach the new connection before the server counted the catch-up that made it the updates one
            while (cluster.updates.stateRequests.get() < states + 1) delay(20)
            assertEquals(states + 1, cluster.updates.stateRequests.get(), "one updates.getState per reconnect")
        }
        collector.cancel()
        client.close()
    }

    @Test
    fun storedSessionEncoding() {
        val session = StoredSession(
            homeDcId = 4,
            testMode = false,
            authKeys = mapOf(4 to ByteArray(256) { it.toByte() }, 5 to ByteArray(256)),
            authorizedDcs = setOf(4, 5),
            userId = 99L,
            dcs = listOf(cn.ellerotta.ktproto.session.DcAddress(5, "149.154.171.5", 443, media = true)),
        )
        assertEquals(session, StoredSession.decode(session.encode()))
    }
}
