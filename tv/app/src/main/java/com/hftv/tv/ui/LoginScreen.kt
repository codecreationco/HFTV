package com.hftv.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hftv.tv.BuildConfig
import com.hftv.tv.HftvApp
import com.hftv.tv.data.EmbyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.material3.Text as M3Text

@Composable
fun LoginScreen() {
    val nav = LocalNav.current
    val emby = HftvApp.instance.emby
    val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(BuildConfig.DEFAULT_SERVER) }
    var user by rememberSaveable { mutableStateOf(BuildConfig.DEFAULT_USER) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val firstEmpty = remember { FocusRequester() }

    fun submit() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val s = server.trim().trimEnd('/')
                emby.publicInfo(s)
                emby.login(s, user.trim(), password)
                password = ""
                nav.reset(Screen.Home)
            } catch (e: CancellationException) {
                throw e
            } catch (e: EmbyException) {
                error = if (e.code == 401) "اسم المستخدم أو كلمة السر غلط" else "السيرفر رد بخطأ: ${e.message}"
            } catch (e: Exception) {
                error = "تعذّر الاتصال بالسيرفر: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { runCatching { firstEmpty.requestFocus() } }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Wordmark(152.dp)
            Text("سجّل دخولك بحساب Emby", style = MaterialTheme.typography.titleMedium, color = Muted)
            // Address and user name are Latin text: keep them left-to-right.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    value = server, onValueChange = { server = it }, singleLine = true,
                    label = { M3Text("Server") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().let { if (server.isBlank()) it.focusRequester(firstEmpty) else it },
                )
                OutlinedTextField(
                    value = user, onValueChange = { user = it }, singleLine = true,
                    label = { M3Text("Username") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().let {
                        if (server.isNotBlank() && user.isBlank()) it.focusRequester(firstEmpty) else it
                    },
                )
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, singleLine = true,
                    label = { M3Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().let {
                        if (server.isNotBlank() && user.isNotBlank()) it.focusRequester(firstEmpty) else it
                    },
                )
            }
            if (busy) BoneBlock(Modifier.width(150.dp).height(6.dp), rememberPulse())
            Button(onClick = { submit() }, enabled = !busy) {
                Text(if (busy) "جاري الدخول…" else "دخول")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
