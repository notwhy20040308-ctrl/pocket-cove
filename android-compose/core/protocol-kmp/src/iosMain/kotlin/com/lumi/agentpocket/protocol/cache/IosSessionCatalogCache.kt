package com.lumi.agentpocket.protocol.cache

import androidx.room.Room
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUserDomainMask

@OptIn(ExperimentalForeignApi::class)
fun openSessionCatalogCache(fileName: String = "pocket-session-catalog.db"): SessionCatalogCache {
    val documentsDir = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )?.path ?: NSHomeDirectory()
    val dbPath = "${documentsDir.trimEnd('/')}/$fileName"
    return Room.databaseBuilder<SessionCatalogDatabase>(name = dbPath).openCatalogCache()
}
