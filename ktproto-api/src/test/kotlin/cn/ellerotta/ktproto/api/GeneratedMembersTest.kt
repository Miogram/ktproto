package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.messages.GetMessages
import cn.ellerotta.ktproto.api.functions.messages.SendVote
import cn.ellerotta.ktproto.api.functions.updates.GetDifference
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.FileHash
import cn.ellerotta.ktproto.api.types.GeoPoint
import cn.ellerotta.ktproto.api.types.InputMessageID
import cn.ellerotta.ktproto.api.types.InputPeerEmpty
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.JsonArray
import cn.ellerotta.ktproto.api.types.JsonNumber
import cn.ellerotta.ktproto.api.types.JsonObject
import cn.ellerotta.ktproto.api.types.JsonObjectValue
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageEntityBold
import cn.ellerotta.ktproto.api.types.MessageEntityTextUrl
import cn.ellerotta.ktproto.api.types.MessageMediaGeo
import cn.ellerotta.ktproto.api.types.PeerChat
import cn.ellerotta.ktproto.api.types.PeerNotifySettings
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.RestrictionReason
import cn.ellerotta.ktproto.api.types.SecureValueHash
import cn.ellerotta.ktproto.api.types.SecureValueTypePassport
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.UserProfilePhoto
import cn.ellerotta.ktproto.api.types.UserStatusRecently
import cn.ellerotta.ktproto.api.types.Username
import cn.ellerotta.ktproto.tl.TlObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** `toString`, `equals` and `hashCode` of generated classes: nested values, vectors, bytes, flags, nulls, generic and fieldless ones */
class GeneratedMembersTest {
    @Test
    fun toStringPrintsTheFieldsInSchemaOrder() {
        val values = golden()
        assertEquals(EXPECTED.size, values.size)
        for ((value, text) in values.zip(EXPECTED)) assertEquals(text, value.toString())
    }

    @Test
    fun equalValuesAreEqualAndHashAlike() {
        for ((a, b) in golden().zip(golden())) {
            assertEquals(a, b)
            assertEquals(a.hashCode(), b.hashCode(), a.toString())
        }
    }

    @Test
    fun bytesAndVectorsOfBytesCompareByContent() {
        assertEquals(FileHash(1, 2, byteArrayOf(1, 2)), FileHash(1, 2, byteArrayOf(1, 2)))
        assertNotEquals(FileHash(1, 2, byteArrayOf(1, 2)), FileHash(1, 2, byteArrayOf(1, 3)))
        val vote = SendVote(InputPeerSelf, 1, listOf(byteArrayOf(1), byteArrayOf()))
        assertEquals(vote, SendVote(InputPeerSelf, 1, listOf(byteArrayOf(1), byteArrayOf())))
        assertEquals(vote.hashCode(), SendVote(InputPeerSelf, 1, listOf(byteArrayOf(1), byteArrayOf())).hashCode())
        assertNotEquals(vote, SendVote(InputPeerSelf, 1, listOf(byteArrayOf(2), byteArrayOf())))
        assertNotEquals(vote, SendVote(InputPeerSelf, 1, listOf(byteArrayOf(1))))
        assertNotEquals(vote, SendVote(InputPeerSelf, 1, emptyList()))
        assertEquals(SendVote(InputPeerSelf, 1, emptyList()), SendVote(InputPeerSelf, 1, emptyList()))
    }

    @Test
    fun everyFieldAndTheConstructorDecide() {
        val user = User(id = 1, firstName = "a", usernames = listOf(Username(username = "a")))
        assertEquals(user, User(id = 1, firstName = "a", usernames = listOf(Username(username = "a"))))
        assertNotEquals(user, User(id = 2, firstName = "a", usernames = listOf(Username(username = "a"))))
        assertNotEquals(user, User(id = 1, firstName = "b", usernames = listOf(Username(username = "a"))))
        assertNotEquals(user, User(id = 1, firstName = "a", usernames = listOf(Username(username = "b"))))
        assertNotEquals(user, User(self = true, id = 1, firstName = "a", usernames = listOf(Username(username = "a"))))
        assertNotEquals(user, User(id = 1, usernames = listOf(Username(username = "a"))))
        assertNotEquals<Any>(PeerUser(1), PeerChat(1))
        assertNotEquals<Any?>(PeerUser(1), null)
        assertNotEquals<Any>(PeerUser(1), "PeerUser(userId=1)")
        assertNotEquals<Any>(InputPeerEmpty, InputPeerSelf)
        assertEquals(InvokeWithLayer(1, GetNearestDc), InvokeWithLayer(1, GetNearestDc))
        assertNotEquals(InvokeWithLayer(1, GetNearestDc), InvokeWithLayer(2, GetNearestDc))
        assertNotEquals<Any>(InvokeWithLayer(1, GetNearestDc), InvokeWithLayer(1, GetDifference(pts = 1, date = 2, qts = 3)))
    }

    @Test
    fun doublesCompareAsNumbers() {
        assertEquals(JsonNumber(0.0), JsonNumber(-0.0))
        assertNotEquals(JsonNumber(Double.NaN), JsonNumber(Double.NaN))
        val nan = JsonNumber(Double.NaN)
        assertEquals(nan, nan)
        assertEquals(GeoPoint(long = 1.5, lat = 2.0, accessHash = 3), GeoPoint(long = 1.5, lat = 2.0, accessHash = 3))
        assertNotEquals(GeoPoint(long = 1.5, lat = 2.0, accessHash = 3), GeoPoint(long = 1.5, lat = 2.5, accessHash = 3))
    }

    internal companion object {
        fun golden(): List<TlObject> = listOf(
            User(
                self = true, id = 42, accessHash = 7, firstName = "Ann", username = "ann", phone = "79991234567",
                photo = UserProfilePhoto(hasVideo = true, photoId = 5, strippedThumb = byteArrayOf(1, 2, 3), dcId = 2),
                status = UserStatusRecently(byMe = true), usernames = listOf(Username(active = true, username = "ann")),
            ),
            Message(
                id = 7, peerId = PeerUser(42), date = 1_700_000_000, message = "hi",
                media = MessageMediaGeo(GeoPoint(long = 1.5, lat = 2.25, accessHash = 3)),
                entities = listOf(MessageEntityBold(0, 2), MessageEntityTextUrl(0, 2, "https://example.com")),
            ),
            FileHash(offset = 1L shl 40, limit = 1024, hash = ByteArray(20) { it.toByte() }),
            SecureValueHash(SecureValueTypePassport, byteArrayOf()),
            SendVote(InputPeerSelf, 3, listOf(byteArrayOf(0, -1), byteArrayOf())),
            JsonObject(listOf(JsonObjectValue("k", JsonArray(listOf(JsonNumber(0.1), JsonNumber(-0.0), JsonNumber(1e300)))))),
            InvokeWithLayer(
                LAYER,
                InitConnection(
                    apiId = 1, deviceModel = "d", systemVersion = "s", appVersion = "a", systemLangCode = "en", langPack = "",
                    langCode = "en", query = GetNearestDc,
                ),
            ),
            InputPeerEmpty,
            GetNearestDc,
            PeerNotifySettings(showPreviews = true, silent = false),
            DcOption(ipv6 = true, id = 2, ipAddress = "::1", port = 443, secret = byteArrayOf(1)),
            GetDifference(pts = 1, date = 2, qts = 3),
            GetMessages(listOf(InputMessageID(1), InputMessageID(2))),
            GetMessages(emptyList()),
            RestrictionReason("android", "x", "a, b=c)"),
            InputPeerUser(Long.MIN_VALUE, -1),
            PeerChat(1),
        )

        // captured from the classes generated before the shared toString (journal 0265)
        val EXPECTED: List<String> = listOf(
            "User(self=true, contact=false, mutualContact=false, deleted=false, bot=false, botChatHistory=false" +
                ", botNochats=false, verified=false, restricted=false, min=false, botInlineGeo=false, support=false" +
                ", scam=false, applyMinPhoto=false, fake=false, botAttachMenu=false, premium=false" +
                ", attachMenuEnabled=false, botCanEdit=false, closeFriend=false, storiesHidden=false" +
                ", storiesUnavailable=false, contactRequirePremium=false, botBusiness=false, botHasMainApp=false" +
                ", botForumView=false, botForumCanManageTopics=false, botCanManageBots=false, botGuestchat=false" +
                ", botGuard=false, botForumSidebar=false, id=42, accessHash=<hidden>, firstName=<hidden>" +
                ", lastName=null, username=ann, phone=+7999 *** ** 67, photo=UserProfilePhoto(hasVideo=true" +
                ", personal=false, photoId=5, strippedThumb=[3 bytes 010203], dcId=2)" +
                ", status=UserStatusRecently(byMe=true), botInfoVersion=null, restrictionReason=null" +
                ", botInlinePlaceholder=null, langCode=null, emojiStatus=null, usernames=[Username(editable=false" +
                ", active=true, deletable=false, expired=false, username=ann)], storiesMaxId=null, color=null" +
                ", profileColor=null, botActiveUsers=null, botVerificationIcon=null, sendPaidMessagesStars=null" +
                ", linkedCommunityId=null)",
            "Message(out=false, mentioned=false, mediaUnread=false, silent=false, post=false, fromScheduled=false" +
                ", legacy=false, editHide=false, pinned=false, noforwards=false, invertMedia=false, offline=false" +
                ", videoProcessingPending=false, paidSuggestedPostStars=false, paidSuggestedPostTon=false, id=7" +
                ", fromId=null, fromBoostsApplied=null, fromRank=null, peerId=PeerUser(userId=42), savedPeerId=null" +
                ", fwdFrom=null, viaBotId=null, viaBusinessBotId=null, guestchatViaFrom=null, replyTo=null" +
                ", date=1700000000, message=<hidden>, media=MessageMediaGeo(geo=GeoPoint(long=<hidden>, lat=<hidden>" +
                ", accessHash=<hidden>, accuracyRadius=null)), replyMarkup=null, entities=[MessageEntityBold(offset=0" +
                ", length=2), MessageEntityTextUrl(offset=0, length=2, url=<hidden>)], views=null, forwards=null" +
                ", replies=null, editDate=null, postAuthor=null, groupedId=null, reactions=null" +
                ", restrictionReason=null, ttlPeriod=null, quickReplyShortcutId=null, effect=null, factcheck=null" +
                ", reportDeliveryUntilDate=null, paidMessageStars=null, suggestedPost=null, scheduleRepeatPeriod=null" +
                ", summaryFromLanguage=null, richMessage=null)",
            "FileHash(offset=1099511627776, limit=1024, hash=[20 bytes 000102030405060708090a0b0c0d0e0f...])",
            "SecureValueHash(type=SecureValueTypePassport, hash=[0 bytes])",
            "SendVote(peer=InputPeerSelf, msgId=3, options=[[2 bytes 00ff], [0 bytes]])",
            "JsonObject(value=[JsonObjectValue(key=k, value=JsonArray(value=[JsonNumber(value=0.1)" +
                ", JsonNumber(value=-0.0), JsonNumber(value=1.0E300)]))])",
            "InvokeWithLayer(layer=236, query=InitConnection(apiId=1, deviceModel=d, systemVersion=s" +
                ", appVersion=a, systemLangCode=en, langPack=, langCode=en, proxy=null, params=null" +
                ", query=GetNearestDc))",
            "InputPeerEmpty",
            "GetNearestDc",
            "PeerNotifySettings(showPreviews=true, silent=false, muteUntil=null, iosSound=null, androidSound=null" +
                ", otherSound=null, storiesMuted=null, storiesHideSender=null, storiesIosSound=null" +
                ", storiesAndroidSound=null, storiesOtherSound=null)",
            "DcOption(ipv6=true, mediaOnly=false, tcpoOnly=false, cdn=false, static=false, thisPortOnly=false" +
                ", id=2, ipAddress=::1, port=443, secret=<hidden>)",
            "GetDifference(pts=1, ptsLimit=null, ptsTotalLimit=null, date=2, qts=3, qtsLimit=null)",
            "GetMessages(id=[InputMessageID(id=1), InputMessageID(id=2)])",
            "GetMessages(id=[])",
            "RestrictionReason(platform=android, reason=x, text=a, b=c))",
            "InputPeerUser(userId=-9223372036854775808, accessHash=<hidden>)",
            "PeerChat(chatId=1)",
        )
    }
}
