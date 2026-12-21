package com.hftv.tv.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import com.hftv.tv.HftvApp
import com.hftv.tv.MainActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Back on the first page: close the app for good (a fresh start next time), leave it in the background, or stay. */
@Composable
fun ExitMenu(onClose: () -> Unit) {
    val activity = LocalActivity.current as? MainActivity
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var closing by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.width(320.dp).background(Base, RoundedCornerShape(16.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("تبي تطلع من HFTV؟", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink)
            Text(
                "الإغلاق يفيد إذا علّق البرنامج أو ما حمّل.",
                fontSize = 11.5.sp, color = Soft, modifier = Modifier.padding(bottom = 4.dp),
            )
            MenuButton(if (closing) "جاري الإغلاق…" else "إغلاق البرنامج", Modifier.focusRequester(first)) {
                if (!closing) {
                    closing = true
                    scope.launch {
                        // Where the user stopped watching must reach the server first.
                        HftvApp.instance.emby.finishSending()
                        activity?.closeCompletely()
                    }
                }
            }
            MenuButton("تصغير · يبقى بالخلفية") { onClose(); activity?.moveTaskToBack(true) }
            MenuButton("إلغاء") { onClose() }
        }
        LaunchedEffect(Unit) {
            delay(60)
            runCatching { first.requestFocus() }
        }
    }
}
