package com.subcast.tv

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Tiny text protocol over TCP. The phone sends one command per line,
 * the TV sends back "STATUS ..." lines. Fields are separated by TAB.
 */
class ControlServer(
    private val onCommand: (List<String>) -> Unit,
    private val onClientsChanged: (Int) -> Unit,
) {
    private var server: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Pair<Socket, PrintWriter>>()
    private val sender = Executors.newSingleThreadExecutor()

    /** Starts listening and returns the port number. */
    fun start(): Int {
        val s = try { ServerSocket(PREFERRED_PORT) } catch (e: Exception) { ServerSocket(0) }
        server = s
        Thread({
            while (!s.isClosed) {
                val sock = try { s.accept() } catch (e: Exception) { break }
                handle(sock)
            }
        }, "control-accept").start()
        return s.localPort
    }

    private fun handle(sock: Socket) {
        val writer = PrintWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8), true)
        val entry = sock to writer
        clients.add(entry)
        onClientsChanged(clients.size)
        Thread({
            try {
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) onCommand(line.split('\t'))
                }
            } catch (e: Exception) {
                Log.d("ControlServer", "client gone: $e")
            } finally {
                clients.remove(entry)
                runCatching { sock.close() }
                onClientsChanged(clients.size)
            }
        }, "control-client").start()
    }

    fun broadcast(line: String) {
        if (clients.isEmpty()) return
        sender.execute {
            for ((sock, w) in clients) {
                w.println(line)
                if (w.checkError()) runCatching { sock.close() }
            }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        for ((sock, _) in clients) runCatching { sock.close() }
        sender.shutdownNow()
    }

    companion object {
        const val PREFERRED_PORT = 8765
        const val SERVICE_TYPE = "_subcast._tcp."
    }
}
