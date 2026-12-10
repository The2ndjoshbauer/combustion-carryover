/*
 * Project: Combustion Inc. Android Example
 * File: DevicesScreen.kt
 * Author: https://github.com/miwright2
 *
 * MIT License
 *
 * Copyright (c) 2022. Combustion Inc.
 */
package inc.combustion.example.devices

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import inc.combustion.example.AppState
import inc.combustion.example.components.*
import inc.combustion.example.prediction.DemoCookCatalog
import inc.combustion.example.prediction.DemoCookScenario
import inc.combustion.example.theme.Combustion_Yellow
import inc.combustion.framework.service.*

data class DevicesScreenState(
    val probes: SnapshotStateMap<String, ProbeState>,
    val onUnitsClick: () -> Unit,
    val onBluetoothClick: (ProbeState) -> Unit,
    val onSetProbeColorClick: (String, ProbeColor) -> Unit,
    val onSetProbeIDClick: (String, ProbeID) -> Unit,
    val onCardClick: (String) -> Unit
)

@Composable
fun DevicesScreen(
    appState: AppState
) {
    val unitsConversion: (Double) -> Double = { celsius ->
        appState.toPreferredTemperatureUnits(celsius)
    }

    val viewModel: DevicesViewModel = viewModel(
        factory = DevicesViewModel.Factory(DeviceManager.instance, unitsConversion)
    )

    val screenState = DevicesScreenState(
        probes = remember { viewModel.probes },
        onUnitsClick = {
            appState.cycleUnits()
        },
        onBluetoothClick = { device ->
            viewModel.toggleConnection(device)
        },
        onSetProbeColorClick = { serialNumber, color ->
            viewModel.setProbeColor(serialNumber, color)
        },
        onSetProbeIDClick = { serialNumber, id ->
            viewModel.setProbeID(serialNumber, id)
        },
        onCardClick = { serialNumber ->
            appState.navigateToDetails(serialNumber)
        }
    )

    DevicesContent(
        appState,
        screenState
    )
}

@Composable
private fun DemoCookCard(
    scenario: DemoCookScenario,
    onClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        backgroundColor = Color(0xFF1D2228),
        border = BorderStroke(1.dp, Color(0xFF333B44)),
        elevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = scenario.title,
                    style = MaterialTheme.typography.subtitle1,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = scenario.subtitle,
                    style = MaterialTheme.typography.caption,
                    color = Color(0xFFB0B8C1)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Surface(
                color = Combustion_Yellow,
                shape = RoundedCornerShape(50)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Launch Demo Cook",
                        tint = Color.Black,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Replay",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black
                    )
                }
            }
        }
    }
}

@Composable
fun DevicesContent(
    appState: AppState,
    screenState: DevicesScreenState
) {
    AppScaffold(
        title = "Apogee Carryover",
        navigationIcon = { CombustionIconButton() },
        actionIcons = {
            SettingsIconButton(onClick = { appState.navigateToSettings() })
        },
        appState = appState
    ) {
        val list = screenState.probes.values.toMutableStateList()

        LazyColumn(
            modifier = Modifier.fillMaxHeight(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (list.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        backgroundColor = Color(0xFF1A1E24),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = Combustion_Yellow,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "LIVE PROBES",
                                    style = MaterialTheme.typography.overline,
                                    color = Color(0xFF90A4AE),
                                    letterSpacing = 1.2.sp
                                )
                                Text(
                                    text = appState.noDevicesReasonString,
                                    style = MaterialTheme.typography.body2,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            } else {
                items(list) { item ->
                    DeviceSummaryCard(
                        appState = appState,
                        probeState = item,
                        onCardClick = { screenState.onCardClick(item.serialNumber) },
                        onConnectionClick = { screenState.onBluetoothClick(item) },
                        onUnitsClick = { screenState.onUnitsClick() }
                    )
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 6.dp)
                ) {
                    Text(
                        text = "APOGEE DEMO REPLAY (NO PROBE NEEDED)",
                        style = MaterialTheme.typography.overline,
                        color = Combustion_Yellow,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )
                    Text(
                        text = "Test the live Apogee dashboard, presets, and pull alerts using your recorded cooks.",
                        style = MaterialTheme.typography.caption,
                        color = Color(0xFF90A4AE)
                    )
                }
            }

            items(DemoCookCatalog.scenarios) { scenario ->
                DemoCookCard(
                    scenario = scenario,
                    onClick = { screenState.onCardClick(scenario.serialNumber) }
                )
            }
        }
    }
}
