package inc.combustion.example.details

import inc.combustion.example.prediction.CsvExportNaming

import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import inc.combustion.example.BuildConfig
import inc.combustion.example.CarryoverPredictionResult
import inc.combustion.example.CarryoverPredictor
import inc.combustion.example.LOG_TAG
import inc.combustion.example.components.ProbeState
import inc.combustion.example.components.ThermalDoseIntegrator
import inc.combustion.framework.service.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

class DetailsViewModel (
    val serialNumber: String,
    private val deviceManager: DeviceManager,
    temperatureUnitsConversion: (Double) -> Double
) : ViewModel() {

    private var collectJob: Job? = null
    private var pendingTargetTemperatureC: Double? = null

    val probeState = ProbeState(serialNumber, temperatureUnitsConversion)
    val probeData = mutableStateListOf<LoggedProbeDataPoint>()
    val probeDataStartTimestamp = mutableStateOf(Date())

    val predictionTargetTemperatureC: Double
        get() = probeState.getEffectiveTargetTempC()

    companion object {
        const val MINIMUM_PREDICTION_SETPOINT_CELSIUS = DeviceManager.MINIMUM_PREDICTION_SETPOINT_CELSIUS
        const val MAXIMUM_PREDICTION_SETPOINT_CELSIUS = DeviceManager.MAXIMUM_PREDICTION_SETPOINT_CELSIUS
    }

    init {
        updateProbeState(null)
        viewModelScope.launch {
            deviceManager.probeFlow(serialNumber)?.collect { it ->
                val recordCount = deviceManager.recordsDownloaded(serialNumber)

                updateProbeState(it)

                if (it.connectionState == DeviceConnectionState.CONNECTED) {
                    pendingTargetTemperatureC?.let { pendingC ->
                        pendingTargetTemperatureC = null
                        deviceManager.setRemovalPrediction(serialNumber, pendingC) { success ->
                            if (!success) {
                                Log.e(LOG_TAG, "Failed to send queued removal prediction $pendingC ($serialNumber)")
                            }
                        }
                    }
                }

                if (it.uploadState is ProbeUploadState.ProbeUploadComplete) {
                    if (collectJob == null) {
                        probeData.clear()
                        probeDataStartTimestamp.value = deviceManager.logStartTimestampForDevice(serialNumber)

                        val flow = deviceManager.createLogFlowForDevice(serialNumber)
                        collectJob = viewModelScope.launch {
                            flow.collect { log ->
                                probeData.add(log)
                            }
                        }
                    }
                } else {
                    if (it.uploadState !is ProbeUploadState.ProbeUploadInProgress) {
                        collectJob?.cancel()
                        collectJob = null
                    }

                    if (recordCount > probeData.count()) {
                        val logs = deviceManager.exportLogsForDevice(serialNumber)
                        if (!logs.isNullOrEmpty()) {
                            probeDataStartTimestamp.value = deviceManager.logStartTimestampForDevice(serialNumber)
                            probeData.clear()
                            probeData.addAll(logs)
                        }
                    }
                }
            }
        }
    }

    class Factory(
        private val deviceManager: DeviceManager,
        private val serialNumber: String,
        private val temperatureUnitsConversion: (Double) -> Double
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(DetailsViewModel::class.java)) {
                @Suppress("UNCHECKED_CAST")
                return DetailsViewModel(serialNumber, deviceManager, temperatureUnitsConversion) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    fun toggleConnection() {
        when (probeState.connectionState.value) {
            ProbeState.ConnectionState.ADVERTISING_CONNECTABLE -> deviceManager.connect(serialNumber)
            ProbeState.ConnectionState.CONNECTED -> deviceManager.disconnect(serialNumber)
            else -> Log.d(LOG_TAG, "No toggle action $serialNumber is ${probeState.connectionState.value}")
        }
    }

    fun setProbeColor(color: ProbeColor) {
        deviceManager.setProbeColor(serialNumber, color) {
            if (!it) Log.e(LOG_TAG, "Failed to set probe color ($serialNumber)")
        }
    }

    fun setProbeID(id: ProbeID) {
        deviceManager.setProbeID(serialNumber, id) {
            if (!it) Log.e(LOG_TAG, "Failed to set probe ID ($serialNumber)")
        }
    }

    private fun fitTauSeconds(samples: List<Pair<Double, Double>>): Double? {
        val window = samples.takeLast(24).filter { it.second > 0.001 }
        if (window.size < 8) return null
        val n = window.size.toDouble()
        var sumX = 0.0; var sumY = 0.0; var sumXX = 0.0; var sumXY = 0.0
        for ((x, rate) in window) {
            val y = ln(rate)
            sumX += x; sumY += y; sumXX += x * x; sumXY += x * y
        }
        val denom = n * sumXX - sumX * sumX
        if (abs(denom) < 1e-6) return null
        val slope = (n * sumXY - sumX * sumY) / denom
        return if (slope < -0.0005) -1.0 / slope else null
    }

    private fun slidingSlope(window: ArrayList<Pair<Double, Double>>, tSec: Double, coreC: Double): Double {
        window.add(tSec to coreC)
        while (window.size > 1 && (tSec - window.first().first) > 25.0) window.removeAt(0)
        val n = window.size
        if (n < 2) return 0.0
        val span = window.last().first - window.first().first
        if (span < 1.0) return 0.0
        if (n < 3 || span < 10.0) return (window.last().second - window.first().second) / span
        val t0 = window.first().first
        var sumX = 0.0; var sumY = 0.0; var sumXX = 0.0; var sumXY = 0.0
        for ((t, y) in window) {
            val x = t - t0
            sumX += x; sumY += y; sumXX += x * x; sumXY += x * y
        }
        val denom = n * sumXX - sumX * sumX
        return if (abs(denom) > 1e-6) (n * sumXY - sumX * sumY) / denom else 0.0
    }

    private fun selectBestAxialProfile(rawVals: List<Double>, coreIdx: Int, surfIdx: Int, coreC: Double): Pair<DoubleArray, Double> {
        val handleProfile = if (coreIdx < surfIdx && surfIdx in 0..7) {
            DoubleArray(surfIdx - coreIdx + 1) { i -> rawVals.getOrElse(coreIdx + i) { coreC } }
        } else null
        val tipProfile = if (coreIdx > 0) {
            DoubleArray(coreIdx + 1) { i -> rawVals.getOrElse(coreIdx - i) { coreC } }
        } else null

        val handleMax = handleProfile?.maxOrNull() ?: Double.NEGATIVE_INFINITY
        val tipMax = tipProfile?.maxOrNull() ?: Double.NEGATIVE_INFINITY

        return when {
            handleProfile != null && handleMax >= tipMax ->
                handleProfile to max(0.012, (handleProfile.size - 1) * CarryoverPredictor.SENSOR_SPACING_METERS)
            tipProfile != null ->
                tipProfile to max(0.012, (tipProfile.size - 1) * CarryoverPredictor.SENSOR_SPACING_METERS)
            else ->
                doubleArrayOf(coreC, coreC) to 0.012
        }
    }

    fun getShareData(): Pair<String, String> {
        val appVersionName = "${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} ${BuildConfig.BUILD_TYPE}"
        val probe = deviceManager.probe(probeState.serialNumber)
        val logs = deviceManager.exportLogsForDevice(probeState.serialNumber)?.takeIf { it.isNotEmpty() }
            ?: probeData.toList()

        val csvVersion = 5
        val sb = StringBuilder()
        val serial = probe?.serialNumber ?: probeState.serialNumber
        val firmwareVersion = probe?.fwVersion?.toString() ?: probeState.firmwareVersion.value ?: "UNKNOWN"
        val hardwareVersion = probe?.hwRevision ?: probeState.hardwareRevision.value ?: "UNKNOWN"
        val samplePeriod = probe?.sessionInfo?.samplePeriod ?: 0u
        val frameworkVersion = "Android ${inc.combustion.framework.Combustion.FRAMEWORK_VERSION_NAME} ${inc.combustion.framework.Combustion.FRAMEWORK_BUILD_TYPE}"

        val now = java.time.LocalDateTime.now()
        val headerDateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val createdDateTime = now.format(headerDateTimeFormatter)

        val meatType = probeState.selectedMeatType.value
        val restingEnv = probeState.selectedRestingEnvironment.value
        val isWrapped = restingEnv.isInsulated
        val currentAlpha = probeState.effectiveDiffusivityState.value
        val effectiveTargetC = probeState.getEffectiveTargetTempC()

        sb.appendLine("Combustion Inc. Probe Data")
        sb.appendLine("App: $appVersionName")
        sb.appendLine("CSV version: $csvVersion")
        sb.appendLine("Probe S/N: $serial")
        sb.appendLine("Probe FW version: $firmwareVersion")
        sb.appendLine("Probe HW revision: $hardwareVersion")
        sb.appendLine("Framework: $frameworkVersion")
        sb.appendLine("Sample Period: $samplePeriod")
        sb.appendLine("Created: $createdDateTime")
        sb.appendLine("Glide Path Meat Type: ${meatType.name} (${meatType.displayName})")
        sb.appendLine("Resting Environment Preset: ${restingEnv.name} (${restingEnv.displayName})")
        sb.appendLine("Solver Mode: ${probeState.solverModeLabel.value}")
        sb.appendLine("Wrapped / Insulated: $isWrapped")
        sb.appendLine(String.format(Locale.US, "Calibrated Effective Diffusivity (m2/s): %.4e", currentAlpha))
        sb.appendLine(String.format(Locale.US, "Surface Moisture Factor (phi_w): %.3f", probeState.surfaceMoisturePhiState.value))
        sb.appendLine("Current Suggested Pull Temp: ${probeState.suggestedPullTemp.value}")
        sb.appendLine("Current Time To Peak: ${probeState.timeToPeakMinutes.value}")
        sb.appendLine(
            String.format(
                Locale.US,
                "USDA FSIS Salmonella Log10 Kill (Live -> Projected Post-Rest): %.2f -> %.2f",
                probeState.livePasteurizationLog10.value,
                probeState.projectedRestPasteurizationLog10.value
            )
        )
        sb.appendLine(String.format(Locale.US, "Arrhenius Collagen Conversion (%%): %.2f", probeState.collagenConversionPct.value))
        sb.appendLine()

        sb.appendLine(
            "Timestamp,SessionID,SequenceNumber,T1,T2,T3,T4,T5,T6,T7,T8," +
                "VirtualCoreTemperature,VirtualSurfaceTemperature,VirtualAmbientTemperature," +
                "EstimatedCoreTemperature,PredictionSetPoint,VirtualCoreSensor,VirtualSurfaceSensor," +
                "VirtualAmbientSensor,PredictionState,PredictionMode,PredictionType,PredictionValueSeconds," +
                "MeatType,IsWrapped,EffectiveDiffusivity_m2s,PredictedRestingPeakCoreC,PredictedCarryoverRiseC,SuggestedPullTempC," +
                "RestingEnvironment,TimeToPeakMin,SurfaceMoisturePhi,PasteurizationLiveLog10,PasteurizationProjectedRestLog10,CollagenConversionPct,FlipOrLidEvent,SolverMode"
        )

        val predictor = CarryoverPredictor()

        if (logs.isNotEmpty()) {
            val startTime = logs.first().timestamp.time
            var runningAlpha = meatType.diffusivity
            var runningPhi = 0.85
            var runningLiveLog10 = 0.0
            var runningComeUpMin = 0.0
            var runningIntactCollagen = 1.0
            var prevTemps: DoubleArray? = null
            var prevTimestampMs = startTime
            var prevCoreC: Double? = null
            var prevAmbC: Double? = null
            var dCoreEma = 0.0
            var recentCookingAmbC = 23.0
            var orthoActive = false
            var orthoEnterStreak = 0
            var orthoExitStreak = 0
            var inRest = false
            var negAmbStreak = 0
            var steadyHotStreak = 0
            var restStartMs = 0L
            var peakInRest = 0.0
            var coolStreak = 0
            var flatRestSecs = 0.0
            var dCorePull = 0.01
            var lAtPull = 0.014
            val coreWindow = ArrayList<Pair<Double, Double>>()
            val restSamples = ArrayList<Pair<Double, Double>>()

            logs.forEach { dataPoint ->
                val timestamp = dataPoint.timestamp.time
                val elapsed = (timestamp - startTime) / 1000.0f
                val dtSec = ((timestamp - prevTimestampMs) / 1000.0).coerceAtLeast(1.0)
                val rawVals = dataPoint.temperatures.values

                val coreIdx = dataPoint.virtualCoreSensor.ordinal.coerceIn(0, 6)
                val surfIdx = (dataPoint.virtualSurfaceSensor.ordinal + 3).coerceIn(0, 7)
                val coreTempC = dataPoint.virtualCoreTemperature
                val surfTempC = dataPoint.virtualSurfaceTemperature
                val ambTempC = dataPoint.virtualAmbientTemperature

                val dAmbRaw = prevAmbC?.let { (ambTempC - it) / dtSec } ?: 0.0
                dCoreEma = slidingSlope(coreWindow, elapsed.toDouble(), coreTempC)
                if (!inRest) {
                    recentCookingAmbC = if (prevAmbC == null) ambTempC else 0.25 * ambTempC + 0.75 * recentCookingAmbC
                }

                var maxIntC = coreTempC
                for (k in 0..6) {
                    val v = rawVals.getOrElse(k) { coreTempC }
                    if (v > maxIntC) maxIntC = v
                }

                val vAxial = predictor.computeAxialConductionRateCPerS(rawVals, coreIdx, runningAlpha)
                val vPerp = (dCoreEma - vAxial).coerceAtLeast(0.0)
                val wantOrtho = (dCoreEma > 0.004) && (dCoreEma > 2.0 * max(vAxial, 0.0015)) && (ambTempC > coreTempC + 10.0)
                if (wantOrtho) {
                    orthoEnterStreak++; orthoExitStreak = 0
                    if (orthoEnterStreak >= 3) orthoActive = true
                } else {
                    orthoExitStreak++; orthoEnterStreak = 0
                    if (orthoExitStreak >= 5) orthoActive = false
                }
                val isOrtho = orthoActive

                var rowEvent = "Steady Heat"
                if (!inRest && coreTempC > 35.0 && dAmbRaw < -0.15) {
                    negAmbStreak++
                    if (negAmbStreak >= 2) {
                        inRest = true
                        restStartMs = timestamp
                        steadyHotStreak = 0
                        peakInRest = coreTempC
                        coolStreak = 0
                        flatRestSecs = 0.0
                        dCorePull = max(dCoreEma, 0.005)
                        lAtPull = predictor.buildOrthogonalSlabProfile(
                            coreTempC = coreTempC,
                            vPerpCPerS = max(vPerp, dCoreEma * 0.85),
                            alpha = runningAlpha,
                            ambientTempC = max(ambTempC, recentCookingAmbC),
                            maxInternalTempC = maxIntC
                        ).halfThicknessMeters
                        restSamples.clear()
                        rowEvent = "Removed / Resting"
                    }
                } else if (!inRest) {
                    negAmbStreak = 0
                    if (dAmbRaw < -0.35) rowEvent = "Lid Opened"
                } else {
                    if (dAmbRaw > -0.05 && ambTempC > surfTempC + 15.0) {
                        steadyHotStreak++
                    } else {
                        steadyHotStreak = 0
                    }

                    if ((dAmbRaw > 0.25 && ambTempC > surfTempC + 20.0) || steadyHotStreak >= 3) {
                        inRest = false
                        negAmbStreak = 0
                        steadyHotStreak = 0
                        coolStreak = 0
                        flatRestSecs = 0.0
                        rowEvent = "Steady Heat"
                    } else {
                        if (coreTempC > peakInRest + 0.02) {
                            peakInRest = coreTempC
                            coolStreak = 0
                            flatRestSecs = 0.0
                        } else {
                            if (coreTempC <= peakInRest - 0.10) coolStreak++ else coolStreak = 0
                            if (dCoreEma <= 0.0005) flatRestSecs += dtSec else flatRestSecs = 0.0
                        }
                        val tRestSec = ((timestamp - restStartMs) / 1000.0).coerceAtLeast(0.0)
                        if (dCoreEma > 0.001) {
                            restSamples.add(tRestSec to dCoreEma)
                            if (restSamples.size > 36) restSamples.removeAt(0)
                        }
                        rowEvent = if (coolStreak >= 3 || flatRestSecs >= 60.0) "Post-Peak Cooling" else "Removed / Resting"
                    }
                }

                val estimatedAlpha = predictor.estimateEffectiveDiffusivity(
                    currentTemps = rawVals,
                    prevTemps = prevTemps,
                    dtSeconds = dtSec,
                    coreIndex = coreIdx,
                    surfaceIndex = surfIdx,
                    baseDiffusivity = meatType.diffusivity,
                    meatType = meatType,
                    isOrthogonalHeating = isOrtho || inRest
                )
                runningAlpha = 0.25 * estimatedAlpha + 0.75 * runningAlpha

                val effSurfForPhi = if (isOrtho) {
                    max(
                        surfTempC,
                        predictor.buildOrthogonalSlabProfile(
                            coreTempC = coreTempC,
                            vPerpCPerS = vPerp,
                            alpha = runningAlpha,
                            ambientTempC = max(ambTempC, recentCookingAmbC),
                            maxInternalTempC = maxIntC
                        ).estimatedSurfaceTempC
                    )
                } else {
                    surfTempC
                }
                val subSurfTempC = rawVals.getOrElse((surfIdx - 1).coerceAtLeast(0)) { surfTempC }

                runningPhi = predictor.estimateSurfaceMoisturePhi(
                    surfaceTempC = effSurfForPhi,
                    subSurfaceTempC = subSurfTempC,
                    ambientTempC = ambTempC,
                    previousPhi = runningPhi,
                    dtSeconds = dtSec,
                    isWrapped = isWrapped
                )

                if (coreTempC in 10.0..54.44) runningComeUpMin += dtSec / 60.0
                val slowComeUpPenalty = runningComeUpMin > 120.0
                runningLiveLog10 = (runningLiveLog10 +
                    ThermalDoseIntegrator.salmonellaLog10RatePerSecond(coreTempC, meatType, slowComeUpPenalty) * dtSec).coerceAtMost(15.0)

                val kColl = ThermalDoseIntegrator.collagenHydrolysisRatePerSecond(0.6 * coreTempC + 0.4 * effSurfForPhi)
                if (kColl > 0.0) runningIntactCollagen *= exp(-kColl * dtSec)
                val rowCollagenPct = ((1.0 - runningIntactCollagen) * 100.0).coerceIn(0.0, 100.0)

                val rowTargetC = if (dataPoint.predictionSetPointTemperature > 0.0) {
                    dataPoint.predictionSetPointTemperature
                } else {
                    effectiveTargetC
                }

                val rowMode: String
                val restingResult: CarryoverPredictionResult = when {
                    coreTempC < 25.0 && surfTempC <= restingEnv.ambientTempC + 2.0 && dCoreEma < 0.005 -> {
                        rowMode = "COLD"
                        CarryoverPredictionResult(coreTempC, 0.0, rowTargetC, doubleArrayOf(coreTempC), 2.0)
                    }
                    inRest && (coolStreak >= 3 || flatRestSecs >= 60.0) -> {
                        rowMode = "POST_PEAK"
                        CarryoverPredictionResult(coreTempC, 0.0, rowTargetC, doubleArrayOf(coreTempC), 2.0)
                    }
                    inRest -> {
                        rowMode = "REST_LIVE"
                        val slab = predictor.buildOrthogonalSlabProfile(
                            coreTempC = coreTempC,
                            vPerpCPerS = max(vPerp, dCoreEma * 0.85),
                            alpha = runningAlpha,
                            ambientTempC = max(ambTempC, recentCookingAmbC),
                            maxInternalTempC = maxIntC,
                            fixedHalfThicknessMeters = lAtPull
                        )
                        val cnRes = predictor.predictRestingTrajectory(
                            profile = slab.profileC,
                            radiusMeters = lAtPull,
                            alpha = runningAlpha,
                            meatType = meatType,
                            restingEnvironment = restingEnv,
                            surfaceMoisturePhi = runningPhi,
                            targetTempC = rowTargetC,
                            geometryShapeFactor = 0
                        )
                        val tRestSec = ((timestamp - restStartMs) / 1000.0).coerceAtLeast(0.0)
                        val tauPrior = max(25.0, 0.72 * lAtPull * lAtPull / (PI * PI * max(8.0e-8, runningAlpha)))
                        val minRestForFit = max(35.0, 0.25 * tauPrior)
                        if (restSamples.size >= 8 && tRestSec >= minRestForFit && dCoreEma < 0.80 * dCorePull && dCoreEma > 0.001) {
                            val tauFit = (fitTauSeconds(restSamples) ?: tauPrior).coerceIn(0.5 * tauPrior, 1.5 * tauPrior)
                            val expPk = coreTempC + dCoreEma * tauFit
                            val expTpk = max(6.0, tauFit * ln(max(1.05, dCoreEma / 0.0015)))
                            val pk = 0.75 * expPk + 0.25 * cnRes.peakCoreTempC
                            val tpk = 0.75 * expTpk + 0.25 * cnRes.timeToPeakSeconds
                            CarryoverPredictionResult(pk, tpk, rowTargetC - (pk - coreTempC).coerceAtLeast(0.0), cnRes.restingCoreTrajectoryC, cnRes.dtStepSeconds)
                        } else {
                            cnRes
                        }
                    }
                    isOrtho -> {
                        rowMode = "ORTHO_SLAB"
                        val slab = predictor.buildOrthogonalSlabProfile(
                            coreTempC = coreTempC,
                            vPerpCPerS = vPerp,
                            alpha = runningAlpha,
                            ambientTempC = max(ambTempC, recentCookingAmbC),
                            maxInternalTempC = maxIntC
                        )
                        predictor.predictRestingTrajectory(
                            profile = slab.profileC,
                            radiusMeters = slab.halfThicknessMeters,
                            alpha = runningAlpha,
                            meatType = meatType,
                            restingEnvironment = restingEnv,
                            surfaceMoisturePhi = runningPhi,
                            targetTempC = rowTargetC,
                            geometryShapeFactor = 0
                        )
                    }
                    else -> {
                        rowMode = "AXIAL_1D"
                        val (activeProfile, radialMeters) = selectBestAxialProfile(rawVals, coreIdx, surfIdx, coreTempC)
                        predictor.predictRestingTrajectory(
                            profile = activeProfile,
                            radiusMeters = radialMeters,
                            alpha = runningAlpha,
                            meatType = meatType,
                            restingEnvironment = restingEnv,
                            surfaceMoisturePhi = runningPhi,
                            targetTempC = rowTargetC,
                            geometryShapeFactor = 1
                        )
                    }
                }

                prevTemps = DoubleArray(8) { idx -> rawVals.getOrElse(idx) { 0.0 } }
                prevTimestampMs = timestamp
                prevCoreC = coreTempC
                prevAmbC = ambTempC

                val peakCoreC = restingResult.peakCoreTempC
                val carryoverRiseC = (peakCoreC - coreTempC).coerceAtLeast(0.0)
                val suggestedPullC = restingResult.pullTempC
                val timeToPeakMin = restingResult.timeToPeakSeconds / 60.0
                val restLog10Add = ThermalDoseIntegrator.integrateTrajectorySalmonellaLog10(
                    restingResult.restingCoreTrajectoryC, restingResult.dtStepSeconds, meatType, slowComeUpPenalty
                )
                val projectedRestLog10 = (runningLiveLog10 + restLog10Add).coerceAtMost(15.0)

                sb.appendLine(
                    String.format(
                        Locale.US,
                        "%.3f,%s,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%s,%s,%s,%s,%s,%s,%d,%s,%b,%.4e,%.2f,%.2f,%.2f,%s,%.2f,%.3f,%.2f,%.2f,%.2f,%s,%s",
                        elapsed,
                        dataPoint.sessionId.toString(),
                        dataPoint.sequenceNumber.toString(),
                        rawVals[0], rawVals[1], rawVals[2], rawVals[3],
                        rawVals[4], rawVals[5], rawVals[6], rawVals[7],
                        coreTempC, surfTempC, ambTempC,
                        dataPoint.estimatedCoreTemperature,
                        dataPoint.predictionSetPointTemperature,
                        dataPoint.virtualCoreSensor.toString(),
                        dataPoint.virtualSurfaceSensor.toString(),
                        dataPoint.virtualAmbientSensor.toString(),
                        dataPoint.predictionState.toString(),
                        dataPoint.predictionMode.toString(),
                        dataPoint.predictionType.toString(),
                        dataPoint.predictionValueSeconds.toInt(),
                        meatType.name, isWrapped, runningAlpha,
                        peakCoreC, carryoverRiseC, suggestedPullC,
                        restingEnv.name, timeToPeakMin, runningPhi,
                        runningLiveLog10, projectedRestLog10, rowCollagenPct,
                        rowEvent, rowMode
                    )
                )
            }
        } else {
            val temps = probeState.temperaturesCelsius.toList()
            val coreTempC = probeState.rawCoreTemperatureC.value
            val peakCoreC = probeState.rawPredictedRestingPeakC.value.takeIf { it > 0.0 } ?: coreTempC
            val carryoverRiseC = (peakCoreC - coreTempC).coerceAtLeast(0.0)
            val suggestedPullC = effectiveTargetC - carryoverRiseC

            sb.appendLine(
                String.format(
                    Locale.US,
                    "%.3f,%s,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%s,%s,%s,%s,%s,%s,%d,%s,%b,%.4e,%.2f,%.2f,%.2f,%s,%.2f,%.3f,%.2f,%.2f,%.2f,%s,%s",
                    0.0f,
                    probe?.sessionInfo?.sessionID?.toString() ?: "LIVE",
                    probe?.maxSequenceNumber?.toString() ?: "0",
                    temps.getOrElse(0) { 0.0 }, temps.getOrElse(1) { 0.0 }, temps.getOrElse(2) { 0.0 }, temps.getOrElse(3) { 0.0 },
                    temps.getOrElse(4) { 0.0 }, temps.getOrElse(5) { 0.0 }, temps.getOrElse(6) { 0.0 }, temps.getOrElse(7) { 0.0 },
                    coreTempC,
                    probeState.rawSurfaceTemperatureC.value,
                    probeState.rawAmbientTemperatureC.value,
                    probe?.estimatedCoreCelsius ?: coreTempC,
                    effectiveTargetC,
                    probeState.virtualCoreSensor.value.ifEmpty { "T1" },
                    probeState.virtualSurfaceSensor.value.ifEmpty { "T4" },
                    probeState.virtualAmbientSensor.value.ifEmpty { "T8" },
                    probeState.predictionState.value.ifEmpty { "NONE" },
                    probeState.predictionMode.value.ifEmpty { "NONE" },
                    probeState.predictionType.value.ifEmpty { "NONE" },
                    probe?.predictionSeconds?.toInt() ?: 0,
                    meatType.name, isWrapped, currentAlpha,
                    peakCoreC, carryoverRiseC, suggestedPullC,
                    restingEnv.name, probeState.rawTimeToPeakMinutes.value, probeState.surfaceMoisturePhiState.value,
                    probeState.livePasteurizationLog10.value, probeState.projectedRestPasteurizationLog10.value,
                    probeState.collagenConversionPct.value,
                    probeState.lastFlipOrLidEvent.value, probeState.solverModeLabel.value
                )
            )
        }

        val fileDateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
        val recommendedFileName = CsvExportNaming.buildRecommendedFileName(
            serialNumber = serial,
            versionName = BuildConfig.VERSION_NAME,
            formattedTimestamp = now.format(fileDateTimeFormatter)
        )

        return recommendedFileName to sb.toString()
    }

    fun setRemovalPrediction(removalTemperatureC: Double) {
        probeState.applyUserTargetTemperatureC(removalTemperatureC)
        when (probeState.connectionState.value) {
            ProbeState.ConnectionState.CONNECTED -> {
                deviceManager.setRemovalPrediction(serialNumber, removalTemperatureC) {
                    if (!it) Log.e(LOG_TAG, "Failed to set removal prediction to $removalTemperatureC ($serialNumber)")
                }
            }
            ProbeState.ConnectionState.ADVERTISING_CONNECTABLE -> {
                pendingTargetTemperatureC = removalTemperatureC
                deviceManager.connect(serialNumber)
            }
            else -> {
                pendingTargetTemperatureC = removalTemperatureC
                deviceManager.setRemovalPrediction(serialNumber, removalTemperatureC) {
                    if (!it) Log.d(LOG_TAG, "Target $removalTemperatureC saved locally ($serialNumber)")
                }
            }
        }
    }

    fun cancelPrediction() {
        pendingTargetTemperatureC = null
        probeState.clearUserTargetTemperature()
        deviceManager.cancelPrediction(serialNumber) {
            if (!it) Log.e(LOG_TAG, "Failed to cancel prediction ($serialNumber)")
        }
    }

    private fun updateProbeState(probe: Probe?) {
        val recordCount = deviceManager.recordsDownloaded(serialNumber)
        (probe ?: deviceManager.probe(serialNumber))?.let {
            probeState.updateProbeState(it, recordCount)
        }
    }
}
