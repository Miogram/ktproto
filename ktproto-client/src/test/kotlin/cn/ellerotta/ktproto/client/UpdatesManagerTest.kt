package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.messages.SendReaction
import cn.ellerotta.ktproto.api.types.MessageReactions
import cn.ellerotta.ktproto.api.types.ReactionCount
import cn.ellerotta.ktproto.api.types.ReactionEmoji
import cn.ellerotta.ktproto.api.types.UpdateMessageReactions
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.functions.messages.AddChatUser
import cn.ellerotta.ktproto.api.functions.payments.SendStarsForm
import cn.ellerotta.ktproto.api.types.InputInvoiceSlug
import cn.ellerotta.ktproto.api.types.messages.InvitedUsers
import cn.ellerotta.ktproto.api.types.payments.PaymentResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.channels.DeleteMessages as DeleteChannelMessages
import cn.ellerotta.ktproto.api.functions.channels.JoinChannel
import cn.ellerotta.ktproto.api.functions.messages.DeleteMessages
import cn.ellerotta.ktproto.api.functions.messages.ReadHistory
import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.functions.updates.GetState
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.InputMessageEntityMentionName
import cn.ellerotta.ktproto.api.types.InputPeerChannel
import cn.ellerotta.ktproto.api.types.InputPeerChat
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.InputReplyToMessage
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageEntityBold
import cn.ellerotta.ktproto.api.types.MessageEntityMentionName
import cn.ellerotta.ktproto.api.types.MessageEntityUrl
import cn.ellerotta.ktproto.api.types.MessageReplyHeader
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerChat
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.TypeMessageEntity
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.UpdateChannelTooLong
import cn.ellerotta.ktproto.api.types.UpdateDcOptions
import cn.ellerotta.ktproto.api.types.UpdateDeleteChannelMessages
import cn.ellerotta.ktproto.api.types.UpdateDeleteMessages
import cn.ellerotta.ktproto.api.types.UpdateNewChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.UpdateShort
import cn.ellerotta.ktproto.api.types.UpdateShortSentMessage
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.api.types.messages.AffectedMessages
import cn.ellerotta.ktproto.api.types.messages.ChatInviteJoinResultOk
import cn.ellerotta.ktproto.api.types.updates.State
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.session.ProtocolLogger
import java.util.Collections
import cn.ellerotta.ktproto.testing.FakeAnswer
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import java.security.KeyStoreException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesManagerTest {
    private class Harness(val cluster: FakeCluster, val client: TelegramClient, val manager: UpdatesManager, val received: Channel<UpdateEvent>, val collector: Job) {
        val updates get() = cluster.updates

        suspend fun stop() {
            manager.close()
            collector.cancel()
        }

        suspend fun next(): UpdateEvent = withTimeout(10_000) { received.receive() }

        /** texts of the next messages, across as many batches as needed */
        suspend fun texts(count: Int): List<String> {
            val texts = mutableListOf<String>()
            while (texts.size < count) {
                val event = next()
                if (event is UpdateEvent.Batch) texts += event.updates.mapNotNull(::textOf)
            }
            return texts
        }

        /** nothing else arrives within [millis] */
        suspend fun quiet(millis: Long = 1_500) {
            val extra = withTimeoutOrNull(millis) { received.receive() }
            assertNull(extra, "unexpected $extra")
        }

        /** everything that arrives within [millis] */
        suspend fun drain(millis: Long): List<UpdateEvent> {
            val events = mutableListOf<UpdateEvent>()
            withTimeoutOrNull(millis) { while (true) events += received.receive() }
            return events
        }
    }

    private fun config(cluster: FakeCluster) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
    )

    private fun test(
        storage: UpdateStateStorage = InMemoryUpdateStateStorage(),
        stateCheckMillis: Long = 5 * 60_000L,
        logger: ProtocolLogger? = null,
        block: suspend CoroutineScope.(Harness) -> Unit,
    ) = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster).copy(logger = logger))
                client.connect()
                client.login()
                val harness = start(cluster, client, storage, stateCheckMillis)
                block(harness)
                harness.stop()
                client.close()
            }
        }
    }

    private suspend fun CoroutineScope.start(cluster: FakeCluster, client: TelegramClient, storage: UpdateStateStorage, stateCheckMillis: Long = 5 * 60_000L): Harness {
        val manager = UpdatesManager(client, storage, gapTimeoutMillis = 300, stateCheckMillis = stateCheckMillis)
        val received = Channel<UpdateEvent>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { manager.events.collect { received.send(it) } }
        manager.start()
        withTimeout(10_000) { manager.state.first { it != null } }
        return Harness(cluster, client, manager, received, collector)
    }

    private suspend fun TelegramClient.login() {
        val phone = "9996621234"
        val sent = invoke(SendCode(phone, config.apiId, config.apiHash, CodeSettings())) as SentCode
        invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
    }

    @Test
    fun liveUpdatesArriveOnceAndInOrder() = test { h ->
        // the container brings user 7, so the short message after it names a known user
        h.updates.message(7, "hello", container = true)
        h.updates.message(7, "short")
        h.updates.message(7, "container", container = true)
        assertEquals(listOf("hello", "short", "container"), h.texts(3))
        // the same push again is a duplicate by pts and by seq
        h.updates.push(h.updates.last!!)
        h.updates.message(7, "next")
        assertEquals(listOf("next"), h.texts(1))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.differenceRequests)
        val state = h.manager.state.first { it?.pts == h.updates.pts }
        assertEquals(h.updates.seq, state!!.seq)
    }

    @Test
    fun theLogNamesEachUpdateWithItsChatIdsAndPtsAndNoText() {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        var id = 0
        var pts = 0
        test(logger = { lines += it }) { h ->
            val message = h.updates.groupMessage(300, 7, "plain words")
            id = message.id
            pts = h.updates.channelPts(300)
            assertEquals(listOf("plain words"), h.texts(1))
            h.updates.editChannelMessage(300, message, "edited plain words")
            val edit = h.updates.last!!
            assertIs<UpdateEvent.Batch>(h.next())
            h.updates.deleteChannelMessages(300, listOf(message.id))
            assertIs<UpdateEvent.Batch>(h.next())
            // the edit once more: its pts is behind the group's
            h.updates.push(edit)
            h.quiet(800)
        }
        assertEquals(
            listOf(
                "updates: push updateNewChannelMessage ch300 msg $id pts $pts/1",
                "updates: push updateEditChannelMessage ch300 msg $id pts ${pts + 1}/1",
                "updates: push updateDeleteChannelMessages ch300 ids $id pts ${pts + 2}/1",
                "updates: push updateEditChannelMessage ch300 msg $id pts ${pts + 1}/1",
                "updates: ch300 pts ${pts + 1}/1 already applied at ${pts + 2}, updateEditChannelMessage ch300 msg $id pts ${pts + 1}/1 left out",
            ),
            lines.filter { it.startsWith("updates: ") && "ch300" in it },
        )
        assertTrue(lines.none { "plain words" in it }, "a text in the log")
    }

    @Test
    fun aReconnectCatchesUpAndMakesTheNewConnectionReceiveUpdates() = test { h ->
        h.updates.message(7, "before", container = true)
        assertEquals(listOf("before"), h.texts(1))
        h.cluster.servers.forEach { it.dropConnections() }
        // no call from the app: the catch-up is the api call telegram needs on the new connection
        withTimeout(10_000) { while (h.updates.differenceRequests.isEmpty()) delay(20) }
        h.updates.message(7, "after")
        assertEquals(listOf("after"), h.texts(1))
        h.quiet(800)
        assertEquals(1, h.updates.differenceRequests.size)
        assertEquals(1, h.cluster.dc(2).updatesConnections())
    }

    @Test
    fun disconnectClosesTheConnectionsUntilConnectWhichCatchesUp() = test { h ->
        h.updates.message(7, "before", container = true)
        assertEquals(listOf("before"), h.texts(1))
        h.client.disconnect()
        assertEquals(ClientState.Disconnected, h.client.state.value)
        withTimeout(10_000) { while (h.cluster.dc(2).openConnections() > 0) delay(20) }
        val accepted = h.cluster.connectionsAccepted()
        h.updates.message(7, "missed", push = false)
        // a call made meanwhile waits instead of opening a connection
        val call = async { h.client.invoke(GetState) }
        h.quiet(1_000)
        assertTrue(call.isActive)
        assertEquals(0, h.cluster.dc(2).openConnections())
        assertEquals(accepted, h.cluster.connectionsAccepted(), "no connection opened and closed again meanwhile")
        assertEquals(emptyList(), h.updates.differenceRequests)

        h.client.connect()
        withTimeout(10_000) { while (h.cluster.connectionsAccepted() <= accepted) delay(20) }
        assertEquals(listOf("missed"), h.texts(1))
        assertEquals(h.updates.pts, withTimeout(10_000) { call.await() }.pts)
        h.updates.message(7, "after")
        assertEquals(listOf("after"), h.texts(1))
        assertTrue(h.updates.differenceRequests.isNotEmpty())
        assertEquals(1, h.cluster.dc(2).updatesConnections())
    }

    @Test
    fun aConnectAfterDisconnectGoesOnWithTheKeyAndCatchesUpOnTheFirstMessage() = test { h ->
        h.updates.message(7, "before", container = true)
        assertEquals(listOf("before"), h.texts(1))
        val home = h.cluster.dc(2)
        fun count(event: String) = home.events.count { it.startsWith(event) }
        val keys = count("temporary key ")
        val bindings = count("bound temporary key")
        val configs = home.executions[cn.ellerotta.ktproto.api.functions.help.GetConfig.CONSTRUCTOR_ID]
        h.client.disconnect()
        h.updates.message(7, "missed", push = false)
        h.client.connect()
        assertEquals(ClientState.Ready, h.client.state.value)
        assertEquals(listOf("missed"), h.texts(1))
        h.quiet(800)
        // the bound temporary key of the closed connection goes on: no key exchange, no binding
        assertEquals(keys, count("temporary key "))
        assertEquals(bindings, count("bound temporary key"))
        // the config has not expired, and the new session needs no second catch-up
        assertEquals(configs, home.executions[cn.ellerotta.ktproto.api.functions.help.GetConfig.CONSTRUCTOR_ID])
        assertEquals(1, h.updates.differenceRequests.size)
        h.updates.message(7, "after")
        assertEquals(listOf("after"), h.texts(1))
        assertEquals(1, home.updatesConnections())
    }

    @Test
    fun aNewTemporaryKeyAfterAReconnectCatchesUpOnce() = test { h ->
        h.updates.message(7, "before", container = true)
        assertEquals(listOf("before"), h.texts(1))
        // the server lost its temporary keys while the connection was down: a new key, a new session
        h.cluster.servers.forEach {
            it.forgetTemporaryKeys()
            it.dropConnections()
        }
        withTimeout(10_000) { while (h.updates.differenceRequests.isEmpty()) delay(20) }
        h.updates.message(7, "after")
        assertEquals(listOf("after"), h.texts(1))
        h.quiet(800)
        assertEquals(1, h.updates.differenceRequests.size, "the new session is covered by the catch-up of the reconnect")
        assertEquals(2, h.cluster.dc(2).events.count { it == "bound temporary key" })
    }

    @Test
    fun aPtsGapIsFilledByTheDifference() = test { h ->
        val before = h.updates.pts
        h.updates.message(7, "lost", push = false)
        h.updates.deleteMessages(listOf(1), push = false)
        h.updates.message(7, "after")
        val events = mutableListOf<TypeUpdate>()
        while (events.count { textOf(it) != null } < 2) events += (h.next() as UpdateEvent.Batch).updates
        assertEquals(listOf("lost", "after"), events.mapNotNull(::textOf))
        assertTrue(events.any { it is cn.ellerotta.ktproto.api.types.UpdateDeleteMessages })
        assertEquals(listOf(before), h.updates.differenceRequests)
        h.quiet(800)
    }

    @Test
    fun aSeqGapAndUpdatesTooLongFetchTheDifference() = test { h ->
        h.updates.message(7, "first", container = true, push = false)
        h.updates.message(7, "second", container = true)
        assertEquals(listOf("first", "second"), h.texts(2))
        h.updates.message(7, "hidden", push = false)
        h.updates.tooLong()
        assertEquals(listOf("hidden"), h.texts(1))
        assertEquals(2, h.updates.differenceRequests.size)
        h.quiet(800)
    }

    @Test
    fun rpcResultsMoveTheStateWithoutAGap() = test { h ->
        h.updates.message(7, "hello", container = true)
        assertEquals(listOf("hello"), h.texts(1))
        val peer = InputPeerUser(7, 21)
        h.client.invoke(SendMessage(peer = peer, message = "hi", randomId = Random.nextLong()))
        h.client.invoke(ReadHistory(peer, maxId = 10))
        h.updates.message(7, "reply")
        assertEquals(listOf("hi", "reply"), h.texts(2))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.differenceRequests)
    }

    @Test
    fun aShortSentMessageIsDeliveredAsTheMessageOfItsRequest() = test { h ->
        h.updates.message(7, "hello", container = true)
        assertEquals(listOf("hello"), h.texts(1))
        val request = SendMessage(
            silent = true, peer = InputPeerUser(7, 21), replyTo = InputReplyToMessage(replyToMsgId = 1), message = "hi there",
            randomId = Random.nextLong(), entities = listOf(MessageEntityBold(0, 2)),
        )
        val sent = assertIs<UpdateShortSentMessage>(h.client.invoke(request))
        val update = assertIs<UpdateNewMessage>((h.next() as UpdateEvent.Batch).updates.single())
        val message = assertIs<Message>(update.message)
        assertEquals(sent.pts, update.pts)
        assertEquals(sent.id, message.id)
        assertEquals(sent.date, message.date)
        assertTrue(message.out && message.silent)
        assertEquals("hi there", message.message)
        assertEquals(PeerUser(7), message.peerId)
        assertEquals(PeerUser(h.client.userId!!), message.fromId)
        assertEquals(1, assertIs<MessageReplyHeader>(message.replyTo).replyToMsgId)
        assertEquals(listOf<TypeMessageEntity>(MessageEntityBold(0, 2)), message.entities)
        // telegram pushes it nowhere else for this session, and a catch-up does not bring it again
        h.updates.tooLong()
        while (h.updates.differenceRequests.isEmpty()) delay(20)
        h.quiet(800)
        assertEquals(listOf(sent.pts), h.updates.differenceRequests)
    }

    @Test
    fun aSentMessageNamesItsChatAndMentionsFromTheRequest() {
        val sent = UpdateShortSentMessage(out = true, id = 5, pts = 9, ptsCount = 1, date = 100)
        fun messageOf(request: SendMessage, answer: UpdateShortSentMessage = sent) = ((sentMessage(request, answer, 42)?.update as? UpdateNewMessage)?.message as? Message)
        fun peerOf(peer: TypeInputPeer) = messageOf(SendMessage(peer = peer, message = "x", randomId = 1))?.peerId
        assertEquals(PeerUser(42), peerOf(InputPeerSelf))
        assertEquals(PeerChat(3), peerOf(InputPeerChat(3)))
        // a channel's send answers updates, a short answer is left to the pts alone
        assertNull(peerOf(InputPeerChannel(1, 2)))
        val mention = SendMessage(peer = InputPeerChat(3), message = "bob", randomId = 1, entities = listOf(InputMessageEntityMentionName(0, 3, InputUser(8, 1))))
        assertEquals(listOf<TypeMessageEntity>(MessageEntityMentionName(0, 3, 8)), messageOf(mention)?.entities)
        // the entities telegram found win over the request's
        val found = UpdateShortSentMessage(out = true, id = 5, pts = 9, ptsCount = 1, date = 100, entities = listOf(MessageEntityUrl(0, 3)))
        assertEquals(listOf<TypeMessageEntity>(MessageEntityUrl(0, 3)), messageOf(mention, found)?.entities)
    }

    @Test
    fun channelsHaveTheirOwnPts() = test { h ->
        h.updates.channelMessage(100, "p1")
        assertEquals(listOf("p1"), h.texts(1))
        h.updates.channelMessage(100, "p2", push = false)
        h.updates.channelMessage(100, "p3")
        assertEquals(listOf("p2", "p3"), h.texts(2))
        h.updates.channelMessage(100, "p4", push = false)
        h.updates.channelTooLong(100)
        assertEquals(listOf("p4"), h.texts(1))
        assertEquals(listOf(100L to 2, 100L to 4), h.updates.channelDifferenceRequests)
        assertEquals(emptyList(), h.updates.differenceRequests)
        val state = h.manager.state.first { it?.channels?.get(100L)?.pts == h.updates.channelPts(100) }
        assertEquals(100L * 11, state!!.channels.getValue(100L).accessHash)
    }

    @Test
    fun affectedMessagesOfAChannelMoveTheChannelBox() = test { h ->
        h.updates.channelMessage(100, "p1")
        assertEquals(listOf("p1"), h.texts(1))
        h.client.invoke(DeleteChannelMessages(InputChannel(100, 100L * 11), listOf(1)))
        // telegram sends this session nothing else of its own delete: the answer goes on as the deletion
        val deleted = assertIs<UpdateDeleteChannelMessages>(assertIs<UpdateEvent.Batch>(h.next()).updates.single())
        assertEquals(100L, deleted.channelId)
        assertEquals(listOf(1), deleted.messages)
        assertEquals(h.updates.channelPts(100), deleted.pts)
        assertEquals(1, deleted.ptsCount)
        h.updates.channelMessage(100, "p2")
        assertEquals(listOf("p2"), h.texts(1))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.differenceRequests, "the common box has no gap")
        assertEquals(emptyList(), h.updates.channelDifferenceRequests, "the channel box moved with the result")
    }

    @Test
    fun theUpdatesOfAJoinMoveTheChannelBox() = test { h ->
        h.updates.groupMessage(300, 7, "g1")
        assertEquals(listOf("g1"), h.texts(1))
        // messages.chatInviteJoinResultOk carries the service message of the join, the group's next pts
        assertTrue(h.client.invoke(JoinChannel(channel = InputChannel(300, 300L * 11))) is ChatInviteJoinResultOk)
        h.updates.groupMessage(300, 7, "g2")
        assertEquals(listOf("g2"), h.texts(1))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.channelDifferenceRequests, "the channel box moved with the join")
    }

    /** journal 0241: payments.paymentResult carries the updates of a payment, the paid service message the next common pts */
    @Test
    fun theUpdatesOfAPaymentGoOnAndMoveTheCommonBox() = test { h ->
        h.updates.message(7, "paid", push = false, container = true)
        val updates = h.updates.last!!
        h.cluster.servers.forEach { server -> server.rpc.on(SendStarsForm.CONSTRUCTOR_ID) { FakeAnswer.Result(PaymentResult(updates)) } }
        assertTrue(h.client.invoke(SendStarsForm(1, InputInvoiceSlug("coffee"))) is PaymentResult)
        assertEquals(listOf("paid"), h.texts(1))
        h.updates.message(7, "after")
        assertEquals(listOf("after"), h.texts(1))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.differenceRequests, "the common box moved with the payment")
    }

    /** journal 0241: messages.invitedUsers (messages.addChatUser, createChat, channels.inviteToChannel) carries the updates of an invite */
    @Test
    fun theUpdatesOfAnInviteGoOnAndMoveTheCommonBox() = test { h ->
        h.updates.message(7, "invited", push = false, container = true)
        val updates = h.updates.last!!
        h.cluster.servers.forEach { server -> server.rpc.on(AddChatUser.CONSTRUCTOR_ID) { FakeAnswer.Result(InvitedUsers(updates, emptyList())) } }
        assertEquals(emptyList(), h.client.invoke(AddChatUser(40, InputUser(7, 21), 0)).missingInvitees)
        assertEquals(listOf("invited"), h.texts(1))
        h.updates.message(7, "after")
        assertEquals(listOf("after"), h.texts(1))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.differenceRequests, "the common box moved with the invite")
    }

    @Test
    fun anInvalidChannelPtsResetsOnlyThatChannel() = test { h ->
        h.updates.channelMessage(100, "p1", push = false)
        // a pts the channel never had, as from a stale dialog
        h.manager.rememberChannel(100, 100L * 11, pts = 50)
        h.updates.channelTooLong(100)
        val events = mutableListOf<UpdateEvent>()
        while (events.none { it is UpdateEvent.ChannelResync && it.channelId == 100L }) events += h.next()
        events += h.drain(800)
        assertTrue(events.none { it == UpdateEvent.Resync }, events.toString())
        assertEquals(1, events.count { it is UpdateEvent.ChannelResync }, events.toString())
        assertEquals(listOf(100L to 50), h.updates.channelDifferenceRequests)
        assertEquals(1, h.updates.stateRequests.get(), "no getState for a channel")
        h.manager.state.first { it != null && 100L !in it.channels }
    }

    @Test
    fun aFailingChannelDoesNotHoldBackTheOthers() = test { h ->
        for (id in listOf(100L, 200L, 300L)) h.updates.channelMessage(id, "seen $id")
        assertEquals(listOf("seen 100", "seen 200", "seen 300"), h.texts(3))
        // replication trouble in one channel, and a channel the account can no longer read
        h.updates.channelErrors[100] = FakeAnswer.Error(500, "PERSISTENT_TIMESTAMP_OUTDATED")
        h.updates.channelErrors[300] = FakeAnswer.Error(400, "FROZEN_PARTICIPANT_MISSING")
        for (id in listOf(100L, 300L, 200L)) {
            h.updates.channelMessage(id, "missed $id", push = false)
            h.updates.channelTooLong(id)
        }
        assertEquals(listOf("missed 200"), h.texts(1))
        // the common box does not wait for the failing channel either
        h.updates.message(7, "common", push = false)
        h.updates.tooLong()
        assertEquals(listOf("common"), h.texts(1))
        h.updates.channelErrors.remove(100)
        assertEquals(listOf("missed 100"), withTimeout(10_000) { h.texts(1) })
        assertEquals(1, h.updates.channelDifferenceRequests.count { it.first == 300L }, "a channel refused with 400 is no longer fetched")
        h.manager.state.first { it != null && 300L !in it.channels }
    }

    @Test
    fun aChannelTelegramRefusesIsOneChannelResync() = test { h ->
        h.updates.channelMessage(300, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        h.updates.channelErrors[300] = FakeAnswer.Error(400, "CHANNEL_PRIVATE")
        h.updates.channelMessage(300, "missed", push = false)
        h.updates.channelTooLong(300)
        val events = mutableListOf<UpdateEvent>()
        while (events.none { it is UpdateEvent.ChannelResync }) events += h.next()
        events += h.drain(800)
        assertEquals(listOf(300L), events.filterIsInstance<UpdateEvent.ChannelResync>().map { it.channelId }, events.toString())
        assertEquals(1, h.updates.channelDifferenceRequests.size)
        withTimeout(10_000) { h.manager.state.first { it != null && 300L !in it.channels } }
    }

    @Test
    fun aGapOfAChannelWithoutAnAccessHashIsOneChannelResync() = test { h ->
        h.updates.channel(700)
        h.manager.rememberChannel(700, accessHash = null, pts = h.updates.channelPts(700))
        // a post after one never pushed, without the channel in its chats: the gap cannot be fetched
        h.updates.channelMessage(700, "missed", push = false)
        val next = h.updates.channelMessage(700, "next", push = false)
        h.updates.push(UpdateShort(UpdateNewChannelMessage(next, h.updates.channelPts(700), 1), 0))
        val events = mutableListOf<UpdateEvent>()
        while (events.none { it is UpdateEvent.ChannelResync }) events += h.next()
        events += h.drain(800)
        assertEquals(listOf(700L), events.filterIsInstance<UpdateEvent.ChannelResync>().map { it.channelId }, events.toString())
        assertEquals(emptyList(), events.flatMap(::textsOf))
        assertEquals(emptyList(), h.updates.channelDifferenceRequests)
        // forgotten: the next post with the channel starts it again
        h.updates.channelMessage(700, "after")
        assertEquals(listOf("after"), h.texts(1))
        h.quiet(800)
    }

    @Test
    fun channelTooLongOfAnUnknownChannelAsksTheAppToReloadIt() = test { h ->
        // channels the account has not heard of in this state, as after a login on a new device or a forgotten channel; the
        // hint is telegram's current pts, a difference from it would be empty and skip c0..c2 without a word
        h.updates.channel(400)
        repeat(3) { h.updates.channelMessage(400, "c$it", push = false) }
        h.updates.channelTooLong(400, push = false)
        h.updates.channel(500)
        h.updates.channelTooLong(500, pts = null, push = false)
        h.updates.tooLong()
        val events = mutableListOf<UpdateEvent>()
        while (!events.filterIsInstance<UpdateEvent.ChannelResync>().map { it.channelId }.containsAll(listOf(400L, 500L))) events += h.next()
        events += h.drain(800)
        assertEquals(setOf(400L, 500L), events.filterIsInstance<UpdateEvent.ChannelResync>().map { it.channelId }.toSet(), events.toString())
        assertEquals(emptyList(), h.updates.channelDifferenceRequests, "a channel started at the hint")
        assertEquals(emptyList(), events.filterIsInstance<UpdateEvent.Batch>().flatMap { it.updates }.filterIsInstance<UpdateChannelTooLong>())
        // pushed for a channel the manager has no pts of: the app hears of it too
        h.updates.channel(600)
        h.updates.channelTooLong(600)
        val pushed = mutableListOf<UpdateEvent>()
        while (pushed.none { it is UpdateEvent.ChannelResync }) pushed += h.next()
        pushed += h.drain(800)
        assertEquals(listOf(600L), pushed.filterIsInstance<UpdateEvent.ChannelResync>().map { it.channelId }, pushed.toString())
        assertEquals(emptyList(), h.updates.channelDifferenceRequests)
        // the app reloads the dialog and hands its pts on: the channel goes on from there
        h.manager.rememberChannel(400, 400L * 11, h.updates.channelPts(400))
        h.updates.channelMessage(400, "c3")
        assertEquals(listOf("c3"), h.texts(1))
        h.quiet(800)
        assertEquals(emptyList(), h.updates.channelDifferenceRequests)
    }

    @Test
    fun aShortMessageFromAnUnknownUserIsFetchedWithTheUser() = test { h ->
        // https://core.telegram.org/api/updates#recovering-gaps: an incomplete update needs the difference
        h.updates.message(8, "from a stranger")
        val batch = withTimeout(10_000) { h.next() as UpdateEvent.Batch }
        assertEquals(listOf("from a stranger"), batch.updates.mapNotNull(::textOf))
        assertEquals(listOf(8L), batch.users.map { (it as User).id })
        assertEquals(1, h.updates.differenceRequests.size)
        // now the user is known: the next short message is applied as it is
        h.updates.message(8, "again")
        assertEquals(listOf("again"), h.texts(1))
        h.quiet(800)
        assertEquals(1, h.updates.differenceRequests.size)
    }

    @Test
    fun ptsChangedFetchesTheState() = test { h ->
        h.updates.message(7, "hello", container = true)
        assertEquals(listOf("hello"), h.texts(1))
        h.updates.ptsChanged()
        h.manager.state.first { it?.pts == h.updates.pts }
        assertEquals(2, h.updates.stateRequests.get())
        h.updates.message(7, "after")
        // what lay between is skipped: the app hears of it once
        val events = mutableListOf<UpdateEvent>()
        while (events.flatMap(::textsOf).isEmpty()) events += h.next()
        events += h.drain(800)
        assertEquals(1, events.count { it == UpdateEvent.Resync }, events.toString())
        assertEquals(listOf("after"), events.flatMap(::textsOf))
        assertEquals(emptyList(), h.updates.differenceRequests, "the new pts came from updates.getState")
    }

    @Test
    fun openChannelsArePolled() = test { h ->
        h.updates.channelMessage(200, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        // posts telegram does not push reach an open channel by polling
        h.updates.channelMessage(200, "quiet 1", push = false)
        h.updates.channelMessage(200, "quiet 2", push = false)
        h.manager.openChannel(200)
        assertEquals(listOf("quiet 1", "quiet 2"), h.texts(2))
        h.manager.closeChannel(200)
        // the close goes in before a push that comes after it, and no poll is out once that push is handled
        h.updates.message(7, "closed", container = true)
        assertEquals(listOf("closed"), h.texts(1))
        h.updates.channelMessage(200, "unseen", push = false)
        h.quiet(1_500)
    }

    @Test
    fun withoutATimeoutAnOpenChannelIsPolledEverySecond() = test { h ->
        // https://core.telegram.org/api/updates#subscribing-to-updates-of-channels-supergroups
        h.updates.channelMessage(200, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        h.manager.openChannel(200)
        // the first poll at once, each next one a second after the answer to the one before
        while (h.updates.channelDifferenceTimes.count { it.first == 200L } < 4) delay(20)
        h.manager.closeChannel(200)
        val times = h.updates.channelDifferenceTimes.filter { it.first == 200L }.map { it.second }.take(4)
        assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 900 }, "polled more often than each second: $times")
        // three polls a second apart, with twice that as the bound
        assertTrue(times.last() - times.first() < 6_000, "not polled each second: $times")
    }

    @Test
    fun anOpenChannelIsPolledAfterTheTimeoutTelegramGives() = test { h ->
        h.updates.channelDifferenceTimeout = 2
        h.updates.channelMessage(200, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        h.manager.openChannel(200)
        while (h.updates.channelDifferenceTimes.count { it.first == 200L } < 2) delay(20)
        h.manager.closeChannel(200)
        val (first, second) = h.updates.channelDifferenceTimes.filter { it.first == 200L }.map { it.second }
        assertTrue(second - first >= 1_900, "the second poll came ${second - first} ms after the first, before telegram's 2 s")
    }

    @Test
    fun anOpenChannelIsFetchedRightAfterAReconnect() = test { h ->
        // telegram's timeout is long, so the regular poll would come much later
        h.updates.channelDifferenceTimeout = 60
        h.updates.channelMessage(200, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        h.manager.openChannel(200)
        while (h.updates.channelDifferenceRequests.none { it.first == 200L }) delay(20)
        // a post and an edit pushed into the connection that is going away are lost with it
        h.updates.channelMessage(200, "lost with the connection", push = false)
        h.cluster.servers.forEach { it.dropConnections() }
        assertEquals(listOf("lost with the connection"), withTimeout(10_000) { h.texts(1) })
        h.manager.closeChannel(200)
    }

    @Test
    fun onlyTheFirstTenOpenChannelsArePolled() = test { h ->
        val ids = (1001L..1011L).toList()
        ids.forEach { h.updates.channelMessage(it, "seen $it") }
        assertEquals(ids.map { "seen $it" }, h.texts(ids.size))
        ids.forEach { h.manager.openChannel(it) }
        val requests = h.updates.channelDifferenceRequests
        while (!ids.take(10).all { id -> requests.any { it.first == id } }) delay(20)
        // a round of polls later the eleventh still waits
        delay(1_500)
        assertTrue(requests.none { it.first == 1011L }, "the eleventh channel waits: $requests")
        // closing one of the first ten gives its place to the eleventh
        h.manager.closeChannel(1001)
        while (requests.none { it.first == 1011L }) delay(50)
        ids.drop(1).forEach { h.manager.closeChannel(it) }
    }

    @Test
    fun anOpenChannelWithoutAPtsIsPolledOnceItHasOne() = test { h ->
        h.updates.channelMessage(600, "unseen", push = false)
        h.manager.openChannel(600)
        delay(1_500)
        assertEquals(emptyList(), h.updates.channelDifferenceRequests, "nothing to ask without a pts")
        // the dialog brings the pts and the access hash: polling starts right away
        h.manager.rememberChannel(600, 600L * 11, pts = 1)
        assertEquals(listOf("unseen"), h.texts(1))
        h.manager.closeChannel(600)
    }

    @Test
    fun slicesAndDifferenceTooLong() = test { h ->
        h.updates.sliceSize = 2
        repeat(5) { h.updates.message(7, "m$it", push = false) }
        h.updates.tooLong()
        assertEquals(List(5) { "m$it" }, h.texts(5))
        assertEquals(3, h.updates.differenceRequests.size)

        h.updates.tooLongAfter = 1
        repeat(3) { h.updates.message(7, "old$it", push = false) }
        h.updates.tooLong()
        assertEquals(UpdateEvent.Resync, h.next())
        h.manager.state.first { it?.pts == h.updates.pts }
    }

    @Test
    fun thePeriodicStateCheckCatchesUpWhatWasNotPushed() = test(stateCheckMillis = 1_000) { h ->
        val states = h.updates.stateRequests.get()
        h.updates.message(7, "quiet", push = false)
        // 1 s plus at most a fifth of it
        val texts = h.texts(1)
        assertEquals(listOf("quiet"), texts)
        assertTrue(h.updates.stateRequests.get() > states, "found by updates.getState")
        assertEquals(1, h.updates.differenceRequests.size)
        h.manager.state.first { it?.pts == h.updates.pts }
    }

    @Test
    fun thePeriodicStateCheckWithNothingMissedSendsOnlyGetState() = test(stateCheckMillis = 500) { h ->
        val states = h.updates.stateRequests.get()
        val saved = h.manager.state.value
        while (h.updates.stateRequests.get() < states + 3) delay(20)
        h.quiet(300)
        assertEquals(emptyList(), h.updates.differenceRequests)
        assertEquals(saved, h.manager.state.value, "getState does not move the local state")
    }

    @Test
    fun aLocalStateAheadOfTheServerIsReplacedAtTheSecondCheck() = test(
        // a planted or broken state far ahead: every later update looked like a duplicate
        storage = InMemoryUpdateStateStorage().also { runBlocking { it.save(UpdateState(pts = 1_000_000, qts = 0, date = 0, seq = 0, channels = emptyMap())) } },
        stateCheckMillis = 500,
    ) { h ->
        withTimeout(10_000) { h.manager.state.first { it!!.pts < 1_000_000 } }
        h.updates.message(7, "after", container = true)
        assertEquals(listOf("after"), h.texts(1))
    }

    @Test
    fun aStateThatCannotBeReadNowIsReadAgainNotReplaced() = test { h ->
        h.updates.message(7, "before", container = true)
        assertEquals(listOf("before"), h.texts(1))
        val saved = h.manager.state.first { it?.pts == h.updates.pts }!!
        h.stop()
        h.updates.message(7, "missed", push = false)
        // the key store is busy at the first load; before, the manager stopped for good
        val failures = AtomicInteger(1)
        val busy = object : UpdateStateStorage {
            override suspend fun load(): UpdateState = if (failures.getAndDecrement() > 0) throw KeyStoreException("keystore busy") else saved

            override suspend fun save(state: UpdateState) = Unit

            override suspend fun clear() = Unit
        }
        val states = h.updates.stateRequests.get()
        val again = start(h.cluster, h.client, busy)
        assertEquals(listOf("missed"), again.texts(1))
        assertEquals(states, h.updates.stateRequests.get(), "not started over from updates.getState, which skips the missed message")
        again.stop()
    }

    @Test
    fun theStateKeepsTenThousandChannelsAtMost() = test { h ->
        repeat(10_001) { h.manager.rememberChannel(1_000L + it, 7L, 1) }
        val state = withTimeout(10_000) { h.manager.state.first { 11_000L in it!!.channels } }!!
        assertEquals(10_000, state.channels.size)
        assertTrue(1_000L !in state.channels, "the first added went first")
        // and lost its pts: the app hears of it once
        assertEquals(listOf(1_000L), h.drain(800).filterIsInstance<UpdateEvent.ChannelResync>().map { it.channelId })
    }

    @Test
    fun theCommonDifferenceIsCatchingUpUntilItEnds() = test { h ->
        // a manager not started has not caught up, though it is not catching up either
        assertEquals(false, UpdatesManager(h.client).caughtUp.value)
        h.updates.message(7, "before", container = true)
        assertEquals(listOf("before"), h.texts(1))
        assertEquals(false, h.manager.catchingUp.value)
        withTimeout(10_000) { h.manager.caughtUp.first { it } }
        h.updates.differenceDelayMillis = 1_000
        h.updates.message(7, "missed", push = false)
        h.cluster.servers.forEach { it.dropConnections() }
        withTimeout(10_000) { h.manager.catchingUp.first { it } }
        assertEquals(false, h.manager.caughtUp.value, "not caught up while the difference runs")
        assertEquals(listOf("missed"), h.texts(1))
        h.manager.catchingUp.first { !it }
        withTimeout(10_000) { h.manager.caughtUp.first { it } }
        assertEquals(1, h.updates.differenceRequests.size)
    }

    @Test
    fun channelDifferencesAndStateChecksAreNotCatchingUp() = test(stateCheckMillis = 500) { h ->
        h.updates.channelMessage(200, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        val seen = CopyOnWriteArrayList<Boolean>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { h.manager.catchingUp.collect { seen += it } }
        // every answer slow, so a request that counted would be seen
        h.cluster.servers.forEach { it.behaviour.answerDelayMillis = 300 }
        val states = h.updates.stateRequests.get()
        h.updates.channelMessage(200, "quiet", push = false)
        h.manager.openChannel(200)
        assertEquals(listOf("quiet"), h.texts(1))
        // a gap in the channel, filled by its own difference
        h.updates.channelMessage(200, "gap", push = false)
        h.updates.channelMessage(200, "after")
        assertEquals(listOf("gap", "after"), h.texts(2))
        withTimeout(10_000) { while (h.updates.stateRequests.get() < states + 2) delay(20) }
        h.manager.closeChannel(200)
        watch.cancel()
        assertEquals(listOf(false), seen)
        assertEquals(emptyList(), h.updates.differenceRequests)
    }

    @Test
    fun anOpenChannelsFirstPollAndAChannelGapCatchUpItsLaterPollsDoNot() = test { h ->
        h.updates.channelMessage(200, "seen")
        assertEquals(listOf("seen"), h.texts(1))
        val seen = CopyOnWriteArrayList<Set<Long>>()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { h.manager.channelsCatchingUp.collect { seen += it } }
        suspend fun settled(count: Int) {
            while (seen.size < count) delay(20)
        }
        // every answer slow, so a request that counted would be seen
        h.cluster.servers.forEach { it.behaviour.answerDelayMillis = 300 }
        h.updates.channelMessage(200, "quiet", push = false)
        h.manager.openChannel(200)
        assertEquals(listOf("quiet"), h.texts(1))
        settled(3)
        assertEquals(listOf(emptySet(), setOf(200L), emptySet()), seen.toList(), "the first poll")
        // the polls after it, each as slow
        val polls = h.updates.channelDifferenceRequests.count { it.first == 200L }
        while (h.updates.channelDifferenceRequests.count { it.first == 200L } < polls + 3) delay(20)
        assertEquals(3, seen.size, "later polls: $seen")
        h.manager.closeChannel(200)
        // the close goes in before a push that comes after it, and no poll is out once that push is handled
        h.updates.message(7, "closed", container = true)
        assertEquals(listOf("closed"), h.texts(1))
        // a gap in the closed channel, filled by its own difference
        h.updates.channelMessage(200, "gap", push = false)
        h.updates.channelMessage(200, "after")
        assertEquals(listOf("gap", "after"), h.texts(2))
        settled(5)
        watch.cancel()
        assertEquals(listOf(emptySet(), setOf(200L), emptySet(), setOf(200L), emptySet()), seen.toList())
        assertEquals(false, h.manager.catchingUp.value)
    }

    @Test
    fun aManagerStartedBeforeTheStoredSessionLoadsFollowsTheLogin() = runBlocking {
        // like an app: client and manager created at launch, before any call loads the stored session
        val sessionFile = Files.createTempFile("ktproto", ".session").toFile().also { it.delete() }
        val stateFile = Files.createTempFile("ktproto", ".updates").toFile().also { it.delete() }
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val first = TelegramClient(config(cluster).copy(storage = FileSessionStorage(sessionFile)))
                first.connect()
                first.login()
                val h = start(cluster, first, FileUpdateStateStorage(stateFile))
                h.updates.message(7, "seen", container = true)
                assertEquals(listOf("seen"), h.texts(1))
                h.stop()
                first.close()
                val saved = assertNotNull(FileUpdateStateStorage(stateFile).load())
                cluster.updates.message(7, "while away", push = false)

                val client = TelegramClient(config(cluster).copy(storage = FileSessionStorage(sessionFile)))
                val manager = UpdatesManager(client, FileUpdateStateStorage(stateFile), gapTimeoutMillis = 300)
                val received = Channel<UpdateEvent>(Channel.UNLIMITED)
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { manager.events.collect { received.send(it) } }
                manager.start()
                client.connect()
                val second = Harness(cluster, client, manager, received, collector)
                assertEquals(listOf("while away"), second.texts(1))
                // from the saved state; the connect's UpdatesGap, handled after it, may ask once more from the new one
                assertEquals(saved.pts, cluster.updates.differenceRequests.first())
                assertTrue(cluster.updates.differenceRequests.all { it >= saved.pts })
                second.updates.message(7, "live", container = true)
                assertEquals(listOf("live"), second.texts(1))
                second.stop()
                client.close()
            }
        }
        sessionFile.delete()
        stateFile.delete()
        Unit
    }

    @Test
    fun aRestartCatchesUpFromTheSavedState() = runBlocking {
        val file = Files.createTempFile("ktproto", ".updates").toFile().also { it.delete() }
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster))
                client.connect()
                client.login()
                val first = start(cluster, client, FileUpdateStateStorage(file))
                first.updates.message(7, "seen", container = true)
                assertEquals(listOf("seen"), first.texts(1))
                first.stop()
                val saved = assertNotNull(FileUpdateStateStorage(file).load())
                assertEquals(cluster.updates.pts, saved.pts)

                cluster.updates.message(7, "while away", push = false)
                val second = start(cluster, client, FileUpdateStateStorage(file))
                assertEquals(listOf("while away"), second.texts(1))
                assertEquals(listOf(saved.pts), cluster.updates.differenceRequests)

                client.invoke(LogOut)
                second.manager.state.first { it == null }
                delay(200)
                assertNull(FileUpdateStateStorage(file).load())
                second.stop()
                client.close()
            }
        }
        file.delete()
        Unit
    }

    private fun textsOf(event: UpdateEvent): List<String> = (event as? UpdateEvent.Batch)?.updates?.mapNotNull(::textOf).orEmpty()

    /** like an app's database writer: the texts it wrote, in order, and a hang on [hangOn] like a process killed while it writes */
    private fun UpdatesManager.writer(written: Channel<String>, hangOn: String? = null) = addDurableConsumer { event ->
        val texts = textsOf(event)
        if (hangOn != null && hangOn in texts) awaitCancellation()
        texts.forEach { written.send(it) }
    }

    @Test
    fun aRestartFetchesAgainWhatTheDurableConsumerHadNotWritten() = runBlocking {
        val storage = InMemoryUpdateStateStorage()
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster))
                client.connect()
                client.login()
                val written = Channel<String>(Channel.UNLIMITED)
                val first = UpdatesManager(client, storage, gapTimeoutMillis = 300)
                first.writer(written, hangOn = "lost")
                first.start()
                withTimeout(10_000) { first.state.first { it != null } }
                cluster.updates.message(7, "seen", container = true)
                assertEquals("seen", withTimeout(10_000) { written.receive() })
                val seen = cluster.updates.pts
                withTimeout(10_000) { first.state.first { it?.pts == seen } }

                // the write of "lost" never ends: past the second between saves the state stays before it, also when the
                // manager closes (the process dies) with the write unfinished
                cluster.updates.message(7, "lost", container = true)
                delay(2_500)
                assertEquals(seen, storage.load()?.pts)
                first.close()
                assertEquals(seen, storage.load()?.pts)

                // the next start fetches it again
                val second = UpdatesManager(client, storage, gapTimeoutMillis = 300)
                second.writer(written)
                second.start()
                assertEquals("lost", withTimeout(10_000) { written.receive() })
                assertEquals(listOf(seen), cluster.updates.differenceRequests)
                withTimeout(10_000) { second.state.first { it?.pts == cluster.updates.pts } }
                second.close()
                client.close()
            }
        }
    }

    @Test
    fun aFinalDifferenceIsSavedOnlyAfterTheDurableConsumerWroteIt() = runBlocking {
        val storage = InMemoryUpdateStateStorage()
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = loggedIn(cluster)
                val written = Channel<String>(Channel.UNLIMITED)
                val manager = UpdatesManager(client, storage, gapTimeoutMillis = 300)
                manager.writer(written, hangOn = "missed")
                manager.start()
                withTimeout(10_000) { manager.state.first { it != null } }
                cluster.updates.message(7, "seen", container = true)
                assertEquals("seen", withTimeout(10_000) { written.receive() })
                val seen = cluster.updates.pts
                withTimeout(10_000) { manager.state.first { it?.pts == seen } }

                // the last answer of a catch up, a final updates.difference: its state waits for the write of its message
                cluster.updates.message(7, "missed", push = false)
                cluster.updates.tooLong()
                withTimeout(10_000) { while (cluster.updates.differenceRequests.isEmpty()) delay(20) }
                delay(1_500)
                assertEquals(seen, storage.load()?.pts)
                manager.close()
                assertEquals(seen, storage.load()?.pts)
                client.close()
            }
        }
    }

    /** the manager stopped after it applied updates and before it handed them on: [UpdatesManager.close] saves no state past them */
    @Test
    fun aCloseBetweenApplyingAndHandingOnKeepsTheSavedState() {
        val storage = InMemoryUpdateStateStorage()
        test(storage = storage, stateCheckMillis = 500) { h ->
            h.updates.channelMessage(200, "seen")
            assertEquals(listOf("seen"), h.texts(1))
            val before = h.updates.pts
            withTimeout(10_000) { h.manager.state.first { it?.channels?.containsKey(200L) == true } }
            // the next state check waits for its answer
            val asked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            h.cluster.servers.forEach { server ->
                server.rpc.on(GetState.CONSTRUCTOR_ID) {
                    asked.complete(Unit)
                    answer.await()
                    FakeAnswer.Result(State(pts = h.updates.pts, qts = h.updates.qts, date = 0, seq = h.updates.seq, unreadCount = 0))
                }
            }
            withTimeout(10_000) { asked.await() }
            // pushed meanwhile: a message, applied once the check is answered, and a channel to fetch right after it, slowly
            h.updates.channelDifferenceDelayMillis = 2_000
            h.updates.message(7, "lost", container = true)
            h.updates.channelMessage(200, "behind", push = false)
            h.updates.channelTooLong(200)
            delay(300)
            answer.complete(Unit)
            withTimeout(10_000) { h.manager.channelsCatchingUp.first { 200L in it } }
            delay(300)
            h.manager.close()
            assertEquals(before, storage.load()?.pts)
            // the next start fetches it again
            h.updates.channelDifferenceDelayMillis = 0
            val again = start(h.cluster, h.client, storage)
            assertEquals(listOf("lost"), again.texts(1))
            again.stop()
        }
    }

    /**
     * an own delete answers only `messages.affectedMessages`: it reaches the durable consumer as `updateDeleteMessages`, once,
     * in the common box's order (waiting in a gap, closing one) and before a state that covers it is saved
     */
    @Test
    fun anOwnDeleteReachesTheDurableConsumerOnceInPtsOrder() = runBlocking {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val storage = InMemoryUpdateStateStorage()
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster).copy(logger = { lines += it }))
                client.connect()
                client.login()
                // as on telegram: ids deleted before count 0
                val deleted = HashSet<Int>()
                val answered = Channel<Int>(Channel.UNLIMITED)
                val hold = AtomicReference<CompletableDeferred<Unit>?>()
                cluster.servers.forEach { server ->
                    server.rpc.on(DeleteMessages.CONSTRUCTOR_ID) { request ->
                        val ids = synchronized(deleted) { DeleteMessages.decode(request).id.filter(deleted::add) }
                        if (ids.isNotEmpty()) cluster.updates.deleteMessages(ids, push = false)
                        val pts = cluster.updates.pts
                        answered.send(pts)
                        hold.get()?.await()
                        FakeAnswer.Result(AffectedMessages(pts, ids.size))
                    }
                }
                val written = Channel<String>(Channel.UNLIMITED)
                val savedFirst = CopyOnWriteArrayList<String>()
                val manager = UpdatesManager(client, storage, gapTimeoutMillis = 1_000)
                manager.addDurableConsumer { event ->
                    for (update in (event as? UpdateEvent.Batch)?.updates.orEmpty()) {
                        if (update is UpdateDeleteMessages) {
                            if (update.ptsCount > 0 && (storage.load()?.pts ?: 0) >= update.pts) savedFirst += describeUpdate(update)
                            written.send(describeUpdate(update))
                        }
                        textOf(update)?.let { written.send(it) }
                    }
                }
                manager.start()
                withTimeout(10_000) { manager.state.first { it != null } }
                suspend fun next() = withTimeout(10_000) { written.receive() }
                val hello = cluster.updates.message(7, "hello", container = true)
                val old = cluster.updates.message(7, "old")
                assertEquals(listOf("hello", "old"), listOf(next(), next()))

                client.invoke(DeleteMessages(id = listOf(hello.id)))
                assertEquals("updateDeleteMessages ids ${hello.id} pts ${answered.receive()}/1", next())

                // a gap before it: it waits for the message before it
                val missed = cluster.updates.message(7, "missed", push = false)
                val missedPush = cluster.updates.last!!
                client.invoke(DeleteMessages(id = listOf(missed.id)))
                val second = answered.receive()
                cluster.updates.push(missedPush)
                assertEquals(listOf("missed", "updateDeleteMessages ids ${missed.id} pts $second/1"), listOf(next(), next()))

                // a message pushed before the answer waits in a gap the answer closes
                val asked = cluster.updates.differenceRequests.size
                hold.set(CompletableDeferred())
                val call = async { client.invoke(DeleteMessages(id = listOf(old.id))) }
                val third = answered.receive()
                cluster.updates.message(7, "after")
                withTimeout(10_000) { while (lines.none { "common pts ${third + 1}/1 after a gap at ${third - 1}, waits" in it }) delay(10) }
                hold.getAndSet(null)!!.complete(Unit)
                call.await()
                assertEquals(listOf("updateDeleteMessages ids ${old.id} pts $third/1", "after"), listOf(next(), next()))
                assertEquals(asked, cluster.updates.differenceRequests.size, "the answer closed the gap")

                // deleted before: pts_count 0 still says the message is not there
                client.invoke(DeleteMessages(id = listOf(hello.id)))
                assertEquals("updateDeleteMessages ids ${hello.id} pts ${answered.receive()}/0", next())

                // a catch up brings none of them again
                cluster.updates.tooLong()
                withTimeout(10_000) { while (cluster.updates.differenceRequests.size == asked) delay(20) }
                assertNull(withTimeoutOrNull(800) { written.receive() })
                assertEquals(emptyList(), savedFirst)
                withTimeout(10_000) { manager.state.first { it?.pts == cluster.updates.pts } }
                manager.close()
                client.close()
            }
        }
    }

    @Test
    fun theEventsReachCollectorsAfterTheDurableConsumerWroteThem() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster))
                client.connect()
                client.login()
                val manager = UpdatesManager(client, gapTimeoutMillis = 300)
                val written = Collections.synchronizedSet(mutableSetOf<String>())
                manager.addDurableConsumer { event ->
                    val texts = textsOf(event)
                    if (texts.isNotEmpty()) delay(300)
                    written += texts
                }
                val unwritten = CopyOnWriteArrayList<String>()
                val seen = Channel<String>(Channel.UNLIMITED)
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    manager.events.collect { event -> textsOf(event).forEach { if (it !in written) unwritten += it; seen.send(it) } }
                }
                manager.start()
                withTimeout(10_000) { manager.state.first { it != null } }
                cluster.updates.message(7, "one", container = true)
                cluster.updates.message(7, "two", container = true)
                assertEquals(listOf("one", "two"), withTimeout(10_000) { listOf(seen.receive(), seen.receive()) })
                assertEquals(emptyList(), unwritten)
                collector.cancel()
                manager.close()
                client.close()
            }
        }
    }

    @Test
    fun aDurableConsumerThatFailsStopsTheSavesOfThisRun() = runBlocking {
        val storage = InMemoryUpdateStateStorage()
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster))
                client.connect()
                client.login()
                val manager = UpdatesManager(client, storage, gapTimeoutMillis = 300)
                manager.addDurableConsumer { event -> if ("broken" in textsOf(event)) error("disk full") }
                val seen = Channel<String>(Channel.UNLIMITED)
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { manager.events.collect { event -> textsOf(event).forEach { seen.send(it) } } }
                manager.start()
                val before = withTimeout(10_000) { manager.state.first { it != null } }!!.pts
                cluster.updates.message(7, "broken", container = true)
                cluster.updates.message(7, "after", container = true)
                // the others still hear of both, the state stays before the one never written
                assertEquals(listOf("broken", "after"), withTimeout(10_000) { listOf(seen.receive(), seen.receive()) })
                delay(2_000)
                assertEquals(before, storage.load()?.pts)
                collector.cancel()
                manager.close()
                assertEquals(before, storage.load()?.pts)
                client.close()
            }
        }
    }

    /** [manager] on [client] started, with [peers] before it, a collector into the harness and its first state in */
    private suspend fun CoroutineScope.started(cluster: FakeCluster, client: TelegramClient, manager: UpdatesManager, peers: PeerCache? = null): Harness {
        val received = Channel<UpdateEvent>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { manager.events.collect { received.send(it) } }
        peers?.start()
        manager.start()
        withTimeout(10_000) { manager.state.first { it != null } }
        return Harness(cluster, client, manager, received, collector)
    }

    private suspend fun loggedIn(cluster: FakeCluster): TelegramClient = TelegramClient(config(cluster)).apply {
        connect()
        login()
    }

    @Test
    fun theFirstCatchUpAfterAStartAsksForAPtsTotalLimit() = runBlocking {
        val storage = InMemoryUpdateStateStorage()
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = loggedIn(cluster)
                val limit: (Boolean) -> Int? = { first -> if (first) 1000 else null }
                val first = started(cluster, client, UpdatesManager(client, storage, gapTimeoutMillis = 300, ptsTotalLimit = limit))
                first.updates.message(7, "seen", container = true)
                assertEquals(listOf("seen"), first.texts(1))
                first.stop()
                cluster.updates.message(7, "while away", push = false)
                // the catch up of the next start carries the limit, a later gap's difference does not
                val second = started(cluster, client, UpdatesManager(client, storage, gapTimeoutMillis = 300, ptsTotalLimit = limit))
                assertEquals(listOf("while away"), second.texts(1))
                second.updates.message(7, "lost", push = false)
                second.updates.message(7, "after", container = true)
                assertEquals(setOf("lost", "after"), second.texts(2).toSet())
                assertEquals(listOf(1000, null), cluster.updates.differenceTotalLimits)
                second.stop()
                client.close()
            }
        }
    }

    @Test
    fun aKnownUsersShortMessageAfterAColdStartIsCompleteAndAnUnknownMentionIsNot() = runBlocking {
        val storage = InMemoryUpdateStateStorage()
        val file = Files.createTempFile("ktproto", ".peers").toFile().also { it.delete() }
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = loggedIn(cluster)
                val firstManager = UpdatesManager(client, storage, gapTimeoutMillis = 300)
                val firstPeers = PeerCache(client, FilePeerStorage(file), firstManager)
                val first = started(cluster, client, firstManager, firstPeers)
                first.updates.message(7, "hello", container = true)
                assertEquals(listOf("hello"), first.texts(1))
                first.stop()
                firstPeers.close()

                // a cold start: no user seen with an update yet, the peer cache's file has user 7
                val manager = UpdatesManager(client, storage, gapTimeoutMillis = 300)
                val peers = PeerCache(client, FilePeerStorage(file), manager)
                val h = started(cluster, client, manager, peers)
                withTimeout(10_000) { while (cluster.updates.differenceRequests.isEmpty()) delay(20) }
                withTimeout(10_000) { manager.catchingUp.first { !it } }
                val asked = cluster.updates.differenceRequests.size
                h.updates.message(7, "short")
                assertEquals(listOf("short"), h.texts(1))
                h.quiet(800)
                assertEquals(asked, cluster.updates.differenceRequests.size, "a getDifference for a user the peer cache knows")
                // a mention of a user nobody saw makes a short message incomplete
                h.updates.message(7, "hi you", entities = listOf(MessageEntityMentionName(0, 2, 9)))
                assertEquals(listOf("hi you"), h.texts(1))
                assertEquals(asked + 1, cluster.updates.differenceRequests.size)
                h.stop()
                peers.close()
                client.close()
            }
        }
        file.delete()
        Unit
    }

    @Test
    fun aGapWaitsASecondByDefault() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = loggedIn(cluster)
                val h = started(cluster, client, UpdatesManager(client))
                h.updates.message(7, "seen", container = true)
                assertEquals(listOf("seen"), h.texts(1))
                h.updates.message(7, "lost", push = false)
                val pushed = System.nanoTime() / 1_000_000
                h.updates.message(7, "after", container = true)
                assertEquals(setOf("lost", "after"), h.texts(2).toSet())
                assertEquals(1, cluster.updates.differenceRequests.size)
                // the gap shows once "after" arrives, after it was pushed: the difference comes a second after that at the earliest
                val waited = cluster.updates.differenceTimes.single() - pushed
                assertTrue(waited >= 900, "the gap was filled after $waited ms")
                h.stop()
                client.close()
            }
        }
    }

    @Test
    fun repeatedDifferenceTooLongBacksOff() {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        test(logger = { lines += it }) { h ->
            h.updates.tooLongAnswers.set(3)
            h.updates.message(7, "missed", push = false)
            h.updates.tooLong()
            val events = mutableListOf<UpdateEvent>()
            while (events.count { it == UpdateEvent.Resync } < 3) events += h.next()
            while (h.updates.differenceTimes.size < 4) delay(20)
            events += h.drain(800)
            assertEquals(3, events.count { it == UpdateEvent.Resync }, events.toString())
            val times = h.updates.differenceTimes.toList()
            assertEquals(4, times.size, "$times")
            // the first too long is followed at once, the next ones after 1 s and 2 s
            assertEquals(
                listOf("(2 in a row): the next request in 1 s", "(3 in a row): the next request in 2 s"),
                lines.filter { "difference too long again" in it }.map { it.substringAfter("again ") },
            )
            assertTrue(times[2] - times[1] >= 900, "$times")
            assertTrue(times[3] - times[2] >= 1_900, "$times")
        }
    }

    @Test
    fun updateDcOptionsAreMergedIntoTheClientsAddresses() = test { h ->
        val dc2 = h.cluster.dc(2)
        val moved = DcOption(id = 2, ipAddress = "127.0.0.2", port = dc2.port + 1)
        h.updates.push(UpdateShort(UpdateDcOptions(listOf(moved)), (System.currentTimeMillis() / 1000).toInt()))
        // the app hears of it too
        val batch = assertIs<UpdateEvent.Batch>(h.next())
        assertTrue(batch.updates.single() is UpdateDcOptions)
        // dc 2's regular ipv4 address is the new one, kept with the session; the other dcs keep theirs
        var dcs = assertNotNull(h.client.config.storage.load()).dcs
        while (dcs.none { it.host == "127.0.0.2" }) {
            delay(20)
            dcs = assertNotNull(h.client.config.storage.load()).dcs
        }
        assertEquals(listOf("127.0.0.2:${dc2.port + 1}"), dcs.filter { it.id == 2 && !it.media && !it.ipv6 }.map { "${it.host}:${it.port}" })
        assertTrue(dcs.any { it.id == 1 }, "dc 1 lost its address")
    }

    @Test
    fun sessionEndedElsewhereStopsTheManager() = endedLoginStopsTheManager("SESSION_REVOKED")

    @Test
    fun aLoginTelegramEndedForTwoConnectionsAtOnceStopsTheManager() = endedLoginStopsTheManager("AUTH_KEY_DUPLICATED")

    private fun endedLoginStopsTheManager(error: String) = runBlocking {
        val storage = InMemoryUpdateStateStorage()
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val client = TelegramClient(config(cluster))
                client.connect()
                client.login()
                val h = start(cluster, client, storage)
                assertNotNull(storage.load())
                val loggedOut = async(start = CoroutineStart.UNDISPATCHED) { client.events.first { it is ClientEvent.AuthorizationChanged } }
                cluster.revokeAuthorization(client.userId!!, error)
                // the manager's own getDifference gets the error; the client ends the login, the manager follows
                h.updates.tooLong()
                assertEquals(ClientEvent.AuthorizationChanged(null, error), withTimeout(10_000) { loggedOut.await() })
                h.manager.state.first { it == null }
                assertEquals(false, h.manager.caughtUp.value)
                delay(200)
                assertNull(storage.load())
                assertNull(client.userId)
                // nothing asks again: no catching up for ever on a login that is gone
                val asked = h.updates.differenceRequests.size
                delay(1_500)
                assertEquals(asked, h.updates.differenceRequests.size)
                h.stop()
                client.close()
            }
        }
    }

    @Test
    fun stateEncoding() = runBlocking {
        val state = UpdateState(pts = 10, qts = 2, date = 1_700_000_000, seq = 5, channels = mapOf(1L to ChannelUpdateState(7, 99L), 2L to ChannelUpdateState(3, null)))
        assertEquals(state, UpdateState.decode(state.encode()))
        val file = File(Files.createTempDirectory("ktproto").toFile(), "state")
        val storage = FileUpdateStateStorage(file)
        storage.save(state)
        assertEquals(state, storage.load())
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(storage.load())
        storage.clear()
        assertNull(storage.load())
    }

    /** every update in the schema that carries pts_count or qts is put into the right box */
    @Test
    fun everySequencedUpdateOfTheSchemaIsClassified() {
        val schema = File("../schema/api.tl").readLines()
        val line = Regex("""^(update\w+)#[0-9a-f]+ (.*) = Update;$""")
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        var checked = 0
        for (match in schema.mapNotNull { line.find(it) }) {
            val (name, fields) = match.destructured
            val expected = when {
                "pts_count:int" in fields -> if ("Channel" in name) 5L else UpdatesManager.COMMON
                Regex("""(^| )qts:int""").containsMatchIn(fields) -> UpdatesManager.QTS
                else -> continue
            }
            val type = Class.forName("cn.ellerotta.ktproto.api.types." + name.replaceFirstChar { it.uppercase() })
            val update = allocate.invoke(unsafe, type)
            type.declaredFields.firstOrNull { it.name == "channelId" }?.apply { isAccessible = true }?.set(update, 5L)
            type.declaredFields.firstOrNull { it.name == "message" && it.type.simpleName == "TypeMessage" }
                ?.apply { isAccessible = true }
                ?.set(update, Message(id = 1, peerId = PeerChannel(5), date = 0, message = ""))
            val info = assertNotNull(ptsInfo(update as TypeUpdate), "$name is not classified")
            assertEquals(expected, info.box, name)
            checked++
        }
        assertEquals(33, checked)
    }

    /**
     * journal 0219: an answer's updates go on as the answer is received, not when its caller resumes. the caller's dispatcher is
     * held (an app's busy main thread) from before the answer until after a push that came behind it: the answer's count (2)
     * comes out first and the push's (7) last. before, the push came out first and the answer's old count after it
     */
    @Test
    fun anAnswersUpdatesGoOnBeforeAPushBehindItWhileItsCallerWaits() = test { h ->
        fun counts(count: Int) = MessageReactions(results = listOf(ReactionCount(reaction = ReactionEmoji("👍"), count = count)))
        val received = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        h.cluster.servers.forEach { server ->
            server.rpc.on(SendReaction.CONSTRUCTOR_ID) {
                received.complete(Unit)
                answer.await()
                FakeAnswer.Result(Updates(listOf(UpdateMessageReactions(PeerUser(7), 5, reactions = counts(2))), emptyList(), emptyList(), 0, 0))
            }
        }
        val caller = Executors.newSingleThreadExecutor()
        try {
            val call = launch(caller.asCoroutineDispatcher()) { h.client.invoke(SendReaction(peer = InputPeerUser(7, 21), msgId = 5)) }
            received.await()
            // the caller waits for its answer: its thread is free, and now held
            val held = CountDownLatch(1)
            val holding = CountDownLatch(1)
            caller.execute { holding.countDown(); held.await() }
            holding.await()
            answer.complete(Unit)
            // a call after it on the same connection comes back after its answer
            h.client.invoke(GetNearestDc)
            h.updates.push(UpdateShort(UpdateMessageReactions(PeerUser(7), 5, reactions = counts(7)), 0))
            val shown = mutableListOf<Int>()
            withTimeoutOrNull(1_500) {
                while (shown.size < 2) {
                    val event = h.next()
                    if (event is UpdateEvent.Batch) shown += event.updates.filterIsInstance<UpdateMessageReactions>().flatMap { it.reactions.results.map { r -> r.count } }
                }
            }
            held.countDown()
            call.join()
            while (shown.size < 2) {
                val event = h.next()
                if (event is UpdateEvent.Batch) shown += event.updates.filterIsInstance<UpdateMessageReactions>().flatMap { it.reactions.results.map { r -> r.count } }
            }
            assertEquals(listOf(2, 7), shown)
        } finally {
            caller.shutdownNow()
        }
    }
}

private fun textOf(update: TypeUpdate): String? {
    val message = when (update) {
        is UpdateNewMessage -> update.message
        is UpdateNewChannelMessage -> update.message
        else -> return null
    }
    return (message as? Message)?.message
}
