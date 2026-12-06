package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.functions.stories.GetAllStories
import cn.ellerotta.ktproto.api.types.Channel
import cn.ellerotta.ktproto.api.types.ChatPhotoEmpty
import cn.ellerotta.ktproto.api.types.DocumentEmpty
import cn.ellerotta.ktproto.api.types.GeoPoint
import cn.ellerotta.ktproto.api.types.GeoPointAddress
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.InputMediaAreaChannelPost
import cn.ellerotta.ktproto.api.types.InputMediaAreaVenue
import cn.ellerotta.ktproto.api.types.MediaAreaChannelPost
import cn.ellerotta.ktproto.api.types.MediaAreaCoordinates
import cn.ellerotta.ktproto.api.types.MediaAreaGeoPoint
import cn.ellerotta.ktproto.api.types.MediaAreaStarGift
import cn.ellerotta.ktproto.api.types.MediaAreaSuggestedReaction
import cn.ellerotta.ktproto.api.types.MediaAreaUrl
import cn.ellerotta.ktproto.api.types.MediaAreaVenue
import cn.ellerotta.ktproto.api.types.MediaAreaWeather
import cn.ellerotta.ktproto.api.types.MessageEntityBold
import cn.ellerotta.ktproto.api.types.MessageMediaPhoto
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerStories
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.PhotoEmpty
import cn.ellerotta.ktproto.api.types.PrivacyValueAllowCloseFriends
import cn.ellerotta.ktproto.api.types.PrivacyValueAllowUsers
import cn.ellerotta.ktproto.api.types.PrivacyValueDisallowChatParticipants
import cn.ellerotta.ktproto.api.types.ReactionCount
import cn.ellerotta.ktproto.api.types.ReactionCustomEmoji
import cn.ellerotta.ktproto.api.types.ReactionEmoji
import cn.ellerotta.ktproto.api.types.StoriesStealthMode
import cn.ellerotta.ktproto.api.types.StoryFwdHeader
import cn.ellerotta.ktproto.api.types.StoryItem
import cn.ellerotta.ktproto.api.types.StoryItemDeleted
import cn.ellerotta.ktproto.api.types.StoryItemSkipped
import cn.ellerotta.ktproto.api.types.StoryViews
import cn.ellerotta.ktproto.api.types.UserEmpty
import cn.ellerotta.ktproto.api.types.stories.AllStories
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `stories.getAllStories` with every field of layer 236 in the answer, written by hand from the schema lines and by the
 * generated encoder: the same bytes, decoded back to the same value
 */
class StoriesDecodeTest {
    private val coordinates = MediaAreaCoordinates(x = 1.5, y = 2.5, w = 3.5, h = 4.5, rotation = 5.5, radius = 6.5)

    private val story = StoryItem(
        pinned = true, public = true, closeFriends = true, min = true, noforwards = true, edited = true, contacts = true,
        selectedContacts = true, out = true, id = 7, date = 1_700_000_000,
        fromId = PeerChannel(channelId = 11),
        fwdFrom = StoryFwdHeader(modified = true, from = PeerUser(userId = 12), fromName = "n", storyId = 13),
        expireDate = 1_700_086_400, caption = "c", entities = listOf(MessageEntityBold(offset = 0, length = 1)),
        media = MessageMediaPhoto(spoiler = true, livePhoto = true, photo = PhotoEmpty(id = 14), ttlSeconds = 15, video = DocumentEmpty(id = 16)),
        mediaAreas = listOf(
            MediaAreaVenue(coordinates, GeoPoint(long = 7.25, lat = 8.25, accessHash = 17, accuracyRadius = 18), "t", "a", "p", "v", "vt"),
            InputMediaAreaVenue(coordinates, queryId = 19, resultId = "r"),
            MediaAreaGeoPoint(coordinates, GeoPoint(long = 9.25, lat = 10.25, accessHash = 20), GeoPointAddress(countryIso2 = "NL", state = "s", city = "c", street = "st")),
            MediaAreaSuggestedReaction(dark = true, flipped = true, coordinates = coordinates, reaction = ReactionEmoji("x")),
            MediaAreaChannelPost(coordinates, channelId = 21, msgId = 22),
            InputMediaAreaChannelPost(coordinates, InputChannel(channelId = 23, accessHash = 24), msgId = 25),
            MediaAreaUrl(coordinates, url = "u"),
            MediaAreaWeather(coordinates, emoji = "e", temperatureC = 21.5, color = 26),
            MediaAreaStarGift(coordinates, slug = "g"),
        ),
        privacy = listOf(PrivacyValueAllowCloseFriends, PrivacyValueAllowUsers(listOf(27)), PrivacyValueDisallowChatParticipants(listOf(28))),
        views = StoryViews(
            hasViewers = true, viewsCount = 29, forwardsCount = 30,
            reactions = listOf(ReactionCount(chosenOrder = 1, reaction = ReactionCustomEmoji(31), count = 32)),
            reactionsCount = 33, recentViewers = listOf(34),
        ),
        sentReaction = ReactionEmoji("y"),
        albums = listOf(35, 36),
        music = DocumentEmpty(id = 37),
    )

    private val answer = AllStories(
        hasMore = true, count = 3, state = "state",
        peerStories = listOf(
            PeerStories(
                peer = PeerUser(userId = 38), maxReadId = 39,
                stories = listOf(story, StoryItemSkipped(closeFriends = true, live = true, id = 40, date = 41, expireDate = 42), StoryItemDeleted(id = 43)),
            ),
            PeerStories(peer = PeerChannel(channelId = 44), stories = emptyList()),
        ),
        chats = listOf(Channel(id = 44, title = "ch", photo = ChatPhotoEmpty, date = 45)),
        users = listOf(UserEmpty(id = 38)),
        stealthMode = StoriesStealthMode(activeUntilDate = 46, cooldownUntilDate = 47),
    )

    private fun TlWriter.vector(n: Int) = also { writeInt(VECTOR); writeInt(n) }

    private fun TlWriter.coordinates() {
        writeInt(0xcfc9e002.toInt()); writeInt(1 shl 0)
        listOf(1.5, 2.5, 3.5, 4.5, 5.5, 6.5).forEach(::writeDouble)
    }

    private fun TlWriter.peerUser(id: Long) { writeInt(0x59511722); writeLong(id) }

    private fun TlWriter.peerChannel(id: Long) { writeInt(0xa2a5371e.toInt()); writeLong(id) }

    // each constructor from its line in schema/api.tl, field by field
    private fun handWritten(): ByteArray = TlWriter().apply {
        // stories.allStories#6efc5e81 flags:# has_more:flags.0?true count:int state:string peer_stories:Vector<PeerStories> chats:Vector<Chat> users:Vector<User> stealth_mode:StoriesStealthMode
        writeInt(0x6efc5e81); writeInt(1 shl 0); writeInt(3); writeString("state")
        vector(2)
        // peerStories#9a35e999 flags:# peer:Peer max_read_id:flags.0?int stories:Vector<StoryItem>
        writeInt(0x9a35e999.toInt()); writeInt(1 shl 0); peerUser(38); writeInt(39)
        vector(3)
        // storyItem#16a4b93c flags:# pinned:5 public:7 close_friends:8 min:9 noforwards:10 edited:11 contacts:12 selected_contacts:13 out:16
        // id:int date:int from_id:flags.18?Peer fwd_from:flags.17?StoryFwdHeader expire_date:int caption:flags.0?string
        // entities:flags.1?Vector<MessageEntity> media:MessageMedia media_areas:flags.14?Vector<MediaArea> privacy:flags.2?Vector<PrivacyRule>
        // views:flags.3?StoryViews sent_reaction:flags.15?Reaction albums:flags.19?Vector<int> music:flags.20?Document
        writeInt(0x16a4b93c)
        writeInt(listOf(0, 1, 2, 3, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20).fold(0) { f, b -> f or (1 shl b) })
        writeInt(7); writeInt(1_700_000_000)
        peerChannel(11)
        // storyFwdHeader#b826e150 flags:# modified:flags.3?true from:flags.0?Peer from_name:flags.1?string story_id:flags.2?int
        writeInt(0xb826e150.toInt()); writeInt(0b1111); peerUser(12); writeString("n"); writeInt(13)
        writeInt(1_700_086_400)
        writeString("c")
        vector(1); writeInt(0xbd610bc9.toInt()); writeInt(0); writeInt(1)
        // messageMediaPhoto#e216eb63 flags:# spoiler:flags.3?true live_photo:flags.4?true photo:flags.0?Photo ttl_seconds:flags.2?int video:flags.4?Document
        writeInt(0xe216eb63.toInt()); writeInt(0b11101)
        writeInt(0x2331b22d); writeLong(14)
        writeInt(15)
        writeInt(0x36f8c871); writeLong(16)
        vector(9)
        // mediaAreaVenue#be82db9c coordinates geo:GeoPoint title address provider venue_id venue_type
        writeInt(0xbe82db9c.toInt()); coordinates()
        // geoPoint#b2a2f663 flags:# long:double lat:double access_hash:long accuracy_radius:flags.0?int
        writeInt(0xb2a2f663.toInt()); writeInt(1); writeDouble(7.25); writeDouble(8.25); writeLong(17); writeInt(18)
        listOf("t", "a", "p", "v", "vt").forEach(::writeString)
        // inputMediaAreaVenue#b282217f coordinates query_id:long result_id:string
        writeInt(0xb282217f.toInt()); coordinates(); writeLong(19); writeString("r")
        // mediaAreaGeoPoint#cad5452d flags:# coordinates geo address:flags.0?GeoPointAddress
        writeInt(0xcad5452d.toInt()); writeInt(1); coordinates()
        writeInt(0xb2a2f663.toInt()); writeInt(0); writeDouble(9.25); writeDouble(10.25); writeLong(20)
        // geoPointAddress#de4c5d93 flags:# country_iso2:string state:flags.0?string city:flags.1?string street:flags.2?string
        writeInt(0xde4c5d93.toInt()); writeInt(0b111); listOf("NL", "s", "c", "st").forEach(::writeString)
        // mediaAreaSuggestedReaction#14455871 flags:# dark:flags.0?true flipped:flags.1?true coordinates reaction
        writeInt(0x14455871); writeInt(0b11); coordinates(); writeInt(0x1b2286b8); writeString("x")
        // mediaAreaChannelPost#770416af coordinates channel_id:long msg_id:int
        writeInt(0x770416af); coordinates(); writeLong(21); writeInt(22)
        // inputMediaAreaChannelPost#2271f2bf coordinates channel:InputChannel msg_id:int
        writeInt(0x2271f2bf); coordinates(); writeInt(0xf35aec28.toInt()); writeLong(23); writeLong(24); writeInt(25)
        // mediaAreaUrl#37381085 coordinates url:string
        writeInt(0x37381085); coordinates(); writeString("u")
        // mediaAreaWeather#49a6549c coordinates emoji:string temperature_c:double color:int
        writeInt(0x49a6549c); coordinates(); writeString("e"); writeDouble(21.5); writeInt(26)
        // mediaAreaStarGift#5787686d coordinates slug:string
        writeInt(0x5787686d); coordinates(); writeString("g")
        vector(3)
        writeInt(0xf7e8d89b.toInt())
        writeInt(0xb8905fb2.toInt()); vector(1); writeLong(27)
        writeInt(0x41c87565); vector(1); writeLong(28)
        // storyViews#8d595cd6 flags:# has_viewers:flags.1?true views_count:int forwards_count:flags.2?int
        // reactions:flags.3?Vector<ReactionCount> reactions_count:flags.4?int recent_viewers:flags.0?Vector<long>
        writeInt(0x8d595cd6.toInt()); writeInt(0b11111); writeInt(29); writeInt(30)
        // reactionCount#a3d1cb80 flags:# chosen_order:flags.0?int reaction:Reaction count:int
        vector(1); writeInt(0xa3d1cb80.toInt()); writeInt(1); writeInt(1); writeInt(0x8935fc73.toInt()); writeLong(31); writeInt(32)
        writeInt(33)
        vector(1); writeLong(34)
        writeInt(0x1b2286b8); writeString("y")
        vector(2); writeInt(35); writeInt(36)
        writeInt(0x36f8c871); writeLong(37)
        // storyItemSkipped#ffadc913 flags:# close_friends:flags.8?true live:flags.9?true id:int date:int expire_date:int
        writeInt(0xffadc913.toInt()); writeInt((1 shl 8) or (1 shl 9)); writeInt(40); writeInt(41); writeInt(42)
        // storyItemDeleted#51e6ee4f id:int
        writeInt(0x51e6ee4f); writeInt(43)
        writeInt(0x9a35e999.toInt()); writeInt(0); peerChannel(44); vector(0)
        vector(1); channel(CHANNEL_236)
        // userEmpty#d3bc4b7a id:long
        vector(1); writeInt(0xd3bc4b7a.toInt()); writeLong(38)
        // storiesStealthMode#712e27fd flags:# active_until_date:flags.0?int cooldown_until_date:flags.1?int
        writeInt(0x712e27fd); writeInt(0b11); writeInt(46); writeInt(47)
    }.toByteArray()

    // channel flags:# ... flags2:# ... id:long access_hash:flags.13?long title:string username:flags.6?string photo:ChatPhoto date:int ...,
    // the same fields in layer 229 under another number
    private fun TlWriter.channel(constructor: Int) {
        writeInt(constructor); writeInt(0); writeInt(0); writeLong(44); writeString("ch"); writeInt(0x37c1011c); writeInt(45)
    }

    @Test
    fun allStoriesWithEveryLayer236FieldDecodes() {
        val bytes = handWritten()
        val encoded = answer.toByteArray()
        val first = encoded.indices.firstOrNull { it >= bytes.size || encoded[it] != bytes[it] }
        assertEquals(null, first, "the encoder differs from the schema at byte $first")
        assertContentEquals(bytes, encoded)
        val reader = TlReader(bytes)
        val decoded = GetAllStories().decodeResult(reader)
        assertEquals(0, reader.remaining)
        assertEquals(answer, decoded)
    }

    @Test
    fun anAnswerOfLayer229FailsAtItsFirstChannel() {
        // what the phone saw: the stories decode, the channel comes with the number it had before layer 236
        val bytes = handWritten()
        val at = bytes.size - CHANNEL_TAIL
        TlWriter().apply { writeInt(CHANNEL_229) }.toByteArray().copyInto(bytes, at)
        val e = assertFailsWith<TlDecodeException> { GetAllStories().decodeResult(TlReader(bytes)) }
        assertEquals(CHANNEL_229, e.constructorId)
        assertEquals("unexpected constructor 0xd49f34c6 for Chat", e.message)
    }

    private companion object {
        const val VECTOR = 0x1cb5c415
        const val CHANNEL_236 = 0x7ad15240
        const val CHANNEL_229 = 0xd49f34c6.toInt()

        // from the channel's constructor to the end: the channel (32 bytes), users (20) and stealth mode (16)
        const val CHANNEL_TAIL = 32 + 20 + 16
    }
}
