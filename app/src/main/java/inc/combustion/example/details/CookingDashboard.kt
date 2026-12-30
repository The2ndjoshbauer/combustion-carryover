package inc.combustion.example.details

import android.graphics.Typeface
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.LimitLine
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.components.YAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import inc.combustion.example.CarryoverPredictor
import inc.combustion.example.MeatType
import inc.combustion.example.R
import inc.combustion.example.RestingEnvironment
import inc.combustion.example.components.GlidePathSample
import inc.combustion.example.components.ProbeState
import inc.combustion.example.components.ThermalDoseIntegrator
import inc.combustion.example.prediction.ApogeeEngine
import inc.combustion.example.prediction.FsisPasteurization
import inc.combustion.example.prediction.PhysicsPredictor
import inc.combustion.example.theme.Combustion_Red
import inc.combustion.example.theme.Combustion_Yellow
import inc.combustion.framework.ble.device.MeatMaterials
import inc.combustion.framework.service.LoggedProbeDataPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private data class ComputedChartPoint(
    val xMin: Float,
    val coreDisplay: Float,
    val surfDisplay: Float,
    val peakDisplay: Float,
    val pullDisplay: Float
)

@Composable
fun CookingDashboard(
    probeState: ProbeState,
    plotData: List<LoggedProbeDataPoint> = emptyList(),
    recordCount: Int = 0,
    isDemoMode: Boolean = false,
    isExportingCsv: Boolean = false,
    alarmMuted: Boolean = false,
    onToggleAlarmMute: () -> Unit = {},
    onTestAlarmClick: () -> Unit = {},
    onStillCookingClick: () -> Unit = {},
    onPulledClick: () -> Unit = {},
    onNewCookClick: () -> Unit = {},
    onSetTargetTempClick: () -> Unit = {},
    onExportCsvClick: () -> Unit = {},
    onMeatSelected: (MeatType) -> Unit
) {
    val selectedMeat = probeState.selectedMeatType.value
    val v5Material = selectedMeat.toMeatMaterial()

    val effectiveTargetC = probeState.getEffectiveTargetTempC()
    val displayTargetTemp = probeState.toDisplayTemperature(effectiveTargetC).roundToInt()

    val predictedString = probeState.suggestedPullTemp.value
    val solverMode = probeState.solverModeLabel.value
    var zoneDisplay = "---"
    var suggestedPullCenterDisplay: Double? = null

    if (solverMode == "COLD" || solverMode == "APOGEE IDLE") {
        zoneDisplay = "Heating..."
    } else if (predictedString != "---") {
        try {
            val centerVal = predictedString.toDouble()
            if (centerVal > 5.0) {
                suggestedPullCenterDisplay = centerVal
                val maxPull = minOf((centerVal + 1.0).roundToInt(), displayTargetTemp)
                val minPull = minOf((centerVal - 1.0).roundToInt(), maxPull - 1)
                zoneDisplay = "$minPull° – $maxPull°"
            }
        } catch (_: Exception) {
            zoneDisplay = "---"
        }
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        elevation = 8.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        backgroundColor = MaterialTheme.colors.surface
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "APOGEE ENGINE",
                    style = MaterialTheme.typography.overline,
                    color = Color(0xFFB0B8C1),
                    letterSpacing = 2.sp
                )
                Surface(
                    color = when {
                        solverMode.contains("REST") -> Color(0xFF1B3A2F)
                        solverMode.contains("PEAKED") -> Color(0xFF263238)
                        solverMode.contains("REV-SEAR") -> Color(0xFF4A2511)
                        else -> Color(0xFF23272D)
                    },
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = solverMode,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (solverMode.contains("REST")) Color(0xFF69F0AE) else Combustion_Yellow,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Hero Current -> Pull Zone Readout
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "${probeState.coreTemperature.value}°",
                        style = MaterialTheme.typography.h3,
                        fontWeight = FontWeight.Bold
                    )
                    Text("CURRENT", style = MaterialTheme.typography.caption, color = Color(0xFFB0B8C1))
                }

                Text(
                    text = "➜",
                    fontSize = 24.sp,
                    color = Combustion_Yellow
                )

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = zoneDisplay,
                        style = MaterialTheme.typography.h4,
                        fontWeight = FontWeight.Bold,
                        color = Combustion_Red
                    )
                    Text("PULL ZONE", style = MaterialTheme.typography.caption, color = Combustion_Red)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Overheat / Stale-Data Safety Strip
            probeState.probeWarningMessage.value?.let { warning ->
                Surface(
                    color = Color(0xFF4A1515),
                    border = BorderStroke(1.dp, Combustion_Red),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Probe Warning",
                            tint = Combustion_Yellow,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.caption,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // High-Visibility Action Banner + Audible Pull Alarm (Separated Mute & Test Controls)
            PullStatusBanner(
                probeState = probeState,
                temperaturesCelsius = probeState.temperaturesCelsius.toList(),
                coreIndex = probeState.coreIndexState.value,
                surfaceIndex = probeState.surfaceIndexState.value,
                currentCoreTempC = probeState.rawCoreTemperatureC.value,
                ambientTempC = probeState.rawAmbientTemperatureC.value,
                targetTempC = effectiveTargetC,
                displayTargetTemp = displayTargetTemp,
                zoneDisplay = zoneDisplay,
                meatType = v5Material,
                restingEnvironment = probeState.selectedRestingEnvironment.value,
                surfaceMoisturePhi = probeState.surfaceMoisturePhiState.value,
                effectiveDiffusivity = probeState.effectiveDiffusivityState.value,
                isOrthogonalHeating = probeState.isOrthogonalHeatingState.value,
                orthogonalHalfThicknessM = probeState.estimatedHalfThicknessMetersState.value,
                coreHeatingRateCPerS = probeState.coreHeatingRateCPerSState.value,
                isRestingMode = probeState.isRestingModeState.value,
                isDemoMode = isDemoMode,
                alarmMuted = alarmMuted,
                onToggleAlarmMute = onToggleAlarmMute,
                onTestAlarmClick = onTestAlarmClick
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Manual Phase Override & New Cook Row (Prevents Lid-Open Lockout & Stale Safety Score)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (probeState.isRestingModeState.value) {
                    OutlinedButton(
                        onClick = onStillCookingClick,
                        border = BorderStroke(1.dp, Combustion_Yellow),
                        colors = ButtonDefaults.outlinedButtonColors(
                            backgroundColor = Combustion_Yellow.copy(alpha = 0.14f),
                            contentColor = Combustion_Yellow
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .testTag("override_still_cooking_button")
                    ) {
                        Text("Still Cooking", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    OutlinedButton(
                        onClick = onPulledClick,
                        border = BorderStroke(1.dp, Color(0xFF454D57)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            backgroundColor = Color.Transparent,
                            contentColor = Color(0xFFD5DCE2)
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .testTag("override_pulled_button")
                    ) {
                        Text("I Pulled It", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                OutlinedButton(
                    onClick = onNewCookClick,
                    border = BorderStroke(1.dp, Color(0xFF454D57)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        backgroundColor = Color.Transparent,
                        contentColor = Color(0xFFB0B8C1)
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .testTag("new_cook_button")
                ) {
                    Text(if (isDemoMode) "Restart Demo" else "New Cook", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Target Doneness Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF23272D), shape = RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = if (probeState.hasUserTargetSet.value) "TARGET DONENESS" else "DEFAULT TARGET (TAP TO SET)",
                        style = MaterialTheme.typography.overline,
                        color = if (probeState.hasUserTargetSet.value) Color(0xFFB0B8C1) else Combustion_Yellow
                    )
                    Text(
                        text = "${displayTargetTemp}°",
                        style = MaterialTheme.typography.h5,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Button(
                    onClick = onSetTargetTempClick,
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = Combustion_Red,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .heightIn(min = 46.dp)
                        .testTag("set_target_temp_button")
                ) {
                    Text(
                        text = "Set Target Temp",
                        style = MaterialTheme.typography.button,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Clean 2-Tile Summary (Resting Peak + Food Safety)
            CleanSummaryRow(probeState = probeState)

            Spacer(modifier = Modifier.height(12.dp))

            GlidePathRealTimeChart(
                probeState = probeState,
                plotData = plotData,
                targetTempC = effectiveTargetC
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Food Safety Profile (FSIS Pasteurization):",
                style = MaterialTheme.typography.body2,
                color = Color.Gray
            )
            Text(
                text = "Carryover prediction is cut-agnostic; this sets USDA safety tables.",
                fontSize = 10.sp,
                color = Color(0xFF808B96)
            )
            Spacer(modifier = Modifier.height(8.dp))

            val meatClasses = listOf(
                MeatType.BEEF,
                MeatType.MARBLED_BEEF,
                MeatType.PORK,
                MeatType.POULTRY,
                MeatType.FISH
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    meatClasses.take(3).forEach { meat ->
                        Box(modifier = Modifier.weight(1f)) {
                            MeatButton(
                                icon = meat.icon,
                                label = meat.shortLabel,
                                isSelected = selectedMeat == meat,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("meat_chip_${meat.name.lowercase(Locale.US)}")
                            ) {
                                onMeatSelected(meat)
                                probeState.effectiveDiffusivityState.value = meat.diffusivity
                                probeState.recalculateCarryover()
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    meatClasses.drop(3).forEach { meat ->
                        Box(modifier = Modifier.weight(1f)) {
                            MeatButton(
                                icon = meat.icon,
                                label = meat.shortLabel,
                                isSelected = selectedMeat == meat,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("meat_chip_${meat.name.lowercase(Locale.US)}")
                            ) {
                                onMeatSelected(meat)
                                probeState.effectiveDiffusivityState.value = meat.diffusivity
                                probeState.recalculateCarryover()
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Resting Setup:",
                style = MaterialTheme.typography.body2,
                color = Color.Gray
            )
            Spacer(modifier = Modifier.height(8.dp))

            val restingPresets = RestingEnvironment.values().toList()
            val currentRestingEnv = probeState.selectedRestingEnvironment.value

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    restingPresets.take(3).forEach { env ->
                        Box(modifier = Modifier.weight(1f)) {
                            RestingEnvironmentChip(
                                environment = env,
                                isSelected = currentRestingEnv == env,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("resting_preset_${env.name.lowercase(Locale.US)}")
                            ) {
                                probeState.selectRestingEnvironment(env)
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    restingPresets.drop(3).forEach { env ->
                        Box(modifier = Modifier.weight(1f)) {
                            RestingEnvironmentChip(
                                environment = env,
                                isSelected = currentRestingEnv == env,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("resting_preset_${env.name.lowercase(Locale.US)}")
                            ) {
                                probeState.selectRestingEnvironment(env)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val exportLabel = when {
                isExportingCsv -> "Exporting CSV..."
                isDemoMode -> "Export Demo Replay CSV ($recordCount Pts)"
                recordCount > 0 -> "Export Cook CSV ($recordCount Logs)"
                else -> "Export Live Snapshot CSV"
            }

            Button(
                onClick = onExportCsvClick,
                enabled = !isExportingCsv,
                colors = ButtonDefaults.buttonColors(
                    backgroundColor = Combustion_Yellow,
                    contentColor = Color.Black
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("export_csv_button")
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_share_24),
                    contentDescription = "Export CSV",
                    tint = Color.Black,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = exportLabel,
                    style = MaterialTheme.typography.button,
                    fontWeight = FontWeight.Bold,
                    color = Color.Black
                )
            }
        }
    }
}

@Composable
private fun PullStatusBanner(
    probeState: ProbeState,
    temperaturesCelsius: List<Double>,
    coreIndex: Int,
    surfaceIndex: Int,
    currentCoreTempC: Double,
    ambientTempC: Double,
    targetTempC: Double,
    displayTargetTemp: Int,
    zoneDisplay: String,
    meatType: MeatMaterials,
    restingEnvironment: RestingEnvironment,
    surfaceMoisturePhi: Double,
    effectiveDiffusivity: Double,
    isOrthogonalHeating: Boolean,
    orthogonalHalfThicknessM: Double,
    coreHeatingRateCPerS: Double,
    isRestingMode: Boolean,
    isDemoMode: Boolean,
    alarmMuted: Boolean,
    onToggleAlarmMute: () -> Unit,
    onTestAlarmClick: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val predictor = remember { PhysicsPredictor() }

    val apogeePhase = probeState.apogeePhaseState.value
    val apogeeRateCPerMin = probeState.apogeeCoreRateCPerMinState.value
    val predictedPeakC = probeState.rawPredictedRestingPeakC.value

    var secondsToPull by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(
        currentCoreTempC,
        ambientTempC,
        targetTempC,
        predictedPeakC,
        apogeePhase,
        apogeeRateCPerMin,
        meatType,
        restingEnvironment,
        surfaceMoisturePhi,
        effectiveDiffusivity,
        isOrthogonalHeating,
        isRestingMode,
        coreIndex,
        surfaceIndex
    ) {
        if (isRestingMode) {
            secondsToPull = 0L
        } else if (apogeePhase == ApogeeEngine.CookPhase.COOKING) {
            val carryoverC = (predictedPeakC - currentCoreTempC).coerceAtLeast(0.0)
            val pullTempC = targetTempC - carryoverC
            val remainingC = pullTempC - currentCoreTempC
            secondsToPull = when {
                ambientTempC < targetTempC - 2.0 && currentCoreTempC < targetTempC -> -1L
                remainingC <= 0.15 -> 0L
                apogeeRateCPerMin > 0.05 -> ((remainingC / apogeeRateCPerMin) * 60.0).toLong().coerceIn(5L, 28_800L)
                else -> null
            }
        } else if (!isDemoMode && currentCoreTempC > 0.0 && ambientTempC > 30.0) {
            secondsToPull = predictor.predictSecondsToPull(
                temperaturesCelsius = temperaturesCelsius,
                coreIndex = coreIndex,
                surfaceIndex = surfaceIndex,
                ambientTempC = ambientTempC,
                targetTempC = targetTempC,
                meatType = meatType,
                isWrapped = restingEnvironment.isInsulated,
                customDiffusivity = effectiveDiffusivity,
                restingEnvironment = restingEnvironment,
                initialSurfaceMoisturePhi = surfaceMoisturePhi,
                isOrthogonalHeating = isOrthogonalHeating,
                orthogonalHalfThicknessM = orthogonalHalfThicknessM,
                coreHeatingRateCPerS = coreHeatingRateCPerS,
                isRestingMode = false
            )
        } else {
            secondsToPull = null
        }
    }

    // Strictly Celsius-invariant pull zone & approaching thresholds (0.28°C ≈ 0.5°F, 1.67°C ≈ 3.0°F)
    val isInPullZone = !isRestingMode &&
        currentCoreTempC > 25.0 &&
        (secondsToPull == 0L || probeState.isInPullZoneState.value)

    val isApproachingPull = !isRestingMode && !isInPullZone && (
        (secondsToPull != null && secondsToPull in 1L..180L) ||
            probeState.isApproachingPullState.value
        )

    LaunchedEffect(isInPullZone, alarmMuted) {
        if (isInPullZone && !alarmMuted) {
            while (true) {
                PullAlarmManager.triggerPullChime(context, scope, force = false)
                delay(5_000L)
            }
        } else if (!isInPullZone) {
            PullAlarmManager.resetCooldown()
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "pull_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isInPullZone) 0.72f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pull_alpha"
    )

    val bannerBg by animateColorAsState(
        targetValue = when {
            isInPullZone -> Combustion_Red
            isApproachingPull -> Combustion_Yellow
            isRestingMode -> Color(0xFF1B3A2F)
            else -> Color(0xFF23272D)
        },
        label = "banner_bg"
    )

    val headlineColor = when {
        isInPullZone -> Color.White
        isApproachingPull -> Color.Black
        isRestingMode -> Color(0xFF69F0AE)
        else -> Color.White
    }

    val subColor = when {
        isInPullZone -> Color(0xFFFFEBEE)
        isApproachingPull -> Color(0xFF212121)
        else -> Color(0xFFB0B8C1)
    }

    val solverLabel = probeState.solverModeLabel.value
    val headlineText: String
    val subText: String
    when {
        isRestingMode -> {
            headlineText = when {
                solverLabel == "POST-PEAK" || solverLabel == "APOGEE PEAKED" -> "REST COMPLETE"
                probeState.isLidOpenPausedState.value -> "TEMP DROP — LID OPEN OR PULLED?"
                else -> "RESTING — TRACKING PEAK"
            }
            subText = if (probeState.isLidOpenPausedState.value) {
                "Tap 'Still Cooking' below if you only opened the lid • Peak ${probeState.predictedRestingPeakTemp.value}°"
            } else {
                "Target ${displayTargetTemp}° • Projected Peak ${probeState.predictedRestingPeakTemp.value}°"
            }
        }
        isInPullZone -> {
            headlineText = "PULL NOW!"
            subText = "Carryover will reach ${displayTargetTemp}° target"
        }
        isApproachingPull -> {
            val minsLeft = ((secondsToPull ?: 60L) / 60L).coerceAtLeast(1L)
            headlineText = "GET READY TO PULL (~${minsLeft} MIN)"
            subText = "Approaching ${zoneDisplay} pull zone"
        }
        secondsToPull == -1L -> {
            headlineText = "OVEN TEMP BELOW TARGET"
            subText = "Raise cooker temp above ${displayTargetTemp}°"
        }
        secondsToPull != null -> {
            val etaSecs = secondsToPull ?: 0L
            if (etaSecs > 0L) {
                val hours = etaSecs / 3600L
                val minutes = (etaSecs % 3600L) / 60L
                headlineText = if (hours > 0L) {
                    "EST. TIME TO PULL: ${hours}h ${minutes}m"
                } else {
                    "EST. TIME TO PULL: ${minutes} min"
                }
                subText = "Pull at ${zoneDisplay} to finish at ${displayTargetTemp}°"
            } else {
                headlineText = "WARMING UP..."
                subText = "Waiting for heat gradient to stabilize"
            }
        }
        else -> {
            headlineText = "WARMING UP..."
            subText = "Waiting for heat gradient to stabilize"
        }
    }

    Surface(
        color = bannerBg,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(pulseAlpha)
            .testTag("pull_status_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headlineText,
                    style = MaterialTheme.typography.subtitle1,
                    fontWeight = FontWeight.ExtraBold,
                    color = headlineColor
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subText,
                    style = MaterialTheme.typography.caption,
                    color = subColor
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleAlarmMute,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (alarmMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                        contentDescription = if (alarmMuted) "Unmute Pull Alarm" else "Mute Pull Alarm",
                        tint = headlineColor
                    )
                }
                IconButton(
                    onClick = onTestAlarmClick,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.NotificationsActive,
                        contentDescription = "Test Pull Chime",
                        tint = headlineColor.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CleanSummaryRow(probeState: ProbeState) {
    val selectedMeat = probeState.selectedMeatType.value
    val safetyCat = ThermalDoseIntegrator.safetyCategoryFor(selectedMeat)
    val targetLog10 = safetyCat.targetLog10
    val liveLog10 = probeState.livePasteurizationLog10.value
    val restLog10 = probeState.projectedRestPasteurizationLog10.value

    val livePct = ((liveLog10 / targetLog10) * 100.0).roundToInt().coerceIn(0, 100)
    val restPct = ((restLog10 / targetLog10) * 100.0).roundToInt().coerceIn(0, 100)
    val holdSec = ThermalDoseIntegrator.remainingHoldSecondsAtTemp(
        tempC = probeState.rawCoreTemperatureC.value,
        currentLog10 = liveLog10,
        meatType = selectedMeat,
        slowComeUpAdapted = probeState.slowComeUpPenaltyActive.value
    )

    val safetyPctColor = when {
        livePct >= 100 -> Color(0xFF00C853)
        restPct >= 100 -> Combustion_Yellow
        else -> Color.White
    }
    val safetySubLabel = when {
        livePct >= 100 -> "Pasteurized (FSIS)"
        holdSec != null && holdSec > 0.0 -> "Hold ${FsisPasteurization.formatHoldDuration(holdSec)} at temp"
        restPct >= 100 -> "100% after rest"
        else -> "Below ${safetyCat.minTempF}°F kill zone"
    }

    val solverMode = probeState.solverModeLabel.value
    val countdownText = when {
        solverMode == "APOGEE PEAKED" || solverMode == "POST-PEAK" -> "Peak reached"
        probeState.timeToPeakMinutes.value == "---" -> "Peaks in --:--"
        else -> "Peaks in ${probeState.timeToPeakMinutes.value}"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("physics_telemetry_summary_panel"),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Tile 1: Resting Peak & MM:SS Countdown
        Column(
            modifier = Modifier
                .weight(1f)
                .background(Color(0xFF23272D), shape = RoundedCornerShape(10.dp))
                .padding(12.dp)
        ) {
            Text(
                text = "EST. RESTING PEAK",
                style = MaterialTheme.typography.overline,
                color = Color(0xFFB0B8C1)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (probeState.predictedRestingPeakTemp.value == "---") {
                    "---"
                } else {
                    "${probeState.predictedRestingPeakTemp.value}°"
                },
                style = MaterialTheme.typography.h5,
                fontWeight = FontWeight.Bold,
                color = Combustion_Yellow
            )
            Text(
                text = countdownText,
                style = MaterialTheme.typography.caption,
                color = Color(0xFFD5DCE2)
            )
        }

        // Tile 2: Simplified Food Safety (% Completion)
        Column(
            modifier = Modifier
                .weight(1f)
                .background(Color(0xFF23272D), shape = RoundedCornerShape(10.dp))
                .padding(12.dp)
        ) {
            Text(
                text = "FOOD SAFETY",
                style = MaterialTheme.typography.overline,
                color = Color(0xFFB0B8C1)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${livePct}%",
                style = MaterialTheme.typography.h5,
                fontWeight = FontWeight.Bold,
                color = safetyPctColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = safetySubLabel,
                style = MaterialTheme.typography.caption,
                color = Color(0xFFD5DCE2),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun GlidePathRealTimeChart(
    probeState: ProbeState,
    plotData: List<LoggedProbeDataPoint>,
    targetTempC: Double
) {
    val historyVersion = probeState.historyVersion.value
    val selectedMeat = probeState.selectedMeatType.value
    val restingEnv = probeState.selectedRestingEnvironment.value
    val liveSamples = probeState.glidePathHistory.toList()
    val loggedSnapshot = plotData.toList()
    val effectiveAlpha = probeState.effectiveDiffusivityState.value
    val surfacePhi = probeState.surfaceMoisturePhiState.value

    val computedPoints by produceState<List<ComputedChartPoint>>(
        initialValue = emptyList(),
        loggedSnapshot.size,
        liveSamples.size,
        historyVersion,
        selectedMeat,
        restingEnv,
        targetTempC
    ) {
        value = withContext(Dispatchers.Default) {
            val merged = ArrayList<GlidePathSample>()

            if (loggedSnapshot.isNotEmpty()) {
                val chartApogee = ApogeeEngine(
                    initialPreset = ApogeeEngine.RestingPreset.fromNameOrDefault(
                        rawName = restingEnv.name,
                        isWrapped = restingEnv.isInsulated
                    )
                )
                val firstTsMs = loggedSnapshot.first().timestamp.time
                val plotStride = max(1, loggedSnapshot.size / 110)

                for (i in loggedSnapshot.indices) {
                    val dp = loggedSnapshot[i]
                    val rawVals = dp.temperatures.values
                    val coreC = dp.virtualCoreTemperature
                    val surfC = dp.virtualSurfaceTemperature
                    val ambC = dp.virtualAmbientTemperature
                    val t7C = rawVals.getOrElse(6) { surfC }
                    val elapsedSec = ((dp.timestamp.time - firstTsMs) / 1000.0).coerceAtLeast(0.0)

                    val pred = chartApogee.addSample(
                        ApogeeEngine.TelemetrySample(
                            timestampSec = elapsedSec,
                            coreTempC = coreC,
                            surfaceTempC = surfC,
                            ambientTempC = ambC,
                            t7TempC = t7C
                        )
                    )

                    if (i % plotStride == 0 || i == loggedSnapshot.lastIndex) {
                        val coreIdx = dp.virtualCoreSensor.ordinal.coerceIn(0, 6)
                        val surfIdx = (dp.virtualSurfaceSensor.ordinal + 3).coerceIn(coreIdx + 1, 7)
                        val peakC = max(coreC, pred.predictedPeakCoreC)
                        val pullC = targetTempC - (peakC - coreC).coerceAtLeast(0.0)
                        merged.add(
                            GlidePathSample(
                                timestampMs = dp.timestamp.time,
                                temperaturesC = DoubleArray(8) { idx -> rawVals.getOrElse(idx) { 0.0 } },
                                coreIndex = coreIdx,
                                surfaceIndex = surfIdx,
                                coreTempC = coreC,
                                surfaceTempC = surfC,
                                effectiveAlpha = effectiveAlpha,
                                predictedPeakCoreC = peakC,
                                suggestedPullTempC = pullC
                            )
                        )
                    }
                }
                val lastLogTime = loggedSnapshot.last().timestamp.time
                liveSamples.filter { it.timestampMs > lastLogTime }.forEach { merged.add(it) }
            } else {
                merged.addAll(liveSamples)
            }

            if (merged.isEmpty()) return@withContext emptyList()

            val startMs = merged.first().timestampMs
            var lastX = -1f
            merged.map { sample ->
                val rawMin = ((sample.timestampMs - startMs) / 60000.0f)
                val xVal = if (lastX >= 0f && rawMin <= lastX) lastX + 0.02f else rawMin
                lastX = xVal
                val pullAdjustedC = targetTempC - (sample.predictedPeakCoreC - sample.coreTempC).coerceAtLeast(0.0)
                ComputedChartPoint(
                    xMin = xVal,
                    coreDisplay = probeState.toDisplayTemperature(sample.coreTempC).toFloat(),
                    surfDisplay = probeState.toDisplayTemperature(sample.surfaceTempC).toFloat(),
                    peakDisplay = probeState.toDisplayTemperature(sample.predictedPeakCoreC).toFloat(),
                    pullDisplay = probeState.toDisplayTemperature(pullAdjustedC).toFloat()
                )
            }
        }
    }

    Card(
        elevation = 4.dp,
        shape = RoundedCornerShape(12.dp),
        backgroundColor = Color(0xFF141619),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("glide_path_realtime_chart_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "TEMPERATURE & PULL CURVE",
                    style = MaterialTheme.typography.overline,
                    color = Color(0xFFB0B8C1),
                    letterSpacing = 1.2.sp
                )
                Text(
                    text = if (computedPoints.isNotEmpty()) "${computedPoints.size} pts" else "Live",
                    style = MaterialTheme.typography.caption,
                    color = Combustion_Yellow
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ChartLegendChip(color = Color(0xFF00E5FF), label = "Core")
                ChartLegendChip(color = Color(0xFFFF9100), label = "Surface")
                ChartLegendChip(color = Combustion_Yellow, label = "Resting Peak")
                ChartLegendChip(color = Combustion_Red, label = "Pull Zone")
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (computedPoints.isEmpty() && probeState.rawCoreTemperatureC.value <= 0.0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Waiting for probe temperature...",
                        style = MaterialTheme.typography.caption,
                        color = Color.Gray
                    )
                }
            } else {
                AndroidView(
                    factory = { context ->
                        LineChart(context).apply {
                            configureGlidePathChart(this)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .testTag("glide_path_line_chart"),
                    update = { chart ->
                        updateGlidePathChartData(
                            chart = chart,
                            points = computedPoints,
                            targetDisplay = probeState.toDisplayTemperature(targetTempC).toFloat()
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun ChartLegendChip(
    color: Color,
    label: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color = color, shape = CircleShape)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 10.sp,
            color = Color(0xFFD5DCE2)
        )
    }
}

private fun configureGlidePathChart(chart: LineChart) {
    val axisTextColor = Color(0xFFCFD8DC).toArgb()
    val gridColor = Color(0xFF2A2E35).toArgb()

    chart.description.isEnabled = true
    chart.description.text = "Elapsed Time (min)"
    chart.description.textColor = axisTextColor
    chart.description.textSize = 10f

    chart.setTouchEnabled(true)
    chart.isDragEnabled = true
    chart.setScaleEnabled(true)
    chart.setPinchZoom(true)
    chart.setDrawGridBackground(false)
    chart.setBackgroundColor(Color.Transparent.toArgb())
    chart.legend.isEnabled = false

    chart.xAxis.apply {
        position = XAxis.XAxisPosition.BOTTOM
        typeface = Typeface.SANS_SERIF
        textColor = axisTextColor
        setDrawGridLines(true)
        this.gridColor = gridColor
        setAvoidFirstLastClipping(true)
        granularity = 0.1f
    }

    chart.axisLeft.apply {
        typeface = Typeface.SANS_SERIF
        textColor = axisTextColor
        setDrawGridLines(true)
        this.gridColor = gridColor
    }

    chart.axisRight.isEnabled = false
}

private fun updateGlidePathChartData(
    chart: LineChart,
    points: List<ComputedChartPoint>,
    targetDisplay: Float
) {
    if (points.isEmpty()) return

    val coreEntries = ArrayList<Entry>(points.size + 1)
    val surfaceEntries = ArrayList<Entry>(points.size + 1)
    val peakEntries = ArrayList<Entry>(points.size + 1)
    val pullTargetEntries = ArrayList<Entry>(points.size + 1)

    for (pt in points) {
        coreEntries.add(Entry(pt.xMin, pt.coreDisplay))
        surfaceEntries.add(Entry(pt.xMin, pt.surfDisplay))
        peakEntries.add(Entry(pt.xMin, pt.peakDisplay))
        pullTargetEntries.add(Entry(pt.xMin, pt.pullDisplay))
    }

    if (coreEntries.size == 1) {
        coreEntries.add(Entry(0.1f, coreEntries[0].y))
        surfaceEntries.add(Entry(0.1f, surfaceEntries[0].y))
        peakEntries.add(Entry(0.1f, peakEntries[0].y))
        pullTargetEntries.add(Entry(0.1f, pullTargetEntries[0].y))
    }

    val coreColor = Color(0xFF00E5FF).toArgb()
    val surfaceColor = Color(0xFFFF9100).toArgb()
    val peakColor = Combustion_Yellow.toArgb()
    val pullColor = Combustion_Red.toArgb()
    val valueTextColor = Color.White.toArgb()

    val coreDataSet = LineDataSet(coreEntries, "Core").apply {
        axisDependency = YAxis.AxisDependency.LEFT
        color = coreColor
        lineWidth = 2.4f
        setDrawCircles(false)
        setDrawValues(false)
        setDrawHighlightIndicators(false)
        this.valueTextColor = valueTextColor
    }

    val surfaceDataSet = LineDataSet(surfaceEntries, "Surface").apply {
        axisDependency = YAxis.AxisDependency.LEFT
        color = surfaceColor
        lineWidth = 1.8f
        setDrawCircles(false)
        setDrawValues(false)
        setDrawHighlightIndicators(false)
        this.valueTextColor = valueTextColor
    }

    val peakDataSet = LineDataSet(peakEntries, "Resting Peak").apply {
        axisDependency = YAxis.AxisDependency.LEFT
        color = peakColor
        lineWidth = 2.6f
        setDrawCircles(false)
        setDrawValues(false)
        setDrawHighlightIndicators(false)
        setDrawFilled(true)
        fillColor = peakColor
        fillAlpha = 30
        this.valueTextColor = valueTextColor
    }

    val pullDataSet = LineDataSet(pullTargetEntries, "Pull Target").apply {
        axisDependency = YAxis.AxisDependency.LEFT
        color = pullColor
        lineWidth = 2.2f
        enableDashedLine(14f, 8f, 0f)
        setDrawCircles(false)
        setDrawValues(false)
        setDrawHighlightIndicators(false)
        this.valueTextColor = valueTextColor
    }

    chart.axisLeft.removeAllLimitLines()
    val targetLimitLine = LimitLine(targetDisplay, "Target ${targetDisplay.roundToInt()}°").apply {
        lineWidth = 1.2f
        lineColor = Color(0xFF90A4AE).toArgb()
        enableDashedLine(8f, 6f, 0f)
        labelPosition = LimitLine.LimitLabelPosition.RIGHT_TOP
        textSize = 9f
        textColor = Color(0xFFCFD8DC).toArgb()
    }
    chart.axisLeft.addLimitLine(targetLimitLine)

    val lineData = LineData(coreDataSet, surfaceDataSet, peakDataSet, pullDataSet)
    lineData.isHighlightEnabled = false
    chart.data = lineData
    chart.data.notifyDataChanged()
    chart.notifyDataSetChanged()
    chart.invalidate()
}

@Composable
fun MeatButton(
    icon: String,
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bgColor = if (isSelected) Combustion_Yellow else Color.Transparent
    val textColor = if (isSelected) Color.Black else Color.LightGray
    val borderColor = if (isSelected) Combustion_Yellow else Color.Gray

    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(backgroundColor = bgColor),
        border = if (!isSelected) BorderStroke(1.dp, borderColor) else null,
        shape = RoundedCornerShape(50),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        modifier = modifier.heightIn(min = 46.dp)
    ) {
        Text(
            text = "$icon $label",
            color = textColor,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RestingEnvironmentChip(
    environment: RestingEnvironment,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bgColor = if (isSelected) Combustion_Red else Color(0xFF23272D)
    val textColor = Color.White
    val borderColor = if (isSelected) Combustion_Red else Color(0xFF454D57)

    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(backgroundColor = bgColor),
        border = BorderStroke(1.dp, borderColor),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 44.dp)
    ) {
        Text(
            text = environment.shortLabel,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
