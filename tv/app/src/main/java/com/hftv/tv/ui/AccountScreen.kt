package com.hftv.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.hftv.tv.BuildConfig
import com.hftv.tv.HftvApp
import kotlinx.coroutines.launch

/** Who is signed in, to which server, and the way out. */
@Composable
fun AccountScreen() {
    val nav = LocalNav.current
    val entry = LocalEntry.current
    val app = HftvApp.instance
    val scope = rememberCoroutineScope()
    val s = app.session.current
    LaunchedEffect(Unit) { entry.ensureFocus(listOf("acc:back", "acc:logout")) }
    Column(Modifier.fillMaxSize().padding(horizontal = 96.dp, vertical = 70.dp)) {
        Text(s?.userName.orEmpty(), fontSize = 30.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Text(s?.host.orEmpty(), fontSize = 13.sp, color = Soft)
        Spacer(Modifier.height(4.dp))
        Text("HFTV ${BuildConfig.VERSION_NAME}", fontSize = 11.sp, color = Faint)
        Spacer(Modifier.height(30.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("رجوع", "acc:back", primary = true) { nav.pop() }
            Pill("تسجيل الخروج", "acc:logout") {
                scope.launch { app.emby.logout(); nav.reset(Screen.Login) }
            }
        }
    }
}
