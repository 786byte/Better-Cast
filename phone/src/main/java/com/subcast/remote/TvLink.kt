package com.subcast.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

data class TvDevice(val name: String, val host: String, val port: Int)

data class TvStatus(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val speed: Float = 1f,
    val delayMs: Long = 0,
    val subsOn: Boolean = true,
    val subLines: Int = 0,
)

/** Finds SubCast TVs on the Wi-Fi with NSD (mDNS). */
class TvFinder(context: Context, private val onFound: (TvDevice) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.DiscoveryListener? = null
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { listener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                synchronized(toResolve) { toResolve.addLast(info) }
                resolveNext()
            }
        }
        listener = l
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    // Android can only resolve one service at a time, so we use a queue.
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val next = synchronized(toResolve) {
            if (resolving || toResolve.isEmpty()) return
            resolving = true
            toResolve.removeFirst()
        }
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { done() }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host?.hostAddress
                if (host != null) onFound(TvDevice(info.serviceName, host, info.port))
                done()
            }
            fun done() {
                synchronized(toResolve) { resolving = false }
                resolveNext()
            }
        })
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
    }

    companion object { const val SERVICE_TYPE = "_subcast._tcp." }
}

/** Connection to the TV. Sends commands, receives status. */
class TvClient(
    private val onStatus: (TvStatus) -> Unit,
    private val onClosed: (String?) -> Unit,
) {
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var socket: Socket? = null
    @Volatile private var writer: PrintWriter? = null

    /** The phone's own IP address as seen by the TV. */
    @Volatile var localIp: String? = null
        private set

    fun connect(host: String, port: Int, onConnected: () -> Unit) {
        io.execute {
            try {
                val s = Socket()
                s.connect(InetSocketAddress(host, port), 5000)
                socket = s
                localIp = s.localAddress.hostAddress
                writer = PrintWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8), true)
                onConnected()
                Thread({ readLoop(s) }, "tv-read").start()
            } catch (e: Exception) {
                onClosed("Could not connect: ${e.message}")
            }
        }
    }

    private fun readLoop(s: Socket) {
        var err: String? = null
        try {
            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (true) {
                val line = r.readLine() ?: break
                val p = line.split('\t')
                if (p[0] == "STATUS" && p.size >= 8) {
                    onStatus(
                        TvStatus(
                            positionMs = p[1].toLongOrNull() ?: 0,
                            durationMs = p[2].toLongOrNull() ?: 0,
                            playing = p[3] == "1",
                            speed = p[4].toFloatOrNull() ?: 1f,
                            delayMs = p[5].toLongOrNull() ?: 0,
                            subsOn = p[6] == "1",
                            subLines = p[7].toIntOrNull() ?: 0,
                        )
                    )
                }
            }
        } catch (e: Exception) {
            err = e.message
        }
        if (socket === s) onClosed(err ?: "TV disconnected")
    }

    fun send(vararg parts: Any) {
        val line = parts.joinToString("\t")
        io.execute { writer?.println(line) }
    }

    fun close() {
        val s = socket
        socket = null
        writer = null
        io.execute { runCatching { s?.close() } }
    }
}
