package dev.paddock.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.paddock.data.USB_ADDRESS
import dev.paddock.data.remoteAddress
import dev.paddock.security.mayUseNetwork
import dev.paddock.security.networkPermission
import dev.paddock.ssh.PairingCode
import kotlinx.coroutines.launch

private enum class Way(val label: String) { WIFI("Wi-Fi"), USB("USB"), TAILSCALE("Tailscale") }

/**
 * Adds a computer. [canBeRemote] is false while the device has no screen lock to protect one.
 * [onPair] returns what went wrong, or null once the computer was added.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddHostSheet(canBeRemote: Boolean, onDismiss: () -> Unit, onPair: suspend (PairingCode) -> String?, onAdd: (address: String) -> Unit) {
    var way by remember { mutableStateOf(Way.WIFI) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp),
            Arrangement.spacedBy(14.dp),
        ) {
            Text("Add a computer", style = MaterialTheme.typography.headlineSmall)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Way.entries.forEachIndexed { index, option ->
                    SegmentedButton(way == option, { way = option }, SegmentedButtonDefaults.itemShape(index, Way.entries.size), icon = {}) { Text(option.label) }
                }
            }
            val add = { address: String ->
                onDismiss()
                onAdd(address)
            }
            when {
                way == Way.USB -> Usb { add(USB_ADDRESS) }
                !canBeRemote -> Explanation("Set a screen lock on this device first. Without one, whoever holds it would have a shell on your computer.")
                way == Way.WIFI -> SameNetwork(onPair, onDismiss)
                else -> Remote(add)
            }
        }
    }
}

@Composable
private fun SameNetwork(onPair: suspend (PairingCode) -> String?, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var isPairing by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scan = rememberScanner { text ->
        val code = PairingCode.parse(text)
        if (code == null) {
            problem = "That isn't a code from scripts/pair.sh."
        } else {
            scope.launch {
                isPairing = true
                problem = onPair(code)
                isPairing = false
                if (problem == null) onDone()
            }
        }
    }
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(RequestPermission()) { isGranted -> if (isGranted) scan() else problem = NO_NETWORK }
    Explanation("Works while both are on the same Wi-Fi, or the computer uses this phone's hotspot. In the app's project folder on the computer, run:")
    Command("scripts/pair.sh")
    Button(
        {
            problem = null
            if (context.mayUseNetwork) scan() else networkPermission?.let(ask::launch)
        },
        Modifier.fillMaxWidth(), enabled = !isPairing,
    ) { Text(if (isPairing) "Pairing…" else "Scan the code", Modifier.padding(6.dp)) }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

/** Returns what opens the camera to read one code. */
@Composable
private fun rememberScanner(onScanned: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(onScanned) }
    return {
        launcher.launch(
            ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Point at the code in the terminal").setBeepEnabled(false)
                .setOrientationLocked(false)
                // A dark terminal draws the code light on dark, which a plain scan doesn't read.
                .addExtra(Intents.Scan.SCAN_TYPE, Intents.Scan.MIXED_SCAN),
        )
    }
}

@Composable
private fun Remote(onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    fun add(input: String) {
        val address = remoteAddress(input)
        if (address == null) problem = "That isn't a Rex address. It looks like studio-rex.tail1234.ts.net." else onAdd(address)
    }
    val scan = rememberScanner(::add)
    Explanation("Both devices need Tailscale, signed in to the same account. On the computer, run:")
    Command("rex server tailscale on\nrex server tailscale pair")
    Button(scan, Modifier.fillMaxWidth()) { Text("Scan the code", Modifier.padding(6.dp)) }
    OutlinedTextField(
        text, { text = it; problem = null }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Or enter its address") }, placeholder = { Text("studio-rex.tail1234.ts.net") },
        isError = problem != null, supportingText = problem?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { add(text) }),
    )
    FilledTonalButton({ add(text) }, Modifier.fillMaxWidth(), enabled = text.isNotBlank()) { Text("Connect", Modifier.padding(6.dp)) }
}

@Composable
private fun Usb(onConnect: () -> Unit) {
    Explanation("Connect this device to the computer by USB, with USB debugging on. Then run this in the app's project folder:")
    Command("scripts/link.sh")
    Button(onConnect, Modifier.fillMaxWidth()) { Text("Connect", Modifier.padding(6.dp)) }
}

@Composable
private fun Explanation(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Command(text: String) = Text(
    text,
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(14.dp),
    fontFamily = LocalTerminalFont.current, fontSize = 14.sp,
)
