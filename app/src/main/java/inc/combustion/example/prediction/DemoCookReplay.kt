package inc.combustion.example.prediction

import android.content.res.AssetManager
import inc.combustion.example.MeatType
import inc.combustion.example.RestingEnvironment
import java.io.BufferedReader
import java.io.InputStreamReader

data class DemoCookScenario(
    val serialNumber: String,
    val title: String,
    val subtitle: String,
    val assetFileName: String,
    val defaultMeatType: MeatType,
    val defaultRestingEnv: RestingEnvironment,
    val defaultTargetC: Double,
    val prePullJumpSec: Double
)

data class DemoCsvRow(
    val timestampSec: Double,
    val temperaturesC: DoubleArray,
    val coreTempC: Double,
    val surfaceTempC: Double,
    val ambientTempC: Double,
    val coreSensorName: String,
    val surfaceSensorName: String,
    val ambientSensorName: String,
    val coreIndex: Int,
    val surfaceIndex: Int,
    val predictionState: String,
    val setPointC: Double?
)

object DemoCookCatalog {
    const val DEMO_PREFIX = "DEMO_"

    val scenarios: List<DemoCookScenario> = listOf(
        DemoCookScenario(
            serialNumber = "DEMO_WHOLE_CHICKEN",
            title = "Whole Roast Chicken (425°F)",
            subtitle = "Ceramic dish + cabbage bed • Plate rest • Peak 152.1°F (+4.6°F)",
            assetFileName = "whole_roast_chicken_425f.csv",
            defaultMeatType = MeatType.POULTRY,
            defaultRestingEnv = RestingEnvironment.CERAMIC_PLATE,
            defaultTargetC = 70.56, // 159°F
            prePullJumpSec = 4230.0 // 70.5 min (-2m before pull)
        ),
        DemoCookScenario(
            serialNumber = "DEMO_RIB_ROAST",
            title = "9 lb Rib Roast (225°→500°F)",
            subtitle = "Mid-cook insert • Wire Rack • 43m rest + sear • Peak 136°F",
            assetFileName = "rib_roast_9lb_225f_500f.csv",
            defaultMeatType = MeatType.BEEF,
            defaultRestingEnv = RestingEnvironment.WIRE_RACK,
            defaultTargetC = 57.78,  // 136°F
            prePullJumpSec = 10860.0 // 181.0 min (-2m before Stage-1 pull)
        ),
        DemoCookScenario(
            serialNumber = "DEMO_PICANHA",
            title = "Picanha Roast (275°F Oven)",
            subtitle = "Long roast • Wire Rack • Peak 131°F (+10.7°F carryover)",
            assetFileName = "picanha_275f_wire_rack.csv",
            defaultMeatType = MeatType.BEEF,
            defaultRestingEnv = RestingEnvironment.WIRE_RACK,
            defaultTargetC = 54.44, // 130°F
            prePullJumpSec = 3850.0 // 64.2 min (-2m before pull)
        ),
        DemoCookScenario(
            serialNumber = "DEMO_PORK_LOIN",
            title = "Pork Loin (Air Fryer 300→350°F)",
            subtitle = "High-convection roast • Plate • Peak 141.7°F (+20.6°F carryover)",
            assetFileName = "pork_loin_airfryer_plate.csv",
            defaultMeatType = MeatType.PORK,
            defaultRestingEnv = RestingEnvironment.CERAMIC_PLATE,
            defaultTargetC = 60.0,  // 140°F
            prePullJumpSec = 2100.0 // 35.0 min (-2m before pull)
        ),
        DemoCookScenario(
            serialNumber = "DEMO_REV_SEAR",
            title = "Reverse-Sear Cut (2-Stage)",
            subtitle = "Low cook + counter rest + hot sear • Stage-1 θ persisted",
            assetFileName = "2025-09-15_10010994_revsear.csv",
            defaultMeatType = MeatType.BEEF,
            defaultRestingEnv = RestingEnvironment.CERAMIC_PLATE,
            defaultTargetC = 61.11, // 142°F
            prePullJumpSec = 2920.0 // 48.7 min (-2m before Stage-2 pull)
        ),
        DemoCookScenario(
            serialNumber = "DEMO_TWO_PHASE",
            title = "Two-Phase Roast (Low→High)",
            subtitle = "185°F→350°F ramp • 12m rest • Peak 167.4°F",
            assetFileName = "2026-01-08_10016A88_twophase.csv",
            defaultMeatType = MeatType.POULTRY,
            defaultRestingEnv = RestingEnvironment.CERAMIC_PLATE,
            defaultTargetC = 73.89, // 165°F
            prePullJumpSec = 5830.0 // 97.2 min (-2m before pull)
        )
    )

    fun isDemoSerial(serialNumber: String?): Boolean =
        serialNumber?.startsWith(DEMO_PREFIX) == true

    fun findBySerial(serialNumber: String?): DemoCookScenario? =
        scenarios.firstOrNull { it.serialNumber == serialNumber }
}

object DemoCsvParser {
    private fun sensorNameToIndex(name: String, fallback: Int): Int {
        val cleaned = name.trim().uppercase()
        if (cleaned.startsWith("T") && cleaned.length == 2) {
            val digit = cleaned[1] - '1'
            if (digit in 0..7) return digit
        }
        return fallback
    }

    fun loadFromAssets(assetManager: AssetManager, assetFileName: String): List<DemoCsvRow> {
        val rows = ArrayList<DemoCsvRow>(2048)
        assetManager.open("demo_cooks/$assetFileName").use { stream ->
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                var colMap: Map<String, Int>? = null
                var line = reader.readLine()
                while (line != null) {
                    val trimmed = line.trim()
                    if (colMap == null) {
                        if (trimmed.startsWith("Timestamp,")) {
                            colMap = trimmed.split(",").withIndex().associate { it.value.trim() to it.index }
                        }
                    } else if (trimmed.isNotEmpty() && trimmed[0].isDigit()) {
                        val parts = trimmed.split(",")
                        val tsIdx = colMap["Timestamp"] ?: 0
                        val coreIdxCol = colMap["VirtualCoreTemperature"] ?: 11
                        val surfIdxCol = colMap["VirtualSurfaceTemperature"] ?: 12
                        val ambIdxCol = colMap["VirtualAmbientTemperature"] ?: 13
                        if (parts.size > ambIdxCol) {
                            val temps = DoubleArray(8) { sIdx ->
                                val cIdx = colMap["T${sIdx + 1}"] ?: (3 + sIdx)
                                parts.getOrNull(cIdx)?.toDoubleOrNull() ?: 0.0
                            }
                            val coreName = parts.getOrNull(colMap["VirtualCoreSensor"] ?: 16)?.trim()?.ifEmpty { "T1" } ?: "T1"
                            val surfName = parts.getOrNull(colMap["VirtualSurfaceSensor"] ?: 17)?.trim()?.ifEmpty { "T6" } ?: "T6"
                            val ambName = parts.getOrNull(colMap["VirtualAmbientSensor"] ?: 18)?.trim()?.ifEmpty { "T8" } ?: "T8"
                            val predState = parts.getOrNull(colMap["PredictionState"] ?: 19)?.trim() ?: ""
                            val setPt = parts.getOrNull(colMap["PredictionSetPoint"] ?: 15)?.toDoubleOrNull()?.takeIf { it > 10.0 }

                            rows.add(
                                DemoCsvRow(
                                    timestampSec = parts[tsIdx].toDoubleOrNull() ?: 0.0,
                                    temperaturesC = temps,
                                    coreTempC = parts[coreIdxCol].toDoubleOrNull() ?: temps[0],
                                    surfaceTempC = parts[surfIdxCol].toDoubleOrNull() ?: temps[5],
                                    ambientTempC = parts[ambIdxCol].toDoubleOrNull() ?: temps[7],
                                    coreSensorName = coreName,
                                    surfaceSensorName = surfName,
                                    ambientSensorName = ambName,
                                    coreIndex = sensorNameToIndex(coreName, 0),
                                    surfaceIndex = sensorNameToIndex(surfName, 5),
                                    predictionState = predState,
                                    setPointC = setPt
                                )
                            )
                        }
                    }
                    line = reader.readLine()
                }
            }
        }
        return rows
    }
}
