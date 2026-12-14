package com.subcast.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var subtitleText: TextView
    private lateinit var osdText: TextView
    private lateinit var waitingPanel: LinearLayout
    private lateinit var statusText: TextView

    private lateinit var control: ControlServer
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null

    private val main = Handler(Looper.getMainLooper())

    // Subtitle state
    private var cues: List<Cue> = emptyList()
    private var subsOn = true
    private var subDelayMs = 0L
    private var hasMedia = false
    private var tick = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        playerView = findViewById(R.id.playerView)
        subtitleText = findViewById(R.id.subtitleText)
        osdText = findViewById(R.id.osdText)
        waitingPanel = findViewById(R.id.waitingPanel)
        statusText = findViewById(R.id.statusText)

        player = ExoPlayer.Builder(this).build()
        playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                showOsd("Playback error: ${error.errorCodeName}")
                statusText.text = "Could not play video (${error.errorCodeName}). Try another file."
                waitingPanel.visibility = View.VISIBLE
            }
        })

        val code = loadCode()
        control = ControlServer(
            onCommand = { parts -> main.post { handleCommand(parts) } },
            onClientsChanged = { n ->
                main.post {
                    statusText.text = if (n > 0) "Phone connected. Choose a video on your phone."
                    else "Open SubCast Remote on your phone (same Wi-Fi)"
                }
            },
        )
        val port = control.start()
        findViewById<TextView>(R.id.codeText).text = "Code: $code"
        findViewById<TextView>(R.id.ipText).text = "IP: ${localIp() ?: "no network"}   Port: $port"
        registerNsd("SubCast-$code", port)

        main.post(ticker)
    }

    // ---------------- commands from the phone ----------------

    private fun handleCommand(p: List<String>) {
        when (p[0]) {
            "LOAD" -> load(p.getOrNull(1) ?: return, p.getOrNull(2)?.takeIf { it.isNotBlank() })
            "PLAY" -> player.play()
            "PAUSE" -> player.pause()
            "TOGGLE" -> togglePlay()
            "SEEK" -> p.getOrNull(1)?.toLongOrNull()?.let { player.seekTo(it.coerceAtLeast(0)) }
            "SEEKBY" -> p.getOrNull(1)?.toLongOrNull()?.let { seekBy(it) }
            "SPEED" -> p.getOrNull(1)?.toFloatOrNull()?.let { setSpeed(it) }
            "SUBS" -> {
                subsOn = p.getOrNull(1) == "on"
                showOsd(if (subsOn) "Subtitles ON" else "Subtitles OFF")
            }
            "DELAY" -> p.getOrNull(1)?.toLongOrNull()?.let {
                subDelayMs = it
                showOsd("Subtitle delay %+.1fs".format(it / 1000.0))
            }
            "STOP" -> stopPlayback()
        }
        sendStatus()
    }

    private fun load(videoUrl: String, subUrl: String?) {
        cues = emptyList()
        subDelayMs = 0
        subtitleText.visibility = View.GONE
        player.setMediaItem(MediaItem.fromUri(videoUrl))
        player.playbackParameters = PlaybackParameters(1f)
        player.prepare()
        player.play()
        hasMedia = true
        waitingPanel.visibility = View.GONE
        showOsd("Loading video…")
        if (subUrl != null) {
            Thread {
                try {
                    val conn = URL(subUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 10000
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val parsed = Subtitles.parse(bytes)
                    main.post {
                        cues = parsed
                        showOsd("Subtitles loaded (${parsed.size} lines)")
                    }
                } catch (e: Exception) {
                    main.post { showOsd("Subtitle error: ${e.message}") }
                }
            }.start()
        }
    }

    private fun stopPlayback() {
        player.stop()
        player.clearMediaItems()
        hasMedia = false
        cues = emptyList()
        subtitleText.visibility = View.GONE
        waitingPanel.visibility = View.VISIBLE
    }

    private fun togglePlay() {
        if (player.isPlaying) player.pause() else player.play()
        showOsd(if (player.playWhenReady) "Play" else "Pause")
    }

    private fun seekBy(ms: Long) {
        val target = (player.currentPosition + ms).coerceAtLeast(0)
        player.seekTo(target)
        showOsd(if (ms >= 0) "+${ms / 1000}s" else "${ms / 1000}s")
    }

    private fun setSpeed(s: Float) {
        val speed = s.coerceIn(0.5f, 2f)
        player.playbackParameters = PlaybackParameters(speed)
        showOsd("Speed ${speed}x")
    }

    // ---------------- subtitles + status loop ----------------

    private val ticker = object : Runnable {
        override fun run() {
            updateSubtitle()
            if (++tick % 5 == 0) sendStatus() // every 0.5 s
            main.postDelayed(this, 100)
        }
    }

    private fun updateSubtitle() {
        val text = if (subsOn && hasMedia) Subtitles.textAt(cues, player.currentPosition - subDelayMs) else ""
        if (text.isEmpty()) {
            subtitleText.visibility = View.GONE
        } else {
            if (subtitleText.text != text) subtitleText.text = text
            subtitleText.visibility = View.VISIBLE
        }
    }

    private fun sendStatus() {
        val dur = player.duration.takeIf { it > 0 } ?: 0
        control.broadcast(
            listOf(
                "STATUS", player.currentPosition, dur, if (player.isPlaying) 1 else 0,
                player.playbackParameters.speed, subDelayMs, if (subsOn) 1 else 0, cues.size,
            ).joinToString("\t")
        )
    }

    private val hideOsd = Runnable { osdText.visibility = View.GONE }

    private fun showOsd(msg: String) {
        osdText.text = msg
        osdText.visibility = View.VISIBLE
        main.removeCallbacks(hideOsd)
        main.postDelayed(hideOsd, 2000)
    }

    // ---------------- TV remote buttons ----------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (hasMedia) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10_000); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
                KeyEvent.KEYCODE_BACK -> { stopPlayback(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------- network helpers ----------------

    private fun loadCode(): String {
        val prefs = getSharedPreferences("subcast", Context.MODE_PRIVATE)
        return prefs.getString("code", null) ?: Random.nextInt(1000, 10000).toString().also {
            prefs.edit().putString("code", it).apply()
        }
    }

    private fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) { null }

    private fun registerNsd(name: String, port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = ControlServer.SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        runCatching { nsdManager?.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { nsdListener = listener }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        nsdListener?.let { runCatching { nsdManager?.unregisterService(it) } }
        control.stop()
        player.release()
        super.onDestroy()
    }
}
