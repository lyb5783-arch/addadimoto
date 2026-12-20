package com.addadi.moto.data

import java.util.UUID

data class Bike(
    val id: String = UUID.randomUUID().toString(),
    var name: String = "دراجتي",
    var totalDistanceMeters: Double = 0.0,
    var oilChangeEnabled: Boolean = true,
    var oilChangeIntervalKm: Double = 1000.0,
    var oilDistanceMeters: Double = 0.0,
    var oilAlertNotified: Boolean = false
)

data class Trip(
    val id: String = UUID.randomUUID().toString(),
    val bikeId: String,
    val bikeName: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val distanceMeters: Double,
    val maxSpeedKmh: Float,
    val avgSpeedKmh: Float,
    val isAuto: Boolean
)

data class AppSettings(
    var activeBikeId: String = "",
    var autoTrackEnabled: Boolean = false,
    var autoStartSpeedKmh: Float = 12f,
    var autoStopMinutes: Int = 3
)
