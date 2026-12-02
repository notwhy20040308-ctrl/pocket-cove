package com.lumi.agentpocket

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Bilingual i18n ratchet & resource parity guard (P-1K6):
 * 1. Locks the upper bound of hardcoded Chinese string literals across `src/main/kotlin`
 *    so newly added UI copy MUST go through `res/values/strings*.xml` + `res/values-zh/strings*.xml`.
 *    The ceiling may only ratchet downward as screens migrate.
 * 2. Enforces 100% key parity, non-empty values, and matching format specifiers between
 *    `res/values` (English default) and `res/values-zh` (Simplified Chinese).
 */
class I18nRatchetTest {

    companion object {
        // Locked to exact post-prelaunch-core count (dropped 3554 -> 2705 -> 2286 -> 1748 -> 1542 -> 1449); may only ratchet downward.
        const val MAX_CHINESE_STRING_LITERALS = 1449

        private val CJK_STRING_LITERAL = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        private val CONST_VAL_ANDROID_RES = Regex("""\bconst\s+val\b[^\n=]*=\s*R\.""")
        private val FORMAT_SPEC = Regex("%(?:(\\d+)\\$)?[-#+ 0,(]*(?:\\d+)?(?:\\.\\d+)?[bBhHsScCdoxXeEfgGaAtT%]")
    }

    @Test
    fun noConstValAssignedToAndroidResourceId() {
        val kotlinRoot = File("src/main/kotlin")
        assertTrue("Expected Kotlin source root at ${kotlinRoot.absolutePath}", kotlinRoot.isDirectory)

        val violations = mutableListOf<String>()
        kotlinRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val stripped = stripComments(file.readText(Charsets.UTF_8))
                CONST_VAL_ANDROID_RES.findAll(stripped).forEach { match ->
                    val lineNumber = stripped.substring(0, match.range.first).count { it == '\n' } + 1
                    violations += "${file.invariantSeparatorsPath}:$lineNumber -> ${match.value.trim()}"
                }
            }

        assertTrue(
            buildString {
                appendLine("Forbidden `const val` initialized from Android `R.*` resource ID (ISS-245)!")
                appendLine("AGP 9 generates non-final R.* fields; `const val ... = R.*` compiles to a static field with NO getter and crashes ART with java.lang.NoSuchMethodError at runtime.")
                appendLine("Use a regular `val ...: Int get() = R.*` instead. Violations:")
                violations.forEach { appendLine("  - $it") }
            },
            violations.isEmpty()
        )
    }

    @Test
    fun hardcodedChineseStringLiteralsNeverExceedRatchetCeiling() {
        val kotlinRoot = File("src/main/kotlin")
        assertTrue("Expected Kotlin source root at ${kotlinRoot.absolutePath}", kotlinRoot.isDirectory)

        var totalHits = 0
        var fileCount = 0
        kotlinRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val stripped = stripComments(file.readText(Charsets.UTF_8))
                val hits = CJK_STRING_LITERAL.findAll(stripped).count()
                if (hits > 0) {
                    fileCount++
                    totalHits += hits
                }
            }

        println(
            "I18nRatchetTest: Chinese string literals = $totalHits " +
                "(ceiling = $MAX_CHINESE_STRING_LITERALS, files = $fileCount)"
        )

        assertTrue(
            buildString {
                appendLine("i18n Chinese literal ratchet breached!")
                appendLine("Actual hardcoded Chinese string literals: $totalHits (max allowed: $MAX_CHINESE_STRING_LITERALS).")
                appendLine("新增界面文案禁止硬编码中文字面量，请写入 res/values/strings*.xml (英文默认) 与 res/values-zh/strings*.xml (中文)，并经 stringResource() / context.getString() 引用！")
            },
            totalHits <= MAX_CHINESE_STRING_LITERALS
        )
    }

    @Test
    fun englishAndChineseStringResourcesHaveExactKeyAndFormatParity() {
        val enDir = File("src/main/res/values")
        val zhDir = File("src/main/res/values-zh")
        assertTrue("Expected English values dir at ${enDir.absolutePath}", enDir.isDirectory)
        assertTrue("Expected Chinese values-zh dir at ${zhDir.absolutePath}", zhDir.isDirectory)

        val enStrings = loadStringResources(enDir)
        val zhStrings = loadStringResources(zhDir)

        assertTrue("Expected non-empty English string resources", enStrings.isNotEmpty())
        assertTrue("Expected non-empty Chinese string resources", zhStrings.isNotEmpty())

        val missingInZh = (enStrings.keys - zhStrings.keys).sorted()
        val missingInEn = (zhStrings.keys - enStrings.keys).sorted()
        assertTrue(
            "Keys present in values/ (English) but missing in values-zh/ (Chinese): $missingInZh",
            missingInZh.isEmpty()
        )
        assertTrue(
            "Keys present in values-zh/ (Chinese) but missing in values/ (English): $missingInEn",
            missingInEn.isEmpty()
        )

        val emptyKeys = mutableListOf<String>()
        val formatMismatches = mutableListOf<String>()
        for (key in enStrings.keys.sorted()) {
            val enVal = enStrings.getValue(key)
            val zhVal = zhStrings.getValue(key)
            if (enVal.isBlank() || zhVal.isBlank()) {
                emptyKeys += key
                continue
            }
            val enSpecs = extractFormatSpecs(enVal)
            val zhSpecs = extractFormatSpecs(zhVal)
            if (enSpecs != zhSpecs) {
                formatMismatches += "$key (en=$enSpecs vs zh=$zhSpecs)"
            }
        }

        assertTrue("Blank string resources found: $emptyKeys", emptyKeys.isEmpty())
        assertTrue("Format placeholder mismatches between EN and ZH: $formatMismatches", formatMismatches.isEmpty())
        assertEquals(enStrings.size, zhStrings.size)
        println("I18nRatchetTest: Verified ${enStrings.size} bilingual string keys (100% EN/ZH parity).")
    }

    private fun loadStringResources(dir: File): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val factory = DocumentBuilderFactory.newInstance()
        val files = dir.listFiles { f -> f.isFile && f.extension == "xml" }
            ?.sortedBy { it.name }
            .orEmpty()
        for (file in files) {
            val doc = factory.newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val elem = nodes.item(i) as? Element ?: continue
                val name = elem.getAttribute("name")
                if (name.isBlank()) continue
                assertTrue(
                    "Duplicate string key '$name' in ${dir.name}/${file.name}",
                    !result.containsKey(name)
                )
                result[name] = elem.textContent ?: ""
            }
        }
        return result
    }

    private fun extractFormatSpecs(value: String): List<String> =
        FORMAT_SPEC.findAll(value)
            .map { it.value }
            .filter { it != "%%" }
            .sorted()
            .toList()

    private fun stripComments(src: String): String {
        val out = StringBuilder(src.length)
        var i = 0
        var inString = false
        var inBlockComment = false
        var inLineComment = false
        while (i < src.length) {
            val c = src[i]
            val next = if (i + 1 < src.length) src[i + 1] else '\u0000'
            when {
                inLineComment -> {
                    if (c == '\n') {
                        inLineComment = false
                        out.append(c)
                    }
                }
                inBlockComment -> {
                    if (c == '*' && next == '/') {
                        inBlockComment = false
                        i++
                    } else if (c == '\n') {
                        out.append('\n')
                    }
                }
                inString -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < src.length) {
                        out.append(next)
                        i++
                    } else if (c == '"') {
                        inString = false
                    }
                }
                else -> {
                    if (c == '/' && next == '/') {
                        inLineComment = true
                        i++
                    } else if (c == '/' && next == '*') {
                        inBlockComment = true
                        i++
                    } else {
                        if (c == '"') inString = true
                        out.append(c)
                    }
                }
            }
            i++
        }
        return out.toString()
    }
}
