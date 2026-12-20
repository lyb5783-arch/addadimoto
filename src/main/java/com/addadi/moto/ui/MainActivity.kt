package com.addadi.moto.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.addadi.moto.R
import com.addadi.moto.data.Bike
import com.addadi.moto.data.StorageRepository
import com.addadi.moto.databinding.ActivityMainBinding
import com.addadi.moto.service.TrackingMode
import com.addadi.moto.service.TrackingService
import com.addadi.moto.service.TrackingSnapshot
import com.addadi.moto.service.TrackingState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var pendingActionAfterPermission: (() -> Unit)? = null
    private var suppressSwitchCallback = false

    private val stateListener: (TrackingSnapshot) -> Unit = { snapshot ->
        renderSnapshot(snapshot)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            hasFineLocation()
        if (fineGranted) {
            val action = pendingActionAfterPermission
            pendingActionAfterPermission = null
            action?.invoke()
        } else {
            Toast.makeText(this, "يجب منح إذن الموقع لعمل العداد", Toast.LENGTH_LONG).show()
            syncSwitchWithSettings()
        }
    }

    private val bgPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                this,
                "يفضّل اختيار (السماح طوال الوقت) للموقع لضمان عمل التتبع التلقائي والشاشة مغلقة",
                Toast.LENGTH_LONG
            ).show()
        }
        sendServiceAction(TrackingService.ACTION_ENABLE_AUTO)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClicks()
        syncSwitchWithSettings()
        refreshBikeUI()

        val settings = StorageRepository.getSettings(this)
        if (settings.autoTrackEnabled && hasFineLocation() && TrackingState.current.mode == TrackingMode.IDLE) {
            sendServiceAction(TrackingService.ACTION_ENABLE_AUTO)
        }
    }

    override fun onStart() {
        super.onStart()
        TrackingState.addListener(stateListener)
        refreshBikeUI()
        syncSwitchWithSettings()
    }

    override fun onStop() {
        super.onStop()
        TrackingState.removeListener(stateListener)
    }

    private fun setupClicks() {
        binding.btnStartStop.setOnClickListener {
            val mode = TrackingState.current.mode
            if (mode == TrackingMode.RECORDING_MANUAL || mode == TrackingMode.RECORDING_AUTO) {
                sendServiceAction(TrackingService.ACTION_STOP_MANUAL)
            } else {
                ensureLocationEnabledAndPermissions {
                    sendServiceAction(TrackingService.ACTION_START_MANUAL)
                }
            }
        }

        binding.switchAutoTrack.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallback) return@setOnCheckedChangeListener
            if (isChecked) {
                ensureLocationEnabledAndPermissions {
                    requestBackgroundLocationIfNeeded()
                }
            } else {
                sendServiceAction(TrackingService.ACTION_DISABLE_AUTO)
            }
        }

        binding.btnBikeSelector.setOnClickListener {
            showBikeGarageDialog()
        }

        binding.btnHistory.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }

        binding.cardOdometer.setOnClickListener {
            showQuickEditOdometerDialog()
        }

        binding.btnOilReset.setOnClickListener {
            val bike = StorageRepository.getActiveBike(this)
            MaterialAlertDialogBuilder(this)
                .setTitle("تصفير عداد تبديل الدهن")
                .setMessage("هل قمت بتبديل دهن (${bike.name}) وتريد تصفير عداد الدهن الآن؟")
                .setPositiveButton("نعم، صفّر") { _, _ ->
                    StorageRepository.resetOilCounter(this, bike.id)
                    refreshBikeUI()
                    Toast.makeText(this, "تم تصفير عداد الدهن بنجاح", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
    }

    private fun renderSnapshot(snapshot: TrackingSnapshot) {
        binding.tvSpeedValue.text = snapshot.currentSpeedKmh.toInt().toString()
        binding.tvTripDistance.text = String.format(Locale.US, "%.2f كم", snapshot.tripDistanceMeters / 1000.0)
        binding.tvMaxSpeed.text = "${snapshot.maxSpeedKmh.toInt()} كم/س"
        binding.tvAvgSpeed.text = "${snapshot.avgSpeedKmh.toInt()} كم/س"
        binding.tvDuration.text = formatDuration(snapshot.tripDurationSec)

        when (snapshot.mode) {
            TrackingMode.IDLE -> {
                binding.tvStatusBadge.text = "متوقف"
                binding.tvStatusBadge.setTextColor(getColor(R.color.text_secondary))
                binding.btnStartStop.text = getString(R.string.btn_start_trip)
                binding.btnStartStop.setBackgroundResource(R.drawable.bg_btn_primary)
                binding.btnStartStop.setTextColor(getColor(R.color.accent_black))
            }
            TrackingMode.STANDBY_AUTO -> {
                binding.tvStatusBadge.text = "تتبع تلقائي • بانتظار الحركة"
                binding.tvStatusBadge.setTextColor(getColor(R.color.status_standby))
                binding.btnStartStop.text = getString(R.string.btn_start_trip)
                binding.btnStartStop.setBackgroundResource(R.drawable.bg_btn_primary)
                binding.btnStartStop.setTextColor(getColor(R.color.accent_black))
            }
            TrackingMode.RECORDING_MANUAL -> {
                binding.tvStatusBadge.text = "● قيد التسجيل (يدوي)"
                binding.tvStatusBadge.setTextColor(getColor(R.color.status_active))
                binding.btnStartStop.text = getString(R.string.btn_stop_trip)
                binding.btnStartStop.setBackgroundResource(R.drawable.bg_btn_outlined)
                binding.btnStartStop.setTextColor(getColor(R.color.accent_white))
            }
            TrackingMode.RECORDING_AUTO -> {
                binding.tvStatusBadge.text = "● قيد التسجيل (تلقائي)"
                binding.tvStatusBadge.setTextColor(getColor(R.color.status_active))
                binding.btnStartStop.text = getString(R.string.btn_stop_trip)
                binding.btnStartStop.setBackgroundResource(R.drawable.bg_btn_outlined)
                binding.btnStartStop.setTextColor(getColor(R.color.accent_white))
            }
        }

        binding.tvGpsStatus.text = when {
            snapshot.mode == TrackingMode.IDLE -> "GPS: في وضع السكون"
            snapshot.gpsReady -> "GPS: دقيق (${snapshot.gpsAccuracyMeters.toInt()}م)"
            else -> "GPS: جاري البحث عن إشارة..."
        }

        refreshBikeUI()
    }

    private fun refreshBikeUI() {
        val bike = StorageRepository.getActiveBike(this)
        val settings = StorageRepository.getSettings(this)

        binding.btnBikeSelector.text = "${bike.name} ▾"
        binding.tvOdometer.text = String.format(Locale.US, "%.1f كم", bike.totalDistanceMeters / 1000.0)
        binding.tvAutoTrackHint.text =
            "يبدأ تلقائياً فوق ${settings.autoStartSpeedKmh.toInt()} كم/س ويتوقف بعد ${settings.autoStopMinutes} د"

        if (bike.oilChangeEnabled) {
            binding.cardOilAlert.visibility = View.VISIBLE
            val oilKm = bike.oilDistanceMeters / 1000.0
            val interval = bike.oilChangeIntervalKm.coerceAtLeast(1.0)
            val remaining = (interval - oilKm).coerceAtLeast(0.0)
            val percent = ((oilKm / interval) * 100.0).toInt().coerceIn(0, 100)
            binding.progressOil.progress = percent

            if (oilKm >= interval) {
                binding.cardOilAlert.setBackgroundResource(R.drawable.bg_card_alert)
                binding.tvOilTitle.text = "⚠ حان موعد تبديل الدهن!"
                binding.tvOilTitle.setTextColor(getColor(R.color.alert_text))
                binding.tvOilDetails.text = String.format(
                    Locale.US,
                    "قطعت %.1f كم من %.0f كم",
                    oilKm, interval
                )
                binding.tvOilDetails.setTextColor(getColor(R.color.alert_text))
            } else {
                binding.cardOilAlert.setBackgroundResource(R.drawable.bg_card)
                binding.tvOilTitle.text = getString(R.string.label_oil_service)
                binding.tvOilTitle.setTextColor(getColor(R.color.text_primary))
                binding.tvOilDetails.text = String.format(
                    Locale.US,
                    "المقطوع: %.1f كم • المتبقي: %.1f كم من %.0f",
                    oilKm, remaining, interval
                )
                binding.tvOilDetails.setTextColor(getColor(R.color.text_secondary))
            }
        } else {
            binding.cardOilAlert.visibility = View.GONE
        }
    }

    private fun syncSwitchWithSettings() {
        suppressSwitchCallback = true
        binding.switchAutoTrack.isChecked = StorageRepository.getSettings(this).autoTrackEnabled
        suppressSwitchCallback = false
    }

    private fun showBikeGarageDialog() {
        val bikes = StorageRepository.getBikes(this)
        val active = StorageRepository.getActiveBike(this)
        val labels = bikes.map { bike ->
            val mark = if (bike.id == active.id) "✓ " else "   "
            String.format(Locale.US, "%s%s (%.1f كم)", mark, bike.name, bike.totalDistanceMeters / 1000.0)
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle("دراجاتي")
            .setItems(labels) { _, which ->
                val chosen = bikes[which]
                StorageRepository.setActiveBike(this, chosen.id)
                refreshBikeUI()
                if (TrackingState.current.mode != TrackingMode.IDLE) {
                    sendServiceAction(TrackingService.ACTION_REFRESH)
                }
            }
            .setPositiveButton("+ إضافة دراجة") { _, _ ->
                showAddOrEditBikeDialog(null)
            }
            .setNeutralButton("تعديل الحالية") { _, _ ->
                showAddOrEditBikeDialog(active)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showAddOrEditBikeDialog(existing: Bike?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_bike_edit, null)
        val etName = view.findViewById<EditText>(R.id.etBikeName)
        val etOdo = view.findViewById<EditText>(R.id.etBikeOdo)
        val cbOil = view.findViewById<CheckBox>(R.id.cbOilEnabled)
        val etOil = view.findViewById<EditText>(R.id.etOilInterval)

        if (existing != null) {
            etName.setText(existing.name)
            etOdo.setText(String.format(Locale.US, "%.1f", existing.totalDistanceMeters / 1000.0))
            cbOil.isChecked = existing.oilChangeEnabled
            etOil.setText(existing.oilChangeIntervalKm.toInt().toString())
        } else {
            etOdo.setText("0")
            cbOil.isChecked = true
            etOil.setText("1000")
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "إضافة دراجة جديدة" else "تعديل ${existing.name}")
            .setView(view)
            .setPositiveButton("حفظ") { _, _ ->
                val name = etName.text.toString().trim()
                val odoKm = etOdo.text.toString().toDoubleOrNull() ?: 0.0
                val oilEnabled = cbOil.isChecked
                val oilInterval = etOil.text.toString().toDoubleOrNull() ?: 1000.0

                if (existing == null) {
                    StorageRepository.addBike(this, name, odoKm, oilEnabled, oilInterval)
                } else {
                    existing.name = name.ifBlank { existing.name }
                    existing.totalDistanceMeters = odoKm.coerceAtLeast(0.0) * 1000.0
                    existing.oilChangeEnabled = oilEnabled
                    existing.oilChangeIntervalKm = oilInterval.coerceAtLeast(100.0)
                    if (existing.oilDistanceMeters / 1000.0 < existing.oilChangeIntervalKm) {
                        existing.oilAlertNotified = false
                    }
                    StorageRepository.updateBike(this, existing)
                }
                refreshBikeUI()
            }
            .setNegativeButton("إلغاء", null)

        if (existing != null && StorageRepository.getBikes(this).size > 1) {
            builder.setNeutralButton("حذف الدراجة") { _, _ ->
                StorageRepository.deleteBike(this, existing.id)
                refreshBikeUI()
            }
        }

        builder.show()
    }

    private fun showQuickEditOdometerDialog() {
        val bike = StorageRepository.getActiveBike(this)
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.1f", bike.totalDistanceMeters / 1000.0))
            setTextColor(getColor(R.color.text_primary))
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("تعديل العداد الكلي (${bike.name})")
            .setMessage("أدخل إجمالي الكيلومترات الحالي للدراجة:")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val newKm = input.text.toString().toDoubleOrNull()
                if (newKm != null && newKm >= 0.0) {
                    bike.totalDistanceMeters = newKm * 1000.0
                    StorageRepository.updateBike(this, bike)
                    refreshBikeUI()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    @SuppressLint("BatteryLife")
    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val etSpeed = view.findViewById<EditText>(R.id.etAutoStartSpeed)
        val etStop = view.findViewById<EditText>(R.id.etAutoStopMinutes)
        val btnBattery = view.findViewById<TextView>(R.id.btnBatterySettings)
        val btnAppInfo = view.findViewById<TextView>(R.id.btnAppInfoSettings)

        val settings = StorageRepository.getSettings(this)
        etSpeed.setText(settings.autoStartSpeedKmh.toInt().toString())
        etStop.setText(settings.autoStopMinutes.toString())

        btnBattery.setOnClickListener {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    openAppDetails()
                }
            } else {
                Toast.makeText(this, "التطبيق مستثنى بالفعل من قيود البطارية ✓", Toast.LENGTH_SHORT).show()
            }
        }

        btnAppInfo.setOnClickListener { openAppDetails() }

        MaterialAlertDialogBuilder(this)
            .setTitle("إعدادات التتبع")
            .setView(view)
            .setPositiveButton("حفظ") { _, _ ->
                val newSpeed = (etSpeed.text.toString().toFloatOrNull() ?: 12f).coerceIn(5f, 40f)
                val newStop = (etStop.text.toString().toIntOrNull() ?: 3).coerceIn(1, 30)
                settings.autoStartSpeedKmh = newSpeed
                settings.autoStopMinutes = newStop
                StorageRepository.saveSettings(this, settings)
                refreshBikeUI()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun openAppDetails() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }

    private fun ensureLocationEnabledAndPermissions(onReady: () -> Unit) {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Toast.makeText(this, "يرجى تفعيل الموقع (GPS) أولاً", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            syncSwitchWithSettings()
            return
        }

        val needed = mutableListOf<String>()
        if (!hasFineLocation()) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isEmpty()) {
            onReady()
        } else {
            pendingActionAfterPermission = onReady
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            MaterialAlertDialogBuilder(this)
                .setTitle("إذن الموقع بالخلفية")
                .setMessage("لكي يعمل التتبع التلقائي والموبايل في جيبك، اختر (السماح طوال الوقت) في الشاشة التالية.")
                .setPositiveButton("متابعة") { _, _ ->
                    bgPermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
                .setNegativeButton("لاحقاً") { _, _ ->
                    sendServiceAction(TrackingService.ACTION_ENABLE_AUTO)
                }
                .show()
        } else {
            sendServiceAction(TrackingService.ACTION_ENABLE_AUTO)
        }
    }

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, TrackingService::class.java).apply {
            this.action = action
        }
        if (action == TrackingService.ACTION_STOP_MANUAL || action == TrackingService.ACTION_DISABLE_AUTO || action == TrackingService.ACTION_REFRESH) {
            startService(intent)
        } else {
            ContextCompat.startForegroundService(this, intent)
        }
    }

    private fun formatDuration(totalSec: Long): String {
        val hrs = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    }
}
