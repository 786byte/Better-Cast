package com.subcast.remote

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * Very small HTTP server. Serves the picked video at /video and the
 * subtitle at /sub. Supports "Range" requests so the TV can seek.
 */
class MediaServer(private val context: Context) {
    @Volatile var videoUri: Uri? = null
    @Volatile var subUri: Uri? = null
    private var server: ServerSocket? = null

    val port: Int get() = server?.localPort ?: 0

    @Synchronized
    fun start() {
        if (server != null) return
        val s = try { ServerSocket(8080) } catch (e: Exception) { ServerSocket(0) }
        server = s
        Thread({
            while (!s.isClosed) {
                val sock = try { s.accept() } catch (e: Exception) { break }
                Thread({ serve(sock) }, "http-client").start()
            }
        }, "http-accept").start()
    }

    private fun serve(sock: Socket) {
        sock.use {
            try {
                val input = sock.getInputStream()
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val l = readLine(input) ?: break
                    if (l.isEmpty()) break
                    val i = l.indexOf(':')
                    if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                val method = parts.getOrNull(0) ?: "GET"
                val path = parts.getOrNull(1)?.substringBefore('?') ?: "/"
                val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)

                val uri = when (path) {
                    "/video" -> videoUri
                    "/sub" -> subUri
                    else -> null
                }
                if (uri == null) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }

                val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return
                pfd.use {
                    var size = pfd.statSize
                    if (size < 0) size = querySize(uri)
                    val mime = if (path == "/sub") "text/plain"
                    else context.contentResolver.getType(uri) ?: "video/mp4"

                    var start = 0L
                    var end = size - 1
                    var partial = false
                    val range = headers["range"]
                    if (range != null && range.startsWith("bytes=") && size > 0) {
                        val r = range.removePrefix("bytes=").substringBefore(',')
                        val a = r.substringBefore('-').trim()
                        val b = r.substringAfter('-').trim()
                        if (a.isEmpty()) { // suffix range: last N bytes
                            start = (size - (b.toLongOrNull() ?: 0)).coerceAtLeast(0)
                        } else {
                            start = a.toLongOrNull() ?: 0
                            if (b.isNotEmpty()) end = minOf(b.toLongOrNull() ?: end, size - 1)
                        }
                        partial = true
                        if (start >= size) {
                            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            out.flush()
                            return
                        }
                    }
                    val length = if (size >= 0) end - start + 1 else -1
                    val sb = StringBuilder()
                    sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                    sb.append("Content-Type: $mime\r\n")
                    sb.append("Accept-Ranges: bytes\r\n")
                    if (length >= 0) sb.append("Content-Length: $length\r\n")
                    if (partial) sb.append("Content-Range: bytes $start-$end/$size\r\n")
                    sb.append("Connection: close\r\n\r\n")
                    out.write(sb.toString().toByteArray())
                    if (method == "HEAD") { out.flush(); return }

                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val ch = fis.channel
                        if (start > 0) ch.position(start)
                        val buf = ByteArray(64 * 1024)
                        var left = if (length >= 0) length else Long.MAX_VALUE
                        while (left > 0) {
                            val n = fis.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                    out.flush()
                }
            } catch (e: Exception) {
                // The TV closes connections when it seeks; that is normal.
                Log.d("MediaServer", "request ended: $e")
            }
        }
    }

    private fun querySize(uri: Uri): Long =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }
}
