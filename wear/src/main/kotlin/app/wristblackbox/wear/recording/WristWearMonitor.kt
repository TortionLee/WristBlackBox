package app.wristblackbox.wear.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Monitors Wear OS wrist-worn state via Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT.
 * - Debounces off-wrist transitions (default 4s) so adjusting the strap never causes false pauses.
 * - Immediately fires onOnWrist() when the watch is put back on.
 * - Degrades gracefully if the sensor is unavailable or BODY_SENSORS permission is denied.
 */
class WristWearMonitor(
    private val context: Context,
    private val offWristDebounceMs: Long = DEFAULT_OFF_WRIST_DEBOUNCE_MS,
    private val onSensorAvailability: (Boolean) -> Unit,
    private val onOffWristConfirmed: () -> Unit,
    private val onOnWrist: () -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val offBodySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)
    private val handler = Handler(Looper.getMainLooper())

    private var registered = false
    private var lastConfirmedOffWrist: Boolean? = null
    private var offWristPending = false
    private var hasSeenOnWrist = false
    private var initialGracePending = false
    private var lastRawValue: Float? = null

    private val offWristRunnable = Runnable {
        offWristPending = false
        if (lastConfirmedOffWrist != true) {
            lastConfirmedOffWrist = true
            Log.d(TAG, "Off-wrist CONFIRMED after ${offWristDebounceMs}ms debounce")
            onOffWristConfirmed()
        }
    }

    private val initialGraceRunnable = Runnable {
        initialGracePending = false
        val latest = lastRawValue
        if (!hasSeenOnWrist && latest != null && latest < 0.5f && lastConfirmedOffWrist != true) {
            lastConfirmedOffWrist = true
            Log.d(TAG, "Off-wrist CONFIRMED after ${INITIAL_OFF_WRIST_GRACE_MS}ms initial grace (value=$latest)")
            onOffWristConfirmed()
        }
    }

    val isSensorAvailable: Boolean
        get() = offBodySensor != null

    fun hasSensorPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BODY_SENSORS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun start(): Boolean {
        val sensor = offBodySensor
        if (sensor == null) {
            Log.w(TAG, "TYPE_LOW_LATENCY_OFFBODY_DETECT sensor NOT available on this device")
            onSensorAvailability(false)
            return false
        }
        onSensorAvailability(true)
        if (!hasSensorPermission()) {
            Log.w(TAG, "BODY_SENSORS permission not granted; wrist detection skipped gracefully")
            return false
        }
        if (registered) return true
        return runCatching {
            val ok = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            registered = ok
            Log.d(TAG, "WristWearMonitor registered=$ok")
            ok
        }.onFailure {
            Log.e(TAG, "Failed to register off-body sensor listener", it)
        }.getOrDefault(false)
    }

    fun stop() {
        handler.removeCallbacks(offWristRunnable)
        handler.removeCallbacks(initialGraceRunnable)
        offWristPending = false
        initialGracePending = false
        if (registered) {
            runCatching { sensorManager.unregisterListener(this) }
            registered = false
            Log.d(TAG, "WristWearMonitor unregistered")
        }
        lastConfirmedOffWrist = null
        hasSeenOnWrist = false
        lastRawValue = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) return
        val value = event.values.firstOrNull() ?: return
        lastRawValue = value
        val isOnWrist = value >= 0.5f
        Log.d(TAG, "Off-body sensor value=$value (onWrist=$isOnWrist)")
        if (isOnWrist) {
            hasSeenOnWrist = true
            handler.removeCallbacks(initialGraceRunnable)
            initialGracePending = false
            handler.removeCallbacks(offWristRunnable)
            offWristPending = false
            if (lastConfirmedOffWrist != false) {
                lastConfirmedOffWrist = false
                onOnWrist()
            }
        } else {
            if (!hasSeenOnWrist) {
                if (!initialGracePending && lastConfirmedOffWrist != true) {
                    initialGracePending = true
                    Log.d(TAG, "Initial off-wrist value=$value; waiting ${INITIAL_OFF_WRIST_GRACE_MS}ms grace window")
                    handler.postDelayed(initialGraceRunnable, INITIAL_OFF_WRIST_GRACE_MS)
                }
                return
            }
            if (lastConfirmedOffWrist != true && !offWristPending) {
                offWristPending = true
                handler.postDelayed(offWristRunnable, offWristDebounceMs)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    companion object {
        const val DEFAULT_OFF_WRIST_DEBOUNCE_MS = 4_000L
        const val INITIAL_OFF_WRIST_GRACE_MS = 10_000L
        private const val TAG = "WBB_WRIST"

        fun isSensorAvailable(context: Context): Boolean {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
            return sm.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) != null
        }
    }
}
