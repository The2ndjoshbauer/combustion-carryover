package inc.combustion.example.components

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import inc.combustion.example.CarryoverPredictionResult
import inc.combustion.example.CarryoverPredictor
import inc.combustion.example.MeatType
import inc.combustion.example.RestingEnvironment
import inc.combustion.example.prediction.ApogeeEngine
import inc.combustion.example.prediction.DemoCsvRow
import inc.combustion.example.prediction.FsisPasteurization
import inc.combustion.framework.service.*
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

data class GlidePathSample(
    val timestampMs: Long,
    val temperaturesC: DoubleArray,
    val coreIndex: Int,
    val surfaceIndex: Int,
    val coreTempC: Double,
    val surfaceTempC: Double,
    val effectiveAlpha: Double,
    val predictedPeakCoreC: Double = coreTempC,
    val suggestedPullTempC: Double = coreTempC
)

object ThermalDoseIntegrator {
    private const val GAS_CONSTANT_R = 8.314462618
    private const val COLLAGEN_EA_J_PER_MOL = 156500.0
    private const val COLLAGEN_REF_TEMP_K = 353.15
    private const val COLLAGEN_REF_RATE_PER_SEC = 1.15e-4

    fun safetyCategoryFor(meatType: MeatType): FsisPasteurization.SafetyCategory =
        FsisPasteurization.SafetyCategory.fromMeatName(meatType.name)

    fun salmonellaLog10RatePerSecond(
        tempC: Double,
        meatType: MeatType,
        slowComeUpAdapted: Boolean = false
    ): Double {
        return FsisPasteurization.log10RatePerSecond(
            tempC = tempC,
            category = safetyCategoryFor(meatType),
            slowComeUpAdapted = slowComeUpAdapted
        )
    }

    fun remainingHoldSecondsAtTemp(
        tempC: Double,
        currentLog10: Double,
        meatType: MeatType,
        slowComeUpAdapted: Boolean = false
    ): Double? {
        return FsisPasteurization.remainingHoldSeconds(
            tempC = tempC,
            currentLog10 = currentLog10,
            category = safetyCategoryFor(meatType),
            slowComeUpAdapted = slowComeUpAdapted
        )
    }

    fun integrateTrajectorySalmonellaLog10(
        trajectoryC: DoubleArray,
        dtSeconds: Double,
        meatType: MeatType,
        slowComeUpAdapted: Boolean = false
    ): Double {
        if (trajectoryC.isEmpty() || dtSeconds <= 0.0) return 0.0
        var sumLog10 = 0.0
        for (i in trajectoryC.indices) {
            sumLog10 += salmonellaLog10RatePerSecond(trajectoryC[i], meatType, slowComeUpAdapted) * dtSeconds
        }
        return sumLog10
    }

    fun collagenHydrolysisRatePerSecond(tempC: Double): Double {
        if (tempC < 55.0) return 0.0
        val tempK = tempC + 273.15
        val exponent = -(COLLAGEN_EA_J_PER_MOL / GAS_CONSTANT_R) * ((1.0 / tempK) - (1.0 / COLLAGEN_REF_TEMP_K))
        return COLLAGEN_REF_RATE_PER_SEC * exp(exponent)
    }
}

data class ProbeState(
    val serialNumber: String,
    private val convertTemperatureUnits: (Double) -> Double,
    val macAddress: MutableState<String> = mutableStateOf("TBD"),
    val firmwareVersion: MutableState<String?> = mutableStateOf(null),
    val hardwareRevision: MutableState<String?> = mutableStateOf(null),
    val modelInformation: MutableState<ModelInformation?> = mutableStateOf(null),
    val rssi: MutableState<Int> = mutableStateOf(0),
    val temperaturesCelsius: SnapshotStateList<Double> = mutableStateListOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
    val connectionState: MutableState<ConnectionState> = mutableStateOf(ConnectionState.OUT_OF_RANGE),
    val uploadStatus: MutableState<String> = mutableStateOf(""),
    val recordsDownloaded: MutableState<Int> = mutableStateOf(0),
    val recordRange: MutableState<String> = mutableStateOf(""),
    val color: MutableState<String> = mutableStateOf(""),
    val id: MutableState<String> = mutableStateOf(""),
    val batteryStatus: MutableState<String> = mutableStateOf(""),
    val instantRead: MutableState<String> = mutableStateOf(""),
    val connectionDescription: MutableState<String> = mutableStateOf(""),
    val samplePeriod: MutableState<String> = mutableStateOf("0.0"),
    val virtualCoreSensor: MutableState<String> = mutableStateOf(""),
    val virtualSurfaceSensor: MutableState<String> = mutableStateOf(""),
    val virtualAmbientSensor: MutableState<String> = mutableStateOf(""),
    val coreTemperature: MutableState<String> = mutableStateOf(""),
    val surfaceTemperature: MutableState<String> = mutableStateOf(""),
    val ambientTemperature: MutableState<String> = mutableStateOf(""),
    val rawCoreTemperatureC: MutableState<Double> = mutableStateOf(0.0),
    val rawSurfaceTemperatureC: MutableState<Double> = mutableStateOf(0.0),
    val rawAmbientTemperatureC: MutableState<Double> = mutableStateOf(0.0),
    val coreIndexState: MutableState<Int> = mutableStateOf(0),
    val surfaceIndexState: MutableState<Int> = mutableStateOf(3),
    val effectiveDiffusivityState: MutableState<Double> = mutableStateOf(MeatType.BEEF.diffusivity),
    val surfaceMoisturePhiState: MutableState<Double> = mutableStateOf(0.85),
    val timeToPeakMinutes: MutableState<String> = mutableStateOf("---"),
    val rawTimeToPeakMinutes: MutableState<Double> = mutableStateOf(0.0),
    val predictedRestingPeakTemp: MutableState<String> = mutableStateOf("---"),
    val rawPredictedRestingPeakC: MutableState<Double> = mutableStateOf(0.0),
    val livePasteurizationLog10: MutableState<Double> = mutableStateOf(0.0),
    val projectedRestPasteurizationLog10: MutableState<Double> = mutableStateOf(0.0),
    val comeUpDurationMinutes: MutableState<Double> = mutableStateOf(0.0),
    val slowComeUpPenaltyActive: MutableState<Boolean> = mutableStateOf(false),
    val collagenConversionPct: MutableState<Double> = mutableStateOf(0.0),
    val lastFlipOrLidEvent: MutableState<String> = mutableStateOf("Steady Heat"),
    val solverModeLabel: MutableState<String> = mutableStateOf("APOGEE IDLE"),
    val apogeePhaseState: MutableState<ApogeeEngine.CookPhase> = mutableStateOf(ApogeeEngine.CookPhase.IDLE),
    val apogeeCoreRateCPerMinState: MutableState<Double> = mutableStateOf(0.0),
    val apogeeThetaMinState: MutableState<Double> = mutableStateOf(0.0),
    val isLidOpenPausedState: MutableState<Boolean> = mutableStateOf(false),
    val rawSuggestedPullTempC: MutableState<Double> = mutableStateOf(0.0),
    val isInPullZoneState: MutableState<Boolean> = mutableStateOf(false),
    val isApproachingPullState: MutableState<Boolean> = mutableStateOf(false),
    val estimatedSecondsToPullState: MutableState<Long?> = mutableStateOf(null),
    val hasUserTargetSet: MutableState<Boolean> = mutableStateOf(false),
    val probeWarningMessage: MutableState<String?> = mutableStateOf(null),
    val isOrthogonalHeatingState: MutableState<Boolean> = mutableStateOf(false),
    val isRestingModeState: MutableState<Boolean> = mutableStateOf(false),
    val estimatedHalfThicknessMetersState: MutableState<Double> = mutableStateOf(0.015),
    val coreHeatingRateCPerSState: MutableState<Double> = mutableStateOf(0.0),
    val predictionState: MutableState<String> = mutableStateOf(""),
    val predictionMode: MutableState<String> = mutableStateOf(""),
    val predictionType: MutableState<String> = mutableStateOf(""),
    val setPointTemperature: MutableState<String> = mutableStateOf(""),
    val rawSetPointTemperatureC: MutableState<Double> = mutableStateOf(DeviceManager.MINIMUM_PREDICTION_SETPOINT_CELSIUS),
    val heatStartTemperature: MutableState<String> = mutableStateOf(""),
    val percentThroughCook: MutableState<String> = mutableStateOf(""),
    val prediction: MutableState<String> = mutableStateOf(""),
    val estimateCore: MutableState<String> = mutableStateOf(""),
    val predictionIsStale: MutableState<Boolean> = mutableStateOf(true)
) {
    enum class ConnectionState {
        OUT_OF_RANGE, ADVERTISING_CONNECTABLE, ADVERTISING_NOT_CONNECTABLE, CONNECTING, CONNECTED, DISCONNECTING, DISCONNECTED, NO_ROUTE;
        companion object {
            fun fromDeviceConnectionState(state: DeviceConnectionState) : ConnectionState {
                return when(state) {
                    DeviceConnectionState.OUT_OF_RANGE -> OUT_OF_RANGE
                    DeviceConnectionState.ADVERTISING_CONNECTABLE -> ADVERTISING_CONNECTABLE
                    DeviceConnectionState.ADVERTISING_NOT_CONNECTABLE -> ADVERTISING_NOT_CONNECTABLE
                    DeviceConnectionState.CONNECTING -> CONNECTING
                    DeviceConnectionState.CONNECTED -> CONNECTED
                    DeviceConnectionState.DISCONNECTING -> DISCONNECTING
                    DeviceConnectionState.DISCONNECTED -> DISCONNECTED
                    DeviceConnectionState.NO_ROUTE -> NO_ROUTE
                }
            }
        }
    }

    val T1 : MutableState<String> = mutableStateOf("")
    val T2 : MutableState<String> = mutableStateOf("")
    val T3 : MutableState<String> = mutableStateOf("")
    val T4 : MutableState<String> = mutableStateOf("")
    val T5 : MutableState<String> = mutableStateOf("")
    val T6 : MutableState<String> = mutableStateOf("")
    val T7 : MutableState<String> = mutableStateOf("")
    val T8 : MutableState<String> = mutableStateOf("")

    val suggestedPullTemp: MutableState<String> = mutableStateOf("---")
    val selectedMeatType: MutableState<MeatType> = mutableStateOf(MeatType.BEEF)
    val selectedRestingEnvironment: MutableState<RestingEnvironment> = mutableStateOf(RestingEnvironment.CERAMIC_PLATE)
    val isWrapped: MutableState<Boolean> = mutableStateOf(false)
    val glidePathHistory: SnapshotStateList<GlidePathSample> = mutableStateListOf()
    val historyVersion: MutableState<Int> = mutableStateOf(0)

    // Primary v2.5.0 Apogee 3-layer causal carryover engine (5-second cadence)
    val apogeeEngine = ApogeeEngine(
        initialPreset = ApogeeEngine.RestingPreset.CERAMIC_PLATE
    )
    private var apogeeStartTimestampMs: Long = 0L
    private var lastApogeeSampleTimestampMs: Long = 0L
    private var latestApogeePrediction: ApogeeEngine.CarryoverPrediction? = null
    private var activeSessionId: UInt? = null
    private var lastReplayedSessionId: UInt? = null
    private var lastReplayedMaxSeq: UInt? = null
    private var lastReplayedLogCount: Int = 0

    // Legacy Crank-Nicolson predictor retained for auxiliary diffusivity/moisture metrics and early warm-up fallback
    private val predictor = CarryoverPredictor()
    private var activeSetPointC: Double? = null
    private var userTargetTemperatureC: Double? = null
    private var lastCoreIndex: Int = 0
    private var lastSurfaceIndex: Int = 3
    private var hasValidTemps: Boolean = false
    private var filterInitialized: Boolean = false
    private var previousRawMeasTempsC: DoubleArray? = null
    private var previousFilteredTempsC: DoubleArray? = null
    private var previousRawCoreC: Double? = null
    private var previousRawAmbC: Double? = null
    private var previousRawSurfC: Double? = null
    private var previousSurfaceDerivativeCPerS: Double = 0.0
    private var smoothedRadiusMeters: Double = 0.018
    private var intactCollagenFraction: Double = 1.0
    private var lastUpdateTimestampMs: Long = 0L
    private var lastHistorySampleTimestampMs: Long = 0L

    // Orthogonal Flux & Resting Relaxation State (auxiliary telemetry / fallback)
    private var recentCookingAmbientC: Double = 23.0
    private var dCoreEmaCPerS: Double = 0.0
    private var vPerpCPerS: Double = 0.0
    private var orthoEnterStreak: Int = 0
    private var orthoExitStreak: Int = 0
    private var negAmbDropStreak: Int = 0
    private var steadyHotInRestStreak: Int = 0
    private var restStartTimestampMs: Long? = null
    private var peakSeenInRestC: Double = 0.0
    private var coolingStreakInRest: Int = 0
    private var flatRestSeconds: Double = 0.0
    private var dCoreAtPullCPerS: Double = 0.01
    private var halfThicknessAtPullM: Double = 0.014
    private val coreSlopeWindow = ArrayList<Pair<Double, Double>>()
    private val restDecaySamples = ArrayList<Pair<Double, Double>>()

    val isUploading = mutableStateOf(false)

    companion object {
        private const val PROBE_THERMAL_LAG_TAU_SECONDS = 4.5
        private const val APOGEE_SAMPLE_INTERVAL_MS = 4800L
        private const val MAX_GLIDE_PATH_POINTS = 700
    }

    fun selectRestingEnvironment(environment: RestingEnvironment) {
        selectedRestingEnvironment.value = environment
        isWrapped.value = environment.isInsulated
        apogeeEngine.restingPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(
            rawName = environment.name,
            isWrapped = environment.isInsulated
        )
        recalculateCarryover()
    }

    fun applyUserTargetTemperatureC(targetC: Double) {
        val clampedC = targetC.coerceIn(
            DeviceManager.MINIMUM_PREDICTION_SETPOINT_CELSIUS,
            DeviceManager.MAXIMUM_PREDICTION_SETPOINT_CELSIUS
        )
        userTargetTemperatureC = clampedC
        hasUserTargetSet.value = true
        activeSetPointC = clampedC
        rawSetPointTemperatureC.value = clampedC
        setPointTemperature.value = convertTemperature(clampedC).roundToInt().toString()
        if (predictionMode.value.isEmpty() || predictionMode.value == ProbePredictionMode.NONE.toString()) {
            predictionMode.value = ProbePredictionMode.TIME_TO_REMOVAL.toString()
        }
        recalculateCarryover()
    }

    fun clearUserTargetTemperature() {
        userTargetTemperatureC = null
        hasUserTargetSet.value = false
        activeSetPointC = null
        setPointTemperature.value = ""
        predictionMode.value = ProbePredictionMode.NONE.toString()
        recalculateCarryover()
    }

    /**
     * Resets all dynamic session state cleanly for a Demo Replay Cook seek or restart.
     */
    /**
     * Resets Apogee prediction history, persisted thermal lag, and USDA FSIS pasteurization dose
     * for a fresh cook (triggered automatically on a new probe sessionID or via the "New Cook" button).
     */
    fun startNewCook(preserveUserTarget: Boolean = true) {
        apogeeEngine.reset()
        apogeeStartTimestampMs = 0L
        lastApogeeSampleTimestampMs = 0L
        latestApogeePrediction = null
        apogeePhaseState.value = ApogeeEngine.CookPhase.IDLE
        apogeeCoreRateCPerMinState.value = 0.0
        apogeeThetaMinState.value = 0.0
        isLidOpenPausedState.value = false
        isInPullZoneState.value = false
        isApproachingPullState.value = false
        probeWarningMessage.value = null

        livePasteurizationLog10.value = 0.0
        projectedRestPasteurizationLog10.value = 0.0
        comeUpDurationMinutes.value = 0.0
        slowComeUpPenaltyActive.value = false
        collagenConversionPct.value = 0.0
        intactCollagenFraction = 1.0
        isRestingModeState.value = false
        isOrthogonalHeatingState.value = false
        solverModeLabel.value = "APOGEE IDLE"
        lastFlipOrLidEvent.value = "New Cook"

        filterInitialized = false
        previousRawMeasTempsC = null
        previousFilteredTempsC = null
        previousRawCoreC = null
        previousRawAmbC = null
        previousRawSurfC = null
        lastUpdateTimestampMs = 0L
        lastHistorySampleTimestampMs = 0L
        coreSlopeWindow.clear()
        restDecaySamples.clear()
        glidePathHistory.clear()
        lastReplayedLogCount = 0
        lastReplayedMaxSeq = null

        if (!preserveUserTarget) {
            userTargetTemperatureC = null
            hasUserTargetSet.value = false
            activeSetPointC = null
            setPointTemperature.value = ""
        }
        recalculateCarryover()
    }

    /**
     * Manual override: user confirms the cut is still cooking (overrides false lid-open RESTING).
     */
    fun overrideStillCooking() {
        val pred = apogeeEngine.forceStillCooking(suppressPullSeconds = 90.0) ?: return
        latestApogeePrediction = pred
        apogeePhaseState.value = pred.phase
        apogeeCoreRateCPerMinState.value = pred.coreRateCPerMin
        apogeeThetaMinState.value = pred.thetaDeadMin
        isLidOpenPausedState.value = pred.isLidOpenPaused
        isRestingModeState.value = false
        isLidOpenPausedState.value = false
        lastFlipOrLidEvent.value = "Still Cooking (Override)"
        recalculateCarryover()
    }

    /**
     * Manual override: user confirms the cut was pulled from heat (starts live MAP rest tracking).
     */
    fun overridePulled() {
        val pred = apogeeEngine.forcePulled(suppressReentrySeconds = 60.0) ?: return
        latestApogeePrediction = pred
        apogeePhaseState.value = pred.phase
        apogeeCoreRateCPerMinState.value = pred.coreRateCPerMin
        apogeeThetaMinState.value = pred.thetaDeadMin
        isLidOpenPausedState.value = pred.isLidOpenPaused
        isRestingModeState.value = true
        isLidOpenPausedState.value = false
        lastFlipOrLidEvent.value = "Pulled (Manual)"
        recalculateCarryover()
    }

    /**
     * Replays downloaded onboard probe flash logs through ApogeeEngine and FSIS pasteurization
     * using the probe's exact recorded timestamps so leaving or restarting the app never erases
     * wavefront dead-time history or food safety progress.
     */
    fun replayHistoricalLogs(logs: List<LoggedProbeDataPoint>) {
        if (logs.isEmpty()) return
        val latestSession = logs.last().sessionId
        val latestSeq = logs.last().sequenceNumber
        if (latestSession == lastReplayedSessionId &&
            latestSeq == lastReplayedMaxSeq &&
            logs.size == lastReplayedLogCount &&
            apogeeEngine.sampleCount() >= logs.size
        ) {
            return
        }

        val currentSessionLogs = logs.filter { it.sessionId == latestSession }
        if (currentSessionLogs.isEmpty()) return

        activeSessionId = latestSession
        lastReplayedSessionId = latestSession
        lastReplayedMaxSeq = latestSeq
        lastReplayedLogCount = logs.size

        apogeeEngine.reset()
        apogeeEngine.restingPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(
            rawName = selectedRestingEnvironment.value.name,
            isWrapped = isWrapped.value
        )

        val meat = selectedMeatType.value
        val firstTsMs = currentSessionLogs.first().timestamp.time
        apogeeStartTimestampMs = firstTsMs

        var runningLiveLog10 = 0.0
        var runningComeUpMin = 0.0
        var runningIntactCollagen = 1.0
        var prevTsMs = firstTsMs
        var lastHistMs = 0L
        var lastPred: ApogeeEngine.CarryoverPrediction? = null
        val rebuiltHistory = ArrayList<GlidePathSample>(minOf(currentSessionLogs.size, MAX_GLIDE_PATH_POINTS))
        val targetC = getEffectiveTargetTempC()

        for (i in currentSessionLogs.indices) {
            val dp = currentSessionLogs[i]
            val tsMs = dp.timestamp.time
            val elapsedSec = ((tsMs - firstTsMs) / 1000.0).coerceAtLeast(0.0)
            val dtSec = if (i == 0) 0.0 else ((tsMs - prevTsMs) / 1000.0).coerceIn(0.0, 60.0)
            prevTsMs = tsMs

            val rawVals = dp.temperatures.values
            val coreC = dp.virtualCoreTemperature
            val surfC = dp.virtualSurfaceTemperature
            val ambC = dp.virtualAmbientTemperature
            val t7C = rawVals.getOrElse(6) { surfC }

            val pred = apogeeEngine.addSample(
                ApogeeEngine.TelemetrySample(
                    timestampSec = elapsedSec,
                    coreTempC = coreC,
                    surfaceTempC = surfC,
                    ambientTempC = ambC,
                    t7TempC = t7C
                )
            )
            lastPred = pred

            if (dtSec > 0.0) {
                if (coreC in 10.0..54.44) runningComeUpMin += dtSec / 60.0
                val slowPenalty = runningComeUpMin > 120.0
                runningLiveLog10 = (runningLiveLog10 +
                    ThermalDoseIntegrator.salmonellaLog10RatePerSecond(coreC, meat, slowPenalty) * dtSec).coerceAtMost(15.0)
                val kColl = ThermalDoseIntegrator.collagenHydrolysisRatePerSecond(0.6 * coreC + 0.4 * surfC)
                if (kColl > 0.0) runningIntactCollagen *= exp(-kColl * dtSec)
            }

            if (coreC > 0.0 && (lastHistMs == 0L || (tsMs - lastHistMs) >= 14_500L || i == currentSessionLogs.lastIndex)) {
                lastHistMs = tsMs
                val coreIdx = dp.virtualCoreSensor.ordinal.coerceIn(0, 6)
                val surfIdx = (dp.virtualSurfaceSensor.ordinal + 3).coerceIn(coreIdx + 1, 7)
                val peakC = max(coreC, pred.predictedPeakCoreC)
                val pullC = targetC - (peakC - coreC).coerceAtLeast(0.0)
                if (rebuiltHistory.size >= MAX_GLIDE_PATH_POINTS) rebuiltHistory.removeAt(0)
                rebuiltHistory.add(
                    GlidePathSample(
                        timestampMs = tsMs,
                        temperaturesC = DoubleArray(8) { idx -> rawVals.getOrElse(idx) { 0.0 } },
                        coreIndex = coreIdx,
                        surfaceIndex = surfIdx,
                        coreTempC = coreC,
                        surfaceTempC = surfC,
                        effectiveAlpha = effectiveDiffusivityState.value,
                        predictedPeakCoreC = peakC,
                        suggestedPullTempC = pullC
                    )
                )
            }
        }

        lastApogeeSampleTimestampMs = currentSessionLogs.last().timestamp.time
        lastUpdateTimestampMs = lastApogeeSampleTimestampMs
        lastHistorySampleTimestampMs = lastHistMs
        latestApogeePrediction = lastPred
        livePasteurizationLog10.value = runningLiveLog10
        comeUpDurationMinutes.value = runningComeUpMin
        slowComeUpPenaltyActive.value = runningComeUpMin > 120.0
        intactCollagenFraction = runningIntactCollagen
        collagenConversionPct.value = ((1.0 - runningIntactCollagen) * 100.0).coerceIn(0.0, 100.0)

        glidePathHistory.clear()
        glidePathHistory.addAll(rebuiltHistory)

        lastPred?.let { pred ->
            apogeePhaseState.value = pred.phase
            apogeeCoreRateCPerMinState.value = pred.coreRateCPerMin
            apogeeThetaMinState.value = pred.thetaDeadMin
            isLidOpenPausedState.value = pred.isLidOpenPaused
            isRestingModeState.value = (pred.phase == ApogeeEngine.CookPhase.RESTING || pred.phase == ApogeeEngine.CookPhase.PEAKED)
        }

        hasValidTemps = true
        recalculateCarryover()
    }

    fun resetForSimulation(
        meatType: MeatType,
        restingEnvironment: RestingEnvironment,
        targetTempC: Double
    ) {
        apogeeEngine.reset()
        apogeeStartTimestampMs = 0L
        lastApogeeSampleTimestampMs = 0L
        latestApogeePrediction = null
        apogeePhaseState.value = ApogeeEngine.CookPhase.IDLE
        apogeeCoreRateCPerMinState.value = 0.0
        apogeeThetaMinState.value = 0.0

        selectedMeatType.value = meatType
        selectedRestingEnvironment.value = restingEnvironment
        isWrapped.value = restingEnvironment.isInsulated
        apogeeEngine.restingPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(
            rawName = restingEnvironment.name,
            isWrapped = restingEnvironment.isInsulated
        )
        effectiveDiffusivityState.value = meatType.diffusivity
        surfaceMoisturePhiState.value = 0.85
        livePasteurizationLog10.value = 0.0
        projectedRestPasteurizationLog10.value = 0.0
        comeUpDurationMinutes.value = 0.0
        slowComeUpPenaltyActive.value = false
        collagenConversionPct.value = 0.0
        intactCollagenFraction = 1.0
        isRestingModeState.value = false
        isOrthogonalHeatingState.value = false
        solverModeLabel.value = "APOGEE IDLE"
        lastFlipOrLidEvent.value = "Steady Heat"

        filterInitialized = false
        previousRawMeasTempsC = null
        previousFilteredTempsC = null
        previousRawCoreC = null
        previousRawAmbC = null
        previousRawSurfC = null
        lastUpdateTimestampMs = 0L
        lastHistorySampleTimestampMs = 0L
        coreSlopeWindow.clear()
        restDecaySamples.clear()
        glidePathHistory.clear()

        connectionState.value = ConnectionState.CONNECTED
        connectionDescription.value = "SIMULATED REPLAY"
        batteryStatus.value = "Demo"
        samplePeriod.value = "5000 ms"
        macAddress.value = "DEMO:APOGEE:V2.5"
        firmwareVersion.value = "v2.6.1-apogee"
        hardwareRevision.value = "Simulated CPT"
        uploadStatus.value = "Replay"
        predictionIsStale.value = false

        applyUserTargetTemperatureC(targetTempC)
    }

    /**
     * Feeds a single real recorded CSV row into ApogeeEngine + ProbeState using the CSV's exact
     * simulated timestamp so 10x / 30x / 60x fast-forward and scrubbing match real-time physics.
     */
    fun updateFromSimulatedSample(
        row: DemoCsvRow,
        originMs: Long,
        currentRowIndex: Int,
        totalRows: Int,
        isCatchUp: Boolean = false
    ) {
        val simNowMs = originMs + (row.timestampSec * 1000.0).toLong()
        val dtSec = if (lastUpdateTimestampMs > 0L) {
            ((simNowMs - lastUpdateTimestampMs) / 1000.0).coerceIn(0.0, 30.0)
        } else {
            5.0
        }

        lastCoreIndex = row.coreIndex.coerceIn(0, 6)
        lastSurfaceIndex = row.surfaceIndex.coerceIn(lastCoreIndex + 1, 7)

        apogeeEngine.restingPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(
            rawName = selectedRestingEnvironment.value.name,
            isWrapped = isWrapped.value
        )
        val pred = apogeeEngine.addSample(
            ApogeeEngine.TelemetrySample(
                timestampSec = row.timestampSec,
                coreTempC = row.coreTempC,
                surfaceTempC = row.surfaceTempC,
                ambientTempC = row.ambientTempC,
                t7TempC = row.temperaturesC.getOrElse(6) { row.surfaceTempC }
            )
        )
        latestApogeePrediction = pred

        // Integrate live USDA FSIS pasteurization & Arrhenius collagen using exact simulated dtSec
        val meat = selectedMeatType.value
        if (row.coreTempC in 10.0..54.44) {
            comeUpDurationMinutes.value = comeUpDurationMinutes.value + (dtSec / 60.0)
            if (comeUpDurationMinutes.value > 120.0) slowComeUpPenaltyActive.value = true
        }
        val log10Step = ThermalDoseIntegrator.salmonellaLog10RatePerSecond(
            tempC = row.coreTempC,
            meatType = meat,
            slowComeUpAdapted = slowComeUpPenaltyActive.value
        ) * dtSec
        livePasteurizationLog10.value = (livePasteurizationLog10.value + log10Step).coerceAtMost(15.0)

        val kColl = ThermalDoseIntegrator.collagenHydrolysisRatePerSecond(0.6 * row.coreTempC + 0.4 * row.surfaceTempC)
        if (kColl > 0.0) {
            intactCollagenFraction *= exp(-kColl * dtSec)
            collagenConversionPct.value = ((1.0 - intactCollagenFraction) * 100.0).coerceIn(0.0, 100.0)
        }

        lastUpdateTimestampMs = simNowMs

        // Append GlidePath chart sample every 15s of simulated cook time (shows full 100+ min roast cleanly)
        if (row.coreTempC > 0.0 && (simNowMs - lastHistorySampleTimestampMs >= 14_500L || glidePathHistory.isEmpty() || !isCatchUp)) {
            if (simNowMs - lastHistorySampleTimestampMs >= 14_500L || glidePathHistory.isEmpty()) {
                lastHistorySampleTimestampMs = simNowMs
                if (glidePathHistory.size >= MAX_GLIDE_PATH_POINTS) {
                    glidePathHistory.removeAt(0)
                }
                val targetC = getEffectiveTargetTempC()
                val peakC = max(row.coreTempC, pred.predictedPeakCoreC)
                val pullC = targetC - (peakC - row.coreTempC).coerceAtLeast(0.0)
                glidePathHistory.add(
                    GlidePathSample(
                        timestampMs = simNowMs,
                        temperaturesC = row.temperaturesC.copyOf(),
                        coreIndex = lastCoreIndex,
                        surfaceIndex = lastSurfaceIndex,
                        coreTempC = row.coreTempC,
                        surfaceTempC = row.surfaceTempC,
                        effectiveAlpha = effectiveDiffusivityState.value,
                        predictedPeakCoreC = peakC,
                        suggestedPullTempC = pullC
                    )
                )
            }
        }

        if (isCatchUp) return

        // Update UI Compose states on the visible frame
        for (i in 0..7) {
            temperaturesCelsius[i] = row.temperaturesC.getOrElse(i) { 0.0 }
        }
        T1.value = f(temperaturesCelsius[0]); T2.value = f(temperaturesCelsius[1])
        T3.value = f(temperaturesCelsius[2]); T4.value = f(temperaturesCelsius[3])
        T5.value = f(temperaturesCelsius[4]); T6.value = f(temperaturesCelsius[5])
        T7.value = f(temperaturesCelsius[6]); T8.value = f(temperaturesCelsius[7])

        coreIndexState.value = lastCoreIndex
        surfaceIndexState.value = lastSurfaceIndex
        rawCoreTemperatureC.value = row.coreTempC
        rawSurfaceTemperatureC.value = row.surfaceTempC
        rawAmbientTemperatureC.value = row.ambientTempC
        coreTemperature.value = f(row.coreTempC)
        surfaceTemperature.value = f(row.surfaceTempC)
        ambientTemperature.value = f(row.ambientTempC)
        instantRead.value = f(row.temperaturesC[0])
        estimateCore.value = f(row.coreTempC)

        virtualCoreSensor.value = row.coreSensorName
        virtualSurfaceSensor.value = row.surfaceSensorName
        virtualAmbientSensor.value = row.ambientSensorName
        predictionState.value = row.predictionState.ifEmpty { pred.phase.name }
        recordsDownloaded.value = currentRowIndex + 1
        recordRange.value = "${currentRowIndex + 1} / $totalRows"

        apogeePhaseState.value = pred.phase
        apogeeCoreRateCPerMinState.value = pred.coreRateCPerMin
        apogeeThetaMinState.value = pred.thetaDeadMin
        isLidOpenPausedState.value = pred.isLidOpenPaused
        dCoreEmaCPerS = pred.coreRateCPerMin / 60.0
        coreHeatingRateCPerSState.value = dCoreEmaCPerS

        when (pred.phase) {
            ApogeeEngine.CookPhase.RESTING -> {
                isRestingModeState.value = true
                lastFlipOrLidEvent.value = "Removed / Resting"
            }
            ApogeeEngine.CookPhase.PEAKED -> {
                isRestingModeState.value = true
                lastFlipOrLidEvent.value = "Post-Peak Cooling"
            }
            ApogeeEngine.CookPhase.COOKING -> {
                isRestingModeState.value = false
                lastFlipOrLidEvent.value = if (pred.isInheritedReverseSear) "Reverse-Sear S2" else "Steady Heat"
            }
            ApogeeEngine.CookPhase.IDLE -> {
                isRestingModeState.value = false
                lastFlipOrLidEvent.value = "Idle / Tempering"
            }
        }

        hasValidTemps = true
        recalculateCarryover()
    }

    private fun computeSlidingSlopeCPerS(nowSec: Double, coreC: Double): Double {
        coreSlopeWindow.add(nowSec to coreC)
        while (coreSlopeWindow.size > 1 && (nowSec - coreSlopeWindow.first().first) > 25.0) {
            coreSlopeWindow.removeAt(0)
        }
        val n = coreSlopeWindow.size
        if (n < 2) return 0.0
        val span = coreSlopeWindow.last().first - coreSlopeWindow.first().first
        if (span < 1.0) return 0.0
        if (n < 3 || span < 10.0) {
            return (coreSlopeWindow.last().second - coreSlopeWindow.first().second) / span
        }
        val t0 = coreSlopeWindow.first().first
        var sumX = 0.0; var sumY = 0.0; var sumXX = 0.0; var sumXY = 0.0
        for ((t, y) in coreSlopeWindow) {
            val x = t - t0
            sumX += x; sumY += y; sumXX += x * x; sumXY += x * y
        }
        val denom = n * sumXX - sumX * sumX
        return if (abs(denom) > 1e-6) (n * sumXY - sumX * sumY) / denom else 0.0
    }

    private fun maxInternalTempC(fallbackC: Double): Double {
        var m = fallbackC
        for (idx in 0..6) {
            val v = temperaturesCelsius[idx]
            if (v > m) m = v
        }
        return m
    }

    /**
     * Synthesizes a 2-second-resolution resting core trajectory along the canonical
     * Apogee carryover wave so USDA FSIS Salmonella Log10 pasteurization projections
     * stay synchronized with Apogee's peak and time-to-peak estimates.
     */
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

    fun updateProbeState(state: Probe, downloads: Int) {
        val incomingSessionId = state.sessionInfo?.sessionID
        if (incomingSessionId != null && activeSessionId != null && incomingSessionId != activeSessionId) {
            activeSessionId = incomingSessionId
            startNewCook(preserveUserTarget = false)
        } else if (incomingSessionId != null && activeSessionId == null) {
            activeSessionId = incomingSessionId
        }
        macAddress.value = state.mac
        firmwareVersion.value = state.fwVersion?.toString() ?: ""
        hardwareRevision.value = state.hwRevision
        modelInformation.value = state.modelInformation
        connectionState.value = ConnectionState.fromDeviceConnectionState(state.connectionState)
        rssi.value = state.rssi
        recordsDownloaded.value = downloads
        color.value = state.color.toString()
        id.value = state.id.toString()
        isUploading.value = (state.uploadState is ProbeUploadState.ProbeUploadInProgress)
        predictionIsStale.value = state.statusNotificationsStale
        val rawT = state.temperaturesCelsius?.values
        val maxLowerShaftC = if (rawT != null && rawT.size >= 4) maxOf(rawT[0], rawT[1], rawT[2], rawT[3]) else 0.0
        val maxHandleC = if (rawT != null && rawT.size >= 8) rawT[7] else 0.0
        probeWarningMessage.value = when {
            maxLowerShaftC >= 98.9 -> "OVERHEAT WARNING: Lower probe shaft near 220°F limit — push deeper or remove!"
            maxHandleC >= 285.0 -> "OVERHEAT WARNING: Handle approaching 575°F ambient limit!"
            state.statusNotificationsStale && state.connectionState == DeviceConnectionState.CONNECTED -> "STALE DATA: Probe signal interrupted — temps may be delayed"
            else -> null
        }

        samplePeriod.value = if (state.sessionInfo != null) String.format(Locale.US, "%d ms", state.sessionInfo?.let { it.samplePeriod.toLong() }) else ""
        batteryStatus.value = when (state.batteryStatus) { ProbeBatteryStatus.LOW_BATTERY -> "Low"; ProbeBatteryStatus.OK -> "Good" }

        lastCoreIndex = state.virtualSensors.virtualCoreSensor.ordinal
        lastSurfaceIndex = (state.virtualSensors.virtualSurfaceSensor.ordinal + 3).coerceIn(0, 7)
        coreIndexState.value = lastCoreIndex
        surfaceIndexState.value = lastSurfaceIndex

        val spanSteps = max(2, abs(lastSurfaceIndex - lastCoreIndex))
        val instantRadiusM = max(0.012, spanSteps * CarryoverPredictor.SENSOR_SPACING_METERS)
        smoothedRadiusMeters = if (!filterInitialized) instantRadiusM else 0.25 * instantRadiusM + 0.75 * smoothedRadiusMeters

        val nowMs = System.currentTimeMillis()
        var currentCoreC = state.coreTemperatureCelsius ?: 0.0
        var currentSurfC = state.surfaceTemperatureCelsius ?: 0.0

        if (state.temperaturesCelsius != null) {
            val rawTemps = state.temperaturesCelsius!!.values
            val dtSec = if (lastUpdateTimestampMs > 0L) {
                ((nowMs - lastUpdateTimestampMs) / 1000.0).coerceIn(0.0, 30.0)
            } else {
                0.0
            }
            val snapshotPrev = if (filterInitialized) DoubleArray(8) { temperaturesCelsius[it] } else null
            val rawPrev = previousRawMeasTempsC

            val ambC = state.ambientTemperatureCelsius ?: rawTemps.getOrElse(7) { 0.0 }
            val surfC = state.surfaceTemperatureCelsius ?: rawTemps.getOrElse(lastSurfaceIndex) { 0.0 }
            val coreC = state.coreTemperatureCelsius ?: rawTemps.getOrElse(lastCoreIndex.coerceIn(0, 7)) { 0.0 }
            val rawT7C = rawTemps.getOrElse(6) { surfC }
            currentCoreC = coreC
            currentSurfC = surfC

            // Feed raw (unfiltered) virtual temps + T7 to ApogeeEngine on a 5-second cadence
            if (coreC > 0.0 && (lastApogeeSampleTimestampMs == 0L || (nowMs - lastApogeeSampleTimestampMs) >= APOGEE_SAMPLE_INTERVAL_MS)) {
                if (apogeeStartTimestampMs == 0L) {
                    apogeeStartTimestampMs = nowMs
                }
                lastApogeeSampleTimestampMs = nowMs
                val elapsedSec = (nowMs - apogeeStartTimestampMs) / 1000.0
                apogeeEngine.restingPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(
                    rawName = selectedRestingEnvironment.value.name,
                    isWrapped = isWrapped.value
                )
                val pred = apogeeEngine.addSample(
                    ApogeeEngine.TelemetrySample(
                        timestampSec = elapsedSec,
                        coreTempC = coreC,
                        surfaceTempC = surfC,
                        ambientTempC = ambC,
                        t7TempC = rawT7C
                    )
                )
                latestApogeePrediction = pred
                apogeePhaseState.value = pred.phase
                apogeeCoreRateCPerMinState.value = pred.coreRateCPerMin
                apogeeThetaMinState.value = pred.thetaDeadMin
                isLidOpenPausedState.value = pred.isLidOpenPaused
            }

            val stemBiasC = if (ambC - surfC > 75.0) {
                ((ambC - surfC - 75.0) * 0.016).coerceAtMost(2.0)
            } else {
                0.0
            }

            for (i in 0..7) {
                if (i < rawTemps.size) {
                    val stemCorrected = when {
                        i == lastSurfaceIndex - 1 && i > lastCoreIndex -> rawTemps[i] - stemBiasC
                        i == lastSurfaceIndex - 2 && i > lastCoreIndex -> rawTemps[i] - (0.35 * stemBiasC)
                        else -> rawTemps[i]
                    }

                    val deLagged = if (rawPrev != null && dtSec >= 0.5) {
                        val dTMeasDt = (stemCorrected - rawPrev[i]) / dtSec
                        val lagLeadTerm = (PROBE_THERMAL_LAG_TAU_SECONDS * dTMeasDt).coerceIn(-1.2, 1.2)
                        stemCorrected + lagLeadTerm
                    } else {
                        stemCorrected
                    }

                    temperaturesCelsius[i] = if (!filterInitialized) {
                        deLagged
                    } else {
                        0.35 * deLagged + 0.65 * temperaturesCelsius[i]
                    }
                }
            }

            val dAmbRaw = previousRawAmbC?.let { (ambC - it) / dtSec } ?: 0.0
            val dSurfRaw = previousRawSurfC?.let { (surfC - it) / dtSec } ?: 0.0

            dCoreEmaCPerS = computeSlidingSlopeCPerS(nowMs / 1000.0, coreC)
            coreHeatingRateCPerSState.value = dCoreEmaCPerS

            if (!isRestingModeState.value) {
                recentCookingAmbientC = if (!filterInitialized) ambC else 0.25 * ambC + 0.75 * recentCookingAmbientC
            }

            val maxIntC = maxInternalTempC(coreC)

            val vAxial = predictor.computeAxialConductionRateCPerS(
                temperatures = temperaturesCelsius,
                coreIndex = lastCoreIndex,
                alpha = effectiveDiffusivityState.value
            )
            vPerpCPerS = (dCoreEmaCPerS - vAxial).coerceAtLeast(0.0)
            val wantOrtho = (dCoreEmaCPerS > 0.004) && (dCoreEmaCPerS > 2.0 * max(vAxial, 0.0015)) && (ambC > coreC + 10.0)
            if (wantOrtho) {
                orthoEnterStreak++
                orthoExitStreak = 0
                if (orthoEnterStreak >= 3) isOrthogonalHeatingState.value = true
            } else {
                orthoExitStreak++
                orthoEnterStreak = 0
                if (orthoExitStreak >= 5) isOrthogonalHeatingState.value = false
            }
            val isOrtho = isOrthogonalHeatingState.value

            // Sync resting mode & event label with Apogee Layer 1 once active, falling back early on
            val apogeePred = latestApogeePrediction
            if (apogeePred != null && apogeeEngine.sampleCount() >= 9) {
                when (apogeePred.phase) {
                    ApogeeEngine.CookPhase.RESTING -> {
                        isRestingModeState.value = true
                        lastFlipOrLidEvent.value = "Removed / Resting"
                    }
                    ApogeeEngine.CookPhase.PEAKED -> {
                        isRestingModeState.value = true
                        lastFlipOrLidEvent.value = "Post-Peak Cooling"
                    }
                    ApogeeEngine.CookPhase.COOKING -> {
                        isRestingModeState.value = false
                        lastFlipOrLidEvent.value = when {
                            apogeePred.isInheritedReverseSear -> "Reverse-Sear S2"
                            previousSurfaceDerivativeCPerS > 0.02 && dSurfRaw < -0.20 && abs(dAmbRaw) < abs(dSurfRaw) * 1.8 -> "Flip Detected"
                            dAmbRaw < -0.35 -> "Lid Opened"
                            else -> "Steady Heat"
                        }
                    }
                    ApogeeEngine.CookPhase.IDLE -> {
                        isRestingModeState.value = false
                        if (lastFlipOrLidEvent.value != "Steady Heat") {
                            lastFlipOrLidEvent.value = "Steady Heat"
                        }
                    }
                }
            } else {
                if (!isRestingModeState.value && coreC > 35.0 && dAmbRaw < -0.15) {
                    negAmbDropStreak++
                    if (negAmbDropStreak >= 2) {
                        isRestingModeState.value = true
                        restStartTimestampMs = nowMs
                        steadyHotInRestStreak = 0
                        peakSeenInRestC = coreC
                        coolingStreakInRest = 0
                        flatRestSeconds = 0.0
                        dCoreAtPullCPerS = max(dCoreEmaCPerS, 0.005)
                        val pullSlab = predictor.buildOrthogonalSlabProfile(
                            coreTempC = coreC,
                            vPerpCPerS = max(vPerpCPerS, dCoreEmaCPerS * 0.85),
                            alpha = effectiveDiffusivityState.value,
                            ambientTempC = max(ambC, recentCookingAmbientC),
                            maxInternalTempC = maxIntC
                        )
                        halfThicknessAtPullM = pullSlab.halfThicknessMeters
                        estimatedHalfThicknessMetersState.value = halfThicknessAtPullM
                        restDecaySamples.clear()
                        lastFlipOrLidEvent.value = "Removed / Resting"
                    }
                } else if (!isRestingModeState.value) {
                    negAmbDropStreak = 0
                    when {
                        previousSurfaceDerivativeCPerS > 0.02 && dSurfRaw < -0.20 && abs(dAmbRaw) < abs(dSurfRaw) * 1.8 -> {
                            lastFlipOrLidEvent.value = "Flip Detected"
                        }
                        dAmbRaw < -0.35 -> {
                            lastFlipOrLidEvent.value = "Lid Opened"
                        }
                        abs(dSurfRaw) < 0.10 && abs(dAmbRaw) < 0.15 -> {
                            if (lastFlipOrLidEvent.value != "Steady Heat") {
                                lastFlipOrLidEvent.value = "Steady Heat"
                            }
                        }
                    }
                } else {
                    if (dAmbRaw > -0.05 && ambC > surfC + 15.0) {
                        steadyHotInRestStreak++
                    } else {
                        steadyHotInRestStreak = 0
                    }

                    if ((dAmbRaw > 0.25 && ambC > surfC + 20.0) || steadyHotInRestStreak >= 3) {
                        isRestingModeState.value = false
                        negAmbDropStreak = 0
                        steadyHotInRestStreak = 0
                        coolingStreakInRest = 0
                        flatRestSeconds = 0.0
                        lastFlipOrLidEvent.value = "Steady Heat"
                    } else {
                        if (coreC > peakSeenInRestC + 0.02) {
                            peakSeenInRestC = coreC
                            coolingStreakInRest = 0
                            flatRestSeconds = 0.0
                        } else {
                            if (coreC <= peakSeenInRestC - 0.10) {
                                coolingStreakInRest++
                            } else {
                                coolingStreakInRest = 0
                            }
                            if (dCoreEmaCPerS <= 0.0005) {
                                flatRestSeconds += dtSec
                            } else {
                                flatRestSeconds = 0.0
                            }
                        }
                        val tRestSec = ((nowMs - (restStartTimestampMs ?: nowMs)) / 1000.0).coerceAtLeast(0.0)
                        if (dCoreEmaCPerS > 0.001) {
                            restDecaySamples.add(tRestSec to dCoreEmaCPerS)
                            if (restDecaySamples.size > 36) restDecaySamples.removeAt(0)
                        }
                        lastFlipOrLidEvent.value = if (coolingStreakInRest >= 3 || flatRestSeconds >= 60.0) {
                            "Post-Peak Cooling"
                        } else {
                            "Removed / Resting"
                        }
                    }
                }
            }
            previousSurfaceDerivativeCPerS = 0.4 * dSurfRaw + 0.6 * previousSurfaceDerivativeCPerS

            val estimatedAlpha = predictor.estimateEffectiveDiffusivity(
                currentTemps = temperaturesCelsius,
                prevTemps = snapshotPrev ?: previousFilteredTempsC,
                dtSeconds = dtSec.coerceAtLeast(1.0),
                coreIndex = lastCoreIndex,
                surfaceIndex = lastSurfaceIndex,
                baseDiffusivity = selectedMeatType.value.diffusivity,
                meatType = selectedMeatType.value,
                isOrthogonalHeating = isOrtho || isRestingModeState.value
            )
            effectiveDiffusivityState.value = 0.25 * estimatedAlpha + 0.75 * effectiveDiffusivityState.value

            val effectiveSurfForPhi = if (isOrtho) {
                val slab = predictor.buildOrthogonalSlabProfile(
                    coreTempC = coreC,
                    vPerpCPerS = vPerpCPerS,
                    alpha = effectiveDiffusivityState.value,
                    ambientTempC = ambC,
                    maxInternalTempC = maxIntC
                )
                estimatedHalfThicknessMetersState.value = slab.halfThicknessMeters
                max(surfC, slab.estimatedSurfaceTempC)
            } else {
                surfC
            }
            val subSurfC = temperaturesCelsius.getOrElse((lastSurfaceIndex - 1).coerceAtLeast(0)) { surfC }
            surfaceMoisturePhiState.value = predictor.estimateSurfaceMoisturePhi(
                surfaceTempC = effectiveSurfForPhi,
                subSurfaceTempC = subSurfC,
                ambientTempC = ambC,
                previousPhi = surfaceMoisturePhiState.value,
                dtSeconds = dtSec,
                isWrapped = selectedRestingEnvironment.value.isInsulated
            )

            if (coreC in 10.0..54.44) {
                comeUpDurationMinutes.value = comeUpDurationMinutes.value + (dtSec / 60.0)
                if (comeUpDurationMinutes.value > 120.0) {
                    slowComeUpPenaltyActive.value = true
                }
            }

            val log10Step = ThermalDoseIntegrator.salmonellaLog10RatePerSecond(
                tempC = coreC,
                meatType = selectedMeatType.value,
                slowComeUpAdapted = slowComeUpPenaltyActive.value
            ) * dtSec
            livePasteurizationLog10.value = (livePasteurizationLog10.value + log10Step).coerceAtMost(15.0)

            val meanMeatTempC = 0.6 * coreC + 0.4 * effectiveSurfForPhi
            val kColl = ThermalDoseIntegrator.collagenHydrolysisRatePerSecond(meanMeatTempC)
            if (kColl > 0.0) {
                intactCollagenFraction *= exp(-kColl * dtSec)
                collagenConversionPct.value = ((1.0 - intactCollagenFraction) * 100.0).coerceIn(0.0, 100.0)
            }

            previousRawMeasTempsC = DoubleArray(8) { idx -> rawTemps.getOrElse(idx) { 0.0 } }
            previousRawCoreC = coreC
            previousRawAmbC = ambC
            previousRawSurfC = surfC
            previousFilteredTempsC = snapshotPrev
            filterInitialized = true
            lastUpdateTimestampMs = nowMs

            T1.value = f(temperaturesCelsius[0]); T2.value = f(temperaturesCelsius[1])
            T3.value = f(temperaturesCelsius[2]); T4.value = f(temperaturesCelsius[3])
            T5.value = f(temperaturesCelsius[4]); T6.value = f(temperaturesCelsius[5])
            T7.value = f(temperaturesCelsius[6]); T8.value = f(temperaturesCelsius[7])
        }

        fun fmt(v: Double?) = v?.let { String.format(Locale.US, "%.1f", convertTemperature(it)) } ?: "---"

        rawCoreTemperatureC.value = state.coreTemperatureCelsius ?: 0.0
        rawSurfaceTemperatureC.value = state.surfaceTemperatureCelsius ?: 0.0
        rawAmbientTemperatureC.value = state.ambientTemperatureCelsius ?: 0.0

        instantRead.value = fmt(state.instantReadCelsius)
        coreTemperature.value = fmt(state.coreTemperatureCelsius)
        surfaceTemperature.value = fmt(state.surfaceTemperatureCelsius)
        ambientTemperature.value = fmt(state.ambientTemperatureCelsius)
        heatStartTemperature.value = fmt(state.heatStartTemperatureCelsius)
        estimateCore.value = fmt(state.estimatedCoreCelsius)
        percentThroughCook.value = state.predictionPercent?.let { "${it.roundToInt()}%" } ?: "---"
        prediction.value = state.predictionSeconds?.let { secs ->
            val mins = secs.toLong() / 60
            val remSecs = secs.toLong() % 60
            String.format(Locale.US, "%02d:%02d", mins, remSecs)
        } ?: "---"

        uploadStatus.value = if (state.uploadState is ProbeUploadState.ProbeUploadInProgress) "Uploading..." else if (state.uploadState is ProbeUploadState.ProbeUploadComplete) "Complete" else "Connect"
        recordRange.value = if (state.connectionState == DeviceConnectionState.CONNECTED) "${state.minSequenceNumber} : ${state.maxSequenceNumber}" else ""
        connectionDescription.value = state.connectionState.toString()
        virtualCoreSensor.value = state.virtualSensors.virtualCoreSensor.toString()
        virtualSurfaceSensor.value = state.virtualSensors.virtualSurfaceSensor.toString()
        virtualAmbientSensor.value = state.virtualSensors.virtualAmbientSensor.toString()

        predictionState.value = state.predictionState?.toString() ?: ""
        val hwSetPointC = state.setPointTemperatureCelsius?.takeIf {
            it >= DeviceManager.MINIMUM_PREDICTION_SETPOINT_CELSIUS &&
                state.predictionMode != null &&
                state.predictionMode != ProbePredictionMode.NONE
        }
        val effectiveSetPointC = userTargetTemperatureC ?: hwSetPointC
        activeSetPointC = effectiveSetPointC

        if (effectiveSetPointC != null) {
            rawSetPointTemperatureC.value = effectiveSetPointC
            setPointTemperature.value = convertTemperature(effectiveSetPointC).roundToInt().toString()
            predictionMode.value = if (state.predictionMode != null && state.predictionMode != ProbePredictionMode.NONE) {
                state.predictionMode.toString()
            } else {
                ProbePredictionMode.TIME_TO_REMOVAL.toString()
            }
        } else {
            rawSetPointTemperatureC.value = state.setPointTemperatureCelsius ?: DeviceManager.MINIMUM_PREDICTION_SETPOINT_CELSIUS
            setPointTemperature.value = ""
            predictionMode.value = state.predictionMode?.toString() ?: ""
        }
        predictionType.value = state.predictionType?.toString() ?: ""

        hasValidTemps = (state.coreTemperatureCelsius != null || temperaturesCelsius.any { it > 0.0 })

        recalculateCarryover()

        if (currentCoreC > 0.0 && (nowMs - lastHistorySampleTimestampMs >= 9_500L || glidePathHistory.isEmpty())) {
            lastHistorySampleTimestampMs = nowMs
            if (glidePathHistory.size >= MAX_GLIDE_PATH_POINTS) {
                glidePathHistory.removeAt(0)
            }
            val targetC = getEffectiveTargetTempC()
            val peakC = rawPredictedRestingPeakC.value.takeIf { it > 0.0 } ?: currentCoreC
            val pullC = targetC - (peakC - currentCoreC).coerceAtLeast(0.0)
            glidePathHistory.add(
                GlidePathSample(
                    timestampMs = nowMs,
                    temperaturesC = DoubleArray(8) { temperaturesCelsius[it] },
                    coreIndex = lastCoreIndex.coerceIn(0, 6),
                    surfaceIndex = lastSurfaceIndex.coerceIn((lastCoreIndex + 1).coerceAtMost(7), 7),
                    coreTempC = currentCoreC,
                    surfaceTempC = currentSurfC,
                    effectiveAlpha = effectiveDiffusivityState.value,
                    predictedPeakCoreC = peakC,
                    suggestedPullTempC = pullC
                )
            )
        }
    }

    fun getEffectiveTargetTempC(): Double {
        return userTargetTemperatureC ?: activeSetPointC ?: if (setPointTemperature.value.isNotEmpty()) {
            rawSetPointTemperatureC.value
        } else {
            when (selectedMeatType.value) {
                MeatType.POULTRY -> 68.33  // 155°F (FSIS 7-log in 49s)
                MeatType.PORK -> 62.78     // 145°F (USDA whole-muscle minimum)
                MeatType.FISH -> 57.22     // 135°F
                MeatType.MARBLED_BEEF -> 94.44 // 202°F (brisket/pork butt)
                else -> 57.22              // 135°F (medium-rare beef)
            }
        }
    }

    fun computeSampleCarryover(
        profileTempsC: DoubleArray,
        coreIdx: Int,
        surfIdx: Int,
        coreTempC: Double,
        targetTempC: Double,
        alpha: Double? = null
    ): Pair<Double, Double> {
        val validCore = coreIdx.coerceIn(0, 6)
        val validSurf = surfIdx.coerceIn(validCore + 1, 7)
        val spanCount = validSurf - validCore + 1
        val activeProfile = DoubleArray(spanCount) { idx ->
            profileTempsC.getOrElse(validCore + idx) { coreTempC }
        }
        val radiusMeters = (validSurf - validCore) * CarryoverPredictor.SENSOR_SPACING_METERS
        val effectiveAlpha = alpha ?: effectiveDiffusivityState.value

        val result = predictor.predictRestingTrajectory(
            profile = activeProfile,
            radiusMeters = radiusMeters,
            alpha = effectiveAlpha,
            meatType = selectedMeatType.value,
            restingEnvironment = selectedRestingEnvironment.value,
            surfaceMoisturePhi = surfaceMoisturePhiState.value,
            targetTempC = targetTempC
        )
        return result.peakCoreTempC to result.pullTempC
    }

    fun toDisplayTemperature(temperatureC: Double): Double = convertTemperature(temperatureC)

    private fun fitExponentialTauSeconds(samples: List<Pair<Double, Double>>): Double? {
        val window = samples.takeLast(24).filter { it.second > 0.001 }
        if (window.size < 8) return null
        val n = window.size.toDouble()
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumXY = 0.0
        for ((x, rate) in window) {
            val y = ln(rate)
            sumX += x
            sumY += y
            sumXX += x * x
            sumXY += x * y
        }
        val denom = n * sumXX - sumX * sumX
        if (abs(denom) < 1e-6) return null
        val slope = (n * sumXY - sumX * sumY) / denom
        return if (slope < -0.0005) -1.0 / slope else null
    }

    private fun selectBestAxialProfile(coreIdx: Int, surfIdx: Int, coreC: Double): Pair<DoubleArray, Double> {
        val handleProfile = if (coreIdx < surfIdx && surfIdx in 0..7) {
            DoubleArray(surfIdx - coreIdx + 1) { i -> temperaturesCelsius[coreIdx + i] }
        } else null
        val tipProfile = if (coreIdx > 0) {
            DoubleArray(coreIdx + 1) { i -> temperaturesCelsius[coreIdx - i] }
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

    fun recalculateCarryover() {
        val target = getEffectiveTargetTempC()
        val safeCoreIdx = lastCoreIndex.coerceIn(0, 7)
        val safeSurfIdx = lastSurfaceIndex.coerceIn(0, 7)
        val coreC = if (rawCoreTemperatureC.value > 0.0) {
            rawCoreTemperatureC.value
        } else {
            temperaturesCelsius[safeCoreIdx]
        }
        val surfC = if (rawSurfaceTemperatureC.value > 0.0) {
            rawSurfaceTemperatureC.value
        } else {
            temperaturesCelsius[safeSurfIdx]
        }
        val ambC = if (rawAmbientTemperatureC.value > 0.0) {
            rawAmbientTemperatureC.value
        } else {
            temperaturesCelsius[7]
        }

        if (!hasValidTemps) {
            suggestedPullTemp.value = "---"
            timeToPeakMinutes.value = "---"
            predictedRestingPeakTemp.value = "---"
            projectedRestPasteurizationLog10.value = livePasteurizationLog10.value
            historyVersion.value = historyVersion.value + 1
            return
        }

        val env = selectedRestingEnvironment.value
        val meat = selectedMeatType.value
        val alpha = effectiveDiffusivityState.value
        val maxIntC = maxInternalTempC(coreC)

        val apogeePred = latestApogeePrediction
        val result: CarryoverPredictionResult = when {
            coreC < 25.0 && surfC <= env.ambientTempC + 2.0 && dCoreEmaCPerS < 0.005 -> {
                solverModeLabel.value = "COLD"
                CarryoverPredictionResult(coreC, 0.0, target, doubleArrayOf(coreC), 2.0)
            }

            // Primary path: Apogee Layer 2 (Cooking / Reverse-Sear) & Layer 3 (Live MAP Rest / Peaked)
            apogeePred != null && apogeePred.phase != ApogeeEngine.CookPhase.IDLE -> {
                when (apogeePred.phase) {
                    ApogeeEngine.CookPhase.COOKING -> {
                        solverModeLabel.value = if (apogeePred.isInheritedReverseSear) "APOGEE REV-SEAR" else "APOGEE COOK"
                        val activeCookMin = if (apogeeEngine.sampleCount() > apogeeEngine.cookStartIdx) {
                            (apogeeEngine.sampleAt(apogeeEngine.sampleCount() - 1).timestampSec -
                                apogeeEngine.sampleAt(apogeeEngine.cookStartIdx).timestampSec) / 60.0
                        } else 0.0
                        val estTpkMin = if (activeCookMin < 5.0 && !apogeePred.isInheritedReverseSear) {
                            3.5 * apogeeEngine.restingPreset.timeToPeakMultiplier
                        } else {
                            max(1.0, ApogeeEngine.C_TPK * apogeeEngine.restingPreset.timeToPeakMultiplier * apogeePred.thetaDeadMin)
                        }
                        val carryC = max(0.0, ApogeeEngine.K_SHAPE * apogeePred.coreRateCPerMin * estTpkMin)
                        val peakC = coreC + carryC
                        val tpkSec = estTpkMin * 60.0
                        CarryoverPredictionResult(
                            peakCoreTempC = peakC,
                            timeToPeakSeconds = tpkSec,
                            pullTempC = target - carryC,
                            restingCoreTrajectoryC = buildSyntheticRestTrajectory(coreC, peakC, tpkSec),
                            dtStepSeconds = 2.0
                        )
                    }

                    ApogeeEngine.CookPhase.RESTING -> {
                        solverModeLabel.value = "APOGEE REST"
                        val peakC = max(coreC, apogeePred.predictedPeakCoreC)
                        val remRiseC = (peakC - coreC).coerceAtLeast(0.0)
                        val tpkSec = (apogeePred.estimatedTimeToPeakMin * 60.0).coerceAtLeast(0.0)
                        CarryoverPredictionResult(
                            peakCoreTempC = peakC,
                            timeToPeakSeconds = tpkSec,
                            pullTempC = target - remRiseC,
                            restingCoreTrajectoryC = buildSyntheticRestTrajectory(coreC, peakC, tpkSec),
                            dtStepSeconds = 2.0
                        )
                    }

                    ApogeeEngine.CookPhase.PEAKED -> {
                        solverModeLabel.value = "APOGEE PEAKED"
                        val peakC = max(coreC, apogeePred.predictedPeakCoreC)
                        CarryoverPredictionResult(
                            peakCoreTempC = peakC,
                            timeToPeakSeconds = 0.0,
                            pullTempC = target,
                            restingCoreTrajectoryC = doubleArrayOf(coreC),
                            dtStepSeconds = 2.0
                        )
                    }

                    ApogeeEngine.CookPhase.IDLE -> {
                        solverModeLabel.value = "APOGEE IDLE"
                        CarryoverPredictionResult(coreC, 0.0, target, doubleArrayOf(coreC), 2.0)
                    }
                }
            }

            // Early warm-up fallback (< 45s of samples before Apogee Layer 1 confirms cooking)
            isRestingModeState.value -> {
                if (coolingStreakInRest >= 3 || flatRestSeconds >= 60.0) {
                    solverModeLabel.value = "POST-PEAK"
                    CarryoverPredictionResult(coreC, 0.0, target, doubleArrayOf(coreC), 2.0)
                } else {
                    solverModeLabel.value = "REST LIVE"
                    val slab = predictor.buildOrthogonalSlabProfile(
                        coreTempC = coreC,
                        vPerpCPerS = max(vPerpCPerS, dCoreEmaCPerS * 0.85),
                        alpha = alpha,
                        ambientTempC = max(ambC, recentCookingAmbientC),
                        maxInternalTempC = maxIntC,
                        fixedHalfThicknessMeters = halfThicknessAtPullM
                    )
                    val cnRes = predictor.predictRestingTrajectory(
                        profile = slab.profileC,
                        radiusMeters = halfThicknessAtPullM,
                        alpha = alpha,
                        meatType = meat,
                        restingEnvironment = env,
                        surfaceMoisturePhi = surfaceMoisturePhiState.value,
                        targetTempC = target,
                        geometryShapeFactor = 0
                    )

                    val tRestSec = ((System.currentTimeMillis() - (restStartTimestampMs ?: System.currentTimeMillis())) / 1000.0).coerceAtLeast(0.0)
                    val tauPrior = max(25.0, 0.72 * (halfThicknessAtPullM * halfThicknessAtPullM) / (PI * PI * max(8.0e-8, alpha)))
                    val minRestForFit = max(35.0, 0.25 * tauPrior)

                    if (restDecaySamples.size >= 8 && tRestSec >= minRestForFit && dCoreEmaCPerS < 0.80 * dCoreAtPullCPerS && dCoreEmaCPerS > 0.001) {
                        val rawTau = fitExponentialTauSeconds(restDecaySamples) ?: tauPrior
                        val tauClamped = rawTau.coerceIn(0.5 * tauPrior, 1.5 * tauPrior)
                        val expPeakC = coreC + dCoreEmaCPerS * tauClamped
                        val expTpkSec = max(6.0, tauClamped * ln(max(1.05, dCoreEmaCPerS / 0.0015)))
                        val blendedPeakC = 0.75 * expPeakC + 0.25 * cnRes.peakCoreTempC
                        val blendedTpkSec = 0.75 * expTpkSec + 0.25 * cnRes.timeToPeakSeconds
                        val rise = (blendedPeakC - coreC).coerceAtLeast(0.0)
                        CarryoverPredictionResult(
                            peakCoreTempC = blendedPeakC,
                            timeToPeakSeconds = blendedTpkSec,
                            pullTempC = target - rise,
                            restingCoreTrajectoryC = cnRes.restingCoreTrajectoryC,
                            dtStepSeconds = cnRes.dtStepSeconds
                        )
                    } else {
                        cnRes
                    }
                }
            }

            isOrthogonalHeatingState.value -> {
                solverModeLabel.value = "ORTHO SLAB"
                val slab = predictor.buildOrthogonalSlabProfile(
                    coreTempC = coreC,
                    vPerpCPerS = vPerpCPerS,
                    alpha = alpha,
                    ambientTempC = max(ambC, recentCookingAmbientC),
                    maxInternalTempC = maxIntC
                )
                estimatedHalfThicknessMetersState.value = slab.halfThicknessMeters
                predictor.predictRestingTrajectory(
                    profile = slab.profileC,
                    radiusMeters = slab.halfThicknessMeters,
                    alpha = alpha,
                    meatType = meat,
                    restingEnvironment = env,
                    surfaceMoisturePhi = surfaceMoisturePhiState.value,
                    targetTempC = target,
                    geometryShapeFactor = 0
                )
            }

            else -> {
                solverModeLabel.value = "AXIAL 1D"
                val (activeProfile, radialMeters) = selectBestAxialProfile(safeCoreIdx, safeSurfIdx, coreC)
                predictor.predictRestingTrajectory(
                    profile = activeProfile,
                    radiusMeters = max(radialMeters, smoothedRadiusMeters),
                    alpha = alpha,
                    meatType = meat,
                    restingEnvironment = env,
                    surfaceMoisturePhi = surfaceMoisturePhiState.value,
                    targetTempC = target,
                    geometryShapeFactor = 1
                )
            }
        }

        rawSuggestedPullTempC.value = result.pullTempC
        suggestedPullTemp.value = String.format(Locale.US, "%.1f", convertTemperature(result.pullTempC))
        rawPredictedRestingPeakC.value = result.peakCoreTempC
        predictedRestingPeakTemp.value = String.format(Locale.US, "%.1f", convertTemperature(result.peakCoreTempC))

        // Unit-invariant Celsius pull-zone detection (0.28°C ≈ 0.5°F pull margin, 1.67°C ≈ 3.0°F approaching)
        val restingNow = isRestingModeState.value ||
            apogeePhaseState.value == ApogeeEngine.CookPhase.RESTING ||
            apogeePhaseState.value == ApogeeEngine.CookPhase.PEAKED
        val inPullNow = !restingNow &&
            coreC > 25.0 &&
            (result.peakCoreTempC >= target - 0.28 || coreC >= result.pullTempC - 0.28)
        val approachingNow = !restingNow && !inPullNow &&
            coreC > 25.0 &&
            (coreC >= result.pullTempC - 1.67)
        isInPullZoneState.value = inPullNow
        isApproachingPullState.value = approachingNow
        val rateCPerMin = apogeeCoreRateCPerMinState.value
        val remToPullC = result.pullTempC - coreC
        estimatedSecondsToPullState.value = when {
            restingNow || coreC <= 25.0 -> null
            inPullNow || remToPullC <= 0.0 -> 0L
            rateCPerMin > 0.04 -> ((remToPullC / rateCPerMin) * 60.0).roundToInt().toLong().coerceIn(1L, 43_200L)
            else -> null
        }

        val tPeakSec = result.timeToPeakSeconds.roundToInt().coerceAtLeast(0)
        val tPeakMin = result.timeToPeakSeconds / 60.0
        rawTimeToPeakMinutes.value = tPeakMin
        timeToPeakMinutes.value = String.format(Locale.US, "%d:%02d", tPeakSec / 60, tPeakSec % 60)

        val restLog10Add = ThermalDoseIntegrator.integrateTrajectorySalmonellaLog10(
            trajectoryC = result.restingCoreTrajectoryC,
            dtSeconds = result.dtStepSeconds,
            meatType = meat,
            slowComeUpAdapted = slowComeUpPenaltyActive.value
        )
        projectedRestPasteurizationLog10.value = (livePasteurizationLog10.value + restLog10Add).coerceAtMost(15.0)
        historyVersion.value = historyVersion.value + 1
    }

    private fun f(v: Double) = String.format(Locale.US, "%.1f", convertTemperature(v))
    private fun convertTemperature(temperature: Double) : Double { return convertTemperatureUnits(temperature) }
}
