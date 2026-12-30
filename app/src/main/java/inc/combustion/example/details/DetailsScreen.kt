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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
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
    val isExportingCsv: MutableState<Boolean>,
    val alarmMuted: MutableState<Boolean>,
    val syncTargetToProbe: MutableState<Boolean>,
    val onToggleAlarmMute: () -> Unit,
    val onTestAlarmClick: () -> Unit,
    val onStillCookingClick: () -> Unit,
    val onPulledClick: () -> Unit,
    val onNewCookClick: () -> Unit,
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
    val onGetTargetTemperatureC: () -> Double,
    val onConnectClick: () -> Unit,
    val onSetProbeColorClick: (ProbeColor) -> Unit,
    val onSetProbeIDClick: (ProbeID) -> Unit,
    val onShareClick: () -> Unit,
    val onSetRemovalPredictionClick: (Int, Boolean) -> Unit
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
            assetManager = context.applicationContext.assets,
            appContext = context.applicationContext
        )
    )

    val screenState = DetailsScreenState(
        serialNumber = viewModel.serialNumber,
        title = viewModel.demoScenario?.title ?: viewModel.serialNumber,
        isDemoMode = viewModel.isDemoMode,
        isExportingCsv = viewModel.isExportingCsv,
        alarmMuted = viewModel.alarmMuted,
        syncTargetToProbe = viewModel.syncTargetToProbe,
        onToggleAlarmMute = { viewModel.toggleAlarmMute() },
        onTestAlarmClick = { viewModel.testPullAlarm() },
        onStillCookingClick = { viewModel.overrideStillCooking() },
        onPulledClick = { viewModel.overridePulled() },
        onNewCookClick = { viewModel.startNewCook() },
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
        onConnectClick = { viewModel.toggleConnection() },
        onSetProbeColorClick = { color -> viewModel.setProbeColor(color) },
        onSetProbeIDClick = { id -> viewModel.setProbeID(id) },
        onShareClick = {
            viewModel.exportShareDataAsync { fileName, fileData ->
                appState.onShareTextData(fileName, fileData)
            }
        },
        onSetRemovalPredictionClick = { tempVal, syncHw ->
            viewModel.setRemovalPrediction(appState.fromPreferredTemperatureUnits(tempVal.toDouble()), syncHw)
        }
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
private fun NumericTargetTempDialog(
    initialValue: Int,
    minValue: Int,
    maxValue: Int,
    unitsSymbol: String,
    showProbeSyncOption: Boolean,
    initialSyncToProbe: Boolean,
    onConfirm: (Int, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var syncToProbe by remember(initialSyncToProbe) { mutableStateOf(initialSyncToProbe) }
    val initialText = initialValue.coerceIn(minValue, maxValue).toString()
    var textFieldValue by remember(initialText) {
        mutableStateOf(
            TextFieldValue(
                text = initialText,
                selection = TextRange(0, initialText.length)
            )
        )
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    fun trySubmit() {
        val parsed = textFieldValue.text.trim().toIntOrNull()
        when {
            parsed == null -> errorMessage = "Enter a valid number"
            parsed < minValue || parsed > maxValue -> errorMessage = "Must be between ${minValue}${unitsSymbol} and ${maxValue}${unitsSymbol}"
            else -> {
                errorMessage = null
                onConfirm(parsed, syncToProbe)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        backgroundColor = Color(0xFF1D2228),
        shape = RoundedCornerShape(14.dp),
        title = {
            Text(
                text = "Set Target Temperature",
                style = MaterialTheme.typography.h6,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Type target doneness ($minValue$unitsSymbol – $maxValue$unitsSymbol)",
                    style = MaterialTheme.typography.caption,
                    color = Color(0xFFB0B8C1)
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = textFieldValue,
                    onValueChange = { updated ->
                        val digitsOnly = updated.text.filter { it.isDigit() }.take(3)
                        textFieldValue = updated.copy(
                            text = digitsOnly,
                            selection = TextRange(digitsOnly.length.coerceAtMost(updated.selection.end))
                        )
                        errorMessage = null
                    },
                    singleLine = true,
                    isError = errorMessage != null,
                    label = { Text("Target ($unitsSymbol)") },
                    trailingIcon = {
                        Text(
                            text = unitsSymbol,
                            color = Combustion_Yellow,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { trySubmit() }
                    ),
                    colors = TextFieldDefaults.outlinedTextFieldColors(
                        textColor = Color.White,
                        focusedBorderColor = Combustion_Yellow,
                        unfocusedBorderColor = Color(0xFF454D57),
                        focusedLabelColor = Combustion_Yellow,
                        unfocusedLabelColor = Color(0xFF90A4AE),
                        cursorColor = Combustion_Yellow,
                        errorBorderColor = Combustion_Red
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.caption,
                        color = Combustion_Red
                    )
                }
                if (showProbeSyncOption) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = syncToProbe,
                            onCheckedChange = { syncToProbe = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = Combustion_Yellow,
                                uncheckedColor = Color(0xFF90A4AE),
                                checkmarkColor = Color.Black
                            )
                        )
                        Column {
                            Text(
                                text = "Sync target to probe hardware",
                                style = MaterialTheme.typography.caption,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "Leave off if using a Combustion Display to avoid conflicting countdowns",
                                fontSize = 10.sp,
                                color = Color(0xFF90A4AE)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { trySubmit() },
                colors = ButtonDefaults.buttonColors(
                    backgroundColor = Combustion_Red,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Set", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0xFFB0B8C1))
            }
        }
    )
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

    if (showEnterSetpointDialog) {
        val isF = appState.units.value == AppState.Units.FAHRENHEIT
        NumericTargetTempDialog(
            initialValue = appState.toPreferredTemperatureUnits(screenState.onGetTargetTemperatureC()).roundToInt(),
            minValue = appState.toPreferredTemperatureUnits(DetailsViewModel.MINIMUM_PREDICTION_SETPOINT_CELSIUS).toInt(),
            maxValue = appState.toPreferredTemperatureUnits(DetailsViewModel.MAXIMUM_PREDICTION_SETPOINT_CELSIUS).toInt(),
            unitsSymbol = if (isF) "°F" else "°C",
            showProbeSyncOption = !screenState.isDemoMode,
            initialSyncToProbe = screenState.syncTargetToProbe.value,
            onConfirm = { value, syncHw ->
                screenState.onSetRemovalPredictionClick(value, syncHw)
                showEnterSetpointDialog = false
            },
            onDismiss = { showEnterSetpointDialog = false }
        )
    }

    AppScaffold(
        title = screenState.title,
        navigationIcon = { BackIconButton(onClick = { appState.navigateBack() }) },
        actionIcons = {
            ShareIconButton(enable = !screenState.isExportingCsv.value, onClick = { screenState.onShareClick() })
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
                        isExportingCsv = screenState.isExportingCsv.value,
                        alarmMuted = screenState.alarmMuted.value,
                        onToggleAlarmMute = screenState.onToggleAlarmMute,
                        onTestAlarmClick = screenState.onTestAlarmClick,
                        onStillCookingClick = screenState.onStillCookingClick,
                        onPulledClick = screenState.onPulledClick,
                        onNewCookClick = screenState.onNewCookClick,
                        onSetTargetTempClick = { showEnterSetpointDialog = true },
                        onExportCsvClick = { screenState.onShareClick() },
                        onMeatSelected = { type -> screenState.probeState.selectedMeatType.value = type }
                    )
                }

                item { TemperaturesCard(probeState = screenState.probeState, cardIsExpanded = screenState.temperaturesCardIsExpanded) }
                item { InstantReadCard(probeState = screenState.probeState, cardIsExpanded = screenState.instantReadCardIsExpanded) }
                item { PlotCard(plotData = screenState.probeData, probeState = screenState.probeState, cardIsExpanded = screenState.plotCardIsExpanded, plotDataStartTimestamp = screenState.probeDataStartTimestamp) }
                item { MeasurementsCard(probeState = screenState.probeState, cardIsExpanded = screenState.measurementCardIsExpanded) }
                item { DetailsCard(probeState = screenState.probeState, cardIsExpanded = screenState.detailsCardIsExpanded, onSetProbeColorClick = { showProbeColorDialog = true }, onSetProbeIDClick = { showProbeIDDialog = true }) }
            }
        }
    }
}
