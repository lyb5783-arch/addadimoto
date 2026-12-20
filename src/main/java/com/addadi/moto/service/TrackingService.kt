package com.addadi.moto.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.addadi.moto.R
import com.addadi.moto.data.Bike
import com.addadi.moto.data.StorageRepository
import com.addadi.moto.data.Trip
import com.addadi.moto.ui.MainActivity
import java.util.Locale

class TrackingService : Service(), LocationListener {

    companion object {
        const val ACTION_START_MANUAL = "com.addadi.moto.ACTION_START_MANUAL"
        const val ACTION_STOP_MANUAL = "com.addadi.moto.ACTION_STOP_MANUAL"
        const val ACTION_ENABLE_AUTO = "com.addadi.moto.ACTION_ENABLE_AUTO"
        const val ACTION_DISABLE_AUTO = "com.addadi.moto.ACTION_DISABLE_AUTO"
        const val ACTION_REFRESH = "com.addadi.moto.ACTION_REFRESH"

        private const val CHANNEL_TRACKING = "addadi_tracking_channel"
        private const val CHANNEL_OIL_ALERT = "addadi_oil_alert_channel"
        private const val NOTIF_ID_TRACKING = 1001
        private const val NOTIF_ID_OIL = 1002

        private const val MAX_ACCURACY_METERS = 35f
        private const val MIN_MOVE_DISTANCE_METERS = 3f
        private const val MIN_MOVING_SPEED_KMH = 3.5f
        private const val AUTO_START_CONFIRM_FIXES = 3
    }

    private lateinit var locationManager: LocationManager
    private lateinit var notificationManager: NotificationManager
    private val handler = Handler(Looper.getMainLooper())

    private var mode: TrackingMode = TrackingMode.IDLE
    private var lastValidLocation: Location? = null
    private var tripStartTimeMs: Long = 0L
    private var lastMovingTimeMs: Long = 0L
    private var tripDistanceMeters: Double = 0.0
    private var maxSpeedKmh: Float = 0f
    private var currentSpeedKmh: Float = 0f
    private var gpsAccuracy: Float = -1f
    private var gpsReady: Boolean = false
    private var fastFixStreak: Int = 0
    private var pendingOdoFlushMeters: Double = 0.0
    private var isLocationListening: Boolean = false
    private var currentGpsIntervalMs: Long = -1L

    private val tickerRunnable = object : Runnable {
        override fun run() {
            if (mode == TrackingMode.RECORDING_MANUAL || mode == TrackingMode.RECORDING_AUTO) {
                val now = System.currentTimeMillis()
                val lastLoc = lastValidLocation
                if (lastLoc != null && (now - lastLoc.time) > 5000L) {
                    currentSpeedKmh = 0f
                }

                if (mode == TrackingMode.RECORDING_AUTO) {
                    val settings = StorageRepository.getSettings(this@TrackingService)
                    val stopDelayMs = settings.autoStopMinutes.coerceAtLeast(1) * 60_000L
                    if ((now - lastMovingTimeMs) >= stopDelayMs) {
                        finishTripAndReturnToStandby()
                        return
                    }
                }

                publishState()
                updateNotification()
            }
            if (mode != TrackingMode.IDLE) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasLocationPermission()) {
            stopEverything()
            return START_NOT_STICKY
        }

        val action = intent?.action
        when (action) {
            ACTION_START_MANUAL -> startManualTrip()
            ACTION_STOP_MANUAL -> stopManualTrip()
            ACTION_ENABLE_AUTO -> enableAutoMode()
            ACTION_DISABLE_AUTO -> disableAutoMode()
            ACTION_REFRESH -> {
                publishState()
                if (mode != TrackingMode.IDLE) updateNotification()
            }
            else -> {
                val settings = StorageRepository.getSettings(this)
                if (settings.autoTrackEnabled) {
                    enableAutoMode()
                } else {
                    stopEverything()
                }
            }
        }
        return START_STICKY
    }

    private fun startManualTrip() {
        if (mode == TrackingMode.RECORDING_AUTO) {
            mode = TrackingMode.RECORDING_MANUAL
        } else if (mode != TrackingMode.RECORDING_MANUAL) {
            resetTripCounters()
            mode = TrackingMode.RECORDING_MANUAL
        }
        startAsForeground()
        requestGpsUpdates(intervalMs = 1000L, minDistance = 0f)
        restartTicker()
        publishState()
        updateNotification()
    }

    private fun stopManualTrip() {
        if (mode == TrackingMode.RECORDING_MANUAL || mode == TrackingMode.RECORDING_AUTO) {
            saveCurrentTrip(isAuto = (mode == TrackingMode.RECORDING_AUTO))
        }
        val settings = StorageRepository.getSettings(this)
        if (settings.autoTrackEnabled) {
            resetTripCounters()
            mode = TrackingMode.STANDBY_AUTO
            requestGpsUpdates(intervalMs = 4000L, minDistance = 5f)
            publishState()
            updateNotification()
        } else {
            stopEverything()
        }
    }

    private fun enableAutoMode() {
        val settings = StorageRepository.getSettings(this)
        settings.autoTrackEnabled = true
        StorageRepository.saveSettings(this, settings)

        if (mode == TrackingMode.IDLE) {
            resetTripCounters()
            mode = TrackingMode.STANDBY_AUTO
            startAsForeground()
            requestGpsUpdates(intervalMs = 4000L, minDistance = 5f)
            restartTicker()
        }
        publishState()
        updateNotification()
    }

    private fun disableAutoMode() {
        val settings = StorageRepository.getSettings(this)
        settings.autoTrackEnabled = false
        StorageRepository.saveSettings(this, settings)

        when (mode) {
            TrackingMode.STANDBY_AUTO -> stopEverything()
            TrackingMode.RECORDING_AUTO -> {
                saveCurrentTrip(isAuto = true)
                stopEverything()
            }
            TrackingMode.RECORDING_MANUAL -> {
                publishState()
                updateNotification()
            }
            TrackingMode.IDLE -> stopEverything()
        }
    }

    private fun finishTripAndReturnToStandby() {
        saveCurrentTrip(isAuto = true)
        resetTripCounters()
        mode = TrackingMode.STANDBY_AUTO
        requestGpsUpdates(intervalMs = 4000L, minDistance = 5f)
        publishState()
        updateNotification()
    }

    private fun resetTripCounters() {
        tripDistanceMeters = 0.0
        maxSpeedKmh = 0f
        currentSpeedKmh = 0f
        tripStartTimeMs = System.currentTimeMillis()
        lastMovingTimeMs = tripStartTimeMs
        lastValidLocation = null
        fastFixStreak = 0
        pendingOdoFlushMeters = 0.0
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID_TRACKING, notification, serviceType)
    }

    private fun requestGpsUpdates(intervalMs: Long, minDistance: Float) {
        if (!hasLocationPermission()) return
        if (isLocationListening && currentGpsIntervalMs == intervalMs) return
        try {
            locationManager.removeUpdates(this)
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    intervalMs,
                    minDistance,
                    this,
                    Looper.getMainLooper()
                )
                isLocationListening = true
                currentGpsIntervalMs = intervalMs
            }
        } catch (_: SecurityException) {
            stopEverything()
        }
    }

    private fun restartTicker() {
        handler.removeCallbacks(tickerRunnable)
        handler.postDelayed(tickerRunnable, 1000L)
    }

    override fun onLocationChanged(location: Location) {
        gpsAccuracy = location.accuracy
        gpsReady = location.accuracy <= MAX_ACCURACY_METERS

        if (!gpsReady) {
            publishState()
            return
        }

        val now = System.currentTimeMillis()
        val prev = lastValidLocation

        var speedKmh = if (location.hasSpeed()) {
            location.speed * 3.6f
        } else if (prev != null) {
            val dtSec = ((location.time - prev.time) / 1000.0).coerceAtLeast(0.5)
            ((prev.distanceTo(location) / dtSec) * 3.6).toFloat()
        } else {
            0f
        }

        if (speedKmh > 220f || speedKmh.isNaN()) {
            return
        }
        if (speedKmh < MIN_MOVING_SPEED_KMH) {
            speedKmh = 0f
        }

        currentSpeedKmh = speedKmh

        if (mode == TrackingMode.STANDBY_AUTO) {
            val settings = StorageRepository.getSettings(this)
            if (speedKmh >= settings.autoStartSpeedKmh) {
                fastFixStreak++
                if (fastFixStreak >= AUTO_START_CONFIRM_FIXES) {
                    resetTripCounters()
                    mode = TrackingMode.RECORDING_AUTO
                    lastValidLocation = location
                    currentSpeedKmh = speedKmh
                    maxSpeedKmh = speedKmh
                    requestGpsUpdates(intervalMs = 1000L, minDistance = 0f)
                    updateNotification()
                }
            } else {
                fastFixStreak = 0
            }
            lastValidLocation = location
            publishState()
            return
        }

        if (mode == TrackingMode.RECORDING_MANUAL || mode == TrackingMode.RECORDING_AUTO) {
            if (speedKmh >= MIN_MOVING_SPEED_KMH) {
                lastMovingTimeMs = now
            }
            if (speedKmh > maxSpeedKmh) {
                maxSpeedKmh = speedKmh
            }

            if (prev != null) {
                val deltaMeters = prev.distanceTo(location).toDouble()
                val dtSec = ((location.time - prev.time) / 1000.0).coerceAtLeast(0.5)
                val impliedSpeedKmh = (deltaMeters / dtSec) * 3.6

                if (deltaMeters >= MIN_MOVE_DISTANCE_METERS && impliedSpeedKmh <= 220.0 && speedKmh >= MIN_MOVING_SPEED_KMH) {
                    tripDistanceMeters += deltaMeters
                    pendingOdoFlushMeters += deltaMeters

                    if (pendingOdoFlushMeters >= 25.0) {
                        flushOdometer()
                    }
                }
            }

            lastValidLocation = location
            publishState()
            updateNotification()
        }
    }

    @Deprecated("Deprecated in Android API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && mode != TrackingMode.IDLE) {
            val interval = if (mode == TrackingMode.STANDBY_AUTO) 4000L else 1000L
            val minDist = if (mode == TrackingMode.STANDBY_AUTO) 5f else 0f
            currentGpsIntervalMs = -1L
            requestGpsUpdates(interval, minDist)
        }
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            gpsReady = false
            currentSpeedKmh = 0f
            publishState()
        }
    }

    private fun flushOdometer() {
        if (pendingOdoFlushMeters <= 0.0) return
        val delta = pendingOdoFlushMeters
        pendingOdoFlushMeters = 0.0
        val updatedBike = StorageRepository.addDistanceToActiveBike(this, delta)
        checkOilChangeAlert(updatedBike)
    }

    private fun checkOilChangeAlert(bike: Bike) {
        if (!bike.oilChangeEnabled || bike.oilAlertNotified) return
        val oilKm = bike.oilDistanceMeters / 1000.0
        if (oilKm >= bike.oilChangeIntervalKm) {
            StorageRepository.markOilAlertNotified(this, bike.id)
            showOilAlertNotification(bike.name, bike.oilChangeIntervalKm)
        }
    }

    private fun saveCurrentTrip(isAuto: Boolean) {
        flushOdometer()
        val minSaveMeters = if (isAuto) 100.0 else 30.0
        if (tripDistanceMeters < minSaveMeters) return

        val now = System.currentTimeMillis()
        val durationSec = ((now - tripStartTimeMs) / 1000L).coerceAtLeast(1L)
        val avgSpeed = ((tripDistanceMeters / 1000.0) / (durationSec / 3600.0)).toFloat()
        val bike = StorageRepository.getActiveBike(this)

        val trip = Trip(
            bikeId = bike.id,
            bikeName = bike.name,
            startTimeMs = tripStartTimeMs,
            endTimeMs = now,
            distanceMeters = tripDistanceMeters,
            maxSpeedKmh = maxSpeedKmh,
            avgSpeedKmh = avgSpeed.coerceAtMost(maxSpeedKmh.coerceAtLeast(avgSpeed)),
            isAuto = isAuto
        )
        StorageRepository.saveTrip(this, trip)
    }

    private fun publishState() {
        val durationSec = if (mode == TrackingMode.RECORDING_MANUAL || mode == TrackingMode.RECORDING_AUTO) {
            ((System.currentTimeMillis() - tripStartTimeMs) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        val avgKmh = if (durationSec > 3L && tripDistanceMeters > 10.0) {
            ((tripDistanceMeters / 1000.0) / (durationSec / 3600.0)).toFloat()
        } else {
            0f
        }

        TrackingState.update(
            TrackingSnapshot(
                mode = mode,
                currentSpeedKmh = currentSpeedKmh,
                tripDistanceMeters = tripDistanceMeters,
                maxSpeedKmh = maxSpeedKmh,
                avgSpeedKmh = avgKmh,
                tripDurationSec = durationSec,
                gpsAccuracyMeters = gpsAccuracy,
                gpsReady = gpsReady
            )
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bike = StorageRepository.getActiveBike(this)
        val odoKm = (bike.totalDistanceMeters + pendingOdoFlushMeters) / 1000.0
        val tripKm = tripDistanceMeters / 1000.0

        val title: String
        val text: String
        when (mode) {
            TrackingMode.RECORDING_MANUAL, TrackingMode.RECORDING_AUTO -> {
                title = "${bike.name} • ${currentSpeedKmh.toInt()} كم/س"
                text = String.format(Locale.US, "الرحلة: %.2f كم | الكلي: %.1f كم", tripKm, odoKm)
            }
            TrackingMode.STANDBY_AUTO -> {
                title = "${bike.name} • التتبع التلقائي جاهز"
                text = String.format(Locale.US, "العداد الكلي: %.1f كم (بانتظار الحركة)", odoKm)
            }
            TrackingMode.IDLE -> {
                title = getString(R.string.app_name)
                text = "متوقف"
            }
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_speed)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(contentPendingIntent)

        if (mode == TrackingMode.RECORDING_MANUAL || mode == TrackingMode.RECORDING_AUTO) {
            val stopIntent = Intent(this, TrackingService::class.java).apply {
                action = ACTION_STOP_MANUAL
            }
            val stopPending = PendingIntent.getService(
                this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "إيقاف وحفظ", stopPending)
        }

        return builder.build()
    }

    private fun updateNotification() {
        notificationManager.notify(NOTIF_ID_TRACKING, buildNotification())
    }

    private fun showOilAlertNotification(bikeName: String, intervalKm: Double) {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 2, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_OIL_ALERT)
            .setSmallIcon(R.drawable.ic_speed)
            .setContentTitle("تنبيه تبديل الدهن • $bikeName")
            .setContentText("وصلت الدراجة لمسافة ${intervalKm.toInt()} كم، حان موعد تبديل الدهن.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        notificationManager.notify(NOTIF_ID_OIL, notif)
    }

    private fun createNotificationChannels() {
        val trackChannel = NotificationChannel(
            CHANNEL_TRACKING,
            "تتبع العداد بالخلفية",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "يعرض السرعة والمسافة أثناء تشغيل العداد بالخلفية"
            setShowBadge(false)
        }

        val oilChannel = NotificationChannel(
            CHANNEL_OIL_ALERT,
            "تنبيهات تبديل الدهن",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "ينبهك عند الوصول لمسافة تبديل دهن الدراجة"
        }

        notificationManager.createNotificationChannel(trackChannel)
        notificationManager.createNotificationChannel(oilChannel)
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun stopEverything() {
        handler.removeCallbacks(tickerRunnable)
        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {}
        isLocationListening = false
        currentGpsIntervalMs = -1L
        mode = TrackingMode.IDLE
        resetTripCounters()
        publishState()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickerRunnable)
        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {}
        flushOdometer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
