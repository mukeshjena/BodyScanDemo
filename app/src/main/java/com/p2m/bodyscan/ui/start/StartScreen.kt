package com.p2m.bodyscan.ui.start

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.p2m.bodyscan.R
import com.p2m.bodyscan.core.ScanRequest
import com.p2m.bodyscan.ui.theme.DesignTokens

/** Pure validation so it can be unit-tested. */
object StartValidation {
    const val MIN_HEIGHT = 100f
    const val MAX_HEIGHT = 220f
    const val MIN_WEIGHT = 30f
    const val MAX_WEIGHT = 200f

    fun parseHeight(text: String): Float? =
        text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }

    fun parseWeight(text: String): Float? =
        text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it in MIN_WEIGHT..MAX_WEIGHT }
}

@Composable
fun StartScreen(
    onStart: (ScanRequest) -> Unit,
    useFrontCamera: Boolean = true,
    onCameraChange: (Boolean) -> Unit = {},
    onOpenDevSliders: (() -> Unit)? = null,
    onOpenImageTest: (() -> Unit)? = null,
) {
    var height by rememberSaveable { mutableStateOf("170") }
    var weight by rememberSaveable { mutableStateOf("65") }
    var includeFace by rememberSaveable { mutableStateOf(true) }
    var male by rememberSaveable { mutableStateOf(true) }
    val h = StartValidation.parseHeight(height)
    val w = StartValidation.parseWeight(weight)

    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.size(80.dp).background(DesignTokens.SurfaceHigh, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.AccessibilityNew, null, tint = DesignTokens.Accent, modifier = Modifier.size(46.dp))
            }
            Text(stringResource(R.string.start_title), style = MaterialTheme.typography.headlineLarge)
            Text(
                stringResource(R.string.start_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = DesignTokens.OnBackgroundMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = height, onValueChange = { height = it.take(6) },
                    label = { Text(stringResource(R.string.start_height)) },
                    isError = h == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = weight, onValueChange = { weight = it.take(6) },
                    label = { Text(stringResource(R.string.start_weight)) },
                    isError = w == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            if (h == null) Text(stringResource(R.string.start_invalid_height), color = DesignTokens.Error,
                style = MaterialTheme.typography.bodySmall)
            if (w == null) Text(stringResource(R.string.start_invalid_weight), color = DesignTokens.Error,
                style = MaterialTheme.typography.bodySmall)

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.start_include_face), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.start_face_note),
                        style = MaterialTheme.typography.bodySmall, color = DesignTokens.OnBackgroundMuted,
                    )
                }
                Switch(checked = includeFace, onCheckedChange = { includeFace = it })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(selected = male, onClick = { male = true }, label = { Text(stringResource(R.string.start_gender_male)) })
                FilterChip(selected = !male, onClick = { male = false }, label = { Text(stringResource(R.string.start_gender_female)) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(
                    selected = useFrontCamera, onClick = { onCameraChange(true) },
                    label = { Text(stringResource(R.string.start_camera_front)) },
                )
                FilterChip(
                    selected = !useFrontCamera, onClick = { onCameraChange(false) },
                    label = { Text(stringResource(R.string.start_camera_back)) },
                )
            }
            Button(
                onClick = { onStart(ScanRequest(h ?: 170f, w ?: 65f, includeFace, if (male) 1f else 0f)) },
                enabled = h != null && w != null,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(),
            ) { Text(stringResource(R.string.start_button), style = MaterialTheme.typography.titleMedium) }
            Text(
                stringResource(R.string.start_stand_note),
                style = MaterialTheme.typography.bodyMedium, color = DesignTokens.OnBackgroundMuted,
                textAlign = TextAlign.Center,
            )
            if (onOpenImageTest != null) {
                TextButton(onClick = onOpenImageTest) { Text(stringResource(R.string.start_test_image)) }
            }
            if (onOpenDevSliders != null) {
                TextButton(onClick = onOpenDevSliders) { Text(stringResource(R.string.start_dev_sliders)) }
            }
        }
    }
}
