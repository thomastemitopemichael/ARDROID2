package com.example.ardroid.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max

data class StripAction(val icon: ImageVector, val label: String, val selected: Boolean = false, val onClick: () -> Unit)

/**
 * In landscape on phones whose camera hole is on the left or right edge, puts [actions] in the strip beside the
 * hole (one group above it, one below) instead of leaving a blank margin. [content] receives the insets the
 * strip has already taken care of (null when there is no strip, as on every other screen).
 */
@Composable
fun CutoutFrame(actions: List<StripAction>, content: @Composable (used: WindowInsets?) -> Unit) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    val leftPx = cutout.getLeft(density, direction)
    val rightPx = cutout.getRight(density, direction)
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val onLeft = landscape && leftPx > 0 && leftPx >= rightPx
    val onRight = landscape && !onLeft && rightPx > 0
    val used = when {
        onLeft -> cutout.only(WindowInsetsSides.Left)
        onRight -> cutout.only(WindowInsetsSides.Right)
        else -> null
    }
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        if (onLeft) CutoutStrip(actions, leftPx, onLeft = true)
        Box(Modifier.weight(1f).fillMaxHeight().then(if (used != null) Modifier.consumeWindowInsets(used) else Modifier)) {
            content(used)
        }
        if (onRight) CutoutStrip(actions, rightPx, onLeft = false)
    }
}

@Composable
private fun CutoutStrip(actions: List<StripAction>, widthPx: Int, onLeft: Boolean) {
    val density = LocalDensity.current
    val view = LocalView.current
    val hole = if (Build.VERSION.SDK_INT >= 28) {
        view.rootWindowInsets?.displayCutout?.boundingRects?.firstOrNull { (it.left < view.width / 2) == onLeft }
    } else {
        null
    }
    with(density) {
        val width = max(widthPx.toDp(), 48.dp)
        // A hole near a corner leaves no room on one side of it: then everything goes in the other group.
        val roomAbove = hole == null || hole.top.toDp() >= 96.dp
        val roomBelow = hole == null || (view.height - hole.bottom).toDp() >= 96.dp
        val split = when {
            !roomAbove -> 0
            !roomBelow -> actions.size
            else -> (actions.size + 1) / 2
        }
        Column(Modifier.width(width).fillMaxHeight()) {
            val above = if (hole != null) Modifier.height(hole.top.toDp()) else Modifier.weight(1f)
            StripGroup(actions.take(split), above.width(width).statusBarsPadding())
            Spacer(Modifier.height(hole?.height()?.toDp() ?: 40.dp))
            StripGroup(actions.drop(split), Modifier.weight(1f).width(width).navigationBarsPadding())
        }
    }
}

@Composable
private fun StripGroup(actions: List<StripAction>, modifier: Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        actions.forEach { a ->
            IconButton(
                onClick = a.onClick,
                modifier = Modifier.background(
                    if (a.selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent,
                    CircleShape,
                ),
            ) {
                Icon(
                    a.icon,
                    contentDescription = a.label,
                    tint = if (a.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
