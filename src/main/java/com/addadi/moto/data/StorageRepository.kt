package com.addadi.moto.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

object StorageRepository {
    private const val PREF_NAME = "addadi_moto_storage"
    private const val KEY_BIKES = "bikes_json"
    private const val KEY_TRIPS = "trips_json"
    private const val KEY_SETTINGS = "settings_json"

    private val gson = Gson()
    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getBikes(context: Context): MutableList<Bike> = synchronized(lock) {
        val json = prefs(context).getString(KEY_BIKES, null)
        val list: MutableList<Bike> = if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            try {
                val type = object : TypeToken<MutableList<Bike>>() {}.type
                gson.fromJson(json, type) ?: mutableListOf()
            } catch (_: Exception) {
                mutableListOf()
            }
        }
        if (list.isEmpty()) {
            val defaultBike = Bike(name = "دراجتي")
            list.add(defaultBike)
            saveBikesInternal(context, list)
            val settings = getSettingsInternal(context)
            settings.activeBikeId = defaultBike.id
            saveSettingsInternal(context, settings)
        }
        return list
    }

    private fun saveBikesInternal(context: Context, bikes: List<Bike>) {
        prefs(context).edit().putString(KEY_BIKES, gson.toJson(bikes)).apply()
    }

    fun getSettings(context: Context): AppSettings = synchronized(lock) {
        return getSettingsInternal(context)
    }

    private fun getSettingsInternal(context: Context): AppSettings {
        val json = prefs(context).getString(KEY_SETTINGS, null)
        return if (json.isNullOrBlank()) {
            AppSettings()
        } else {
            try {
                gson.fromJson(json, AppSettings::class.java) ?: AppSettings()
            } catch (_: Exception) {
                AppSettings()
            }
        }
    }

    fun saveSettings(context: Context, settings: AppSettings) = synchronized(lock) {
        saveSettingsInternal(context, settings)
    }

    private fun saveSettingsInternal(context: Context, settings: AppSettings) {
        prefs(context).edit().putString(KEY_SETTINGS, gson.toJson(settings)).apply()
    }

    fun getActiveBike(context: Context): Bike = synchronized(lock) {
        val bikes = getBikes(context)
        val settings = getSettingsInternal(context)
        val found = bikes.firstOrNull { it.id == settings.activeBikeId }
        if (found != null) return found
        val first = bikes.first()
        settings.activeBikeId = first.id
        saveSettingsInternal(context, settings)
        return first
    }

    fun setActiveBike(context: Context, bikeId: String) = synchronized(lock) {
        val settings = getSettingsInternal(context)
        settings.activeBikeId = bikeId
        saveSettingsInternal(context, settings)
    }

    fun addBike(
        context: Context,
        name: String,
        initialOdoKm: Double,
        oilEnabled: Boolean,
        oilIntervalKm: Double
    ): Bike = synchronized(lock) {
        val bikes = getBikes(context)
        val newBike = Bike(
            name = name.ifBlank { "دراجة ${bikes.size + 1}" },
            totalDistanceMeters = (initialOdoKm.coerceAtLeast(0.0)) * 1000.0,
            oilChangeEnabled = oilEnabled,
            oilChangeIntervalKm = oilIntervalKm.coerceAtLeast(100.0),
            oilDistanceMeters = 0.0,
            oilAlertNotified = false
        )
        bikes.add(newBike)
        saveBikesInternal(context, bikes)
        val settings = getSettingsInternal(context)
        settings.activeBikeId = newBike.id
        saveSettingsInternal(context, settings)
        return newBike
    }

    fun updateBike(context: Context, updated: Bike) = synchronized(lock) {
        val bikes = getBikes(context)
        val idx = bikes.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            bikes[idx] = updated
            saveBikesInternal(context, bikes)
        }
    }

    fun deleteBike(context: Context, bikeId: String): Boolean = synchronized(lock) {
        val bikes = getBikes(context)
        if (bikes.size <= 1) return false
        val removed = bikes.removeAll { it.id == bikeId }
        if (removed) {
            saveBikesInternal(context, bikes)
            val settings = getSettingsInternal(context)
            if (settings.activeBikeId == bikeId) {
                settings.activeBikeId = bikes.first().id
                saveSettingsInternal(context, settings)
            }
        }
        return removed
    }

    fun addDistanceToActiveBike(context: Context, deltaMeters: Double): Bike = synchronized(lock) {
        val bikes = getBikes(context)
        val settings = getSettingsInternal(context)
        val bike = bikes.firstOrNull { it.id == settings.activeBikeId } ?: bikes.first()
        if (deltaMeters > 0.0) {
            bike.totalDistanceMeters += deltaMeters
            if (bike.oilChangeEnabled) {
                bike.oilDistanceMeters += deltaMeters
            }
            saveBikesInternal(context, bikes)
        }
        return bike.copy()
    }

    fun markOilAlertNotified(context: Context, bikeId: String) = synchronized(lock) {
        val bikes = getBikes(context)
        val bike = bikes.firstOrNull { it.id == bikeId } ?: return
        bike.oilAlertNotified = true
        saveBikesInternal(context, bikes)
    }

    fun resetOilCounter(context: Context, bikeId: String) = synchronized(lock) {
        val bikes = getBikes(context)
        val bike = bikes.firstOrNull { it.id == bikeId } ?: return
        bike.oilDistanceMeters = 0.0
        bike.oilAlertNotified = false
        saveBikesInternal(context, bikes)
    }

    fun getTrips(context: Context): MutableList<Trip> = synchronized(lock) {
        val json = prefs(context).getString(KEY_TRIPS, null)
        return if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            try {
                val type = object : TypeToken<MutableList<Trip>>() {}.type
                gson.fromJson(json, type) ?: mutableListOf()
            } catch (_: Exception) {
                mutableListOf()
            }
        }
    }

    fun saveTrip(context: Context, trip: Trip) = synchronized(lock) {
        val trips = getTrips(context)
        trips.add(0, trip)
        prefs(context).edit().putString(KEY_TRIPS, gson.toJson(trips)).apply()
    }

    fun deleteTrip(context: Context, tripId: String, subtractFromOdometer: Boolean) = synchronized(lock) {
        val trips = getTrips(context)
        val target = trips.firstOrNull { it.id == tripId } ?: return
        trips.removeAll { it.id == tripId }
        prefs(context).edit().putString(KEY_TRIPS, gson.toJson(trips)).apply()

        if (subtractFromOdometer) {
            val bikes = getBikes(context)
            val bike = bikes.firstOrNull { it.id == target.bikeId }
            if (bike != null) {
                bike.totalDistanceMeters = (bike.totalDistanceMeters - target.distanceMeters).coerceAtLeast(0.0)
                if (bike.oilChangeEnabled) {
                    bike.oilDistanceMeters = (bike.oilDistanceMeters - target.distanceMeters).coerceAtLeast(0.0)
                    if (bike.oilDistanceMeters / 1000.0 < bike.oilChangeIntervalKm) {
                        bike.oilAlertNotified = false
                    }
                }
                saveBikesInternal(context, bikes)
            }
        }
    }
}
