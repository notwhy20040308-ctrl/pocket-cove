package com.lumi.agentpocket

import android.content.ComponentCallbacks2
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Behavioral JVM unit tests for P-3EI weighted Markdown memory LRU caches and memory-trim routing.
 */
class MarkdownCacheLruTest {

    @Before
    fun clearBefore() {
        PocketPerformanceHost.clearMarkdownCaches()
    }

    @After
    fun clearAfter() {
        PocketPerformanceHost.clearMarkdownCaches()
    }

    @Test
    fun weightedLruCacheEnforcesByteCeilingLruOrderAndTrimToHalf() {
        val cache = WeightedLruCache<String, String>(
            maxEntries = 100,
            maxWeightBytes = 1_000L,
            weightOf = { it.length.toLong() },
        )

        // Insert 3 entries of 300 bytes each (900 / 1000 bytes)
        assertTrue(cache.put("a", "a".repeat(300)))
        assertTrue(cache.put("b", "b".repeat(300)))
        assertTrue(cache.put("c", "c".repeat(300)))
        assertEquals(3, cache.size())
        assertEquals(900L, cache.weightBytes())

        // Touch "a" so LRU order becomes [b, c, a]
        assertNotNull(cache.get("a"))

        // Insert "d" (350 bytes) -> 1250 > 1000, must evict LRU "b" first (950 <= 1000), keeping "c", "a", "d"
        assertTrue(cache.put("d", "d".repeat(350)))
        assertNull("LRU entry b must be evicted under byte pressure", cache.get("b"))
        assertNotNull(cache.get("a"))
        assertNotNull(cache.get("c"))
        assertNotNull(cache.get("d"))
        assertEquals(3, cache.size())
        assertEquals(950L, cache.weightBytes())

        // Replacing an existing key updates weight accurately without drift
        assertTrue(cache.put("d", "d".repeat(200)))
        assertEquals(3, cache.size())
        assertEquals(800L, cache.weightBytes())

        // Oversized single entry (> maxWeightBytes) is skipped without wiping existing useful entries
        assertFalse(cache.put("giant", "x".repeat(1_500)))
        assertNull(cache.get("giant"))
        assertEquals(3, cache.size())
        assertEquals(800L, cache.weightBytes())

        // trimToHalf() shrinks both entry count and weight to <= 50%
        cache.trimToHalf()
        assertTrue("Expected <= 1 entry after trimToHalf, got ${cache.size()}", cache.size() <= 1)
        assertTrue("Expected <= 400 bytes after trimToHalf, got ${cache.weightBytes()}", cache.weightBytes() <= 400L)
        assertNotNull("Most recently updated entry d should survive trimToHalf", cache.get("d"))
    }

    @Test
    fun markdownAstAnnotatedAndBlockSplitCachesTrackWeightEvictHeavyBlocksAndTrimToHalf() {
        // 1. MarkdownAstCache: giant 50KB blocks are bounded by MARKDOWN_AST_CACHE_MAX_BYTES (8 MiB)
        // Each 50,000-char block estimates ~400,256 bytes -> 25 blocks (~10 MiB) must evict oldest below 640-entry count!
        val bigPrefix = "```kotlin\n" + "val line = 1234567890\n".repeat(2_270) + "\n```"
        assertTrue("Fixture block should be ~50KB", bigPrefix.length >= 49_000)
        for (i in 1..26) {
            val md = "Block #$i\n\n$bigPrefix"
            MarkdownAstCache.getOrParseSingle(md)
        }
        assertTrue(
            "Byte cap must cap massive blocks well below 640 entry count (got ${MarkdownAstCache.size()})",
            MarkdownAstCache.size() in 1..25
        )
        assertTrue(
            "AST cache weight must stay <= ${MARKDOWN_AST_CACHE_MAX_BYTES}, got ${MarkdownAstCache.weightBytes()}",
            MarkdownAstCache.weightBytes() <= MARKDOWN_AST_CACHE_MAX_BYTES
        )
        assertNull("Oldest massive block must have been evicted by byte cap", MarkdownAstCache.get("Block #1\n\n$bigPrefix"))
        assertNotNull("Newest massive block must remain cached", MarkdownAstCache.get("Block #26\n\n$bigPrefix"))

        val astSizeBefore = MarkdownAstCache.size()
        val astBytesBefore = MarkdownAstCache.weightBytes()
        MarkdownAstCache.trimToHalf()
        assertTrue(MarkdownAstCache.size() <= astSizeBefore / 2)
        assertTrue(MarkdownAstCache.weightBytes() <= astBytesBefore / 2L)

        // 2. MarkdownAnnotatedStringCache: weight tracking + trimToHalf (equal-weight entries halve to exact 5)
        for (i in 1..10) {
            val label = i.toString().padStart(2, '0')
            val slice = "Paragraph #$label with **bold** details. ".repeat(8)
            MarkdownAnnotatedStringCache.getOrBuild(slice, "sig-default") {
                AnnotatedString(
                    text = slice,
                    spanStyles = listOf(AnnotatedString.Range(SpanStyle(fontWeight = FontWeight.Bold), 0, 10))
                )
            }
        }
        assertEquals(10, MarkdownAnnotatedStringCache.size())
        assertTrue(MarkdownAnnotatedStringCache.weightBytes() > 0L)
        val annBytesBefore = MarkdownAnnotatedStringCache.weightBytes()
        MarkdownAnnotatedStringCache.trimToHalf()
        assertEquals(5, MarkdownAnnotatedStringCache.size())
        assertTrue(MarkdownAnnotatedStringCache.weightBytes() <= annBytesBefore / 2L)

        // 3. MarkdownBlockSplitCache: weight tracking + trimToHalf
        for (i in 1..8) {
            val doc = "## Heading $i\n\n" + "Long paragraph body $i explaining storage tiering and LRU bounds. ".repeat(14)
            splitMarkdownIntoRenderBlocks(doc)
        }
        assertEquals(8, MarkdownBlockSplitCache.size())
        assertTrue(MarkdownBlockSplitCache.weightBytes() > 0L)
        val splitBytesBefore = MarkdownBlockSplitCache.weightBytes()
        MarkdownBlockSplitCache.trimToHalf()
        assertEquals(4, MarkdownBlockSplitCache.size())
        assertTrue(MarkdownBlockSplitCache.weightBytes() <= splitBytesBefore / 2L)

        // 4. PocketPerformanceHost stats, trimToHalf, clear, and MarkdownCacheBudget compatibility
        val statsBefore = PocketPerformanceHost.markdownCacheStats()
        assertTrue(statsBefore.astEntries > 0 && statsBefore.annotatedEntries > 0 && statsBefore.blockSplitEntries > 0)
        assertTrue(statsBefore.astBytes > 0L && statsBefore.annotatedBytes > 0L && statsBefore.blockSplitBytes > 0L)

        PocketPerformanceHost.clearMarkdownCaches()
        val statsAfter = PocketPerformanceHost.markdownCacheStats()
        assertEquals(0, statsAfter.astEntries)
        assertEquals(0, statsAfter.annotatedEntries)
        assertEquals(0, statsAfter.blockSplitEntries)
        assertEquals(0L, statsAfter.astBytes)
        assertEquals(0L, statsAfter.annotatedBytes)
        assertEquals(0L, statsAfter.blockSplitBytes)

        val defaultProfile = PocketPerformanceHost.resolveProfile(RenderPerformanceTier.DEFAULT, supportsLiveBackdrop = true)
        assertEquals(MARKDOWN_AST_CACHE_MAX_ENTRIES, defaultProfile.markdownCache.astMaxEntries)
        assertEquals(MARKDOWN_ANNOTATED_CACHE_MAX_ENTRIES, defaultProfile.markdownCache.annotatedMaxEntries)
        assertEquals(MARKDOWN_AST_CACHE_MAX_BYTES, defaultProfile.markdownCache.astMaxBytes)
        assertEquals(MARKDOWN_ANNOTATED_CACHE_MAX_BYTES, defaultProfile.markdownCache.annotatedMaxBytes)

        val saverProfile = PocketPerformanceHost.resolveProfile(RenderPerformanceTier.BATTERY_SAVER, supportsLiveBackdrop = true)
        assertEquals(240, saverProfile.markdownCache.astMaxEntries)
        assertEquals(384, saverProfile.markdownCache.annotatedMaxEntries)
        assertEquals(MARKDOWN_AST_CACHE_MAX_BYTES / 2L, saverProfile.markdownCache.astMaxBytes)
        assertEquals(MARKDOWN_ANNOTATED_CACHE_MAX_BYTES / 2L, saverProfile.markdownCache.annotatedMaxBytes)
    }

    @Test
    @Suppress("DEPRECATION")
    fun memoryTrimLevelsRouteToHalfTrimOrFullEvictAccurately() {
        assertEquals(MemoryTrimAction.NONE, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(MemoryTrimAction.TRIM_HALF, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(MemoryTrimAction.TRIM_HALF, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(MemoryTrimAction.EVICT_ALL, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(MemoryTrimAction.EVICT_ALL, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertEquals(MemoryTrimAction.EVICT_ALL, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertEquals(MemoryTrimAction.EVICT_ALL, resolveMemoryTrimAction(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }
}
