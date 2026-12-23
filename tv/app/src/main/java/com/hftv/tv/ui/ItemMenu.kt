package com.hftv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.data.BaseItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

/** Hidden by the user: kept out of every row and list (search still finds it). */
fun BaseItem.isHiddenNow(): Boolean {
    val app = HftvApp.instance
    return app.lists.isHidden(app.versions.ownerId(this), app.versions.keyOf(this))
}

/** Taken off "continue watching" and not played since. */
fun BaseItem.isDismissedNow(): Boolean {
    val app = HftvApp.instance
    val server = UserData?.LastPlayedDate?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
    val last = maxOf(server, app.lists.lastStop(this))
    return app.lists.isDismissed(app.versions.ownerId(this), app.versions.keyOf(this), last)
}

/** Long press on a title: open its page, take it off "continue watching", or hide it from the lists. */
@Composable
fun ItemMenu(item: BaseItem, inResume: Boolean, onClose: () -> Unit) {
    val app = HftvApp.instance
    val nav = LocalNav.current
    val owner = app.versions.ownerId(item)
    val key = app.versions.keyOf(item)
    val hidden = app.lists.isHidden(owner, key)
    val first = remember { FocusRequester() }
    // The menu opens while the select button is still held. Its release (and the repeats while held)
    // must not press the first option, so the menu only listens from the next fresh press on.
    var armed by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.width(300.dp).background(Base, RoundedCornerShape(16.dp)).padding(18.dp)
                .onPreviewKeyEvent { e ->
                    if (armed) return@onPreviewKeyEvent false
                    when {
                        e.type == KeyEventType.KeyUp -> { armed = true; true }
                        e.nativeKeyEvent.repeatCount > 0 -> true
                        else -> { armed = true; false }
                    }
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                item.SeriesName ?: item.Name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 4.dp),
            )
            MenuButton("التفاصيل", Modifier.focusRequester(first)) { onClose(); openItem(nav, item) }
            if (inResume) MenuButton("إزالة من أكمل المشاهدة") {
                app.appScope.launch { app.lists.dismiss(owner, key) }
                onClose()
            }
            MenuButton(if (hidden) "إظهار بالقوائم" else "إخفاء من القوائم") {
                app.appScope.launch { app.lists.setHidden(owner, key, !hidden) }
                onClose()
            }
            MenuButton("إلغاء") { onClose() }
        }
        LaunchedEffect(Unit) {
            delay(60)
            runCatching { first.requestFocus() }
        }
    }
}

@Composable
internal fun MenuButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(38.dp),
        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ButtonDefaults.scale(focusedScale = 1.02f),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
        colors = ButtonDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.08f), contentColor = Ink,
            focusedContainerColor = Ink, focusedContentColor = OnInk,
        ),
    ) {
        Text(label, fontSize = 13.sp)
    }
}
