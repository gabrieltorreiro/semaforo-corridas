package com.semaforocorridas.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.semaforocorridas.app.domain.PricingConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "semaforo_prefs")

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val COST_PER_KM = doublePreferencesKey("cost_per_km_brl")
        val EXTRA_BUFFER_MIN = doublePreferencesKey("extra_buffer_minutes")
        val GREEN_HOURLY_TARGET = doublePreferencesKey("green_hourly_target_brl")
        val YELLOW_HOURLY_TARGET = doublePreferencesKey("yellow_hourly_target_brl")
        val MIN_NET_PER_KM = doublePreferencesKey("min_net_per_km_brl")
        val MAX_PICKUP_KM = doublePreferencesKey("max_pickup_distance_km")
        val MIN_PASSENGER_RATING = doublePreferencesKey("min_passenger_rating")
        val OVERLAY_TIMEOUT_SEC = intPreferencesKey("overlay_timeout_seconds")
        val DIAGNOSTIC_MODE = booleanPreferencesKey("diagnostic_mode_enabled")
        val DISCOVER_ANY_PKG = booleanPreferencesKey("discover_any_package_temp")
        val MONITORED_PACKAGES = stringSetPreferencesKey("monitored_packages")
    }

    val configFlow: Flow<PricingConfig> = context.dataStore.data.map { prefs ->
        PricingConfig(
            costPerKmBrl = prefs[Keys.COST_PER_KM] ?: 0.45,
            extraBufferMinutes = prefs[Keys.EXTRA_BUFFER_MIN] ?: 2.0,
            greenHourlyTargetBrl = prefs[Keys.GREEN_HOURLY_TARGET] ?: 35.0,
            yellowHourlyTargetBrl = prefs[Keys.YELLOW_HOURLY_TARGET] ?: 25.0,
            minNetPerKmBrl = prefs[Keys.MIN_NET_PER_KM] ?: 1.20,
            maxPickupDistanceKm = prefs[Keys.MAX_PICKUP_KM] ?: 3.5,
            minPassengerRating = prefs[Keys.MIN_PASSENGER_RATING] ?: 4.70,
            overlayTimeoutSeconds = prefs[Keys.OVERLAY_TIMEOUT_SEC] ?: 15,
            diagnosticModeEnabled = prefs[Keys.DIAGNOSTIC_MODE] ?: false,
            discoverAnyPackageTemp = prefs[Keys.DISCOVER_ANY_PKG] ?: false,
            monitoredPackages = prefs[Keys.MONITORED_PACKAGES]
                ?: PricingConfig.DEFAULT_MONITORED_PACKAGES
        )
    }

    suspend fun saveConfig(config: PricingConfig) {
        context.dataStore.edit { prefs ->
            prefs[Keys.COST_PER_KM] = config.costPerKmBrl
            prefs[Keys.EXTRA_BUFFER_MIN] = config.extraBufferMinutes
            prefs[Keys.GREEN_HOURLY_TARGET] = config.greenHourlyTargetBrl
            prefs[Keys.YELLOW_HOURLY_TARGET] = config.yellowHourlyTargetBrl
            prefs[Keys.MIN_NET_PER_KM] = config.minNetPerKmBrl
            prefs[Keys.MAX_PICKUP_KM] = config.maxPickupDistanceKm
            prefs[Keys.MIN_PASSENGER_RATING] = config.minPassengerRating
            prefs[Keys.OVERLAY_TIMEOUT_SEC] = config.overlayTimeoutSeconds.coerceIn(3, 60)
            prefs[Keys.DIAGNOSTIC_MODE] = config.diagnosticModeEnabled
            prefs[Keys.DISCOVER_ANY_PKG] = config.discoverAnyPackageTemp
            prefs[Keys.MONITORED_PACKAGES] = config.monitoredPackages
        }
    }

    suspend fun setDiagnosticMode(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DIAGNOSTIC_MODE] = enabled
            if (!enabled) prefs[Keys.DISCOVER_ANY_PKG] = false
        }
    }

    suspend fun setDiscoverAnyPackage(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DISCOVER_ANY_PKG] = enabled
        }
    }

    suspend fun updateMonitoredPackages(packages: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.MONITORED_PACKAGES] = packages
        }
    }
}
