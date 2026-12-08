package cn.ellerotta.ktproto.client

/**
 * the client's own limits of file transfers. telegram's limits apply either way: an account without premium gets
 * `FLOOD_PREMIUM_WAIT_X` once it moved a lot, which the parts wait out (https://core.telegram.org/api/files)
 *
 * @property unthrottled every [downloadFile] but one fetched ahead ([DownloadPriority.Low]) asks for 1 mb parts from its first
 *   one (the largest `upload.getFile` takes, each at an offset it divides), smaller only once the pace of a slow link takes them
 *   down, and keeps up to [UNTHROTTLED_PARALLEL_DOWNLOADS] parts in flight over [UNTHROTTLED_FILE_SESSIONS] download sessions
 *   whatever its `parallel`, the bytes of a dc's calls within what its answers bring in a moment ([FileWindow.budget]) either
 *   way; every [uploadFile] keeps [UNTHROTTLED_PARALLEL_UPLOADS] parts of 512 kb (the largest `upload.saveFilePart` takes) in
 *   flight over [UNTHROTTLED_FILE_SESSIONS] upload sessions whatever its `parallel`. these are telegram desktop's ceilings: 8
 *   sessions per dc, 2 mb waited on each download session, 1 mb sent on each upload session
 *   (`download_manager_mtproto.cpp`, `file_upload.cpp`)
 */
public data class TransferOptions(val unthrottled: Boolean = false)

/** sets the limits of every [downloadFile] and [uploadFile] that starts from now on; the ones running keep theirs */
public fun TelegramClient.setTransferOptions(options: TransferOptions) {
    transferOptions = options
}

/** parts of one download in flight with [TransferOptions.unthrottled]: 16 of 1 mb, telegram desktop's 2 mb waited on each of 8 sessions */
public const val UNTHROTTLED_PARALLEL_DOWNLOADS: Int = 16

/** parts of one upload in flight with [TransferOptions.unthrottled]: 16 of 512 kb, telegram desktop's 1 mb sent on each of 8 sessions */
public const val UNTHROTTLED_PARALLEL_UPLOADS: Int = 16

/** download and upload sessions of a dc that the parts of a file take turns on */
internal const val FILE_SESSIONS: Int = 4

/** download and upload sessions of a dc with [TransferOptions.unthrottled]: telegram desktop's `kMaxSessionsCount` */
internal const val UNTHROTTLED_FILE_SESSIONS: Int = 8

/** the calls in a container of a file session past its first: under one upload part, so each part goes in a container of its own */
internal const val FILE_CONTAINER_CALL_BYTES: Int = 64 * 1024

/** the sessions the parts of a file take turns on */
internal val TransferOptions.fileSessions: Int get() = if (unthrottled) UNTHROTTLED_FILE_SESSIONS else FILE_SESSIONS
