package com.lumi.agentpocket

/** Native stream layout policy defaults preserving each installed skin's layout. */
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
        val Native = StreamPolicy()
    }
}
