package com.lumi.agentpocket.protocol.cache

import android.content.Context
import androidx.room.Room

fun openSessionCatalogCache(context: Context): SessionCatalogCache =
    Room.databaseBuilder<SessionCatalogDatabase>(context.applicationContext, "pocket-session-catalog.db")
        .openCatalogCache()
