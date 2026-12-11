package com.lumi.agentpocket

import kotlin.math.max
import kotlin.math.min

internal data class UnifiedDiffResult(
    val unifiedDiff: String,
    val added: Int,
    val removed: Int
)

/**
 * Pure Kotlin local unified-diff builder for the Markdown Review Bench `变更` tab.
 *
 * Uses common prefix/suffix trimming + bounded Myers O((N+M)D) shortest-edit-script diffing
 * so large documents with focused edits stay fast and memory-bounded on Android.
 */
internal object UnifiedDiffBuilder {
    private const val MAX_MYERS_EDIT_DISTANCE = 1_500

    private enum class EditKind {
        EQUAL,
        DELETE,
        INSERT
    }

    private data class EditOp(
        val kind: EditKind,
        val oldIndex: Int,
        val newIndex: Int,
        val text: String
    )

    internal fun build(
        oldText: String,
        newText: String,
        fileName: String = "document.md",
        contextLines: Int = 3
    ): UnifiedDiffResult {
        val oldLines = normalizeLines(oldText)
        val newLines = normalizeLines(newText)
        if (oldLines == newLines) {
            return UnifiedDiffResult(unifiedDiff = "", added = 0, removed = 0)
        }

        // Strip identical leading and trailing lines before running Myers diff
        var prefix = 0
        val minLen = min(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (oldLines.size - prefix) &&
            suffix < (newLines.size - prefix) &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix++
        }

        val midOld = oldLines.subList(prefix, oldLines.size - suffix)
        val midNew = newLines.subList(prefix, newLines.size - suffix)

        val ops = ArrayList<EditOp>(oldLines.size + newLines.size)
        for (i in 0 until prefix) {
            ops.add(EditOp(EditKind.EQUAL, i, i, oldLines[i]))
        }
        appendMiddleDiff(midOld, midNew, prefix, prefix, ops)
        val oldTailStart = oldLines.size - suffix
        val newTailStart = newLines.size - suffix
        for (i in 0 until suffix) {
            ops.add(EditOp(EditKind.EQUAL, oldTailStart + i, newTailStart + i, oldLines[oldTailStart + i]))
        }

        var addedCount = 0
        var removedCount = 0
        for (op in ops) {
            when (op.kind) {
                EditKind.INSERT -> addedCount++
                EditKind.DELETE -> removedCount++
                EditKind.EQUAL -> Unit
            }
        }
        if (addedCount == 0 && removedCount == 0) {
            return UnifiedDiffResult(unifiedDiff = "", added = 0, removed = 0)
        }

        val safeName = fileName.trim().ifEmpty { "document.md" }
        val ctx = contextLines.coerceAtLeast(0)
        val sb = StringBuilder(256)
        sb.append("--- a/").append(safeName).append('\n')
        sb.append("+++ b/").append(safeName).append('\n')

        val changeIndices = ArrayList<Int>()
        for (idx in ops.indices) {
            if (ops[idx].kind != EditKind.EQUAL) changeIndices.add(idx)
        }

        // Group adjacent edits into unified hunks separated by > 2 * ctx equal lines
        var groupStartPos = 0
        while (groupStartPos < changeIndices.size) {
            var groupEndPos = groupStartPos
            while (
                groupEndPos + 1 < changeIndices.size &&
                changeIndices[groupEndPos + 1] - changeIndices[groupEndPos] <= ctx * 2 + 1
            ) {
                groupEndPos++
            }

            val hunkStart = max(0, changeIndices[groupStartPos] - ctx)
            val hunkEnd = min(ops.lastIndex, changeIndices[groupEndPos] + ctx)

            var oldCount = 0
            var newCount = 0
            var firstOldLine: Int? = null
            var firstNewLine: Int? = null
            for (idx in hunkStart..hunkEnd) {
                val op = ops[idx]
                when (op.kind) {
                    EditKind.EQUAL -> {
                        if (firstOldLine == null) firstOldLine = op.oldIndex + 1
                        if (firstNewLine == null) firstNewLine = op.newIndex + 1
                        oldCount++
                        newCount++
                    }
                    EditKind.DELETE -> {
                        if (firstOldLine == null) firstOldLine = op.oldIndex + 1
                        oldCount++
                    }
                    EditKind.INSERT -> {
                        if (firstNewLine == null) firstNewLine = op.newIndex + 1
                        newCount++
                    }
                }
            }

            val oldStart = when {
                oldCount == 0 -> (ops[hunkStart].oldIndex).coerceAtLeast(0)
                else -> firstOldLine ?: 1
            }
            val newStart = when {
                newCount == 0 -> (ops[hunkStart].newIndex).coerceAtLeast(0)
                else -> firstNewLine ?: 1
            }

            sb.append("@@ -").append(oldStart).append(',').append(oldCount)
                .append(" +").append(newStart).append(',').append(newCount)
                .append(" @@\n")

            for (idx in hunkStart..hunkEnd) {
                val op = ops[idx]
                when (op.kind) {
                    EditKind.EQUAL -> sb.append(' ').append(op.text).append('\n')
                    EditKind.DELETE -> sb.append('-').append(op.text).append('\n')
                    EditKind.INSERT -> sb.append('+').append(op.text).append('\n')
                }
            }

            groupStartPos = groupEndPos + 1
        }

        return UnifiedDiffResult(
            unifiedDiff = sb.toString().trimEnd('\n'),
            added = addedCount,
            removed = removedCount
        )
    }

    private fun normalizeLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val split = normalized.split('\n')
        return if (split.isNotEmpty() && split.last().isEmpty()) split.dropLast(1) else split
    }

    private fun appendMiddleDiff(
        a: List<String>,
        b: List<String>,
        oldOffset: Int,
        newOffset: Int,
        out: MutableList<EditOp>
    ) {
        val n = a.size
        val m = b.size
        if (n == 0) {
            for (j in 0 until m) out.add(EditOp(EditKind.INSERT, oldOffset, newOffset + j, b[j]))
            return
        }
        if (m == 0) {
            for (i in 0 until n) out.add(EditOp(EditKind.DELETE, oldOffset + i, newOffset, a[i]))
            return
        }

        val maxD = min(n + m, MAX_MYERS_EDIT_DISTANCE)
        val offset = maxD
        val v = IntArray(2 * maxD + 1) { -1 }
        val trace = ArrayList<IntArray>()
        v[offset + 1] = 0

        var foundD = -1
        outer@ for (d in 0..maxD) {
            trace.add(v.copyOf())
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    v[offset + k + 1]
                } else {
                    v[offset + k - 1] + 1
                }
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) {
                    x++
                    y++
                }
                v[offset + k] = x
                if (x >= n && y >= m) {
                    foundD = d
                    break@outer
                }
                k += 2
            }
        }

        if (foundD < 0) {
            // Fallback for massive divergent files beyond MAX_MYERS_EDIT_DISTANCE
            for (i in 0 until n) out.add(EditOp(EditKind.DELETE, oldOffset + i, newOffset, a[i]))
            for (j in 0 until m) out.add(EditOp(EditKind.INSERT, oldOffset + n, newOffset + j, b[j]))
            return
        }

        // Backtrack shortest edit script
        val reversed = ArrayList<EditOp>(n + m)
        var x = n
        var y = m
        for (d in foundD downTo 1) {
            val prevV = trace[d]
            val k = x - y
            val prevK = if (k == -d || (k != d && prevV[offset + k - 1] < prevV[offset + k + 1])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = prevV[offset + prevK]
            val prevY = prevX - prevK

            while (x > prevX && y > prevY) {
                x--
                y--
                reversed.add(EditOp(EditKind.EQUAL, oldOffset + x, newOffset + y, a[x]))
            }
            if (x == prevX) {
                y--
                reversed.add(EditOp(EditKind.INSERT, oldOffset + x, newOffset + y, b[y]))
            } else {
                x--
                reversed.add(EditOp(EditKind.DELETE, oldOffset + x, newOffset + y, a[x]))
            }
        }
        while (x > 0 && y > 0) {
            x--
            y--
            reversed.add(EditOp(EditKind.EQUAL, oldOffset + x, newOffset + y, a[x]))
        }
        for (idx in reversed.lastIndex downTo 0) {
            out.add(reversed[idx])
        }
    }
}
