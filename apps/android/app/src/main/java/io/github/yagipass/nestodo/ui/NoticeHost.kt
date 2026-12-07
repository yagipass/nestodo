package io.github.yagipass.nestodo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal class UndoVisuals(val title: String) : SnackbarVisuals {
    override val message = "Marked as done: $title"
    override val actionLabel = "Undo"
    override val withDismissAction = false
    override val duration = SnackbarDuration.Long
}

@Composable
fun NoticeHost(state: SnackbarHostState) {
    SnackbarHost(state) { data ->
        val visuals = data.visuals
        if (visuals is UndoVisuals) UndoNotice(visuals.title, data::performAction)
        else Snackbar(data)
    }
}

@Composable
private fun UndoNotice(title: String, onUndo: () -> Unit) {
    val colors = LocalNoticeColors.current
    val rise = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        rise.animateTo(0f, tween(280, easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)))
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier =
                Modifier.height(48.dp).graphicsLayer { translationY = rise.value * 90.dp.toPx() },
            shape = RoundedCornerShape(24.dp),
            color = colors.container,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, colors.border),
            shadowElevation = 6.dp,
        ) {
            Row(
                Modifier.padding(start = 14.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(20.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        NestodoIcons.Tick,
                        contentDescription = "Marked as done",
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Text(
                    title,
                    modifier = Modifier.weight(1f, fill = false).widthIn(max = 240.dp),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(
                    onClick = onUndo,
                    modifier = Modifier.padding(start = 6.dp).height(36.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) {
                    Text("Undo", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
