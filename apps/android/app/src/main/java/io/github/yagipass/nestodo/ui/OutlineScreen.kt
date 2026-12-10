package io.github.yagipass.nestodo.ui

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.then
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.WindowCompat
import io.github.yagipass.nestodo.AuthState
import io.github.yagipass.nestodo.R
import io.github.yagipass.nestodo.TodoUiState
import io.github.yagipass.nestodo.TodoViewModel
import io.github.yagipass.nestodo.domain.Avatar
import io.github.yagipass.nestodo.domain.Caret
import io.github.yagipass.nestodo.domain.Change
import io.github.yagipass.nestodo.domain.Guide
import io.github.yagipass.nestodo.domain.Link
import io.github.yagipass.nestodo.domain.MAX_TITLE_LENGTH
import io.github.yagipass.nestodo.domain.Outline
import io.github.yagipass.nestodo.domain.OutlineRow
import io.github.yagipass.nestodo.domain.caretIn
import io.github.yagipass.nestodo.domain.destinationTree
import io.github.yagipass.nestodo.domain.encodePaste
import io.github.yagipass.nestodo.domain.findLinks
import io.github.yagipass.nestodo.domain.guides
import io.github.yagipass.nestodo.domain.singleLine
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull

internal val RowHeight = 48.dp
private val FabMargin = 16.dp
private const val REVEAL_ROWS = 2
private const val FLASH_HOLD = 300L
private const val FLASH_FADE = 900

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutlineScreen(
    state: TodoUiState,
    viewModel: TodoViewModel,
    snackbar: SnackbarHostState,
    onOpenLink: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val rows = state.rows
    val images = rememberIconImages(state.icons)
    val editing = rows.find { it.key == state.editing }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val navigationBars = WindowInsets.navigationBars
    val statusBars = WindowInsets.statusBars
    val browsing = animateFloatAsState(if (editing == null) 1f else 0f)
    val underStatus =
        remember(scrollBehavior, browsing) {
            { scrollBehavior.state.collapsedFraction * browsing.value }
        }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                modifier =
                    Modifier.layout { measurable, constraints ->
                        val inset = (statusBars.getTop(this) * (1f - underStatus())).roundToInt()
                        val bar = measurable.measure(constraints.offset(vertical = -inset))
                        layout(bar.width, bar.height + inset) { bar.place(0, inset) }
                    },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppIcon(30.dp)
                        Text(
                            stringResource(R.string.app_name),
                            fontFamily = Figtree,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 23.sp,
                            letterSpacing = (-0.01).em,
                        )
                    }
                },
                actions = {
                    if (editing == null && state.canUndo) {
                        IconButton(onClick = viewModel::undo) {
                            Icon(NestodoIcons.Undo, contentDescription = "Undo")
                        }
                    }
                    IconButton(
                        onClick = {
                            focusManager.clearFocus()
                            viewModel.openJump()
                        },
                        enabled = state.loaded,
                        colors =
                            IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        modifier = Modifier.focusProperties { canFocus = false },
                    ) {
                        Icon(NestodoIcons.Filter, contentDescription = "Jump to a todo")
                    }
                    IconToggleButton(
                        checked = state.showCompleted,
                        onCheckedChange = { viewModel.toggleShowCompleted() },
                        colors =
                            IconButtonDefaults.iconToggleButtonColors(
                                checkedContentColor = MaterialTheme.colorScheme.primary
                            ),
                        modifier = Modifier.focusProperties { canFocus = false },
                    ) {
                        Icon(NestodoIcons.Completed, contentDescription = "Show completed")
                    }
                    AccountMenu(
                        avatar = state.avatar,
                        canSignOut = (state.email ?: state.profile?.email) != null,
                        enabled = state.auth == AuthState.SignedIn,
                        onStats = viewModel::openStats,
                        onSettings = viewModel::openSettings,
                        onSignOut = viewModel::startSignOut,
                    )
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                    ),
                windowInsets = TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Horizontal),
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            if (editing != null) {
                EditToolbar(
                    editing,
                    state.canUndo,
                    viewModel,
                    onIcon = {
                        viewModel.openIconPicker(editing.key)
                        focusManager.clearFocus()
                    },
                    onComments = {
                        focusManager.clearFocus()
                        viewModel.openComments(editing.key)
                    },
                ) {
                    focusManager.clearFocus()
                }
            }
        },
        floatingActionButton = {
            if (editing == null && state.loaded) {
                FloatingActionButton(
                    onClick = viewModel::add,
                    modifier =
                        Modifier.size(60.dp).graphicsLayer {
                            val below =
                                size.height + FabMargin.toPx() + navigationBars.getBottom(this)
                            val hidden = scrollBehavior.state.collapsedFraction
                            translationY = hidden * below
                            alpha = 1f - hidden
                        },
                    shape = RoundedCornerShape(15.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(
                        NestodoIcons.Add,
                        contentDescription = "Add todo",
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        },
        snackbarHost = { NoticeHost(snackbar) },
    ) { padding ->
        val direction = LocalLayoutDirection.current
        val bottom = padding.calculateBottomPadding()
        val underNavigation = if (editing == null) bottom else 0.dp
        val sheet = MaterialTheme.colorScheme.surfaceContainerLowest
        Box(
            Modifier.padding(
                    start = padding.calculateStartPadding(direction) + 8.dp,
                    top = padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(direction) + 8.dp,
                )
                .fillMaxSize()
                .graphicsLayer {
                    val radius = 24.dp * (1f - underStatus())
                    shape = RoundedCornerShape(topStart = radius, topEnd = radius)
                    clip = true
                }
                .background(sheet)
                .drawWithContent {
                    drawContent()
                    val under = underStatus()
                    val fade = statusBars.getTop(this) * 1.5f * under
                    if (fade > 0f) {
                        drawRect(
                            Brush.verticalGradient(
                                0f to sheet.copy(alpha = 0.7f * under),
                                1f to sheet.copy(alpha = 0f),
                                endY = fade,
                            ),
                            size = Size(size.width, fade),
                        )
                    }
                }
                .padding(bottom = bottom - underNavigation)
        ) {
            if (state.loaded || state.restored) {
                OutlineList(
                    rows,
                    state,
                    images,
                    viewModel,
                    onOpenLink,
                    underNavigation,
                    underStatus,
                )
                if (!state.loaded) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                }
            } else {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }

    state.moving?.let { MovePicker(state, it.key, viewModel) }
    state.jumping?.let { JumpScreen(state, it, viewModel) }
    state.deleting?.let { DeleteDialog(state, it.key, viewModel) }
    state.completing?.let {
        CompleteDialog(state.outline, it.key, viewModel::confirmComplete, viewModel::cancelComplete)
    }
    if (state.signingOut) SignOutDialog(viewModel::signOut, viewModel::cancelSignOut)
    state.comments?.let { CommentSheet(state, it, images, viewModel, onOpenLink) }
    state.choosingIcon?.let { IconPicker(state, it, images, viewModel) }
}

@Composable
private fun DeleteDialog(state: TodoUiState, deleting: Long, viewModel: TodoViewModel) {
    val colors = MaterialTheme.colorScheme
    val name = state.outline[deleting]?.title?.ifEmpty { null } ?: "empty item"
    val under = state.outline.subtree(deleting).size - 1

    AlertDialog(
        onDismissRequest = viewModel::cancelDelete,
        title = {
            Text(
                if (under == 0) "Delete this todo?"
                else
                    "Delete this todo and the $under ${if (under == 1) "item" else "items"} under it?"
            )
        },
        text = {
            Text(
                remember(name, colors.primary) { shownText(name, colors.primary) },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                inlineContent = LinkIcon,
            )
        },
        confirmButton = {
            TextButton(onClick = viewModel::confirmDelete) {
                Text(if (under == 0) "Delete" else "Delete all")
            }
        },
        dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text("Cancel") } },
    )
}

@Composable
internal fun CompleteDialog(
    outline: Outline,
    completing: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val name = outline[completing]?.title?.ifEmpty { null } ?: "empty item"
    val open = outline.openUnder(completing)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mark this todo as done?") },
        text = {
            Column {
                Text(
                    remember(name, colors.primary) { shownText(name, colors.primary) },
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    inlineContent = LinkIcon,
                )
                Text(
                    if (open == 1) "1 item under it isn't done yet. It'll be marked as done too."
                    else "$open items under it aren't done yet. They'll be marked as done too."
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Mark all as done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SignOutDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sign out of Nestodo?") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MovePicker(state: TodoUiState, moving: Long, viewModel: TodoViewModel) {
    val colors = MaterialTheme.colorScheme
    val query = remember { TextFieldState() }
    var folds by remember { mutableStateOf(emptyMap<Long, Boolean>()) }
    val match = query.text.toString().trim()
    val tree =
        remember(state.outline, state.viewport, moving, match, folds) {
            folds.entries
                .fold(state.outline) { outline, (key, collapsed) ->
                    outline.apply(Change.Collapse(key, collapsed))
                }
                .destinationTree(state.viewport, moving, match)
        }
    val name = state.outline[moving]?.title?.ifEmpty { null } ?: "empty item"

    FullScreenDialog(onDismissRequest = viewModel::cancelMove) {
        SearchBar(onBack = viewModel::cancelMove) {
            SearchField(query = query, label = "Move \"$name\" to", modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = colors.outlineVariant)
        DestinationTree(
            tree,
            match,
            onToggle = { key ->
                tree
                    .firstOrNull { it.row.key == key }
                    ?.let { folds = folds + (key to !it.row.collapsed) }
            },
            onPick = viewModel::moveTo,
        ) {
            if (tree.isEmpty()) item { NoMatches() }
        }
    }
}

@Composable
internal fun FullScreenDialog(
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties =
            DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        val light = !isSystemInDarkTheme()
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                content = content,
            )
        }
    }
}

@Composable
internal fun SearchBar(onBack: () -> Unit, field: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(NestodoIcons.Back, contentDescription = "Back") }
        field()
    }
}

@Composable
internal fun SearchField(
    query: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    BasicTextField(
        state = query,
        modifier = modifier.semantics { contentDescription = label },
        textStyle = typography.bodyLarge.copy(color = colors.onSurface),
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onKeyboardAction,
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.primary),
        decorator = { inner ->
            Row(
                Modifier.heightIn(min = 48.dp)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                    .background(colors.surfaceContainerLowest, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    NestodoIcons.Filter,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.text.isEmpty()) {
                        Text(
                            "$label…",
                            style = typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            }
        },
    )
}

@Composable
internal fun DestinationRow(title: String, path: List<String>, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Text(
            remember(title, colors.primary) { shownText(title, colors.primary) },
            style = typography.bodyLarge,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            inlineContent = LinkIcon,
        )
        if (path.isNotEmpty()) {
            Text(
                path.joinToString(" › "),
                style = typography.bodySmall.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun NoMatches() {
    Text(
        "No matches.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

@Composable
private fun AccountMenu(
    avatar: Avatar?,
    canSignOut: Boolean,
    enabled: Boolean,
    onStats: () -> Unit,
    onSettings: () -> Unit,
    onSignOut: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            AccountPicture(avatar, size = 28.dp, iconSize = 24.dp, contentDescription = "Account")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            DropdownMenuItem(
                text = { Text("Stats") },
                onClick = {
                    expanded = false
                    onStats()
                },
            )
            DropdownMenuItem(
                text = { Text("Settings") },
                onClick = {
                    expanded = false
                    onSettings()
                },
            )
            if (canSignOut) {
                DropdownMenuItem(
                    text = { Text("Sign out") },
                    onClick = {
                        expanded = false
                        onSignOut()
                    },
                )
            }
        }
    }
}

@Composable
private fun OutlineList(
    rows: List<OutlineRow>,
    state: TodoUiState,
    images: IconImages,
    viewModel: TodoViewModel,
    onOpenLink: (String) -> Unit,
    underNavigation: Dp,
    underStatus: () -> Float,
) {
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val statusBars = WindowInsets.statusBars
    val viewport by remember { derivedStateOf { listState.layoutInfo.viewportSize.height } }
    val underSheet =
        if (state.comments == null) 0.dp
        else with(density) { viewport.toDp() } - RowHeight * (REVEAL_ROWS + 1)
    val bottom = maxOf(120.dp + underNavigation, underSheet)
    val padding =
        remember(density, statusBars, bottom, underStatus) {
            ListPadding(bottom = bottom) {
                10.dp + with(density) { statusBars.getTop(this).toDp() } * underStatus()
            }
        }
    val entrance = remember { Animatable(0f) }
    val rowHeight = with(LocalDensity.current) { RowHeight.toPx() }
    val lines = remember(rows) { guides(rows) }
    val guideOf = remember(rows) { rows.indices.associate { rows[it].key to lines[it] } }

    LaunchedEffect(Unit) { entrance.animateTo(1f, tween(180, easing = LinearOutSlowInEasing)) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) focusManager.clearFocus()
        }
    }
    val flash = remember { Animatable(0f) }
    var flashed by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.reveal) {
        val reveal = state.reveal ?: return@LaunchedEffect
        val index = rows.indexOfFirst { it.key == reveal.key }
        if (index >= 0) {
            listState.scrollToItem(index)
            listState.scrollBy(-REVEAL_ROWS * rowHeight)
            flashed = reveal.key
            flash.snapTo(1f)
            delay(FLASH_HOLD)
            flash.animateTo(0f, tween(FLASH_FADE))
            flashed = null
        }
        viewModel.revealShown(reveal)
    }
    LaunchedEffect(state.caret) {
        val caret = state.caret ?: return@LaunchedEffect
        val index = rows.indexOfFirst { it.key == caret.key }
        val visible = listState.layoutInfo.visibleItemsInfo
        if (index < 0 || visible.any { it.index == index }) return@LaunchedEffect
        val below = index > (visible.lastOrNull()?.index ?: -1)
        listState.scrollToItem(index)
        if (below) {
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            val target = listState.layoutInfo.viewportSize.height - 2 * rowHeight
            if (item != null && item.offset < target) listState.scrollBy(item.offset - target)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = padding,
        modifier =
            Modifier.fillMaxSize().graphicsLayer {
                translationX = (1f - entrance.value) * 24.dp.toPx()
                alpha = 0.4f + 0.6f * entrance.value
            },
    ) {
        if (state.outline.nodes.isEmpty()) {
            item {
                Text(
                    "No todos yet.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
                )
            }
        }
        items(rows, key = { it.key }, contentType = { "row" }) { row ->
            OutlineItem(
                row = row,
                guide = guideOf.getValue(row.key),
                revision = state.revision,
                caret = state.caret?.takeIf { it.key == row.key },
                readOnly = !state.loaded,
                images = images,
                viewModel = viewModel,
                onOpenLink = onOpenLink,
                flash = if (row.key == flashed) flash::value else null,
            )
        }
    }
}

private class ListPadding(private val bottom: Dp, private val top: () -> Dp) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) =
        if (layoutDirection == LayoutDirection.Ltr) 2.dp else 12.dp

    override fun calculateTopPadding() = top()

    override fun calculateRightPadding(layoutDirection: LayoutDirection) =
        if (layoutDirection == LayoutDirection.Ltr) 12.dp else 2.dp

    override fun calculateBottomPadding() = bottom
}

internal data class Typed(val text: String, val selection: TextRange, val composition: TextRange?)

internal class Field(
    text: String,
    private val revision: () -> Long,
    singleLine: Boolean,
    maxLength: Int,
) {
    val state = TextFieldState(text, TextRange(text.length))
    private var typedIn = revision()
    private var sent = typed()

    val input: InputTransformation =
        state.typing(singleLine, maxLength).then(InputTransformation { typedIn = revision() })

    fun follow(text: String) {
        if (typedIn == revision() || state.text.contentEquals(text)) return
        state.setTextAndPlaceCursorAtEnd(text)
        sent = typed()
    }

    fun place(position: Int) {
        val at = caretIn(state.text.toString(), position)
        state.edit { selection = TextRange(at) }
        typedIn = revision()
        sent = sent.copy(selection = state.selection)
    }

    fun take(): Typed? {
        val now = typed()
        if (now == sent) return null
        sent = now
        return now
    }

    fun typed() = Typed(state.text.toString(), state.selection, state.composition)
}

internal fun TextFieldState.typing(singleLine: Boolean, maxLength: Int): InputTransformation {
    val field = this
    return InputTransformation {
        clean(composing = field.composition != null, singleLine, maxLength)
    }
}

private fun TextFieldBuffer.clean(composing: Boolean, oneLine: Boolean, maxLength: Int) {
    if (!composing) {
        val before = originalText.toString()
        encodePaste(before, originalSelection.min, originalSelection.max, toString())?.let {
            replace(0, length, it.text)
            selection = TextRange(it.caret)
        }
    }
    if (oneLine) {
        val text = toString()
        val line = singleLine(text)
        if (line != text) {
            fun at(index: Int) = singleLine(text.take(index)).length
            val start = at(selection.start)
            val end = at(selection.end)
            replace(0, length, line)
            selection = TextRange(start, end)
        }
    }
    if (length > maxLength) revertAllChanges()
}

internal fun keepInView(cursor: Float, value: Int, viewport: Int, max: Int, slack: Float): Int {
    val low = ceil(cursor + slack - viewport).toInt()
    val high = floor(cursor - slack).toInt()
    return value.coerceIn(low, maxOf(low, high)).coerceIn(0, max.coerceAtLeast(0))
}

private class EdgeScroll {
    val scroll = ScrollState(0)
    private var layout by mutableStateOf<(() -> TextLayoutResult?)?>(null)
    val onTextLayout: Density.(() -> TextLayoutResult?) -> Unit = { layout = it }

    suspend fun follow(state: TextFieldState, active: () -> Boolean) {
        snapshotFlow { target(state, active()) }
            .filterNotNull()
            .collect { (_, to) -> scroll.scrollTo(to) }
    }

    private fun target(state: TextFieldState, active: Boolean): Pair<TextRange, Int>? {
        val result = layout?.invoke() ?: return null
        val selection = state.selection
        val viewport = scroll.viewportSize
        if (!active || !selection.collapsed || viewport <= 0) return null
        val at = selection.start.coerceIn(0, result.layoutInput.text.length)
        val slack = minOf((result.getLineBottom(0) - result.getLineTop(0)) / 2, viewport / 4f)
        val value = Snapshot.withoutReadObservation { scroll.value }
        val cursor = result.getCursorRect(at).left
        return selection to keepInView(cursor, value, viewport, scroll.maxValue, slack)
    }
}

@Composable
private fun OutlineItem(
    row: OutlineRow,
    guide: Guide,
    revision: Long,
    caret: Caret?,
    readOnly: Boolean,
    images: IconImages,
    viewModel: TodoViewModel,
    onOpenLink: (String) -> Unit,
    flash: (() -> Float)?,
) {
    val key = row.key
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val latestRevision by rememberUpdatedState(revision)
    val latestTitle by rememberUpdatedState(row.title)
    val title = remember {
        Field(row.title, { latestRevision }, singleLine = true, maxLength = MAX_TITLE_LENGTH)
    }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val titleScroll = remember { EdgeScroll() }

    fun sendTitle(select: Boolean = true) {
        val typed = title.take() ?: return
        viewModel.setTitle(key, typed.text, typed.composition != null)
        if (select) viewModel.select(key, typed.selection.min)
    }

    val interceptor =
        remember(viewModel, key) {
            DeleteAtStart {
                sendTitle()
                viewModel.deleteBackward(key)
            }
        }
    val shown = remember(row.title, colors.primary) { shownTitle(row.title, colors.primary) }
    val latestShown by rememberUpdatedState(shown)
    val chips = remember { Chips() }

    fun openComments() {
        focusManager.clearFocus()
        viewModel.openComments(key)
    }

    fun openIconPicker() {
        viewModel.openIconPicker(key)
        focusManager.clearFocus()
    }

    LaunchedEffect(revision, row.title) { title.follow(row.title) }
    LaunchedEffect(title) { snapshotFlow { title.typed() }.collect { if (focused) sendTitle() } }
    LaunchedEffect(titleScroll) { titleScroll.follow(title.state) { focused } }
    LaunchedEffect(caret) {
        if (caret == null) return@LaunchedEffect
        title.follow(latestTitle)
        title.place(caret.position)
        requester.requestFocus()
        viewModel.caretShown(caret)
    }
    DisposableEffect(key) {
        onDispose {
            if (focused) {
                sendTitle(select = false)
                viewModel.blur(key)
            }
        }
    }

    val textColor = if (row.completed || row.dimmed) colors.onSurfaceVariant else colors.onSurface
    val style =
        MaterialTheme.typography.bodyLarge.copy(
            fontWeight = if (row.hasChildren) FontWeight.SemiBold else null,
            textDecoration = if (row.completed) TextDecoration.LineThrough else null,
        )

    val guideColor = LocalGuideColor.current
    val flashColor = LocalLogColors.current.soft
    val drawsIcon = images.draws(row.icon)
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = RowHeight)
            .drawBehind {
                val shown = flash?.invoke() ?: 0f
                if (shown > 0f) {
                    drawRoundRect(
                        flashColor.copy(alpha = shown),
                        cornerRadius = CornerRadius(12.dp.toPx()),
                    )
                }
            }
            .background(
                if (focused) colors.secondaryContainer else Color.Transparent,
                RoundedCornerShape(12.dp),
            )
            .drawBehind { drawGuide(guide, row.depth, guideColor, icon = drawsIcon) }
    ) {
        Spacer(Modifier.width(24.dp * row.depth))
        Bullet(
            row,
            enabled = !readOnly,
            images = images,
            ring = if (focused) colors.secondaryContainer else colors.surfaceContainerLowest,
        ) {
            viewModel.toggleCollapsed(key)
        }
        Box(Modifier.weight(1f).height(RowHeight)) {
            InterceptPlatformTextInput(interceptor) {
                BasicTextField(
                    state = title.state,
                    modifier =
                        Modifier.fillMaxSize()
                            .focusRequester(requester)
                            .onFocusChanged {
                                if (it.isFocused == focused) return@onFocusChanged
                                if (it.isFocused) {
                                    focused = true
                                    viewModel.select(key, title.state.selection.min)
                                } else {
                                    sendTitle(select = false)
                                    focused = false
                                    viewModel.blur(key)
                                }
                            }
                            .onPreviewKeyEvent {
                                sendTitle()
                                outlineKey(
                                    it,
                                    title.state,
                                    key,
                                    viewModel,
                                    ::openComments,
                                    ::openIconPicker,
                                )
                            }
                            .semantics { contentDescription = "Level ${row.depth + 1}" },
                    enabled = !readOnly,
                    inputTransformation = title.input,
                    textStyle = style.copy(color = if (focused) textColor else Color.Transparent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    onKeyboardAction = {
                        sendTitle()
                        viewModel.enter(key, title.state.selection.min)
                    },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    onTextLayout = titleScroll.onTextLayout,
                    cursorBrush = SolidColor(colors.primary),
                    scrollState = titleScroll.scroll,
                    decorator = { inner ->
                        Box(
                            Modifier.fillMaxSize().padding(horizontal = 4.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            inner()
                            if (!focused) {
                                val chipColor = colors.secondaryContainer
                                Text(
                                    shown.text,
                                    style = style,
                                    color = textColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    inlineContent = LinkIcon,
                                    onTextLayout = { chips.layout = it },
                                    modifier =
                                        Modifier.clearAndSetSemantics {}
                                            .onGloballyPositioned { chips.text = it }
                                            .drawBehind {
                                                chips.bounds(shown.links).forEach { (box, _) ->
                                                    drawRoundRect(
                                                        chipColor,
                                                        box.topLeft,
                                                        box.size,
                                                        CornerRadius(8.dp.toPx()),
                                                    )
                                                }
                                            },
                                )
                            }
                        }
                    },
                )
            }
            if (!focused) {
                Box(
                    Modifier.matchParentSize()
                        .onGloballyPositioned { chips.touch = it }
                        .pointerInput(onOpenLink, readOnly) {
                            detectTapGestures { tap ->
                                chips.linkAt(tap, latestShown.links)?.let {
                                    return@detectTapGestures onOpenLink(it)
                                }
                                if (readOnly) return@detectTapGestures
                                title.follow(latestTitle)
                                title.place(title.state.text.length)
                                requester.requestFocus()
                            }
                        }
                )
            }
        }
        if (row.comments > 0) CommentChip(row, enabled = !readOnly, onClick = ::openComments)
    }
}

internal fun DrawScope.drawGuide(guide: Guide, depth: Int, color: Color, icon: Boolean = false) {
    val stroke = 2.dp.toPx()
    val middle = RowHeight.toPx() / 2
    guide.through.forEachIndexed { level, through ->
        val x = (level * 24 + 22).dp.toPx()
        if (through) drawLine(color, Offset(x, 0f), Offset(x, size.height), stroke)
        if (level == depth - 1) {
            val radius = 9.dp.toPx()
            val branch =
                Path().apply {
                    moveTo(x, 0f)
                    lineTo(x, middle - radius)
                    arcTo(Rect(x, middle - 2 * radius, x + 2 * radius, middle), 180f, -90f, false)
                    lineTo((level * 24 + if (icon) 35 else 38).dp.toPx(), middle)
                }
            drawPath(branch, color, style = Stroke(stroke))
        }
    }
    if (guide.stem) {
        val x = (depth * 24 + 22).dp.toPx()
        val top = middle + (if (icon) 13 else 4).dp.toPx()
        drawLine(color, Offset(x, top), Offset(x, size.height), stroke)
    }
}

@Composable
internal fun Bullet(
    row: OutlineRow,
    enabled: Boolean,
    images: IconImages? = null,
    ring: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val onAccent = colors.onPrimary
    val frame = colors.secondaryContainer
    val tick = rememberVectorPainter(NestodoIcons.Tick)
    val name = row.title.ifEmpty { "empty item" }
    val shownImages = images?.takeIf { it.draws(row.icon) }
    val toggle =
        if (row.hasChildren) {
            Modifier.focusProperties { canFocus = false }
                .clickable(
                    interactionSource = null,
                    indication = ripple(bounded = false, radius = 20.dp),
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onToggle,
                )
                .semantics {
                    contentDescription = "${if (row.collapsed) "Expand" else "Collapse"} $name"
                }
        } else {
            Modifier
        }
    Box(
        Modifier.width(44.dp).height(RowHeight).then(toggle),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(26.dp)) {
            if (row.collapsed && row.hasChildren) {
                drawRoundRect(frame, cornerRadius = CornerRadius(8.dp.toPx()))
            }
            if (shownImages != null) return@Canvas
            if (row.completed) {
                val box = 18.dp.toPx()
                val mark = 12.dp.toPx()
                drawRoundRect(
                    accent,
                    topLeft = Offset((size.width - box) / 2, (size.height - box) / 2),
                    size = Size(box, box),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                translate((size.width - mark) / 2, (size.height - mark) / 2) {
                    with(tick) { draw(Size(mark, mark), colorFilter = ColorFilter.tint(onAccent)) }
                }
            } else {
                drawCircle(accent, radius = 4.dp.toPx())
            }
        }
        if (shownImages != null) {
            TodoIcon(row.icon, muted = row.completed, images = shownImages)
            if (row.completed) {
                Canvas(Modifier.size(26.dp)) {
                    val badge = 13.dp.toPx()
                    val edge = 2.dp.toPx()
                    val mark = 9.dp.toPx()
                    val corner =
                        Offset(size.width + 1.dp.toPx() - badge, size.height + 1.dp.toPx() - badge)
                    drawRoundRect(
                        ring,
                        topLeft = corner - Offset(edge, edge),
                        size = Size(badge + 2 * edge, badge + 2 * edge),
                        cornerRadius = CornerRadius(6.dp.toPx()),
                    )
                    drawRoundRect(
                        accent,
                        topLeft = corner,
                        size = Size(badge, badge),
                        cornerRadius = CornerRadius(4.dp.toPx()),
                    )
                    translate(corner.x + (badge - mark) / 2, corner.y + (badge - mark) / 2) {
                        with(tick) {
                            draw(Size(mark, mark), colorFilter = ColorFilter.tint(onAccent))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentChip(row: OutlineRow, enabled: Boolean, onClick: () -> Unit) {
    val name = row.title.ifEmpty { "empty item" }
    val count = row.comments
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.height(RowHeight)
            .widthIn(min = 48.dp)
            .focusProperties { canFocus = false }
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = 22.dp),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription =
                    if (count == 1) "1 comment on $name" else "$count comments on $name"
            }
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            NestodoIcons.Comment,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            "$count",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun EditToolbar(
    row: OutlineRow,
    canUndo: Boolean,
    viewModel: TodoViewModel,
    onIcon: () -> Unit,
    onComments: () -> Unit,
    onHideKeyboard: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var more by remember { mutableStateOf(false) }
    Surface(color = colors.surfaceContainerLowest) {
        Column(Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
            HorizontalDivider(color = colors.outlineVariant)
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolButton(NestodoIcons.Outdent, "Outdent", onClick = viewModel::outdent)
                ToolButton(NestodoIcons.Indent, "Indent", onClick = viewModel::indent)
                ToolButton(NestodoIcons.MoveUp, "Move up", onClick = viewModel::moveUp)
                ToolButton(NestodoIcons.MoveDown, "Move down", onClick = viewModel::moveDown)
                ToolSeparator()
                ToolButton(
                    NestodoIcons.Completed,
                    if (row.completed) "Mark as not done" else "Complete",
                    onClick = viewModel::toggleCompleted,
                )
                ToolButton(NestodoIcons.Undo, "Undo", enabled = canUndo, onClick = viewModel::undo)
                ToolSeparator()
                ToolButton(NestodoIcons.Comment, "Comments", onClick = onComments)
                ToolButton(
                    NestodoIcons.More,
                    "More actions",
                    onClick = { more = true },
                ) {
                    DropdownMenu(
                        expanded = more,
                        onDismissRequest = { more = false },
                        properties = PopupProperties(focusable = false),
                        shape = RoundedCornerShape(14.dp),
                        containerColor = colors.surfaceContainerLowest,
                    ) {
                        listOf(
                                Triple(NestodoIcons.MoveTo, "Move to", viewModel::startMove),
                                Triple(NestodoIcons.Smiley, "Icon", onIcon),
                                Triple(NestodoIcons.Delete, "Delete", viewModel::startDelete),
                            )
                            .forEach { (icon, label, action) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    leadingIcon = { Icon(icon, contentDescription = null) },
                                    onClick = {
                                        more = false
                                        action()
                                    },
                                )
                            }
                    }
                }
                ToolButton(NestodoIcons.HideKeyboard, "Hide keyboard", onClick = onHideKeyboard)
            }
        }
    }
}

@Composable
private fun RowScope.ToolButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    menu: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier.weight(1f)
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .focusProperties { canFocus = false }
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
            modifier = Modifier.size(22.dp),
        )
        menu()
    }
}

@Composable
private fun ToolSeparator() {
    Box(Modifier.width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

private fun isUndo(event: KeyEvent): Boolean =
    event.key == Key.Z && event.isCtrlPressed && !event.isShiftPressed && !event.isAltPressed

private fun isIconKey(event: KeyEvent): Boolean =
    event.key == Key.E && event.isCtrlPressed && event.isShiftPressed && !event.isAltPressed

private fun outlineKey(
    event: KeyEvent,
    value: TextFieldState,
    key: Long,
    viewModel: TodoViewModel,
    openComments: () -> Unit,
    openIconPicker: () -> Unit,
): Boolean {
    val down = event.type == KeyEventType.KeyDown
    val vertical = event.key == Key.DirectionUp || event.key == Key.DirectionDown
    return when {
        isUndo(event) -> {
            if (down && value.composition == null) viewModel.undo()
            true
        }
        isIconKey(event) -> {
            if (down && value.composition == null) openIconPicker()
            true
        }
        event.key == Key.Enter || event.key == Key.NumPadEnter -> {
            if (value.composition != null) return false
            if (down) {
                when {
                    event.isCtrlPressed -> viewModel.toggleCompleted()
                    event.isShiftPressed -> openComments()
                    else -> viewModel.enter(key, value.selection.min)
                }
            }
            true
        }
        event.key == Key.Tab -> {
            if (down) {
                if (event.isShiftPressed) viewModel.outdent() else viewModel.indent()
            }
            true
        }
        vertical && event.isAltPressed && event.isShiftPressed -> {
            if (down) {
                if (event.key == Key.DirectionUp) viewModel.moveUp() else viewModel.moveDown()
            }
            true
        }
        event.key == Key.Backspace &&
            down &&
            value.composition == null &&
            value.selection == TextRange.Zero -> viewModel.deleteBackward(key)
        else -> false
    }
}

internal class ShownTitle(val text: AnnotatedString, val links: List<Link>)

internal fun shownText(text: String, accent: Color): AnnotatedString = shownTitle(text, accent).text

internal fun shownTitle(title: String, accent: Color): ShownTitle {
    val links = mutableListOf<Link>()
    val text = buildAnnotatedString {
        var at = 0
        for (link in findLinks(title)) {
            append(title.substring(at, link.start))
            val from = length
            withStyle(SpanStyle(color = accent)) {
                append("\u2009${link.label}\u200A")
                appendInlineContent(LINK_ICON, "↗")
                append("\u2009")
            }
            links += Link(from, length, link.url)
            at = link.end
        }
        append(title.substring(at))
    }
    return ShownTitle(text, links)
}

private const val LINK_ICON = "link"

internal val LinkIcon =
    mapOf(
        LINK_ICON to
            InlineTextContent(Placeholder(0.8.em, 0.8.em, PlaceholderVerticalAlign.TextCenter)) {
                Icon(
                    NestodoIcons.Link,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxSize(),
                )
            }
    )

private class Chips {
    var layout by mutableStateOf<TextLayoutResult?>(null)
    var text: LayoutCoordinates? = null
    var touch: LayoutCoordinates? = null

    fun bounds(links: List<Link>): List<Pair<Rect, String>> {
        val layout = layout?.takeIf { links.isNotEmpty() } ?: return emptyList()
        val visible = layout.getLineEnd(0, visibleEnd = true)
        return links
            .filter { it.start < visible }
            .map { layout.getPathForRange(it.start, minOf(it.end, visible)).getBounds() to it.url }
    }

    fun linkAt(tap: Offset, links: List<Link>): String? {
        val text = text?.takeIf { it.isAttached } ?: return null
        val touch = touch?.takeIf { it.isAttached } ?: return null
        val x = text.localPositionOf(touch, tap).x
        return bounds(links).firstOrNull { (box, _) -> x in box.left..box.right }?.second
    }
}

private class DeleteAtStart(private val onDelete: () -> Boolean) : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession,
    ): Nothing =
        nextHandler.startInputMethod(
            object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                    StartOfTextConnection(request.createInputConnection(outAttributes), onDelete)
            }
        )
}

private class StartOfTextConnection(target: InputConnection, private val onDelete: () -> Boolean) :
    InputConnectionWrapper(target, false) {
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        deletesBeforeStart(beforeLength, afterLength) ||
            super.deleteSurroundingText(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        deletesBeforeStart(beforeLength, afterLength) ||
            super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)

    private fun deletesBeforeStart(beforeLength: Int, afterLength: Int): Boolean =
        beforeLength > 0 &&
            afterLength == 0 &&
            getTextBeforeCursor(1, 0).isNullOrEmpty() &&
            getSelectedText(0).isNullOrEmpty() &&
            onDelete()
}
