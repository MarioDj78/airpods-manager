package it.mariodelucia.podsmanager

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    var autoPause: Boolean
        get() = sp.getBoolean("auto_pause", true)
        set(v) = sp.edit().putBoolean("auto_pause", v).apply()

    var pauseOnOnePod: Boolean
        get() = sp.getBoolean("pause_one_pod", true)
        set(v) = sp.edit().putBoolean("pause_one_pod", v).apply()

    var autoResume: Boolean
        get() = sp.getBoolean("auto_resume", true)
        set(v) = sp.edit().putBoolean("auto_resume", v).apply()

    var lowBatteryAlert: Boolean
        get() = sp.getBoolean("low_battery", true)
        set(v) = sp.edit().putBoolean("low_battery", v).apply()

    var lastCaseBattery: Int
        get() = sp.getInt("last_case_v2", -1)
        set(v) = sp.edit().putInt("last_case_v2", v).apply()

    var lastCaseTime: Long
        get() = sp.getLong("last_case_time_v2", 0L)
        set(v) = sp.edit().putLong("last_case_time_v2", v).apply()

    var popupEnabled: Boolean
        get() = sp.getBoolean("popup", true)
        set(v) = sp.edit().putBoolean("popup", v).apply()

    var saveLocation: Boolean
        get() = sp.getBoolean("save_loc", false)
        set(v) = sp.edit().putBoolean("save_loc", v).apply()

    val lastLat: Double? get() = if (sp.contains("loc_lat_bits")) java.lang.Double.longBitsToDouble(sp.getLong("loc_lat_bits", 0L)) else null
    val lastLon: Double? get() = if (sp.contains("loc_lon_bits")) java.lang.Double.longBitsToDouble(sp.getLong("loc_lon_bits", 0L)) else null
    val lastAcc: Float get() = sp.getFloat("loc_acc", 0f)
    val lastLocTime: Long get() = sp.getLong("loc_time", 0L)

    fun storeLocation(lat: Double, lon: Double, acc: Float, time: Long) {
        sp.edit()
            .putLong("loc_lat_bits", java.lang.Double.doubleToRawLongBits(lat))
            .putLong("loc_lon_bits", java.lang.Double.doubleToRawLongBits(lon))
            .putFloat("loc_acc", acc)
            .putLong("loc_time", time)
            .apply()
    }

    var startOnBoot: Boolean
        get() = sp.getBoolean("start_on_boot", true)
        set(v) = sp.edit().putBoolean("start_on_boot", v).apply()
}

object Perms {
    /** Permessi indispensabili per leggere le AirPods. */
    fun bluetooth(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    /** Tutti i permessi da chiedere all'utente (incluse le notifiche). */
    fun all(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            bluetooth() + Manifest.permission.POST_NOTIFICATIONS
        } else {
            bluetooth()
        }

    fun hasBluetooth(ctx: Context): Boolean =
        bluetooth().all {
            ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
        }
}
