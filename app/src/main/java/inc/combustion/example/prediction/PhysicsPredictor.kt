package inc.combustion.example.prediction

import android.util.Log
import inc.combustion.example.CarryoverPredictor
import inc.combustion.example.MeatType
import inc.combustion.example.RestingEnvironment
import inc.combustion.framework.ble.device.MeatMaterials
import inc.combustion.framework.ble.device.ThermalSimulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

class PhysicsPredictor {

    companion object {
        private const val TAG = "PhysicsPredictor"
        private const val SENSOR_SPACING_METERS = 0.006
    }

    private val carryoverOracle = CarryoverPredictor()

    suspend fun predictSecondsToPull(
        temperaturesCelsius: List<Double>,
        coreIndex: Int,
        surfaceIndex: Int,
        ambientTempC: Double,
        targetTempC: Double,
        meatType: MeatMaterials,
        isWrapped: Boolean = false,
        customDiffusivity: Double? = null,
        restingEnvironment: RestingEnvironment? = null,
        initialSurfaceMoisturePhi: Double = 0.75,
        isOrthogonalHeating: Boolean = false,
        orthogonalHalfThicknessM: Double = 0.015,
        coreHeatingRateCPerS: Double = 0.0,
        isRestingMode: Boolean = false
    ): Long = withContext(Dispatchers.Default) {

        if (isRestingMode) {
            return@withContext 0L
        }

        val validCoreIdx = coreIndex.coerceIn(0, 6)
        val validSurfIdx = surfaceIndex.coerceIn(validCoreIdx + 1, 7)

        val currentCoreC = temperaturesCelsius.getOrElse(validCoreIdx) { 0.0 }
        val currentSurfC = temperaturesCelsius.getOrElse(validSurfIdx) { 0.0 }
        val alpha = customDiffusivity ?: meatType.diffusivity
        val env = restingEnvironment ?: if (isWrapped) {
            RestingEnvironment.TIGHT_FOIL
        } else {
            RestingEnvironment.CERAMIC_PLATE
        }
        val mappedMeatType = when (meatType) {
            MeatMaterials.BEEF_BRISKET -> MeatType.MARBLED_BEEF
            MeatMaterials.BEEF_STEAK -> MeatType.BEEF
            MeatMaterials.PORK_SHOULDER, MeatMaterials.PORK_LOIN -> MeatType.PORK
            MeatMaterials.POULTRY -> MeatType.POULTRY
            MeatMaterials.SALMON -> MeatType.FISH
            MeatMaterials.OTHER -> MeatType.OTHER
        }

        val geometryM = if (isOrthogonalHeating) 0 else 1
        val activeProfile: DoubleArray
        val radiusMeters: Double
        val drivingAmbientC: Double
        val hcActive: Double

        if (isOrthogonalHeating && coreHeatingRateCPerS > 0.004) {
            val slab = carryoverOracle.buildOrthogonalSlabProfile(
                coreTempC = currentCoreC,
                vPerpCPerS = coreHeatingRateCPerS * 0.90,
                alpha = alpha,
                ambientTempC = ambientTempC,
                maxInternalTempC = currentSurfC,
                fixedHalfThicknessMeters = orthogonalHalfThicknessM.coerceIn(0.007, 0.055)
            )
            activeProfile = slab.profileC
            radiusMeters = slab.halfThicknessMeters
            drivingAmbientC = max(max(ambientTempC, slab.estimatedSurfaceTempC + 15.0), 120.0)
            hcActive = 95.0
        } else {
            activeProfile = DoubleArray(validSurfIdx - validCoreIdx + 1) { i ->
                temperaturesCelsius[validCoreIdx + i]
            }
            radiusMeters = max(0.012, (validSurfIdx - validCoreIdx) * SENSOR_SPACING_METERS)
            drivingAmbientC = max(ambientTempC, currentSurfC)
            hcActive = when {
                drivingAmbientC > 230.0 -> 45.0
                drivingAmbientC > 150.0 -> 22.0
                else -> 15.0
            }
        }

        if (drivingAmbientC <= targetTempC && currentCoreC < targetTempC) {
            return@withContext -1L
        }

        val initialRestingPeak = carryoverOracle.predictRestingTrajectory(
            profile = activeProfile,
            radiusMeters = radiusMeters,
            alpha = alpha,
            meatType = mappedMeatType,
            restingEnvironment = env,
            surfaceMoisturePhi = initialSurfaceMoisturePhi,
            targetTempC = targetTempC,
            geometryShapeFactor = geometryM
        ).peakCoreTempC

        if (initialRestingPeak >= targetTempC) {
            return@withContext 0L
        }

        val sim = ThermalSimulator(
            diffusivity = alpha,
            thicknessMeters = radiusMeters,
            numNodes = 30,
            waterContentPercent = if (env.isInsulated && isWrapped) 0.0 else meatType.waterContentPercent,
            thermalConductivity = meatType.thermalConductivity,
            meatMaterial = meatType,
            initialSurfaceMoisturePhi = initialSurfaceMoisturePhi,
            initialProfile = activeProfile,
            geometryShapeFactor = geometryM
        )

        var secondsElapsed = 0L
        val dtStep = 5L
        val maxSeconds = 24L * 60L * 60L

        while (secondsElapsed < maxSeconds) {
            sim.step(
                ambientTemp = drivingAmbientC,
                heatTransferCoefficient = hcActive,
                dtSeconds = dtStep.toDouble()
            )
            secondsElapsed += dtStep

            if (secondsElapsed % 15L == 0L || sim.getCoreTemp() >= targetTempC) {
                val projectedPeak = carryoverOracle.predictRestingTrajectory(
                    profile = sim.getCurrentProfile(),
                    radiusMeters = radiusMeters,
                    alpha = alpha,
                    meatType = mappedMeatType,
                    restingEnvironment = env,
                    surfaceMoisturePhi = sim.getSurfaceMoisturePhi(),
                    targetTempC = targetTempC,
                    geometryShapeFactor = geometryM
                ).peakCoreTempC
                if (projectedPeak >= targetTempC) {
                    break
                }
            }
        }

        if (secondsElapsed >= maxSeconds) {
            return@withContext -1L
        }

        Log.d(TAG, "V5.1 Oracle Time to Pull: ${secondsElapsed / 60} min (ortho=$isOrthogonalHeating)")
        secondsElapsed
    }
}
