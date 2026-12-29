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

        println("=== APOGEE ENGINE v2.5.1 REPLAY REPORT (12 REAL COOK LOGS) ===")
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
            "ProbeData_10016A88_v2.5.1-apogee_20261210113000.csv",
            CsvExportNaming.buildRecommendedFileName("10016A88", "2.5.1-apogee", dt)
        )
        assertEquals(
            "ProbeData_DEMO_RIB_ROAST_v2.5.1-apogee_20261210113000.csv",
            CsvExportNaming.buildRecommendedFileName("DEMO_RIB_ROAST", "v2.5.1-apogee", dt)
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
}
