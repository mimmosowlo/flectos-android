package com.flectos.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.flectos.domain.chat.MentionPolicy

internal fun extractLinkHost(url: String): String =
    runCatching { java.net.URI(url).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: url

private fun AnnotatedString.Builder.appendInlineMarkdown(
    text: String,
    linkColor: Color,
    onLinkClick: ((String) -> Unit)? = null,
) {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("https://", i, ignoreCase = true) || text.startsWith("http://", i, ignoreCase = true) -> {
                var end = i
                while (end < text.length && !text[end].isWhitespace()) end++
                val raw = text.substring(i, end)
                val url = raw.trimEnd('.', ',', '!', '?', ')', ']', ';', ':')
                val trailing = raw.substring(url.length)
                pushLink(
                    LinkAnnotation.Url(
                        url = url,
                        styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                        linkInteractionListener = onLinkClick?.let { handler ->
                            LinkInteractionListener { link ->
                                if (link is LinkAnnotation.Url) handler(link.url)
                            }
                        },
                    ),
                )
                append(url)
                pop()
                if (trailing.isNotEmpty()) append(trailing)
                i = end
            }
            i + 1 < text.length && text[i] == '*' && text[i + 1] == '*' -> {
                val end = text.indexOf("**", i + 2)
                val inner = if (end != -1) text.substring(i + 2, end) else null
                if (end != -1 && inner != null && !inner.contains("://")) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inner) }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '*' -> {
                val end = text.indexOf('*', i + 1)
                val inner = if (end != -1) text.substring(i + 1, end) else null
                if (end != -1 && inner != null && inner.isNotEmpty() && !inner.startsWith(' ') && !inner.endsWith(' ') && !inner.contains("://") && !inner.contains('\n')) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inner) }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

internal fun String.annotateMarkdown(
    linkColor: Color,
    onLinkClick: ((String) -> Unit)? = null,
): AnnotatedString = buildAnnotatedString {
    lines().forEachIndexed { idx, line ->
        if (idx > 0) append('\n')
        val hashes = line.length - line.trimStart('#').length
        if (hashes in 1..3 && hashes < line.length && line[hashes] == ' ') {
            val headingSize = (18 - (hashes - 1) * 2).sp
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = headingSize)) {
                appendInlineMarkdown(line.substring(hashes + 1), linkColor, onLinkClick)
            }
        } else {
            appendInlineMarkdown(line, linkColor, onLinkClick)
        }
    }
}

internal fun AnnotatedString.highlightMentions(
    memberNames: List<String>,
    mentionColor: Color,
    mentionBg: Color,
): AnnotatedString {
    val ranges = MentionPolicy.findMentionRanges(text, memberNames)
    if (ranges.isEmpty()) return this
    val nonOverlapping = ranges.filter { range ->
        getLinkAnnotations(range.start, range.endExclusive).isEmpty()
    }
    if (nonOverlapping.isEmpty()) return this
    val style = SpanStyle(
        fontWeight = FontWeight.SemiBold,
        color = mentionColor,
        background = mentionBg,
    )
    return buildAnnotatedString {
        append(this@highlightMentions)
        nonOverlapping.forEach { range ->
            addStyle(style, range.start, range.endExclusive)
        }
    }
}
