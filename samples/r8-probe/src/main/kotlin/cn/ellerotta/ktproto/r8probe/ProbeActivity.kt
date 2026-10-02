package cn.ellerotta.ktproto.r8probe

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import cn.ellerotta.ktproto.android.androidClientConfig
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.client.TelegramClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** calls exactly one api method, so r8 has to drop the rest of the schema */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = TextView(this)
        setContentView(text)
        val client = TelegramClient(androidClientConfig(this, apiId = 0, apiHash = "", testMode = true))
        CoroutineScope(Dispatchers.Default).launch {
            val result = runCatching { client.invoke(GetNearestDc) }
            runOnUiThread { text.text = result.toString() }
        }
    }
}
