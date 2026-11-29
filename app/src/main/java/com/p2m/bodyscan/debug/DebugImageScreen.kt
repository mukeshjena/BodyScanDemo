package com.p2m.bodyscan.debug

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.p2m.bodyscan.R
import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.measure.MeasurementEngine
import com.p2m.bodyscan.ui.theme.DesignTokens
import com.p2m.bodyscan.vision.CategoryBuilder
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class DebugImageViewModel @Inject constructor(
    @ApplicationContext context: Context,
    measure: MeasurementEngine,
) : ViewModel() {
    private val runner = ImageScanRunner(context, measure)
    val images: List<String> = runner.listImages().let { all ->
        val set = all.toSet()
        all.filter { n ->
            val p = ImageScanRunner.personPrefix(n)
            (p != null && (n == "${p}front.jpg" || !set.contains("${p}front.jpg"))) || n == "suit_front.jpg"
        }
    }
    private val _result = MutableStateFlow<ImageScanResult?>(null)
    val result: StateFlow<ImageScanResult?> = _result
    private val _overlay = MutableStateFlow<Bitmap?>(null)
    val overlay: StateFlow<Bitmap?> = _overlay
    private val _loading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _loading

    fun run(name: String, heightCm: Float, weightKg: Float, gender: Float = 1f) {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            try {
                val r = withContext(Dispatchers.Default) { runner.run(name, heightCm, weightKg, gender) }
                _overlay.value = r.frame?.category?.let { overlayBitmap(it.width, it.height, it.category) }
                if (com.p2m.bodyscan.BuildConfig.DEBUG) r.outcome?.result?.let { o -> val m = o.measurements; android.util.Log.i("DBGSCAN", "$name H=${m.heightCm} sh=${m.shoulderWidth} chest=${m.chest} waist=${m.waist} hip=${m.hip} thigh=${m.thigh} inseam=${m.inseam} arm=${m.armLength} conf=${m.confidence} top=${Integer.toHexString(o.colors.top)} bottom=${Integer.toHexString(o.colors.bottom)} skin=${Integer.toHexString(o.colors.skin)} hair=${Integer.toHexString(o.colors.hair)} shirt=${o.colors.shirt?.let { Integer.toHexString(it) }} tie=${o.colors.tie?.let { Integer.toHexString(it) }} sleeves=${o.colors.longSleeves} shoes=${o.colors.shoes?.let { Integer.toHexString(it) }}") }
                if (com.p2m.bodyscan.BuildConfig.DEBUG) r.error?.let { android.util.Log.i("DBGSCAN", "$name ERR $it") }
                _result.value = r
            } finally {
                _loading.value = false
            }
        }
    }

    private fun overlayBitmap(w: Int, h: Int, cat: ByteArray): Bitmap {
        val px = IntArray(w * h)
        for (i in px.indices) {
            px[i] = when (cat[i]) {
                CategoryBuilder.HAIR -> 0x99663300.toInt()
                CategoryBuilder.SKIN -> 0x99FF66CC.toInt()
                CategoryBuilder.FACE -> 0x99FF9900.toInt()
                CategoryBuilder.CLOTHES -> 0x990066FF.toInt()
                CategoryBuilder.OTHER -> 0x66888888.toInt()
                else -> 0
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}

/** Debug-only: run the pipeline on bundled test photos and show mask / category overlay plus the numbers. */
@Composable
fun DebugImageScreen(onClose: () -> Unit, onViewAvatar: (ScanOutcome) -> Unit, vm: DebugImageViewModel = hiltViewModel()) {
    val result by vm.result.collectAsState()
    val overlay by vm.overlay.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    var height by remember { mutableStateOf(170f) }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.dbg_title), style = MaterialTheme.typography.titleLarge)
        if (vm.images.isEmpty()) Text(stringResource(R.string.dbg_no_images), color = DesignTokens.Warning)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.images.forEach { n ->
                OutlinedButton(
                    enabled = !isLoading,
                    onClick = { vm.run(n, heightFor(n, height), weightFor(n), genderFor(n)) },
                ) { Text(n.substringBeforeLast('.')) }
            }
        }
        if (isLoading) {
            Surface(
                color = DesignTokens.Surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, DesignTokens.Hairline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = DesignTokens.Accent, strokeWidth = 2.5.dp)
                    Text(stringResource(R.string.dbg_loading), color = DesignTokens.OnBackground, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        result?.let { r ->
            Box(Modifier.fillMaxWidth().aspectRatio(r.bitmap.width.toFloat() / r.bitmap.height)) {
                Image(r.bitmap.asImageBitmap(), null, Modifier.fillMaxSize())
                overlay?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                r.frame?.let { f ->
                    Canvas(Modifier.fillMaxSize()) {
                        f.pose.image.forEach {
                            if (it.visibility > 0.5f) drawCircle(Color.Green, 4f, Offset(it.x * size.width, it.y * size.height))
                        }
                    }
                }
            }
            r.error?.let { Text(it, color = DesignTokens.Error) }
            r.outcome?.let { o ->
                val m = o.result.measurements
                Text(
                    "H ${m.heightCm.fmt()}  shoulder ${m.shoulderWidth.fmt()}  chest ${m.chest.fmt()}  " +
                        "waist ${m.waist.fmt()}  hip ${m.hip.fmt()}  thigh ${m.thigh.fmt()}  " +
                        "inseam ${m.inseam.fmt()}  arm ${m.armLength.fmt()}  conf ${"%.2f".format(m.confidence)}",
                )
                val c = o.result.colors
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(c.skin, c.hair, c.top, c.bottom).forEach {
                        Box(Modifier.padding(2.dp).aspectRatio(1f).weight(1f).background(Color(it)))
                    }
                }
                o.face?.let { fa ->
                    val fb = remember(fa) { Bitmap.createBitmap(fa.textureArgb, fa.textureSize, fa.textureSize, Bitmap.Config.ARGB_8888) }
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.Gray)) { Image(fb.asImageBitmap(), null, Modifier.fillMaxSize()) }
                }
                Button(enabled = !isLoading, onClick = { onViewAvatar(o) }) { Text(stringResource(R.string.dbg_view_avatar)) }
            }
        }
        OutlinedButton(onClick = onClose) { Text(stringResource(R.string.app_back)) }
    }
}

private fun Float.fmt() = "%.1f".format(this)

/** Reference dimensions and gender for bundled sample photo sets. */
private fun weightFor(name: String) = when (ImageScanRunner.personPrefix(name)) {
    "p2_" -> 68f
    "p3_" -> 100f
    "gem1_blonde_" -> 56f
    "gem2_muscular_" -> 84f
    "gem3_glasses_" -> 68f
    "gem4_heavy_" -> 125f
    "gem5_redtee_" -> 60f
    "gem6_skirt_" -> 53f
    else -> 74f
}

private fun heightFor(name: String, default: Float) = when (ImageScanRunner.personPrefix(name)) {
    "p3_" -> 175f
    "gem1_blonde_" -> 168f
    "gem2_muscular_" -> 180f
    "gem3_glasses_" -> 176f
    "gem4_heavy_" -> 175f
    "gem5_redtee_" -> 166f
    "gem6_skirt_" -> 167f
    else -> default
}

private fun genderFor(name: String) = when (ImageScanRunner.personPrefix(name)) {
    "gem1_blonde_", "gem5_redtee_", "gem6_skirt_" -> 0f
    else -> 1f
}

