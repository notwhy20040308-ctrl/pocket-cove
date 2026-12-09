package com.lumi.agentpocket.protocol.cache

import androidx.room.Room

fun openSessionCatalogCache(databasePath: String): SessionCatalogCache =
    Room.databaseBuilder<SessionCatalogDatabase>(name = databasePath).openCatalogCache()
