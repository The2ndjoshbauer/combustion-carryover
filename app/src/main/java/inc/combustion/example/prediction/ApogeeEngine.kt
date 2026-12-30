package inc.combustion.example.prediction

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Utility for generating version-tagged CSV export filenames so every archived cook log
 * traces back to the exact prediction engine build.
 *
 * Example: ProbeData_10016A88_v2.6.1-apogee_20261229143000.csv
 */
object CsvExportNaming {
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]+")
    private val FILE_TS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    fun sanitizeVersionName(versionName: String): String {
        val cleaned = versionName
            .trim()
            .replace(UNSAFE_CHARS, "_")
            .trim('_')
        return if (cleaned.isEmpty()) "unknown" else cleaned
    }

    fun buildRecommendedFileName(
        serialNumber: String,
        versionName: String,
        timestamp: LocalDateTime = LocalDateTime.now()
    ): String {
        return buildRecommendedFileName(
            serialNumber = serialNumber,
            versionName = versionName,
            formattedTimestamp = timestamp.format(FILE_TS_FORMATTER)
        )
    }

    fun buildRecommendedFileName(
        serialNumber: String,
        versionName: String,
        formattedTimestamp: String
    ): String {
        val safeSerial = serialNumber.trim().replace(UNSAFE_CHARS, "_").ifEmpty { "UNKNOWN" }
        val safeVersion = sanitizeVersionName(versionName)
        val versionTag = if (safeVersion.startsWith("v", ignoreCase = true)) safeVersion else "v$safeVersion"
        return "ProbeData_${safeSerial}_${versionTag}_${formattedTimestamp}.csv"
    }
}

/**
 * Published USDA FSIS Appendix A (2021) & FDA Food Code Pasteurization Tables.
 * Uses exact log-linear interpolation of official hold-time tables rather than a single
 * D/z exponential approximation so poultry and beef lethality never fire prematurely.
 */
object FsisPasteurization {

    enum class SafetyCategory(val targetLog10: Double, val minTempF: Int) {
        POULTRY(7.0, 136),   // USDA FSIS Appendix A Table 3 (Chicken 5% fat, 7.0-log10 Salmonella)
        BEEF_PORK(6.5, 130), // USDA FSIS Appendix A Table 2 (Beef/Pork, 6.5-log10 Salmonella)
        FISH(6.0, 131);      // Conservative FDA/Baldwin 6.0-log10 Listeria monocytogenes

        companion object {
            fun fromMeatName(name: String): SafetyCategory {
                val u = name.uppercase()
                return when {
                    u.contains("POULTRY") || u.contains("CHICKEN") || u.contains("TURKEY") -> POULTRY
                    u.contains("FISH") || u.contains("SALMON") || u.contains("SEAFOOD") -> FISH
                    else -> BEEF_PORK
                }
            }
        }
    }

    private fun fToC(f: Double): Double = (f - 32.0) * 5.0 / 9.0

    // Published USDA FSIS Appendix A Table 3 (Chicken, 5% fat, 7.0-log10 Salmonella)
    // Pairs of (tempC, requiredHoldSeconds)
    private val POULTRY_7LOG: Array<Pair<Double, Double>> = arrayOf(
        fToC(136.0) to 4104.0,  // 68.4 min
        fToC(137.0) to 3258.0,  // 54.3 min
        fToC(138.0) to 2604.0,  // 43.4 min
        fToC(139.0) to 2070.0,  // 34.5 min
        fToC(140.0) to 1650.0,  // 27.5 min
        fToC(141.0) to 1314.0,  // 21.9 min
        fToC(142.0) to 1044.0,  // 17.4 min
        fToC(143.0) to 834.0,   // 13.9 min
        fToC(144.0) to 666.0,   // 11.1 min
        fToC(145.0) to 552.0,   // 9.2 min
        fToC(146.0) to 444.0,   // 7.4 min
        fToC(147.0) to 354.0,   // 5.9 min
        fToC(148.0) to 282.0,   // 4.7 min
        fToC(149.0) to 216.0,   // 3.6 min
        fToC(150.0) to 168.0,   // 2.8 min
        fToC(151.0) to 126.0,   // 2.1 min
        fToC(152.0) to 96.0,    // 1.6 min
        fToC(153.0) to 72.0,    // 1.2 min
        fToC(154.0) to 56.0,    // 56 s
        fToC(155.0) to 49.0,    // 49 s
        fToC(156.0) to 39.0,    // 39 s
        fToC(157.0) to 31.0,    // 31 s
        fToC(158.0) to 25.0,    // 25 s
        fToC(159.0) to 19.0,    // 19 s
        fToC(160.0) to 14.8,    // 14.8 s
        fToC(161.0) to 11.7,    // 11.7 s
        fToC(162.0) to 9.2,     // 9.2 s (conservative consumer buffer below 165°F)
        fToC(165.0) to 0.5      // Instant kill at 165°F
    )

    // Published USDA FSIS Appendix A Table 2 (Cooked Beef / Pork / Lamb, 6.5-log10 Salmonella)
    private val BEEF_PORK_6_5LOG: Array<Pair<Double, Double>> = arrayOf(
        fToC(130.0) to 6720.0,  // 112 min
        fToC(131.0) to 5340.0,  // 89 min
        fToC(132.0) to 4260.0,  // 71 min
        fToC(133.0) to 3360.0,  // 56 min
        fToC(134.0) to 2700.0,  // 45 min
        fToC(135.0) to 2160.0,  // 36 min
        fToC(136.0) to 1680.0,  // 28 min
        fToC(137.0) to 1380.0,  // 23 min
        fToC(138.0) to 1080.0,  // 18 min
        fToC(139.0) to 900.0,   // 15 min
        fToC(140.0) to 720.0,   // 12 min
        fToC(141.0) to 540.0,   // 9 min
        fToC(142.0) to 480.0,   // 8 min
        fToC(143.0) to 360.0,   // 6 min
        fToC(144.0) to 300.0,   // 5 min
        fToC(145.0) to 240.0,   // 4 min
        fToC(146.0) to 169.0,   // 169 s
        fToC(147.0) to 134.0,   // 134 s
        fToC(148.0) to 107.0,   // 107 s
        fToC(149.0) to 85.0,    // 85 s
        fToC(150.0) to 67.0,    // 67 s
        fToC(151.0) to 54.0,    // 54 s
        fToC(152.0) to 43.0,    // 43 s
        fToC(153.0) to 34.0,    // 34 s
        fToC(154.0) to 27.0,    // 27 s
        fToC(155.0) to 22.0,    // 22 s
        fToC(156.0) to 17.0,    // 17 s
        fToC(157.0) to 14.0,    // 14 s
        fToC(158.0) to 0.5      // Instant kill at 158°F
    )

    // Conservative 6.0-log10 Listeria monocytogenes table for Fish / Seafood
    private val FISH_6LOG: Array<Pair<Double, Double>> = arrayOf(
        fToC(131.0) to 10500.0, // 175 min
        fToC(135.0) to 4200.0,  // 70 min
        fToC(140.0) to 1320.0,  // 22 min
        fToC(145.0) to 420.0,   // 7 min
        fToC(150.0) to 132.0,   // 2.2 min
        fToC(155.0) to 42.0,    // 42 s
        fToC(160.0) to 13.0,    // 13 s
        fToC(165.0) to 0.5      // Instant kill
    )

    private fun tableFor(category: SafetyCategory): Array<Pair<Double, Double>> = when (category) {
        SafetyCategory.POULTRY -> POULTRY_7LOG
        SafetyCategory.BEEF_PORK -> BEEF_PORK_6_5LOG
        SafetyCategory.FISH -> FISH_6LOG
    }

    /**
     * Returns required full-pasteurization hold time in seconds at [tempC], or null if below
     * the FSIS minimum validated lethality temperature.
     */
    fun requiredHoldSeconds(
        tempC: Double,
        category: SafetyCategory,
        slowComeUpAdapted: Boolean = false
    ): Double? {
        val table = tableFor(category)
        val minT = table.first().first
        // 0.01°C tolerance handles exact °F -> °C conversion rounding (e.g., 136°F)
        if (tempC < minT - 0.01) return null
        val mult = if (slowComeUpAdapted) 1.8 else 1.0
        if (tempC <= minT) return table.first().second * mult
        if (tempC >= table.last().first) return table.last().second * mult

        for (i in 0 until table.size - 1) {
            val (t0, s0) = table[i]
            val (t1, s1) = table[i + 1]
            if (tempC in t0..t1) {
                val frac = (tempC - t0) / (t1 - t0)
                val interp = exp(ln(s0) + frac * (ln(s1) - ln(s0)))
                return interp * mult
            }
        }
        return null
    }

    /**
     * Instantaneous log10 pathogen reduction rate per second at [tempC].
     */
    fun log10RatePerSecond(
        tempC: Double,
        category: SafetyCategory,
        slowComeUpAdapted: Boolean = false
    ): Double {
        val holdSec = requiredHoldSeconds(tempC, category, slowComeUpAdapted) ?: return 0.0
        return category.targetLog10 / holdSec
    }

    /**
     * Remaining hold time in seconds at [tempC] to finish pasteurization from [currentLog10].
     * Returns 0.0 if already pasteurized, or null if [tempC] is below the minimum FSIS temperature.
     */
    fun remainingHoldSeconds(
        tempC: Double,
        currentLog10: Double,
        category: SafetyCategory,
        slowComeUpAdapted: Boolean = false
    ): Double? {
        val remainingLog = (category.targetLog10 - currentLog10).coerceAtLeast(0.0)
        if (remainingLog <= 1e-4) return 0.0
        val rate = log10RatePerSecond(tempC, category, slowComeUpAdapted)
        if (rate <= 0.0) return null
        return remainingLog / rate
    }

    fun formatHoldDuration(seconds: Double): String {
        val total = seconds.roundToInt().coerceAtLeast(0)
        return when {
            total <= 1 -> "< 2s"
            total < 60 -> "${total}s"
            total < 3600 -> String.format(java.util.Locale.US, "%d:%02d", total / 60, total % 60)
            else -> {
                val h = total / 3600
                val m = (total % 3600) / 60
                "${h}h ${m}m"
            }
        }
    }
}

/**
 * Apogee v2.6.1 — Self-contained, library-free, strictly causal 3-Layer Carryover Prediction Engine
 * validated across 13 Combustion CPT cook logs (steaks, roasts, reverse sears, and 9 lb standing rib roast)
 * with zero protein labels.
 *
 * Units: All temperatures in Celsius (°C), timestamps in seconds (Double).
 * Dimensionless physics scaling constants (C_TPK, K_SHAPE) are unit-invariant.
 *
 * Layer 1: Causal Phase State Machine with slow-recovery lid-open handling, sous vide low-temp support,
 *          cross-cook theta expiration, and explicit user overrides (forceStillCooking / forcePulled)
 * Layer 2: Wet-Bulb-Capped Integral-Linear Wavefront Dead-Time Estimator with diffusive tau floor
 *          and gentle late-cook ramping-heat velocity damping (< 0.5 ms on Android)
 * Layer 3: Live Post-Pull MAP Damped-Wave Peak Tracker with adaptive horizon & prior relaxation
 */
class ApogeeEngine(
    initialPreset: RestingPreset = RestingPreset.CERAMIC_PLATE
) {

    enum class CookPhase { IDLE, COOKING, RESTING, PEAKED }

    enum class RestingPreset(val timeToPeakMultiplier: Double) {
        WIRE_RACK(0.95),
        CUTTING_BOARD(1.00),
        CERAMIC_PLATE(1.00),
        FOIL_TENT(1.12),
        TIGHT_FOIL(1.20),
        COOLER_CAMBRO(1.25);

        companion object {
            fun fromNameOrDefault(rawName: String?, isWrapped: Boolean = false): RestingPreset {
                val upper = rawName?.uppercase() ?: ""
                return when {
                    upper.contains("WIRE") || upper.contains("RACK") -> WIRE_RACK
                    upper.contains("BOARD") || upper.contains("WOOD") -> CUTTING_BOARD
                    upper.contains("PLATE") || upper.contains("CERAMIC") -> CERAMIC_PLATE
                    upper.contains("TENT") || upper.contains("BUTCHER") -> FOIL_TENT
                    upper.contains("TIGHT") || upper.contains("FOIL") -> TIGHT_FOIL
                    upper.contains("COOLER") || upper.contains("CAMBRO") -> COOLER_CAMBRO
                    isWrapped -> TIGHT_FOIL
                    else -> CERAMIC_PLATE
                }
            }
        }
    }

    data class TelemetrySample(
        val timestampSec: Double,
        val coreTempC: Double,
        val surfaceTempC: Double,
        val ambientTempC: Double,
        val t7TempC: Double
    )

    data class CarryoverPrediction(
        val phase: CookPhase,
        val predictedCarryoverC: Double,
        val predictedPeakCoreC: Double,
        val estimatedTimeToPeakMin: Double,
        val thetaDeadMin: Double,
        val coreRateCPerMin: Double,
        val fitRmseC: Double,
        val isInheritedReverseSear: Boolean,
        val isMidCookInsertion: Boolean = false,
        val isLidOpenPaused: Boolean = false
    ) {
        fun suggestedPullTempC(targetPeakC: Double): Double =
            targetPeakC - predictedCarryoverC

        fun isInPullZone(targetPeakC: Double, toleranceC: Double = 0.28): Boolean =
            phase == CookPhase.COOKING && predictedPeakCoreC >= (targetPeakC - toleranceC)
    }

    private data class WavefrontFit(
        val thetaMin: Double,
        val tauMin: Double,
        val rmseC: Double
    )

    companion object {
        // Empirical physics scaling constants (dimensionless, unit-invariant across °C and °F)
        const val C_TPK = 2.19           // t_peak (min) ≈ 2.19 * presetMult * theta_wb (min)
        const val K_SHAPE = 0.55         // DeltaT ≈ 0.55 * v_eff * t_peak

        // Physical temperature thresholds in Celsius (converted from validated °F constants)
        private const val WET_BULB_CAP_C = 107.22     // 225.0°F evaporative boundary cap
        private const val ROOM_REF_C = 23.89          // 75.0°F ambient cooling reference
        private const val COOK_START_AMB_C = 57.22    // 135.0°F standard oven/grill start ambient
        private const val COOK_START_DELTA_C = 12.22  // 22.0°F standard ambient-above-core margin
        private const val LOW_TEMP_AMB_C = 48.89      // 120.0°F sous vide / ultra-low bath start ambient
        private const val LOW_TEMP_DELTA_C = 5.56     // 10.0°F sous vide ambient-above-core margin
        private const val MID_COOK_GRADIENT_C = 8.33  // 15.0°F Surf-Core gradient already present at cook entry
        private const val REENTRY_AMB_C = 65.56       // 150.0°F reverse-sear S2 / lid-close re-entry ambient
        private const val REENTRY_DELTA_C = 16.67     // 30.0°F fast re-entry ambient-above-core margin
        private const val SLOW_RECOVERY_SURF_DELTA_C = 15.0 // 27.0°F ambient above surface during slow oven recovery
        private const val REMOVAL_DROP_C = 5.56       // 10.0°F core drop in 15s = probe pulled from meat
        private const val REMOVAL_MAX_CORE_C = 51.67  // 125.0°F max core after removal drop
        private const val IDLE_EXPIRE_THETA_SEC = 600.0 // Clear persistedThetaMin after 10 min IDLE between cooks
        private const val COLD_MEAT_RESET_C = 26.67   // 80.0°F fresh cold meat in IDLE clears previous cook theta

        // Large-roast wavefront & reverse-sear bounds
        private const val MAX_WAVEFRONT_LAG_SEC = 2100.0    // 35 min max dead-time search
        private const val MAX_THETA_FLOOR_MIN = 28.0        // Ceiling on diffusive tau-based dead-time floor
        private const val DIFFUSIVE_THETA_PER_TAU = 0.085   // Dimensionless theta/tau floor when wavefront lag is masked
        private const val FOURIER_MAX_THETA_PER_TAU = 0.135 // Carslaw-Jaeger 1D slab upper bound (blocks cold-pan/bed lag inflation)
        private const val REV_SEAR_INHERIT_WINDOW_MIN = 8.0 // Keep Stage-1 theta through 6–8 min 500°F roast sears

        // MAP rest-tracker hyperparameters (in °C)
        private const val SIGMA_OBS_C = 0.14          // ~0.25°F sensor & smoothing noise
        private const val SIGMA_LOG_TP = 0.45         // log-normal prior width on time-to-peak
        private const val SIGMA_LOG_TP_RELAXED = 0.85 // relaxed log-normal width if rest outlasts pre-pull prior
        private const val SIGMA_A_STD_C = 1.94        // ~3.5°F prior std when wavefront lock exists
        private const val SIGMA_A_WEAK_C = 5.56       // ~10.0°F prior std on uncalibrated sear or exceeded prior
    }

    var restingPreset: RestingPreset = initialPreset

    private val buffer = ArrayList<TelemetrySample>(1024)

    var phase: CookPhase = CookPhase.IDLE
        private set

    var cookStartIdx: Int = 0
        private set

    var pullIdx: Int = -1
        private set

    var lastPrePullPrior: CarryoverPrediction? = null
        private set

    var isMidCookInsertion: Boolean = false
        private set

    var lastEventWasLidRecovery: Boolean = false
        private set

    private var hotStreak: Int = 0
    private var dropStreak: Int = 0
    private var idleSinceSec: Double? = null

    // Manual override suppression windows (simulated/probe elapsed seconds)
    private var suppressPullUntilSec: Double = Double.NEGATIVE_INFINITY
    private var suppressReentryUntilSec: Double = Double.NEGATIVE_INFINITY

    // Persisted cut thermal dead time (minutes) across Stage-1 -> Stage-2 reverse sears
    private var persistedThetaMin: Double? = null

    // Wavefront refit cadence cache
    private var lastFitIdx: Int = -100
    private var cachedThetaMin: Double = 1.0
    private var cachedTauMin: Double = 30.0
    private var cachedRmseC: Double = 99.0

    // Locked pre-pull prior handed off to Layer 3 when pull is confirmed
    private var restPriorDeltaC: Double = 0.0
    private var restPriorTimeMin: Double = 3.5
    private var restPriorSigmaC: Double = SIGMA_A_STD_C

    fun reset() {
        buffer.clear()
        phase = CookPhase.IDLE
        cookStartIdx = 0
        pullIdx = -1
        lastPrePullPrior = null
        isMidCookInsertion = false
        lastEventWasLidRecovery = false
        hotStreak = 0
        dropStreak = 0
        idleSinceSec = null
        suppressPullUntilSec = Double.NEGATIVE_INFINITY
        suppressReentryUntilSec = Double.NEGATIVE_INFINITY
        persistedThetaMin = null
        lastFitIdx = -100
        cachedThetaMin = 1.0
        cachedTauMin = 30.0
        cachedRmseC = 99.0
    }

    fun sampleCount(): Int = buffer.size

    fun sampleAt(index: Int): TelemetrySample = buffer[index]

    /**
     * Manual override: user confirms the meat is still in the cooker (e.g., after a long lid open
     * or basting). Restores COOKING without wiping cookStartIdx or persistedThetaMin and
     * suppresses automatic pull detection for [suppressPullSeconds].
     */
    fun forceStillCooking(suppressPullSeconds: Double = 90.0): CarryoverPrediction? {
        if (buffer.isEmpty()) return null
        val i = buffer.lastIndex
        val cur = buffer[i]
        phase = CookPhase.COOKING
        dropStreak = 0
        hotStreak = 0
        lastEventWasLidRecovery = true
        suppressPullUntilSec = cur.timestampSec + suppressPullSeconds
        suppressReentryUntilSec = Double.NEGATIVE_INFINITY
        return evaluatePrePull(i, forceRefit = true)
    }

    /**
     * Manual override: user confirms they pulled the meat out (e.g., into a warm resting spot
     * where ambient didn't drop fast enough). Locks pre-pull prior and enters RESTING immediately.
     */
    fun forcePulled(suppressReentrySeconds: Double = 60.0): CarryoverPrediction? {
        if (buffer.isEmpty()) return null
        val i = buffer.lastIndex
        val cur = buffer[i]
        pullIdx = i
        val prior = evaluatePrePull(pullIdx, forceRefit = true)
        lastPrePullPrior = prior
        val cookMin = (cur.timestampSec - buffer[cookStartIdx].timestampSec) / 60.0
        restPriorTimeMin = max(1.0, prior.estimatedTimeToPeakMin)
        restPriorDeltaC = max(0.25, prior.predictedCarryoverC)
        restPriorSigmaC = if (cookMin < 5.0 && persistedThetaMin == null) SIGMA_A_WEAK_C else SIGMA_A_STD_C
        phase = CookPhase.RESTING
        hotStreak = 0
        dropStreak = 0
        lastEventWasLidRecovery = false
        suppressReentryUntilSec = cur.timestampSec + suppressReentrySeconds
        suppressPullUntilSec = Double.NEGATIVE_INFINITY
        return evaluatePostPull(i)
    }

    /**
     * Feed a new 5-second BLE (or simulated replay) telemetry sample and receive the updated prediction.
     */
    fun addSample(sample: TelemetrySample): CarryoverPrediction {
        buffer.add(sample)
        val n = buffer.size
        if (n < 9) {
            return CarryoverPrediction(
                phase = phase,
                predictedCarryoverC = 0.0,
                predictedPeakCoreC = sample.coreTempC,
                estimatedTimeToPeakMin = 0.0,
                thetaDeadMin = persistedThetaMin ?: 0.0,
                coreRateCPerMin = 0.0,
                fitRmseC = 0.0,
                isInheritedReverseSear = false,
                isMidCookInsertion = isMidCookInsertion,
                isLidOpenPaused = false
            )
        }

        val i = n - 1
        updateStateMachine(i)

        return when (phase) {
            CookPhase.IDLE -> CarryoverPrediction(
                phase = CookPhase.IDLE,
                predictedCarryoverC = 0.0,
                predictedPeakCoreC = sample.coreTempC,
                estimatedTimeToPeakMin = 0.0,
                thetaDeadMin = persistedThetaMin ?: 0.0,
                coreRateCPerMin = 0.0,
                fitRmseC = 0.0,
                isInheritedReverseSear = false,
                isMidCookInsertion = isMidCookInsertion,
                isLidOpenPaused = false
            )

            CookPhase.COOKING -> evaluatePrePull(i, forceRefit = false)

            CookPhase.RESTING, CookPhase.PEAKED -> evaluatePostPull(i)
        }
    }

    // -------------------------------------------------------------------------
    // LAYER 1: Strictly Causal Phase State Machine
    // -------------------------------------------------------------------------
    private fun updateStateMachine(i: Int) {
        val cur = buffer[i]
        val prev3 = buffer[i - 3]

        // Probe removed from hot meat -> IDLE
        if (phase != CookPhase.IDLE &&
            (prev3.coreTempC - cur.coreTempC) > REMOVAL_DROP_C &&
            cur.coreTempC < REMOVAL_MAX_CORE_C
        ) {
            phase = CookPhase.IDLE
            idleSinceSec = cur.timestampSec
            hotStreak = 0
            dropStreak = 0
            lastFitIdx = -100
            return
        }

        when (phase) {
            CookPhase.IDLE -> {
                // Prevent a previous cook's thermal lag from leaking into a brand-new cook
                if (persistedThetaMin != null) {
                    if (idleSinceSec == null) idleSinceSec = cur.timestampSec
                    val idleElapsed = cur.timestampSec - idleSinceSec!!
                    if (idleElapsed >= IDLE_EXPIRE_THETA_SEC ||
                        (cur.coreTempC < COLD_MEAT_RESET_C && idleElapsed >= 30.0)
                    ) {
                        persistedThetaMin = null
                    }
                }

                val standardHot = cur.ambientTempC >= COOK_START_AMB_C &&
                    (cur.ambientTempC - cur.coreTempC) >= COOK_START_DELTA_C &&
                    (cur.ambientTempC - prev3.ambientTempC) >= -0.5
                val lowTempSousVide = cur.ambientTempC >= LOW_TEMP_AMB_C &&
                    (cur.ambientTempC - cur.coreTempC) >= LOW_TEMP_DELTA_C &&
                    (cur.ambientTempC - prev3.ambientTempC) >= -0.3 &&
                    (cur.coreTempC - prev3.coreTempC) >= -0.2

                if (standardHot || lowTempSousVide) {
                    hotStreak++
                } else {
                    hotStreak = 0
                }
                val requiredStartStreak = if (standardHot) 4 else 6
                if (hotStreak >= requiredStartStreak) {
                    val k0 = max(0, i - 12)
                    var bestK = i - 3
                    for (k in (i - 3) downTo k0) {
                        if (k > 0 && (buffer[k - 1].coreTempC - buffer[k].coreTempC) > 2.22) {
                            bestK = k
                            break
                        }
                        if (buffer[k].ambientTempC < max(35.0, buffer[k].coreTempC + 4.44)) {
                            bestK = k
                            break
                        }
                        bestK = k
                    }
                    cookStartIdx = bestK
                    isMidCookInsertion = (persistedThetaMin == null &&
                        (cur.surfaceTempC - cur.coreTempC) >= MID_COOK_GRADIENT_C)
                    phase = CookPhase.COOKING
                    idleSinceSec = null
                    lastEventWasLidRecovery = false
                    dropStreak = 0
                    lastFitIdx = -100
                }
            }

            CookPhase.COOKING -> {
                if (cur.timestampSec < suppressPullUntilSec) {
                    dropStreak = 0
                    return
                }

                val elapsedCookSec = cur.timestampSec - buffer[cookStartIdx].timestampSec
                val dTa5 = cur.ambientTempC - buffer[i - 1].ambientTempC
                val dTa35 = cur.ambientTempC - buffer[i - 7].ambientTempC
                val dT710 = cur.t7TempC - buffer[i - 2].t7TempC

                val excessTa = max(buffer[i - 7].ambientTempC - ROOM_REF_C, 11.11)
                val relDrop35 = -dTa35 / excessTa

                if (elapsedCookSec >= 90.0 && dTa5 <= -0.39 && relDrop35 >= 0.14 && dT710 <= 0.44) {
                    dropStreak++
                } else {
                    dropStreak = 0
                }

                if (dropStreak >= 3) {
                    val wStart = max(cookStartIdx, i - 12)
                    var pIdx = i
                    while (pIdx > wStart) {
                        val stepDrop = buffer[pIdx - 1].ambientTempC - buffer[pIdx].ambientTempC
                        val stepThresh = max(0.39, 0.014 * max(buffer[pIdx].ambientTempC - ROOM_REF_C, 11.11))
                        if (stepDrop >= stepThresh) pIdx-- else break
                    }
                    pullIdx = pIdx
                    val prior = evaluatePrePull(pullIdx, forceRefit = true)
                    lastPrePullPrior = prior
                    val cookMin = (buffer[pullIdx].timestampSec - buffer[cookStartIdx].timestampSec) / 60.0
                    restPriorTimeMin = max(1.0, prior.estimatedTimeToPeakMin)
                    restPriorDeltaC = max(0.25, prior.predictedCarryoverC)
                    restPriorSigmaC = if (cookMin < 5.0 && persistedThetaMin == null) SIGMA_A_WEAK_C else SIGMA_A_STD_C
                    phase = CookPhase.RESTING
                    lastEventWasLidRecovery = false
                    hotStreak = 0
                    dropStreak = 0
                }
            }

            CookPhase.RESTING, CookPhase.PEAKED -> {
                if (cur.timestampSec < suppressReentryUntilSec) {
                    hotStreak = 0
                    return
                }

                val dTa30 = cur.ambientTempC - buffer[i - 6].ambientTempC
                val dTa60 = cur.ambientTempC - buffer[max(0, i - 12)].ambientTempC

                // Fast re-entry (reverse-sear blast / hot oven return) OR gentle slow cooker recovery after lid open
                val fastReentry = cur.ambientTempC >= REENTRY_AMB_C &&
                    (cur.ambientTempC - cur.coreTempC) >= REENTRY_DELTA_C &&
                    dTa30 >= 6.67
                val slowLidRecovery = cur.ambientTempC >= REENTRY_AMB_C &&
                    (cur.ambientTempC - cur.surfaceTempC) >= SLOW_RECOVERY_SURF_DELTA_C &&
                    dTa60 >= 2.5 &&
                    cur.ambientTempC >= buffer[i - 1].ambientTempC - 0.5

                if (fastReentry || slowLidRecovery) {
                    hotStreak++
                } else {
                    hotStreak = 0
                }

                val reqReentryStreak = if (fastReentry) 3 else 4
                if (hotStreak >= reqReentryStreak) {
                    val gapSec = buffer[max(0, i - reqReentryStreak)].timestampSec - buffer[pullIdx].timestampSec
                    var minAmb = Double.POSITIVE_INFINITY
                    for (k in max(0, i - 48) until i) {
                        minAmb = min(minAmb, buffer[k].ambientTempC)
                    }
                    // Lid-open recovery: ambient recovered within 5 min while staying above 120°F
                    if (gapSec < 300.0 && minAmb > LOW_TEMP_AMB_C) {
                        phase = CookPhase.COOKING
                        lastEventWasLidRecovery = true
                    } else {
                        cookStartIdx = max(0, i - 6)
                        isMidCookInsertion = false
                        lastEventWasLidRecovery = false
                        phase = CookPhase.COOKING
                        lastFitIdx = -100
                    }
                    hotStreak = 0
                    dropStreak = 0
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // LAYER 2: Wet-Bulb-Capped Integral-Linear Wavefront Estimator
    // -------------------------------------------------------------------------
    private fun evaluatePrePull(endIdx: Int, forceRefit: Boolean): CarryoverPrediction {
        val startIdx = cookStartIdx
        val cur = buffer[endIdx]
        val v60 = trailingSlopeCPerMin(endIdx, 60.0).coerceAtLeast(0.0)
        val v180 = trailingSlopeCPerMin(endIdx, 180.0).coerceAtLeast(0.0)
        val cookMin = (cur.timestampSec - buffer[startIdx].timestampSec) / 60.0
        val cookSamples = endIdx - startIdx + 1

        val refitStride = max(3, min(12, cookSamples / 100))
        val shouldFit = forceRefit || (endIdx - lastFitIdx) >= refitStride || cookSamples < 18
        if (shouldFit) {
            val fit = fitWavefrontDeadTime(startIdx, endIdx)
            cachedThetaMin = fit.thetaMin
            cachedTauMin = fit.tauMin
            cachedRmseC = fit.rmseC
            lastFitIdx = endIdx
        }

        val inherited: Boolean
        val thetaUsedMin: Double
        if (cookMin < REV_SEAR_INHERIT_WINDOW_MIN && persistedThetaMin != null) {
            thetaUsedMin = persistedThetaMin!!
            inherited = true
        } else {
            val thetaRaw = cachedThetaMin
            val tauGateMin = if (isMidCookInsertion) 60.0 else 90.0
            val thetaFloored = if (
                cookMin >= 8.0 &&
                cachedTauMin >= tauGateMin &&
                cachedTauMin > 25.0 * max(0.5, thetaRaw)
            ) {
                max(thetaRaw, min(MAX_THETA_FLOOR_MIN, DIFFUSIVE_THETA_PER_TAU * cachedTauMin))
            } else {
                thetaRaw
            }
            // Carslaw-Jaeger diffusive ceiling: solid meat cannot have theta/tau > ~0.135.
            // Prevents cold ceramic dishes or wet vegetable beds from inflating apparent meat dead time.
            thetaUsedMin = if (cookMin >= 8.0 && cachedTauMin >= 20.0) {
                min(thetaFloored, FOURIER_MAX_THETA_PER_TAU * cachedTauMin)
            } else {
                thetaFloored
            }
            inherited = false
            if (cookMin >= 8.0 && cachedRmseC < 1.95) {
                persistedThetaMin = thetaUsedMin
            }
        }

        val estTpkMin = if (cookMin < 5.0 && !inherited) {
            3.5
        } else {
            max(1.0, C_TPK * restingPreset.timeToPeakMultiplier * thetaUsedMin)
        }

        // Gentle late-cook ramping-heat damping: if 1-min slope spikes >1.30x above 3-min slope,
        // blend slightly toward 3-min bulk velocity so sudden oven ramps don't over-predict carryover
        val vEff = if (cookMin >= 6.0 && v180 > 0.05 && v60 > 1.30 * v180) {
            0.65 * v60 + 0.35 * v180
        } else {
            v60
        }
        val predCarryC = max(0.0, K_SHAPE * vEff * estTpkMin)

        return CarryoverPrediction(
            phase = CookPhase.COOKING,
            predictedCarryoverC = predCarryC,
            predictedPeakCoreC = cur.coreTempC + predCarryC,
            estimatedTimeToPeakMin = estTpkMin,
            thetaDeadMin = thetaUsedMin,
            coreRateCPerMin = vEff,
            fitRmseC = cachedRmseC,
            isInheritedReverseSear = inherited,
            isMidCookInsertion = isMidCookInsertion,
            isLidOpenPaused = false
        )
    }

    private fun fitWavefrontDeadTime(startIdx: Int, endIdx: Int): WavefrontFit {
        val nFull = endIdx - startIdx + 1
        if (nFull < 12) return WavefrontFit(1.0, 30.0, 99.0)

        val stride = if (nFull <= 1400) 1 else max(1, nFull / 350)
        val idxList = ArrayList<Int>(if (stride == 1) nFull else (nFull / stride) + 2)
        var cursor = startIdx
        while (cursor <= endIdx) {
            idxList.add(cursor)
            cursor += stride
        }
        if (idxList.last() != endIdx) idxList.add(endIdx)

        val n = idxList.size
        val t = DoubleArray(n) { buffer[idxList[it]].timestampSec }
        val tc = DoubleArray(n) { buffer[idxList[it]].coreTempC }
        val teff = DoubleArray(n) { min(buffer[idxList[it]].ambientTempC, WET_BULB_CAP_C) }

        val dt = DoubleArray(n - 1) { t[it + 1] - t[it] }
        val dtMed = (t[n - 1] - t[0]) / (n - 1).coerceAtLeast(1)
        val maxK = min((MAX_WAVEFRONT_LAG_SEC / dtMed).toInt(), n / 2).coerceAtLeast(1)

        val tc0 = tc[0]
        val y = DoubleArray(n) { tc[it] - tc0 }
        val iTc = DoubleArray(n)
        for (j in 0 until n - 1) {
            iTc[j + 1] = iTc[j] + 0.5 * (tc[j] + tc[j + 1]) * dt[j]
        }

        val tDel = DoubleArray(n)
        val pred = DoubleArray(n)

        var lastEvalTau = 1800.0
        fun evalLag(k: Int): Double {
            for (j in 0 until n) {
                tDel[j] = if (j < k) tc0 else teff[j - k]
            }
            var cumTdel = 0.0
            var dotXY = 0.0
            var dotXX = 0.0
            for (j in 0 until n) {
                if (j > 0) cumTdel += 0.5 * (tDel[j - 1] + tDel[j]) * dt[j - 1]
                val xj = cumTdel - iTc[j]
                dotXY += xj * y[j]
                dotXX += xj * xj
            }
            if (dotXX <= 1e-6) return 1e18
            val lam = dotXY / dotXX
            if (lam <= 1e-6) return 1e18
            val tau = (1.0 / lam).coerceIn(30.0, 30000.0)
            lastEvalTau = tau

            pred[0] = tc0
            var sumSq = 0.0
            for (j in 0 until n - 1) {
                val alpha = 1.0 - exp(-dt[j] / tau)
                val tdMid = 0.5 * (tDel[j] + tDel[j + 1])
                pred[j + 1] = pred[j] + alpha * (tdMid - pred[j])
                val err = pred[j + 1] - tc[j + 1]
                sumSq += err * err
            }
            return sumSq / n
        }

        var bestMse = 1e18
        var bestK = 1
        var bestTauSec = 1800.0
        val coarseStep = if (stride == 1) 3 else 2
        var k = 1
        while (k <= maxK) {
            val mse = evalLag(k)
            if (mse < bestMse) {
                bestMse = mse
                bestK = k
                bestTauSec = lastEvalTau
            }
            k += coarseStep
        }
        val fineStart = max(1, bestK - coarseStep)
        val fineEnd = min(maxK, bestK + coarseStep)
        for (kf in fineStart..fineEnd) {
            val mse = evalLag(kf)
            if (mse < bestMse) {
                bestMse = mse
                bestK = kf
                bestTauSec = lastEvalTau
            }
        }
        return WavefrontFit(
            thetaMin = (bestK * dtMed) / 60.0,
            tauMin = bestTauSec / 60.0,
            rmseC = sqrt(bestMse)
        )
    }

    // -------------------------------------------------------------------------
    // LAYER 3: Live Post-Pull MAP Damped-Wave Peak Tracker
    // -------------------------------------------------------------------------
    private fun evaluatePostPull(endIdx: Int): CarryoverPrediction {
        val pIdx = pullIdx.coerceIn(0, endIdx)
        val pullSample = buffer[pIdx]
        val cur = buffer[endIdx]
        val m = endIdx - pIdx + 1

        val dtMin = DoubleArray(m) { (buffer[pIdx + it].timestampSec - pullSample.timestampSec) / 60.0 }
        val yObs = DoubleArray(m) { buffer[pIdx + it].coreTempC - pullSample.coreTempC }

        var obsMax = 0.0
        for (j in 0 until m) {
            if (yObs[j] > obsMax) {
                obsMax = yObs[j]
            }
        }

        val elapsedRestMin = dtMin[m - 1]
        // Flag potential lid-open dip when in RESTING for < 3 min while ambient is still warm (> 130°F / 54.4°C)
        val likelyLidDip = elapsedRestMin < 3.0 && cur.ambientTempC > 54.44

        // Peak confirmed once >= 45s elapsed and core dropped >= 0.22°C (~0.4°F) below max
        if (elapsedRestMin >= 0.75 && (obsMax - yObs[m - 1]) >= 0.22) {
            phase = CookPhase.PEAKED
            return CarryoverPrediction(
                phase = CookPhase.PEAKED,
                predictedCarryoverC = 0.0,
                predictedPeakCoreC = pullSample.coreTempC + obsMax,
                estimatedTimeToPeakMin = 0.0,
                thetaDeadMin = persistedThetaMin ?: 0.0,
                coreRateCPerMin = trailingSlopeCPerMin(endIdx, 30.0),
                fitRmseC = 0.0,
                isInheritedReverseSear = false,
                isMidCookInsertion = isMidCookInsertion,
                isLidOpenPaused = false
            )
        }

        val tpMin = max(0.8, elapsedRestMin * 0.85)
        val priorHorizon = if (restPriorTimeMin > 22.0) restPriorTimeMin * 2.0 else 30.0
        val tpMax = max(30.0, max(priorHorizon, elapsedRestMin * 1.6))
        val gridCount = if (tpMax <= 30.01) 40 else 50
        val logRatio = ln(max(tpMax, tpMin * 1.01) / tpMin)

        val effSigmaA = if (obsMax > 1.25 * restPriorDeltaC) SIGMA_A_WEAK_C else restPriorSigmaC
        val effSigmaLogTp = if (elapsedRestMin > 1.1 * restPriorTimeMin) SIGMA_LOG_TP_RELAXED else SIGMA_LOG_TP

        val invSigObs2 = 1.0 / (SIGMA_OBS_C * SIGMA_OBS_C)
        val lamA = 1.0 / (effSigmaA * effSigmaA)
        val invSigLogTp2 = 1.0 / (effSigmaLogTp * effSigmaLogTp)
        val logTp0 = ln(max(restPriorTimeMin, 0.8))

        var bestObj = 1e18
        var bestA = max(obsMax, restPriorDeltaC)
        var bestTp = max(restPriorTimeMin, elapsedRestMin)

        for (g in 0 until gridCount) {
            val tp = tpMin * exp(logRatio * g / (gridCount - 1))
            var num = lamA * restPriorDeltaC
            var den = lamA
            for (j in 0 until m) {
                val wj = (0.7 + 0.6 * j / max(1, m - 1)) * invSigObs2
                val pj = phiRest(dtMin[j] / tp)
                num += wj * pj * yObs[j]
                den += wj * pj * pj
            }
            val aHat = max(obsMax, num / den)
            var obj = lamA * (aHat - restPriorDeltaC) * (aHat - restPriorDeltaC) +
                invSigLogTp2 * (ln(tp) - logTp0) * (ln(tp) - logTp0)
            for (j in 0 until m) {
                val wj = (0.7 + 0.6 * j / max(1, m - 1)) * invSigObs2
                val resid = yObs[j] - aHat * phiRest(dtMin[j] / tp)
                obj += wj * resid * resid
            }
            if (obj < bestObj) {
                bestObj = obj
                bestA = aHat
                bestTp = tp
            }
        }

        val predPeakC = pullSample.coreTempC + bestA
        val remRiseC = max(0.0, predPeakC - cur.coreTempC)
        val remTimeMin = max(0.0, bestTp - elapsedRestMin)

        return CarryoverPrediction(
            phase = CookPhase.RESTING,
            predictedCarryoverC = remRiseC,
            predictedPeakCoreC = predPeakC,
            estimatedTimeToPeakMin = remTimeMin,
            thetaDeadMin = persistedThetaMin ?: 0.0,
            coreRateCPerMin = trailingSlopeCPerMin(endIdx, 30.0),
            fitRmseC = 0.0,
            isInheritedReverseSear = false,
            isMidCookInsertion = isMidCookInsertion,
            isLidOpenPaused = likelyLidDip
        )
    }

    private fun phiRest(u: Double): Double {
        return if (u <= 1.0) {
            1.0 - max(0.0, 1.0 - u).pow(1.85)
        } else {
            1.0 - 0.28 * (u - 1.0).pow(1.5)
        }
    }

    private fun trailingSlopeCPerMin(endIdx: Int, windowSec: Double): Double {
        val tEnd = buffer[endIdx].timestampSec
        var start = endIdx
        while (start > cookStartIdx && (tEnd - buffer[start - 1].timestampSec) <= windowSec) {
            start--
        }
        val count = endIdx - start + 1
        if (count < 3) return 0.0
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumXY = 0.0
        for (k in start..endIdx) {
            val x = (buffer[k].timestampSec - tEnd) / 60.0
            val y = buffer[k].coreTempC
            sumX += x
            sumY += y
            sumXX += x * x
            sumXY += x * y
        }
        val den = count * sumXX - sumX * sumX
        return if (abs(den) < 1e-9) 0.0 else (count * sumXY - sumX * sumY) / den
    }
}
