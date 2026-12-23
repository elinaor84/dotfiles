package dev.paddock.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class SshAddressTest {
    private val address = SshAddress("first last", listOf("Studio.local", "192.168.1.20", "fe80::1"), 2222, "abc-_")

    @Test
    fun `reads back what it writes`() = assertEquals(address, SshAddress.parse(address.toString()))

    @Test
    fun `refuses addresses of other kinds`() {
        assertNull(SshAddress.parse("https://studio-rex.tail1234.ts.net"))
        assertNull(SshAddress.parse("ssh://me@studio.local"))
        assertNull(PairingCode.parse("https://studio-rex.tail1234.ts.net"))
        assertNull(PairingCode.parse("paddock://pair?u=me&h=Studio.local&k=abc&i=AAAA"))
    }

    @Test
    fun `reads a pairing code`() {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(97) { if (it == 32) 4 else 1 })
        val code = PairingCode.parse("paddock://pair?u=me&h=Studio.local&h=192.168.1.20&k=abc&i=$key")
        assertEquals(SshAddress("me", listOf("Studio.local", "192.168.1.20"), 22, "abc"), code?.address)
    }

    @Test
    fun `turns an ASN1 signature into SSH's form`() {
        val der = byteArrayOf(0x30, 7, 0x02, 2, 0, -1, 0x02, 1, 5)
        assertArrayEquals(byteArrayOf(0, 0, 0, 2, 0, -1, 0, 0, 0, 1, 5), EcKey.rawSignature(der))
    }
}
