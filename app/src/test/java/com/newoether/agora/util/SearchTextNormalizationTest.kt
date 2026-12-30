package com.newoether.agora.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextNormalizationTest {
    @Test fun phraseAcrossBoldMarkersMatchesRenderedText() {
        val stored = "проверил: она **уже содержит** актуальные данные"
        val query = "она уже содержит"
        assertTrue(
            SearchTextNormalization.normalize(stored)
                .contains(SearchTextNormalization.normalize(query)),
        )
    }

    @Test fun stripsLinksImagesAndCodeFences() {
        val stored = "see [docs](https://example.com/a) and ![img](pic.png)\n```\ncode **here**\n```"
        val normalized = SearchTextNormalization.normalize(stored)
        assertTrue(normalized.contains("docs"))
        assertTrue(normalized.contains("code here"))
        assertFalse(normalized.contains("https"))
        assertFalse(normalized.contains("**"))
        assertFalse(normalized.contains("```"))
    }

    @Test fun collapsesWhitespaceAcrossLineBreaks() {
        val stored = "already\ncontains   actual\ndata"
        val query = "already contains actual data"
        assertTrue(
            SearchTextNormalization.normalize(stored)
                .contains(SearchTextNormalization.normalize(query)),
        )
    }

    @Test fun preservesUnderscoreInsideIdentifiers() {
        assertEquals("file_name", SearchTextNormalization.normalize("file_name"))
        assertEquals("snake_case_value", SearchTextNormalization.normalize("snake_case_value"))
    }

    @Test fun stripsEmphasisButKeepsIdentifierUnderscores() {
        assertEquals("italic word", SearchTextNormalization.normalize("_italic_ word"))
        assertEquals("a_b", SearchTextNormalization.normalize("a_b"))
    }

    @Test fun punctuationOnlyQueriesNormalizeToEmpty() {
        assertEquals("", SearchTextNormalization.normalize(""))
        assertEquals("", SearchTextNormalization.normalize("   "))
        assertEquals("", SearchTextNormalization.normalize("---"))
        assertEquals("", SearchTextNormalization.normalize("**"))
        assertEquals("", SearchTextNormalization.normalize("~~"))
    }

    @Test fun keepsDigitsAndPercent() {
        assertEquals("100%", SearchTextNormalization.normalize("100%"))
    }

    @Test fun lowercases() {
        assertEquals("needle", SearchTextNormalization.normalize("NeEdLe"))
    }
}