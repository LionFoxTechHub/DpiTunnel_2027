package com.example.tunnel.nativecore

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

data class TlsClientHelloSni(val parsed: Boolean, val serverName: String?)

class TlsClientHelloInspector {
    private val records = ByteArrayOutputStream()
    private var result: TlsClientHelloSni? = null

    @Synchronized
    fun offer(bytes: ByteArray, length: Int): TlsClientHelloSni? {
        result?.let { return it }
        if (length <= 0 || records.size() + length > MAX_CLIENT_HELLO_BYTES) return null
        records.write(bytes, 0, length)
        val wireBytes = records.toByteArray()
        val handshake = ByteArrayOutputStream()
        var offset = 0
        while (offset + TLS_RECORD_HEADER_SIZE <= wireBytes.size) {
            val contentType = wireBytes[offset].toInt() and 0xff
            val recordLength = unsignedShort(wireBytes, offset + 3)
            if (contentType != HANDSHAKE_CONTENT_TYPE || recordLength < 0) return null
            val recordEnd = offset + TLS_RECORD_HEADER_SIZE + recordLength
            if (recordEnd > wireBytes.size) return null
            handshake.write(wireBytes, offset + TLS_RECORD_HEADER_SIZE, recordLength)
            parseClientHello(handshake.toByteArray())?.let {
                result = it
                return it
            }
            offset = recordEnd
        }
        return null
    }

    private fun parseClientHello(bytes: ByteArray): TlsClientHelloSni? {
        if (bytes.size < HANDSHAKE_HEADER_SIZE || (bytes[0].toInt() and 0xff) != CLIENT_HELLO_TYPE) return null
        val messageLength = unsigned24(bytes, 1)
        if (messageLength < 0 || bytes.size < HANDSHAKE_HEADER_SIZE + messageLength) return null
        val end = HANDSHAKE_HEADER_SIZE + messageLength
        var offset = 4 + 2 + RANDOM_LENGTH
        val sessionIdLength = byteAt(bytes, offset++) ?: return null
        offset += sessionIdLength
        val cipherSuitesLength = unsignedShort(bytes, offset)
        if (cipherSuitesLength < 0) return null
        offset += 2 + cipherSuitesLength
        val compressionLength = byteAt(bytes, offset++) ?: return null
        offset += compressionLength
        if (offset == end) return TlsClientHelloSni(parsed = true, serverName = null)
        val extensionsLength = unsignedShort(bytes, offset)
        if (extensionsLength < 0) return null
        offset += 2
        val extensionsEnd = offset + extensionsLength
        if (extensionsEnd > end) return null
        while (offset + 4 <= extensionsEnd) {
            val extensionType = unsignedShort(bytes, offset)
            val extensionLength = unsignedShort(bytes, offset + 2)
            if (extensionType < 0 || extensionLength < 0) return null
            offset += 4
            val extensionEnd = offset + extensionLength
            if (extensionEnd > extensionsEnd) return null
            if (extensionType == SERVER_NAME_EXTENSION) {
                val listLength = unsignedShort(bytes, offset)
                if (listLength < 0 || offset + 2 + listLength > extensionEnd) return null
                var nameOffset = offset + 2
                val namesEnd = nameOffset + listLength
                while (nameOffset + 3 <= namesEnd) {
                    val nameType = byteAt(bytes, nameOffset++) ?: return null
                    val nameLength = unsignedShort(bytes, nameOffset)
                    if (nameLength < 0) return null
                    nameOffset += 2
                    if (nameOffset + nameLength > namesEnd) return null
                    if (nameType == HOST_NAME_TYPE) {
                        return TlsClientHelloSni(
                            parsed = true,
                            serverName = String(bytes, nameOffset, nameLength, StandardCharsets.US_ASCII)
                        )
                    }
                    nameOffset += nameLength
                }
                return TlsClientHelloSni(parsed = true, serverName = null)
            }
            offset = extensionEnd
        }
        return TlsClientHelloSni(parsed = true, serverName = null)
    }

    private fun byteAt(bytes: ByteArray, offset: Int): Int? =
        bytes.getOrNull(offset)?.toInt()?.and(0xff)

    private fun unsignedShort(bytes: ByteArray, offset: Int): Int {
        val high = byteAt(bytes, offset) ?: return -1
        val low = byteAt(bytes, offset + 1) ?: return -1
        return (high shl 8) or low
    }

    private fun unsigned24(bytes: ByteArray, offset: Int): Int {
        val first = byteAt(bytes, offset) ?: return -1
        val second = byteAt(bytes, offset + 1) ?: return -1
        val third = byteAt(bytes, offset + 2) ?: return -1
        return (first shl 16) or (second shl 8) or third
    }

    private companion object {
        const val TLS_RECORD_HEADER_SIZE = 5
        const val HANDSHAKE_HEADER_SIZE = 4
        const val RANDOM_LENGTH = 32
        const val HANDSHAKE_CONTENT_TYPE = 22
        const val CLIENT_HELLO_TYPE = 1
        const val SERVER_NAME_EXTENSION = 0
        const val HOST_NAME_TYPE = 0
        const val MAX_CLIENT_HELLO_BYTES = 64 * 1024
    }
}
