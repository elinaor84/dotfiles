package dev.paddock.ssh

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalNameTest {
    private val query = LocalName.query(0x1234, "Studio.local")

    /** The question, then a compressed answer with an address, then one of another type. */
    private fun answer(id: Int) = byteArrayOf((id shr 8).toByte(), id.toByte(), 0x84.toByte(), 0, 0, 1, 0, 2, 0, 0, 0, 0) + query.drop(12) +
        byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 10, 0, 4, 192.toByte(), 168.toByte(), 43, 7) +
        byteArrayOf(0xC0.toByte(), 12, 0, 28, 0, 1, 0, 0, 0, 10, 0, 2, 9, 9)

    @Test
    fun `reads the address out of an answer`() = assertEquals(listOf("192.168.43.7"), LocalName.addresses(0x1234, answer(0x1234)))

    @Test
    fun `ignores answers to other questions, and noise`() {
        assertEquals(emptyList<String>(), LocalName.addresses(0x1234, answer(0x4321)))
        assertEquals(emptyList<String>(), LocalName.addresses(0x1234, answer(0x1234).copyOf(50)))
        assertEquals(emptyList<String>(), LocalName.addresses(0x1234, query))
    }
}
