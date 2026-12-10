package io.github.yagipass.nestodo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yagipass.nestodo.JumpState
import io.github.yagipass.nestodo.TodoUiState
import io.github.yagipass.nestodo.TodoViewModel
import io.github.yagipass.nestodo.domain.JumpLine
import io.github.yagipass.nestodo.domain.Outline
import io.github.yagipass.nestodo.domain.Stamp
import io.github.yagipass.nestodo.domain.recentLines
import io.github.yagipass.nestodo.domain.searchLines
import io.github.yagipass.nestodo.domain.tokensOf
import java.time.Instant
import java.time.ZoneId

@Composable
internal fun JumpScreen(state: TodoUiState, jump: JumpState, viewModel: TodoViewModel) {
    val query = remember { TextFieldState() }
    val requester = remember { FocusRequester() }
    val now = remember { Instant.now() }
    val zone = remember { ZoneId.systemDefault() }
    val text = query.text.toString()
    val searching = text.isNotBlank()
    val lines =
        remember(state.outline, jump, text) {
            if (searching) {
                state.outline.searchLines(text, jump.recent.orEmpty(), jump.found, now, zone)
            } else {
                state.outline.recentLines(jump.recent, jump.recentFailed, jump.onlyOpen, now, zone)
            }
        }
    val tokens = remember(text) { tokensOf(text) }
    val first = lines.firstNotNullOfOrNull { (it as? JumpLine.Pick)?.key }

    LaunchedEffect(query) {
        snapshotFlow { query.text.toString() }.collect(viewModel::searchComments)
    }

    FullScreenDialog(onDismissRequest = viewModel::closeJump) {
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(requester) {
            requester.requestFocus()
            keyboard?.show()
        }
        SearchBar(onBack = viewModel::closeJump) {
            SearchField(
                query = query,
                label = "Jump to a todo",
                modifier = Modifier.weight(1f).focusRequester(requester),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                onKeyboardAction = { first?.let(viewModel::jumpTo) },
            )
        }
        if (!searching) RecentHeader(jump.onlyOpen, viewModel::showOnlyOpen)
        if (!searching && jump.recent == null && !jump.recentFailed) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
            items(lines, key = ::keyOf) { line ->
                when (line) {
                    is JumpLine.Heading -> SectionLabel(line.text)
                    is JumpLine.Muted -> MutedLine(line.text)
                    is JumpLine.Pick ->
                        JumpRow(state.outline, line, if (searching) tokens else emptyList()) {
                            viewModel.jumpTo(line.key)
                        }
                }
            }
        }
    }
}

private fun keyOf(line: JumpLine): String =
    when (line) {
        is JumpLine.Heading -> "heading:${line.text}"
        is JumpLine.Muted -> "muted:${line.text}"
        is JumpLine.Pick -> "${if (line.excerpt == null) "todo" else "comment"}:${line.key}"
    }

@Composable
private fun RecentHeader(onlyOpen: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Recent",
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Row(
            Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterToggle("All", selected = !onlyOpen) { onChange(false) }
            FilterToggle("Open", selected = onlyOpen) { onChange(true) }
        }
    }
}

@Composable
private fun FilterToggle(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.height(32.dp)
            .clip(shape)
            .background(if (selected) colors.secondaryContainer else Color.Transparent, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun MutedLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

@Composable
private fun JumpRow(
    outline: Outline,
    pick: JumpLine.Pick,
    tokens: List<String>,
    onClick: () -> Unit,
) {
    val node = outline[pick.key] ?: return
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val mark = colors.primary.copy(alpha = 0.2f)
    val title = node.title.ifEmpty { "Untitled" }
    val path =
        remember(outline, pick.key) {
            outline.ancestors(pick.key).joinToString(" › ") {
                outline[it]?.title?.ifEmpty { "Untitled" }.orEmpty()
            }
        }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Marker(node.completed)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                remember(title, tokens, colors.primary, mark) {
                    marked(shownText(title, colors.primary), tokens, mark)
                },
                style = typography.bodyLarge,
                color = if (node.completed) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                inlineContent = LinkIcon,
            )
            if (path.isNotEmpty()) {
                Text(
                    remember(path, tokens, mark) { marked(AnnotatedString(path), tokens, mark) },
                    style = typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            pick.excerpt?.let { excerpt ->
                Text(
                    remember(excerpt, mark) {
                        highlighted(AnnotatedString(excerpt.text), excerpt.marks, mark)
                    },
                    style = typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        pick.stamp?.let { StampColumn(it) }
    }
}

@Composable
private fun Marker(completed: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(width = 14.dp, height = 24.dp), contentAlignment = Alignment.Center) {
        if (completed) {
            Box(
                Modifier.size(14.dp).background(colors.primary, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    NestodoIcons.Tick,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(10.dp),
                )
            }
        } else {
            Box(Modifier.size(8.dp).background(colors.primary, CircleShape))
        }
    }
}

@Composable
private fun StampColumn(stamp: Stamp) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp)
    Column(Modifier.padding(top = 3.dp), horizontalAlignment = Alignment.End) {
        Text(stamp.time, style = style, color = tint, maxLines = 1, softWrap = false)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (stamp.claude) {
                Icon(
                    NestodoIcons.Bot,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(stamp.verb, style = style, color = tint, maxLines = 1, softWrap = false)
        }
    }
}
