package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.functions.contacts.ResolvePhone
import cn.ellerotta.ktproto.api.functions.contacts.ResolveUsername
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.PageListOrderedItemBlocks
import cn.ellerotta.ktproto.api.types.PageListOrderedItemText
import cn.ellerotta.ktproto.api.types.TextEmpty
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.TypePageListOrderedItem
import cn.ellerotta.ktproto.api.types.contacts.ResolvedPeer
import cn.ellerotta.ktproto.tl.TlFunction
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * a function returning one of several constructors of a type, or one of several methods of a result, without a declared
 * type: kotlin infers the type, or the method of that result, as an app's code relies on (it does not compile otherwise)
 */
class InferredTypesTest {
    private fun orderedItem(blocks: Boolean) =
        if (blocks) PageListOrderedItemBlocks(blocks = emptyList()) else PageListOrderedItemText(text = TextEmpty)

    private fun peer(self: Boolean) = if (self) InputPeerSelf else InputPeerUser(1, 2)

    private fun resolve(phone: Boolean) = if (phone) ResolvePhone("1") else ResolveUsername(username = "a")

    @Test
    fun oneOfSeveralConstructorsIsOfTheirType() {
        val items: List<TypePageListOrderedItem> = listOf(true, false).map(::orderedItem)
        val peers: List<TypeInputPeer> = listOf(true, false).map(::peer)
        assertEquals(listOf(PageListOrderedItemBlocks(blocks = emptyList()), PageListOrderedItemText(text = TextEmpty)), items)
        assertEquals(listOf(InputPeerSelf, InputPeerUser(1, 2)), peers)
    }

    @Test
    fun oneOfSeveralMethodsIsAFunctionOfTheirResult() {
        val calls: List<TlFunction<ResolvedPeer>> = listOf(true, false).map(::resolve)
        assertEquals(listOf("contacts.resolvePhone", "contacts.resolveUsername"), calls.map { it.methodName })
    }
}
