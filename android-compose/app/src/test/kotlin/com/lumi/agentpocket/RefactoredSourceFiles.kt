package com.lumi.agentpocket

import java.io.File

internal val edgeArcSourcePaths: List<String>
    get() {
        val root = File("src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar")
        return root.listFiles().orEmpty()
            .filter { it.name.startsWith("EdgeArc") && it.extension == "kt" }
            .sortedBy { it.name }
            .map { "core/designsystem/sidebar/" + it.name }
    }
