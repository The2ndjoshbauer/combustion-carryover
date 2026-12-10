package inc.combustion.example.prediction

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Utility for generating version-tagged CSV export filenames so every archived cook log
 * traces back to the exact prediction engine build.
 *
 * Example: ProbeData_10016A88_v2.4.0-fopdt_20261210095200.csv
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
 * Self-contained, library-free, strictly causal 3-Layer Carryover Prediction Engine
 * validated across 12 Combustion CPT cook logs (15 detected episodes) with zero protein labels.
 *
 * Units: All temperatures in Celsius (°C), timestamps in seconds (Double).
 * Dimensionless physics scaling constants (C_TPK, K_SHAPE) are unit-invariant.
 *
 * Layer 1: Causal Phase State Machine (IDLE -> COOKING -> RESTING -> PEAKED, plus rev-sear S2)
 * Layer 2: Wet-Bulb-Capped Integral-Linear FOPDT Dead-Time Estimator (< 0.5 ms on Android)
 * Layer 3: Live Post-Pull MAP Damped-Wave Peak Tracker (< 0.05 ms on Android)
 */
class FopdtCarryoverEngine(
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
        val isInheritedReverseSear: Boolean
    ) {
        fun suggestedPullTempC(targetPeakC: Double): Double =
            targetPeakC - predictedCarryoverC

        fun isInPullZone(targetPeakC: Double, toleranceC: Double = 0.25): Boolean =
            phase == CookPhase.COOKING && predictedPeakCoreC >= (targetPeakC - toleranceC)
    }

    companion object {
        // Empirical physics scaling constants (dimensionless, unit-invariant across °C and °F)
        const val C_TPK = 2.19           // t_peak (min) ≈ 2.19 * presetMult * theta_wb (min)
        const val K_SHAPE = 0.55         // DeltaT ≈ 0.55 * v_60 * t_peak

        // Physical temperature thresholds in Celsius (converted from validated °F constants)
        private const val WET_BULB_CAP_C = 107.22     // 225.0°F evaporative boundary cap
        private const val ROOM_REF_C = 23.89          // 75.0°F ambient cooling reference
        private const val COOK_START_AMB_C = 57.22    // 135.0°F minimum active cooking ambient
        private const val COOK_START_DELTA_C = 12.22  // 22.0°F ambient-above-core margin
        private const val REENTRY_AMB_C = 65.56       // 150.0°F reverse-sear S2 re-entry ambient
        private const val REENTRY_DELTA_C = 16.67     // 30.0°F re-entry ambient-above-core margin
        private const val REMOVAL_DROP_C = 5.56       // 10.0°F core drop in 15s = probe pulled from meat
        private const val REMOVAL_MAX_CORE_C = 51.67  // 125.0°F max core after removal drop

        // MAP rest-tracker hyperparameters (in °C)
        private const val SIGMA_OBS_C = 0.14          // ~0.25°F sensor & smoothing noise
        private const val SIGMA_LOG_TP = 0.45         // log-normal prior width on time-to-peak
        private const val SIGMA_A_STD_C = 1.94        // ~3.5°F prior std when FOPDT lock exists
        private const val SIGMA_A_WEAK_C = 5.56       // ~10.0°F prior std on uncalibrated short sear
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

    private var hotStreak: Int = 0
    private var dropStreak: Int = 0

    // Persisted cut thermal dead time (minutes) across Stage-1 -> Stage-2 reverse sears
    private var persistedThetaMin: Double? = null

    // FOPDT refit cadence cache (refit every 3 samples = 15s during cooking, always refit on pull)
    private var lastFitIdx: Int = -100
    private var cachedThetaMin: Double = 1.0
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
        hotStreak = 0
        dropStreak = 0
        persistedThetaMin = null
        lastFitIdx = -100
        cachedThetaMin = 1.0
        cachedRmseC = 99.0
    }

    fun sampleCount(): Int = buffer.size

    fun sampleAt(index: Int): TelemetrySample = buffer[index]

    /**
     * Feed a new 5-second BLE telemetry sample and receive the updated carryover prediction.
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
                isInheritedReverseSear = false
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
                isInheritedReverseSear = false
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
            hotStreak = 0
            dropStreak = 0
            lastFitIdx = -100
            return
        }

        when (phase) {
            CookPhase.IDLE -> {
                if (cur.ambientTempC >= COOK_START_AMB_C &&
                    (cur.ambientTempC - cur.coreTempC) >= COOK_START_DELTA_C
                ) {
                    hotStreak++
                } else {
                    hotStreak = 0
                }
                if (hotStreak >= 4) {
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
                    phase = CookPhase.COOKING
                    dropStreak = 0
                    lastFitIdx = -100
                }
            }

            CookPhase.COOKING -> {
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
                    // Exact pre-pull prior at pullIdx before switching to RESTING
                    val prior = evaluatePrePull(pullIdx, forceRefit = true)
                    lastPrePullPrior = prior
                    val cookMin = (buffer[pullIdx].timestampSec - buffer[cookStartIdx].timestampSec) / 60.0
                    restPriorTimeMin = max(1.0, prior.estimatedTimeToPeakMin)
                    restPriorDeltaC = max(0.25, prior.predictedCarryoverC)
                    restPriorSigmaC = if (cookMin < 5.0 && persistedThetaMin == null) SIGMA_A_WEAK_C else SIGMA_A_STD_C
                    phase = CookPhase.RESTING
                    hotStreak = 0
                    dropStreak = 0
                }
            }

            CookPhase.RESTING, CookPhase.PEAKED -> {
                val dTa30 = cur.ambientTempC - buffer[i - 6].ambientTempC
                if (cur.ambientTempC >= REENTRY_AMB_C &&
                    (cur.ambientTempC - cur.coreTempC) >= REENTRY_DELTA_C &&
                    dTa30 >= 6.67
                ) {
                    hotStreak++
                } else {
                    hotStreak = 0
                }
                if (hotStreak >= 3) {
                    val gapSec = buffer[i - 3].timestampSec - buffer[pullIdx].timestampSec
                    var minAmb = Double.POSITIVE_INFINITY
                    for (k in max(0, i - 48) until i) {
                        minAmb = min(minAmb, buffer[k].ambientTempC)
                    }
                    if (gapSec < 240.0 && minAmb > 57.22) {
                        phase = CookPhase.COOKING
                    } else {
                        cookStartIdx = max(0, i - 6)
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
    // LAYER 2: Wet-Bulb-Capped Integral-Linear FOPDT Estimator
    // -------------------------------------------------------------------------
    private fun evaluatePrePull(endIdx: Int, forceRefit: Boolean): CarryoverPrediction {
        val startIdx = cookStartIdx
        val cur = buffer[endIdx]
        val v60 = trailingSlopeCPerMin(endIdx, 60.0).coerceAtLeast(0.0)
        val cookMin = (cur.timestampSec - buffer[startIdx].timestampSec) / 60.0

        val shouldFit = forceRefit || (endIdx - lastFitIdx) >= 3 || (endIdx - startIdx) < 18
        if (shouldFit) {
            val (thetaFitMin, rmseC) = fitFastFopdt(startIdx, endIdx)
            cachedThetaMin = thetaFitMin
            cachedRmseC = rmseC
            lastFitIdx = endIdx
        }

        val inherited: Boolean
        val thetaUsedMin: Double
        if (cookMin < 5.0 && persistedThetaMin != null) {
            thetaUsedMin = persistedThetaMin!!
            inherited = true
        } else {
            thetaUsedMin = cachedThetaMin
            inherited = false
            if (cookMin >= 8.0 && cachedRmseC < 1.95) {
                persistedThetaMin = cachedThetaMin
            }
        }

        val estTpkMin = if (cookMin < 5.0 && !inherited) {
            3.5
        } else {
            max(1.0, C_TPK * restingPreset.timeToPeakMultiplier * thetaUsedMin)
        }
        val predCarryC = max(0.0, K_SHAPE * v60 * estTpkMin)

        return CarryoverPrediction(
            phase = CookPhase.COOKING,
            predictedCarryoverC = predCarryC,
            predictedPeakCoreC = cur.coreTempC + predCarryC,
            estimatedTimeToPeakMin = estTpkMin,
            thetaDeadMin = thetaUsedMin,
            coreRateCPerMin = v60,
            fitRmseC = cachedRmseC,
            isInheritedReverseSear = inherited
        )
    }

    private fun fitFastFopdt(startIdx: Int, endIdx: Int): Pair<Double, Double> {
        val n = endIdx - startIdx + 1
        if (n < 12) return Pair(1.0, 99.0)

        val t = DoubleArray(n) { buffer[startIdx + it].timestampSec }
        val tc = DoubleArray(n) { buffer[startIdx + it].coreTempC }
        val teff = DoubleArray(n) { min(buffer[startIdx + it].ambientTempC, WET_BULB_CAP_C) }

        val dt = DoubleArray(n - 1) { t[it + 1] - t[it] }
        val dtMed = (t[n - 1] - t[0]) / (n - 1).coerceAtLeast(1)
        val maxK = min((1200.0 / dtMed).toInt(), n / 2).coerceAtLeast(1)

        val tc0 = tc[0]
        val y = DoubleArray(n) { tc[it] - tc0 }
        val iTc = DoubleArray(n)
        for (j in 0 until n - 1) {
            iTc[j + 1] = iTc[j] + 0.5 * (tc[j] + tc[j + 1]) * dt[j]
        }

        val tDel = DoubleArray(n)
        val pred = DoubleArray(n)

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
        var k = 1
        while (k <= maxK) {
            val mse = evalLag(k)
            if (mse < bestMse) {
                bestMse = mse
                bestK = k
            }
            k += 3
        }
        val fineStart = max(1, bestK - 3)
        val fineEnd = min(maxK, bestK + 3)
        for (kf in fineStart..fineEnd) {
            val mse = evalLag(kf)
            if (mse < bestMse) {
                bestMse = mse
                bestK = kf
            }
        }
        return Pair((bestK * dtMed) / 60.0, sqrt(bestMse))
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

        // Peak confirmed once >= 45s elapsed and core dropped >= 0.22°C (~0.4°F) below max
        if (dtMin[m - 1] >= 0.75 && (obsMax - yObs[m - 1]) >= 0.22) {
            phase = CookPhase.PEAKED
            return CarryoverPrediction(
                phase = CookPhase.PEAKED,
                predictedCarryoverC = 0.0,
                predictedPeakCoreC = pullSample.coreTempC + obsMax,
                estimatedTimeToPeakMin = 0.0,
                thetaDeadMin = persistedThetaMin ?: 0.0,
                coreRateCPerMin = trailingSlopeCPerMin(endIdx, 30.0),
                fitRmseC = 0.0,
                isInheritedReverseSear = false
            )
        }

        val tpMin = max(0.8, dtMin[m - 1] * 0.85)
        val tpMax = 30.0
        val gridCount = 40
        val logRatio = ln(tpMax / tpMin)

        val invSigObs2 = 1.0 / (SIGMA_OBS_C * SIGMA_OBS_C)
        val lamA = 1.0 / (restPriorSigmaC * restPriorSigmaC)
        val invSigLogTp2 = 1.0 / (SIGMA_LOG_TP * SIGMA_LOG_TP)
        val logTp0 = ln(max(restPriorTimeMin, 0.8))

        var bestObj = 1e18
        var bestA = max(obsMax, restPriorDeltaC)
        var bestTp = max(restPriorTimeMin, dtMin[m - 1])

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
        val remTimeMin = max(0.0, bestTp - dtMin[m - 1])

        return CarryoverPrediction(
            phase = CookPhase.RESTING,
            predictedCarryoverC = remRiseC,
            predictedPeakCoreC = predPeakC,
            estimatedTimeToPeakMin = remTimeMin,
            thetaDeadMin = persistedThetaMin ?: 0.0,
            coreRateCPerMin = trailingSlopeCPerMin(endIdx, 30.0),
            fitRmseC = 0.0,
            isInheritedReverseSear = false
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
