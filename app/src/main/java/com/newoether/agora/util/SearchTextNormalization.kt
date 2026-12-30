package com.newoether.agora.util

/**
 * Strips Markdown syntax and folds case/whitespace so a phrase copied from rendered text matches
 * the raw stored text (and vice versa). Applied to both sides of a keyword comparison and to the
 * semantic search query text.
 *
 * The transformation is intentionally lossy and only ever widens matching: it removes formatting
 * markers (bold, emphasis, inline code, links, images, headings, quotes, bullets, rules) and
 * collapses whitespace, then lowercases. Literal underscores inside identifiers such as file_name
 * are preserved because emphasis underscores are only stripped at word boundaries.
 */
object SearchTextNormalization {

    private val IMAGE = Regex("!\\[([^]]*)]\\([^)]*\\)")
    private val LINK = Regex("\\[([^]]*)]\\([^)]*\\)")
    private val FENCE = Regex("```+")
    private val BACKTICK = Regex("`")
    private val HTML_TAG = Regex("</?[A-Za-z][^>]*>")
    private val HEADING = Regex("(?m)^[ \\t]{0,3}#{1,6}[ \\t]*")
    private val BLOCKQUOTE = Regex("(?m)^[ \\t]{0,3}>[ \\t]?")
    private val RULE = Regex("(?m)^[ \\t]*([-*_])[ \\t]*(?:\\1[ \\t]*){2,}$")
    private val BULLET = Regex("(?m)^[ \\t]*(?:[-*+]|\\d+[.)])[ \\t]+")
    private val STRONG = Regex("\\*\\*|__")
    private val STRIKE = Regex("~~")
    private val EMPHASIS_STAR = Regex("(?<!\\*)\\*(?!\\*)")
    private val EMPHASIS_UNDERSCORE = Regex("(?<![A-Za-z0-9])_|_(?![A-Za-z0-9])")
    private val WHITESPACE = Regex("\\s+")

    fun normalize(text: String): String {
        if (text.isEmpty()) return ""
        var result = text
        result = IMAGE.replace(result) { it.groupValues[1] }
        result = LINK.replace(result) { it.groupValues[1] }
        result = FENCE.replace(result, "")
        result = BACKTICK.replace(result, "")
        result = HTML_TAG.replace(result, "")
        result = HEADING.replace(result, "")
        result = BLOCKQUOTE.replace(result, "")
        result = RULE.replace(result, "")
        result = BULLET.replace(result, "")
        result = STRONG.replace(result, "")
        result = STRIKE.replace(result, "")
        result = EMPHASIS_STAR.replace(result, "")
        result = EMPHASIS_UNDERSCORE.replace(result, "")
        result = WHITESPACE.replace(result, " ")
        result = result.trim()
        if (result.none { it.isLetterOrDigit() }) return ""
        return result.lowercase()
    }
}