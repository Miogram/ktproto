package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.channels.JoinChannel
import cn.ellerotta.ktproto.api.functions.messages.ImportChatInvite
import cn.ellerotta.ktproto.api.functions.updates.GetChannelDifference
import cn.ellerotta.ktproto.api.functions.updates.GetDifference
import cn.ellerotta.ktproto.api.functions.updates.GetState
import cn.ellerotta.ktproto.api.types.ChannelMessagesFilterEmpty
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.UpdateChannel
import cn.ellerotta.ktproto.api.types.UpdateDeleteMessages
import cn.ellerotta.ktproto.api.types.UpdateEditMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.messages.ChatInviteJoinResultOk
import cn.ellerotta.ktproto.api.types.messages.ChatInviteJoinResultWebView
import cn.ellerotta.ktproto.api.types.updates.ChannelDifference
import cn.ellerotta.ktproto.api.types.updates.ChannelDifferenceEmpty
import cn.ellerotta.ktproto.api.types.updates.ChannelDifferenceTooLong
import cn.ellerotta.ktproto.api.types.updates.Difference
import cn.ellerotta.ktproto.api.types.updates.DifferenceEmpty
import cn.ellerotta.ktproto.api.types.updates.DifferenceSlice
import cn.ellerotta.ktproto.api.types.updates.DifferenceTooLong
import cn.ellerotta.ktproto.api.types.updates.State
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** the update boxes of the fake cluster, called without a client */
class FakeUpdatesTest {
    private suspend fun <R> FakeCluster.call(function: TlFunction<R>): Any {
        val server = dc(2)
        val answer = server.rpc.dispatch(FakeCall(server, null, null), TlReader(function.toByteArray()))
        return when (answer) {
            is FakeAnswer.Result -> function.decodeResult(TlReader(answer.value.toByteArray())) as Any
            is FakeAnswer.Error -> answer
            is FakeAnswer.Raw -> answer.bytes
        }
    }

    @Test
    fun differenceCoversWhatWasNotPushed() = runBlocking {
        FakeCluster().use { cluster ->
            val updates = cluster.updates
            val start = assertIs<State>(cluster.call(GetState))
            assertIs<DifferenceEmpty>(cluster.call(GetDifference(pts = start.pts, date = start.date, qts = start.qts)))

            updates.message(fromId = 7, text = "one", push = false)
            updates.deleteMessages(listOf(1, 2), push = false)
            val two = updates.message(fromId = 8, text = "two", push = false)
            updates.editMessage(Message(id = two.id, fromId = two.fromId, peerId = two.peerId, date = two.date, editDate = two.date + 1, message = "two, edited"), push = false)
            assertEquals(start.pts + 5, updates.pts)

            val difference = assertIs<Difference>(cluster.call(GetDifference(pts = start.pts, date = start.date, qts = 0)))
            assertEquals(listOf("one", "two"), difference.newMessages.map { (it as cn.ellerotta.ktproto.api.types.Message).message })
            assertIs<UpdateDeleteMessages>(difference.otherUpdates[0])
            assertEquals("two, edited", (assertIs<UpdateEditMessage>(difference.otherUpdates[1]).message as Message).message)
            assertEquals(setOf(7L, 8L), difference.users.map { (it as cn.ellerotta.ktproto.api.types.User).id }.toSet())
            assertEquals(updates.pts, difference.state.pts)
            assertEquals(listOf(start.pts, start.pts), updates.differenceRequests)
        }
    }

    @Test
    fun aSentMessageTakesTheNextPtsAndIsInTheDifference() = runBlocking {
        FakeCluster().use { cluster ->
            val updates = cluster.updates
            val start = assertIs<State>(cluster.call(GetState))
            val sent = Message(out = true, id = 40, peerId = PeerUser(7), date = 1, message = "from another fake")
            assertEquals(start.pts + 1, updates.sent(sent))
            assertEquals(start.pts + 1, updates.pts)
            val difference = assertIs<Difference>(cluster.call(GetDifference(pts = start.pts, date = start.date, qts = 0)))
            assertEquals(listOf("from another fake"), difference.newMessages.map { (it as Message).message })
        }
    }

    @Test
    fun slicesAndTooLong() = runBlocking {
        FakeCluster().use { cluster ->
            val updates = cluster.updates
            updates.sliceSize = 2
            repeat(5) { updates.message(fromId = 7, text = "m$it", push = false) }
            val first = assertIs<DifferenceSlice>(cluster.call(GetDifference(pts = 1, date = 0, qts = 0)))
            assertEquals(2, first.newMessages.size)
            assertEquals(3, first.intermediateState.pts)
            val last = assertIs<Difference>(cluster.call(GetDifference(pts = 5, date = 0, qts = 0)))
            assertEquals(1, last.newMessages.size)

            updates.tooLongAfter = 3
            assertEquals(6, assertIs<DifferenceTooLong>(cluster.call(GetDifference(pts = 1, date = 0, qts = 0))).pts)
        }
    }

    @Test
    fun channelDifference() = runBlocking {
        FakeCluster().use { cluster ->
            val updates = cluster.updates
            val channel = updates.channel(100)
            val input = InputChannel(channel.id, channel.accessHash!!)
            updates.channelMessage(100, "post 1", push = false)
            updates.channelMessage(100, "post 2", push = false)

            val difference = assertIs<ChannelDifference>(cluster.call(GetChannelDifference(channel = input, filter = ChannelMessagesFilterEmpty, pts = 1, limit = 100)))
            assertEquals(true, difference.final)
            assertEquals(3, difference.pts)
            assertEquals(2, difference.newMessages.size)
            assertIs<ChannelDifferenceEmpty>(cluster.call(GetChannelDifference(channel = input, filter = ChannelMessagesFilterEmpty, pts = 3, limit = 100)))

            updates.tooLongAfter = 1
            val tooLong = assertIs<ChannelDifferenceTooLong>(cluster.call(GetChannelDifference(channel = input, filter = ChannelMessagesFilterEmpty, pts = 1, limit = 100)))
            assertEquals(3, (tooLong.dialog as cn.ellerotta.ktproto.api.types.Dialog).pts)

            val wrongHash = cluster.call(GetChannelDifference(channel = InputChannel(100, 1), filter = ChannelMessagesFilterEmpty, pts = 1, limit = 100))
            assertEquals(FakeAnswer.Error(400, "CHANNEL_INVALID"), wrongHash)
        }
    }

    @Test
    fun joinsAnswerAJoinResult() = runBlocking {
        FakeCluster().use { cluster ->
            val updates = cluster.updates
            val channel = updates.channel(100)
            val joined = assertIs<ChatInviteJoinResultOk>(cluster.call(JoinChannel(channel = InputChannel(channel.id, channel.accessHash!!))))
            val box = assertIs<Updates>(joined.updates)
            assertEquals(100, assertIs<UpdateChannel>(box.updates.single()).channelId)
            assertEquals(listOf(100L), box.chats.map { (it as cn.ellerotta.ktproto.api.types.Channel).id })
            assertEquals(FakeAnswer.Error(400, "CHANNEL_INVALID"), cluster.call(JoinChannel(channel = InputChannel(100, 1))))

            updates.invites["abc"] = 100
            assertIs<ChatInviteJoinResultOk>(cluster.call(ImportChatInvite("abc")))
            assertEquals(FakeAnswer.Error(400, "INVITE_HASH_INVALID"), cluster.call(ImportChatInvite("nope")))

            updates.joinGuards[100] = 9
            val check = assertIs<ChatInviteJoinResultWebView>(cluster.call(ImportChatInvite("abc")))
            assertEquals(9, check.botId)
            assertEquals(listOf(9L), check.users.map { (it as cn.ellerotta.ktproto.api.types.User).id })
        }
    }
}
