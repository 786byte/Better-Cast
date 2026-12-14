package com.subcast.tv

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** One subtitle line: shown from [startMs] until [endMs]. */
data class Cue(val startMs: Long, val endMs: Long, val text: String)

/** Very small parser that understands both .srt and .vtt files. */
object Subtitles {

    private val timing = Regex(
        """(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})"""
    )
    private val htmlTags = Regex("<[^>]+>")
    private val assTags = Regex("""\{\\[^}]*\}""")

    fun parse(bytes: ByteArray): List<Cue> {
        val text = decode(bytes).replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')
        val cues = ArrayList<Cue>()
        var i = 0
        while (i < lines.size) {
            val m = timing.find(lines[i])
            if (m == null) { i++; continue }
            val g = m.groupValues
            val start = toMs(g[1], g[2], g[3], g[4])
            val end = toMs(g[5], g[6], g[7], g[8])
            i++
            val body = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                if (body.isNotEmpty()) body.append('\n')
                body.append(lines[i].trim())
                i++
            }
            val clean = body.toString()
                .replace(htmlTags, "")
                .replace(assTags, "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .trim()
            if (clean.isNotEmpty()) cues.add(Cue(start, end, clean))
        }
        cues.sortBy { it.startMs }
        return cues
    }

    /** Text of all cues that should be visible at time [t] (in ms). */
    fun textAt(cues: List<Cue>, t: Long): String {
        if (cues.isEmpty()) return ""
        // Binary search for the last cue that starts at or before t.
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (idx < 0) return ""
        // Look back a little for overlapping cues.
        val out = ArrayList<String>()
        var j = idx
        while (j >= 0 && j >= idx - 10) {
            val c = cues[j]
            if (t < c.endMs) out.add(0, c.text)
            j--
        }
        return out.joinToString("\n")
    }

    private fun toMs(h: String, m: String, s: String, frac: String): Long {
        val ms = frac.padEnd(3, '0').take(3).toLong()
        return ((h.ifEmpty { "0" }.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + ms
    }

    /** Try UTF-8 first; many old .srt files are Windows-1252, so fall back to that. */
    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())
            return String(bytes, Charsets.UTF_16LE).removePrefix("﻿")
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            return String(bytes, Charsets.UTF_16BE).removePrefix("﻿")
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("﻿")
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }
}
