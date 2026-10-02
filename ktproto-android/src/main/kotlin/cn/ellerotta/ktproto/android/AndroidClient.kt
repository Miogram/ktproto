package cn.ellerotta.ktproto.android

import android.content.Context
import android.os.Build
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.FileSessionStorage
import cn.ellerotta.ktproto.client.SessionStorage
import java.io.File
import java.util.Locale

/** session file `ktproto/<name>.session` under [directory] */
public fun sessionFile(directory: File, name: String = "default"): File {
    require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "invalid session name $name" }
    return File(File(directory, "ktproto"), "$name.session")
}

/** stores the session in the no-backup files directory, so auth keys are never part of backups */
public fun androidSessionStorage(context: Context, name: String = "default"): SessionStorage =
    FileSessionStorage(sessionFile(context.noBackupFilesDir, name))

/** a [ClientConfig] with device model, os version, app version and language taken from the device */
public fun androidClientConfig(
    context: Context,
    apiId: Int,
    apiHash: String,
    testMode: Boolean = false,
    sessionName: String = "default",
): ClientConfig {
    val versionName = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Exception) {
        null
    }
    val language = Locale.getDefault().language.ifEmpty { "en" }
    return ClientConfig(
        apiId = apiId,
        apiHash = apiHash,
        testMode = testMode,
        storage = androidSessionStorage(context, sessionName),
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
        systemVersion = "Android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})",
        appVersion = versionName ?: "unknown",
        systemLangCode = language,
        langCode = language,
    )
}
