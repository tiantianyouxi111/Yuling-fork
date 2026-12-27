package top.izuna.yuling

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Cold-start hand-off animation for folia-xinxin, matching the light-blue
 * four-block F icon.
 *
 * Seven rainbow-colored pointer cursors (red, orange, yellow, green, cyan,
 * blue, violet) collaborate on one light-blue canvas:
 *  - five of them sketch the word "folia" (f/o/l/i/a) in colored strokes;
 *  - the yellow cursor writes upstream's enter-app subtitle
 *    "每一首歌，都有落脚的地方。" and underlines it;
 *  - the cyan cursor writes upstream's three intro points line by line
 *    (本地与在线曲库… / 逐字歌词… / 队列可回溯…), with a colored bullet per line.
 *
 * When all writing is done the seven cursors stream into one point above the
 * rainbow "进入 app" button, merge into a single rainbow-gradient cursor, glide
 * down, press the button, and an iris opens from the click point to reveal the
 * already-composed home screen underneath.
 *
 * Everything is one Canvas pass with vector strokes, a handful of pointer
 * shapes and six cached text layouts; no blur layers, no bitmaps, no bitmap
 * allocation in the frame loop. The system animator scale is respected;
 * tapping after 300ms fast-forwards the rest.
 */
private const val SplashMs = 3040f

// Design space, anchored on the center of the "folia" word: 390 x 844 phones
// map 1:1, narrower/shorter screens scale uniformly around that anchor.
private const val DesignCenterX = 195f
private const val DesignCenterY = 322f
private const val Asc = 108f
private const val BaseY = DesignCenterY + Asc / 2f   // 376
private const val TopY = BaseY - Asc                 // 268
private const val WordLeft = 50.5f                    // (390 - (264 + 12 + 13)) / 2
private const val WordWidth = 264f
private const val PeriodSize = 13f
private const val PeriodGap = 12f
private const val Marker = 15f                        // brush width
private const val CursorH = 36f
private const val SmallCursorH = 30f
private const val RainbowCursorH = 46f

private const val IntroBaselineY = 438f
private const val BulletTopY = 486f
private const val BulletStepY = 32f
private const val FootNoteY = 762f
private const val ButtonTopY = 680f
private const val ButtonH = 54f
private const val ButtonW = 238f
private const val ClickDesignX = 264f
private const val ClickDesignY = 690f
private const val MergeDesignX = 195f
private const val MergeDesignY = 626f

private const val IntroWriteStartMs = 620f
private const val IntroWriteDurMs = 500f
private const val IntroWriteEndMs = IntroWriteStartMs + IntroWriteDurMs   // 1120
private const val Row0StartMs = 760f
private const val Row0DurMs = 260f
private const val RowMoveMs = 50f
private const val Row1StartMs = Row0StartMs + Row0DurMs + RowMoveMs      // 1070
private const val Row1DurMs = 240f
private const val Row2StartMs = Row1StartMs + Row1DurMs + RowMoveMs      // 1360
private const val Row2DurMs = 300f
private const val RowsEndMs = Row2StartMs + Row2DurMs                    // 1660
private const val FootnoteStartMs = 1560f
private const val FootnoteDurMs = 180f

private const val MergeStartMs = 1800f
private const val RainbowPopMs = 2125f
private const val RainbowGlideMs = 2230f
private const val GlideEndMs = 2390f
private const val PressInMs = 2405f
private const val PressOutMs = 2455f
private const val RippleMs = 2435f
private const val RevealStartMs = 2470f
private const val RevealDurMs = 500f

private val ColorF = Color(0xFFFF4D4F)   // red
private val ColorO = Color(0xFFFF8A1F)   // orange
private val ColorY = Color(0xFFFFC21A)   // yellow — intro cursor
private val ColorL = Color(0xFF20B96B)   // green
private val ColorC = Color(0xFF12C5D8)   // cyan — usage chips cursor
private val ColorI = Color(0xFF2F7BFF)   // blue
private val ColorA = Color(0xFF7C4DFF)   // violet

private val RainbowColors = listOf(ColorF, ColorO, ColorY, ColorL, ColorC, ColorI, ColorA)
private val SplashNavy = Color(0xFF18294D)
private val ButtonInk = Color(0xFF14254F)
private val CursorShadow = Color(0xFF0E3468)

private val DrawEase = CubicBezierEasing(0.32f, 0.0f, 0.22f, 1.0f)
private val EnterEase = CubicBezierEasing(0.20f, 0.72f, 0.30f, 1.0f)
private val RevealEase = CubicBezierEasing(0.65f, 0.0f, 0.35f, 1.0f)

// Intro copy is taken verbatim from upstream Yuling's enter-app screen (folia-xinxin 0.5.86).
private const val IntroText = "每一首歌，都有落脚的地方。"
private val BulletTexts = arrayOf(
    "本地与在线曲库，收在同一个书架",
    "逐字歌词，跟着你唱到哪里",
    "队列可回溯，下载可批量，听歌有统计",
)
private val BulletAccents = arrayOf(ColorL, ColorI, ColorA)
private const val FootNoteText = "没有网络，岛上也有歌。"
private const val EnterText = "进入 app"

private fun clamp01(v: Float) = v.coerceIn(0f, 1f)
private fun smooth01(v: Float): Float { val c = clamp01(v); return c * c * (3f - 2f * c) }
private fun easeOutCubic(v: Float): Float { val c = clamp01(v); val d = 1f - c; return 1f - d * d * d }
private fun easeOutBack(v: Float): Float {
    val c = clamp01(v)
    val t = c - 1f
    return 1f + 2.2f * t * t * t + 1.2f * t * t
}
private fun mapX(designX: Float, cx: Float, wordPx: Float) = cx + (designX - DesignCenterX) * wordPx
private fun mapY(designY: Float, cy: Float, wordPx: Float) = cy + (designY - DesignCenterY) * wordPx

private data class Pt(val x: Float, val y: Float)

private class SampledPath(val xs: FloatArray, val ys: FloatArray, val cum: FloatArray, val length: Float) {
    val startPoint: Pt get() = Pt(xs[0], ys[0])
    val endPoint: Pt get() = Pt(xs[xs.size - 1], ys[ys.size - 1])

    fun pointAt(u: Float): Pt {
        val target = clamp01(u) * length
        var lo = 0
        var hi = xs.size - 1
        while (lo < hi - 1) {
            val mid = (lo + hi) ushr 1
            if (cum[mid] < target) lo = mid else hi = mid
        }
        val span = cum[hi] - cum[lo]
        val f = if (span > 0f) ((target - cum[lo]) / span).coerceIn(0f, 1f) else 0f
        return Pt(xs[lo] + (xs[hi] - xs[lo]) * f, ys[lo] + (ys[hi] - ys[lo]) * f)
    }

    fun partialPath(u: Float): Path {
        val target = clamp01(u) * length
        val path = Path()
        path.moveTo(xs[0], ys[0])
        for (i in 1 until xs.size) {
            if (cum[i] >= target) {
                val span = cum[i] - cum[i - 1]
                val f = if (span > 0f) ((target - cum[i - 1]) / span).coerceIn(0f, 1f) else 0f
                path.lineTo(xs[i - 1] + (xs[i] - xs[i - 1]) * f, ys[i - 1] + (ys[i] - ys[i - 1]) * f)
                break
            }
            path.lineTo(xs[i], ys[i])
        }
        return path
    }
}

private class SampledBuilder(private val ox: Float, private val oy: Float) {
    private val xs = ArrayList<Float>()
    private val ys = ArrayList<Float>()

    private fun add(x: Float, y: Float) { xs.add(ox + x); ys.add(oy + y) }

    fun moveTo(x: Float, y: Float) { add(x, y) }

    fun lineTo(x: Float, y: Float) {
        val x0 = xs[xs.size - 1] - ox
        val y0 = ys[ys.size - 1] - oy
        for (i in 1..18) {
            val t = i / 18f
            add(x0 + (x - x0) * t, y0 + (y - y0) * t)
        }
    }

    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        val x0 = xs[xs.size - 1] - ox
        val y0 = ys[ys.size - 1] - oy
        for (i in 1..42) {
            val t = i / 42f
            val v = 1f - t
            val a = v * v * v
            val b = 3f * v * v * t
            val c = 3f * v * t * t
            val d = t * t * t
            add(a * x0 + b * x1 + c * x2 + d * x3, a * y0 + b * y1 + c * y2 + d * y3)
        }
    }

    fun oval(cx: Float, cy: Float, rx: Float, ry: Float) {
        val k = 0.5522848f
        moveTo(cx, cy - ry)
        cubicTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
        cubicTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
        cubicTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
        cubicTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
    }

    fun build(): SampledPath {
        val n = xs.size
        val xsArr = FloatArray(n) { xs[it] }
        val ysArr = FloatArray(n) { ys[it] }
        val cum = FloatArray(n)
        var total = 0f
        for (i in 1 until n) {
            total += hypot(xsArr[i] - xsArr[i - 1], ysArr[i] - ysArr[i - 1])
            cum[i] = total
        }
        return SampledPath(xsArr, ysArr, cum, total)
    }
}

private fun sampled(ox: Float, oy: Float, block: SampledBuilder.() -> Unit): SampledPath =
    SampledBuilder(ox, oy).apply(block).build()

private sealed class Step(val dur: Float)
private class PathStep(dur: Float, val path: SampledPath) : Step(dur)
private class MoveStep(dur: Float) : Step(dur)
private class DotStep(dur: Float, val center: Pt, val radius: Float) : Step(dur)

private sealed class Item {
    abstract val startMs: Float
    abstract val endMs: Float
    abstract val dur: Float
}

private class PathItem(override val startMs: Float, override val endMs: Float, val path: SampledPath) : Item() {
    override val dur: Float get() = endMs - startMs
}

private class MoveItem(override val startMs: Float, override val endMs: Float) : Item() {
    override val dur: Float get() = endMs - startMs
}

private class DotItem(
    override val startMs: Float, override val endMs: Float, val center: Pt, val radius: Float,
) : Item() {
    override val dur: Float get() = endMs - startMs
}

private class WordLetter(
    val ch: String,
    val color: Color,
    val startMs: Float,
    val items: List<Item>,
    val entryFrom: Pt,
) {
    val endMs: Float get() = items.last().endMs
    val firstPoint: Pt get() = when (val item = items.first()) {
        is PathItem -> item.path.startPoint
        is DotItem -> item.center
        else -> Pt(0f, 0f)
    }
    val lastPoint: Pt get() = items.asReversed().firstNotNullOfOrNull {
        when (it) {
            is PathItem -> it.path.endPoint
            is DotItem -> it.center
            else -> null
        }
    } ?: Pt(0f, 0f)
}

private fun chainSteps(startMs: Float, steps: List<Step>): List<Item> {
    var cursor = startMs
    return steps.map { step ->
        val begin = cursor
        cursor += step.dur
        when (step) {
            is PathStep -> PathItem(begin, cursor, step.path)
            is MoveStep -> MoveItem(begin, cursor)
            is DotStep -> DotItem(begin, cursor, step.center, step.radius)
        }
    }
}

private fun makeLetter(
    ch: String, x: Float, color: Color, startMs: Float,
    entryRel: Pt,
    steps: (Float, Float) -> List<Step>,
): WordLetter {
    val ox = WordLeft + x
    val oy = TopY
    return WordLetter(
        ch = ch, color = color, startMs = startMs,
        items = chainSteps(startMs, steps(ox, oy)),
        entryFrom = Pt(ox + entryRel.x, oy + entryRel.y),
    )
}

private val WordLetters: List<WordLetter> = buildList {
    add(makeLetter("f", 0f, ColorF, 190f, Pt(-96f, -52f)) { ox, oy ->
        listOf(
            PathStep(520f, sampled(ox, oy) { moveTo(41f, 16f); cubicTo(33f, 2f, 13f, 3f, 13f, 22f); lineTo(13f, 105f) }),
            MoveStep(55f),
            PathStep(175f, sampled(ox, oy) { moveTo(1f, 56f); lineTo(41f, 56f) }),
        )
    })
    add(makeLetter("o", 60f, ColorO, 215f, Pt(8f, -138f)) { ox, oy ->
        listOf(PathStep(620f, sampled(ox, oy) { oval(29f, 75f, 25.5f, 31.5f) }))
    })
    add(makeLetter("l", 132f, ColorL, 245f, Pt(46f, -128f)) { ox, oy ->
        listOf(PathStep(440f, sampled(ox, oy) { moveTo(11f, 3f); lineTo(11f, 105f) }))
    })
    add(makeLetter("i", 168f, ColorI, 265f, Pt(128f, -104f)) { ox, oy ->
        listOf(
            PathStep(370f, sampled(ox, oy) { moveTo(12f, 50f); lineTo(12f, 105f) }),
            MoveStep(50f),
            DotStep(145f, Pt(ox + 12f, oy + 22f), 8.5f),
        )
    })
    add(makeLetter("a", 206f, ColorA, 295f, Pt(185.5f, 20f)) { ox, oy ->
        listOf(
            PathStep(480f, sampled(ox, oy) { oval(21f, 75f, 19.5f, 31.5f) }),
            MoveStep(55f),
            PathStep(230f, sampled(ox, oy) { moveTo(43f, 46f); lineTo(43f, 105f) }),
        )
    })
}

private data class CursorFrame(
    val x: Float, val y: Float, val alpha: Float, val scale: Float, val rotation: Float,
)

private fun nextPointAfter(letter: WordLetter, moveIndex: Int): Pt {
    for (i in moveIndex + 1 until letter.items.size) {
        when (val item = letter.items[i]) {
            is PathItem -> return item.path.startPoint
            is DotItem -> return item.center
            is MoveItem -> {}
        }
    }
    return letter.lastPoint
}

private fun evalCursor(letter: WordLetter, t: Float): CursorFrame {
    val entryMs = letter.startMs
    if (t < entryMs) {
        val raw = clamp01(t / entryMs)
        val u = EnterEase.transform(raw)
        val target = letter.firstPoint
        val from = letter.entryFrom
        val mid = Pt(
            (from.x + target.x) * 0.5f + if (letter.ch == "o") -18f else 12f,
            (from.y + target.y) * 0.5f + if (letter.ch == "a") 16f else -8f,
        )
        val v = 1f - u
        return CursorFrame(
            x = v * v * from.x + 2f * v * u * mid.x + u * u * target.x,
            y = v * v * from.y + 2f * v * u * mid.y + u * u * target.y,
            alpha = smooth01(t / 80f),
            scale = 1f,
            rotation = -10f * (1f - u),
        )
    }
    if (t <= letter.endMs) {
        var prev: Pt? = null
        letter.items.forEachIndexed { index, item ->
            if (t >= item.startMs) {
                val p = clamp01((t - item.startMs) / item.dur)
                when (item) {
                    is PathItem -> {
                        if (p <= 1f) {
                            val pt = item.path.pointAt(DrawEase.transform(p))
                            return CursorFrame(pt.x, pt.y, 1f, 1f, 0f)
                        }
                        prev = item.path.endPoint
                    }
                    is MoveItem -> {
                        val from = prev ?: letter.firstPoint
                        val to = nextPointAfter(letter, index)
                        val u = DrawEase.transform(p)
                        return CursorFrame(
                            from.x + (to.x - from.x) * u,
                            from.y + (to.y - from.y) * u,
                            1f, 1f, 0f,
                        )
                    }
                    is DotItem -> {
                        val press = sin(p * PI.toFloat())
                        return CursorFrame(item.center.x, item.center.y, 1f, 1f - 0.16f * press, 0f)
                    }
                }
            }
        }
    }
    // Stay beside the finished letter with a tiny hover bob until the merge.
    val bob = sin((t - letter.endMs) / 360f) * 1.6f
    val lp = letter.lastPoint
    return CursorFrame(lp.x, lp.y + bob, 1f, 1f, 0f)
}

private fun cursorPointerPath(height: Float): Path = Path().apply {
    moveTo(0f, 0f)
    lineTo(0f, 0.82f * height)
    lineTo(0.20f * height, 0.635f * height)
    lineTo(0.36f * height, 0.97f * height)
    lineTo(0.50f * height, 0.915f * height)
    lineTo(0.325f * height, 0.58f * height)
    lineTo(0.58f * height, 0.58f * height)
    close()
}

private val WordCursorPath = cursorPointerPath(CursorH)
private val SmallCursorPath = cursorPointerPath(SmallCursorH)
private val RainbowCursorPath = cursorPointerPath(RainbowCursorH)
private val RainbowPointerBrush = Brush.linearGradient(
    colors = RainbowColors,
    start = Offset(0f, 0f),
    end = Offset(0.58f * RainbowCursorH, 0f),
)

/**
 * One pointer shape. [pxScale] converts design units into screen pixels; word
 * cursors are already inside the word transform and pass 1f.
 */
private fun DrawScope.drawPointer(
    tipX: Float,
    tipY: Float,
    path: Path,
    height: Float,
    fill: Color,
    scale: Float,
    rotation: Float,
    alpha: Float,
    pxScale: Float,
    brush: Brush? = null,
) {
    if (alpha <= 0.001f) return
    val shadow = CursorShadow.copy(alpha = 0.20f * alpha)
    withTransform({
        translate(tipX, tipY)
        rotate(rotation, pivot = Offset.Zero)
        val k = pxScale * scale
        scale(k, k, pivot = Offset.Zero)
    }) {
        withTransform({ translate(height * 0.045f, height * 0.10f) }) {
            drawPath(path, shadow)
        }
        val white = Color.White.copy(alpha = alpha)
        drawPath(
            path, white,
            style = Stroke(width = height * 0.135f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        if (brush != null) {
            drawPath(path, brush, alpha = alpha)
        } else {
            drawPath(path, fill.copy(alpha = alpha))
        }
        drawPath(
            path, white,
            style = Stroke(width = height * 0.045f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

private data class ConfettiDot(
    val x: Float, val y: Float, val dx: Float, val dy: Float, val color: Color, val radius: Float,
)

private val WordConfetti = arrayOf(
    ConfettiDot(WordLeft + 20f, TopY + 30f, -28f, -44f, ColorF, 4f),
    ConfettiDot(WordLeft + 105f, TopY - 6f, 6f, -52f, ColorO, 4.5f),
    ConfettiDot(WordLeft + 160f, TopY + 60f, -22f, 38f, ColorL, 3.5f),
    ConfettiDot(WordLeft + 228f, TopY + 8f, 26f, -40f, ColorI, 4f),
    ConfettiDot(WordLeft + 282f, BaseY - 40f, 42f, -18f, ColorA, 4.5f),
)

private class BulletMetrics(
    val layout: TextLayoutResult,
    val accent: Color,
    val textX: Float,
    val dotX: Float,
    val dotR: Float,
    val width: Float,
    val centerY: Float,
)

private class SplashMetrics(
    val width: Float,
    val height: Float,
    val wordPx: Float,
    val cx: Float,
    val cy: Float,
    val introLayout: TextLayoutResult,
    val introW: Float,
    val introX: Float,
    val introBaselineY: Float,
    val introTopY: Float,
    val introMidY: Float,
    val bulletRows: List<BulletMetrics>,
    val footnoteLayout: TextLayoutResult,
    val footnoteW: Float,
    val footnoteY: Float,
    val enterLayout: TextLayoutResult,
    val enterW: Float,
    val buttonLeft: Float,
    val buttonTop: Float,
    val buttonWidth: Float,
    val buttonHeight: Float,
    val buttonRadius: Float,
    val buttonCx: Float,
    val buttonCy: Float,
    val click: Offset,
    val mergePoint: Offset,
)

private fun buildSplashMetrics(
    measurer: TextMeasurer,
    width: Float,
    height: Float,
    wordPx: Float,
): SplashMetrics {
    val px = wordPx
    val cx = width * 0.5f
    val cy = height * 0.39f
    val measureDensity = Density(density = px, fontScale = 1f)

    // Subtitle written & underlined by the yellow cursor.
    val introStyle = TextStyle(
        color = SplashNavy,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
    )
    val introLayout = measurer.measure(IntroText, introStyle, density = measureDensity)
    val introW = introLayout.size.width.toFloat()
    val introX = cx - introW * 0.5f
    val introBaselineY = mapY(IntroBaselineY, cy, px)
    val introTopY = introBaselineY - introLayout.firstBaseline
    val introMidY = introBaselineY - 6f * px

    // Three upstream intro points, sharing one left-aligned text column.
    val bulletStyle = TextStyle(
        color = SplashNavy,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
    )
    val dotR = 2.6f * px
    val dotGap = 8f * px
    val measured = BulletTexts.map { measurer.measure(it, bulletStyle, density = measureDensity) }
    val widths = measured.map { it.size.width.toFloat() }
    val maxW = widths.maxOrNull() ?: 0f
    val blockLeft = cx - (maxW + dotR * 2f + dotGap) * 0.5f
    val bulletTextX = blockLeft + dotR * 2f + dotGap
    val bullets = measured.mapIndexed { i, layout ->
        BulletMetrics(
            layout = layout,
            accent = BulletAccents[i],
            textX = bulletTextX,
            dotX = blockLeft + dotR,
            dotR = dotR,
            width = widths[i],
            centerY = mapY(BulletTopY + i * BulletStepY, cy, px),
        )
    }

    // Upstream footnote under the rainbow button.
    val footnoteStyle = TextStyle(
        color = SplashNavy,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
    )
    val footnoteLayout = measurer.measure(FootNoteText, footnoteStyle, density = measureDensity)
    val footnoteW = footnoteLayout.size.width.toFloat()
    val footnoteY = mapY(FootNoteY, cy, px)

    val enterStyle = TextStyle(
        color = ButtonInk,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.3.sp,
    )
    val enterLayout = measurer.measure(EnterText, enterStyle, density = measureDensity)
    val enterW = enterLayout.size.width.toFloat()

    val buttonW = ButtonW * px
    val buttonH = ButtonH * px
    val buttonLeft = cx - buttonW * 0.5f
    val buttonTop = mapY(ButtonTopY, cy, px)

    return SplashMetrics(
        width = width,
        height = height,
        wordPx = px,
        cx = cx,
        cy = cy,
        introLayout = introLayout,
        introW = introW,
        introX = introX,
        introBaselineY = introBaselineY,
        introTopY = introTopY,
        introMidY = introMidY,
        bulletRows = bullets,
        footnoteLayout = footnoteLayout,
        footnoteW = footnoteW,
        footnoteY = footnoteY,
        enterLayout = enterLayout,
        enterW = enterW,
        buttonLeft = buttonLeft,
        buttonTop = buttonTop,
        buttonWidth = buttonW,
        buttonHeight = buttonH,
        buttonRadius = buttonH * 0.5f,
        buttonCx = cx,
        buttonCy = buttonTop + buttonH * 0.5f,
        click = Offset(mapX(ClickDesignX, cx, px), mapY(ClickDesignY, cy, px)),
        mergePoint = Offset(mapX(MergeDesignX, cx, px), mapY(MergeDesignY, cy, px)),
    )
}

private data class ScreenCursorFrame(
    val x: Float, val y: Float, val alpha: Float, val scale: Float, val rotation: Float,
)

/** Yellow cursor: glides to the subtitle line, writes it, underlines, then rests. */
private fun yellowCursorFrame(t: Float, m: SplashMetrics): ScreenCursorFrame {
    val px = m.wordPx
    val introX = m.introX
    val midY = m.introMidY
    if (t < IntroWriteStartMs) {
        val raw = clamp01((t - 260f) / 360f)
        val u = EnterEase.transform(raw)
        val fromX = introX - 78f * px
        val fromY = midY - 46f * px
        val ctrlX = (fromX + introX) * 0.5f - 8f * px
        val ctrlY = (fromY + midY) * 0.5f - 14f * px
        val v = 1f - u
        return ScreenCursorFrame(
            x = v * v * fromX + 2f * v * u * ctrlX + u * u * introX,
            y = v * v * fromY + 2f * v * u * ctrlY + u * u * midY,
            alpha = smooth01((t - 260f) / 80f),
            scale = 1f,
            rotation = -10f * (1f - u),
        )
    }
    val writeU = DrawEase.transform(clamp01((t - IntroWriteStartMs) / IntroWriteDurMs))
    if (t < IntroWriteEndMs) {
        return ScreenCursorFrame(introX + m.introW * writeU, midY, 1f, 1f, 0f)
    }
    val bob = sin((t - IntroWriteEndMs) / 360f) * 1.4f * px
    return ScreenCursorFrame(introX + m.introW, midY + bob, 1f, 1f, 0f)
}

private fun bulletRowU(index: Int, t: Float): Float = when (index) {
    0 -> clamp01((t - Row0StartMs) / Row0DurMs)
    1 -> clamp01((t - Row1StartMs) / Row1DurMs)
    else -> clamp01((t - Row2StartMs) / Row2DurMs)
}

/**
 * Cyan cursor: enters from the right, then writes the three intro points one
 * after another, jumping back to the left margin between lines.
 */
private fun cyanCursorFrame(t: Float, m: SplashMetrics): ScreenCursorFrame {
    val px = m.wordPx
    val r0 = m.bulletRows[0]
    val r1 = m.bulletRows[1]
    val r2 = m.bulletRows[2]
    if (t < Row0StartMs) {
        val raw = clamp01((t - 300f) / 460f)
        val u = EnterEase.transform(raw)
        val fromX = m.width + 46f * px
        val fromY = r0.centerY - 56f * px
        val ctrlX = m.width - 30f * px
        val ctrlY = r0.centerY - 20f * px
        val v = 1f - u
        return ScreenCursorFrame(
            x = v * v * fromX + 2f * v * u * ctrlX + u * u * r0.textX,
            y = v * v * fromY + 2f * v * u * ctrlY + u * u * r0.centerY,
            alpha = smooth01((t - 300f) / 80f),
            scale = 1f,
            rotation = -10f * (1f - u),
        )
    }
    if (t < Row0StartMs + Row0DurMs) {
        return ScreenCursorFrame(
            r0.textX + r0.width * DrawEase.transform(bulletRowU(0, t)),
            r0.centerY, 1f, 1f, 0f,
        )
    }
    if (t < Row1StartMs) {
        val v = DrawEase.transform(clamp01((t - (Row0StartMs + Row0DurMs)) / RowMoveMs))
        val e0x = r0.textX + r0.width
        val e0y = r0.centerY
        return ScreenCursorFrame(
            e0x + (r1.textX - e0x) * v,
            e0y + (r1.centerY - e0y) * v - sin(PI.toFloat() * v) * 5f * px,
            1f, 1f, 0f,
        )
    }
    if (t < Row1StartMs + Row1DurMs) {
        return ScreenCursorFrame(
            r1.textX + r1.width * DrawEase.transform(bulletRowU(1, t)),
            r1.centerY, 1f, 1f, 0f,
        )
    }
    if (t < Row2StartMs) {
        val v = DrawEase.transform(clamp01((t - (Row1StartMs + Row1DurMs)) / RowMoveMs))
        val e1x = r1.textX + r1.width
        val e1y = r1.centerY
        return ScreenCursorFrame(
            e1x + (r2.textX - e1x) * v,
            e1y + (r2.centerY - e1y) * v - sin(PI.toFloat() * v) * 5f * px,
            1f, 1f, 0f,
        )
    }
    if (t < RowsEndMs) {
        return ScreenCursorFrame(
            r2.textX + r2.width * DrawEase.transform(bulletRowU(2, t)),
            r2.centerY, 1f, 1f, 0f,
        )
    }
    val bob = sin((t - RowsEndMs) / 360f) * 1.4f * px
    return ScreenCursorFrame(r2.textX + r2.width, r2.centerY + bob, 1f, 1f, 0f)
}

private class MergeSeed(
    val start: Offset,
    val height: Float,
    val fill: Color,
    val path: Path,
    val idx: Int,
)

private fun buildMergeSeeds(m: SplashMetrics): List<MergeSeed> {
    val px = m.wordPx
    val out = ArrayList<MergeSeed>(7)
    WordLetters.forEachIndexed { i, letter ->
        val lp = letter.lastPoint
        out.add(
            MergeSeed(
                start = Offset(mapX(lp.x, m.cx, px), mapY(lp.y, m.cy, px)),
                height = CursorH, fill = letter.color, path = WordCursorPath, idx = i,
            )
        )
    }
    val yc = yellowCursorFrame(MergeStartMs, m)
    out.add(MergeSeed(Offset(yc.x, yc.y), SmallCursorH, ColorY, SmallCursorPath, 5))
    val cc = cyanCursorFrame(MergeStartMs, m)
    out.add(MergeSeed(Offset(cc.x, cc.y), SmallCursorH, ColorC, SmallCursorPath, 6))
    return out
}

private fun mergePos(seed: MergeSeed, u: Float, merge: Offset, px: Float): Pt {
    val p0x = seed.start.x
    val p0y = seed.start.y
    val dx = merge.x - p0x
    val dy = merge.y - p0y
    val len = hypot(dx, dy).takeIf { it > 0.001f } ?: 1f
    val side = if (seed.idx % 2 == 0) 1f else -1f
    val off = (26f + seed.idx * 3f) * px * side
    val ctrlX = (p0x + merge.x) * 0.5f - dy / len * off
    val ctrlY = (p0y + merge.y) * 0.5f + dx / len * off
    val v = 1f - u
    return Pt(
        v * v * p0x + 2f * v * u * ctrlX + u * u * merge.x,
        v * v * p0y + 2f * v * u * ctrlY + u * u * merge.y,
    )
}

private fun rainbowCursorPos(t: Float, merge: Offset, click: Offset, px: Float): Offset {
    val glideU = EnterEase.transform(clamp01((t - RainbowGlideMs) / (GlideEndMs - RainbowGlideMs)))
    val ctrlX = merge.x + 26f * px
    val ctrlY = merge.y + 30f * px
    val v = 1f - glideU
    return Offset(
        v * v * merge.x + 2f * v * glideU * ctrlX + glideU * glideU * click.x,
        v * v * merge.y + 2f * v * glideU * ctrlY + glideU * glideU * click.y,
    )
}

@Composable
internal fun EnterSplash(onFinished: () -> Unit) {
    val context = LocalContext.current
    val latestOnFinished by rememberUpdatedState(onFinished)
    val animationsEnabled = remember {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0.01f
        }.getOrDefault(true)
    }
    if (!animationsEnabled) {
        LaunchedEffect(Unit) { latestOnFinished() }
        return
    }

    val elapsed = remember { mutableFloatStateOf(0f) }
    val skipAt = remember { mutableFloatStateOf(-1f) }

    LaunchedEffect(Unit) {
        var startNs = -1L
        var skipStartNs = -1L
        var skipFromMs = 0f
        var skipSpeed = 0f
        while (elapsed.floatValue < SplashMs) {
            val frame = withFrameNanos { it }
            if (startNs < 0L) startNs = frame
            if (skipAt.floatValue > 0f && skipStartNs < 0L) {
                skipStartNs = frame
                skipFromMs = elapsed.floatValue
                skipSpeed = (SplashMs - skipFromMs) / 145f
            }
            val next = if (skipStartNs >= 0L) {
                (skipFromMs + (frame - skipStartNs) / 1_000_000f * skipSpeed).coerceAtMost(SplashMs)
            } else {
                ((frame - startNs) / 1_000_000f).coerceAtMost(SplashMs)
            }
            elapsed.floatValue = next
        }
        latestOnFinished()
    }

    val measurer = rememberTextMeasurer(cacheSize = 16)
    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val wDp = wPx / density.density
        val hDp = hPx / density.density
        val sDp = minOf(1f, wDp / 372f, hDp / 760f)
        val wordPx = density.density * sDp
        val metrics = remember(wPx, hPx, wordPx, measurer) {
            buildSplashMetrics(measurer, wPx, hPx, wordPx)
        }
        val mergeSeeds = remember(metrics) { buildMergeSeeds(metrics) }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures {
                        if (elapsed.floatValue > 300f) skipAt.floatValue = elapsed.floatValue
                    }
                },
        ) {
            val t = elapsed.floatValue
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            val m = metrics
            val px = m.wordPx
            val cx = m.cx
            val cy = m.cy
            val click = m.click
            val merge = m.mergePoint

            val revealRaw = clamp01((t - RevealStartMs) / RevealDurMs)
            if (revealRaw >= 1f) return@Canvas
            val reveal = RevealEase.transform(revealRaw)
            val maxR = hypot(max(click.x, w - click.x), max(click.y, h - click.y)) + 28f * px
            val revealR = maxR * reveal

            val press = max(
                0f,
                smooth01((t - PressInMs) / 43f) - smooth01((t - PressOutMs) / 55f),
            )
            val ripple = clamp01((t - RippleMs) / 420f)
            val btnScale = 1f - 0.035f * press

            // Stage = full screen minus the iris hole opened from the click point.
            val fullPath = Path().apply { addRect(Rect(0f, 0f, w, h)) }
            val stagePath = if (revealRaw > 0f) {
                val r = max(0.5f, revealR)
                val hole = Path().apply { addOval(Rect(click.x - r, click.y - r, click.x + r, click.y + r)) }
                Path.combine(PathOperation.Difference, fullPath, hole)
            } else {
                fullPath
            }
            drawPath(
                path = stagePath,
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFDDF4FF), Color(0xFFBDE4FF), Color(0xFF9FD2FF)),
                    center = Offset(w * 0.30f, h * 0.26f),
                    radius = max(w, h) * 0.92f,
                ),
            )
            if (revealRaw > 0f) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.35f * (1f - revealRaw)),
                    radius = revealR,
                    center = click,
                    style = Stroke(width = 2f * px),
                )
            }

            clipPath(stagePath) {
                // Soft halo behind the word
                val glowAlpha = 0.30f * smooth01((t - 250f) / 800f)
                val glowRadius = 235f * px
                if (glowAlpha > 0.001f && glowRadius > 0f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.White.copy(alpha = glowAlpha), Color.Transparent),
                            center = Offset(cx, cy),
                            radius = glowRadius,
                        ),
                        radius = glowRadius,
                        center = Offset(cx, cy),
                    )
                }

                // ---------------- word "folia" + the five writing cursors ----------------
                val popT = clamp01((t - 1050f) / 230f)
                val wordPop = 1f + 0.035f * sin(popT * PI.toFloat())
                withTransform({
                    translate(cx, cy)
                    scale(px * wordPop, px * wordPop, pivot = Offset.Zero)
                    translate(-DesignCenterX, -DesignCenterY)
                }) {
                    for (letter in WordLetters) {
                        for (item in letter.items) {
                            when (item) {
                                is PathItem -> {
                                    val u = clamp01((t - item.startMs) / item.dur)
                                    if (u > 0f) {
                                        val path = item.path.partialPath(DrawEase.transform(u))
                                        withTransform({ translate(0f, 2.5f) }) {
                                            drawPath(
                                                path, Color(0x210E406E),
                                                style = Stroke(width = Marker + 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                            )
                                        }
                                        drawPath(
                                            path, letter.color,
                                            style = Stroke(width = Marker, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                        )
                                    }
                                }
                                is DotItem -> {
                                    val u = clamp01((t - item.startMs) / item.dur)
                                    if (u > 0f) {
                                        val s = easeOutBack(u)
                                        val center = Offset(item.center.x, item.center.y)
                                        drawCircle(letter.color, radius = item.radius * s, center = center)
                                        if (u < 1f) {
                                            drawCircle(
                                                color = Color.White.copy(alpha = 0.55f * (1f - u)),
                                                radius = item.radius * s + 6f + 8f * u,
                                                center = center,
                                                style = Stroke(width = 2f),
                                            )
                                        }
                                    }
                                }
                                is MoveItem -> {}
                            }
                        }
                    }

                    // Coral rounded-square period after "folia"
                    val periodP = clamp01((t - 1035f) / 190f)
                    if (periodP > 0f) {
                        val ps = easeOutBack(periodP)
                        val px0 = WordLeft + WordWidth + PeriodGap
                        val py0 = BaseY - PeriodSize
                        val sz = PeriodSize * ps
                        drawRoundRect(
                            color = ColorF,
                            topLeft = Offset(px0 + (PeriodSize - sz) * 0.5f, py0 + (PeriodSize - sz) * 0.5f + 1.5f),
                            size = Size(sz, sz),
                            cornerRadius = CornerRadius(sz * 0.30f, sz * 0.30f),
                        )
                    }

                    // Small confetti burst when the word completes
                    val burst = clamp01((t - 1065f) / 450f)
                    if (burst > 0f && burst < 1f) {
                        val e = easeOutCubic(burst)
                        for (dot in WordConfetti) {
                            drawCircle(
                                color = dot.color.copy(alpha = 1f - burst),
                                radius = dot.radius * (0.6f + 0.4f * (1f - burst)),
                                center = Offset(
                                    dot.x + dot.dx * e,
                                    dot.y + dot.dy * e + 22f * burst * burst,
                                ),
                            )
                        }
                    }

                    if (t < MergeStartMs) {
                        for (letter in WordLetters) {
                            val frame = evalCursor(letter, t)
                            drawPointer(
                                tipX = frame.x, tipY = frame.y,
                                path = WordCursorPath, height = CursorH, fill = letter.color,
                                scale = frame.scale, rotation = frame.rotation,
                                alpha = frame.alpha, pxScale = 1f,
                            )
                        }
                    }
                }

                // ---------------- subtitle, "written" by the yellow cursor ----------------
                val introU = clamp01((t - IntroWriteStartMs) / IntroWriteDurMs)
                if (introU > 0f) {
                    val writeU = DrawEase.transform(introU)
                    val underlineW = m.introW * writeU + 4f * px
                    drawRoundRect(
                        color = ColorY.copy(alpha = 0.62f),
                        topLeft = Offset(m.introX - 3f * px, m.introBaselineY + 4f * px),
                        size = Size(max(0f, underlineW), 5f * px),
                        cornerRadius = CornerRadius(2.5f * px, 2.5f * px),
                    )
                    val clipRight = m.introX + m.introW * writeU + 2f * px
                    if (clipRight > m.introX - 2f * px) {
                        clipRect(
                            left = m.introX - 2f * px,
                            top = m.introBaselineY - 24f * px,
                            right = clipRight,
                            bottom = m.introBaselineY + 14f * px,
                        ) {
                            drawText(m.introLayout, topLeft = Offset(m.introX, m.introTopY))
                        }
                    }
                }
                if (t < MergeStartMs) {
                    val yc = yellowCursorFrame(t, m)
                    drawPointer(
                        tipX = yc.x, tipY = yc.y,
                        path = SmallCursorPath, height = SmallCursorH, fill = ColorY,
                        scale = yc.scale, rotation = yc.rotation, alpha = yc.alpha, pxScale = px,
                    )
                }

                // ---------------- three upstream intro points, written by the cyan cursor ----------------
                m.bulletRows.forEachIndexed { index, row ->
                    val rawU = bulletRowU(index, t)
                    if (rawU > 0f) {
                        // colored bullet pops as the pen touches the line
                        val dp = clamp01(rawU / 0.35f)
                        if (dp > 0f) {
                            drawCircle(
                                color = row.accent.copy(alpha = smooth01(dp * 1.5f)),
                                radius = row.dotR * easeOutBack(dp),
                                center = Offset(row.dotX, row.centerY),
                            )
                        }
                        // line reveal behind the cursor
                        val u = DrawEase.transform(rawU)
                        val clipRight = row.textX + row.width * u + 2f * px
                        if (clipRight > row.textX - 2f * px) {
                            clipRect(
                                left = row.textX - 2f * px,
                                top = row.centerY - 15f * px,
                                right = clipRight,
                                bottom = row.centerY + 15f * px,
                            ) {
                                drawText(
                                    row.layout,
                                    topLeft = Offset(row.textX, row.centerY - row.layout.size.height * 0.5f),
                                )
                            }
                        }
                    }
                }
                if (t < MergeStartMs) {
                    val cc = cyanCursorFrame(t, m)
                    drawPointer(
                        tipX = cc.x, tipY = cc.y,
                        path = SmallCursorPath, height = SmallCursorH, fill = ColorC,
                        scale = cc.scale, rotation = cc.rotation, alpha = cc.alpha, pxScale = px,
                    )
                }

                // ---------------- upstream footnote under the button ----------------
                val footnoteP = clamp01((t - FootnoteStartMs) / FootnoteDurMs)
                if (footnoteP > 0f) {
                    val rise = (1f - easeOutCubic(footnoteP)) * 6f * px
                    drawText(
                        textLayoutResult = m.footnoteLayout,
                        topLeft = Offset(
                            cx - m.footnoteW * 0.5f,
                            m.footnoteY - m.footnoteLayout.size.height * 0.5f + rise,
                        ),
                        alpha = 0.62f * smooth01(footnoteP),
                    )
                }

                // ---------------- rainbow "进入 app" button ----------------
                val bLeft = m.buttonLeft
                val bTop = m.buttonTop
                val bW = m.buttonWidth
                val bH = m.buttonHeight
                val bR = m.buttonRadius
                val bCx = m.buttonCx
                val bCy = m.buttonCy
                val pillPath = Path().apply {
                    addRoundRect(
                        RoundRect(Rect(bLeft, bTop, bLeft + bW, bTop + bH), CornerRadius(bR, bR))
                    )
                }
                withTransform({
                    translate(bCx, bCy)
                    scale(btnScale, btnScale, pivot = Offset.Zero)
                    translate(-bCx, -bCy)
                }) {
                    val invite = smooth01((t - (RainbowPopMs - 15f)) / 220f) * (1f - press)
                    if (invite > 0.01f) {
                        val ringPad = 4f * px
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.34f * invite),
                            topLeft = Offset(bLeft - ringPad, bTop - ringPad),
                            size = Size(bW + ringPad * 2f, bH + ringPad * 2f),
                            cornerRadius = CornerRadius(bR + ringPad, bR + ringPad),
                            style = Stroke(width = 2f * px),
                        )
                    }
                    // soft shadow
                    drawRoundRect(
                        color = Color(0xFF122E5C).copy(alpha = 0.20f),
                        topLeft = Offset(bLeft, bTop + 6f * px),
                        size = Size(bW, bH),
                        cornerRadius = CornerRadius(bR, bR),
                    )
                    // rainbow pill
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = RainbowColors,
                            startX = bLeft,
                            endX = bLeft + bW,
                        ),
                        topLeft = Offset(bLeft, bTop),
                        size = Size(bW, bH),
                        cornerRadius = CornerRadius(bR, bR),
                    )
                    // glossy top highlight, clipped to the pill
                    clipPath(pillPath) {
                        val glossH = bH * 0.55f
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.White.copy(alpha = 0.28f), Color.Transparent),
                                startY = bTop,
                                endY = bTop + glossH,
                            ),
                            topLeft = Offset(bLeft, bTop),
                            size = Size(bW, glossH),
                        )
                    }
                    // label + chevron
                    val gap = 8f * px
                    val arrowW = 6.5f * px
                    val groupW = m.enterW + gap + arrowW
                    val textX = bCx - groupW * 0.5f
                    val textTop = bCy - m.enterLayout.size.height * 0.5f
                    drawText(m.enterLayout, topLeft = Offset(textX, textTop))
                    val ax = textX + m.enterW + gap + 1f * px
                    val ay = bCy
                    val arrow = Path().apply {
                        moveTo(ax, ay - 5.5f * px)
                        lineTo(ax + 5.5f * px, ay)
                        lineTo(ax, ay + 5.5f * px)
                    }
                    drawPath(
                        path = arrow, color = ButtonInk,
                        style = Stroke(width = 2.4f * px, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }

                // press flash + ring on the button
                if (press > 0.02f) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.25f * press),
                        radius = 14f * px * (0.6f + 0.4f * press),
                        center = click,
                    )
                }
                if (ripple > 0f && ripple < 1f) {
                    val rrP = easeOutCubic(ripple)
                    drawCircle(
                        color = Color.White.copy(alpha = 0.70f * (1f - ripple)),
                        radius = (8f + 62f * rrP) * px,
                        center = click,
                        style = Stroke(width = max(0.4f, 1f - ripple * 0.5f) * 2.4f * px),
                    )
                }

                // ---------------- seven cursors merge into one rainbow cursor ----------------
                if (t >= MergeStartMs) {
                    for (seed in mergeSeeds) {
                        val delay = seed.idx * 10f
                        val raw = clamp01((t - (MergeStartMs + delay)) / 310f)
                        if (raw <= 0f) continue
                        val u = EnterEase.transform(raw)
                        val pos = mergePos(seed, u, merge, px)
                        val arrival = MergeStartMs + delay + 310f
                        val alpha = 1f - clamp01((t - arrival) / 80f)
                        if (alpha <= 0.001f) continue
                        // rainbow light trail streaming into the merge point
                        val trailA = mergePos(seed, max(0f, u - 0.34f), merge, px)
                        drawLine(
                            color = seed.fill.copy(alpha = 0.50f * (1f - raw * 0.55f) * alpha),
                            start = Offset(trailA.x, trailA.y),
                            end = Offset(pos.x, pos.y),
                            strokeWidth = 3.4f * px,
                            cap = StrokeCap.Round,
                        )
                        drawPointer(
                            tipX = pos.x, tipY = pos.y,
                            path = seed.path, height = seed.height, fill = seed.fill,
                            scale = 1f - 0.1f * raw, rotation = 0f, alpha = alpha, pxScale = px,
                        )
                    }

                    val popRaw = clamp01((t - RainbowPopMs) / 170f)
                    if (popRaw > 0f) {
                        val popS = easeOutBack(popRaw)
                        val popAlpha = smooth01(popRaw * 2f)
                        if (popRaw < 1f) {
                            val ringP = easeOutCubic(popRaw)
                            drawCircle(
                                color = Color.White.copy(alpha = 0.65f * (1f - popRaw)),
                                radius = (8f + 44f * ringP) * px,
                                center = merge,
                                style = Stroke(width = 2.2f * px),
                            )
                        }
                        val pos = if (t > RainbowGlideMs) rainbowCursorPos(t, merge, click, px) else Offset(merge.x, merge.y)
                        val rcScale = (0.42f + 0.58f * popS) * (1f - 0.15f * press)
                        drawPointer(
                            tipX = pos.x, tipY = pos.y,
                            path = RainbowCursorPath, height = RainbowCursorH, fill = Color.White,
                            scale = rcScale, rotation = 0f, alpha = popAlpha, pxScale = px,
                            brush = RainbowPointerBrush,
                        )
                    }
                }
            }
        }
    }
}
