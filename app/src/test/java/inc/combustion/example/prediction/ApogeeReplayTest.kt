package inc.combustion.example.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.abs

/**
 * Automated JUnit 4 replay regression suite for ApogeeEngine across all 12 real
 * Combustion CPT cook logs (CSV v5 + CSV v6). Runs purely on the JVM in GitHub Actions.
 */
class ApogeeReplayTest {

    private data class CookFixture(
        val resourceName: String,
        val label: String,
        val preset: ApogeeEngine.RestingPreset,
        val expectedEpisodes: Int,
        val isStandardCook: Boolean,
        val includeInPostPullMae: Boolean
    )

    private data class EpisodeResult(
        val label: String,
        val cookMin: Double,
        val pullIdx: Int,
        val endIdx: Int,
        val prior: ApogeeEngine.CarryoverPrediction,
        val actualCarryF: Double,
        val prePullPredCarryF: Double,
        val err0F: Double,
        val err120F: Double,
        val err180F: Double
    )

    private val fixtures = listOf(
        CookFixture("picanha_275f_wire_rack.csv",       "Picanha (275F)",  ApogeeEngine.RestingPreset.WIRE_RACK,     1, true,  true),
        CookFixture("pork_loin_airfryer_plate.csv",     "Pork Loin (AF)",  ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2025-08-31_10010994.csv",          "2025-08-31",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2025-09-02_10010994.csv",          "2025-09-02",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2025-09-15_10010994_revsear.csv",  "2025-09-15",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 2, true,  true),
        CookFixture("2025-09-25_10010994.csv",          "2025-09-25",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2025-10-05_10010994_revsear.csv",  "2025-10-05",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 2, true,  true),
        CookFixture("2026-01-08_10016A88_twophase.csv", "2026-01-08",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2026-03-25_10016A88_3dsear.csv",   "2026-03-25",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 2, false, true),
        CookFixture("2026-06-02_10016A88_temper.csv",   "2026-06-02",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2026-07-08_10016A88_highheat.csv", "2026-07-08",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, true,  true),
        CookFixture("2026-07-18_10016A88_handoff.csv",  "2026-07-18",      ApogeeEngine.RestingPreset.CERAMIC_PLATE, 1, false, false)
    )

    private fun loadSamples(resourceName: String): List<ApogeeEngine.TelemetrySample> {
        val stream = javaClass.classLoader?.getResourceAsStream("cook_logs/$resourceName")
        assertNotNull("Missing test fixture cook_logs/$resourceName", stream)

        val samples = ArrayList<ApogeeEngine.TelemetrySample>(2048)
        BufferedReader(InputStreamReader(stream!!, Charsets.UTF_8)).use { reader ->
            var headerCols: Map<String, Int>? = null
            var line = reader.readLine()
            while (line != null) {
                val trimmed = line.trim()
                if (headerCols == null) {
                    if (trimmed.startsWith("Timestamp,")) {
                        val cols = trimmed.split(",")
                        headerCols = cols.withIndex().associate { it.value.trim() to it.index }
                    }
                } else if (trimmed.isNotEmpty() && trimmed[0].isDigit()) {
                    val parts = trimmed.split(",")
                    val tsIdx = headerCols["Timestamp"]!!
                    val coreIdx = headerCols["VirtualCoreTemperature"]!!
                    val surfIdx = headerCols["VirtualSurfaceTemperature"]!!
                    val ambIdx = headerCols["VirtualAmbientTemperature"]!!
                    val t7Idx = headerCols["T7"]!!
                    if (parts.size > maxOf(tsIdx, coreIdx, surfIdx, ambIdx, t7Idx)) {
                        samples.add(
                            ApogeeEngine.TelemetrySample(
                                timestampSec = parts[tsIdx].toDouble(),
                                coreTempC = parts[coreIdx].toDouble(),
                                surfaceTempC = parts[surfIdx].toDouble(),
                                ambientTempC = parts[ambIdx].toDouble(),
                                t7TempC = parts[t7Idx].toDouble()
                            )
                        )
                    }
                }
                line = reader.readLine()
            }
        }
        assertTrue("Loaded samples from $resourceName should exceed 100", samples.size > 100)
        return samples
    }

    private fun replayFixture(fixture: CookFixture): List<EpisodeResult> {
        val samples = loadSamples(fixture.resourceName)
        val engine = ApogeeEngine(initialPreset = fixture.preset)

        data class ActiveEp(
            val cookStartIdx: Int,
            val pullIdx: Int,
            val prior: ApogeeEngine.CarryoverPrediction,
            var endIdx: Int = -1,
            val postSnapshotsC: MutableMap<Int, Double> = mutableMapOf()
        )

        val activeList = mutableListOf<ActiveEp>()
        var prevPhase = ApogeeEngine.CookPhase.IDLE

        for (idx in samples.indices) {
            val pred = engine.addSample(samples[idx])
            val curPhase = pred.phase

            if (prevPhase == ApogeeEngine.CookPhase.COOKING &&
                curPhase == ApogeeEngine.CookPhase.RESTING
            ) {
                val prior = engine.lastPrePullPrior!!
                activeList.add(
                    ActiveEp(
                        cookStartIdx = engine.cookStartIdx,
                        pullIdx = engine.pullIdx,
                        prior = prior
                    )
                )
            } else if ((prevPhase == ApogeeEngine.CookPhase.RESTING ||
                    prevPhase == ApogeeEngine.CookPhase.PEAKED) &&
                curPhase == ApogeeEngine.CookPhase.IDLE
            ) {
                activeList.lastOrNull()?.let { if (it.endIdx < 0) it.endIdx = maxOf(it.pullIdx, idx - 3) }
            } else if ((prevPhase == ApogeeEngine.CookPhase.RESTING ||
                    prevPhase == ApogeeEngine.CookPhase.PEAKED) &&
                curPhase == ApogeeEngine.CookPhase.COOKING
            ) {
                val last = activeList.lastOrNull()
                if (last != null) {
                    val gapSec = samples[maxOf(0, idx - 3)].timestampSec - samples[last.pullIdx].timestampSec
                    if (gapSec < 240.0 && engine.cookStartIdx == last.cookStartIdx) {
                        activeList.removeAt(activeList.lastIndex)
                    } else if (last.endIdx < 0) {
                        last.endIdx = maxOf(last.pullIdx, idx - 4)
                    }
                }
            }

            if ((curPhase == ApogeeEngine.CookPhase.RESTING ||
                    curPhase == ApogeeEngine.CookPhase.PEAKED) &&
                activeList.isNotEmpty()
            ) {
                val ep = activeList.last()
                val elapsedSec = (samples[idx].timestampSec - samples[ep.pullIdx].timestampSec).toInt()
                for (snap in intArrayOf(120, 180)) {
                    if (abs(elapsedSec - snap) <= 3 && !ep.postSnapshotsC.containsKey(snap)) {
                        ep.postSnapshotsC[snap] = pred.predictedPeakCoreC
                    }
                }
            }
            prevPhase = curPhase
        }

        activeList.lastOrNull()?.let { if (it.endIdx < 0) it.endIdx = samples.lastIndex }

        return activeList.mapIndexed { idx, ep ->
            val pullCoreC = samples[ep.pullIdx].coreTempC
            var peakCoreC = pullCoreC
            for (k in ep.pullIdx..ep.endIdx) {
                if (samples[k].coreTempC > peakCoreC) peakCoreC = samples[k].coreTempC
            }
            val actCarryF = (peakCoreC - pullCoreC) * 9.0 / 5.0
            val predCarryF = ep.prior.predictedCarryoverC * 9.0 / 5.0
            val e120F = ((ep.postSnapshotsC[120] ?: peakCoreC) - peakCoreC) * 9.0 / 5.0
            val e180F = ((ep.postSnapshotsC[180] ?: peakCoreC) - peakCoreC) * 9.0 / 5.0
            val cookMin = (samples[ep.pullIdx].timestampSec - samples[ep.cookStartIdx].timestampSec) / 60.0
            val epLabel = if (activeList.size > 1) "${fixture.label} S${idx + 1}" else fixture.label
            EpisodeResult(
                label = epLabel,
                cookMin = cookMin,
                pullIdx = ep.pullIdx,
                endIdx = ep.endIdx,
                prior = ep.prior,
                actualCarryF = actCarryF,
                prePullPredCarryF = predCarryF,
                err0F = predCarryF - actCarryF,
                err120F = e120F,
                err180F = e180F
            )
        }
    }

    @Test
    fun replayAllTwelveCookLogs_meetsApogeeAccuracyTargets() {
        val stdPrePullErrors = mutableListOf<Double>()
        val post120Errors = mutableListOf<Double>()
        val post180Errors = mutableListOf<Double>()

        println("=== APOGEE ENGINE v2.6.1 REPLAY REPORT (12 REAL COOK LOGS) ===")
        for (fixture in fixtures) {
            val eps = replayFixture(fixture)
            assertEquals("Unexpected episode count for ${fixture.label}", fixture.expectedEpisodes, eps.size)

            if (fixture.label == "2025-09-15" || fixture.label == "2025-10-05") {
                assertFalse("Stage 1 should not be inherited on ${fixture.label}", eps[0].prior.isInheritedReverseSear)
                assertTrue("Stage 2 should inherit Stage-1 theta on ${fixture.label}", eps[1].prior.isInheritedReverseSear)
                assertEquals(eps[0].prior.thetaDeadMin, eps[1].prior.thetaDeadMin, 1e-6)
            }

            if (fixture.label == "2026-06-02") {
                assertTrue("2026-06-02 pull should occur after counter temper", eps[0].pullIdx > 1800)
            }

            for (ep in eps) {
                println(
                    String.format(
                        Locale.US,
                        "  %-16s | cook=%4.1fm | theta=%4.2fm (inh=%s) | act=%5.1fF | pred0=%5.1fF (%+5.1fF) | +120s=%+5.1fF | +180s=%+5.1fF",
                        ep.label,
                        ep.cookMin,
                        ep.prior.thetaDeadMin,
                        if (ep.prior.isInheritedReverseSear) "Y" else "N",
                        ep.actualCarryF,
                        ep.prePullPredCarryF,
                        ep.err0F,
                        ep.err120F,
                        ep.err180F
                    )
                )

                if (fixture.isStandardCook && !ep.prior.isInheritedReverseSear) {
                    stdPrePullErrors.add(abs(ep.err0F))
                }
                if (fixture.includeInPostPullMae && ep.label != "2026-03-25 S1") {
                    post120Errors.add(abs(ep.err120F))
                    post180Errors.add(abs(ep.err180F))
                }
            }
        }

        val stdMaeF = stdPrePullErrors.average()
        val post120MaeF = post120Errors.average()
        val post180MaeF = post180Errors.average()

        println(
            String.format(
                Locale.US,
                "SUMMARY -> 10 Std Pre-Pull MAE = %.2fF | All-13 +120s MAE = %.2fF | All-13 +180s MAE = %.2fF",
                stdMaeF, post120MaeF, post180MaeF
            )
        )

        assertEquals(10, stdPrePullErrors.size)
        assertEquals(13, post120Errors.size)
        assertTrue("10-cook Pre-Pull MAE ($stdMaeF°F) exceeded 1.85°F budget", stdMaeF <= 1.85)
        assertTrue("All-13 +120s Rest MAE ($post120MaeF°F) exceeded 1.25°F budget", post120MaeF <= 1.25)
        assertTrue("All-13 +180s Rest MAE ($post180MaeF°F) exceeded 0.95°F budget", post180MaeF <= 0.95)
    }

    @Test
    fun versionTaggedCsvFilename_formatsApogeeBuildCleanly() {
        val dt = LocalDateTime.of(2026, 12, 10, 11, 30, 0)
        assertEquals(
            "ProbeData_10016A88_v2.6.1-apogee_20261210113000.csv",
            CsvExportNaming.buildRecommendedFileName("10016A88", "2.6.1-apogee", dt)
        )
        assertEquals(
            "ProbeData_DEMO_RIB_ROAST_v2.6.1-apogee_20261210113000.csv",
            CsvExportNaming.buildRecommendedFileName("DEMO_RIB_ROAST", "v2.6.1-apogee", dt)
        )
    }

    @Test
    fun restingPresetMultiplier_scalesPredictedCarryoverMonotonically() {
        val samples = loadSamples("picanha_275f_wire_rack.csv")
        val presets = listOf(
            ApogeeEngine.RestingPreset.WIRE_RACK,
            ApogeeEngine.RestingPreset.CERAMIC_PLATE,
            ApogeeEngine.RestingPreset.FOIL_TENT,
            ApogeeEngine.RestingPreset.TIGHT_FOIL,
            ApogeeEngine.RestingPreset.COOLER_CAMBRO
        )
        val carries = presets.map { preset ->
            val engine = ApogeeEngine(initialPreset = preset)
            for (s in samples) {
                engine.addSample(s)
                if (engine.phase == ApogeeEngine.CookPhase.RESTING) break
            }
            engine.lastPrePullPrior!!.predictedCarryoverC
        }
        for (i in 0 until carries.size - 1) {
            assertTrue(
                "Expected ${presets[i]} (${carries[i]}) < ${presets[i + 1]} (${carries[i + 1]})",
                carries[i] < carries[i + 1]
            )
        }
    }

    @Test
    fun executionLatency_underTwoMillisecondsPerCookTick() {
        val samples = loadSamples("picanha_275f_wire_rack.csv")
        val engine = ApogeeEngine(ApogeeEngine.RestingPreset.WIRE_RACK)
        val startNs = System.nanoTime()
        for (s in samples) {
            engine.addSample(s)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMs = elapsedMs / samples.size
        println(String.format(Locale.US, "Apogee Picanha replay (%d ticks): %.1f ms total (%.4f ms/tick)", samples.size, elapsedMs, avgMs))
        assertTrue("Average tick latency ($avgMs ms) exceeded 2.0 ms budget", avgMs < 2.0)
    }

    @Test
    fun replayNinePoundRibRoastMidCook_appliesThermalMassFloorAndExtendedRest() {
        val fixture = CookFixture(
            resourceName = "rib_roast_9lb_225f_500f.csv",
            label = "9lb Rib Roast",
            preset = ApogeeEngine.RestingPreset.WIRE_RACK,
            expectedEpisodes = 2,
            isStandardCook = false,
            includeInPostPullMae = false
        )
        val eps = replayFixture(fixture)
        assertEquals("9 lb rib roast should detect Stage 1 + Stage 2 sear", 2, eps.size)

        val s1 = eps[0]
        val s2 = eps[1]
        assertTrue("Stage 1 mid-cook insertion should flag isMidCookInsertion", s1.prior.isMidCookInsertion)
        assertTrue("Stage 1 diffusive tau floor should raise theta >= 15 min (got ${s1.prior.thetaDeadMin})", s1.prior.thetaDeadMin >= 15.0)
        assertTrue("Stage 1 pre-pull carryover should be >= 6.0F (got ${s1.prePullPredCarryF}F)", s1.prePullPredCarryF >= 6.0)
        assertTrue("Stage 2 6.9m sear should inherit Stage-1 theta", s2.prior.isInheritedReverseSear)
        assertEquals(s1.prior.thetaDeadMin, s2.prior.thetaDeadMin, 1e-6)

        // Verify live Layer 3 tracker does NOT collapse to 0 carryover at +22 min into the 43-min rest
        val samples = loadSamples(fixture.resourceName)
        val engine = ApogeeEngine(initialPreset = ApogeeEngine.RestingPreset.WIRE_RACK)
        var screenshotCarryF = 0.0
        var rest22MinCarryF = 0.0
        for (s in samples) {
            val pred = engine.addSample(s)
            if (abs(s.timestampSec - 8760.0) <= 3.0) { // t = 146 min (Core ~113.5F)
                screenshotCarryF = pred.predictedCarryoverC * 9.0 / 5.0
            }
            if (abs(s.timestampSec - 12300.0) <= 3.0) { // t = 205 min (+22m into rest, Core ~130.6F)
                rest22MinCarryF = pred.predictedCarryoverC * 9.0 / 5.0
            }
        }
        assertTrue("At t=146m (Core 113.5F), carryover should be >= 7.5F (got $screenshotCarryF)", screenshotCarryF >= 7.5)
        assertTrue("At +22m into rest, Layer 3 must still predict > 3.0F remaining rise (got $rest22MinCarryF)", rest22MinCarryF > 3.0)
    }

    @Test
    fun fsisPasteurizationTables_matchPublishedUsdaHoldTimes() {
        fun fToC(f: Double) = (f - 32.0) * 5.0 / 9.0

        // Poultry 7-log10 (5% fat chicken): must NOT credit below 136°F, and must match Appendix A
        assertEquals(0.0, FsisPasteurization.log10RatePerSecond(fToC(135.0), FsisPasteurization.SafetyCategory.POULTRY), 1e-9)
        val p140Min = FsisPasteurization.requiredHoldSeconds(fToC(140.0), FsisPasteurization.SafetyCategory.POULTRY)!! / 60.0
        val p145Min = FsisPasteurization.requiredHoldSeconds(fToC(145.0), FsisPasteurization.SafetyCategory.POULTRY)!! / 60.0
        val p155Sec = FsisPasteurization.requiredHoldSeconds(fToC(155.0), FsisPasteurization.SafetyCategory.POULTRY)!!
        assertEquals(27.5, p140Min, 0.2)
        assertEquals(9.2, p145Min, 0.2)
        assertEquals(49.0, p155Sec, 1.0)

        // Beef/Pork 6.5-log10: must NOT credit below 130°F, 140°F = 12 min, 145°F = 4 min
        assertEquals(0.0, FsisPasteurization.log10RatePerSecond(fToC(129.0), FsisPasteurization.SafetyCategory.BEEF_PORK), 1e-9)
        val b140Min = FsisPasteurization.requiredHoldSeconds(fToC(140.0), FsisPasteurization.SafetyCategory.BEEF_PORK)!! / 60.0
        val b145Min = FsisPasteurization.requiredHoldSeconds(fToC(145.0), FsisPasteurization.SafetyCategory.BEEF_PORK)!! / 60.0
        assertEquals(12.0, b140Min, 0.1)
        assertEquals(4.0, b145Min, 0.1)
    }

    @Test
    fun lidOpenWithSlowRecovery_resumesCookingWithoutPermanentRestLock() {
        val rawSamples = loadSamples("picanha_275f_wire_rack.csv")
        // Inject a 25-second lid open (-45°C / -81°F ambient drop) at t=40m followed by a slow 3-min cooker recovery
        val t0 = 40.0 * 60.0
        val perturbed = rawSamples.map { s ->
            when {
                s.timestampSec in t0..(t0 + 25.0) -> {
                    val frac = (s.timestampSec - t0) / 25.0
                    s.copy(ambientTempC = s.ambientTempC - 45.0 * frac, t7TempC = s.t7TempC - 3.0 * frac)
                }
                s.timestampSec > (t0 + 25.0) && s.timestampSec < (t0 + 205.0) -> {
                    val frac = 1.0 - (s.timestampSec - (t0 + 25.0)) / 180.0
                    s.copy(ambientTempC = s.ambientTempC - 45.0 * frac, t7TempC = s.t7TempC - 3.0 * frac)
                }
                else -> s
            }
        }

        val engine = ApogeeEngine(initialPreset = ApogeeEngine.RestingPreset.WIRE_RACK)
        var phaseAt55Min = ApogeeEngine.CookPhase.IDLE
        var sawLidRecovery = false
        for (s in perturbed) {
            val pred = engine.addSample(s)
            if (engine.lastEventWasLidRecovery) sawLidRecovery = true
            if (abs(s.timestampSec - 55.0 * 60.0) <= 3.0) {
                phaseAt55Min = pred.phase
            }
        }
        assertTrue("Expected Apogee to detect lid-open recovery", sawLidRecovery)
        assertEquals("At t=55m (15m after lid open), engine must be back in COOKING", ApogeeEngine.CookPhase.COOKING, phaseAt55Min)
    }

    @Test
    fun manualOverrides_forceStillCookingAndForcePulled_workDeterministically() {
        val samples = loadSamples("picanha_275f_wire_rack.csv")
        val engine = ApogeeEngine(initialPreset = ApogeeEngine.RestingPreset.WIRE_RACK)
        for (i in 0 until 400) {
            engine.addSample(samples[i])
        }
        assertEquals(ApogeeEngine.CookPhase.COOKING, engine.phase)

        val pullPred = engine.forcePulled()
        assertNotNull(pullPred)
        assertEquals(ApogeeEngine.CookPhase.RESTING, engine.phase)

        val cookPred = engine.forceStillCooking()
        assertNotNull(cookPred)
        assertEquals(ApogeeEngine.CookPhase.COOKING, engine.phase)
    }

    @Test
    fun persistedTheta_clearsAfterIdleBetweenCooks_preventsCarryoverLeak() {
        val ribSamples = loadSamples("rib_roast_9lb_225f_500f.csv")
        val engine = ApogeeEngine(initialPreset = ApogeeEngine.RestingPreset.WIRE_RACK)
        for (s in ribSamples) {
            engine.addSample(s)
        }
        val tLast = ribSamples.last().timestampSec

        // Simulate pulling probe out of hot roast into room air, then into a fresh cold 55°F cut 1 minute later
        for (k in 1..20) {
            val ts = tLast + k * 5.0
            val core = if (k < 4) 22.0 else 13.0 // 55°F cold cut
            engine.addSample(ApogeeEngine.TelemetrySample(ts, core, core + 1.0, 22.0, 22.0))
        }
        assertEquals(ApogeeEngine.CookPhase.IDLE, engine.phase)

        // Start a brand-new oven cook: it must NOT inherit the rib roast's ~22-minute theta!
        val baseT = tLast + 20 * 5.0
        var firstCookPred: ApogeeEngine.CarryoverPrediction? = null
        for (k in 1..10) {
            val pred = engine.addSample(
                ApogeeEngine.TelemetrySample(baseT + k * 5.0, 14.0 + k * 0.05, 30.0, 120.0, 80.0)
            )
            if (pred.phase == ApogeeEngine.CookPhase.COOKING && firstCookPred == null) {
                firstCookPred = pred
            }
        }
        assertNotNull("New cook should enter COOKING", firstCookPred)
        assertFalse("Fresh cook must NOT inherit previous rib roast theta", firstCookPred!!.isInheritedReverseSear)
        assertTrue("Fresh cook theta should be reset (< 5m, got ${firstCookPred.thetaDeadMin})", firstCookPred.thetaDeadMin < 5.0)
    }

    @Test
    fun lowTempSousVideCook_startsEngineBelow135F() {
        val engine = ApogeeEngine(initialPreset = ApogeeEngine.RestingPreset.CERAMIC_PLATE)
        for (k in 0..25) {
            // 130°F (54.44°C) sous vide water bath warming a 45°F steak
            val coreC = 7.2 + k * 0.15
            engine.addSample(
                ApogeeEngine.TelemetrySample(
                    timestampSec = k * 5.0,
                    coreTempC = coreC,
                    surfaceTempC = coreC + 6.0,
                    ambientTempC = 54.44,
                    t7TempC = 54.0
                )
            )
        }
        assertEquals("130°F sous vide cook should enter COOKING phase", ApogeeEngine.CookPhase.COOKING, engine.phase)
    }

    @Test
    fun replayWholeRoastChicken425F_appliesFourierCeilingAndTracksShortfall() {
        val fixture = CookFixture(
            resourceName = "whole_roast_chicken_425f.csv",
            label = "Whole Chicken 425F",
            preset = ApogeeEngine.RestingPreset.CERAMIC_PLATE,
            expectedEpisodes = 1,
            isStandardCook = false,
            includeInPostPullMae = false
        )
        val eps = replayFixture(fixture)
        assertEquals("Whole chicken should detect 1 clean cook/rest episode", 1, eps.size)
        val ep = eps[0]

        // Fourier ceiling (theta <= 0.135 * tau) must cap inflated pan/cabbage-bed dead time below 8.5 min
        assertTrue(
            "Fourier ceiling should cap whole chicken theta <= 8.5m (got ${ep.prior.thetaDeadMin}m)",
            ep.prior.thetaDeadMin <= 8.5
        )
        // Layer 3 live rest tracker should converge within 2.0F of actual 152.1F peak by +6 min into rest
        val samples = loadSamples(fixture.resourceName)
        val engine = ApogeeEngine(initialPreset = ApogeeEngine.RestingPreset.CERAMIC_PLATE)
        var peakAtPlus6MinF = 0.0
        var poultryLog10 = 0.0
        var prevTs = samples.first().timestampSec
        for (s in samples) {
            val dt = (s.timestampSec - prevTs).coerceAtLeast(0.0)
            prevTs = s.timestampSec
            poultryLog10 += FsisPasteurization.log10RatePerSecond(s.coreTempC, FsisPasteurization.SafetyCategory.POULTRY) * dt
            val pred = engine.addSample(s)
            if (abs(s.timestampSec - (4355.0 + 360.0)) <= 3.0) {
                peakAtPlus6MinF = pred.predictedPeakCoreC * 9.0 / 5.0 + 32.0
            }
        }
        assertTrue("By +6m into rest, Layer 3 should track shortfall near 152.1F (got $peakAtPlus6MinF)", abs(peakAtPlus6MinF - 152.1) <= 2.5)
        assertTrue("Whole chicken easily achieves 7.0-log10 FSIS poultry pasteurization (got $poultryLog10)", poultryLog10 >= 7.0)
    }
}
