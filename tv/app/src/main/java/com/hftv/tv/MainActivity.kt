package com.hftv.tv

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hftv.tv.ui.AccountScreen
import com.hftv.tv.ui.Base
import com.hftv.tv.ui.HftvTheme
import com.hftv.tv.ui.DetailsScreen
import com.hftv.tv.ui.ExitMenu
import com.hftv.tv.ui.FilterScreen
import com.hftv.tv.ui.HomeScreen
import com.hftv.tv.ui.LibraryScreen
import com.hftv.tv.ui.RowScreen
import com.hftv.tv.ui.LocalEntry
import com.hftv.tv.ui.LocalNav
import com.hftv.tv.ui.LoginScreen
import com.hftv.tv.ui.Navigator
import com.hftv.tv.ui.PlayerScreen
import com.hftv.tv.ui.Screen
import com.hftv.tv.ui.ScreenPadH
import com.hftv.tv.ui.ScreenPadV
import com.hftv.tv.ui.SearchScreen
import com.hftv.tv.ui.focusKey

class MainActivity : ComponentActivity() {

    /** The player screen takes remote keys first, before Compose or the video view see them. */
    var keyHandler: ((KeyEvent) -> Boolean)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as HftvApp
        val crash = CrashLog.read(this)
        val start = when {
            crash != null -> Screen.Crash(crash)
            app.session.current != null -> Screen.Home
            else -> Screen.Login
        }
        setContent {
            HftvTheme {
                val nav = remember { Navigator(start) }
                Box(Modifier.fillMaxSize().background(com.hftv.tv.ui.NightFade)) {
                    CompositionLocalProvider(LocalNav provides nav) { AppRoot(nav) }
                    if (savedInstanceState == null && start !is Screen.Crash) com.hftv.tv.ui.Opening()
                }
            }
        }
    }

    private var closing = false

    /** Closes the app for good, as "force stop" does: the next start is a fresh one. */
    fun closeCompletely() {
        closing = true
        finishAndRemoveTask()
    }

    override fun onDestroy() {
        super.onDestroy()
        // The last step, so what was being saved on the box is saved by now.
        if (closing) android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        keyHandler?.invoke(event) == true || super.dispatchKeyEvent(event)
}

@Composable
private fun AppRoot(nav: Navigator) {
    val entry = nav.top
    BackHandler(enabled = nav.stack.size > 1 && entry.screen !is Screen.Player) { nav.pop() }
    // Back on the first page: ask, instead of leaving the app running unseen.
    var leaving by remember { mutableStateOf(false) }
    BackHandler(enabled = nav.stack.size == 1) { leaving = true }
    if (leaving) ExitMenu { leaving = false }
    Box(Modifier.fillMaxSize()) {
        key(entry.id) {
            CompositionLocalProvider(LocalEntry provides entry) {
                when (val s = entry.screen) {
                    Screen.Login -> LoginScreen()
                    Screen.Home -> HomeScreen()
                    is Screen.Browse -> HomeScreen(s.page)
                    Screen.Account -> AccountScreen()
                    Screen.Search -> SearchScreen()
                    is Screen.Filter -> FilterScreen(s.search)
                    is Screen.Library -> LibraryScreen(s)
                    is Screen.Row -> RowScreen(s.spec)
                    is Screen.Details -> DetailsScreen(s.itemId)
                    is Screen.Player -> PlayerScreen(s.itemId, s.startTicks)
                    is Screen.Crash -> CrashScreen(s.text, nav)
                }
                if (entry.screen !is Screen.Player && entry.screen !is Screen.Crash) com.hftv.tv.ui.ScreenFade()
            }
        }
    }
}

/** Shown on the launch after a crash, so the user can photograph it. */
@Composable
private fun CrashScreen(text: String, nav: Navigator) {
    val app = HftvApp.instance
    Column(Modifier.fillMaxSize().padding(horizontal = ScreenPadH, vertical = ScreenPadV)) {
        Text("التطبيق توقف المرة اللي فاتت. صوّر هالشاشة وأرسلها.", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                CrashLog.clear(app)
                nav.reset(if (app.session.current != null) Screen.Home else Screen.Login)
            },
            modifier = Modifier.focusKey("continue"),
        ) { Text("متابعة") }
        Spacer(Modifier.height(12.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFFDDDDDD),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { LocalEntryHolder.focusContinue(nav) }
}

private object LocalEntryHolder {
    fun focusContinue(nav: Navigator) {
        nav.top.pendingFocus = "continue"
    }
}
