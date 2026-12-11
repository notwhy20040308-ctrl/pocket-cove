package com.lumi.agentpocket

import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.cio.CIO

internal actual fun createPlatformHttpClientEngine(): HttpClientEngineFactory<*> = CIO
