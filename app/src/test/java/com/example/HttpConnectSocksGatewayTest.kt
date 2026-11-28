package com.example

import com.example.model.TunnelProfile
import com.example.model.TunnelProtocol
import com.example.tunnel.SocketProtector
import com.example.tunnel.nativecore.GatewayTimeouts
import com.example.tunnel.nativecore.HttpConnectSocksGateway
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HttpConnectSocksGatewayTest {
    @Test
    fun opensProtectedHttpConnectSocketForSocksFlow() {
        val mockProxy = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        val upstreamDone = executor.submit {
            val upstream = mockProxy.accept()
            try {
                upstream.soTimeout = 15_000
                val request = readHeader(upstream)
                assertTrue(request.startsWith("CONNECT example.com:443 "))
                upstream.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charset.forName("UTF-8")))
                upstream.getOutputStream().flush()
                val buf = ByteArray(1024)
                var len = 0
                while (len == 0) {
                    len = upstream.getInputStream().read(buf)
                }
                if (len > 0) {
                    runCatching {
                        upstream.getOutputStream().write(buf, 0, len)
                        upstream.getOutputStream().flush()
                    }
                }
                runCatching { upstream.shutdownOutput() }
            } finally {
                runCatching { upstream.close() }
            }
        }

        val profile = TunnelProfile(
            name = "Local mock proxy",
            protocol = TunnelProtocol.HTTP,
            serverHost = "127.0.0.1",
            serverPort = mockProxy.localPort,
            dpiTweak = com.example.model.DpiTweakSettings(sniHost = "example.com")
        )
        val gateway = HttpConnectSocksGateway(profile, AllowSocketsProtector)
        try {
            val port = gateway.start()
            val client = Socket("127.0.0.1", port)
            try {
                client.soTimeout = 5_000
                val input = client.getInputStream()
                val output = client.getOutputStream()
                output.write(byteArrayOf(5, 1, 0))
                output.flush()
                assertEquals(5, input.read())
                assertEquals(0, input.read())

                val destination = "example.com"
                val hostBytes = destination.toByteArray(Charset.forName("UTF-8"))
                output.write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
                output.write(hostBytes)
                output.write(byteArrayOf(1, -69)) // port 443
                output.flush()

                assertEquals(5, input.read())
                assertEquals(0, input.read())
                repeat(8) { input.read() }

                val payload = "hello-dpi-tunnel".toByteArray(Charset.forName("UTF-8"))
                output.write(payload)
                output.flush()
                client.shutdownOutput()
                val echoed = ByteArray(payload.size)
                var offset = 0
                while (offset < echoed.size) {
                    val count = input.read(echoed, offset, echoed.size - offset)
                    if (count < 0) break
                    offset += count
                }
                assertEquals(payload.size, offset)
                assertTrue(payload.contentEquals(echoed))
            } finally {
                runCatching { client.close() }
            }
            upstreamDone.get(5, TimeUnit.SECONDS)
            assertEquals(1, gateway.acceptedConnectCount)
            assertTrue(gateway.flows.value.single().bidirectionalDataObserved)
        } finally {
            gateway.close()
            mockProxy.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun non2xxProxyResponseIsRejected() {
        val mockProxy = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        val upstreamDone = executor.submit {
            mockProxy.accept().use { upstream ->
                readHeader(upstream)
                upstream.getOutputStream().write(
                    "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n".toByteArray(Charset.forName("UTF-8"))
                )
                upstream.getOutputStream().flush()
            }
        }
        val gateway = HttpConnectSocksGateway(
            httpProfile(mockProxy.localPort),
            AllowSocketsProtector
        )
        try {
            val port = gateway.start()
            val (client, reply) = connectSocks(port, "destination.invalid", 443)
            client.close()
            assertEquals(1, reply)
            upstreamDone.get(5, TimeUnit.SECONDS)
            assertEquals(0, gateway.acceptedConnectCount)
            val rejectedFlow = runBlocking {
                gateway.flows.first { it.singleOrNull()?.closed == true }.single()
            }
            assertEquals(407, rejectedFlow.httpStatusCode)
            assertEquals(false, rejectedFlow.accepted)
        } finally {
            gateway.close()
            mockProxy.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun proxyResponseTimeoutFailsSocksFlow() {
        val mockProxy = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        val upstreamDone = executor.submit {
            mockProxy.accept().use { upstream ->
                readHeader(upstream)
                Thread.sleep(500)
            }
        }
        val gateway = HttpConnectSocksGateway(
            httpProfile(mockProxy.localPort),
            AllowSocketsProtector,
            GatewayTimeouts(upstreamResponseMillis = 100)
        )
        try {
            val port = gateway.start()
            val (client, reply) = connectSocks(port, "destination.invalid", 443)
            client.close()
            assertEquals(1, reply)
            upstreamDone.get(5, TimeUnit.SECONDS)
            assertEquals(0, gateway.acceptedConnectCount)
            assertEquals(com.example.model.HttpConnectFlowStage.FAILED, gateway.flows.value.single().stage)
        } finally {
            gateway.close()
            mockProxy.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun invalidDestinationPortIsRejectedBeforeOpeningProxySocket() {
        val mockProxy = ServerSocket(0)
        val gateway = HttpConnectSocksGateway(
            httpProfile(mockProxy.localPort),
            AllowSocketsProtector
        )
        try {
            val port = gateway.start()
            val (client, reply) = connectSocks(port, "destination.invalid", 0)
            client.close()
            assertEquals(1, reply)
            mockProxy.soTimeout = 200
            val upstreamWasOpened = try {
                mockProxy.accept().use { true }
            } catch (_: SocketTimeoutException) {
                false
            }
            assertFalse(upstreamWasOpened)
        } finally {
            gateway.close()
            mockProxy.close()
        }
    }

    @Test
    fun concurrentFlowsUseIndependentUpstreamConnections() {
        val mockProxy = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        val upstreamPorts = ConcurrentLinkedQueue<Int>()
        val connectRequests = ConcurrentLinkedQueue<String>()
        val upstreamDone = executor.submit {
            repeat(2) {
                mockProxy.accept().use { upstream ->
                    upstreamPorts.add(upstream.port)
                    connectRequests.add(readHeader(upstream).substringBefore("\r\n"))
                    upstream.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    upstream.getOutputStream().flush()
                    val payload = ByteArray(3)
                    val count = upstream.getInputStream().read(payload)
                    if (count > 0) {
                        upstream.getOutputStream().write(payload, 0, count)
                        upstream.getOutputStream().flush()
                    }
                }
            }
        }
        val gateway = HttpConnectSocksGateway(
            httpProfile(mockProxy.localPort),
            AllowSocketsProtector
        )
        try {
            val port = gateway.start()
            for (host in listOf("first.invalid", "second.invalid")) {
                val (client, reply) = connectSocks(port, host, 443)
                assertEquals(0, reply)
                client.getOutputStream().write("req".toByteArray())
                client.getOutputStream().flush()
                client.shutdownOutput()
                val response = ByteArray(3)
                var read = 0
                while (read < response.size) {
                    val count = client.getInputStream().read(response, read, response.size - read)
                    if (count < 0) break
                    read += count
                }
                assertEquals(3, read)
                client.close()
            }
            upstreamDone.get(5, TimeUnit.SECONDS)
            assertEquals(
                setOf("CONNECT first.invalid:443 HTTP/1.1", "CONNECT second.invalid:443 HTTP/1.1"),
                connectRequests.toSet()
            )
            assertEquals(2, upstreamPorts.toSet().size)
            assertEquals(2, gateway.flows.value.count { it.accepted == true })
            assertEquals(2, gateway.flows.value.map { it.id }.toSet().size)
            assertEquals(
                setOf("first.invalid:443", "second.invalid:443"),
                gateway.flows.value.mapNotNull { it.destination }.toSet()
            )
        } finally {
            gateway.close()
            mockProxy.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun recordsSniObservedOnRelayedTlsClientHello() {
        val mockProxy = ServerSocket(0)
        val payload = clientHelloRecord("lionfoxtechhub.net")
        val executor = Executors.newSingleThreadExecutor()
        val upstreamDone = executor.submit {
            mockProxy.accept().use { upstream ->
                readHeader(upstream)
                upstream.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                upstream.getOutputStream().flush()
                val received = ByteArray(payload.size)
                var offset = 0
                while (offset < received.size) {
                    val count = upstream.getInputStream().read(received, offset, received.size - offset)
                    if (count < 0) break
                    offset += count
                }
                assertEquals(payload.size, offset)
                assertTrue(payload.contentEquals(received))
                upstream.getOutputStream().write(payload)
                upstream.getOutputStream().flush()
            }
        }
        val gateway = HttpConnectSocksGateway(
            httpProfile(mockProxy.localPort),
            AllowSocketsProtector
        )
        try {
            val (client, reply) = connectSocks(gateway.start(), "139.84.233.29", 443)
            assertEquals(0, reply)
            client.getOutputStream().write(payload)
            client.getOutputStream().flush()
            client.shutdownOutput()
            while (client.getInputStream().read() >= 0) Unit
            client.close()
            upstreamDone.get(5, TimeUnit.SECONDS)

            val flow = runBlocking {
                gateway.flows.first { records ->
                    records.singleOrNull()?.tlsClientHelloParsed == true
                }.single()
            }
            assertEquals("lionfoxtechhub.net", flow.tlsSniHost)
        } finally {
            gateway.close()
            mockProxy.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun verifiesProxyAuthenticationHeaderAndDomainFronting() {
        val mockProxy = ServerSocket(0)
        val username = java.util.UUID.randomUUID().toString()
        val password = java.util.UUID.randomUUID().toString()
        val authorization = java.util.Base64.getEncoder().withoutPadding()
            .encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
        val executor = Executors.newSingleThreadExecutor()
        val upstreamDone = executor.submit {
            val upstream = mockProxy.accept()
            try {
                upstream.soTimeout = 15_000
                val request = readHeader(upstream)
                assertTrue("Header must contain CONNECT target", request.startsWith("CONNECT target.org:8443 "))
                assertTrue(
                    "Header must include Proxy-Authorization",
                    request.contains("Proxy-Authorization: Basic $authorization")
                )
                assertTrue("Destination must remain the HTTP Host", request.contains("Host: target.org"))
                upstream.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray(Charset.forName("UTF-8")))
                upstream.getOutputStream().flush()
                runCatching { upstream.getInputStream().read() }
            } finally {
                runCatching { upstream.close() }
            }
        }

        val profile = TunnelProfile(
            name = "Auth Proxy Test",
            protocol = TunnelProtocol.HTTP,
            serverHost = "127.0.0.1",
            serverPort = mockProxy.localPort,
            uuidOrPassword = "$username:$password",
            dpiTweak = com.example.model.DpiTweakSettings(sniHost = "bug.domain.com")
        )
        val gateway = HttpConnectSocksGateway(profile, AllowSocketsProtector)
        try {
            val port = gateway.start()
            val client = Socket("127.0.0.1", port)
            try {
                client.soTimeout = 5_000
                val input = client.getInputStream()
                val output = client.getOutputStream()
                output.write(byteArrayOf(5, 1, 0))
                output.flush()
                assertEquals(5, input.read())
                assertEquals(0, input.read())

                val destination = "target.org"
                val hostBytes = destination.toByteArray(Charset.forName("UTF-8"))
                output.write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
                output.write(hostBytes)
                output.write(byteArrayOf((8443 shr 8).toByte(), (8443 and 0xff).toByte()))
                output.flush()

                val b0 = input.read()
                val b1 = input.read()
                println("AUTH TEST SOCKS READ: b0=$b0, b1=$b1")
                assertEquals(5, b0)
                assertEquals(0, b1) // SOCKS_SUCCESS
            } finally {
                runCatching { client.close() }
            }
            upstreamDone.get(5, TimeUnit.SECONDS)
        } finally {
            gateway.close()
            mockProxy.close()
            executor.shutdownNow()
        }
    }

    private fun readHeader(socket: Socket): String {
        val output = ByteArrayOutputStream()
        var matched = 0
        val ending = byteArrayOf(13, 10, 13, 10)
        while (output.size() < 8192) {
            val value = socket.getInputStream().read()
            if (value < 0) break
            output.write(value)
            matched = when (value) {
                (ending[matched].toInt() and 0xff) -> matched + 1
                13 -> 1
                else -> 0
            }
            if (matched == ending.size) return output.toString(Charset.forName("US-ASCII").name())
        }
        throw AssertionError("HTTP request header did not terminate")
    }

    private fun connectSocks(port: Int, host: String, destinationPort: Int): Pair<Socket, Int> {
        val client = Socket("127.0.0.1", port)
        client.soTimeout = 5_000
        val input = client.getInputStream()
        val output = client.getOutputStream()
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        assertEquals(5, input.read())
        assertEquals(0, input.read())

        val hostBytes = host.toByteArray(Charset.forName("UTF-8"))
        output.write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
        output.write(hostBytes)
        output.write(byteArrayOf((destinationPort shr 8).toByte(), destinationPort.toByte()))
        output.flush()
        assertEquals(5, input.read())
        val reply = input.read()
        repeat(8) { input.read() }
        return client to reply
    }

    private fun httpProfile(port: Int) = TunnelProfile(
        name = "Local proxy test",
        protocol = TunnelProtocol.HTTP,
        serverHost = "127.0.0.1",
        serverPort = port
    )

    private fun clientHelloRecord(serverName: String): ByteArray {
        val name = serverName.toByteArray(Charsets.US_ASCII)
        val nameEntry = byteArrayOf(0, (name.size shr 8).toByte(), name.size.toByte()) + name
        val nameList = byteArrayOf((nameEntry.size shr 8).toByte(), nameEntry.size.toByte()) + nameEntry
        val extension = byteArrayOf(0, 0, (nameList.size shr 8).toByte(), nameList.size.toByte()) + nameList
        val body = byteArrayOf(3, 3) + ByteArray(32) + byteArrayOf(0) +
                byteArrayOf(0, 2, 0x13, 0x01, 1, 0, 0, extension.size.toByte()) + extension
        val handshake = byteArrayOf(1, (body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()) + body
        return byteArrayOf(22, 3, 3, (handshake.size shr 8).toByte(), handshake.size.toByte()) + handshake
    }

    private object AllowSocketsProtector : SocketProtector {
        override fun protect(socket: Socket) = true
        override fun protect(socket: DatagramSocket) = true
        override fun protect(socketFd: Int) = true
    }
}
