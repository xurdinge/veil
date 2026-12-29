package app.veil.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import app.veil.R
import app.veil.browser.UiRequest
import app.veil.core.tr
import app.veil.ui.theme.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale

/** Web date/time prompts use the same palette, surfaces and protection as other app dialogs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun StyledDateTimePicker(request: UiRequest.DateTime,answer: (String?) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    fun reply(value: String?) { keyboard?.hide(); answer(value) }
    val initialDate = remember(request.id) { runCatching { LocalDate.parse(request.initial.orEmpty().substringBefore('T')) }.getOrDefault(LocalDate.now()) }
    val initialTime = remember(request.id) { runCatching { LocalTime.parse(request.initial.orEmpty().substringAfter('T')) }.getOrDefault(LocalTime.now()) }
    val lower = remember(request.id) { runCatching { LocalDate.parse(request.min.orEmpty().substringBefore('T')) }.getOrNull() }
    val upper = remember(request.id) { runCatching { LocalDate.parse(request.max.orEmpty().substringBefore('T')) }.getOrNull() }
    val compact = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 480.dp }
    val selectable = remember(lower,upper) { object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long): Boolean {
            val day = java.time.Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
            return (lower == null || day >= lower) && (upper == null || day <= upper)
        }
    } }
    val date = rememberDatePickerState(initialSelectedDateMillis = initialDate.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        yearRange = 1..9999,initialDisplayMode = if (compact) DisplayMode.Input else DisplayMode.Picker,selectableDates = selectable)
    val time = rememberTimePickerState(initialTime.hour,initialTime.minute,is24Hour = true)
    var pickingTime by remember(request.id) { mutableStateOf(request.kind == app.veil.browser.DateKind.TIME) }
    var selectedDate by remember(request.id) { mutableStateOf(initialDate) }
    val chosenTime = LocalTime.of(time.hour,time.minute)
    val withinTimeRange = if (request.kind == app.veil.browser.DateKind.TIME) {
        val minimum = runCatching { LocalTime.parse(request.min.orEmpty()) }.getOrNull()
        val maximum = runCatching { LocalTime.parse(request.max.orEmpty()) }.getOrNull()
        if (minimum != null && maximum != null && minimum > maximum) chosenTime >= minimum || chosenTime <= maximum
        else (minimum == null || chosenTime >= minimum) && (maximum == null || chosenTime <= maximum)
    } else {
        val value = LocalDateTime.of(selectedDate,chosenTime)
        val minimum = runCatching { LocalDateTime.parse(request.min.orEmpty()) }.getOrNull()
        val maximum = runCatching { LocalDateTime.parse(request.max.orEmpty()) }.getOrNull()
        (minimum == null || value >= minimum) && (maximum == null || value <= maximum)
    }
    VeilAlertDialog(onDismissRequest = { reply(null) },wide = true,text = {
        if (pickingTime) TimePicker(time,layoutType = if (compact) TimePickerLayoutType.Horizontal else TimePickerLayoutType.Vertical,
            colors = TimePickerDefaults.colors(containerColor = Color.Transparent,
                clockDialColor = if (S.current.material.glass) C.c.surface.copy(alpha = .16f) else C.c.pill,
                timeSelectorSelectedContainerColor = if (S.current.eink) C.c.accent else C.c.accent.copy(alpha = .14f),
                timeSelectorUnselectedContainerColor = Color.Transparent,
                timeSelectorSelectedContentColor = selectionTextColor(true),timeSelectorUnselectedContentColor = C.c.text))
        else DatePicker(date,title = null,headline = null,showModeToggle = false,colors = DatePickerDefaults.colors(containerColor = Color.Transparent))
    },confirmButton = {
        VeilTextButton(enabled = if (pickingTime) withinTimeRange else date.selectedDateMillis?.let(selectable::isSelectableDate) == true,onClick = {
            if (pickingTime) {
                val value = String.format(Locale.ROOT,"%02d:%02d",time.hour,time.minute)
                reply(if (request.kind == app.veil.browser.DateKind.TIME) value else "$selectedDate"+"T"+value)
            } else {
                val day = java.time.Instant.ofEpochMilli(date.selectedDateMillis!!).atZone(ZoneOffset.UTC).toLocalDate()
                if (request.kind == app.veil.browser.DateKind.DATE) reply(day.toString()) else { keyboard?.hide(); selectedDate = day; pickingTime = true }
            }
        }) { Text(tr(R.string.ui_ok)) }
    },dismissButton = { VeilTextButton(onClick = { reply(null) }) { Text(tr(R.string.ui_cancel)) } })
}
