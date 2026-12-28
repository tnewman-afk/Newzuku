package moe.shizuku.manager.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import moe.shizuku.manager.R
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import org.commonmark.node.Text as Words

private val parser: Parser = Parser.builder().extensions(listOf(TablesExtension.create(), StrikethroughExtension.create())).build()

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }

/** What the AI wrote, as it meant it to look. */
@Composable
internal fun Markdown(text: String, modifier: Modifier = Modifier, color: Color = Chat.colors.text) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // While an answer comes in only its last part changes. The finished ones are neither read nor drawn again.
        remember(text) { parts(text) }.forEach { Part(it, color) }
    }

@Composable
private fun Part(text: String, color: Color) {
    val read = remember(text) { parser.parse(text) }
    read.children().forEach { Block(it, color) }
}

private val ITEM = Regex("""^\s{0,3}([-*+]|\d+[.)])\s""")

/** Cut at blank lines, except inside code and where the next line still belongs to a list. */
internal fun parts(text: String): List<String> {
    val all = ArrayList<String>()
    val part = StringBuilder()
    var fence: String? = null
    val lines = text.split('\n')
    lines.forEachIndexed { index, line ->
        val start = line.trimStart()
        val mark = listOf("```", "~~~").firstOrNull(start::startsWith)
        if (mark != null) fence = if (fence == null) mark else if (fence == mark) null else fence
        if (line.isBlank() && fence == null && part.isNotBlank()) {
            val next = lines.getOrNull(index + 1).orEmpty()
            val inList = ITEM.containsMatchIn(next) && ITEM.containsMatchIn(part.lineSequence().first())
            if (next.isNotBlank() && !next[0].isWhitespace() && !inList) {
                all += part.toString()
                part.setLength(0)
                return@forEachIndexed
            }
        }
        part.append(line).append('\n')
    }
    if (part.isNotBlank()) all += part.toString()
    return all
}

@Composable
private fun Block(node: Node, color: Color) {
    val colors = Chat.colors
    when (node) {
        is Heading -> Text(
            inline(node), Modifier.padding(top = if (node.previous == null) 0.dp else 6.dp), color = color,
            style = if (node.level <= 2) ChatType.title.copy(fontSize = 18.sp, lineHeight = 25.sp) else ChatType.head
        )
        is Paragraph -> Text(inline(node), style = ChatType.body, color = color)
        is FencedCodeBlock -> CodeBlock(node.literal.trimEnd('\n'))
        is IndentedCodeBlock -> CodeBlock(node.literal.trimEnd('\n'))
        is BulletList, is OrderedList -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val first = (node as? OrderedList)?.markerStartNumber ?: 1
            node.children().forEachIndexed { index, item ->
                Row {
                    Text(
                        if (node is OrderedList) "${first + index}." else "•",
                        Modifier.width(if (node is OrderedList) 26.dp else 20.dp), style = ChatType.body, color = colors.subtle
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { item.children().forEach { Block(it, color) } }
                }
            }
        }
        is BlockQuote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(Pill).background(colors.strong))
            Column(Modifier.padding(start = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                node.children().forEach { Block(it, colors.muted) }
            }
        }
        is ThematicBreak -> Line()
        is TableBlock -> Table(node)
        is HtmlBlock -> Text(node.literal.trim(), style = ChatType.mono, color = colors.muted)
        else -> node.children().forEach { Block(it, color) }
    }
}

@Composable
private fun Table(table: TableBlock) {
    val colors = Chat.colors
    val rows = remember(table) {
        table.children().flatMap { part ->
            part.children().map { row -> (part is TableHead) to row.children().filterIsInstance<TableCell>().toList() }
        }.toList()
    }
    // A column is as wide as its text needs, up to a limit, and a wide table scrolls.
    val widths = remember(table) {
        List(rows.maxOf { it.second.size }) { column ->
            (rows.maxOf { (_, cells) -> cells.getOrNull(column)?.let(::plain)?.length ?: 0 } * 8 + 26).coerceIn(64, 220)
        }
    }
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.clip(shape).border(1.dp, colors.line, shape).horizontalScroll(rememberScrollState())) {
        rows.forEachIndexed { index, (head, cells) ->
            if (index > 0) Box(Modifier.width(widths.sum().dp).height(1.dp).background(colors.line))
            Row(Modifier.background(if (head) colors.raised else Color.Transparent)) {
                cells.forEachIndexed { column, cell ->
                    Text(
                        inline(cell), Modifier.width(widths[column].dp).padding(horizontal = 12.dp, vertical = 9.dp),
                        style = if (head) ChatType.label.copy(fontSize = 13.5.sp) else ChatType.small.copy(fontSize = 13.5.sp)
                    )
                }
            }
        }
    }
}

private fun plain(node: Node): String = when (node) {
    is Words -> node.literal
    is Code -> node.literal
    else -> node.children().joinToString("", transform = ::plain)
}

@Composable
private fun inline(node: Node): AnnotatedString {
    val colors = Chat.colors
    return remember(node, colors) {
        buildAnnotatedString {
            fun all(of: Node, add: (Node) -> Unit) = of.children().forEach(add)
            fun add(part: Node) {
                when (part) {
                    is Words -> append(part.literal)
                    is Code -> withStyle(SpanStyle(fontFamily = ChatType.code, fontSize = 0.88.em, background = colors.high)) {
                        append("\u2009${part.literal}\u2009")
                    }
                    is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { all(part, ::add) }
                    is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { all(part, ::add) }
                    is Strikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { all(part, ::add) }
                    // Only a page on the web is opened. Anything else is a file or a word in brackets.
                    is Link -> if (part.destination.startsWith("https://") || part.destination.startsWith("http://")) {
                        withLink(LinkAnnotation.Url(part.destination, TextLinkStyles(SpanStyle(color = colors.accent)))) { all(part, ::add) }
                    } else all(part, ::add)
                    is SoftLineBreak -> append(' ')
                    is HardLineBreak -> append('\n')
                    is HtmlInline -> if (part.literal.startsWith("<br", ignoreCase = true)) append('\n')
                    else -> all(part, ::add)
                }
            }
            all(node, ::add)
        }
    }
}

/** From the left in every language: turned round, code is no code any more. */
@Composable
internal fun CodeBlock(text: String) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    val colors = Chat.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(colors.card).border(1.dp, colors.line, shape), verticalAlignment = Alignment.Top) {
        Text(
            text, Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 14.dp, top = 12.dp, bottom = 12.dp),
            style = ChatType.mono, softWrap = false
        )
        ChatIconButton(ChatIcons.copy, stringResource(R.string.zuku_chat_copy), tint = colors.subtle, size = 16.dp, box = 42.dp) { context.copy(text) }
    }
}
