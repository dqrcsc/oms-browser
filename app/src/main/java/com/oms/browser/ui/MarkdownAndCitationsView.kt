package com.oms.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.ui.theme.BrowserColorPalette
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.browserBounceClick

private val BLOCK_ANCHOR_REGEX = Regex("""\[#(b\d+|p\d+|sel_\d+)]""")
private val INLINE_TOKEN_REGEX = Regex("""(\*\*[^*]+\*\*|`[^`]+`|\[#(?:b\d+|p\d+|sel_\d+)])""")
private val ORDERED_LIST_REGEX = Regex("""^(\d+\.)\s+(.*)$""")

/**
 * Extracts unique ordered block anchors (`b001`, `p3`, `sel_1`, etc.) from `[#anchor]` tokens in Markdown.
 */
fun extractBlockAnchors(markdown: String): List<String> {
    if (markdown.isEmpty()) return emptyList()
    val seen = LinkedHashSet<String>()
    BLOCK_ANCHOR_REGEX.findAll(markdown).forEach { match ->
        val id = match.groupValues.getOrNull(1).orEmpty()
        if (id.isNotEmpty()) seen.add(id)
    }
    return seen.toList()
}

private sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class Bullet(val marker: String, val text: String) : MarkdownBlock()
    data class Blockquote(val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
}

private fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.replace("\r\n", "\n").split('\n')
    val blocks = ArrayList<MarkdownBlock>()
    val paraBuf = StringBuilder()
    var inCode = false
    var codeLang = ""
    val codeBuf = StringBuilder()

    fun flushParagraph() {
        val text = paraBuf.toString().trim()
        if (text.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(text))
        }
        paraBuf.setLength(0)
    }

    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (trimmed.startsWith("```")) {
            if (!inCode) {
                flushParagraph()
                inCode = true
                codeLang = trimmed.removePrefix("```").trim()
                codeBuf.setLength(0)
            } else {
                blocks.add(MarkdownBlock.CodeBlock(codeLang, codeBuf.toString().trimEnd()))
                inCode = false
                codeLang = ""
                codeBuf.setLength(0)
            }
            continue
        }
        if (inCode) {
            if (codeBuf.isNotEmpty()) codeBuf.append('\n')
            codeBuf.append(rawLine)
            continue
        }

        if (trimmed.isEmpty()) {
            flushParagraph()
            continue
        }

        when {
            trimmed.startsWith("### ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Heading(3, trimmed.removePrefix("### ").trim()))
            }
            trimmed.startsWith("## ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Heading(2, trimmed.removePrefix("## ").trim()))
            }
            trimmed.startsWith("# ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Heading(1, trimmed.removePrefix("# ").trim()))
            }
            trimmed.startsWith("> ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Blockquote(trimmed.removePrefix("> ").trim()))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Bullet("•", trimmed.substring(2).trim()))
            }
            else -> {
                val orderedMatch = ORDERED_LIST_REGEX.matchEntire(trimmed)
                if (orderedMatch != null) {
                    flushParagraph()
                    blocks.add(
                        MarkdownBlock.Bullet(
                            marker = orderedMatch.groupValues[1],
                            text = orderedMatch.groupValues[2].trim()
                        )
                    )
                } else {
                    if (paraBuf.isNotEmpty()) paraBuf.append('\n')
                    paraBuf.append(rawLine)
                }
            }
        }
    }
    if (inCode && codeBuf.isNotEmpty()) {
        blocks.add(MarkdownBlock.CodeBlock(codeLang, codeBuf.toString().trimEnd()))
    }
    flushParagraph()
    return blocks
}

private fun buildInlineMarkdownString(text: String, palette: BrowserColorPalette): AnnotatedString {
    return buildAnnotatedString {
        var cursor = 0
        for (match in INLINE_TOKEN_REGEX.findAll(text)) {
            if (match.range.first > cursor) {
                append(text.substring(cursor, match.range.first))
            }
            val token = match.value
            when {
                token.startsWith("**") && token.endsWith("**") && token.length > 4 -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.textPrimary)) {
                        append(token.substring(2, token.length - 2))
                    }
                }
                token.startsWith("`") && token.endsWith("`") && token.length > 2 -> {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = palette.accent,
                            background = palette.subtleSurface
                        )
                    ) {
                        append(" ${token.substring(1, token.length - 1)} ")
                    }
                }
                token.startsWith("[#") && token.endsWith("]") -> {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.accent,
                            background = palette.accentSoft
                        )
                    ) {
                        append(token)
                    }
                }
                else -> append(token)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}

/**
 * Renders SuJian-styled Markdown (headings, bullet/ordered lists, blockquotes, fenced code blocks,
 * inline `**bold**` & `` `code` ``) with clickable `[#b00X] 核对原文` citation pills at the bottom.
 */
@Composable
fun MarkdownAndCitationsView(
    markdown: String,
    onClickBlockAnchor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = BrowserTheme.colors
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val anchors = remember(markdown) { extractBlockAnchors(markdown) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val fontSize = when (block.level) {
                        1 -> 16.5.sp
                        2 -> 15.sp
                        else -> 13.5.sp
                    }
                    val color = if (block.level == 3) palette.accent else palette.textPrimary
                    Text(
                        text = buildInlineMarkdownString(block.text, palette),
                        fontSize = fontSize,
                        lineHeight = (fontSize.value + 6f).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = color
                    )
                }
                is MarkdownBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = block.marker,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.accent,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Text(
                            text = buildInlineMarkdownString(block.text, palette),
                            fontSize = 13.5.sp,
                            lineHeight = 20.5.sp,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.Blockquote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.subtleSurface)
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.5.dp)
                                .height(18.dp)
                                .background(palette.accent, RoundedCornerShape(2.dp))
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = buildInlineMarkdownString(block.text, palette),
                            fontSize = 13.sp,
                            lineHeight = 19.5.sp,
                            color = palette.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.CodeBlock -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.subtleSurface)
                            .border(0.6.dp, palette.hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 11.dp, vertical = 9.dp)
                    ) {
                        if (block.language.isNotBlank()) {
                            Text(
                                text = block.language,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = palette.textTertiary
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            Text(
                                text = block.code,
                                fontSize = 12.sp,
                                lineHeight = 17.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = palette.textPrimary
                            )
                        }
                    }
                }
                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = buildInlineMarkdownString(block.text, palette),
                        fontSize = 13.5.sp,
                        lineHeight = 21.sp,
                        color = palette.textPrimary
                    )
                }
            }
        }

        if (anchors.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                anchors.forEach { anchorId ->
                    val pillShape = RoundedCornerShape(12.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .height(28.dp)
                            .browserBounceClick(scaleDown = 0.94f, shape = pillShape) {
                                onClickBlockAnchor(anchorId)
                            }
                            .background(palette.accentSoft, pillShape)
                            .border(0.7.dp, palette.accent.copy(alpha = 0.55f), pillShape)
                            .padding(horizontal = 9.dp)
                    ) {
                        Icon(
                            imageVector = BrowserIcons.ExternalLink,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "[#$anchorId] 核对原文",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            color = palette.accent
                        )
                    }
                }
            }
        }
    }
}
