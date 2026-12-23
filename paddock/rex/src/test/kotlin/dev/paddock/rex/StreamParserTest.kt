package dev.paddock.rex

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamParserTest {
    private val log = mutableListOf<String>()
    private var output = ""
    private val parser = StreamParser(
        7u,
        onOutput = { output += it.decodeToString() },
        onMessage = { log += "$output|${it.text("type")}"; output = "" },
    )
    private val stream = "snap\u001b_rex1;7;{\"type\":\"resize\"}\u001b\\hi \u001b[31mred\u001b_rex1;8;{}\u001b\\\u001b_rex1;7;{\"type\":\"theme\"}\u001b\\end"

    private fun check() {
        assertEquals(listOf("snap|resize", "hi \u001b[31mred\u001b_rex1;8;{}\u001b\\|theme"), log)
        assertEquals("end", output)
    }

    @Test
    fun `splits output from messages`() {
        parser.feed(stream.encodeToByteArray())
        check()
    }

    @Test
    fun `finds messages cut at any byte`() {
        stream.encodeToByteArray().forEach { parser.feed(byteArrayOf(it)) }
        check()
    }
}
