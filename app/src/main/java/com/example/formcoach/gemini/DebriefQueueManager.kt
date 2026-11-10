package com.example.formcoach.gemini

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.formcoach.core.config.UploadPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UploadGateDecision {
    PROCEED_NOW,
    QUEUE_FOR_NETWORK,
    ASK_USER_CONFIRMATION,
    SKIP_RULES_ONLY
}

data class NetworkStatusSnapshot(
    val hasInternet: Boolean = true,
    val isUnmeteredWifi: Boolean = true
)

interface NetworkStatusProvider {
    val statusFlow: StateFlow<NetworkStatusSnapshot>
    fun currentStatus(): NetworkStatusSnapshot
}

class AndroidNetworkStatusProvider(context: Context) : NetworkStatusProvider {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _statusFlow = MutableStateFlow(queryActiveNetwork())
    override val statusFlow: StateFlow<NetworkStatusSnapshot> = _statusFlow.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _statusFlow.value = queryActiveNetwork()
        }

        override fun onLost(network: Network) {
            _statusFlow.value = queryActiveNetwork()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            _statusFlow.value = queryActiveNetwork()
        }
    }

    init {
        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager?.registerNetworkCallback(req, callback)
        }
    }

    override fun currentStatus(): NetworkStatusSnapshot {
        val snap = queryActiveNetwork()
        _statusFlow.value = snap
        return snap
    }

    private fun queryActiveNetwork(): NetworkStatusSnapshot {
        val cm = connectivityManager ?: return NetworkStatusSnapshot(hasInternet = false, isUnmeteredWifi = false)
        return try {
            val net = cm.activeNetwork ?: return NetworkStatusSnapshot(hasInternet = false, isUnmeteredWifi = false)
            val caps = cm.getNetworkCapabilities(net)
                ?: return NetworkStatusSnapshot(hasInternet = false, isUnmeteredWifi = false)
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isWifiOrUnmetered = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            NetworkStatusSnapshot(hasInternet = hasInternet, isUnmeteredWifi = hasInternet && isWifiOrUnmetered)
        } catch (_: Exception) {
            NetworkStatusSnapshot(hasInternet = false, isUnmeteredWifi = false)
        }
    }
}

class FakeNetworkStatusProvider(
    initial: NetworkStatusSnapshot = NetworkStatusSnapshot(hasInternet = true, isUnmeteredWifi = true)
) : NetworkStatusProvider {
    private val _statusFlow = MutableStateFlow(initial)
    override val statusFlow: StateFlow<NetworkStatusSnapshot> = _statusFlow.asStateFlow()

    override fun currentStatus(): NetworkStatusSnapshot = _statusFlow.value

    fun update(hasInternet: Boolean, isUnmeteredWifi: Boolean) {
        _statusFlow.value = NetworkStatusSnapshot(hasInternet = hasInternet, isUnmeteredWifi = isUnmeteredWifi)
    }
}

/**
 * GEM-1: Evaluates whether a finished set should upload to Gemini immediately, prompt the user,
 * queue until Wi-Fi/connectivity returns, or stay rules-only.
 */
object DebriefUploadGate {

    fun evaluate(
        policy: UploadPolicy,
        hasApiKey: Boolean,
        network: NetworkStatusSnapshot,
        userApprovedThisSet: Boolean = false
    ): UploadGateDecision {
        if (!hasApiKey) {
            return UploadGateDecision.SKIP_RULES_ONLY
        }
        return when (policy) {
            UploadPolicy.NEVER -> UploadGateDecision.SKIP_RULES_ONLY
            UploadPolicy.WIFI_ONLY -> {
                if (network.isUnmeteredWifi) UploadGateDecision.PROCEED_NOW else UploadGateDecision.QUEUE_FOR_NETWORK
            }
            UploadPolicy.ANY_NETWORK -> {
                if (network.hasInternet) UploadGateDecision.PROCEED_NOW else UploadGateDecision.QUEUE_FOR_NETWORK
            }
            UploadPolicy.ASK_EVERY_TIME -> {
                if (!userApprovedThisSet) {
                    UploadGateDecision.ASK_USER_CONFIRMATION
                } else if (network.hasInternet) {
                    UploadGateDecision.PROCEED_NOW
                } else {
                    UploadGateDecision.QUEUE_FOR_NETWORK
                }
            }
        }
    }
}
