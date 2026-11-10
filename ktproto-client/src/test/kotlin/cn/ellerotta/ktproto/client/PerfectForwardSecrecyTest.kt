package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** the client with perfect forward secrecy (the default) against `FakeCluster` */
class PerfectForwardSecrecyTest {
    private fun config(cluster: FakeCluster, storage: SessionStorage = InMemorySessionStorage(), defaultDc: Int = 2) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        defaultDcId = defaultDc,
        storage = storage,
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
    )

    private fun test(block: suspend CoroutineScope.(FakeCluster) -> Unit) = runBlocking {
        FakeCluster(2).use { cluster -> withTimeout(60_000) { block(cluster) } }
    }

    private suspend fun TelegramClient.login(phone: String): User {
        val sent = assertIs<SentCode>(invoke(SendCode(phone, config.apiId, config.apiHash, CodeSettings())))
        val authorization = invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = phone[5].toString().repeat(5)))
        return assertIs<User>(assertIs<Authorization>(authorization).user)
    }

    private suspend fun TelegramClient.self(): Long = (invoke(GetUsers(listOf(InputUserSelf))).single() as User).id

    private suspend fun permanentKeyId(storage: SessionStorage, dcId: Int): Long = AuthKey(storage.load()!!.authKeys.getValue(dcId)).id

    @Test
    fun loginBelongsToThePermanentKeyAndSurvivesNewTemporaryKeys() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        val user = client.login("9996625555")
        val permanent = permanentKeyId(storage, 2)
        assertTrue(cluster.isAuthorized(permanent), "the login was recorded for the permanent key")
        assertEquals(setOf(permanent), cluster.dc(2).boundKeys().values.toSet())
        assertTrue(permanent !in cluster.dc(2).boundKeys().keys, "the permanent key itself never carries messages")

        val reset = async(start = CoroutineStart.UNDISPATCHED) { runCatching { withTimeout(2_000) { client.events.first { it is ClientEvent.AuthKeyReset } } } }
        // the server loses its temporary keys (they live in ram); the client binds a new one
        cluster.dc(2).forgetTemporaryKeys()
        assertEquals(user.id, client.self())
        assertTrue(reset.await().isFailure, "the permanent key and the login stay")
        assertEquals(user.id, client.userId)
        assertEquals(1, cluster.dc(2).boundKeys().size)
        assertEquals(2, cluster.dc(2).events.count { it == "bound temporary key" })
        client.close()
    }

    @Test
    fun migrationAndDownloadsOnAnotherDcBindTheirOwnKeys() = test { cluster ->
        val storage = InMemorySessionStorage()
        val client = TelegramClient(config(cluster, storage))
        client.connect()
        // PHONE_MIGRATE_1: the login happens on dc 1 with a key bound there
        val user = client.login("9996611234")
        assertEquals(1, client.homeDcId)
        val dc1 = permanentKeyId(storage, 1)
        assertTrue(cluster.isAuthorized(dc1))
        assertEquals(setOf(dc1), cluster.dc(1).boundKeys().values.toSet())
        assertEquals(user.id, client.self())

        // FILE_MIGRATE_2: the download session on dc 2 binds a temporary key to dc 2's permanent key
        val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")
        val out = ByteArrayOutputStream()
        client.downloadFile(location, size = cluster.fileBytes.size.toLong()).toList().forEach { out.write(it.bytes) }
        assertContentEquals(cluster.fileBytes, out.toByteArray())
        val dc2 = permanentKeyId(storage, 2)
        assertTrue(cluster.isAuthorized(dc2), "the imported authorization belongs to dc 2's permanent key")
        val bound = cluster.dc(2).boundKeys()
        // dc 2 has no media address here: the download session goes on with the key its main session bound,
        // as telegram android's connections of a dc share `authKeyTemp`
        assertEquals(1, bound.size, "the main and the download session of dc 2 share one temporary key")
        assertEquals(setOf(dc2), bound.values.toSet())
        client.close()
    }

    @Test
    fun newPermanentKeyIsBoundAgainAfterARestart() = test { cluster ->
        val storage = InMemorySessionStorage()
        val first = TelegramClient(config(cluster, storage))
        first.connect()
        val user = first.login("9996625555")
        val key = permanentKeyId(storage, 2)
        first.close()
        // restarted within 60 s of creating the key, on a server that has not seen it yet and lost the stored temporary key
        cluster.dc(2).forgetTemporaryKeys()
        cluster.dc(2).behaviour.rejectBindOnce = true
        val second = TelegramClient(config(cluster, storage))
        val reset = async(start = CoroutineStart.UNDISPATCHED) { runCatching { withTimeout(3_000) { second.events.first { it is ClientEvent.AuthKeyReset } } } }
        second.connect()
        assertEquals(user.id, second.self())
        assertTrue(reset.await().isFailure, "the key and the login stay")
        assertEquals(key, permanentKeyId(storage, 2))
        assertEquals(1, cluster.dc(2).events.count { it == "bind rejected: permanent key not replicated yet" })
        second.close()
    }

    @Test
    fun unknownPermanentKeyIsReplaced() = test { cluster ->
        val storage = InMemorySessionStorage()
        val first = TelegramClient(config(cluster, storage))
        first.connect()
        first.login("9996625555")
        val old = permanentKeyId(storage, 2)
        first.close()
        // a key created two minutes ago, so not one the server may still be replicating
        storage.save(storage.load()!!.let { it.copy(authKeyCreatedAt = it.authKeyCreatedAt.mapValues { System.currentTimeMillis() - 120_000 }) })

        // the server forgot the permanent key: binding answers ENCRYPTED_MESSAGE_INVALID
        cluster.dc(2).authKeys.clear()
        val second = TelegramClient(config(cluster, storage))
        val reset = async(start = CoroutineStart.UNDISPATCHED) { second.events.first { it is ClientEvent.AuthKeyReset } }
        second.connect()
        assertEquals(ClientEvent.AuthKeyReset(2), withTimeout(5_000) { reset.await() })
        assertTrue(cluster.dc(2).events.contains("bind rejected: unknown permanent key"))
        assertNull(second.userId, "a new permanent key on the home dc means a new login")
        // connect returned with the stored config once the connection was up: the next call makes the new key
        assertEquals(2, second.invoke(GetNearestDc).thisDc)
        assertNotEquals(old, permanentKeyId(storage, 2))
        assertEquals(setOf(permanentKeyId(storage, 2)), cluster.dc(2).boundKeys().values.toSet())
        second.close()
    }
}
