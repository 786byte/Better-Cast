package com.subcast.remote

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel

class RemoteViewModel(app: Application) : AndroidViewModel(app) {
    private val main = Handler(Looper.getMainLooper())
    private val server = MediaServer(app)

    val videoName = mutableStateOf<String?>(null)
    val subName = mutableStateOf<String?>(null)
    val devices = mutableStateListOf<TvDevice>()
    val connectedTo = mutableStateOf<String?>(null)
    val message = mutableStateOf("Looking for TVs on your Wi-Fi…")
    val status = mutableStateOf(TvStatus())
    val sent = mutableStateOf(false)

    private val finder = TvFinder(app) { d ->
        main.post { if (devices.none { it.host == d.host && it.port == d.port }) devices.add(d) }
    }

    private var client: TvClient? = null

    init {
        server.start()
        runCatching { finder.start() }.onFailure { message.value = "Auto-find failed. Type the TV IP below." }
    }

    fun setVideo(uri: Uri) {
        keepPermission(uri)
        server.videoUri = uri
        videoName.value = displayName(uri)
    }

    fun setSubtitle(uri: Uri) {
        keepPermission(uri)
        server.subUri = uri
        subName.value = displayName(uri)
    }

    fun clearSubtitle() {
        server.subUri = null
        subName.value = null
    }

    fun connect(device: TvDevice) {
        client?.close()
        message.value = "Connecting to ${device.name}…"
        val c = TvClient(
            onStatus = { s -> main.post { status.value = s } },
            onClosed = { err ->
                main.post {
                    connectedTo.value = null
                    sent.value = false
                    message.value = err ?: "Disconnected"
                }
            },
        )
        client = c
        c.connect(device.host, device.port) {
            main.post {
                connectedTo.value = device.name
                message.value = "Connected to ${device.name}"
            }
        }
    }

    /** Manual entry: "192.168.1.20" or "192.168.1.20:8765". */
    fun connectManual(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val host = t.substringBefore(':')
        val port = t.substringAfter(':', "8765").toIntOrNull() ?: 8765
        connect(TvDevice(host, host, port))
    }

    fun sendToTv() {
        val c = client ?: return
        val ip = c.localIp ?: return
        if (server.videoUri == null) return
        val app = getApplication<Application>()
        app.startForegroundService(Intent(app, StreamService::class.java))
        val n = System.currentTimeMillis() // makes each URL unique
        val base = "http://$ip:${server.port}"
        val sub = if (server.subUri != null) "$base/sub?$n" else ""
        c.send("LOAD", "$base/video?$n", sub)
        sent.value = true
    }

    fun cmd(vararg parts: Any) = client?.send(*parts)

    fun stop() {
        cmd("STOP")
        sent.value = false
        val app = getApplication<Application>()
        app.stopService(Intent(app, StreamService::class.java))
    }

    private fun keepPermission(uri: Uri) {
        runCatching {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun displayName(uri: Uri): String =
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            ?: uri.lastPathSegment ?: "file"

    override fun onCleared() {
        finder.stop()
        client?.close()
        val app = getApplication<Application>()
        app.stopService(Intent(app, StreamService::class.java))
    }
}
