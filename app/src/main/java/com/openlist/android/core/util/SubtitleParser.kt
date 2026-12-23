package com.openlist.android.core.util

import java.util.Locale

data class SubtitleCue(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
)

data class SubtitleTrack(
    val cues: List<SubtitleCue>,
    val prefixMaxEnd: DoubleArray,
) {
    val isEmpty: Boolean
        get() = cues.isEmpty()

    fun activeCue(atSeconds: Double): String? = SubtitleParser.activeCue(this, atSeconds)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SubtitleTrack) return false
        return cues == other.cues && prefixMaxEnd.contentEquals(other.prefixMaxEnd)
    }

    override fun hashCode(): Int {
        var result = cues.hashCode()
        result = 31 * result + prefixMaxEnd.contentHashCode()
        return result
    }

    companion object {
        val EMPTY = SubtitleTrack(emptyList(), DoubleArray(0))
    }
}

object SubtitleParser {
    private val htmlTagRegex = Regex("<[^>]+>")
    private val assOverrideRegex = Regex("\\{\\\\[^}]*\\}")
    private val whitespaceSplitRegex = Regex("\\s+")

    fun parse(bytes: ByteArray): SubtitleTrack {
        val decoded = TextEncodingDetector.decode(bytes)
        if (decoded.isBinary) return SubtitleTrack.EMPTY
        return parse(decoded.text)
    }

    fun parse(raw: String): SubtitleTrack {
        if (raw.isEmpty()) return SubtitleTrack.EMPTY

        val normalized = raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .replace("\uFEFF", "")

        val lines = normalized.split('\n')
        val rawCues = ArrayList<SubtitleCue>()
        var currentStart: Double? = null
        var currentEnd: Double? = null
        val currentTextLines = ArrayList<String>()
        var skippingMetadataBlock = false

        fun flushCurrentCue() {
            val start = currentStart
            val end = currentEnd
            if (start == null || end == null) {
                currentTextLines.clear()
                return
            }
            val cleanedLines = currentTextLines
                .map { stripTags(it) }
                .filter { it.isNotEmpty() }
            if (cleanedLines.isNotEmpty()) {
                rawCues.add(
                    SubtitleCue(
                        startSeconds = start,
                        endSeconds = end,
                        text = cleanedLines.joinToString("\n"),
                    ),
                )
            }
            currentStart = null
            currentEnd = null
            currentTextLines.clear()
        }

        for (line in lines) {
            val trimmed = line.trim { it == ' ' || it == '\t' }
            if (trimmed.isEmpty()) {
                skippingMetadataBlock = false
                flushCurrentCue()
                continue
            }
            if (skippingMetadataBlock) {
                continue
            }
            val upper = trimmed.uppercase(Locale.ROOT)
            if (currentStart == null && (
                    upper.startsWith("WEBVTT") ||
                        upper.startsWith("NOTE") ||
                        upper.startsWith("STYLE") ||
                        upper.startsWith("REGION")
                    )
            ) {
                skippingMetadataBlock = true
                continue
            }
            if (trimmed.contains("-->")) {
                val range = parseTimeRange(trimmed)
                if (range != null) {
                    // Handle SRT cues missing a blank-line separator by stripping trailing numeric sequence index.
                    if (currentStart != null && currentTextLines.isNotEmpty()) {
                        val last = currentTextLines.last()
                        if (last.isNotEmpty() && last.all { it in '0'..'9' }) {
                            currentTextLines.removeAt(currentTextLines.lastIndex)
                        }
                    }
                    flushCurrentCue()
                    currentStart = range.first
                    currentEnd = range.second
                    continue
                }
            }
            if (currentStart != null) {
                currentTextLines.add(trimmed)
            }
        }
        flushCurrentCue()

        if (rawCues.isEmpty()) {
            parseAssOrSsaCues(lines, rawCues)
        }
        if (rawCues.isEmpty()) {
            parseLrcCues(lines, rawCues)
        }
        if (rawCues.isEmpty()) return SubtitleTrack.EMPTY

        val sorted = rawCues.sortedBy { it.startSeconds }
        val prefixMaxEnd = DoubleArray(sorted.size)
        var runningMax = Double.NEGATIVE_INFINITY
        for (i in sorted.indices) {
            val end = sorted[i].endSeconds
            if (end > runningMax) runningMax = end
            prefixMaxEnd[i] = runningMax
        }
        return SubtitleTrack(cues = sorted, prefixMaxEnd = prefixMaxEnd)
    }

    fun activeCue(track: SubtitleTrack, atSeconds: Double): String? {
        val cues = track.cues
        if (cues.isEmpty() || !atSeconds.isFinite()) return null

        // Binary search to first cue whose startSeconds > atSeconds, then scan backwards using prefixMaxEnd.
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cues[mid].startSeconds <= atSeconds) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        if (low == 0) return null

        val matches = ArrayList<String>()
        var idx = low - 1
        while (idx >= 0) {
            if (track.prefixMaxEnd[idx] < atSeconds) {
                break
            }
            val cue = cues[idx]
            if (cue.startSeconds <= atSeconds && atSeconds <= cue.endSeconds) {
                matches.add(cue.text)
            }
            idx--
        }
        if (matches.isEmpty()) return null
        return matches.asReversed().joinToString("\n")
    }

    private fun parseAssOrSsaCues(lines: List<String>, out: MutableList<SubtitleCue>) {
        var inEvents = false
        var startIdx = 1
        var endIdx = 2
        var textIdx = 9
        var columnCount = 10

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                inEvents = trimmed.equals("[Events]", ignoreCase = true)
                continue
            }
            if (inEvents && trimmed.startsWith("Format:", ignoreCase = true)) {
                val cols = trimmed.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }
                val s = cols.indexOf("start")
                val e = cols.indexOf("end")
                val t = cols.indexOf("text")
                if (s >= 0 && e >= 0 && t >= 0) {
                    startIdx = s
                    endIdx = e
                    textIdx = t
                    columnCount = cols.size
                }
                continue
            }
            if (!trimmed.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = trimmed.substringAfter(':').trimStart()
            val fields = payload.split(',', limit = columnCount)
            if (fields.size <= maxOf(startIdx, endIdx, textIdx)) continue
            val start = parseTimestamp(fields[startIdx]) ?: continue
            val end = parseTimestamp(fields[endIdx]) ?: continue
            if (!start.isFinite() || !end.isFinite() || end <= start) continue
            val text = fields[textIdx]
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
                .split('\n')
                .map { stripTags(it) }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (text.isNotEmpty()) {
                out.add(SubtitleCue(startSeconds = start, endSeconds = end, text = text))
            }
        }
    }

    private val lrcTagRegex = Regex("\\[(\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?)]")

    private fun parseLrcCues(lines: List<String>, out: MutableList<SubtitleCue>) {
        val timed = ArrayList<Pair<Double, String>>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val matches = lrcTagRegex.findAll(trimmed).toList()
            if (matches.isEmpty()) continue
            val text = stripTags(lrcTagRegex.replace(trimmed, ""))
            if (text.isEmpty()) continue
            for (match in matches) {
                val ts = parseTimestamp(match.groupValues[1]) ?: continue
                if (ts.isFinite() && ts >= 0.0) {
                    timed.add(ts to text)
                }
            }
        }
        if (timed.isEmpty()) return
        val sorted = timed.sortedBy { it.first }
        for (i in sorted.indices) {
            val start = sorted[i].first
            val nextStart = sorted.getOrNull(i + 1)?.first
            val end = if (nextStart != null && nextStart > start) {
                minOf(nextStart, start + 10.0)
            } else {
                start + 5.0
            }
            out.add(SubtitleCue(startSeconds = start, endSeconds = end, text = sorted[i].second))
        }
    }

    private fun parseTimeRange(line: String): Pair<Double, Double>? {
        val arrowIdx = line.indexOf("-->")
        if (arrowIdx < 0) return null
        // Reject lines with multiple arrows
        if (line.indexOf("-->", startIndex = arrowIdx + 3) >= 0) return null
        val startStr = line.substring(0, arrowIdx).trim()
        val endRaw = line.substring(arrowIdx + 3).trim()
        val endStr = endRaw.split(whitespaceSplitRegex).firstOrNull { it.isNotEmpty() } ?: return null
        val start = parseTimestamp(startStr) ?: return null
        val end = parseTimestamp(endStr) ?: return null
        if (!start.isFinite() || !end.isFinite() || end <= start) return null
        return start to end
    }

    private fun parseTimestamp(raw: String): Double? {
        val cleaned = raw.replace(',', '.').trim()
        val parts = cleaned.split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toDoubleOrNull() ?: return null
                val m = parts[1].toDoubleOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                if (!h.isFinite() || !m.isFinite() || !s.isFinite() || h < 0.0 || m < 0.0 || s < 0.0) {
                    return null
                }
                h * 3600.0 + m * 60.0 + s
            }
            2 -> {
                val m = parts[0].toDoubleOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                if (!m.isFinite() || !s.isFinite() || m < 0.0 || s < 0.0) {
                    return null
                }
                m * 60.0 + s
            }
            else -> null
        }
    }

    private fun stripTags(input: String): String {
        var result = htmlTagRegex.replace(input, "")
        result = assOverrideRegex.replace(result, "")
        result = result
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        return result.trim()
    }
}
