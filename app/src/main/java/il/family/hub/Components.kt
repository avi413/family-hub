package il.family.hub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun daysLeft(ms: Long): Int = Math.ceil((ms - System.currentTimeMillis()).toDouble() / DAY_MS).toInt()

fun dueText(ms: Long): String {
    val d = daysLeft(ms)
    return when {
        d < 0 -> "עבר המועד"
        d == 0 -> "היום"
        d == 1 -> "מחר"
        else -> "עוד $d ימים"
    }
}

/** Background and text color for a due-date pill: red when close, amber soon, green otherwise. */
fun dueColors(ms: Long): Pair<Color, Color> {
    val d = daysLeft(ms)
    return when {
        d <= 1 -> Palette.UrgentBg to Palette.UrgentFg
        d <= 5 -> Palette.SoonBg to Palette.SoonFg
        else -> Palette.OkBg to Palette.OkFg
    }
}

@Composable
fun StoreAvatar(name: String, size: Dp = 44.dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(CircleShape).background(storeBrush(name)),
        contentAlignment = Alignment.Center
    ) {
        Text(storeInitial(name), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = (size.value * 0.42f).sp)
    }
}

@Composable
fun Pill(text: String, container: Color, content: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(50)).background(container).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, color = content, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun CodePill(code: String, modifier: Modifier = Modifier, label: String = "קוד") {
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable {
                clip.setText(AnnotatedString(code))
                toast(ctx, "הקוד הועתק")
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 16.sp, letterSpacing = 1.sp)
        Spacer(Modifier.width(10.dp))
        Icon(Icons.Rounded.ContentCopy, contentDescription = "העתק", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

fun openUrl(ctx: android.content.Context, url: String) {
    try {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) { toast(ctx, "אין אפליקציה שפותחת את הקישור") }
}

/** [text] with every web link underlined and opened by a tap. Use it wherever a message's own words are shown. */
fun withLinks(ctx: android.content.Context, text: AnnotatedString, color: Color): AnnotatedString =
    AnnotatedString.Builder(text).apply {
        for ((range, url) in il.family.hub.sched.linkSpans(text.text)) addLink(
            androidx.compose.ui.text.LinkAnnotation.Clickable(
                tag = url,
                styles = androidx.compose.ui.text.TextLinkStyles(
                    androidx.compose.ui.text.SpanStyle(color = color, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                )
            ) { openUrl(ctx, url) },
            range.first, range.last + 1
        )
    }.toAnnotatedString()

@Composable
fun linked(text: String): AnnotatedString {
    val ctx = LocalContext.current
    val color = MaterialTheme.colorScheme.primary
    return androidx.compose.runtime.remember(text, color) { withLinks(ctx, AnnotatedString(text), color) }
}

@Composable
fun ScreenTitle(title: String, subtitle: String) {
    Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    }
}

@Composable
fun EmptyState(emoji: String, title: String, subtitle: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(emoji, fontSize = 56.sp)
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    }
}

/**
 * A card that can be swiped: toward the start side runs [onAction] (card snaps back, the data change moves it away),
 * toward the end side deletes it, after a question (owner, Dec 2026: two vouchers were deleted by a slip of the finger).
 */
@Composable
fun SwipeCard(
    actionLabel: String?,
    onAction: (() -> Unit)?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    deleteTitle: String = "למחוק?",
    deleteText: String = "הפריט יימחק אצל כל המשפחה.",
    content: @Composable () -> Unit
) {
    val canDelete = Access.role.collectAsState().value.canEdit()
    var asking by remember { mutableStateOf(false) }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(deleteTitle) },
        text = { Text(deleteText) },
        confirmButton = { TextButton(onClick = { asking = false; onDelete() }) { Text("מחיקה", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { Button(onClick = { asking = false }) { Text("להשאיר") } }
    )
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { v ->
            when (v) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    onAction?.invoke()
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    asking = true
                    false
                }
                else -> false
            }
        }
    )
    SwipeToDismissBox(
        state = state,
        modifier = modifier,
        enableDismissFromStartToEnd = onAction != null,
        enableDismissFromEndToStart = canDelete,
        backgroundContent = {
            val dir = state.dismissDirection
            val isAction = dir == SwipeToDismissBoxValue.StartToEnd
            val bg = when (dir) {
                SwipeToDismissBoxValue.StartToEnd -> Palette.Teal
                SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.error
                else -> Color.Transparent
            }
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp)).background(bg).padding(horizontal = 24.dp),
                contentAlignment = if (isAction) Alignment.CenterStart else Alignment.CenterEnd
            ) {
                if (dir != SwipeToDismissBoxValue.Settled) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (isAction) Icons.Rounded.CheckCircle else Icons.Rounded.Delete,
                            contentDescription = null, tint = Color.White
                        )
                        Text(if (isAction) (actionLabel ?: "") else "מחיקה", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        content = { content() }
    )
}
