package com.btremote.app.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hardware sensor driver for the Air Mouse engine.
 *
 * Samples `TYPE_GYROSCOPE` + `TYPE_GRAVITY` (fallback: `TYPE_GAME_ROTATION_VECTOR`) at
 * `SENSOR_DELAY_FASTEST` on a dedicated high-priority `HandlerThread` so 200–400 Hz callbacks
 * never contend with Jetpack Compose rendering on the UI thread.
 */
@Singleton
class AirMouseSensor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val sensorManager: SensorManager? =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val gyro: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravity: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gameRotVec: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    fun isAvailable(): Boolean = gyro != null
    fun isGameModeAvailable(): Boolean = gyro != null && (gravity != null || gameRotVec != null)
    fun isAbsoluteModeAvailable(): Boolean = gameRotVec != null

    class Session internal constructor(
        private val sensorManager: SensorManager,
        private val listener: SensorEventListener,
        private val handlerThread: HandlerThread,
        private val processor: AirMouseProcessor,
        @Volatile var sensitivity: Int,
        @Volatile var invert: Boolean
    ) {
        fun updateConfig(sensitivity: Int, invert: Boolean) {
            this.sensitivity = sensitivity.coerceIn(1, 20)
            this.invert = invert
        }

        fun calibrate() {
            processor.requestCalibration()
        }

        fun stop() {
            runCatching { sensorManager.unregisterListener(listener) }
            handlerThread.quitSafely()
        }
    }

    /**
     * Starts a high-rate sensor streaming session on a dedicated background thread.
     *
     * @param gravityCompensated When true and gravity/game-rotation sensor is available, projects
     *   gyro angular velocity onto the world gravity frame (LG Magic Remote style).
     * @param lastButtonPressNanosProvider Lock-free provider for click stabilization.
     * @param lastButtonReleaseNanosProvider Lock-free provider for release stabilization.
     * @param onMotion Invoked on the high-priority sensor thread with integer HID counts and
     *   framerate-independent crosshair coordinates.
     */
    fun startSession(
        sensitivity: Int,
        invert: Boolean,
        gravityCompensated: Boolean,
        absoluteTracking: Boolean = false,
        lastButtonPressNanosProvider: () -> Long,
        lastButtonReleaseNanosProvider: () -> Long,
        onAbsolutePosition: (x: Float, y: Float) -> Unit = { _, _ -> },
        onMotion: (dx: Int, dy: Int, visualX: Float, visualY: Float, yawDeltaRightRad: Float) -> Unit
    ): Session? {
        val sm = sensorManager ?: return null
        val gyroSensor = gyro ?: return null

        val useGravity = gravityCompensated && (gameRotVec != null || gravity != null)
        val useGameRotVec = (useGravity || absoluteTracking) && gameRotVec != null
        val processor = AirMouseProcessor()
        val output = AirMouseProcessor.Output()
        val absOutput = AirMouseProcessor.AbsoluteOutput()
        val rotMatrix = FloatArray(9)

        val thread = HandlerThread("AirMouseSensorThread", Process.THREAD_PRIORITY_URGENT_DISPLAY)
        thread.start()
        val handler = Handler(thread.looper)

        lateinit var session: Session
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                event ?: return
                when (event.sensor.type) {
                    Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                        if (useGameRotVec && event.values.size >= 3) {
                            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                            // Row 3 of R (device->world) is world UP (0,0,1) expressed in device frame.
                            // 6-DOF gyro+accel fusion stays rock-solid across upright, flat, and tilted holds.
                            processor.updateWorldUp(rotMatrix[6], rotMatrix[7], rotMatrix[8])
                            if (absoluteTracking) {
                                processor.processAbsoluteOrientation(
                                    rotMatrix = rotMatrix,
                                    sensorTimestampNs = event.timestamp,
                                    sensitivity = session.sensitivity,
                                    invert = session.invert,
                                    nowSystemNanos = System.nanoTime(),
                                    lastButtonPressNanos = lastButtonPressNanosProvider(),
                                    lastButtonReleaseNanos = lastButtonReleaseNanosProvider(),
                                    out = absOutput
                                )
                                if (absOutput.valid) {
                                    onAbsolutePosition(absOutput.x, absOutput.y)
                                }
                            }
                        }
                    }
                    Sensor.TYPE_GRAVITY -> {
                        if (!useGameRotVec && event.values.size >= 3) {
                            processor.updateGravity(event.values[0], event.values[1], event.values[2])
                        }
                    }
                    Sensor.TYPE_GYROSCOPE -> {
                        if (event.values.size < 3) return
                        processor.processGyro(
                            rawWx = event.values[0],
                            rawWy = event.values[1],
                            rawWz = event.values[2],
                            sensorTimestampNs = event.timestamp,
                            sensitivity = session.sensitivity,
                            invert = session.invert,
                            gravityCompensated = useGravity,
                            nowSystemNanos = System.nanoTime(),
                            lastButtonPressNanos = lastButtonPressNanosProvider(),
                            lastButtonReleaseNanos = lastButtonReleaseNanosProvider(),
                            out = output
                        )
                        onMotion(output.dx, output.dy, output.visualX, output.visualY, output.yawDeltaRightRad)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        session = Session(
            sensorManager = sm,
            listener = listener,
            handlerThread = thread,
            processor = processor,
            sensitivity = sensitivity.coerceIn(1, 20),
            invert = invert
        )

        val gyroRegistered = sm.registerListener(
            listener,
            gyroSensor,
            SensorManager.SENSOR_DELAY_FASTEST,
            handler
        )
        if (!gyroRegistered) {
            thread.quitSafely()
            return null
        }

        if (useGravity || useGameRotVec) {
            val orientationSensor = if (useGameRotVec) gameRotVec else gravity
            if (orientationSensor != null) {
                sm.registerListener(
                    listener,
                    orientationSensor,
                    SensorManager.SENSOR_DELAY_FASTEST,
                    handler
                )
            }
        }

        return session
    }
}
