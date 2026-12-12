package com.example.btvolume

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private val Mist = Color(0xFFEEF1F6)
private val Ink = Color(0xFF1B2233)
private val Slate = Color(0xFF6B7490)
private val Ultra = Color(0xFF3B4BDB)
private val Panel = Color(0xFF1B2233)
private val Curve = Color(0xFF8E99FF)

private val L20 = log10(20f)
private val L20K = log10(20000f)

private fun freqToX(f: Float, w: Float, pad: Float) = pad + (log10(f) - L20) / (L20K - L20) * (w - 2 * pad)
private fun xToFreq(x: Float, w: Float, pad: Float) = 10f.pow(L20 + ((x - pad) / (w - 2 * pad)) * (L20K - L20))
private fun gainToY(g: Float, h: Float, pad: Float) = pad + (1f - (g + 12f) / 24f) * (h - 2 * pad)
private fun yToGain(y: Float, h: Float, pad: Float) = 12f - ((y - pad) / (h - 2 * pad)) * 24f

private fun fmtFreq(f: Float) = if (f >= 1000f) "%.1f kHz".format(f / 1000f) else "${f.roundToInt()} Hz"

private val PRESETS = listOf(
    "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    "Bass" to floatArrayOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f),
    "Vocal" to floatArrayOf(-2f, -2f, -1f, 0f, 2f, 3f, 3f, 2f, 0f, -1f),
    "Treble" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f),
    "Online DSP" to floatArrayOf(1.5f, 1.5f, 1.5f, 2f, 2.5f, 2.5f, 3f, 4f, 4.5f, 1f)
)

@Composable
fun EqEditor(name: String, address: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val bands = remember { mutableStateListOf<Band>().apply { addAll(Store.getEq(ctx, address)) } }
    val initial = remember { Store.getEq(ctx, address) }
    val cancelled = remember { booleanArrayOf(false) }
    // Changes apply instantly so you can hear them while dragging.
    LaunchedEffect(Unit) {
        snapshotFlow { bands.toList() }.collectLatest { list ->
            delay(200)
            if (list != Store.getEq(ctx, address)) Store.setEq(ctx, address, list)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (!cancelled[0] && bands.toList() != Store.getEq(ctx, address)) Store.setEq(ctx, address, bands.toList())
        }
    }
    var sel by remember { mutableIntStateOf(4) }
    var dragging by remember { mutableStateOf<Int?>(null) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val padPx = with(LocalDensity.current) { 16.dp.toPx() }
    val hitPx = with(LocalDensity.current) { 40.dp.toPx() }
    val tm = rememberTextMeasurer()

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = try {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(EqJson.encode(bands.toList()).toByteArray()) } != null
            } catch (_: Throwable) { false }
            Toast.makeText(ctx, if (ok) "Exported" else "Export failed", Toast.LENGTH_SHORT).show()
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val parsed = try {
                ctx.contentResolver.openInputStream(uri)?.use { EqJson.decode(it.readBytes().decodeToString()) }
            } catch (_: Throwable) { null }
            if (parsed != null) {
                bands.clear(); bands.addAll(parsed)
                Toast.makeText(ctx, "Imported", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, "Invalid file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun limits(i: Int): Pair<Float, Float> {
        val lo = if (i == 0) 20f else bands[i - 1].freq * Store.MIN_RATIO
        val hi = if (i == bands.lastIndex) 20000f else bands[i + 1].freq / Store.MIN_RATIO
        return lo to hi
    }

    fun nearest(o: Offset): Int? {
        if (box.width == 0) return null
        val w = box.width.toFloat(); val h = box.height.toFloat()
        var best = -1; var bestD = Float.MAX_VALUE
        bands.forEachIndexed { i, b ->
            val dx = freqToX(b.freq, w, padPx) - o.x
            val dy = gainToY(b.gain, h, padPx) - o.y
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        return if (best >= 0 && bestD <= hitPx * hitPx) best else null
    }

    fun move(i: Int, pos: Offset) {
        val w = box.width.toFloat(); val h = box.height.toFloat()
        val (lo, hi) = limits(i)
        val f = minOf(maxOf(xToFreq(pos.x, w, padPx), lo), hi)
        val g = ((yToGain(pos.y, h, padPx) * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
        if (g != bands[i].gain) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        bands[i] = Band(f, g)
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Mist) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                Text("Equalizer", fontSize = 30.sp, fontWeight = FontWeight.Light, color = Ink)
                Text(name, color = Slate)
                Row {
                    TextButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("Import") }
                    TextButton(onClick = { exportLauncher.launch("equalizer.json") }) { Text("Export") }
                }
                Spacer(Modifier.height(8.dp))

                Canvas(
                    Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(24.dp)).background(Panel)
                        .onSizeChanged { box = it }
                        .pointerInput(Unit) { detectTapGestures { o -> nearest(o)?.let { sel = it } } }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { o -> dragging = nearest(o); dragging?.let { sel = it } },
                                onDrag = { change, _ -> change.consume(); dragging?.let { move(it, change.position) } },
                                onDragEnd = { dragging = null },
                                onDragCancel = { dragging = null }
                            )
                        }
                ) {
                    val w = this.size.width; val h = this.size.height
                    val grid = Color.White.copy(alpha = 0.10f)
                    val label = TextStyle(color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
                    listOf(-12f, -6f, 0f, 6f, 12f).forEach { g ->
                        val y = gainToY(g, h, padPx)
                        drawLine(if (g == 0f) Color.White.copy(alpha = 0.30f) else grid, Offset(0f, y), Offset(w, y), strokeWidth = if (g == 0f) 2f else 1f)
                        drawText(tm, "%+d".format(g.toInt()), Offset(6f, y - 26f), label)
                    }
                    listOf(100f to "100", 1000f to "1k", 10000f to "10k").forEach { (f, t) ->
                        val x = freqToX(f, w, padPx)
                        drawLine(grid, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                        drawText(tm, t, Offset(x + 6f, h - 34f), label)
                    }
                    val pts = bands.map { Offset(freqToX(it.freq, w, padPx), gainToY(it.gain, h, padPx)) }
                    val line = Path().apply {
                        moveTo(0f, pts.first().y)
                        lineTo(pts.first().x, pts.first().y)
                        for (i in 0 until pts.lastIndex) {
                            val mx = (pts[i].x + pts[i + 1].x) / 2f
                            cubicTo(mx, pts[i].y, mx, pts[i + 1].y, pts[i + 1].x, pts[i + 1].y)
                        }
                        lineTo(w, pts.last().y)
                    }
                    val fill = Path().apply { addPath(line); lineTo(w, h); lineTo(0f, h); close() }
                    drawPath(fill, Curve.copy(alpha = 0.12f))
                    drawPath(line, Curve, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    pts.forEachIndexed { i, p ->
                        if (i == sel) {
                            drawCircle(Curve.copy(alpha = 0.28f), 20.dp.toPx(), p)
                            drawCircle(Color.White, 8.dp.toPx(), p)
                        } else {
                            drawCircle(Color.White, 5.dp.toPx(), p)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Drag a point. Each point sets the gain up to its frequency. Changes apply instantly.", color = Slate, fontSize = 12.sp)

                Spacer(Modifier.height(16.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PRESETS.forEach { (label, gains) ->
                        OutlinedButton(
                            onClick = {
                                val f = Store.flat()
                                bands.clear(); bands.addAll(f.mapIndexed { i, b -> Band(b.freq, gains[i]) })
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) { Text(label) }
                    }
                }

                Spacer(Modifier.height(16.dp))
                val b = bands[sel]
                val (lo, hi) = limits(sel)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("Band ${sel + 1} frequency", color = Slate, fontSize = 13.sp)
                        Text(fmtFreq(b.freq), fontSize = 28.sp, fontWeight = FontWeight.Light, color = Ink)
                    }
                    Column {
                        Text("Gain", color = Slate, fontSize = 13.sp)
                        Text("%+.1f dB".format(b.gain), fontSize = 28.sp, fontWeight = FontWeight.Light, color = Ultra)
                    }
                }
                Slider(
                    value = b.gain,
                    onValueChange = {
                        if (it != b.gain) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        bands[sel] = b.copy(gain = it)
                    },
                    valueRange = -12f..12f,
                    steps = 47
                )
                Slider(
                    value = (log10(b.freq) - L20) / (L20K - L20),
                    onValueChange = { t ->
                        val f = 10f.pow(L20 + t * (L20K - L20))
                        bands[sel] = b.copy(freq = minOf(maxOf(f, lo), hi))
                    },
                    valueRange = 0f..1f
                )

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onClose) { Text("Done") }
                    TextButton(onClick = { cancelled[0] = true; Store.setEq(ctx, address, initial); onClose() }) { Text("Undo changes") }
                }
            }
        }
    }
}
