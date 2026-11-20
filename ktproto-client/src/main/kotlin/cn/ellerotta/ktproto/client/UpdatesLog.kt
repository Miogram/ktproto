package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageEmpty
import cn.ellerotta.ktproto.api.types.MessageService
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerChat
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeMessage
import cn.ellerotta.ktproto.api.types.TypePeer
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.api.types.UpdateDeleteChannelMessages
import cn.ellerotta.ktproto.api.types.UpdateDeleteMessages
import cn.ellerotta.ktproto.api.types.UpdateEditChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateEditMessage
import cn.ellerotta.ktproto.api.types.UpdateNewChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.UpdateShort
import cn.ellerotta.ktproto.api.types.UpdateShortChatMessage
import cn.ellerotta.ktproto.api.types.UpdateShortMessage
import cn.ellerotta.ktproto.api.types.UpdateShortSentMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UpdatesCombined
import cn.ellerotta.ktproto.api.types.UpdatesTooLong

// what the updates manager tells the protocol log: constructors with the chats, message ids and pts they carry, never a text,
// so a report can say which update came and what became of it (journal 0194)

/** the lines [updates] gives the log, one per update, each after [from] ("push", "result"); typing and statuses in short updates are left out */
internal fun updatesLines(updates: TypeUpdates, from: String): List<String> = when (updates) {
    UpdatesTooLong -> listOf("$from updatesTooLong")
    // short updates bring typing and online statuses by the dozen: only the ones in a sequence
    is UpdateShort -> if (ptsInfo(updates.update) != null) listOf("$from ${describeUpdate(updates.update)}") else emptyList()
    is UpdateShortMessage -> listOf("$from updateShortMessage u${updates.userId} msg ${updates.id} pts ${updates.pts}/${updates.ptsCount}")
    is UpdateShortChatMessage -> listOf("$from updateShortChatMessage c${updates.chatId} msg ${updates.id} pts ${updates.pts}/${updates.ptsCount}")
    is UpdateShortSentMessage -> listOf("$from updateShortSentMessage msg ${updates.id} pts ${updates.pts}/${updates.ptsCount}")
    is Updates -> updates.updates.map { "$from ${describeUpdate(it)}${seqOf(updates.seq, updates.seq)}" }
    is UpdatesCombined -> updates.updates.map { "$from ${describeUpdate(it)}${seqOf(updates.seqStart, updates.seq)}" }
}

private fun seqOf(start: Int, end: Int) = when {
    end == 0 -> ""
    start == end -> " seq $end"
    else -> " seq $start..$end"
}

/** [update] for the log: its constructor, the chat and messages it names and the pts it moves */
internal fun describeUpdate(update: TypeUpdate): String = when (update) {
    is UpdateNewMessage -> "updateNewMessage ${messageRef(update.message)} pts ${update.pts}/${update.ptsCount}"
    is UpdateNewChannelMessage -> "updateNewChannelMessage ${messageRef(update.message)} pts ${update.pts}/${update.ptsCount}"
    is UpdateEditMessage -> "updateEditMessage ${messageRef(update.message)} pts ${update.pts}/${update.ptsCount}"
    is UpdateEditChannelMessage -> "updateEditChannelMessage ${messageRef(update.message)} pts ${update.pts}/${update.ptsCount}"
    is UpdateDeleteMessages -> "updateDeleteMessages ${idsOf(update.messages)} pts ${update.pts}/${update.ptsCount}"
    is UpdateDeleteChannelMessages -> "updateDeleteChannelMessages ch${update.channelId} ${idsOf(update.messages)} pts ${update.pts}/${update.ptsCount}"
    // its constructor and size, what the library could not read
    is TypeUpdate.Undecodable -> update.toString()
    else -> nameOf(update) + ptsInfo(update)?.let { " ${boxName(it.box)} pts ${it.pts}/${it.count}" }.orEmpty()
}

/** the box of [UpdatesManager]: common, qts or a channel */
internal fun boxName(box: Long): String = when (box) {
    UpdatesManager.COMMON -> "common"
    UpdatesManager.QTS -> "qts"
    else -> "ch$box"
}

/** [message] as its chat and id, e.g. `ch123 msg 45` */
internal fun messageRef(message: TypeMessage): String {
    val (peer, id) = when (message) {
        is Message -> message.peerId to message.id
        is MessageService -> message.peerId to message.id
        is MessageEmpty -> message.peerId to message.id
        is TypeMessage.Undecodable -> null to message.id
    }
    return "${peer?.let(::peerName) ?: "?"} msg ${id ?: "?"}${if (message is TypeMessage.Undecodable) " undecodable" else ""}"
}

/** message [ids], the first [MAX_LOGGED_IDS] of them */
internal fun idsOf(ids: List<Int>): String =
    "ids " + ids.take(MAX_LOGGED_IDS).joinToString(",") + if (ids.size > MAX_LOGGED_IDS) " +${ids.size - MAX_LOGGED_IDS}" else ""

private fun peerName(peer: TypePeer): String = when (peer) {
    is PeerUser -> "u${peer.userId}"
    is PeerChat -> "c${peer.chatId}"
    is PeerChannel -> "ch${peer.channelId}"
}

// the constructor's name as tl writes it: generated classes keep it at the start of their string after r8 renamed them
private fun nameOf(update: TypeUpdate): String = update.toString().takeWhile { it.isLetterOrDigit() }.replaceFirstChar { it.lowercaseChar() }

private const val MAX_LOGGED_IDS = 20
