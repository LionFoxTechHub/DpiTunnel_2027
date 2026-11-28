package com.example.data

import android.content.Context
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.UUID

object TunnelRepository {
    private val _profiles = MutableStateFlow<List<TunnelProfile>>(emptyList())
    val profiles: StateFlow<List<TunnelProfile>> = _profiles.asStateFlow()

    private val _selectedProfile = MutableStateFlow<TunnelProfile?>(null)
    val selectedProfile: StateFlow<TunnelProfile?> = _selectedProfile.asStateFlow()

    private var storageContext: Context? = null

    fun initialize(context: Context) {
        storageContext = context.applicationContext
        loadFromDisk()
    }

    fun selectProfile(profile: TunnelProfile): Boolean {
        val savedProfile = _profiles.value.firstOrNull { it.id == profile.id } ?: return false
        _selectedProfile.value = savedProfile
        persistToDisk()
        return true
    }

    fun addCustomProfile(profile: TunnelProfile): Boolean {
        if (!com.example.tunnel.repository.ConfigurationRepository.validateProfile(profile).isValid) return false
        if (_profiles.value.any { it.id == profile.id }) return false
        _profiles.value = listOf(profile.copy(isCustom = true)) + _profiles.value
        persistToDisk()
        return true
    }

    fun updateProfile(updated: TunnelProfile) {
        if (!com.example.tunnel.repository.ConfigurationRepository.validateProfile(updated).isValid) return
        _profiles.value = _profiles.value.map { if (it.id == updated.id) updated else it }
        if (_selectedProfile.value?.id == updated.id) {
            _selectedProfile.value = updated
        }
        persistToDisk()
    }

    fun deleteProfile(id: String) {
        _profiles.value = _profiles.value.filter { it.id != id }
        if (_selectedProfile.value?.id == id) {
            _selectedProfile.value = null
        }
        persistToDisk()
    }

    fun toggleFavorite(id: String) {
        _profiles.value = _profiles.value.map {
            if (it.id == id) it.copy(isFavorite = !it.isFavorite) else it
        }
        persistToDisk()
    }

    suspend fun pingProfile(profile: TunnelProfile): Int = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        var latency = -1
        try {
            Socket().use { socket ->
                socket.soTimeout = 2500
                socket.connect(InetSocketAddress(profile.serverHost, profile.serverPort), 2500)
                latency = (System.currentTimeMillis() - start).toInt()
            }
        } catch (_: Exception) {
            // Actual measurement: -1 when unreachable
            latency = -1
        }
        updateProfile(profile.copy(pingMs = latency))
        latency
    }

    suspend fun pingAllProfiles(onProgress: (Int, Int) -> Unit) {
        val currentList = _profiles.value
        currentList.forEachIndexed { index, profile ->
            onProgress(index + 1, currentList.size)
            pingProfile(profile)
        }
    }

    private fun persistToDisk() {
        val context = storageContext ?: return
        try {
            val file = File(context.filesDir, "tunnel_profiles.json")
            val array = JSONArray()
            _profiles.value.forEach { profile ->
                val obj = JSONObject(exportConfigToJson(profile))
                obj.put("id", profile.id)
                obj.put("isCustom", profile.isCustom)
                obj.put("isFavorite", profile.isFavorite)
                obj.put("isSelected", _selectedProfile.value?.id == profile.id)
                array.put(obj)
            }
            file.writeText(array.toString(2))
        } catch (_: Exception) {}
    }

    private fun loadFromDisk() {
        val context = storageContext ?: return
        _profiles.value = emptyList()
        _selectedProfile.value = null
        try {
            val file = File(context.filesDir, "tunnel_profiles.json")
            if (!file.exists()) return
            val text = file.readText()
            val array = JSONArray(text)
            val loaded = mutableListOf<TunnelProfile>()
            var selectedId: String? = null
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                if (!obj.optBoolean("isCustom", false)) continue
                val profile = importConfigFromString(obj.toString())
                if (profile != null) {
                    val fullProfile = profile.copy(
                        id = obj.optString("id", profile.id),
                        isCustom = true,
                        isFavorite = obj.optBoolean("isFavorite", false)
                    )
                    if (com.example.tunnel.repository.ConfigurationRepository.validateProfile(fullProfile).isValid) {
                        loaded.add(fullProfile)
                        if (selectedId == null && obj.optBoolean("isSelected", false)) {
                            selectedId = fullProfile.id
                        }
                    }
                }
            }
            _profiles.value = loaded
            _selectedProfile.value = loaded.firstOrNull { it.id == selectedId }
            persistToDisk()
        } catch (_: Exception) {}
    }

    fun importConfigFromString(rawText: String): TunnelProfile? {
        val text = rawText.trim()
        try {
            if (text.startsWith("{") && text.endsWith("}")) {
                val json = JSONObject(text)
                val protocolName = json.optString("protocol", "")
                val protocol = TunnelProtocol.entries.firstOrNull { it.name.equals(protocolName, true) }
                    ?: return null
                if (!json.has("name") || !json.has("serverHost") || !json.has("serverPort")) return null
                if (!protocol.isProductionSupported) return null
                val tcpMode = if (json.has("tcpFragmentMode")) {
                    TcpFragmentMode.entries.firstOrNull {
                        it.name.equals(json.optString("tcpFragmentMode"), ignoreCase = true)
                    } ?: return null
                } else {
                    TcpFragmentMode.NONE
                }

                val profile = TunnelProfile(
                    id = json.optString("id", UUID.randomUUID().toString()),
                    name = json.optString("name", ""),
                    protocol = protocol,
                    serverHost = json.optString("serverHost", ""),
                    serverPort = json.optInt("serverPort", 0),
                    uuidOrPassword = json.optString("uuidOrPassword", ""),
                    countryCode = json.optString("countryCode", ""),
                    cityName = json.optString("cityName", ""),
                    isCustom = true,
                    dpiTweak = DpiTweakSettings(
                        sniHost = json.optString("sniHost", ""),
                        tcpFragmentMode = tcpMode,
                        fragmentDelayMs = json.optLong("fragmentDelayMs", 0L),
                        fakeHttpRequest = json.optBoolean("fakeHttpRequest", false),
                        httpPayload = json.optString("httpPayload", DpiTweakSettings.DEFAULT_PAYLOAD)
                    )
                )
                return profile.takeIf {
                    com.example.tunnel.repository.ConfigurationRepository.validateProfile(it).isValid
                }
            } else if (text.contains("://")) {
                val uri = URI(text)
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme != "http" && scheme != "https") return null
                val host = uri.host ?: return null
                val protocol = TunnelProtocol.HTTP
                val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
                val userInfo = uri.userInfo ?: ""
                val fragment = uri.fragment?.takeIf(String::isNotBlank) ?: host

                val profile = TunnelProfile(
                    id = UUID.randomUUID().toString(),
                    name = fragment,
                    protocol = protocol,
                    serverHost = host,
                    serverPort = port,
                    uuidOrPassword = userInfo,
                    countryCode = "",
                    cityName = "",
                    isCustom = true,
                    dpiTweak = DpiTweakSettings(sniHost = "")
                )
                return profile.takeIf {
                    com.example.tunnel.repository.ConfigurationRepository.validateProfile(it).isValid
                }
            }
        } catch (_: Exception) {
            // failed parsing
        }
        return null
    }

    fun exportConfigToJson(profile: TunnelProfile): String {
        val json = JSONObject()
        json.put("id", profile.id)
        json.put("name", profile.name)
        json.put("protocol", profile.protocol.name)
        json.put("serverHost", profile.serverHost)
        json.put("serverPort", profile.serverPort)
        json.put("uuidOrPassword", profile.uuidOrPassword)
        json.put("countryCode", profile.countryCode)
        json.put("cityName", profile.cityName)
        json.put("sniHost", profile.dpiTweak.sniHost)
        json.put("tcpFragmentMode", profile.dpiTweak.tcpFragmentMode.name)
        json.put("fragmentDelayMs", profile.dpiTweak.fragmentDelayMs)
        json.put("fakeHttpRequest", profile.dpiTweak.fakeHttpRequest)
        json.put("httpPayload", profile.dpiTweak.httpPayload)
        return json.toString(2)
    }
}
