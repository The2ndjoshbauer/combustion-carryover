package inc.combustion.example.details

import android.content.res.AssetManager
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import inc.combustion.example.BuildConfig
import inc.combustion.example.CarryoverPredictor
import inc.combustion.example.LOG_TAG
import inc.combustion.example.components.ProbeState
import inc.combustion.example.components.ThermalDoseIntegrator
import inc.combustion.example.prediction.ApogeeEngine
import inc.combustion.example.prediction.CsvExportNaming
import inc.combustion.example.prediction.DemoCookCatalog
import inc.combustion.example.prediction.DemoCookScenario
import inc.combustion.example.prediction.DemoCsvParser
import inc.combustion.example.prediction.DemoCsvRow
import inc.combustion.framework.service.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

class DetailsViewModel(
    val serialNumber: String,
    private val deviceManager: DeviceManager,
    temperatureUnitsConversion: (Double) -> Double,
    private val assetManager: AssetManager? = null
) : ViewModel() {

    private var collectJob: Job? = null
    private var demoLoopJob: Job? = null
    private var pendingTargetTemperatureC: Double? = null

    val probeState = ProbeState(serialNumber, temperatureUnitsConversion)
    val probeData = mutableStateListOf<LoggedProbeDataPoint>()
    val probeDataStartTimestamp = mutableStateOf(Date())
    val isExportingCsv = mutableStateOf(false)

    // Hardware-free Demo Replay state
    val demoScenario: DemoCookScenario? = DemoCookCatalog.findBySerial(serialNumber)
    val isDemoMode: Boolean = demoScenario != null
    val demoIsPlaying = mutableStateOf(true)
    val demoSpeedMultiplier = mutableStateOf(10)
    val demoCurrentIndex = mutableStateOf(0)
    val demoTotalRows = mutableStateOf(0)
    val demoElapsedSec = mutableStateOf(0.0)
    val demoTotalSec = mutableStateOf(0.0)

    private var demoRows: List<DemoCsvRow> = emptyList()
    private var demoOriginMs: Long = System.currentTimeMillis()

    val predictionTargetTemperatureC: Double
        get() = probeState.getEffectiveTargetTempC()

    companion object {
        const val MINIMUM_PREDICTION_SETPOINT_CELSIUS = DeviceManager.MINIMUM_PREDICTION_SETPOINT_CELSIUS
        const val MAXIMUM_PREDICTION_SETPOINT_CELSIUS = DeviceManager.MAXIMUM_PREDICTION_SETPOINT_CELSIUS
    }

    init {
        if (isDemoMode) {
            initDemoReplay()
        } else {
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
    }

    class Factory(
        private val deviceManager: DeviceManager,
        private val serialNumber: String,
        private val temperatureUnitsConversion: (Double) -> Double,
        private val assetManager: AssetManager? = null
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(DetailsViewModel::class.java)) {
                @Suppress("UNCHECKED_CAST")
                return DetailsViewModel(serialNumber, deviceManager, temperatureUnitsConversion, assetManager) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    // -------------------------------------------------------------------------
    // Demo Replay Playback Controller (No Thermometer Required)
    // -------------------------------------------------------------------------
    private fun initDemoReplay() {
        val scenario = demoScenario ?: return
        val assets = assetManager ?: return

        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    DemoCsvParser.loadFromAssets(assets, scenario.assetFileName)
                } catch (e: Exception) {
                    Log.e(LOG_TAG, "Failed to load demo cook ${scenario.assetFileName}: $e")
                    emptyList()
                }
            }
            if (loaded.isEmpty()) return@launch
            demoRows = loaded
            demoTotalRows.value = loaded.size
            demoTotalSec.value = loaded.last().timestampSec
            demoOriginMs = System.currentTimeMillis()
            probeState.resetForSimulation(
                meatType = scenario.defaultMeatType,
                restingEnvironment = scenario.defaultRestingEnv,
                targetTempC = scenario.defaultTargetC
            )
            // Start at row 0 and begin playback automatically at 10x
            applyDemoFrame(0, isCatchUp = false)
            demoIsPlaying.value = true
            startDemoLoop()
        }
    }

    private fun startDemoLoop() {
        demoLoopJob?.cancel()
        demoLoopJob = viewModelScope.launch {
            while (isActive && demoIsPlaying.value && demoRows.isNotEmpty()) {
                val nextIdx = demoCurrentIndex.value + 1
                if (nextIdx >= demoRows.size) {
                    demoIsPlaying.value = false
                    break
                }
                val speed = demoSpeedMultiplier.value.coerceIn(1, 60)
                val dtRowMs = ((demoRows[nextIdx].timestampSec - demoRows[nextIdx - 1].timestampSec) * 1000.0)
                    .toLong()
                    .coerceIn(1000L, 10_000L)
                delay((dtRowMs / speed).coerceAtLeast(45L))
                if (!demoIsPlaying.value) break
                applyDemoFrame(nextIdx, isCatchUp = false)
            }
        }
    }

    private fun applyDemoFrame(index: Int, isCatchUp: Boolean) {
        if (demoRows.isEmpty()) return
        val safeIdx = index.coerceIn(0, demoRows.lastIndex)
        val row = demoRows[safeIdx]
        probeState.updateFromSimulatedSample(
            row = row,
            originMs = demoOriginMs,
            currentRowIndex = safeIdx,
            totalRows = demoRows.size,
            isCatchUp = isCatchUp
        )
        if (!isCatchUp) {
            demoCurrentIndex.value = safeIdx
            demoElapsedSec.value = row.timestampSec
        }
    }

    fun toggleDemoPlayback() {
        if (!isDemoMode || demoRows.isEmpty()) return
        if (demoIsPlaying.value) {
            demoIsPlaying.value = false
            demoLoopJob?.cancel()
        } else {
            if (demoCurrentIndex.value >= demoRows.lastIndex) {
                seekDemoToIndex(0)
            }
            demoIsPlaying.value = true
            startDemoLoop()
        }
    }

    fun setDemoSpeed(speed: Int) {
        demoSpeedMultiplier.value = speed.coerceIn(1, 60)
        if (demoIsPlaying.value) {
            startDemoLoop()
        }
    }

    fun restartDemo() {
        seekDemoToIndex(0)
        demoIsPlaying.value = true
        startDemoLoop()
    }

    fun jumpDemoToPrePull() {
        val scenario = demoScenario ?: return
        if (demoRows.isEmpty()) return
        var bestIdx = 0
        var bestDiff = Double.POSITIVE_INFINITY
        for (i in demoRows.indices) {
            val d = abs(demoRows[i].timestampSec - scenario.prePullJumpSec)
            if (d < bestDiff) {
                bestDiff = d
                bestIdx = i
            }
        }
        seekDemoToIndex(bestIdx)
        demoIsPlaying.value = true
        startDemoLoop()
    }

    fun seekDemoToIndex(targetIdx: Int) {
        val scenario = demoScenario ?: return
        if (demoRows.isEmpty()) return
        val wasPlaying = demoIsPlaying.value
        demoLoopJob?.cancel()

        val clamped = targetIdx.coerceIn(0, demoRows.lastIndex)
        val currentTargetC = probeState.getEffectiveTargetTempC()
        val currentMeat = probeState.selectedMeatType.value
        val currentEnv = probeState.selectedRestingEnvironment.value

        probeState.resetForSimulation(
            meatType = currentMeat,
            restingEnvironment = currentEnv,
            targetTempC = currentTargetC
        )
        // Fast-replay 0..clamped-1 so ApogeeEngine wavefront dead time and pasteurization are exact
        for (k in 0 until clamped) {
            applyDemoFrame(k, isCatchUp = true)
        }
        applyDemoFrame(clamped, isCatchUp = false)

        if (wasPlaying && clamped < demoRows.lastIndex) {
            demoIsPlaying.value = true
            startDemoLoop()
        } else if (clamped >= demoRows.lastIndex) {
            demoIsPlaying.value = false
        }
    }

    fun toggleConnection() {
        if (isDemoMode) {
            toggleDemoPlayback()
            return
        }
        when (probeState.connectionState.value) {
            ProbeState.ConnectionState.ADVERTISING_CONNECTABLE -> deviceManager.connect(serialNumber)
            ProbeState.ConnectionState.CONNECTED -> deviceManager.disconnect(serialNumber)
            else -> Log.d(LOG_TAG, "No toggle action $serialNumber is ${probeState.connectionState.value}")
        }
    }

    fun setProbeColor(color: ProbeColor) {
        if (isDemoMode) {
            probeState.color.value = color.toString()
            return
        }
        deviceManager.setProbeColor(serialNumber, color) {
            if (!it) Log.e(LOG_TAG, "Failed to set probe color ($serialNumber)")
        }
    }

    fun setProbeID(id: ProbeID) {
        if (isDemoMode) {
            probeState.id.value = id.toString()
            return
        }
        deviceManager.setProbeID(serialNumber, id) {
            if (!it) Log.e(LOG_TAG, "Failed to set probe ID ($serialNumber)")
        }
    }

    private fun buildSyntheticRestTrajectory(
        currentCoreC: Double,
        predictedPeakC: Double,
        timeToPeakSeconds: Double,
        dtStepSeconds: Double = 2.0
    ): DoubleArray {
        val riseC = (predictedPeakC - currentCoreC).coerceAtLeast(0.0)
        if (timeToPeakSeconds < dtStepSeconds || riseC < 0.05) {
            return doubleArrayOf(currentCoreC)
        }
        val totalSeconds = (timeToPeakSeconds * 1.35).coerceAtMost(2400.0)
        val steps = (totalSeconds / dtStepSeconds).roundToInt().coerceIn(2, 1200)
        return DoubleArray(steps) { idx ->
            val u = (idx * dtStepSeconds) / timeToPeakSeconds
            val phi = if (u <= 1.0) {
                1.0 - max(0.0, 1.0 - u).pow(1.85)
            } else {
                1.0 - 0.28 * (u - 1.0).pow(1.5)
            }
            currentCoreC + riseC * phi.coerceIn(0.0, 1.0)
        }
    }

    /**
     * Generates the Apogee CSV export off the UI main thread so multi-hour roasts (3,000+ rows)
     * never freeze or trigger an Android ANR/crash on export.
     */
    fun exportShareDataAsync(onReady: (String, String) -> Unit) {
        if (isExportingCsv.value) return
        isExportingCsv.value = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    getShareData()
                }
                onReady(result.first, result.second)
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Async CSV export failed: $e")
            } finally {
                isExportingCsv.value = false
            }
        }
    }

    fun getShareData(): Pair<String, String> {
        val appVersionName = "${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} ${BuildConfig.BUILD_TYPE}"
        val probe = if (isDemoMode) null else deviceManager.probe(probeState.serialNumber)
        val logs = if (isDemoMode) {
            emptyList()
        } else {
            deviceManager.exportLogsForDevice(probeState.serialNumber)?.takeIf { it.isNotEmpty() }
                ?: probeData.toList()
        }

        val csvVersion = 5
        val sb = StringBuilder()
        val serial = probe?.serialNumber ?: probeState.serialNumber
        val firmwareVersion = probe?.fwVersion?.toString() ?: probeState.firmwareVersion.value ?: "UNKNOWN"
        val hardwareVersion = probe?.hwRevision ?: probeState.hardwareRevision.value ?: "UNKNOWN"
        val samplePeriod = if (isDemoMode) 5000u else (probe?.sessionInfo?.samplePeriod ?: 0u)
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
        sb.appendLine("Apogee Meat Type: ${meatType.name} (${meatType.displayName})")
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

        val exportApogee = ApogeeEngine(
            initialPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(restingEnv.name, isWrapped)
        )
        val predictor = CarryoverPredictor()

        if (isDemoMode && demoRows.isNotEmpty()) {
            val endIdx = demoCurrentIndex.value.coerceIn(0, demoRows.lastIndex)
            var runningLiveLog10 = 0.0
            var runningComeUpMin = 0.0
            var runningIntactCollagen = 1.0
            var prevTs = demoRows.first().timestampSec

            for (idx in 0..endIdx) {
                val r = demoRows[idx]
                val dtSec = (r.timestampSec - prevTs).coerceAtLeast(1.0)
                prevTs = r.timestampSec

                val pred = exportApogee.addSample(
                    ApogeeEngine.TelemetrySample(
                        timestampSec = r.timestampSec,
                        coreTempC = r.coreTempC,
                        surfaceTempC = r.surfaceTempC,
                        ambientTempC = r.ambientTempC,
                        t7TempC = r.temperaturesC.getOrElse(6) { r.surfaceTempC }
                    )
                )

                if (r.coreTempC in 10.0..54.44) runningComeUpMin += dtSec / 60.0
                val slowPenalty = runningComeUpMin > 120.0
                runningLiveLog10 = (runningLiveLog10 +
                    ThermalDoseIntegrator.salmonellaLog10RatePerSecond(r.coreTempC, meatType, slowPenalty) * dtSec).coerceAtMost(15.0)
                val kColl = ThermalDoseIntegrator.collagenHydrolysisRatePerSecond(0.6 * r.coreTempC + 0.4 * r.surfaceTempC)
                if (kColl > 0.0) runningIntactCollagen *= exp(-kColl * dtSec)
                val rowCollagenPct = ((1.0 - runningIntactCollagen) * 100.0).coerceIn(0.0, 100.0)

                val peakCoreC = max(r.coreTempC, pred.predictedPeakCoreC)
                val carryoverRiseC = (peakCoreC - r.coreTempC).coerceAtLeast(0.0)
                val suggestedPullC = effectiveTargetC - carryoverRiseC
                val timeToPeakMin = pred.estimatedTimeToPeakMin
                val traj = buildSyntheticRestTrajectory(r.coreTempC, peakCoreC, timeToPeakMin * 60.0)
                val projRestLog10 = (runningLiveLog10 +
                    ThermalDoseIntegrator.integrateTrajectorySalmonellaLog10(traj, 2.0, meatType, slowPenalty)).coerceAtMost(15.0)

                val rowMode = when (pred.phase) {
                    ApogeeEngine.CookPhase.COOKING -> if (pred.isInheritedReverseSear) "APOGEE_REV_SEAR" else "APOGEE_COOK"
                    ApogeeEngine.CookPhase.RESTING -> "APOGEE_REST"
                    ApogeeEngine.CookPhase.PEAKED -> "APOGEE_PEAKED"
                    ApogeeEngine.CookPhase.IDLE -> "APOGEE_IDLE"
                }
                val rowEvent = when (pred.phase) {
                    ApogeeEngine.CookPhase.RESTING -> "Removed / Resting"
                    ApogeeEngine.CookPhase.PEAKED -> "Post-Peak Cooling"
                    ApogeeEngine.CookPhase.COOKING -> if (pred.isInheritedReverseSear) "Reverse-Sear S2" else "Steady Heat"
                    ApogeeEngine.CookPhase.IDLE -> "Idle"
                }

                sb.appendLine(
                    String.format(
                        Locale.US,
                        "%.3f,%s,%d,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%s,%s,%s,%s,%s,%s,%d,%s,%b,%.4e,%.2f,%.2f,%.2f,%s,%.2f,%.3f,%.2f,%.2f,%.2f,%s,%s",
                        r.timestampSec, "DEMO", idx,
                        r.temperaturesC[0], r.temperaturesC[1], r.temperaturesC[2], r.temperaturesC[3],
                        r.temperaturesC[4], r.temperaturesC[5], r.temperaturesC[6], r.temperaturesC[7],
                        r.coreTempC, r.surfaceTempC, r.ambientTempC,
                        r.coreTempC, effectiveTargetC,
                        r.coreSensorName, r.surfaceSensorName, r.ambientSensorName,
                        r.predictionState.ifEmpty { pred.phase.name }, "TIME_TO_REMOVAL", "REMOVAL", 0,
                        meatType.name, isWrapped, currentAlpha,
                        peakCoreC, carryoverRiseC, suggestedPullC,
                        restingEnv.name, timeToPeakMin, probeState.surfaceMoisturePhiState.value,
                        runningLiveLog10, projRestLog10, rowCollagenPct,
                        rowEvent, rowMode
                    )
                )
            }
        } else if (logs.isNotEmpty()) {
            val startTime = logs.first().timestamp.time
            var runningAlpha = meatType.diffusivity
            var runningPhi = 0.85
            var runningLiveLog10 = 0.0
            var runningComeUpMin = 0.0
            var runningIntactCollagen = 1.0
            var prevTemps: DoubleArray? = null
            var prevTimestampMs = startTime

            logs.forEach { dataPoint ->
                val timestamp = dataPoint.timestamp.time
                val elapsedSec = (timestamp - startTime) / 1000.0
                val dtSec = ((timestamp - prevTimestampMs) / 1000.0).coerceAtLeast(1.0)
                val rawVals = dataPoint.temperatures.values

                val coreIdx = dataPoint.virtualCoreSensor.ordinal.coerceIn(0, 6)
                val surfIdx = (dataPoint.virtualSurfaceSensor.ordinal + 3).coerceIn(0, 7)
                val coreTempC = dataPoint.virtualCoreTemperature
                val surfTempC = dataPoint.virtualSurfaceTemperature
                val ambTempC = dataPoint.virtualAmbientTemperature
                val t7C = rawVals.getOrElse(6) { surfTempC }

                val pred = exportApogee.addSample(
                    ApogeeEngine.TelemetrySample(
                        timestampSec = elapsedSec,
                        coreTempC = coreTempC,
                        surfaceTempC = surfTempC,
                        ambientTempC = ambTempC,
                        t7TempC = t7C
                    )
                )

                val estimatedAlpha = predictor.estimateEffectiveDiffusivity(
                    currentTemps = rawVals,
                    prevTemps = prevTemps,
                    dtSeconds = dtSec,
                    coreIndex = coreIdx,
                    surfaceIndex = surfIdx,
                    baseDiffusivity = meatType.diffusivity,
                    meatType = meatType,
                    isOrthogonalHeating = pred.phase == ApogeeEngine.CookPhase.RESTING
                )
                runningAlpha = 0.25 * estimatedAlpha + 0.75 * runningAlpha

                val subSurfTempC = rawVals.getOrElse((surfIdx - 1).coerceAtLeast(0)) { surfTempC }
                runningPhi = predictor.estimateSurfaceMoisturePhi(
                    surfaceTempC = surfTempC,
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

                val kColl = ThermalDoseIntegrator.collagenHydrolysisRatePerSecond(0.6 * coreTempC + 0.4 * surfTempC)
                if (kColl > 0.0) runningIntactCollagen *= exp(-kColl * dtSec)
                val rowCollagenPct = ((1.0 - runningIntactCollagen) * 100.0).coerceIn(0.0, 100.0)

                val rowTargetC = if (dataPoint.predictionSetPointTemperature > 0.0) {
                    dataPoint.predictionSetPointTemperature
                } else {
                    effectiveTargetC
                }

                val peakCoreC = max(coreTempC, pred.predictedPeakCoreC)
                val carryoverRiseC = (peakCoreC - coreTempC).coerceAtLeast(0.0)
                val suggestedPullC = rowTargetC - carryoverRiseC
                val timeToPeakMin = pred.estimatedTimeToPeakMin
                val traj = buildSyntheticRestTrajectory(coreTempC, peakCoreC, timeToPeakMin * 60.0)
                val projectedRestLog10 = (runningLiveLog10 +
                    ThermalDoseIntegrator.integrateTrajectorySalmonellaLog10(traj, 2.0, meatType, slowComeUpPenalty)).coerceAtMost(15.0)

                val rowMode = when (pred.phase) {
                    ApogeeEngine.CookPhase.COOKING -> if (pred.isInheritedReverseSear) "APOGEE_REV_SEAR" else "APOGEE_COOK"
                    ApogeeEngine.CookPhase.RESTING -> "APOGEE_REST"
                    ApogeeEngine.CookPhase.PEAKED -> "APOGEE_PEAKED"
                    ApogeeEngine.CookPhase.IDLE -> "APOGEE_IDLE"
                }
                val rowEvent = when (pred.phase) {
                    ApogeeEngine.CookPhase.RESTING -> "Removed / Resting"
                    ApogeeEngine.CookPhase.PEAKED -> "Post-Peak Cooling"
                    ApogeeEngine.CookPhase.COOKING -> if (pred.isInheritedReverseSear) "Reverse-Sear S2" else "Steady Heat"
                    ApogeeEngine.CookPhase.IDLE -> "Idle"
                }

                prevTemps = DoubleArray(8) { idx -> rawVals.getOrElse(idx) { 0.0 } }
                prevTimestampMs = timestamp

                sb.appendLine(
                    String.format(
                        Locale.US,
                        "%.3f,%s,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%s,%s,%s,%s,%s,%s,%d,%s,%b,%.4e,%.2f,%.2f,%.2f,%s,%.2f,%.3f,%.2f,%.2f,%.2f,%s,%s",
                        elapsedSec,
                        dataPoint.sessionId.toString(),
                        dataPoint.sequenceNumber.toString(),
                        rawVals.getOrElse(0) { 0.0 }, rawVals.getOrElse(1) { 0.0 }, rawVals.getOrElse(2) { 0.0 }, rawVals.getOrElse(3) { 0.0 },
                        rawVals.getOrElse(4) { 0.0 }, rawVals.getOrElse(5) { 0.0 }, rawVals.getOrElse(6) { 0.0 }, rawVals.getOrElse(7) { 0.0 },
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
        if (isDemoMode) return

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
        if (isDemoMode) return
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
