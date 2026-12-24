package com.musicone

import android.util.TypedValue
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TableAwareMovementMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.Document
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Image as MarkdownImage
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.Text as MarkdownText

private data class AiMarkdownKey(val text: String, val ink: Int, val link: Int, val background: Int, val density: Float)
private val AI_MARKDOWN_IMAGE_ID = Regex("^[0-9A-Za-z-]{1,64}$")

/** 按字符数限制缓存已解析好的 Markdown 块，列表滑出回收再滑回来不用重排，也不持有 View 引用。 */
private val aiMarkdownBlocks = object : android.util.LruCache<AiMarkdownKey, List<AiMarkdownBlock>>(400_000) {
    override fun sizeOf(key: AiMarkdownKey, value: List<AiMarkdownBlock>): Int = key.text.length.coerceAtLeast(1)
}

internal data class AiMarkdownBlock(
    val text: CharSequence = "",
    val columns: Int = 0,
    val imageId: String? = null,
    val imageCaption: String = "",
    val codeBlock: String? = null,
    val codeLanguage: String = "",
)

/** 从 Markdown 图片目标地址里规范提取工作区图片编号。 */
internal fun aiNormalizeMarkdownImageId(destination: String?): String? {
    val raw = destination?.trim().orEmpty()
        .removePrefix("image:")
        .removePrefix("workspace:")
        .removePrefix("musicone://image/")
        .trim()
    if (raw.startsWith("uploads/")) return runCatching { mioMediaId(raw) }.getOrNull()
    return raw.takeIf { AI_MARKDOWN_IMAGE_ID.matches(it) }
}

/** 提取正文 Markdown 中内联引用的工作区图片编号，用于工作区保护。 */
internal fun aiExtractMarkdownImageIds(text: String): Set<String> {
    if ("![" !in text) return emptySet()
    val ids = LinkedHashSet<String>()
    Regex("!\\[[^\\]]*]\\(([^)]+)\\)").findAll(text).forEach { match ->
        aiNormalizeMarkdownImageId(match.groupValues[1])?.let(ids::add)
    }
    return ids
}

/** 按当前主题配色提前把 Markdown 解析好，历史消息渲染出来直接就是富文本。 */
internal class AiMarkdownPreparer internal constructor(
    internal val markwon: Markwon, private val ink: Int, private val link: Int, private val background: Int, internal val density: Float,
) {
    private fun texts(message: AiChatMessageUi): List<String> = if (message.role == "user") emptyList() else
        message.blocks.filter { it.kind == "text" }.map { it.body } + listOfNotNull(message.text.takeIf { message.blocks.isEmpty() && it.isNotBlank() },
            message.result?.takeIf { it.isNotBlank() && !message.isNativeReceipt && message.receipt == null })

    fun ready(messages: List<AiChatMessageUi>): Boolean = messages.all { message ->
        texts(message).all { aiMarkdownBlocks.get(AiMarkdownKey(it, ink, link, background, density)) != null }
    }

    suspend fun prepare(messages: List<AiChatMessageUi>) = withContext(Dispatchers.Default) {
        messages.forEach { message -> texts(message).forEach { render(it) } }
    }

    @Synchronized internal fun render(text: String): List<AiMarkdownBlock> {
        val key = AiMarkdownKey(text, ink, link, background, density)
        aiMarkdownBlocks.get(key)?.let { return it }
        val document = markwon.parse(text)
        val result = mutableListOf<AiMarkdownBlock>()
        var node = document.firstChild
        while (node != null) {
            val current = node
            node = current.next
            if (current is Paragraph && containsWorkspaceImage(current)) {
                appendParagraphWithImages(current, result)
                continue
            }
            if (current is FencedCodeBlock) {
                result += AiMarkdownBlock(
                    codeBlock = current.literal.orEmpty().trimEnd('\n', '\r'),
                    codeLanguage = current.info.orEmpty().trim().substringBefore(' '),
                )
                continue
            }
            if (current is IndentedCodeBlock) {
                result += AiMarkdownBlock(codeBlock = current.literal.orEmpty().trimEnd('\n', '\r'))
                continue
            }
            val columns = if (current is TableBlock) {
                var count = 0
                var cell = current.firstChild?.firstChild?.firstChild
                while (cell != null) { count++; cell = cell.next }
                count.coerceAtLeast(1)
            } else 0
            val rendered = markwon.render(current)
            result += AiMarkdownBlock(if (columns > 0) rendered else rendered.trimEndNewlines(), columns)
        }
        aiMarkdownBlocks.put(key, result)
        return result
    }

    private fun containsWorkspaceImage(paragraph: Paragraph): Boolean {
        var child = paragraph.firstChild
        while (child != null) {
            if (child is MarkdownImage && aiNormalizeMarkdownImageId(child.destination) != null) return true
            child = child.next
        }
        return false
    }

    private fun appendParagraphWithImages(paragraph: Paragraph, output: MutableList<AiMarkdownBlock>) {
        var buffer = Paragraph()
        fun flushText() {
            if (buffer.firstChild == null) return
            val doc = Document().apply { appendChild(buffer) }
            val rendered = markwon.render(doc).trimEndNewlines()
            if (rendered.isNotBlank()) output += AiMarkdownBlock(rendered)
            buffer = Paragraph()
        }
        var child = paragraph.firstChild
        while (child != null) {
            val next = child.next
            val imageId = (child as? MarkdownImage)?.let { aiNormalizeMarkdownImageId(it.destination) }
            if (imageId != null) {
                flushText()
                output += AiMarkdownBlock(imageId = imageId, imageCaption = collectNodeText(child).trim())
            } else {
                child.unlink()
                buffer.appendChild(child)
            }
            child = next
        }
        flushText()
    }

    private fun collectNodeText(root: Node): String = buildString {
        fun visit(node: Node) {
            if (node is MarkdownText) append(node.literal)
            var child = node.firstChild
            while (child != null) { visit(child); child = child.next }
        }
        visit(root)
    }
}

/** 块间距由外层统一控制，去掉 Markwon 在每块末尾补的空行；只去换行，行内代码末尾的不换行空格要保留。 */
private fun CharSequence.trimEndNewlines(): CharSequence {
    var end = length
    while (end > 0 && this[end - 1] == '\n') end--
    return if (end == length) this else subSequence(0, end)
}

@Composable
internal fun rememberAiMarkdownPreparer(): AiMarkdownPreparer {
    return checkNotNull(LocalAiMarkdownPreparer.current)
}

/** 使用完整 Markdown 解析器；表格单独横向滚动，工作区图片按块内联贴出并支持点击看大图。 */
@Composable
internal fun AiMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    streaming: Boolean = false,
    onPreviewImage: (String) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurface.toArgb()
    val link = colors.primary.toArgb()
    val codeBackground = colors.surfaceContainerHigh.toArgb()
    val size = (if (small) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge).fontSize.value
    val preparer = rememberAiMarkdownPreparer()
    val markwon = preparer.markwon
    val cacheKey = remember(text, ink, link, codeBackground, preparer.density) { AiMarkdownKey(text, ink, link, codeBackground, preparer.density) }
    val initialBlocks = remember(cacheKey) {
        aiMarkdownBlocks.get(cacheKey) ?: if (streaming)
            listOf(AiMarkdownBlock(android.text.SpannableString(text))) else emptyList()
    }
    val blocks by produceState(initialBlocks, cacheKey, markwon) {
        aiMarkdownBlocks.get(cacheKey)?.let { value = it; return@produceState }
        // 流式尾部解析不阻塞主线程，保留上一份富文本直至新结果就绪。
        value = withContext(Dispatchers.Default) { preparer.render(text) }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (small) 6.dp else 10.dp)) {
        if (blocks.isEmpty() && text.isNotBlank()) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 1.5.dp)
        blocks.forEach { block ->
            val imageId = block.imageId
            val codeBlock = block.codeBlock
            if (imageId != null) {
                AiMarkdownInlineImage(imageId, block.imageCaption, onPreviewImage)
            } else if (codeBlock != null) {
                AiMarkdownCodeBlock(codeBlock, block.codeLanguage)
            } else if (block.columns > 0) BoxWithConstraints(Modifier.fillMaxWidth()) {
                val tableWidth = maxOf(maxWidth, (block.columns * 128).dp)
                Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    AiMarkdownText(block.text, markwon, ink, link, size, Modifier.width(tableWidth), codeBleed = false)
                }
            } else AiMarkdownText(block.text, markwon, ink, link, size, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun AiMarkdownInlineImage(imageId: String, caption: String, onPreviewImage: (String) -> Unit) {
    val previewDispatcher = LocalAiImagePreview.current
    var tileBounds by remember(imageId) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val aspect = rememberAiWorkspaceImageAspect(imageId)
    val visible = tileBounds?.isEmpty == false
    val bitmap = if (visible) key(imageId) { rememberAiWorkspaceBitmap(imageId, 960) } else null
    val maxHeight = (windowHeightDp() * .58f).coerceIn(220.dp, 420.dp)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val widthLimit = minOf(320.dp, maxWidth)
            val (w, h) = aiPreviewBoxSizeDp(aspect ?: bitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) },
                widthLimit.value, maxHeight.value)
            Box(
                Modifier.size(w.dp, h.dp)
                    .onGloballyPositioned { tileBounds = it.boundsInRoot() }
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .clickable {
                        if (previewDispatcher != null) previewDispatcher(AiImagePreviewRequest(imageId, tileBounds, 16f))
                        else onPreviewImage(imageId)
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(bitmap, contentDescription = caption.ifBlank { "图片" }, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize())
                } else if (visible) {
                    Icon(Icons.Rounded.BrokenImage, contentDescription = "图片不可用",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                }
            }
        }
        if (caption.isNotBlank()) {
            Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 围栏/缩进代码块：圆角浅灰卡片 + 横向滚动 + 选中复制，避免原生硬直角色块。 */
@Composable
private fun AiMarkdownCodeBlock(code: String, language: String) {
    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (language.isNotBlank()) {
                Text(
                    language,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        code,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            lineHeight = 19.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun AiMarkdownText(text: CharSequence, markwon: Markwon, ink: Int, link: Int, size: Float, modifier: Modifier,
    codeBleed: Boolean = true) {
    // 原生 TextView 只认系统密度，字号先按 Compose 当前（含界面大小缩放）的密度换成像素。
    val sizePx = with(androidx.compose.ui.platform.LocalDensity.current) { size.sp.toPx() }
    // 行首、行尾的代码底色要比文字宽一点：控件两侧各外扩并补同样的内边距，文字位置不变。表格宽度由插件计算，不外扩。
    val bleed = if (codeBleed) with(androidx.compose.ui.platform.LocalDensity.current) { AI_INLINE_CODE_PAD_X_DP.dp.roundToPx() + 1 } else 0
    AndroidView(modifier = modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.offset(horizontal = bleed * 2))
        layout(placeable.width - bleed * 2, placeable.height) { placeable.place(-bleed, 0) }
    }, factory = { context -> TextView(context).apply {
        setPadding(bleed, 0, bleed, 0)
        // TextView 会按内边距裁剪，透明阴影只用来把裁剪范围放宽到底色边缘。
        if (bleed > 0) setShadowLayer(bleed.toFloat(), 0f, 0f, android.graphics.Color.TRANSPARENT)
        includeFontPadding = false
        setLineSpacing(0f, 1.3f)
        setTextIsSelectable(true)
        movementMethod = TableAwareMovementMethod.create()
    } }, update = { view ->
        view.setTextColor(ink)
        view.setLinkTextColor(link)
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx)
        // 文本对象没变就不重复 setText，避免打断选词或触发 TextView 重排。
        if (view.tag !== text) {
            markwon.setParsedMarkdown(view, text as android.text.Spanned)
            view.tag = text
        }
    })
}
