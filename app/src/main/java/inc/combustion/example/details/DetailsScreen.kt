/*
 * Project: Combustion Inc. Android Example
 * File: DetailsScreen.kt
 * Author: https://github.com/miwright2
 *
 * MIT License
 *
 * Copyright (c) 2022. Combustion Inc.
 */

package inc.combustion.example.details

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import inc.combustion.example.AppState
import inc.combustion.example.components.*
import inc.combustion.example.theme.Combustion_Red
import inc.combustion.example.theme.Combustion_Yellow
import inc.combustion.framework.service.*
import java.util.*
import kotlin.math.roundToInt

data class DetailsScreenState(
    val serialNumber: String,
    val title: String,
    val isDemoMode: Boolean,
    val demoIsPlaying: MutableState<Boolean>,
    val demoSpeedMultiplier: MutableState<Int>,
    val demoCurrentIndex: MutableState<Int>,
    val demoTotalRows: MutableState<Int>,
    val demoElapsedSec: MutableState<Double>,
    val demoTotalSec: MutableState<Double>,
    val onDemoTogglePlay: () -> Unit,
    val onDemoSetSpeed: (Int) -> Unit,
    val onDemoSeekIndex: (Int) -> Unit,
    val onDemoRestart: () -> Unit,
    val onDemoJumpPrePull: () -> Unit,
    val probeState: ProbeState,
    val probeData: SnapshotStateList<LoggedProbeDataPoint> = mutableStateListOf(),
    val probeDataStartTimestamp: MutableState<Date>,
    val measurementCardIsExpanded: MutableState<Boolean>,
    val plotCardIsExpanded: MutableState<Boolean>,
    val detailsCardIsExpanded: MutableState<Boolean>,
    val instantReadCardIsExpanded: MutableState<Boolean>,
    val temperaturesCardIsExpanded: MutableState<Boolean>,
    val predictionsCardIsExpanded: MutableState<Boolean>,
    val onGetTargetTemperatureC: () -> Double,
    val onConnectClick: () -> Unit,
    val onSetProbeColorClick: (ProbeColor) -> Unit,
    val onSetProbeIDClick: (ProbeID) -> Unit,
    val onShareClick: () -> Unit,
    val onSetRemovalPredictionClick: (Int) -> Unit,
    val onCancelPredictionClick: () -> Unit
)

@Composable
fun DetailsScreen(appState: AppState, serialNumber: String?) {
    val context = LocalContext.current
    val unitsConversion: (Double) -> Double = { celsius -> appState.toPreferredTemperatureUnits(celsius) }
    val viewModel: DetailsViewModel = viewModel(
        key = serialNumber ?: "?",
        factory = DetailsViewModel.Factory(
            deviceManager = DeviceManager.instance,
            serialNumber = serialNumber ?: "?",
            temperatureUnitsConversion = unitsConversion,
            assetManager = context.applicationContext.assets
        )
    )

    val screenState = DetailsScreenState(
        serialNumber = viewModel.serialNumber,
        title = viewModel.demoScenario?.title ?: viewModel.serialNumber,
        isDemoMode = viewModel.isDemoMode,
        demoIsPlaying = viewModel.demoIsPlaying,
        demoSpeedMultiplier = viewModel.demoSpeedMultiplier,
        demoCurrentIndex = viewModel.demoCurrentIndex,
        demoTotalRows = viewModel.demoTotalRows,
        demoElapsedSec = viewModel.demoElapsedSec,
        demoTotalSec = viewModel.demoTotalSec,
        onDemoTogglePlay = { viewModel.toggleDemoPlayback() },
        onDemoSetSpeed = { speed -> viewModel.setDemoSpeed(speed) },
        onDemoSeekIndex = { idx -> viewModel.seekDemoToIndex(idx) },
        onDemoRestart = { viewModel.restartDemo() },
        onDemoJumpPrePull = { viewModel.jumpDemoToPrePull() },
        probeState = viewModel.probeState,
        probeData = viewModel.probeData,
        onGetTargetTemperatureC = { viewModel.predictionTargetTemperatureC },
        probeDataStartTimestamp = viewModel.probeDataStartTimestamp,
        measurementCardIsExpanded = appState.showMeasurements,
        plotCardIsExpanded = appState.showPlot,
        detailsCardIsExpanded = appState.showDetails,
        instantReadCardIsExpanded = appState.showInstantRead,
        temperaturesCardIsExpanded = appState.showTemperatures,
        predictionsCardIsExpanded = appState.showPrediction,
        onConnectClick = { viewModel.toggleConnection() },
        onSetProbeColorClick = { color -> viewModel.setProbeColor(color) },
        onSetProbeIDClick = { id -> viewModel.setProbeID(id) },
        onShareClick = {
            val (fileName, fileData) = viewModel.getShareData()
            appState.onShareTextData(fileName, fileData)
        },
        onSetRemovalPredictionClick = {
            viewModel.setRemovalPrediction(appState.fromPreferredTemperatureUnits(it.toDouble()))
        },
        onCancelPredictionClick = { viewModel.cancelPrediction() }
    )

    DetailsContent(appState = appState, screenState = screenState)
}

private fun formatMinSec(totalSec: Double): String {
    val secs = totalSec.toLong().coerceAtLeast(0L)
    val m = secs / 60L
    val s = secs % 60L
    return String.format(Locale.US, "%02d:%02d", m, s)
}

@Composable
private fun DemoReplayControlBar(screenState: DetailsScreenState) {
    val curIdx = screenState.demoCurrentIndex.value
    val totalRows = screenState.demoTotalRows.value.coerceAtLeast(1)
    val isPlaying = screenState.demoIsPlaying.value
    val speed = screenState.demoSpeedMultiplier.value

    var sliderDragging by remember { mutableStateOf(false) }
    var sliderPos by remember(curIdx, sliderDragging) {
        mutableStateOf(if (sliderDragging) 0f else curIdx.toFloat())
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        backgroundColor = Color(0xFF1D2228),
        border = BorderStroke(1.dp, Combustion_Yellow.copy(alpha = 0.45f)),
        elevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SIMULATED COOK REPLAY",
                    style = MaterialTheme.typography.overline,
                    color = Combustion_Yellow,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
                Text(
                    text = "${formatMinSec(screenState.demoElapsedSec.value)} / ${formatMinSec(screenState.demoTotalSec.value)}",
                    style = MaterialTheme.typography.caption,
                    color = Color(0xFFE0E6ED),
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Slider(
                value = if (sliderDragging) sliderPos else curIdx.toFloat(),
                onValueChange = { v ->
                    sliderDragging = true
                    sliderPos = v
                },
                onValueChangeFinished = {
                    sliderDragging = false
                    screenState.onDemoSeekIndex(sliderPos.roundToInt())
                },
                valueRange = 0f..(totalRows - 1).coerceAtLeast(1).toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Combustion_Yellow,
                    activeTrackColor = Combustion_Yellow,
                    inactiveTrackColor = Color(0xFF39414A)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = screenState.onDemoTogglePlay,
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = Combustion_Yellow,
                        contentColor = Color.Black
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isPlaying) "Pause" else "Play", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = screenState.onDemoJumpPrePull,
                    border = BorderStroke(1.dp, Combustion_Red),
                    colors = ButtonDefaults.outlinedButtonColors(
                        backgroundColor = Color.Transparent,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.FastForward,
                        contentDescription = "Jump to Pull",
                        tint = Combustion_Red,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("-2m Pull", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                IconButton(
                    onClick = screenState.onDemoRestart,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Replay,
                        contentDescription = "Restart Replay",
                        tint = Color(0xFFCFD8DC)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(1, 10, 30, 60).forEach { spd ->
                    val selected = speed == spd
                    OutlinedButton(
                        onClick = { screenState.onDemoSetSpeed(spd) },
                        border = BorderStroke(1.dp, if (selected) Combustion_Yellow else Color(0xFF454D57)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            backgroundColor = if (selected) Combustion_Yellow.copy(alpha = 0.2f) else Color.Transparent,
                            contentColor = if (selected) Combustion_Yellow else Color(0xFFB0B8C1)
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                    ) {
                        Text("${spd}×", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun DetailsContent(appState: AppState, screenState: DetailsScreenState) {
    var showProbeColorDialog by remember { mutableStateOf(false) }
    var showProbeIDDialog by remember { mutableStateOf(false) }
    var showCancelPredictionDialog by remember { mutableStateOf(false) }
    var showEnterSetpointDialog by remember { mutableStateOf(false) }

    if (showProbeColorDialog) {
        val colors = ProbeColor.values()
        val currentIndex = colors.indexOfFirst { it.toString() == screenState.probeState.color.value }.let { if (it == -1) 0 else it }

        SingleSelectDialog(
            title = "Select Probe Color",
            optionsList = colors.map { it.toString() },
            defaultSelected = currentIndex,
            submitButtonText = "OK",
            onSubmitButtonClick = { index ->
                if (index in colors.indices) {
                    screenState.onSetProbeColorClick(colors[index])
                }
                showProbeColorDialog = false
            },
            onDismissRequest = { showProbeColorDialog = false }
        )
    }

    if (showProbeIDDialog) {
        val ids = ProbeID.values()
        val currentIndex = ids.indexOfFirst { it.toString() == screenState.probeState.id.value }.let { if (it == -1) 0 else it }

        SingleSelectDialog(
            title = "Select Probe ID",
            optionsList = ids.map { it.toString() },
            defaultSelected = currentIndex,
            submitButtonText = "OK",
            onSubmitButtonClick = { index ->
                if (index in ids.indices) {
                    screenState.onSetProbeIDClick(ids[index])
                }
                showProbeIDDialog = false
            },
            onDismissRequest = { showProbeIDDialog = false }
        )
    }

    if (showCancelPredictionDialog) {
        ConfirmationDialog(
            title = "Cancel Prediction?",
            details = "Are you sure you want to cancel the current prediction?",
            onYesClick = {
                screenState.onCancelPredictionClick()
                showCancelPredictionDialog = false
            },
            onDismiss = { showCancelPredictionDialog = false }
        )
    }

    if (showEnterSetpointDialog) {
        TemperatureSelectionDialog(
            title = "Target Temperature", buttonText = "Set",
            onButtonClick = {
                screenState.onSetRemovalPredictionClick(it)
                showEnterSetpointDialog = false
            },
            onDismissRequest = { showEnterSetpointDialog = false },
            unitsString = if (appState.units.value == AppState.Units.FAHRENHEIT) "Fahrenheit" else "Celsius",
            initialValue = appState.toPreferredTemperatureUnits(screenState.onGetTargetTemperatureC()).roundToInt(),
            minValue = appState.toPreferredTemperatureUnits(DetailsViewModel.MINIMUM_PREDICTION_SETPOINT_CELSIUS).toInt(),
            maxValue = appState.toPreferredTemperatureUnits(DetailsViewModel.MAXIMUM_PREDICTION_SETPOINT_CELSIUS).toInt()
        )
    }

    AppScaffold(
        title = screenState.title,
        navigationIcon = { BackIconButton(onClick = { appState.navigateBack() }) },
        actionIcons = {
            ShareIconButton(enable = true, onClick = { screenState.onShareClick() })
            if (!screenState.isDemoMode) {
                ConnectionStateButton(probeState = screenState.probeState, onClick = screenState.onConnectClick)
            }
        },
        appState = appState
    ) {
        if (!screenState.isDemoMode && (!appState.isScanning.value || !appState.bluetoothIsOn.value)) {
            AppProgressIndicator(reason = appState.noDevicesReasonString)
        } else {
            LazyColumn {
                if (screenState.isDemoMode) {
                    item { DemoReplayControlBar(screenState = screenState) }
                }

                // --- APOGEE ENGINE DASHBOARD ---
                item {
                    CookingDashboard(
                        probeState = screenState.probeState,
                        plotData = screenState.probeData,
                        recordCount = if (screenState.isDemoMode) screenState.demoCurrentIndex.value + 1 else screenState.probeData.size,
                        isDemoMode = screenState.isDemoMode,
                        onSetTargetTempClick = { showEnterSetpointDialog = true },
                        onExportCsvClick = { screenState.onShareClick() },
                        onMeatSelected = { type -> screenState.probeState.selectedMeatType.value = type }
                    )
                }

                item { TemperaturesCard(probeState = screenState.probeState, cardIsExpanded = screenState.temperaturesCardIsExpanded) }
                item { PredictionsCard(probeState = screenState.probeState, cardIsExpanded = screenState.predictionsCardIsExpanded, onSetPredictionClick = { showEnterSetpointDialog = true }, onCancelPredictionClick = { showCancelPredictionDialog = true }) }
                item { InstantReadCard(probeState = screenState.probeState, cardIsExpanded = screenState.instantReadCardIsExpanded) }
                item { PlotCard(plotData = screenState.probeData, probeState = screenState.probeState, cardIsExpanded = screenState.plotCardIsExpanded, plotDataStartTimestamp = screenState.probeDataStartTimestamp) }
                item { MeasurementsCard(probeState = screenState.probeState, cardIsExpanded = screenState.measurementCardIsExpanded) }
                item { DetailsCard(probeState = screenState.probeState, cardIsExpanded = screenState.detailsCardIsExpanded, onSetProbeColorClick = { showProbeColorDialog = true }, onSetProbeIDClick = { showProbeIDDialog = true }) }
            }
        }
    }
}
