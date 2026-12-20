package com.addadi.moto.service

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

enum class TrackingMode {
    IDLE,
    STANDBY_AUTO,
    RECORDING_MANUAL,
    RECORDING_AUTO
}

data class TrackingSnapshot(
    val mode: TrackingMode = TrackingMode.IDLE,
    val currentSpeedKmh: Float = 0f,
    val tripDistanceMeters: Double = 0.0,
    val maxSpeedKmh: Float = 0f,
    val avgSpeedKmh: Float = 0f,
    val tripDurationSec: Long = 0L,
    val gpsAccuracyMeters: Float = -1f,
    val gpsReady: Boolean = false
)

object TrackingState {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(TrackingSnapshot) -> Unit>()

    @Volatile
    var current: TrackingSnapshot = TrackingSnapshot()
        private set

    fun update(snapshot: TrackingSnapshot) {
        current = snapshot
        mainHandler.post {
            for (listener in listeners) {
                listener(snapshot)
            }
        }
    }

    fun addListener(listener: (TrackingSnapshot) -> Unit) {
        listeners.add(listener)
        listener(current)
    }

    fun removeListener(listener: (TrackingSnapshot) -> Unit) {
        listeners.remove(listener)
    }
}
