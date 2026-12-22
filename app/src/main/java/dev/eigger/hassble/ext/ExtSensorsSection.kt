package dev.eigger.hassble.ext

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.eigger.hassble.R
import dev.eigger.hassble.ext.trip.TripCsv
import dev.eigger.hassble.ui.lastSeenText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Collapsible, read-only list of the fork entities on a device card (docs/FORK.md).
 * [expected] comes from the config ([ExtCatalog.expected]). The values are collected only
 * while the list is open. The header follows just the set of discovered PIDs.
 */
@Composable
fun ExtSensorsSection(deviceId: String, expected: List<ExtInfo>, isRunning: Boolean) {
    var open by remember(deviceId) { mutableStateOf(false) }
    val foundFlow = remember { ExtEntityStore.shared.snapshot.map { it.found }.distinctUntilChanged() }
    val found by foundFlow.collectAsState(initial = emptyMap())
    val count = ExtCatalog.rows(expected, deviceId, ExtSnapshot(found = found)).size

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ext_sensors_title, count),
                fontSize = 12.sp,
                color = Color.Gray,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = Color.Gray,
            )
        }
        if (open) ExtSensorRows(deviceId, expected, isRunning)
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun ExtSensorRows(deviceId: String, expected: List<ExtInfo>, isRunning: Boolean) {
    val live by ExtEntityStore.shared.snapshot.collectAsState()
    val snapshot = if (isRunning) live else ExtSnapshot()
    ExtCatalog.rows(expected, deviceId, snapshot).forEach { row ->
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            val unit = row.info.unit
            Text(
                text = if (unit.isNullOrBlank()) row.info.name else "${row.info.name} ($unit)",
                color = Color.White,
                fontSize = 12.sp,
            )
            val value = valueText(row)
            Text(
                text = value ?: "–",
                color = if (value != null) MaterialTheme.colorScheme.secondary else Color.Gray,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 2.dp, top = 2.dp),
            )
        }
    }
}

/** Value and age of a row, or null when there is nothing to show. */
@Composable
private fun valueText(row: ExtRow): String? {
    val last = row.last ?: return null
    val value = last.value ?: return null
    val text = when (value) {
        is GpsState -> gpsText(value)
        is Double, is Float -> TripCsv.num((value as Number).toDouble(), (row.info.decimals ?: 2).coerceAtLeast(0))
        else -> value.toString()
    }
    return stringResource(R.string.sensor_value_updated, text, lastSeenText(last.updatedAtMs))
}

/** State with accuracy, or else speed. Never a position. */
@Composable
private fun gpsText(gps: GpsState): String {
    val accuracy = gps.accuracyM
    val speed = gps.speedMps
    return when {
        !gps.hasFix -> stringResource(R.string.ext_gps_waiting)
        accuracy != null -> stringResource(R.string.ext_gps_fix_accuracy, TripCsv.num(accuracy.toDouble(), 0))
        speed != null -> stringResource(R.string.ext_gps_fix_speed, TripCsv.num(speed.toDouble(), 1))
        else -> stringResource(R.string.ext_gps_fix)
    }
}
