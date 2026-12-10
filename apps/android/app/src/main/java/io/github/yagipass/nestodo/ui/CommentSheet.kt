package io.github.yagipass.nestodo.ui

import android.view.KeyCharacterMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.yagipass.nestodo.CommentsState
import io.github.yagipass.nestodo.TodoUiState
import io.github.yagipass.nestodo.TodoViewModel
import io.github.yagipass.nestodo.data.commentImage
import io.github.yagipass.nestodo.domain.Attachment
import io.github.yagipass.nestodo.domain.COMMENT_IMAGE_EDGE
import io.github.yagipass.nestodo.domain.LinkPreview
import io.github.yagipass.nestodo.domain.MAX_COMMENT_IMAGES
import io.github.yagipass.nestodo.domain.MAX_COMMENT_LENGTH
import io.github.yagipass.nestodo.domain.Pending
import io.github.yagipass.nestodo.domain.Stamped
import io.github.yagipass.nestodo.domain.TimelineItem
import io.github.yagipass.nestodo.domain.Via
import io.github.yagipass.nestodo.domain.byDay
import io.github.yagipass.nestodo.domain.imageCount
import io.github.yagipass.nestodo.domain.linkLabel
import io.github.yagipass.nestodo.domain.linkPath
import io.github.yagipass.nestodo.domain.mayHaveLinkPreview
import io.github.yagipass.nestodo.domain.nextMidnight
import io.github.yagipass.nestodo.domain.soleLinkOf
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface LogLine {
    val key: String

    data class Date(val label: String, override val key: String) : LogLine

    data class Item(
        val stamped: Stamped,
        val first: Boolean,
        val last: Boolean,
        override val key: String,
    ) : LogLine

    data object Unwritten : LogLine {
        override val key = "unwritten"
    }

    data object Unloaded : LogLine {
        override val key = "unloaded"
    }
}

internal fun logLines(comments: CommentsState, now: Instant, zone: ZoneId): List<LogLine> =
    buildList {
        byDay(comments.entries, now, zone).forEach { day ->
            add(LogLine.Date(day.label, "date:$size"))
            day.entries.forEachIndexed { index, stamped ->
                val key =
                    when (val entry = stamped.entry) {
                        is TimelineItem.Comment -> "comment:${entry.id}"
                        is Pending -> "pending:${entry.key}"
                        else -> "event:$size"
                    }
                add(LogLine.Item(stamped, index == 0, index == day.entries.lastIndex, key))
            }
        }
        if (comments.items != null && !comments.written) add(LogLine.Unwritten)
        if (comments.failed) add(LogLine.Unloaded)
    }

internal data class Crumb(val key: Long, val title: String, val icon: String?)

internal fun crumbText(
    path: List<Crumb>,
    draws: (String) -> Boolean,
    styles: TextLinkStyles?,
    onPick: (Long) -> Unit,
): AnnotatedString = buildAnnotatedString {
    path.forEachIndexed { index, crumb ->
        if (index > 0) append(" › ")
        withLink(LinkAnnotation.Clickable("crumb:${crumb.key}", styles) { onPick(crumb.key) }) {
            crumb.icon?.takeIf(draws)?.let {
                appendInlineContent(it, "\uFFFC")
                append("\u202F")
            }
            append(crumb.title)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentSheet(
    state: TodoUiState,
    comments: CommentsState,
    images: IconImages,
    viewModel: TodoViewModel,
    onOpenLink: (String) -> Unit,
) {
    val node = state.outline[comments.key] ?: return
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    val expand: () -> Unit = { scope.launch { sheetState.expand() } }
    val path =
        state.outline
            .ancestors(comments.key)
            .mapNotNull { state.outline[it] }
            .map { Crumb(it.key, it.title.ifEmpty { "Untitled" }, it.icon) }
    var shown by remember { mutableStateOf(comments.key) }
    LaunchedEffect(comments.key) {
        if (comments.key == shown) return@LaunchedEffect
        shown = comments.key
        if (sheetState.currentValue == SheetValue.Expanded) sheetState.partialExpand()
    }

    ModalBottomSheet(
        onDismissRequest = viewModel::closeComments,
        sheetState = sheetState,
        containerColor = colors.background,
    ) {
        key(comments.key) {
            var viewing by remember { mutableStateOf<ByteArray?>(null) }
            val draft = remember { TextFieldState() }
            val log =
                LogView(
                    state.pictures,
                    state.previews,
                    comments.cardless,
                    viewModel,
                    onOpenLink,
                    expand,
                ) {
                    viewing = it
                }
            Column(Modifier.fillMaxWidth().fillMaxHeight().inView(sheetState).imePadding()) {
                Header(
                    path,
                    images,
                    node.title,
                    node.completed,
                    enabled = state.loaded,
                    onCheck = viewModel::finishTodo,
                    onCrumb = viewModel::jumpTo,
                ) {
                    scope
                        .launch { sheetState.hide() }
                        .invokeOnCompletion {
                            if (!sheetState.isVisible) viewModel.closeComments()
                        }
                }
                HorizontalDivider(color = colors.outlineVariant)
                Log(comments, log, Modifier.weight(1f))
                Composer(comments, draft, viewModel, expand)
            }
            comments.deleting?.let { DeleteCommentDialog(it, viewModel) }
            if (comments.finishing) {
                CompleteDialog(
                    state.outline,
                    comments.key,
                    onConfirm = viewModel::confirmFinish,
                    onDismiss = viewModel::cancelFinish,
                )
            }
            viewing?.let { PictureDialog(it) { viewing = null } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.inView(sheet: SheetState): Modifier = layout { measurable, constraints ->
    val hidden = if (sheet.hasExpandedState) sheet.requireOffset().roundToInt() else 0
    val shown = (constraints.maxHeight - hidden).coerceIn(0, constraints.maxHeight)
    val placeable = measurable.measure(constraints.copy(minHeight = shown, maxHeight = shown))
    layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
}

@Composable
private fun Crumbs(
    path: List<Crumb>,
    images: IconImages,
    onPick: (Long) -> Unit,
    modifier: Modifier,
) {
    val style = MaterialTheme.typography.bodySmall
    val touched = SpanStyle(background = MaterialTheme.colorScheme.secondaryContainer)
    val styles =
        remember(touched) {
            TextLinkStyles(focusedStyle = touched, hoveredStyle = touched, pressedStyle = touched)
        }
    val pick by rememberUpdatedState(onPick)
    val text =
        remember(path, images, styles) { crumbText(path, images::draws, styles) { pick(it) } }
    val side = with(LocalDensity.current) { (style.fontSize * 1.3f).toDp() }
    val icons =
        path
            .mapNotNull { it.icon }
            .distinct()
            .associateWith { icon ->
                InlineTextContent(
                    Placeholder(1.3.em, 1.3.em, PlaceholderVerticalAlign.TextCenter)
                ) {
                    TodoIcon(icon, muted = false, images = images, size = side)
                }
            }
    Text(
        text,
        style = style,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        inlineContent = icons,
        modifier = modifier,
    )
}

@Composable
private fun Header(
    path: List<Crumb>,
    images: IconImages,
    title: String,
    done: Boolean,
    enabled: Boolean,
    onCheck: () -> Unit,
    onCrumb: (Long) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val name = title.ifEmpty { "Untitled" }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, bottom = 4.dp)) {
        Column(Modifier.weight(1f)) {
            if (path.isNotEmpty()) {
                Crumbs(
                    path,
                    images,
                    onPick = onCrumb,
                    modifier = Modifier.padding(start = 15.dp, top = 4.dp, bottom = 2.dp),
                )
            }
            Row {
                DoneToggle(done, enabled, onCheck)
                Text(
                    remember(name, colors.primary) { shownText(name, colors.primary) },
                    style =
                        typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            textDecoration = if (done) TextDecoration.LineThrough else null,
                        ),
                    color = if (done) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    inlineContent = LinkIcon,
                    modifier = Modifier.padding(top = 12.dp, bottom = 12.dp, end = 4.dp),
                )
            }
        }
        IconButton(onClick = onClose) {
            Icon(NestodoIcons.Close, contentDescription = "Close comments")
        }
    }
}

@Composable
private fun DoneToggle(done: Boolean, enabled: Boolean, onCheck: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    IconToggleButton(checked = done, onCheckedChange = { onCheck() }, enabled = enabled) {
        Box(
            Modifier.alpha(if (enabled) 1f else 0.4f)
                .size(18.dp)
                .clip(shape)
                .then(
                    if (done) Modifier.background(colors.primary)
                    else Modifier.border(2.dp, colors.onSurfaceVariant, shape)
                )
                .semantics { contentDescription = "Done" },
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                Icon(
                    NestodoIcons.Tick,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

private class LogView(
    val pictures: Map<String, ByteArray>,
    val previews: Map<Pair<Long, String>, LinkPreview?>,
    val cardless: Set<Pair<Long, String>>,
    val viewModel: TodoViewModel,
    val onOpenLink: (String) -> Unit,
    val onEditing: () -> Unit,
    val onOpenPicture: (ByteArray) -> Unit,
)

@Composable
private fun Log(comments: CommentsState, view: LogView, modifier: Modifier) {
    val viewModel = view.viewModel
    val zone = ZoneId.systemDefault()
    val now by
        produceState(Instant.now(), zone) {
            while (true) {
                delay(Duration.between(Instant.now(), nextMidnight(value, zone)).toMillis())
                value = Instant.now()
            }
        }
    val lines =
        remember(comments.items, comments.local, comments.failed, now) {
                logLines(comments, now, zone)
            }
            .asReversed()
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) { listState.scrollToItem(0) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        items(lines.size, key = { lines[it].key }) { index ->
            when (val line = lines[index]) {
                is LogLine.Date -> DateLine(line.label)
                is LogLine.Item ->
                    when (val entry = line.stamped.entry) {
                        is TimelineItem.Event -> EventLine(entry, line)
                        is TimelineItem.Comment ->
                            CommentLine(entry, line, comments.editing == entry.id, view)
                        is Pending -> PendingLine(entry, line, view)
                    }
                LogLine.Unwritten -> Notice("Nothing written yet. Note what you did or found.")
                LogLine.Unloaded ->
                    Notice("Couldn't load the comments.") {
                        TextButton(onClick = viewModel::retryComments) { Text("Try again") }
                    }
            }
        }
    }
}

@Composable
private fun DateLine(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
    )
}

private val NodeWidth = 12.dp

private val EventHeight = 20.dp

private val MetaHeight = 36.dp

private fun Modifier.rail(line: LogLine.Item, color: Color, at: Dp) = drawBehind {
    val x = (NodeWidth / 2).toPx()
    val top = if (line.first) at.toPx() else 0f
    val bottom = if (line.last) at.toPx() else size.height
    if (bottom > top) drawLine(color, Offset(x, top), Offset(x, bottom), 2.dp.toPx())
}

@Composable
private fun EventLine(event: TimelineItem.Event, line: LogLine.Item) {
    val colors = MaterialTheme.colorScheme
    val log = LocalLogColors.current
    val (label, icon) =
        when (event.kind) {
            TimelineItem.Event.Kind.Created -> "Created" to NestodoIcons.Plus
            TimelineItem.Event.Kind.Completed -> "Completed" to NestodoIcons.Tick
            TimelineItem.Event.Kind.Reopened -> "Reopened" to NestodoIcons.Reopen
        }
    val (fill, tint) =
        when (event.kind) {
            TimelineItem.Event.Kind.Created -> log.soft to colors.primary
            TimelineItem.Event.Kind.Completed -> colors.primary to colors.onPrimary
            TimelineItem.Event.Kind.Reopened -> colors.background to colors.primary
        }
    Row(
        Modifier.fillMaxWidth().rail(line, log.soft, EventHeight / 2).padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(NodeWidth, EventHeight), contentAlignment = Alignment.Center) {
            Box(
                Modifier.requiredSize(16.dp)
                    .clip(CircleShape)
                    .background(fill)
                    .then(
                        if (event.kind == TimelineItem.Event.Kind.Reopened) {
                            Modifier.border(1.5.dp, LocalGuideColor.current, CircleShape)
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(10.dp))
            }
        }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = colors.onSurface, fontWeight = FontWeight.SemiBold)) {
                    append(label)
                }
                append(" · ${line.stamped.time}")
            },
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 20.sp),
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun CommentNode(via: Via) {
    val colors = MaterialTheme.colorScheme
    val log = LocalLogColors.current
    Box(Modifier.size(NodeWidth, MetaHeight), contentAlignment = Alignment.Center) {
        if (via == Via.Mcp) {
            Box(
                Modifier.requiredSize(20.dp)
                    .clip(CircleShape)
                    .background(colors.background)
                    .border(1.5.dp, log.node, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    NestodoIcons.Bot,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(12.dp),
                )
            }
        } else {
            Box(
                Modifier.size(12.dp)
                    .clip(CircleShape)
                    .background(colors.background)
                    .border(2.dp, log.node, CircleShape)
            )
        }
    }
}

@Composable
private fun CommentLine(
    comment: TimelineItem.Comment,
    line: LogLine.Item,
    editing: Boolean,
    view: LogView,
) {
    val viewModel = view.viewModel
    val colors = MaterialTheme.colorScheme
    val log = LocalLogColors.current
    val mcp = comment.via == Via.Mcp
    val key = comment.id to comment.body
    val sole = remember(comment.body) { soleLinkOf(comment.body) }
    Row(
        Modifier.fillMaxWidth().rail(line, log.soft, MetaHeight / 2).padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CommentNode(comment.via)
        Column(Modifier.weight(1f)) {
            Row(
                Modifier.heightIn(min = MetaHeight),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (mcp) {
                    Text(
                        "via MCP",
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                        color = colors.primary,
                    )
                    Meta("·")
                }
                Meta(line.stamped.time + if (comment.editedAt != null) " (edited)" else "")
                Spacer(Modifier.weight(1f))
                if (!editing) {
                    IconButton(
                        onClick = { viewModel.editComment(comment.id) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            NestodoIcons.Edit,
                            contentDescription = "Edit this comment",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { viewModel.startDeleteComment(comment) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            NestodoIcons.Delete,
                            contentDescription = "Delete this comment",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            when {
                editing -> CommentEditor(comment, viewModel, view.onEditing)
                sole != null -> {
                    val preview = view.previews[key]
                    LinkCard(
                        preview?.url ?: sole,
                        preview,
                        preview?.image?.let(view.pictures::get),
                        loading =
                            key !in view.previews &&
                                key !in view.cardless &&
                                mayHaveLinkPreview(comment.body),
                        view.onOpenLink,
                    )
                }
                else -> {
                    if (comment.body.isNotBlank()) {
                        if (mcp) {
                            Box(
                                Modifier.padding(top = 2.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(log.fill)
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                MarkdownText(comment.body, view.onOpenLink)
                            }
                        } else {
                            MarkdownText(comment.body, view.onOpenLink)
                        }
                    }
                    view.previews[key]?.let { preview ->
                        LinkCard(
                            preview.url,
                            preview,
                            preview.image?.let(view.pictures::get),
                            loading = false,
                            view.onOpenLink,
                        )
                    }
                }
            }
            Pictures(comment.images.map { view.pictures[it.id] }, view.onOpenPicture)
        }
    }
}

@Composable
private fun PendingLine(pending: Pending, line: LogLine.Item, view: LogView) {
    Row(
        Modifier.fillMaxWidth()
            .rail(line, LocalLogColors.current.soft, MetaHeight / 2)
            .padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.alpha(0.6f)) { CommentNode(Via.App) }
        Column(Modifier.weight(1f).alpha(0.6f)) {
            Row(
                Modifier.heightIn(min = MetaHeight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Meta("Sending…")
            }
            if (pending.body.isNotBlank()) MarkdownText(pending.body, view.onOpenLink)
            Pictures(pending.images.map { it.bytes }, view.onOpenPicture)
        }
    }
}

private val PictureShape = RoundedCornerShape(10.dp)

private val CardShape = RoundedCornerShape(10.dp)

private val CardPictureShape = RoundedCornerShape(6.dp)

private val CardPictureWidth = 64.dp

private val CardPictureHeight = 40.dp

private val ComposeShape = RoundedCornerShape(12.dp)

internal data class CardText(val title: String?, val detail: String?)

internal fun cardText(url: String, title: String?, loading: Boolean): CardText {
    val host = linkLabel(url)
    return when {
        loading -> CardText(null, host)
        title != null -> CardText(title, host)
        else -> CardText(host, linkPath(url))
    }
}

internal fun thumbnailWidth(height: Dp, pictureWidth: Int, pictureHeight: Int): Dp =
    (height * pictureWidth / pictureHeight).coerceAtLeast(48.dp)

@Composable
private fun rememberPicture(bytes: ByteArray?, size: Dp): ImageBitmap? {
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val picture by
        produceState<ImageBitmap?>(null, bytes, pixels) {
            value = bytes?.let { withContext(Dispatchers.Default) { decodePicture(it, pixels) } }
        }
    return picture
}

@Composable
private fun Thumbnail(
    bytes: ByteArray?,
    size: Dp,
    fill: Color,
    modifier: Modifier = Modifier,
    keepShape: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val picture = rememberPicture(bytes, size)
    val width =
        picture?.takeIf { keepShape }?.let { thumbnailWidth(size, it.width, it.height) } ?: size
    Box(
        modifier
            .size(width, size)
            .clip(PictureShape)
            .background(fill)
            .border(1.dp, colors.outlineVariant, PictureShape)
    ) {
        picture?.let {
            Image(
                it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun LinkCard(
    url: String,
    preview: LinkPreview?,
    picture: ByteArray?,
    loading: Boolean,
    onOpen: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val text = cardText(url, preview?.title, loading)
    Row(
        Modifier.padding(top = 6.dp)
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.surfaceContainerLowest)
            .border(1.dp, colors.outlineVariant, CardShape)
            .clickable(onClickLabel = "Open link") { onOpen(url) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (preview?.image != null) {
            val bitmap = rememberPicture(picture, CardPictureWidth)
            Box(
                Modifier.size(CardPictureWidth, CardPictureHeight)
                    .clip(CardPictureShape)
                    .background(colors.secondaryContainer)
            ) {
                bitmap?.let {
                    Image(
                        it,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        } else {
            Box(
                Modifier.size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    NestodoIcons.Chain,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (text.title == null) {
                Box(
                    Modifier.padding(vertical = 4.dp)
                        .fillMaxWidth(0.6f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(colors.outlineVariant)
                )
            } else {
                Text(
                    text.title,
                    style =
                        typography.bodyMedium.copy(
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            text.detail?.let {
                Text(
                    it,
                    style = typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            NestodoIcons.Link,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun Pictures(pictures: List<ByteArray?>, onOpen: (ByteArray) -> Unit) {
    if (pictures.isEmpty()) return
    FlowRow(
        Modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        pictures.forEachIndexed { index, bytes ->
            val label = "Open image ${index + 1} of ${pictures.size}"
            Thumbnail(
                bytes,
                72.dp,
                LocalLogColors.current.soft,
                if (bytes == null) Modifier
                else
                    Modifier.clickable(onClickLabel = label) { onOpen(bytes) }
                        .semantics {
                            contentDescription = label
                        },
                keepShape = true,
            )
        }
    }
}

@Composable
private fun PictureDialog(bytes: ByteArray, onClose: () -> Unit) {
    val picture by
        produceState<ImageBitmap?>(null, bytes) {
            value = withContext(Dispatchers.Default) { decodePicture(bytes, COMMENT_IMAGE_EDGE) }
        }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.9f))
                .clickable(onClickLabel = "Close image", onClick = onClose)
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            picture?.let {
                Image(
                    it,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(NestodoIcons.Close, contentDescription = "Close image", tint = Color.White)
            }
        }
    }
}

@Composable
private fun DraftPicture(attachment: Attachment, onRemove: () -> Unit) {
    Box {
        Thumbnail(
            attachment.bytes,
            56.dp,
            MaterialTheme.colorScheme.secondaryContainer,
            if (attachment.uploading) Modifier.alpha(0.4f) else Modifier,
        )
        if (attachment.uploading) {
            CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(20.dp),
                strokeWidth = 2.dp,
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd)
                .padding(3.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable(onClickLabel = "Remove image", onClick = onRemove)
                .semantics { contentDescription = "Remove image" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                NestodoIcons.Close,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
private fun Meta(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Notice(text: String, action: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        action?.invoke()
    }
}

@Composable
private fun CommentField(
    state: TextFieldState,
    label: String,
    placeholder: String?,
    modifier: Modifier,
    framed: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    val input = remember(state) { state.typing(singleLine = false, maxLength = MAX_COMMENT_LENGTH) }
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        state = state,
        modifier =
            modifier
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label },
        inputTransformation = input,
        textStyle = style.copy(color = colors.onSurface),
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
        cursorBrush = SolidColor(colors.primary),
        decorator = { inner ->
            Box(
                if (framed) {
                    Modifier.heightIn(min = 48.dp)
                        .border(
                            1.5.dp,
                            if (focused) colors.primary else colors.outlineVariant,
                            ComposeShape,
                        )
                        .background(colors.surfaceContainerLowest, ComposeShape)
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                } else {
                    Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
                },
                contentAlignment = Alignment.CenterStart,
            ) {
                if (placeholder != null && state.text.isEmpty()) {
                    Text(placeholder, style = style, color = colors.onSurfaceVariant)
                }
                inner()
            }
        },
    )
}

internal fun isPostKey(
    enter: Boolean,
    shift: Boolean,
    ctrl: Boolean,
    meta: Boolean,
    alt: Boolean,
    hardware: Boolean,
) = enter && !shift && !alt && (hardware || ctrl || meta)

private fun submitKey(
    event: KeyEvent,
    field: TextFieldState,
    submit: () -> Unit,
    cancel: (() -> Unit)? = null,
): Boolean {
    val down = event.type == KeyEventType.KeyDown
    val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
    return when {
        isPostKey(
            enter,
            event.isShiftPressed,
            event.isCtrlPressed,
            event.isMetaPressed,
            event.isAltPressed,
            hardware = event.nativeKeyEvent.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD,
        ) -> {
            if (field.composition != null) return false
            if (down) submit()
            true
        }
        event.key == Key.Escape && cancel != null -> {
            if (down) cancel()
            true
        }
        else -> false
    }
}

@Composable
private fun Composer(
    comments: CommentsState,
    draft: TextFieldState,
    viewModel: TodoViewModel,
    onFocused: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val pick =
        rememberLauncherForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(MAX_COMMENT_IMAGES)
        ) { uris ->
            val room = viewModel.roomForImages(uris.size)
            scope.launch {
                for (uri in uris.take(room)) {
                    val image =
                        withContext(Dispatchers.IO) { commentImage(context.contentResolver, uri) }
                    viewModel.attachImage(image)
                }
            }
        }

    fun post() {
        if (viewModel.postComment(draft.text.toString())) draft.clearText()
    }

    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
    ) {
        Column(
            Modifier.fillMaxWidth()
                .border(
                    1.5.dp,
                    if (focused) colors.primary else colors.outlineVariant,
                    ComposeShape,
                )
                .background(colors.surfaceContainerLowest, ComposeShape)
        ) {
            if (comments.attachments.isNotEmpty()) {
                Row(
                    Modifier.padding(start = 10.dp, top = 10.dp, end = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    comments.attachments.forEach { attachment ->
                        DraftPicture(attachment) { viewModel.detachImage(attachment.key) }
                    }
                }
            }
            CommentField(
                draft,
                label = "Add a comment",
                placeholder = "Add to the log…",
                modifier =
                    Modifier.fillMaxWidth()
                        .onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused) onFocused()
                        }
                        .onPreviewKeyEvent { submitKey(it, draft, ::post) },
                framed = false,
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        pick.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly
                            )
                        )
                    },
                    enabled = comments.attachments.size < MAX_COMMENT_IMAGES,
                    colors =
                        IconButtonDefaults.iconButtonColors(contentColor = colors.onSurfaceVariant),
                ) {
                    Icon(NestodoIcons.Image, contentDescription = "Add images")
                }
                Spacer(Modifier.weight(1f))
                FilledIconButton(
                    onClick = ::post,
                    enabled = comments.canPost(draft.text.toString()),
                    shape = CircleShape,
                ) {
                    Icon(
                        NestodoIcons.Send,
                        contentDescription = "Post",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        comments.problem?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun CommentEditor(
    comment: TimelineItem.Comment,
    viewModel: TodoViewModel,
    onFocused: () -> Unit,
) {
    val draft =
        remember(comment.id) { TextFieldState(comment.body, TextRange(comment.body.length)) }
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) { requester.requestFocus() }

    fun save() {
        viewModel.saveComment(draft.text.toString())
    }

    Column {
        CommentField(
            draft,
            label = "Edit the comment",
            placeholder = null,
            modifier =
                Modifier.fillMaxWidth()
                    .focusRequester(requester)
                    .onFocusChanged { if (it.isFocused) onFocused() }
                    .onPreviewKeyEvent {
                        submitKey(it, draft, ::save, cancel = viewModel::cancelEditComment)
                    },
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            TextButton(onClick = viewModel::cancelEditComment) { Text("Cancel") }
            Button(
                onClick = ::save,
                enabled = draft.text.isNotBlank() || comment.images.isNotEmpty(),
            ) {
                Text("Save")
            }
        }
    }
}

@Composable
private fun DeleteCommentDialog(comment: TimelineItem.Comment, viewModel: TodoViewModel) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = viewModel::cancelDeleteComment,
        title = { Text("Delete this comment?") },
        text = {
            if (comment.body.isBlank()) {
                Text(imageCount(comment.images.size))
            } else {
                Text(
                    remember(comment.body, colors.primary) {
                        shownText(comment.body, colors.primary)
                    },
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                    inlineContent = LinkIcon,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = viewModel::confirmDeleteComment) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = viewModel::cancelDeleteComment) { Text("Cancel") }
        },
    )
}
