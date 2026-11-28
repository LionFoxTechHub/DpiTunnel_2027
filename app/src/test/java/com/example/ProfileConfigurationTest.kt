package com.example

import android.content.Context
import com.example.data.TunnelRepository
import com.example.model.TunnelProfile
import com.example.model.TunnelProtocol
import com.example.model.DpiTweakSettings
import com.example.tunnel.repository.ConfigurationRepository
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class ProfileConfigurationTest {
    private lateinit var context: Context

    @Before
    fun clearSavedProfiles() {
        context = RuntimeEnvironment.getApplication()
        TunnelRepository.initialize(context)
        TunnelRepository.profiles.value.forEach { TunnelRepository.deleteProfile(it.id) }
        TunnelRepository.initialize(context)
    }

    @Test
    fun startupHasNoProfilesOrImplicitSelection() {
        assertTrue(TunnelRepository.profiles.value.isEmpty())
        assertNull(TunnelRepository.selectedProfile.value)
        assertEquals("", DpiTweakSettings().sniHost)
        assertFalse(DpiTweakSettings().fakeHttpRequest)
    }

    @Test
    fun importedProfileIsPreservedPersistedSelectedAndDeletedExplicitly() {
        val credentials = "${UUID.randomUUID()}:${UUID.randomUUID()}"
        val rawProfile = JSONObject()
            .put("name", "Office proxy")
            .put("protocol", "HTTP")
            .put("serverHost", "proxy.office.example")
            .put("serverPort", 3128)
            .put("uuidOrPassword", credentials)
            .put("countryCode", "GB")
            .put("cityName", "London")
            .put("sniHost", "front.office.example")
            .put("tcpFragmentMode", "DELAYED_SPLIT")
            .put("fragmentDelayMs", 20)
            .put("httpPayload", "CONNECT [host_port] HTTP/1.1[crlf]Host: [host][crlf][crlf]")
            .toString()
        val imported = TunnelRepository.importConfigFromString(
            rawProfile
        )
        assertNotNullProfile(imported)
        val profile = requireNotNull(imported)
        assertEquals("proxy.office.example", profile.serverHost)
        assertEquals(3128, profile.serverPort)
        assertEquals(credentials, profile.uuidOrPassword)
        assertEquals("front.office.example", profile.dpiTweak.sniHost)
        assertTrue(TunnelRepository.addCustomProfile(profile))
        assertNull("Importing must not implicitly select a profile", TunnelRepository.selectedProfile.value)

        assertTrue(TunnelRepository.selectProfile(profile))
        TunnelRepository.initialize(context)
        assertEquals(listOf(profile.id), TunnelRepository.profiles.value.map { it.id })
        assertEquals(profile, TunnelRepository.selectedProfile.value)

        TunnelRepository.updateProfile(profile.copy(name = "Office proxy edited"))
        TunnelRepository.initialize(context)
        assertEquals("Office proxy edited", TunnelRepository.selectedProfile.value?.name)

        TunnelRepository.deleteProfile(profile.id)
        assertTrue(TunnelRepository.profiles.value.isEmpty())
        assertNull("Deleting the selected profile must not select another", TunnelRepository.selectedProfile.value)
        TunnelRepository.initialize(context)
        assertTrue(TunnelRepository.profiles.value.isEmpty())
        assertNull(TunnelRepository.selectedProfile.value)
    }

    @Test
    fun importsUseRealEndpointAndRejectDefaultSubstitution() {
        val httpUri = TunnelRepository.importConfigFromString("http://proxy.example:1234#Imported")
        assertNotNullProfile(httpUri)
        assertEquals("proxy.example", httpUri?.serverHost)
        assertEquals(1234, httpUri?.serverPort)
        assertEquals("", httpUri?.uuidOrPassword)
        assertEquals("", httpUri?.dpiTweak?.sniHost)
        assertNull(
            TunnelRepository.importConfigFromString(
                """{"name":"Missing endpoint","protocol":"HTTP","serverPort":8080}"""
            )
        )
        assertNull(
            TunnelRepository.importConfigFromString(
                """{"name":"Unimplemented","protocol":"VLESS","serverHost":"real.example","serverPort":443}"""
            )
        )
        assertNull(TunnelRepository.importConfigFromString("vless://id@real.example:443"))
        assertTrue(TunnelRepository.profiles.value.isEmpty())
        assertNull(TunnelRepository.selectedProfile.value)
    }

    @Test
    fun validationAllowsOnlyCompleteHttpTweakProfiles() {
        val valid = TunnelProfile(
            name = "User proxy",
            protocol = TunnelProtocol.HTTP,
            serverHost = "proxy.example",
            serverPort = 8080
        )
        assertTrue(ConfigurationRepository.validateProfile(valid).isValid)
        assertFalse(ConfigurationRepository.validateProfile(valid.copy(name = " ")).isValid)
        assertFalse(ConfigurationRepository.validateProfile(valid.copy(serverHost = "")).isValid)
        assertFalse(ConfigurationRepository.validateProfile(valid.copy(serverPort = 0)).isValid)
        assertFalse(
            ConfigurationRepository.validateProfile(valid.copy(protocol = TunnelProtocol.SSH)).isValid
        )
        assertTrue(TunnelRepository.profiles.value.isEmpty())
        assertNull(TunnelRepository.selectedProfile.value)
    }

    private fun assertNotNullProfile(profile: TunnelProfile?) {
        assertTrue("Expected a valid HTTP Tweak import", profile != null)
    }
}
