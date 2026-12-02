package com.lumi.agentpocket

internal const val TRACE_GLASS = false
@Suppress("UNUSED_PARAMETER")
internal object GlassProbe {
    fun injectMountFailure(skin: String) = Unit
    fun hit(component: String) = Unit
    fun route(skin: String, route: String) = Unit
}
