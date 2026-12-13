package com.custom.autosoundwatch

import android.util.Log
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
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
                "WATCH_IDLE" -> PhoneStateCoordinator.markWatchIdle(this)
                "SENSOR_UNAVAILABLE" -> PhoneStateCoordinator.markWatchIssue(this, "sensor")
                "PERMISSION_REQUIRED" -> PhoneStateCoordinator.markWatchIssue(this, "permission")
                "START_FROM_WATCH" -> PhoneStateCoordinator.markWatchIssue(this, "launch")
                "START_FAILED" -> PhoneStateCoordinator.markWatchIssue(this, "start_failed")
            }
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        try {
            for (event in dataEvents) {
                if (event.type != DataEvent.TYPE_CHANGED ||
                    event.dataItem.uri.path != PhonePrefs.PATH_WATCH_STATE_SNAPSHOT
                ) continue

                val map = DataMapItem.fromDataItem(event.dataItem).dataMap
                val state = map.getString("state") ?: continue
                val monitoring = map.getBoolean("monitoring", false)
                val updatedAt = map.getLong("updated_at", 0L)
                PhoneStateCoordinator.receiveWatchSnapshot(this, state, monitoring, updatedAt)
            }
        } catch (error: RuntimeException) {
            Log.w("AutoSoundWatch", "Could not process watch state snapshot", error)
        } finally {
            dataEvents.release()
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
