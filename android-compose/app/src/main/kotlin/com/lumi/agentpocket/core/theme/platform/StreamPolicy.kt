package com.lumi.agentpocket

import org.json.JSONObject

/** ABI 1 additive capability. Native defaults preserve each installed skin's original layout. */
internal data class StreamPolicy(
    val form: Form = Form.NATIVE,
    val density: Density = Density.NATIVE,
    val process: Process = Process.NATIVE,
    val grouping: Grouping = Grouping.NATIVE,
    val metadata: Metadata = Metadata.NATIVE,
    val actions: Actions = Actions.NATIVE,
    val rhythm: Rhythm = Rhythm.NATIVE
) {
    enum class Form { NATIVE, BUBBLES, TERMINAL, JOURNAL, READER }
    enum class Density { NATIVE, COMPACT, COMFORTABLE }
    enum class Process { NATIVE, INLINE, CAPSULE, DETAIL }
    enum class Grouping { NATIVE, COMPACT, SEPARATE }
    enum class Metadata { NATIVE, LEADING, TRAILING }
    enum class Actions { NATIVE, HEADER, FOOTER }
    enum class Rhythm { NATIVE, INSTANT, SMOOTH, FADE }

    companion object {
        const val CAPABILITY = "stream.policy.v1"
        val Native = StreamPolicy()

        fun fromManifest(manifest: JSONObject): StreamPolicy {
            if (!manifest.has("streamPolicy")) return Native
            val host = manifest.optJSONObject("host")
            val declared = listOf("required", "optional").any { name ->
                val caps = host?.optJSONArray(name)
                caps != null && (0 until caps.length()).any { caps.opt(it) == CAPABILITY }
            }
            // ABI 1 permitted private manifest fields. Only an advertised capability opts in.
            if (!declared) return Native
            val scope = "manifest.json.streamPolicy"
            val json = manifest.packObject("streamPolicy", "manifest.json")
            val known = setOf("form", "density", "process", "grouping", "metadata", "actions", "rhythm")
            for (name in json.keys()) requirePack(name in known, PackProblem.FieldValue, "$scope.$name")
            return StreamPolicy(
                json.choice("form", Form.NATIVE), json.choice("density", Density.NATIVE),
                json.choice("process", Process.NATIVE), json.choice("grouping", Grouping.NATIVE),
                json.choice("metadata", Metadata.NATIVE), json.choice("actions", Actions.NATIVE),
                json.choice("rhythm", Rhythm.NATIVE)
            )
        }

        private inline fun <reified E : Enum<E>> JSONObject.choice(name: String, fallback: E): E {
            if (!has(name)) return fallback
            val scope = "manifest.json.streamPolicy"
            val wire = packString(name, scope)
            return enumValues<E>().firstOrNull { it.name.lowercase() == wire }
                ?: failPack(PackProblem.FieldValue, "$scope.$name")
        }
    }
}
