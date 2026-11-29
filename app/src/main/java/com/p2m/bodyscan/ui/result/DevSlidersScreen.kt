package com.p2m.bodyscan.ui.result

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.p2m.bodyscan.BuildConfig
import com.p2m.bodyscan.R
import com.p2m.bodyscan.avatar.AvatarParams
import com.p2m.bodyscan.avatar.AvatarViewer
import com.p2m.bodyscan.avatar.SampleFaceAsset
import com.p2m.bodyscan.avatar.SamplePeople
import com.p2m.bodyscan.measure.ColorPalette
import com.p2m.bodyscan.ui.theme.DesignTokens
import kotlin.math.roundToInt

/** Debug-only: tune every AvatarParams value live, load sample people and a sample face. */
@Composable
fun DevSlidersScreen(onClose: () -> Unit) {
    if (!BuildConfig.DEBUG) {
        Box(Modifier.fillMaxSize().background(DesignTokens.Background).safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.res_dev_not_available), color = DesignTokens.OnBackground)
                Button(onClick = onClose) { Text(stringResource(R.string.res_dev_close)) }
            }
        }
        return
    }

    var params by remember { mutableStateOf(AvatarParams()) }
    var sampleIndex by remember { mutableStateOf(0) }

    BoxWithConstraints(Modifier.fillMaxSize().background(DesignTokens.Background)) {
        val landscape = maxWidth > maxHeight
        val viewer: @Composable (Modifier) -> Unit = { m -> AvatarViewer(params, m) }
        val controls: @Composable (Modifier) -> Unit = { m ->
            Column(m.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp)) {
                DevHeader(
                    onClose = onClose,
                    onSamplePerson = {
                        val p = SamplePeople.all[sampleIndex % SamplePeople.all.size].params
                        sampleIndex++
                        params = p.copy(face = params.face)
                    },
                    onSampleFace = { params = params.copy(face = SampleFaceAsset.generate(512)) },
                    onClearFace = { params = params.copy(face = null) },
                    onReset = { params = AvatarParams(face = params.face) },
                )
                SectionTitle(stringResource(R.string.res_dev_section_body))
                ParamSlider(R.string.res_dev_height, params.heightCm, 140f, 210f) { params = params.copy(heightCm = it) }
                ParamSlider(R.string.res_dev_shoulders, params.shoulderWidthCm, 30f, 60f) { params = params.copy(shoulderWidthCm = it) }
                ParamSlider(R.string.res_dev_chest, params.chestCm, 70f, 140f) { params = params.copy(chestCm = it) }
                ParamSlider(R.string.res_dev_waist, params.waistCm, 55f, 140f) { params = params.copy(waistCm = it) }
                ParamSlider(R.string.res_dev_hips, params.hipCm, 70f, 140f) { params = params.copy(hipCm = it) }
                ParamSlider(R.string.res_dev_thigh, params.thighCm, 40f, 80f) { params = params.copy(thighCm = it) }
                ParamSlider(R.string.res_dev_arm, params.armLengthCm, 45f, 75f) { params = params.copy(armLengthCm = it) }
                ParamSlider(R.string.res_dev_leg, params.legLengthCm, 60f, 105f) { params = params.copy(legLengthCm = it) }
                ParamSlider(R.string.res_dev_torso, params.torsoLengthCm, 40f, 65f) { params = params.copy(torsoLengthCm = it) }
                ParamSlider(R.string.res_dev_mass, params.massFactor, 0.8f, 1.3f, decimals = 2) { params = params.copy(massFactor = it) }
                SectionTitle(stringResource(R.string.res_dev_section_colors))
                ColorEditor(R.string.res_dev_skin, params.colors.skin) { params = params.copy(colors = params.colors.copy(skin = it)) }
                ColorEditor(R.string.res_dev_hair, params.colors.hair) { params = params.copy(colors = params.colors.copy(hair = it)) }
                ColorEditor(R.string.res_dev_top, params.colors.top) { params = params.copy(colors = params.colors.copy(top = it)) }
                ColorEditor(R.string.res_dev_bottom, params.colors.bottom) { params = params.copy(colors = params.colors.copy(bottom = it)) }
            }
        }
        if (landscape) {
            Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                viewer(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                viewer(Modifier.weight(0.46f).fillMaxWidth())
                controls(Modifier.weight(0.54f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun DevHeader(
    onClose: () -> Unit, onSamplePerson: () -> Unit, onSampleFace: () -> Unit, onClearFace: () -> Unit, onReset: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.res_dev_title), style = MaterialTheme.typography.titleMedium, color = DesignTokens.OnBackground)
        TextButton(onClick = onClose) { Text(stringResource(R.string.res_dev_close), color = DesignTokens.Accent) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onSamplePerson, modifier = Modifier.weight(1f),
            colors = ButtonDefaults.buttonColors(containerColor = DesignTokens.Accent, contentColor = DesignTokens.Background),
        ) { Text(stringResource(R.string.res_dev_sample_person), style = MaterialTheme.typography.labelLarge) }
        Button(
            onClick = onSampleFace, modifier = Modifier.weight(1f),
            colors = ButtonDefaults.buttonColors(containerColor = DesignTokens.AccentDim, contentColor = DesignTokens.OnBackground),
        ) { Text(stringResource(R.string.res_dev_sample_face), style = MaterialTheme.typography.labelLarge) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onClearFace, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.res_dev_clear_face), color = DesignTokens.OnBackground)
        }
        OutlinedButton(onClick = onReset, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.res_dev_reset), color = DesignTokens.OnBackground)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = DesignTokens.Accent,
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
    )
}

@Composable
private fun ParamSlider(
    labelRes: Int, value: Float, min: Float, max: Float, decimals: Int = 0, onChange: (Float) -> Unit,
) {
    val text = if (decimals == 0) value.roundToInt().toString() else "%.${decimals}f".format(value)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(labelRes), style = MaterialTheme.typography.bodySmall, color = DesignTokens.OnBackgroundMuted)
            Text(text, style = MaterialTheme.typography.bodySmall, color = DesignTokens.OnBackground)
        }
        Slider(
            value = value.coerceIn(min, max), onValueChange = onChange, valueRange = min..max,
            colors = SliderDefaults.colors(thumbColor = DesignTokens.Accent, activeTrackColor = DesignTokens.Accent),
            modifier = Modifier.height(28.dp),
        )
    }
}

/** HSV editing of one ARGB colour; keeps its own HSV so the hue does not jump when saturation hits 0. */
@Composable
private fun ColorEditor(labelRes: Int, argb: Int, onChange: (Int) -> Unit) {
    var hsv by remember { mutableStateOf(toHsv(argb)) }
    LaunchedEffect(argb) {
        // External change (sample person loaded): resync. Our own edits round-trip to the same colour.
        if (AndroidColor.HSVToColor(hsv) != argb) hsv = toHsv(argb)
    }
    fun update(h: Float = hsv[0], s: Float = hsv[1], v: Float = hsv[2]) {
        hsv = floatArrayOf(h, s, v)
        onChange(AndroidColor.HSVToColor(hsv))
    }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(Color(argb)))
            Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium, color = DesignTokens.OnBackground)
        }
        ParamSlider(R.string.res_dev_hue, hsv[0], 0f, 360f) { update(h = it) }
        ParamSlider(R.string.res_dev_saturation, hsv[1], 0f, 1f, decimals = 2) { update(s = it) }
        ParamSlider(R.string.res_dev_value, hsv[2], 0f, 1f, decimals = 2) { update(v = it) }
    }
}

private fun toHsv(argb: Int): FloatArray = FloatArray(3).also { AndroidColor.colorToHSV(argb, it) }
