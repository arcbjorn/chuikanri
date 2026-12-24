package io.github.arcbjorn.chuikanri.model

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager

enum class Hold { NONE, BATTERY, HEAT }

/** Says whether the phone is in a state to run a model. A manual refresh may go further, but not on a hot phone. */
class DeviceLimits(private val context: Context) {
    fun check(manual: Boolean): Hold {
        val power = context.getSystemService(PowerManager::class.java)
        val limit = if (manual) PowerManager.THERMAL_STATUS_SEVERE else PowerManager.THERMAL_STATUS_MODERATE
        if (power.currentThermalStatus >= limit) return Hold.HEAT
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val low = if (manual) level in 0..5 else level in 0..20
        if (!battery.isCharging && (low || (!manual && power.isPowerSaveMode))) return Hold.BATTERY
        return Hold.NONE
    }
}
