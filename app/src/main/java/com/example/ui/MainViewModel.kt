package com.example.ui

import android.content.Context
import android.net.VpnService
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.TunnelRepository
import com.example.engine.DpiObfuscationEngine
import com.example.engine.DpiProbeResult
import com.example.model.*
import com.example.service.DpiVpnService
import com.example.tunnel.repository.ConfigurationRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class AppTab(val label: String) {
    HOME("Tunnel"),
    CONFIGS("Configs"),
    TWEAKS("DPI Tweaks"),
    LOGS("Logs"),
    SETTINGS("Settings")
}

class MainViewModel : ViewModel() {

    val vpnState: StateFlow<VpnState> = DpiVpnService.vpnState
    val profiles: StateFlow<List<TunnelProfile>> = TunnelRepository.profiles
    val selectedProfile: StateFlow<TunnelProfile?> = TunnelRepository.selectedProfile

    private val _currentTab = MutableStateFlow(AppTab.HOME)
    val currentTab: StateFlow<AppTab> = _currentTab.asStateFlow()

    private val _protocolFilter = MutableStateFlow<TunnelProtocol?>(null)
    val protocolFilter: StateFlow<TunnelProtocol?> = _protocolFilter.asStateFlow()

    // DPI Probe State
    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _probeProgressText = MutableStateFlow("")
    val probeProgressText: StateFlow<String> = _probeProgressText.asStateFlow()

    private val _probeResult = MutableStateFlow<DpiProbeResult?>(null)
    val probeResult: StateFlow<DpiProbeResult?> = _probeResult.asStateFlow()

    // Ping All State
    private val _isPingingAll = MutableStateFlow(false)
    val isPingingAll: StateFlow<Boolean> = _isPingingAll.asStateFlow()

    private val _pingProgress = MutableStateFlow("")
    val pingProgress: StateFlow<String> = _pingProgress.asStateFlow()

    // Dialogs State
    var showImportDialog = MutableStateFlow(false)
    var showAddConfigDialog = MutableStateFlow(false)
    var editingProfile = MutableStateFlow<TunnelProfile?>(null)

    // User Preferences
    val killSwitchEnabled = MutableStateFlow(false)
    val mtuSize = MutableStateFlow(1400)
    val autoReconnect = MutableStateFlow(true)
    val dnsFallback = MutableStateFlow("")

    fun setTab(tab: AppTab) {
        _currentTab.value = tab
    }

    fun setProtocolFilter(protocol: TunnelProtocol?) {
        _protocolFilter.value = protocol
    }

    fun selectProfile(profile: TunnelProfile): Boolean {
        return TunnelRepository.selectProfile(profile)
    }

    fun toggleVpn(context: Context, prepareVpnLauncher: () -> Unit) {
        val currentState = vpnState.value
        if (currentState.isConnected || currentState.isTransitioning) {
            DpiVpnService.stop(context)
        } else {
            val profile = selectedProfile.value
            if (profile == null) {
                android.widget.Toast.makeText(context, "Import or create an HTTP Tweak profile first", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            val validation = ConfigurationRepository.validateProfile(profile)
            if (!validation.isValid) {
                android.widget.Toast.makeText(
                    context,
                    validation.errorMessage ?: "Invalid HTTP Tweak profile",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return
            }
            val vpnIntent = VpnService.prepare(context)
            if (vpnIntent != null) {
                // Requires system prompt for VPN authorization
                prepareVpnLauncher()
            } else {
                startVpn(context)
            }
        }
    }

    fun startVpn(context: Context) {
        selectedProfile.value?.let { profile ->
            val validation = ConfigurationRepository.validateProfile(profile)
            if (validation.isValid) {
                DpiVpnService.start(context, profile)
            } else {
                android.widget.Toast.makeText(
                    context,
                    validation.errorMessage ?: "Invalid HTTP Tweak profile",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun pingSelectedProfile() {
        viewModelScope.launch {
            val profile = selectedProfile.value ?: return@launch
            TunnelRepository.pingProfile(profile)
        }
    }

    fun pingAllProfiles() {
        if (_isPingingAll.value) return
        viewModelScope.launch {
            _isPingingAll.value = true
            TunnelRepository.pingAllProfiles { current, total ->
                _pingProgress.value = "Pinging servers: $current / $total"
            }
            _isPingingAll.value = false
            _pingProgress.value = ""
        }
    }

    fun runDpiProbe(targetHost: String? = null) {
        if (_isProbing.value) return
        viewModelScope.launch {
            _isProbing.value = true
            _probeResult.value = null
            val profile = selectedProfile.value ?: run {
                _isProbing.value = false
                return@launch
            }
            val host = targetHost ?: profile.serverHost
            val result = DpiObfuscationEngine.runDpiProbe(
                targetHost = host,
                targetPort = profile.serverPort,
                tweak = profile.dpiTweak
            ) { progress ->
                _probeProgressText.value = progress
            }
            _probeResult.value = result
            _isProbing.value = false
        }
    }

    fun importConfig(text: String): Boolean {
        val imported = TunnelRepository.importConfigFromString(text) ?: return false
        return TunnelRepository.addCustomProfile(imported)
    }

    fun saveProfile(profile: TunnelProfile): Result<Unit> {
        val validation = ConfigurationRepository.validateProfile(profile)
        if (!validation.isValid) {
            return Result.failure(IllegalArgumentException(validation.errorMessage))
        }
        if (profiles.value.any { it.id == profile.id }) {
            TunnelRepository.updateProfile(profile)
        } else {
            if (!TunnelRepository.addCustomProfile(profile)) {
                return Result.failure(IllegalArgumentException("Profile could not be saved"))
            }
        }
        return Result.success(Unit)
    }

    fun deleteProfile(id: String) {
        TunnelRepository.deleteProfile(id)
    }

    fun updateDpiTweak(newTweak: DpiTweakSettings) {
        val current = selectedProfile.value ?: return
        val updated = current.copy(dpiTweak = newTweak)
        TunnelRepository.updateProfile(updated)
    }

    fun clearLogs() {
        DpiVpnService.clearLogs()
    }
}
