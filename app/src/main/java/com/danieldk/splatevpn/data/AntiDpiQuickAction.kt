package com.danieldk.splatevpn.data

internal enum class AntiDpiAction {
    HIDDEN, SETUP, NETWORK_ACCESS, WIFI, WIRELESS, PICK_DEVICE, RECONNECT, ROOT, BUSY, READY, ACTIVE
}

internal val ChainProxyMode.showHomeAntiDpi: Boolean
    get() = this == ChainProxyMode.IGARECK

internal fun antiDpiAction(mode: ChainProxyMode, engine: HybridBypassEngine, status: IgareckRuntime.Status,
                           operationRunning: Boolean = false): AntiDpiAction {
    if (!mode.showHomeAntiDpi) return AntiDpiAction.HIDDEN
    if (operationRunning || status.activationBusy || status.rootActivating) return AntiDpiAction.BUSY
    if (!status.networkPermission) return AntiDpiAction.NETWORK_ACCESS
    if (status.activeEngine == engine) return AntiDpiAction.ACTIVE
    val ready = when (engine) {
        HybridBypassEngine.ROOT_NFQWS2 -> status.rootActivated
        HybridBypassEngine.ADB_NFQWS2 -> status.activated
        HybridBypassEngine.SOCKET_ZERO_ROOT -> true
        HybridBypassEngine.AUTO -> false
    }
    return when {
        ready -> AntiDpiAction.READY
        engine == HybridBypassEngine.ROOT_NFQWS2 -> AntiDpiAction.ROOT
        !status.paired || status.pairingRequired || status.awaitingUsb -> AntiDpiAction.SETUP
        !status.wifiConnected -> AntiDpiAction.WIFI
        status.wirelessEnabled == 0 && !status.wirelessCanEnable -> AntiDpiAction.WIRELESS
        status.adbLocalNetworkDenied && status.connectPort == 0 && status.configuredConnectPort == 0 &&
            status.adbPickerAvailable -> AntiDpiAction.PICK_DEVICE
        else -> AntiDpiAction.RECONNECT
    }
}
