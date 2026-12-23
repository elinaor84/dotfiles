package dev.paddock.rex

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Splits a terminal's data stream into program output and Rex's own messages, which are written
 * `ESC _ rex1;<nonce>;<json> ESC \`. A message with another nonce was printed by a program and stays output.
 */
internal class StreamParser(
    nonce: ULong,
    private val onOutput: (ByteArray) -> Unit,
    private val onMessage: (JsonObject) -> Unit,
) {
    private val start = "\u001b_rex1;$nonce;".encodeToByteArray()
    private val end = "\u001b\\".encodeToByteArray()
    private var pending = ByteArray(0)

    fun feed(chunk: ByteArray) {
        var data = if (pending.isEmpty()) chunk else pending + chunk
        pending = ByteArray(0)
        while (data.isNotEmpty()) {
            val from = data.indexOf(start)
            if (from < 0) {
                // The end of this chunk may be the first bytes of a message.
                val keep = partialMatch(data)
                output(data.copyOf(data.size - keep))
                pending = data.copyOfRange(data.size - keep, data.size)
                return
            }
            output(data.copyOf(from))
            val to = data.indexOf(end, from + start.size)
            if (to < 0) {
                pending = data.copyOfRange(from, data.size)
                return
            }
            onMessage(RexJson.parseToJsonElement(data.decodeToString(from + start.size, to)).jsonObject)
            data = data.copyOfRange(to + end.size, data.size)
        }
    }

    private fun output(bytes: ByteArray) {
        if (bytes.isNotEmpty()) onOutput(bytes)
    }

    private fun partialMatch(data: ByteArray): Int =
        (minOf(start.size - 1, data.size) downTo 1).firstOrNull { size ->
            (0 until size).all { data[data.size - size + it] == start[it] }
        } ?: 0

    private fun ByteArray.indexOf(pattern: ByteArray, from: Int = 0): Int =
        (from..size - pattern.size).firstOrNull { at -> pattern.indices.all { this[at + it] == pattern[it] } } ?: -1
}
