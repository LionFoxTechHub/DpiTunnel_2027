package com.example

import com.example.tunnel.nativecore.HevSocksConfigBuilder
import org.junit.Assert.assertTrue
import org.junit.Test

class HevSocksConfigBuilderTest {
    @Test
    fun emitsPinnedHevYamlSchemaWithLoopbackSocksEndpoint() {
        val yaml = HevSocksConfigBuilder.build(mtu = 1400, socksPort = 43210)

        assertTrue(yaml.contains("tunnel:"))
        assertTrue(yaml.contains("  mtu: 1400"))
        assertTrue(yaml.contains("socks5:"))
        assertTrue(yaml.contains("  port: 43210"))
        assertTrue(yaml.contains("  address: 127.0.0.1"))
        assertTrue(yaml.contains("  udp: 'udp'"))
        assertTrue(yaml.contains("mapdns:"))
        assertTrue(yaml.contains("  address: 198.18.0.2"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidSocksPort() {
        HevSocksConfigBuilder.build(mtu = 1400, socksPort = 0)
    }
}
