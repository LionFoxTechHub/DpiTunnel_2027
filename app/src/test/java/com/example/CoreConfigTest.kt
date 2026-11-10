package com.example

import com.example.model.TunnelProtocol
import com.example.tunnel.adapters.EngineRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreConfigTest {
    @Test
    fun onlyTheNativeHttpPathIsAdvertisedAsAvailable() {
        val available = EngineRegistry.getAllEngines().flatMap { it.supportedProtocols }.toSet()
        val phase1Protocols = TunnelProtocol.entries.filter { it.phaseStatus.isPhase1Active }.toSet()
        assertEquals(phase1Protocols, available)
        TunnelProtocol.entries.filter { !it.phaseStatus.isPhase1Active }.forEach { protocol ->
            assertNull("$protocol must fail closed until a real core is added", EngineRegistry.getEngineForProtocol(protocol))
        }
        assertTrue(EngineRegistry.getEngineForProtocol(TunnelProtocol.HTTP) != null)
    }
}
