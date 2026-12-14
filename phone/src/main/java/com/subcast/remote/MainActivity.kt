package com.subcast.remote

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { RemoteScreen() }
            }
        }
    }
}

@Composable
fun RemoteScreen(vm: RemoteViewModel = viewModel()) {
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::setVideo)
    }
    val pickSub = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::setSubtitle)
    }
    // Notification permission (Android 13+) so the "streaming" notification can show.
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.sendToTv()
    }
    val connected = vm.connectedTo.value != null

    Column(
        Modifier
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("SubCast Remote", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        // ---- Step 1: files ----
        Section("1. Choose files") {
            Button(onClick = { pickVideo.launch(arrayOf("video/*")) }, Modifier.fillMaxWidth()) {
                Text("Pick video")
            }
            Text(vm.videoName.value ?: "No video chosen")
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickSub.launch(arrayOf("*/*")) }, Modifier.weight(1f)) {
                    Text("Pick subtitle (.srt / .vtt)")
                }
                if (vm.subName.value != null) TextButton(onClick = vm::clearSubtitle) { Text("Remove") }
            }
            Text(vm.subName.value ?: "No subtitle (optional)")
        }

        // ---- Step 2: TV ----
        Section("2. Choose your TV") {
            Text(vm.message.value)
            if (vm.devices.isEmpty()) Text("No TV found yet. Open SubCast TV on the TV.", fontSize = 13.sp)
            vm.devices.forEach { d ->
                val isThis = vm.connectedTo.value == d.name
                OutlinedButton(onClick = { vm.connect(d) }, Modifier.fillMaxWidth()) {
                    Text((if (isThis) "✓ " else "") + "${d.name}  (${d.host})")
                }
            }
            var manual by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = manual, onValueChange = { manual = it },
                    label = { Text("Or type TV IP") }, singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.connectManual(manual) }) { Text("Connect") }
            }
        }

        Button(
            onClick = {
                if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                else vm.sendToTv()
            },
            enabled = connected && vm.videoName.value != null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("▶  Send to TV", fontSize = 18.sp) }

        // ---- Step 3: controls ----
        if (connected) Controls(vm)
    }
}

@Composable
private fun Controls(vm: RemoteViewModel) {
    val s = vm.status.value
    Section("3. Controls") {
        // Seek bar
        var dragging by remember { mutableStateOf<Float?>(null) }
        val dur = s.durationMs.coerceAtLeast(1)
        Slider(
            value = dragging ?: (s.positionMs.toFloat() / dur).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { vm.cmd("SEEK", (it * dur).toLong()) }
                dragging = null
            },
            enabled = s.durationMs > 0,
        )
        Text("${fmt(dragging?.let { (it * dur).toLong() } ?: s.positionMs)} / ${fmt(s.durationMs)}")

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { vm.cmd("SEEKBY", -30_000) }) { Text("-30s") }
            OutlinedButton(onClick = { vm.cmd("SEEKBY", -10_000) }) { Text("-10s") }
            OutlinedButton(onClick = { vm.cmd("SEEKBY", 10_000) }) { Text("+10s") }
            OutlinedButton(onClick = { vm.cmd("SEEKBY", 30_000) }) { Text("+30s") }
        }
        Button(
            onClick = { vm.cmd(if (s.playing) "PAUSE" else "PLAY") },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (s.playing) "❚❚  Pause" else "▶  Play", fontSize = 20.sp) }

        // Speed 0.5x – 2x in 0.25 steps
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Speed", Modifier.weight(1f))
            OutlinedButton(onClick = { vm.cmd("SPEED", step(s.speed, -0.25f)) }) { Text("−") }
            Text(" ${s.speed}x ", fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { vm.cmd("SPEED", step(s.speed, 0.25f)) }) { Text("+") }
            TextButton(onClick = { vm.cmd("SPEED", 1.0f) }) { Text("1x") }
        }

        // Subtitles on/off
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Subtitles (${s.subLines} lines)", Modifier.weight(1f))
            Switch(checked = s.subsOn, onCheckedChange = { vm.cmd("SUBS", if (it) "on" else "off") })
        }

        // Subtitle delay +/- 0.5 s
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sub delay", Modifier.weight(1f))
            OutlinedButton(onClick = { vm.cmd("DELAY", s.delayMs - 500) }) { Text("−0.5s") }
            Text(" %+.1fs ".format(s.delayMs / 1000.0), fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { vm.cmd("DELAY", s.delayMs + 500) }) { Text("+0.5s") }
        }
        Text("+ shows subtitles later, − shows them earlier", fontSize = 12.sp)
        TextButton(onClick = { vm.cmd("DELAY", 0) }) { Text("Reset delay") }

        OutlinedButton(onClick = vm::stop, Modifier.fillMaxWidth()) { Text("■  Stop") }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            content()
        }
    }
}

private fun step(current: Float, delta: Float): Float =
    (((current + delta) * 4).roundToInt() / 4f).coerceIn(0.5f, 2f)

private fun fmt(ms: Long): String {
    val t = ms / 1000
    val h = t / 3600
    val m = (t % 3600) / 60
    val sec = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
