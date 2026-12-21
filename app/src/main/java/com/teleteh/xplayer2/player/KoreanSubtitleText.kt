package com.teleteh.xplayer2.player

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Local text subtitles only. No playback-engine or depth-model dependency. */
internal object KoreanSubtitleText {
    data class Line(val from: Long, val until: Long, val text: String, val top: Boolean = false)
    data class Parsed(val encoding: String, val lines: List<Line>)

    private val stamp = Regex("""(\d{1,3}):([0-5]\d):([0-5]\d)[,.](\d{1,3})""")
    private val timing = Regex("""(?m)^\s*(\d{1,3}:[0-5]\d:[0-5]\d[,.]\d{1,3})\s*-->\s*(\d{1,3}:[0-5]\d:[0-5]\d[,.]\d{1,3})[^\r\n]*$""")
    private val sync = Regex("""(?i)<sync\b[^>]*?\bstart\s*=\s*['"]?(\d+)[^>]*>""")
    private val paragraph = Regex("""(?i)<p\b[^>]*>""")
    private val className = Regex("""(?i)\bclass\s*=\s*['"]?([^\s'">]+)""")
    private val korean = Regex("[가-힣]")
    private val topAlignment = Regex("""\{\\an[789]\}""")
    private fun decode(bytes: ByteArray, cs: String): String = Charset.forName(cs).newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    private fun detectedEncoding(b: ByteArray): String {
        if (b.size >= 2) {
            if (b[0] == 0xff.toByte() && b[1] == 0xfe.toByte()) return "UTF-16LE"
            if (b[0] == 0xfe.toByte() && b[1] == 0xff.toByte()) return "UTF-16BE"
        }
        if (b.size >= 6) {
            val n = minOf(b.size, 256)
            var even = 0; var odd = 0
            for (i in 0 until n) if (b[i] == 0.toByte()) {
                if (i % 2 == 0) even++ else odd++
            }
            if (odd > n / 8 && odd > even * 4) return "UTF-16LE"
            if (even > n / 8 && even > odd * 4) return "UTF-16BE"
        }
        if (runCatching { decode(b, "UTF-8") }.isSuccess) return "UTF-8"
        return "MS949"
    }
    fun parse(bytes: ByteArray, declared: String? = null): Parsed {
        require(bytes.isNotEmpty()) { "Empty subtitle file" }
        val encoding = declared ?: detectedEncoding(bytes)
        val text = decode(bytes, encoding).replace("\r\n", "\n").replace('\r', '\n')
        val lines = if (sync.containsMatchIn(text)) parseSami(text) else parseSrt(text)
        require(lines.isNotEmpty()) { "No timed SRT/SMI captions found" }
        return Parsed(encoding, lines.sortedBy { it.from })
    }
    private fun ms(s: String): Long {
        val m = stamp.matchEntire(s) ?: error("Invalid timestamp")
        val (h, mnt, sec, frac) = m.destructured
        return h.toLong()*3600000 + mnt.toLong()*60000 + sec.toLong()*1000 + frac.padEnd(3,'0').toLong()
    }
    private fun clean(s: String): String = s
        .replace(Regex("""(?i)<br\s*/?>"""), "\n")
        .replace(Regex("""\{\\[^}]*\}"""), "")
        .replace(Regex("""<[^>]*>"""), "")
        .replace(Regex("""(?i)&nbsp;|&#160;"""), " ")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")
        .lines().map { it.trim() }.joinToString("\n").trim()
    private fun parseSrt(text: String): List<Line> {
        val matches = timing.findAll(text).toList()
        return matches.mapIndexedNotNull { i,m ->
            val end = matches.getOrNull(i+1)?.range?.first ?: text.length
            // If the next cue has an ordinal on the line above its timestamps, omit it.
            val raw = text.substring(m.range.last+1,end).trim()
                .replace(Regex("""\n[ \t]*\n[ \t]*\d+[ \t]*$"""), "").trim()
            val a=ms(m.groupValues[1]); val b=ms(m.groupValues[2]); val value=clean(raw)
            if (a >= b || value.isBlank()) null else Line(a,b,value,topAlignment.containsMatchIn(raw))
        }
    }
    private fun parseSami(text: String): List<Line> {
        val matches = sync.findAll(text).toList()
        // Prefer clearly Korean class names; otherwise score each class by Hangul.
        val entries = matches.mapIndexed { i,m ->
            val block=text.substring(m.range.last+1,matches.getOrNull(i+1)?.range?.first ?: text.length)
            val ps=paragraph.findAll(block).toList()
            val parts=if(ps.isEmpty()) listOf("" to clean(block)) else ps.mapIndexed { j,p ->
                val cls=className.find(p.value)?.groupValues?.get(1)?.lowercase().orEmpty()
                cls to clean(block.substring(p.range.last+1,ps.getOrNull(j+1)?.range?.first ?: block.length))
            }
            m.groupValues[1].toLong() to parts
        }.sortedBy { it.first }
        val classes=entries.flatMap { it.second }.groupBy { it.first }
        val preferred=classes.keys.firstOrNull { it.startsWith("kr") || it.startsWith("ko") || it.contains("korean") }
            ?: classes.maxByOrNull { (_,parts)->parts.sumOf { korean.findAll(it.second).count() } }?.key
        return entries.mapIndexedNotNull { i,(a,parts) ->
            val b=entries.getOrNull(i+1)?.first ?: a+5000L
            val value=parts.filter { it.first==preferred }.map { it.second }.joinToString("\n").trim()
            if(a>=b || value.isBlank()) null else Line(a,b,value)
        }
    }

    /** Lookup all active overlapping cues; prefix maxima make seek queries bounded. */
    class Timeline(private val lines: List<Line>) {
        private val maxEnd = LongArray(lines.size).also { arr ->
            var max=Long.MIN_VALUE
            lines.forEachIndexed { i,line -> max=maxOf(max,line.until); arr[i]=max }
        }
        fun at(position: Long, offset: Int): List<Line> {
            val t=position-offset.toLong()
            if (t<0 || lines.isEmpty()) return emptyList()
            var lo=0; var hi=lines.size
            while(lo<hi) { val mid=(lo+hi) ushr 1; if(lines[mid].from<=t) lo=mid+1 else hi=mid }
            val result=ArrayList<Line>()
            var i=lo-1
            while(i>=0 && maxEnd[i]>t) { val line=lines[i]; if(line.until>t) result.add(line); i-- }
            return result.asReversed()
        }
    }
}
