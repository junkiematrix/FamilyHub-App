package com.familyhub.app.repository

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.familyhub.app.data.model.FallEvent
import com.familyhub.app.domain.FallEvaluator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FallDetectionRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _fallEvents = MutableSharedFlow<FallEvent>(extraBufferCapacity = 1)
    val fallEvents: SharedFlow<FallEvent> = _fallEvents.asSharedFlow()

    private var isListening = false
    private val evaluator = FallEvaluator()

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
            val decision = evaluator.onSample(
                event.values[0], event.values[1], event.values[2], System.currentTimeMillis()
            )
            if (decision.triggered) {
                _fallEvents.tryEmit(
                    FallEvent(
                        timestamp        = System.currentTimeMillis(),
                        peakAcceleration = decision.peakG,
                        isMockEvent      = false
                    )
                )
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun startListening() {
        if (isListening) return
        accelerometer?.let {
            sensorManager.registerListener(
                sensorListener,
                it,
                SensorManager.SENSOR_DELAY_GAME
            )
            isListening = true
        }
    }

    fun stopListening() {
        if (!isListening) return
        sensorManager.unregisterListener(sensorListener)
        isListening = false
    }

    /** Inject a mock fall event for testing (ADB broadcast or unit test). */
    fun injectMockFall(peakG: Float = 3.5f) {
        val decision = evaluator.onInjectedPeak(peakG, System.currentTimeMillis())
        if (!decision.triggered) return
        _fallEvents.tryEmit(
            FallEvent(
                timestamp        = System.currentTimeMillis(),
                peakAcceleration = decision.peakG,
                isMockEvent      = true
            )
        )
    }
}
