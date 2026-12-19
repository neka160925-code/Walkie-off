package com.example.location

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.example.model.GeoFix
import com.example.permissions.PermissionHelper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class BearingDistanceResult(
    val distanceMeters: Float,
    val bearingDegrees: Float,
    val cardinalLabel: String
)

class TacticalSensorLocationEngine(private val context: Context) {

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentLocationTokenSource: CancellationTokenSource? = null

    private val _localGeoFix = MutableStateFlow<GeoFix?>(null)
    val localGeoFix: StateFlow<GeoFix?> = _localGeoFix.asStateFlow()

    private val _azimuthDegrees = MutableStateFlow(0f)
    val azimuthDegrees: StateFlow<Float> = _azimuthDegrees.asStateFlow()

    private val _hasCompassSensor = MutableStateFlow(true)
    val hasCompassSensor: StateFlow<Boolean> = _hasCompassSensor.asStateFlow()

    private var isGpsListening = false
    private var isCompassListening = false

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var lastAccel: FloatArray? = null
    private var lastMagnet: FloatArray? = null
    private var smoothedAzimuth: Float? = null

    private var beaconFlashJob: Job? = null
    private var flashCameraId: String? = null

    init {
        flashCameraId = findBackCameraWithFlash()
    }

    @SuppressLint("MissingPermission")
    fun startGpsSatelliteUpdates() {
        if (!PermissionHelper.isLocationGranted(context)) return

        // Always seed immediately from best cached fix across all providers (indoor & outdoor)
        getBestLastKnownLocation(locationManager)?.let { publishLocationIfBetter(it) }
        requestImmediateFusedLocation()

        if (isGpsListening) return

        var startedAnyListener = false

        // 1. Register FusedLocationProviderClient continuous updates (works indoors via Wi-Fi/Cell + outdoors via GPS)
        runCatching {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, GPS_MIN_TIME_MS)
                .setMinUpdateIntervalMillis(2_000L)
                .setMinUpdateDistanceMeters(GPS_MIN_DISTANCE_M)
                .build()
            fusedLocationClient.requestLocationUpdates(
                request,
                fusedLocationCallback,
                Looper.getMainLooper()
            )
            startedAnyListener = true
        }.onFailure { e ->
            Log.w(TAG, "No se pudo iniciar FusedLocationProviderClient: ${e.message}")
        }

        // 2. Register LocationManager across all active providers (GPS, Network, Passive) for offline resilience
        val providersToTry = buildSet {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
            runCatching { addAll(locationManager.getProviders(true)) }
        }
        providersToTry.forEach { provider ->
            runCatching {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(
                        provider,
                        GPS_MIN_TIME_MS,
                        GPS_MIN_DISTANCE_M,
                        gpsLocationListener,
                        Looper.getMainLooper()
                    )
                    startedAnyListener = true
                }
            }.onFailure { e ->
                Log.w(TAG, "No se pudo iniciar proveedor $provider: ${e.message}")
            }
        }

        isGpsListening = startedAnyListener
    }

    @SuppressLint("MissingPermission")
    fun requestImmediateFusedLocation() {
        if (!PermissionHelper.isLocationGranted(context)) return

        runCatching {
            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) publishLocationIfBetter(loc)
            }
        }

        runCatching {
            currentLocationTokenSource?.cancel()
            val tokenSource = CancellationTokenSource()
            currentLocationTokenSource = tokenSource
            fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                tokenSource.token
            ).addOnSuccessListener { loc ->
                if (loc != null) publishLocationIfBetter(loc)
            }
        }
    }

    fun stopGpsSatelliteUpdates() {
        currentLocationTokenSource?.cancel()
        currentLocationTokenSource = null
        if (!isGpsListening) return
        runCatching {
            fusedLocationClient.removeLocationUpdates(fusedLocationCallback)
        }
        runCatching {
            locationManager.removeUpdates(gpsLocationListener)
        }
        isGpsListening = false
    }

    private fun publishLocationIfBetter(location: Location) {
        if (!isValidCoordinate(location.latitude, location.longitude)) return
        val existing = _localGeoFix.value
        val candidateTime = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        val isBetter = existing == null ||
            candidateTime >= existing.timestampMs - 5_000L ||
            (location.accuracy > 0f && location.accuracy < existing.accuracyMeters)
        if (isBetter) {
            _localGeoFix.value = GeoFix(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = if (location.hasAccuracy() && location.accuracy > 0f) location.accuracy else 25f,
                timestampMs = candidateTime
            )
        }
    }

    fun startCompassSensor() {
        if (isCompassListening) return
        val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotationSensor != null) {
            sensorManager.registerListener(
                compassListener,
                rotationSensor,
                SensorManager.SENSOR_DELAY_UI
            )
            _hasCompassSensor.value = true
            isCompassListening = true
            return
        }

        // Fallback to Accelerometer + Magnetometer if Rotation Vector is unavailable
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val magnet = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        if (accel != null && magnet != null) {
            sensorManager.registerListener(compassListener, accel, SensorManager.SENSOR_DELAY_UI)
            sensorManager.registerListener(compassListener, magnet, SensorManager.SENSOR_DELAY_UI)
            _hasCompassSensor.value = true
            isCompassListening = true
        } else {
            _hasCompassSensor.value = false
        }
    }

    fun stopCompassSensor() {
        if (!isCompassListening) return
        runCatching {
            sensorManager.unregisterListener(compassListener)
        }
        isCompassListening = false
    }

    fun startBeaconFlashAndVibration(enableFlash: Boolean, durationMs: Long = 6500L) {
        stopBeaconFlashAndVibration()
        triggerVibrationPattern()

        if (!enableFlash) return
        val camId = flashCameraId ?: return

        beaconFlashJob = scope.launch {
            val endTime = System.currentTimeMillis() + durationMs
            var torchOn = false
            try {
                while (isActive && System.currentTimeMillis() < endTime) {
                    torchOn = !torchOn
                    setTorchSafely(camId, torchOn)
                    delay(if (torchOn) 180L else 220L)
                }
            } finally {
                setTorchSafely(camId, false)
            }
        }
    }

    fun stopBeaconFlashAndVibration() {
        beaconFlashJob?.cancel()
        beaconFlashJob = null
        flashCameraId?.let { setTorchSafely(it, false) }
        runCatching {
            getVibrator()?.cancel()
        }
    }

    private fun setTorchSafely(cameraId: String, enabled: Boolean) {
        runCatching {
            cameraManager?.setTorchMode(cameraId, enabled)
        }.onFailure { e ->
            Log.w(TAG, "Flash no disponible: ${e.message}")
        }
    }

    private fun findBackCameraWithFlash(): String? {
        return runCatching {
            val mgr = cameraManager ?: return null
            mgr.cameraIdList.firstOrNull { id ->
                val chars = mgr.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: mgr.cameraIdList.firstOrNull { id ->
                mgr.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun triggerVibrationPattern() {
        runCatching {
            val vibrator = getVibrator() ?: return
            val pattern = longArrayOf(0, 260, 140, 260, 140, 400, 250, 260, 140, 260)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        }
    }

    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private val fusedLocationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val best = result.lastLocation ?: result.locations.lastOrNull() ?: return
            publishLocationIfBetter(best)
        }
    }

    private val gpsLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            publishLocationIfBetter(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderDisabled(provider: String) = Unit

        override fun onProviderEnabled(provider: String) = Unit
    }

    private val compassListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val rawAzimuth: Float = when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                    SensorManager.getOrientation(rotationMatrix, orientationAngles)
                    ((Math.toDegrees(orientationAngles[0].toDouble()).toFloat()) + 360f) % 360f
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    lastAccel = event.values.clone()
                    computeAccelMagnetAzimuth() ?: return
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    lastMagnet = event.values.clone()
                    computeAccelMagnetAzimuth() ?: return
                }
                else -> return
            }

            // Smooth shortest-arc low-pass filter so needle never snaps across 359 -> 0
            val prev = smoothedAzimuth
            val next = if (prev == null) {
                rawAzimuth
            } else {
                var delta = rawAzimuth - prev
                if (delta > 180f) delta -= 360f
                if (delta < -180f) delta += 360f
                (prev + delta * 0.18f + 360f) % 360f
            }
            smoothedAzimuth = next
            _azimuthDegrees.value = next
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun computeAccelMagnetAzimuth(): Float? {
        val a = lastAccel ?: return null
        val m = lastMagnet ?: return null
        val ok = SensorManager.getRotationMatrix(rotationMatrix, null, a, m)
        if (!ok) return null
        SensorManager.getOrientation(rotationMatrix, orientationAngles)
        return ((Math.toDegrees(orientationAngles[0].toDouble()).toFloat()) + 360f) % 360f
    }

    fun release() {
        stopGpsSatelliteUpdates()
        stopCompassSensor()
        stopBeaconFlashAndVibration()
    }

    companion object {
        private const val TAG = "TacticalSensorEngine"
        private const val GPS_MIN_TIME_MS = 3_000L
        private const val GPS_MIN_DISTANCE_M = 1.5f

        fun isValidCoordinate(latitude: Double, longitude: Double): Boolean {
            if (latitude.isNaN() || longitude.isNaN()) return false
            if (latitude == 0.0 && longitude == 0.0) return false
            return latitude in -90.0..90.0 && longitude in -180.0..180.0
        }

        @SuppressLint("MissingPermission")
        fun getBestLastKnownLocation(locationManager: LocationManager): Location? {
            val candidateProviders = linkedSetOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            runCatching { candidateProviders.addAll(locationManager.getProviders(true)) }

            var best: Location? = null
            candidateProviders.forEach { provider ->
                val loc = runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
                if (loc != null && isValidCoordinate(loc.latitude, loc.longitude)) {
                    val currentBest = best
                    if (currentBest == null) {
                        best = loc
                    } else {
                        val timeDiff = loc.time - currentBest.time
                        val muchNewer = timeDiff > 30_000L
                        val similarTimeMoreAccurate =
                            timeDiff >= -30_000L && loc.accuracy > 0f &&
                                (currentBest.accuracy <= 0f || loc.accuracy < currentBest.accuracy)
                        if (muchNewer || similarTimeMoreAccurate) {
                            best = loc
                        }
                    }
                }
            }
            return best
        }

        fun calculateBearingAndDistance(
            fromLat: Double,
            fromLon: Double,
            toLat: Double,
            toLon: Double
        ): BearingDistanceResult {
            val results = FloatArray(3)
            Location.distanceBetween(fromLat, fromLon, toLat, toLon, results)
            val fromLoc = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = fromLat
                longitude = fromLon
            }
            val toLoc = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = toLat
                longitude = toLon
            }
            val bearing = (fromLoc.bearingTo(toLoc) + 360f) % 360f
            return BearingDistanceResult(
                distanceMeters = results[0].coerceAtLeast(0f),
                bearingDegrees = bearing,
                cardinalLabel = degreesToCardinalEs(bearing)
            )
        }

        fun degreesToCardinalEs(degrees: Float): String {
            val normalized = ((degrees % 360f) + 360f) % 360f
            val labels = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
            val index = (((normalized + 22.5f) % 360f) / 45f).toInt().coerceIn(0, 7)
            return labels[index]
        }

        fun formatDistanceMeters(meters: Float): String {
            return if (meters >= 1000f) {
                String.format("%.2f km", meters / 1000f)
            } else {
                "${meters.toInt()} m"
            }
        }
    }
}
