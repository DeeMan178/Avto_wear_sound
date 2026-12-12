package com.custom.autosoundwatch

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.WearableListenerService

class WatchStateListenerService : WearableListenerService() {
    override fun onMessageReceived(messageEvent: MessageEvent) {
        val payload = messageEvent.data.toString(Charsets.UTF_8)
        when (messageEvent.path) {
            PhonePrefs.PATH_WATCH_STATE -> when (payload) {
                PhonePrefs.STATE_ON_WRIST,
                PhonePrefs.STATE_OFF_WRIST -> PhoneStateCoordinator.receiveWatchState(this, payload)

                "MONITORING_STARTED" -> PhoneStateCoordinator.markWatchRunning(this)
                "MONITORING_STOPPED" -> PhoneStateCoordinator.handleWatchStopped(this)
                "PERMISSION_REQUIRED" -> {
                    PhonePrefs.preferences(this).edit()
                        .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                        .apply()
                    PhonePrefs.notifyUi(this)
                }
            }
        }
    }

    override fun onPeerConnected(node: Node) {
        super.onPeerConnected(node)
        PhoneStateCoordinator.handlePeerConnected(this, node)
    }

    override fun onPeerDisconnected(node: Node) {
        super.onPeerDisconnected(node)
        PhoneStateCoordinator.handlePeerDisconnected(this)
    }
}
