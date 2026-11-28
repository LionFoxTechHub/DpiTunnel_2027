package com.example

import com.example.engine.DpiObfuscationEngine
import com.example.model.DpiTweakSettings
import com.example.model.TcpFragmentMode
import com.example.model.TunnelProtocol
import org.junit.Assert.*
import org.junit.Test

class DpiObfuscationEngineTest {

    @Test
    fun testPayloadExpansionTokens() {
        val template = "CONNECT [host_port] HTTP/1.1[crlf]Host: [host][crlf]User-Agent: [ua][crlf]Key: [raw][crlf][crlf]"
        val expanded = DpiObfuscationEngine.expandPayload(
            payloadTemplate = template,
            targetHost = "destination.example",
            targetPort = 443,
            userAgent = "DpiClient/1.0"
        )

        assertTrue("Expanded payload should contain target host", expanded.contains("Host: destination.example"))
        assertTrue("Expanded payload should contain host_port", expanded.contains("CONNECT destination.example:443 HTTP/1.1"))
        assertTrue("Expanded payload should contain User-Agent", expanded.contains("User-Agent: DpiClient/1.0"))
        assertTrue("Expanded payload should substitute [crlf] with CRLF", expanded.contains("\r\n"))
        val nonce = expanded.substringAfter("Key: ").substringBefore("\r\n")
        assertEquals(16, java.util.Base64.getDecoder().decode(nonce).size)
        assertNotEquals("dGhlIHNhbXBsZSBub25jZQ==", nonce)
    }

    @Test
    fun testFragmentationPlanCalculation() {
        val plan = DpiObfuscationEngine.calculateFragmentationPlan(
            sniDomain = "fronting.example",
            mode = TcpFragmentMode.SPLIT_AT_SNI,
            delayMs = 15L
        )

        assertEquals(TcpFragmentMode.SPLIT_AT_SNI, plan.mode)
        assertTrue("Split offset should be greater than 0", plan.splitOffset > 0)
        assertEquals("Chunks count should be 2 for split mode", 2, plan.chunkSizes.size)
        assertEquals("Total bytes in chunks should match record size", 517, plan.chunkSizes.sum())
    }

    @Test
    fun onlyHttpTweakIsProductionSelectable() {
        assertEquals(listOf(TunnelProtocol.HTTP), TunnelProtocol.productionProtocols)
        assertTrue(TunnelProtocol.HTTP.isProductionSupported)
        TunnelProtocol.entries.filterNot { it == TunnelProtocol.HTTP }.forEach {
            assertFalse("$it must not be selectable for Phase 1", it.isProductionSupported)
        }
    }
}
