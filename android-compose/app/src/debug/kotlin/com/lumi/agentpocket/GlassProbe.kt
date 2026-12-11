package com.lumi.agentpocket

import android.util.Log
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics

internal const val TRACE_GLASS = true

internal class GlassTrace(private val output: (String) -> Unit) {
    private val seen = mutableSetOf<String>()
    private var page = ""

    fun route(skin: String, route: String) {
        val next = "$skin/$route"
        if (next != page) {
            page = next
            seen.clear()
            output("enter $page")
        }
    }

    fun hit(component: String, site: String) {
        val entry = "$page | $component | $site"
        if (seen.add(entry)) output(entry)
    }
}

internal object GlassProbe {
    private const val TAG = "PocketGlass"
    private val trace = GlassTrace { Log.d(TAG, it) }
    internal var testTrace: GlassTrace? = null

    init {
        UiSkinDiagnostics.hook = UiSkinDiagnosticHook { component -> hit(component) }
    }

    fun injectMountFailure(skin: String) {
        if (skin == "paper_journal" && Log.isLoggable("PocketSkinFault", Log.DEBUG)) {
            error("Debug 纸质主题挂载故障")
        }
    }
    fun route(skin: String, route: String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) trace.route(skin, route)
    }
    fun hit(component: String) {
        val receiver = testTrace ?: if (Log.isLoggable(TAG, Log.DEBUG)) trace else return
        val site = Throwable().stackTrace.asSequence()
            .filter {
                it.className.startsWith("com.lumi.agentpocket.") &&
                    it.fileName != "GlassProbe.kt" &&
                    it.fileName != "UiHostLocals.kt" &&
                    it.fileName != "GlassSkinExports.kt"
            }
            .distinctBy { it.fileName to it.lineNumber }
            .filterNot { it.methodName.endsWith("\$default") }
            .take(4).joinToString(" <- ") { it.fileName + ":" + it.lineNumber }
        receiver.hit(component, site)
    }
}
