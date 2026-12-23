package dev.paddock.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import dev.paddock.security.AppLock
import kotlinx.coroutines.launch

/** Shown instead of everything else until the person proves who they are. */
@Composable
fun LockScreen(lock: AppLock) {
    val activity = LocalActivity.current as ComponentActivity
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(lock.isLocked) {
        lifecycle.withResumed { }
        if (!lock.isBlocked) lock.unlock(activity)
    }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(40.dp),
        Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary)
        if (lock.isBlocked) {
            Text("Set a screen lock on this device to reach your computers again.", color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        } else {
            Text("Paddock is locked", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
            Button({ scope.launch { lock.unlock(activity) } }) { Text("Unlock") }
        }
    }
}
