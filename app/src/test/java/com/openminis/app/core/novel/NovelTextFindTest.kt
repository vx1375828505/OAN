package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Test

class NovelTextFindTest {

    @Test
    fun matchesAreLiteralAndNonOverlapping() {
        assertEquals(listOf(0..1, 2..3), NovelTextFind.matches("aaaa", "aa"))
        assertEquals(2, NovelTextFind.count("林默走进门，林默坐下。", "林默"))
        // 正则符号按字面找
        assertEquals(listOf(1..2), NovelTextFind.matches("a.*b", ".*"))
        assertEquals(0, NovelTextFind.count("abc", "ABC"))
    }

    @Test
    fun emptyOrLongQueryFindsNothing() {
        assertEquals(emptyList<IntRange>(), NovelTextFind.matches("abc", ""))
        assertEquals(emptyList<IntRange>(), NovelTextFind.matches("ab", "abc"))
    }

    @Test
    fun replaceAllCountsAndKeepsTheRest() {
        assertEquals("沈言走进门，沈言坐下。" to 2, NovelTextFind.replaceAll("林默走进门，林默坐下。", "林默", "沈言"))
        assertEquals("xxbx" to 3, NovelTextFind.replaceAll("aaba", "a", "x"))
        assertEquals("b" to 2, NovelTextFind.replaceAll("aabaa", "aa", ""))
        assertEquals("[a][a]" to 2, NovelTextFind.replaceAll("aa", "a", "[a]"))
        assertEquals("abc" to 0, NovelTextFind.replaceAll("abc", "z", "y"))
        assertEquals("abc" to 0, NovelTextFind.replaceAll("abc", "", "y"))
    }
}
