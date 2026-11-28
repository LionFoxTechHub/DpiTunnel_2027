package com.example

import com.example.tunnel.nativecore.TlsClientHelloInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class TlsClientHelloInspectorTest {
    @Test
    fun parsesSniAcrossPartialTlsRecords() {
        val inspector = TlsClientHelloInspector()
        val record = clientHelloRecord("lionfoxtechhub.net")

        assertNull(inspector.offer(record.copyOfRange(0, 7), 7))
        val parsed = inspector.offer(record.copyOfRange(7, record.size), record.size - 7)

        assertEquals(true, parsed?.parsed)
        assertEquals("lionfoxtechhub.net", parsed?.serverName)
    }

    @Test
    fun confirmsClientHelloWithoutSni() {
        val record = clientHelloRecord(null)
        val parsed = TlsClientHelloInspector().offer(record, record.size)

        assertTrue(parsed?.parsed == true)
        assertNull(parsed?.serverName)
    }

    private fun clientHelloRecord(serverName: String?): ByteArray {
        val extensions = ByteArrayOutputStream()
        if (serverName != null) {
            val name = serverName.toByteArray(Charsets.US_ASCII)
            val nameEntry = byteArrayOf(0) + u16(name.size) + name
            val sniExtension = u16(nameEntry.size) + nameEntry
            extensions.write(u16(0) + u16(sniExtension.size) + sniExtension)
        }
        val extensionBytes = extensions.toByteArray()
        val body = byteArrayOf(3, 3) + ByteArray(32) + byteArrayOf(0) +
                u16(2) + byteArrayOf(0x13, 0x01) + byteArrayOf(1, 0) +
                u16(extensionBytes.size) + extensionBytes
        val handshake = byteArrayOf(1) + u24(body.size) + body
        return byteArrayOf(
            22, 3, 3,
            (handshake.size shr 8).toByte(),
            handshake.size.toByte()
        ) + handshake
    }

    private fun u16(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun u24(value: Int) =
        byteArrayOf((value shr 16).toByte(), (value shr 8).toByte(), value.toByte())
}
