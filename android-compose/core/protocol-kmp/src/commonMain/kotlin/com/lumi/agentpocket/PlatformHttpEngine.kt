package com.lumi.agentpocket

import io.ktor.client.engine.HttpClientEngineFactory

internal expect fun createPlatformHttpClientEngine(): HttpClientEngineFactory<*>
