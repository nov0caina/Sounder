package org.nov0caina.sounder.online.lyrics

import org.nov0caina.sounder.online.model.LrcLine

/**
 * Lightweight line-oriented parser for LRCLIB's official `lyricsfile` YAML v1.0 format.
 *
 * Extracts line-level `text` and `start_ms` entries from the top-level `lines:` block while
 * skipping nested `words:` / `end_ms:` blocks and avoiding external YAML dependencies.
 */
object LyricsFileParser {

    /**
     * Parses an LRCLIB `lyricsfile` YAML string into a time-sorted list of [LrcLine] objects.
     *
     * Returns an empty list when [lyricsFileContent] is null, blank, lacks a `lines:` section,
     * or yields no valid timed lines.
     */
    fun parse(lyricsFileContent: String?): List<LrcLine> {
        if (lyricsFileContent.isNullOrBlank()) return emptyList()

        val result = mutableListOf<LrcLine>()
        var inLinesSection = false
        var itemIndent = -1
        var nestedBlockIndent = -1
        var pendingText: String? = null
        var pendingStartMs: Long? = null

        fun flushPending() {
            val text = pendingText?.trim()
            val startMs = pendingStartMs
            if (!text.isNullOrEmpty() && startMs != null && startMs >= 0L) {
                result.add(LrcLine(timeMs = startMs, text = text))
            }
            pendingText = null
            pendingStartMs = null
        }

        for (rawLine in lyricsFileContent.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            val indent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }

            if (!inLinesSection) {
                if (indent == 0 && trimmed == "lines:") {
                    inLinesSection = true
                }
                continue
            }

            // A new top-level YAML key (not a sequence item) ends the `lines:` section.
            if (indent == 0 && !trimmed.startsWith("-")) {
                flushPending()
                break
            }

            // Determine the indentation level of direct sequence items under `lines:`.
            if (itemIndent < 0 && (trimmed == "-" || trimmed.startsWith("- "))) {
                itemIndent = indent
            }

            // Skip nested sub-blocks (e.g., `words:` and its `- text:` / `start_ms:` children).
            // YAML child sequences under `words:` often share `words:`'s exact indentation.
            if (nestedBlockIndent >= 0) {
                val isNestedSequenceEntry = indent == nestedBlockIndent &&
                    (trimmed == "-" || trimmed.startsWith("- "))
                if (indent > nestedBlockIndent || isNestedSequenceEntry) {
                    continue
                } else {
                    nestedBlockIndent = -1
                }
            }

            val isTopLevelLineItem = itemIndent >= 0 &&
                indent == itemIndent &&
                (trimmed == "-" || trimmed.startsWith("- "))

            if (isTopLevelLineItem) {
                flushPending()
                val afterDash = trimmed.removePrefix("-").trimStart()
                if (afterDash.isNotEmpty()) {
                    val colonIdx = afterDash.indexOf(':')
                    if (colonIdx > 0) {
                        val key = afterDash.substring(0, colonIdx).trim()
                        val value = afterDash.substring(colonIdx + 1).trim()
                        when (key) {
                            "text" -> pendingText = unescapeYamlScalar(value)
                            "start_ms" -> pendingStartMs = value.toLongOrNull()
                        }
                    }
                }
                continue
            }

            if (itemIndent >= 0 && indent > itemIndent) {
                val colonIdx = trimmed.indexOf(':')
                if (colonIdx > 0) {
                    val key = trimmed.substring(0, colonIdx).trim()
                    val value = trimmed.substring(colonIdx + 1).trim()
                    if (value.isEmpty() && !trimmed.startsWith("-")) {
                        // Entering a nested block such as `words:`.
                        nestedBlockIndent = indent
                        continue
                    }
                    when (key) {
                        "text" -> pendingText = unescapeYamlScalar(value)
                        "start_ms" -> pendingStartMs = value.toLongOrNull()
                    }
                }
            }
        }

        if (inLinesSection) {
            flushPending()
        }

        return result.sortedBy { it.timeMs }
    }

    internal fun unescapeYamlScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'")) {
            return trimmed.substring(1, trimmed.length - 1).replace("''", "'")
        }
        if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            val inner = trimmed.substring(1, trimmed.length - 1)
            val sb = StringBuilder(inner.length)
            var i = 0
            while (i < inner.length) {
                val c = inner[i]
                if (c == '\\' && i + 1 < inner.length) {
                    val next = inner[i + 1]
                    when (next) {
                        '\\' -> sb.append('\\')
                        '"' -> sb.append('"')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> {
                            sb.append('\\').append(next)
                        }
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
        return trimmed
    }
}
