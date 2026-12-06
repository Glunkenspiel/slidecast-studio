package com.slidecast.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Animated narrative state synchronized to presenter speech, anticipation <break> pauses,
 * Ken Burns documentary camera drift, ambient visual candy, and end-of-slide reflective lulls.
 */
data class SlideBeatState(
    val setupAlpha: Float = 1f,
    val tensionFocus: Float = 1f,
    val flipProgress: Float = 1f,
    val detail1Alpha: Float = 1f,
    val detail2Alpha: Float = 1f,
    val detail3Alpha: Float = 1f,
    val oldDimFactor: Float = 0.54f,
    val settleGlow: Float = 0f,
    val slideProgress: Float = 0f,
    val ambientTimeSec: Float = 0f,
    val kenBurnsZoomIn: Boolean = true,
    val isAnimatedFrame: Boolean = false
) {
    companion object {
        val FULL = SlideBeatState()

        fun easeOutCubic(t: Float): Float {
            val u = t.coerceIn(0f, 1f)
            val inv = 1f - u
            return 1f - inv * inv * inv
        }
    }
}

/**
 * Deterministic 100% native Android Canvas 1920x1080 renderer for all 6 EpiphanySlide layouts.
 * Combines low-cognitive-load progressive sheets with crisp 1080p Ken Burns motion & studio depth.
 */
object NativeSlideRenderer {

    const val WIDTH = 1920
    const val HEIGHT = 1080

    private data class Palette(
        val bg: Int,
        val surface: Int,
        val surfaceAlt: Int,
        val border: Int,
        val text: Int,
        val muted: Int,
        val accent: Int,
        val accentSoft: Int,
        val accentAltSoft: Int,
        val tension: Int,
        val tensionSoft: Int
    )

    private val PALETTES = mapOf(
        "obsidian" to Palette(
            bg = Color.rgb(13, 16, 21),
            surface = Color.rgb(22, 27, 35),
            surfaceAlt = Color.rgb(29, 36, 48),
            border = Color.argb(26, 255, 255, 255),
            text = Color.rgb(243, 245, 248),
            muted = Color.rgb(154, 164, 180),
            accent = Color.rgb(232, 168, 56),
            accentSoft = Color.argb(38, 232, 168, 56),
            accentAltSoft = Color.argb(36, 56, 189, 248),
            tension = Color.rgb(248, 113, 113),
            tensionSoft = Color.argb(38, 248, 113, 113)
        ),
        "slate" to Palette(
            bg = Color.rgb(17, 22, 29),
            surface = Color.rgb(26, 34, 45),
            surfaceAlt = Color.rgb(34, 44, 58),
            border = Color.argb(30, 226, 232, 240),
            text = Color.rgb(248, 250, 252),
            muted = Color.rgb(148, 163, 184),
            accent = Color.rgb(45, 212, 191),
            accentSoft = Color.argb(38, 45, 212, 191),
            accentAltSoft = Color.argb(36, 251, 146, 60),
            tension = Color.rgb(251, 113, 133),
            tensionSoft = Color.argb(38, 251, 113, 133)
        ),
        "ivory" to Palette(
            bg = Color.rgb(246, 243, 236),
            surface = Color.rgb(255, 255, 255),
            surfaceAlt = Color.rgb(237, 232, 220),
            border = Color.argb(30, 24, 24, 27),
            text = Color.rgb(24, 24, 27),
            muted = Color.rgb(82, 82, 91),
            accent = Color.rgb(194, 94, 26),
            accentSoft = Color.argb(30, 194, 94, 26),
            accentAltSoft = Color.argb(28, 15, 118, 110),
            tension = Color.rgb(220, 38, 38),
            tensionSoft = Color.argb(28, 220, 38, 38)
        ),
        "emerald" to Palette(
            bg = Color.rgb(9, 21, 19),
            surface = Color.rgb(16, 34, 30),
            surfaceAlt = Color.rgb(22, 46, 41),
            border = Color.argb(30, 209, 250, 229),
            text = Color.rgb(236, 253, 245),
            muted = Color.rgb(143, 183, 169),
            accent = Color.rgb(52, 211, 153),
            accentSoft = Color.argb(40, 52, 211, 153),
            accentAltSoft = Color.argb(38, 245, 158, 11),
            tension = Color.rgb(251, 113, 133),
            tensionSoft = Color.argb(38, 251, 113, 133)
        )
    )

    private val sansRegular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val sansMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val sansBold = Typeface.create("sans-serif", Typeface.BOLD)

    fun renderSlideBitmap(
        slide: EpiphanySlide,
        slideIndexOneBased: Int,
        totalSlides: Int,
        deckTitle: String,
        slideTheme: String,
        beatState: SlideBeatState = SlideBeatState.FULL
    ): Bitmap {
        val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawSlide(canvas, slide.copy(slideNumber = slideIndexOneBased), totalSlides, deckTitle, slideTheme, beatState)
        return bmp
    }

    fun drawSlide(
        canvas: Canvas,
        slide: EpiphanySlide,
        totalSlides: Int,
        deckTitle: String,
        slideTheme: String,
        beatState: SlideBeatState = SlideBeatState.FULL
    ) {
        val p = PALETTES[slideTheme] ?: PALETTES.getValue("obsidian")
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        // 1. Base background + slowly breathing multi-plane studio radial aura
        canvas.drawColor(p.bg)

        val tAmb = beatState.ambientTimeSec
        val uEase = if (beatState.isAnimatedFrame) {
            0.5f - 0.5f * cos(PI.toFloat() * beatState.slideProgress.coerceIn(0f, 1f))
        } else 0f
        // Stage-calibrated Ken Burns pan/zoom: smooth push/pull & drift confined cleanly within stage margins
        val camPanX = if (beatState.isAnimatedFrame) ((if (beatState.kenBurnsZoomIn) -36f else 36f) * (uEase - 0.5f)) else 0f
        val camPanY = if (beatState.isAnimatedFrame) ((if (beatState.kenBurnsZoomIn) 14f else -14f) * (uEase - 0.5f)) else 0f
        val kbScale = if (beatState.isAnimatedFrame) {
            if (beatState.kenBurnsZoomIn) (1.0f + 0.058f * uEase) else (1.058f - 0.058f * uEase)
        } else 1.0f

        val driftX = sin(tAmb * 0.48f) * 85f + camPanX * 0.45f
        val driftY = cos(tAmb * 0.37f) * 52f + camPanY * 0.45f
        val ambientBoost = 1f + 0.45f * beatState.settleGlow
        fill.shader = RadialGradient(
            1650f + driftX, 110f + driftY, 980f,
            withAlpha(p.accentSoft, minOf(1.6f, ambientBoost)), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fill)

        fill.shader = RadialGradient(
            260f - driftX * 0.7f, 970f - driftY * 0.7f, 840f,
            p.accentAltSoft, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fill)
        fill.shader = null

        if (beatState.isAnimatedFrame) {
            drawParallaxBackdropGrid(canvas, p, fill, stroke, camPanX * 0.45f, camPanY * 0.45f, tAmb)
            drawAnamorphicLightSweep(canvas, p, fill, tAmb, beatState.flipProgress)
            drawAmbientMotes(canvas, p, fill, tAmb, camPanX * 0.65f, camPanY * 0.65f)
        }

        // Subtle broadcast cinema vignette & outer hairline studio bezel (always stationary)
        drawCinemaFramePolish(canvas, p, fill, stroke)

        val labels = slide.screenVisualElements
            .map { conciseCopy(it, 6) }
            .filter { it.isNotEmpty() }
            .take(3)
            .ifEmpty { listOf("Old Habit", "Hidden Friction", "New Leverage") }

        val isTitle = slide.layoutType == "title"
        // 2. Header stays 100% stationary above the moving body stage
        if (!isTitle) {
            drawHeader(canvas, slide, p, fill, stroke, beatState)
        } else {
            val eyePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = sansBold
                textSize = 22f
                letterSpacing = 0.18f
                color = withAlpha(p.accent, beatState.setupAlpha)
            }
            canvas.drawText(slide.title.uppercase(), 108f, 198f, eyePaint)
            fill.color = withAlpha(p.accent, 0.72f * beatState.setupAlpha)
            canvas.drawRoundRect(RectF(108f, 212f, 204f, 216f), 2f, 2f, fill)
        }

        // 3. Ken Burns Camera Motion applied strictly to Stage Body Components (clipped cleanly below header)
        val stageClipTop = if (isTitle) 222f else 266f
        val stagePivotY = if (isTitle) 570f else 590f
        canvas.save()
        canvas.clipRect(0f, stageClipTop, WIDTH.toFloat(), 990f)
        if (beatState.isAnimatedFrame) {
            canvas.translate(camPanX, camPanY)
            canvas.scale(kbScale, kbScale, WIDTH * 0.5f, stagePivotY)
            drawEpiphanyHaloBurst(canvas, slide, p, fill, stroke, beatState)
        }

        when (slide.layoutType) {
            "title" -> drawTitleLayout(canvas, slide, labels, p, fill, stroke, beatState)
            "before-after-flip" -> drawBeforeAfterFlip(canvas, slide, labels, p, fill, stroke, beatState)
            "threshold-radar" -> drawThresholdRadar(canvas, slide, labels, p, fill, stroke, beatState)
            "conductor-network" -> drawConductorNetwork(canvas, slide, labels, p, fill, stroke, beatState)
            "value-inversion" -> drawValueInversion(canvas, slide, labels, p, fill, stroke, beatState)
            else -> drawActionRoadmap(canvas, slide, labels, p, fill, stroke, beatState)
        }
        canvas.restore()

        // 4. Documentary timeline filament + crisp HUD Footer stay anchored in frame
        if (beatState.isAnimatedFrame) {
            val threadBg = RectF(108f, 1004f, 1812f, 1008f)
            fill.color = withAlpha(p.border, 0.75f)
            canvas.drawRoundRect(threadBg, 2f, 2f, fill)
            val fillW = (1704f * beatState.slideProgress.coerceIn(0f, 1f)).coerceAtLeast(8f)
            fill.color = withAlpha(p.accent, 0.85f)
            canvas.drawRoundRect(RectF(108f, 1004f, 108f + fillW, 1008f), 2f, 2f, fill)
            fill.color = withAlpha(p.text, 0.90f)
            canvas.drawCircle(108f + fillW, 1006f, 4.5f, fill)
        }
        drawFooter(canvas, slide.slideNumber, totalSlides, deckTitle, p, fill)
    }

    private fun drawCinemaFramePolish(
        canvas: Canvas,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        // Soft edge vignette for broadcast depth
        fill.shader = RadialGradient(
            WIDTH * 0.5f, HEIGHT * 0.5f, WIDTH * 0.66f,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(64, 4, 6, 12)),
            floatArrayOf(0f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fill)
        fill.shader = null

        // Subtle inner bezel frame + tiny corner crosshair ticks
        stroke.strokeWidth = 1.2f
        stroke.color = withAlpha(p.border, 0.52f)
        canvas.drawRoundRect(RectF(42f, 34f, WIDTH - 42f, HEIGHT - 28f), 18f, 18f, stroke)

        stroke.strokeWidth = 2.0f
        stroke.color = withAlpha(p.accent, 0.42f)
        canvas.drawLine(42f, 64f, 42f, 34f, stroke)
        canvas.drawLine(42f, 34f, 72f, 34f, stroke)
        canvas.drawLine(WIDTH - 72f, 34f, WIDTH - 42f, 34f, stroke)
        canvas.drawLine(WIDTH - 42f, 34f, WIDTH - 42f, 64f, stroke)
    }

    private fun drawParallaxBackdropGrid(
        canvas: Canvas,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        px: Float,
        py: Float,
        tAmb: Float
    ) {
        val spacing = 120f
        val offX = ((px % spacing) + spacing) % spacing
        val offY = ((py % spacing) + spacing) % spacing
        stroke.strokeWidth = 1f
        stroke.color = withAlpha(p.border, 0.35f)
        var x = offX
        while (x < WIDTH) {
            canvas.drawLine(x, 0f, x, HEIGHT.toFloat(), stroke)
            x += spacing
        }
        var y = offY
        while (y < HEIGHT) {
            canvas.drawLine(0f, y, WIDTH.toFloat(), y, stroke)
            y += spacing
        }
        // Subtle glowing intersection intersections
        val pulse = 0.55f + 0.45f * sin(tAmb * 1.1f)
        fill.color = withAlpha(p.accent, 0.14f * pulse)
        var gx = offX
        while (gx < WIDTH) {
            var gy = offY
            while (gy < HEIGHT) {
                canvas.drawCircle(gx, gy, 2.2f, fill)
                gy += spacing * 2f
            }
            gx += spacing * 2f
        }
    }

    private fun drawAnamorphicLightSweep(
        canvas: Canvas,
        p: Palette,
        fill: Paint,
        tAmb: Float,
        flipProgress: Float
    ) {
        val cycle = ((tAmb * 0.085f) % 1.0f)
        val cx = -420f + cycle * (WIDTH + 840f)
        val beamBoost = if (flipProgress > 0.02f && flipProgress < 0.95f) {
            sin(PI.toFloat() * flipProgress) * 0.14f
        } else 0f
        val alphaPeak = 0.09f + beamBoost
        fill.shader = LinearGradient(
            cx - 260f, 0f, cx + 260f, HEIGHT.toFloat(),
            intArrayOf(Color.TRANSPARENT, withAlpha(p.accent, alphaPeak), withAlpha(p.text, alphaPeak * 0.45f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fill)
        fill.shader = null
    }

    private fun drawEpiphanyHaloBurst(
        canvas: Canvas,
        slide: EpiphanySlide,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val fp = beat.flipProgress.coerceIn(0f, 1f)
        if (fp <= 0.01f) return
        val fx = when (slide.layoutType) {
            "before-after-flip", "value-inversion" -> 1410f
            else -> 960f
        }
        val fy = if (slide.layoutType == "title") 460f else 570f

        val sustain = SlideBeatState.easeOutCubic(fp) * 0.22f
        val burst = sin(PI.toFloat() * fp)
        fill.shader = RadialGradient(
            fx, fy, 420f + 160f * burst,
            withAlpha(p.accent, sustain + burst * 0.24f),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(fx, fy, 420f + 160f * burst, fill)
        fill.shader = null

        if (fp < 0.96f && burst > 0.03f) {
            val ringR = 80f + fp * 440f
            stroke.strokeWidth = 4f * (1f - fp * 0.65f)
            stroke.color = withAlpha(p.accent, burst * 0.55f)
            canvas.drawCircle(fx, fy, ringR, stroke)
        }
    }

    private fun drawAmbientMotes(
        canvas: Canvas,
        p: Palette,
        fill: Paint,
        tAmb: Float,
        px: Float,
        py: Float
    ) {
        val seeds = floatArrayOf(
            0.05f, 0.11f, 0.16f, 0.22f, 0.28f, 0.33f, 0.39f, 0.44f, 0.49f, 0.55f, 0.60f,
            0.65f, 0.70f, 0.75f, 0.80f, 0.85f, 0.90f, 0.95f, 0.14f, 0.52f, 0.78f, 0.36f
        )
        for ((i, s) in seeds.withIndex()) {
            val speed = 0.028f + (i % 5) * 0.008f
            val yNorm = ((1.0f - (s * 0.85f + tAmb * speed)) % 1.0f + 1.0f) % 1.0f
            val xNorm = s + 0.045f * sin(tAmb * 0.42f + i * 1.15f)
            val depth = 0.45f + (i % 3) * 0.3f
            val cx = xNorm * WIDTH + px * depth
            val cy = yNorm * HEIGHT + py * depth
            val r = 6f + (i % 4) * 5.2f
            val pulse = 0.45f + 0.55f * sin(tAmb * 1.55f + i * 0.85f)
            val baseCol = if (i % 3 == 0) p.text else p.accent
            // Soft luminous cinema bokeh outer halo + crisp specular center dot
            fill.color = withAlpha(baseCol, 0.10f + 0.12f * pulse)
            canvas.drawCircle(cx, cy, r * 2.1f, fill)
            fill.color = withAlpha(baseCol, 0.22f + 0.20f * pulse)
            canvas.drawCircle(cx, cy, r * 0.48f, fill)
        }
    }

    private fun withAlpha(color: Int, factor: Float): Int {
        val f = factor.coerceIn(0f, 1f)
        val a = (Color.alpha(color) * f).roundToInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    /** Trim verbose card paragraphs to ultra-scannable 12-16 word statements to cut reading load. */
    private fun conciseCopy(raw: String, maxWords: Int = 15): String {
        val clean = raw.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return ""
        val words = clean.split(" ")
        if (words.size <= maxWords) return clean
        val sliced = words.take(maxWords).joinToString(" ").trimEnd(',', ';', ':')
        return if (sliced.endsWith(".") || sliced.endsWith("!") || sliced.endsWith("?")) {
            sliced
        } else {
            "$sliced…"
        }
    }

    private fun drawHeader(
        canvas: Canvas,
        slide: EpiphanySlide,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val a = beat.setupAlpha
        val tagText = slide.layoutType.replace('-', ' ').uppercase()
        val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 17f
            letterSpacing = 0.13f
            color = withAlpha(p.accent, a)
        }
        val tagW = tagPaint.measureText(tagText) + 32f
        val tagRect = RectF(108f, 68f, 108f + tagW, 106f)
        fill.color = withAlpha(p.accentSoft, a)
        canvas.drawRoundRect(tagRect, 8f, 8f, fill)
        stroke.strokeWidth = 1.4f
        stroke.color = withAlpha(p.accent, 0.35f * a)
        canvas.drawRoundRect(tagRect, 8f, 8f, stroke)
        canvas.drawText(tagText, 124f, 93f, tagPaint)

        // Subtle separator dot + breadcrumb
        fill.color = withAlpha(p.accent, 0.55f * a)
        canvas.drawCircle(108f + tagW + 14f, 87f, 3.2f, fill)

        val crumbPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansMedium
            textSize = 22f
            color = withAlpha(p.muted, a)
        }
        val crumb = TextUtils.ellipsize(slide.title, crumbPaint, 1180f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(crumb, 108f + tagW + 30f, 94f, crumbPaint)

        val headline = conciseCopy(slide.screenHeadline.ifBlank { slide.title }, 10)
        var headSize = 66f
        var layout = buildTextLayout(headline, sansBold, headSize, withAlpha(p.text, a), 1704, maxLines = 2, lineMult = 1.05f)
        if (layout.lineCount > 2 || headline.length > 48) {
            headSize = 54f
            layout = buildTextLayout(headline, sansBold, headSize, withAlpha(p.text, a), 1704, maxLines = 2, lineMult = 1.05f)
        }
        canvas.save()
        canvas.translate(108f, 120f)
        layout.draw(canvas)
        canvas.restore()

        // Stationary luminous header divider bar with smooth accent progress shimmer
        val divY = 260f
        fill.color = withAlpha(p.border, 0.72f * a)
        canvas.drawRoundRect(RectF(108f, divY, 1812f, divY + 2f), 1f, 1f, fill)

        val leadEnd = 108f + (260f + 1444f * beat.slideProgress.coerceIn(0f, 1f))
        fill.shader = LinearGradient(
            108f, divY, leadEnd, divY,
            intArrayOf(withAlpha(p.accent, 0.25f * a), withAlpha(p.accent, 0.92f * a), Color.TRANSPARENT),
            floatArrayOf(0f, 0.85f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(RectF(108f, divY - 0.5f, leadEnd, divY + 2.5f), 2f, 2f, fill)
        fill.shader = null
    }

    private fun drawTitleLayout(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val heroText = conciseCopy(slide.screenHeadline.ifBlank { slide.title }, 10)
        val heroSize = if (heroText.length > 46) 78f else 92f
        val heroLayout = buildTextLayout(heroText, sansBold, heroSize, withAlpha(p.text, beat.setupAlpha), 1620, maxLines = 3, lineMult = 1.05f)
        val heroY = 246f
        canvas.save()
        canvas.translate(108f, heroY)
        heroLayout.draw(canvas)
        canvas.restore()

        // Subtitle glides up gently as tension/flip opens
        val subAlpha = SlideBeatState.easeOutCubic(maxOf(beat.tensionFocus * 0.45f, beat.flipProgress))
        val subY = heroY + heroLayout.height + 34f
        if (subAlpha > 0.02f) {
            val subShift = (1f - subAlpha) * 20f
            val subLayout = buildTextLayout(
                conciseCopy(slide.visualReframe, 18),
                sansRegular,
                36f,
                withAlpha(p.muted, subAlpha),
                1420,
                maxLines = 3,
                lineMult = 1.35f
            )
            canvas.save()
            canvas.translate(108f, subY + subShift)
            subLayout.draw(canvas)
            canvas.restore()
        }

        // 3 Chips stagger in cleanly
        val chipAlphas = listOf(beat.detail1Alpha, beat.detail2Alpha, beat.detail3Alpha)
        val chipY = minOf(800f, subY + 150f)
        var cx = 108f
        for ((idx, lbl) in labels.withIndex()) {
            val ca = SlideBeatState.easeOutCubic(chipAlphas.getOrElse(idx) { 1f })
            val chipTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = sansBold
                textSize = 26f
                color = withAlpha(p.text, ca)
            }
            val tw = chipTextPaint.measureText(lbl)
            val cw = tw + 82f
            if (cx + cw > 1812f) break
            if (ca > 0.02f) {
                val dy = (1f - ca) * 18f
                val rect = RectF(cx, chipY + dy, cx + cw, chipY + 72f + dy)
                fill.color = withAlpha(p.surface, ca)
                canvas.drawRoundRect(rect, 16f, 16f, fill)
                stroke.color = withAlpha(p.border, ca)
                stroke.strokeWidth = 2f
                canvas.drawRoundRect(rect, 16f, 16f, stroke)

                fill.color = withAlpha(p.accent, ca)
                canvas.drawCircle(cx + 32f, chipY + 36f + dy, 7f, fill)
                canvas.drawText(lbl, cx + 52f, chipY + 45f + dy, chipTextPaint)
            }
            cx += cw + 22f
        }
    }

    private fun drawBeforeAfterFlip(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val top = 276f
        val bottom = 892f
        val leftRect = RectF(108f, top, 876f, bottom)
        val rightRect = RectF(1016f, top, 1812f, bottom)

        // Left Card gently dims after the flip so attention shifts cleanly to the new model
        val oldAlpha = (beat.setupAlpha * beat.oldDimFactor).coerceIn(0f, 1f)
        drawCard(canvas, leftRect, withAlpha(p.surface, oldAlpha), withAlpha(p.border, oldAlpha), 2f, 24f, fill, stroke)
        drawKicker(canvas, "OLD MENTAL MODEL", 152f, top + 54f, withAlpha(p.tension, oldAlpha))

        val anchorLayout = buildTextLayout(
            conciseCopy(slide.familiarAnchor, 16),
            sansRegular,
            31f,
            withAlpha(p.muted, oldAlpha),
            680,
            maxLines = 4,
            lineMult = 1.36f
        )
        canvas.save()
        canvas.translate(152f, top + 86f)
        anchorLayout.draw(canvas)
        canvas.restore()

        // Tension Callout rises into focus right before the <break> flip!
        val tFocus = SlideBeatState.easeOutCubic(beat.tensionFocus) * beat.oldDimFactor
        if (tFocus > 0.02f) {
            val tensionLayout = buildTextLayout(
                conciseCopy(slide.cognitiveTension, 16),
                sansMedium,
                26f,
                withAlpha(p.text, tFocus),
                628,
                maxLines = 4,
                lineMult = 1.35f
            )
            val calloutH = maxOf(154f, tensionLayout.height + 76f)
            val calloutTop = bottom - 40f - calloutH
            val calloutRect = RectF(152f, calloutTop, 832f, bottom - 40f)
            fill.color = withAlpha(p.tensionSoft, tFocus)
            canvas.drawRoundRect(calloutRect, 14f, 14f, fill)
            fill.color = withAlpha(p.tension, tFocus)
            canvas.drawRoundRect(RectF(152f, calloutTop, 159f, bottom - 40f), 4f, 4f, fill)
            drawKicker(canvas, "THE HIDDEN TRAP", 178f, calloutTop + 34f, withAlpha(p.tension, tFocus), size = 15f)
            canvas.save()
            canvas.translate(178f, calloutTop + 52f)
            tensionLayout.draw(canvas)
            canvas.restore()
        }

        // Center Flip Badge builds tension -> rotates/lights up on THE FLIP
        val midX = 946f
        val midY = (top + bottom) / 2f - 10f
        val flipEase = SlideBeatState.easeOutCubic(beat.flipProgress)
        val badgeAlpha = maxOf(0.28f, flipEase)
        canvas.save()
        canvas.translate(midX, midY)
        canvas.rotate((1f - flipEase) * -45f)
        val badgeR = 32f + 6f * flipEase
        fill.color = withAlpha(p.accent, badgeAlpha)
        canvas.drawCircle(0f, 0f, badgeR, fill)
        stroke.color = p.bg
        stroke.strokeWidth = 4f
        stroke.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(-16f, -8f, 16f, -8f, stroke)
        canvas.drawLine(8f, -16f, 16f, -8f, stroke)
        canvas.drawLine(8f, 0f, 16f, -8f, stroke)
        canvas.drawLine(16f, 8f, -16f, 8f, stroke)
        canvas.drawLine(-8f, 0f, -16f, 8f, stroke)
        canvas.drawLine(-8f, 16f, -16f, 8f, stroke)
        canvas.restore()

        val flipLbl = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 15f
            letterSpacing = 0.14f
            color = withAlpha(p.accent, badgeAlpha)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(if (flipEase > 0.25f) "THE FLIP" else "WAIT…", midX, midY + 66f, flipLbl)

        // Right Card: Anticipation outline before Flip, then crisp New Mental Model reveal
        if (flipEase < 0.04f) {
            drawAnticipationCard(canvas, rightRect, "THE REFRAME", "Listening to friction before the flip…", p, fill, stroke, beat.tensionFocus)
        } else {
            val dy = (1f - flipEase) * 26f
            val rShift = RectF(rightRect.left, rightRect.top + dy, rightRect.right, rightRect.bottom + dy)
            val glowBorder = if (beat.settleGlow > 0.05f) withAlpha(p.accent, flipEase) else withAlpha(p.accent, flipEase * 0.92f)
            drawCard(canvas, rShift, withAlpha(p.surfaceAlt, flipEase), glowBorder, 2.5f + beat.settleGlow, 24f, fill, stroke)
            drawKicker(canvas, "NEW MENTAL MODEL", 1060f, top + 54f + dy, withAlpha(p.accent, flipEase))

            val reframeLayout = buildTextLayout(
                conciseCopy(slide.visualReframe, 16),
                sansBold,
                34f,
                withAlpha(p.text, flipEase),
                708,
                maxLines = 4,
                lineMult = 1.28f
            )
            canvas.save()
            canvas.translate(1060f, top + 86f + dy)
            reframeLayout.draw(canvas)
            canvas.restore()

            val pillH = 70f
            val pillGap = 16f
            val totalPillsH = labels.size * pillH + maxOf(0, labels.size - 1) * pillGap
            var py = bottom - 40f - totalPillsH + dy
            val detailAlphas = listOf(beat.detail1Alpha, beat.detail2Alpha, beat.detail3Alpha)
            for ((idx, lbl) in labels.withIndex()) {
                val pa = SlideBeatState.easeOutCubic(detailAlphas.getOrElse(idx) { 1f }) * flipEase
                if (pa > 0.02f) {
                    val pShift = (1f - pa) * 14f
                    val pr = RectF(1060f, py + pShift, 1768f, py + pillH + pShift)
                    drawCard(canvas, pr, withAlpha(p.surface, pa), withAlpha(p.border, pa), 1.5f, 14f, fill, stroke)
                    val checkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = sansBold
                        textSize = 26f
                        color = withAlpha(p.accent, pa)
                    }
                    val pillTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = sansBold
                        textSize = 25f
                        color = withAlpha(p.text, pa)
                    }
                    canvas.drawText("✓", 1086f, py + 45f + pShift, checkPaint)
                    val clipped = TextUtils.ellipsize(lbl, pillTextPaint, 625f, TextUtils.TruncateAt.END).toString()
                    canvas.drawText(clipped, 1124f, py + 45f + pShift, pillTextPaint)
                }
                py += pillH + pillGap
            }
        }
    }

    private fun drawThresholdRadar(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val top = 276f
        val bottom = 892f
        val radarCard = RectF(108f, top, 728f, bottom)
        drawCard(canvas, radarCard, p.surface, p.border, 2f, 24f, fill, stroke)

        val cx = 418f
        val cy = 536f
        val tEase = SlideBeatState.easeOutCubic(beat.tensionFocus)
        val fEase = SlideBeatState.easeOutCubic(beat.flipProgress)

        // Outer baseline ring
        stroke.color = withAlpha(p.border, beat.setupAlpha)
        stroke.strokeWidth = 2.5f
        stroke.pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
        canvas.drawCircle(cx, cy, 184f, stroke)
        stroke.pathEffect = null

        // Crosshairs
        stroke.color = withAlpha(p.border, beat.setupAlpha)
        stroke.strokeWidth = 1.5f
        canvas.drawLine(cx - 190f, cy, cx + 190f, cy, stroke)
        canvas.drawLine(cx, cy - 190f, cx, cy + 190f, stroke)

        // Middle tension ring appears as friction builds
        if (tEase > 0.02f) {
            fill.color = withAlpha(p.tensionSoft, tEase)
            canvas.drawCircle(cx, cy, 126f * (0.85f + 0.15f * tEase), fill)
            stroke.color = withAlpha(p.tension, tEase)
            stroke.strokeWidth = 2.5f
            canvas.drawCircle(cx, cy, 126f * (0.85f + 0.15f * tEase), stroke)
        }

        // Inner core lights up on THE FLIP
        if (fEase > 0.02f) {
            fill.color = withAlpha(p.accentSoft, fEase)
            canvas.drawCircle(cx, cy, 64f * (0.7f + 0.3f * fEase), fill)
            stroke.color = withAlpha(p.accent, fEase)
            stroke.strokeWidth = 3f + beat.settleGlow
            canvas.drawCircle(cx, cy, 64f * (0.7f + 0.3f * fEase), stroke)
        }

        // Documentary radar sweep wedge (visual candy while active)
        if (beat.isAnimatedFrame && tEase > 0.05f) {
            val sweepAngle = (beat.ambientTimeSec * 28f) % 360f
            val radarBounds = RectF(cx - 182f, cy - 182f, cx + 182f, cy + 182f)
            fill.color = withAlpha(if (fEase > 0.3f) p.accent else p.tension, 0.09f)
            canvas.drawArc(radarBounds, sweepAngle, 42f, true, fill)
        }

        // Progressive plotted markers
        fill.color = withAlpha(p.muted, beat.setupAlpha)
        canvas.drawCircle(cx + 142f, cy - 78f, 10f, fill)
        if (tEase > 0.02f) {
            fill.color = withAlpha(p.tension, tEase)
            canvas.drawCircle(cx + 90f, cy + 68f, 11f, fill)
        }
        if (fEase > 0.02f) {
            fill.color = withAlpha(p.accent, fEase)
            canvas.drawCircle(cx, cy, 12f + 2f * beat.settleGlow, fill)
        }

        // Legend items stagger progressively
        val legColors = listOf(p.muted, p.tension, p.accent)
        val legAlphas = listOf(beat.setupAlpha, tEase, fEase)
        var ly = 768f
        for (i in 0 until minOf(3, labels.size)) {
            val la = legAlphas[i]
            if (la > 0.02f) {
                val legPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = sansBold
                    textSize = 19f
                    color = withAlpha(p.text, la)
                }
                fill.color = withAlpha(legColors[i], la)
                canvas.drawCircle(156f, ly - 6f, 6.5f, fill)
                val txt = TextUtils.ellipsize(labels[i], legPaint, 510f, TextUtils.TruncateAt.END).toString()
                canvas.drawText(txt, 174f, ly, legPaint)
            }
            ly += 34f
        }

        // Right 3 Insight Blocks progressive reveal + spotlighting
        val blocks = listOf(
            Triple("FAMILIAR BASELINE", conciseCopy(slide.familiarAnchor, 15), 0),
            Triple("WHERE IT BREAKS", conciseCopy(slide.cognitiveTension, 15), 1),
            Triple("THE REFRAME", conciseCopy(slide.visualReframe, 15), 2)
        )
        val gap = 20f
        val cardH = (bottom - top - gap * 2f) / 3f
        var by = top
        for ((tag, body, mode) in blocks) {
            val r = RectF(772f, by, 1812f, by + cardH)
            val blockAlpha = when (mode) {
                0 -> beat.setupAlpha * beat.oldDimFactor
                1 -> tEase * beat.oldDimFactor
                else -> fEase
            }
            if (mode == 2 && fEase < 0.04f) {
                drawAnticipationCard(canvas, r, tag, "Building to the conceptual flip…", p, fill, stroke, tEase)
            } else if (blockAlpha > 0.02f) {
                val dy = if (mode == 2) (1f - fEase) * 18f else 0f
                val rr = RectF(r.left, r.top + dy, r.right, r.bottom + dy)
                when (mode) {
                    0 -> {
                        drawCard(canvas, rr, withAlpha(p.surface, blockAlpha), withAlpha(p.border, blockAlpha), 2f, 18f, fill, stroke)
                        drawKicker(canvas, tag, 808f, by + 40f + dy, withAlpha(p.muted, blockAlpha), size = 16f)
                    }
                    1 -> {
                        drawCard(canvas, rr, withAlpha(p.surface, blockAlpha), withAlpha(p.border, blockAlpha), 2f, 18f, fill, stroke)
                        fill.color = withAlpha(p.tension, blockAlpha)
                        canvas.drawRoundRect(RectF(772f, by + dy, 779f, by + cardH + dy), 4f, 4f, fill)
                        drawKicker(canvas, tag, 808f, by + 40f + dy, withAlpha(p.tension, blockAlpha), size = 16f)
                    }
                    else -> {
                        drawCard(canvas, rr, withAlpha(p.surfaceAlt, blockAlpha), withAlpha(p.accent, blockAlpha), 2.4f + beat.settleGlow, 18f, fill, stroke)
                        drawKicker(canvas, tag, 808f, by + 40f + dy, withAlpha(p.accent, blockAlpha), size = 16f)
                    }
                }
                val bl = buildTextLayout(body, if (mode == 2) sansBold else sansRegular, 26f, withAlpha(p.text, blockAlpha), 968, maxLines = 3, lineMult = 1.32f)
                canvas.save()
                canvas.translate(808f, by + 56f + dy)
                bl.draw(canvas)
                canvas.restore()
            }
            by += cardH + gap
        }
    }

    private fun drawConductorNetwork(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val hubRect = RectF(108f, 326f, 740f, 654f)
        drawCard(canvas, hubRect, withAlpha(p.surfaceAlt, beat.setupAlpha), withAlpha(p.accent, beat.setupAlpha), 3f, 24f, fill, stroke)
        drawKicker(canvas, "CONDUCTOR", 150f, 384f, withAlpha(p.accent, beat.setupAlpha), size = 17f)
        val hubLayout = buildTextLayout(conciseCopy(slide.screenHeadline, 10), sansBold, 40f, withAlpha(p.text, beat.setupAlpha), 548, maxLines = 4, lineMult = 1.18f)
        canvas.save()
        canvas.translate(150f, 408f)
        hubLayout.draw(canvas)
        canvas.restore()

        val spokeCentersY = listOf(338f, 490f, 642f)
        val spokeAlphas = listOf(
            SlideBeatState.easeOutCubic(beat.detail1Alpha),
            SlideBeatState.easeOutCubic(beat.detail2Alpha),
            SlideBeatState.easeOutCubic(beat.detail3Alpha)
        )
        val hubOutX = 740f
        val hubOutY = 490f
        val spokeInX = 940f

        for (i in 0 until 3) {
            val sa = spokeAlphas[i]
            val sy = spokeCentersY[i]
            stroke.color = withAlpha(p.accent, maxOf(0.16f, sa))
            stroke.strokeWidth = if (sa > 0.3f) 4f else 2f
            val path = Path().apply {
                moveTo(hubOutX, hubOutY)
                cubicTo(hubOutX + 95f, hubOutY, spokeInX - 95f, sy, spokeInX, sy)
            }
            canvas.drawPath(path, stroke)
            if (sa > 0.05f) {
                fill.color = withAlpha(p.accent, sa)
                canvas.drawCircle(spokeInX, sy, 6f, fill)
                if (beat.isAnimatedFrame && sa > 0.4f) {
                    val u = ((beat.ambientTimeSec * 0.55f + i * 0.33f) % 1.0f + 1.0f) % 1.0f
                    val inv = 1f - u
                    val cx1 = hubOutX + 95f
                    val cx2 = spokeInX - 95f
                    val px = inv*inv*inv*hubOutX + 3f*inv*inv*u*cx1 + 3f*inv*u*u*cx2 + u*u*u*spokeInX
                    val py = inv*inv*inv*hubOutY + 3f*inv*inv*u*hubOutY + 3f*inv*u*u*sy + u*u*u*sy
                    fill.color = withAlpha(p.accentSoft, sa * 1.8f)
                    canvas.drawCircle(px, py, 12f, fill)
                    fill.color = withAlpha(p.text, sa * 0.9f)
                    canvas.drawCircle(px, py, 5f, fill)
                }
            }
        }
        fill.color = withAlpha(p.accent, beat.setupAlpha)
        canvas.drawCircle(hubOutX, hubOutY, 7f, fill)

        for (i in 0 until 3) {
            val sa = spokeAlphas[i]
            val cy = spokeCentersY[i]
            val sr = RectF(spokeInX, cy - 58f, 1812f, cy + 58f)
            if (sa < 0.04f) {
                drawCard(canvas, sr, withAlpha(p.surface, 0.25f), withAlpha(p.border, 0.35f), 1.5f, 18f, fill, stroke)
            } else {
                val dx = (1f - sa) * 24f
                val shifted = RectF(sr.left + dx, sr.top, sr.right + dx, sr.bottom)
                drawCard(canvas, shifted, withAlpha(p.surface, sa), withAlpha(p.border, sa), 2f, 18f, fill, stroke)
                val badge = RectF(spokeInX + 28f + dx, cy - 28f, spokeInX + 90f + dx, cy + 28f)
                fill.color = withAlpha(p.accentSoft, sa)
                canvas.drawRoundRect(badge, 10f, 10f, fill)
                val idxPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = sansBold
                    textSize = 22f
                    color = withAlpha(p.accent, sa)
                    textAlign = Paint.Align.CENTER
                }
                val spokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = sansBold
                    textSize = 30f
                    color = withAlpha(p.text, sa)
                }
                canvas.drawText("0${i + 1}", badge.centerX(), cy + 8f, idxPaint)
                val lbl = labels.getOrElse(i) { "Station ${i + 1}" }
                val clipped = TextUtils.ellipsize(lbl, spokePaint, 720f, TextUtils.TruncateAt.END).toString()
                canvas.drawText(clipped, spokeInX + 114f + dx, cy + 10f, spokePaint)
            }
        }

        val bannerRect = RectF(108f, 738f, 1812f, 892f)
        val fEase = SlideBeatState.easeOutCubic(beat.flipProgress)
        if (fEase < 0.04f) {
            drawAnticipationCard(canvas, bannerRect, "MENTAL MODEL SHIFT", "Connecting stations before the shift…", p, fill, stroke, beat.tensionFocus)
        } else {
            val dy = (1f - fEase) * 20f
            drawBanner(canvas, RectF(bannerRect.left, bannerRect.top + dy, bannerRect.right, bannerRect.bottom + dy), "MENTAL MODEL SHIFT", conciseCopy(slide.visualReframe, 18), p, fill, stroke, fEase)
        }
    }

    private fun drawValueInversion(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val oldAlpha = (beat.setupAlpha * beat.oldDimFactor).coerceIn(0f, 1f)
        val tEase = SlideBeatState.easeOutCubic(beat.tensionFocus)
        val fEase = SlideBeatState.easeOutCubic(beat.flipProgress)

        // Row 1: Collapsing Cost bar contracts dynamically as tension builds
        val r1 = RectF(108f, 276f, 1812f, 466f)
        drawCard(canvas, r1, withAlpha(p.surface, oldAlpha), withAlpha(p.border, oldAlpha), 2f, 20f, fill, stroke)
        drawKicker(canvas, "COLLAPSING COST / OLD BOTTLENECK", 146f, 318f, withAlpha(p.tension, oldAlpha), size = 16f)
        val tLayout = buildTextLayout(conciseCopy(slide.cognitiveTension, 16), sansRegular, 27f, withAlpha(p.text, oldAlpha), 1628, maxLines = 2, lineMult = 1.30f)
        canvas.save()
        canvas.translate(146f, 334f)
        tLayout.draw(canvas)
        canvas.restore()

        val track1 = RectF(146f, 424f, 1774f, 444f)
        fill.color = withAlpha(p.bg, oldAlpha)
        canvas.drawRoundRect(track1, 10f, 10f, fill)
        val oldFillRatio = 0.72f - 0.48f * tEase
        fill.color = withAlpha(p.tension, oldAlpha)
        canvas.drawRoundRect(RectF(146f, 424f, 146f + track1.width() * oldFillRatio, 444f), 10f, 10f, fill)

        // Row 2: New Scarcity / Leverage sweeps smoothly from 0% -> 92% on the flip!
        val r2 = RectF(108f, 492f, 1812f, 682f)
        if (fEase < 0.04f) {
            drawAnticipationCard(canvas, r2, "NEW SCARCITY / COMPOUNDING LEVERAGE", "Inverting the cost curve…", p, fill, stroke, tEase)
        } else {
            drawCard(canvas, r2, withAlpha(p.surfaceAlt, fEase), withAlpha(p.accent, fEase), 2.2f + beat.settleGlow, 20f, fill, stroke)
            drawKicker(canvas, "NEW SCARCITY / COMPOUNDING LEVERAGE", 146f, 534f, withAlpha(p.accent, fEase), size = 16f)
            val vLayout = buildTextLayout(conciseCopy(slide.visualReframe, 16), sansBold, 28f, withAlpha(p.text, fEase), 1628, maxLines = 2, lineMult = 1.30f)
            canvas.save()
            canvas.translate(146f, 550f)
            vLayout.draw(canvas)
            canvas.restore()

            val track2 = RectF(146f, 640f, 1774f, 660f)
            fill.color = withAlpha(p.bg, fEase)
            canvas.drawRoundRect(track2, 10f, 10f, fill)
            val barEnd = 146f + track2.width() * (0.92f * fEase)
            fill.color = withAlpha(p.accent, fEase)
            canvas.drawRoundRect(RectF(146f, 640f, barEnd, 660f), 10f, 10f, fill)
            if (beat.isAnimatedFrame && fEase > 0.6f) {
                val glintPhase = (beat.ambientTimeSec * 0.45f) % 1.0f
                val gx = 146f + (barEnd - 146f) * glintPhase
                fill.color = withAlpha(Color.WHITE, 0.28f * fEase)
                canvas.drawRoundRect(RectF(maxOf(146f, gx - 45f), 640f, minOf(barEnd, gx + 45f), 660f), 10f, 10f, fill)
            }
        }

        // Bottom 3 Pillars stagger cleanly
        val gap = 22f
        val colW = (1704f - gap * 2f) / 3f
        val pAlphas = listOf(beat.detail1Alpha, beat.detail2Alpha, beat.detail3Alpha)
        for (i in 0 until 3) {
            val pa = SlideBeatState.easeOutCubic(pAlphas[i]) * fEase
            if (pa <= 0.02f) continue
            val dy = (1f - pa) * 16f
            val left = 108f + i * (colW + gap)
            val pr = RectF(left, 712f + dy, left + colW, 892f + dy)
            drawCard(canvas, pr, withAlpha(p.surfaceAlt, pa), withAlpha(p.border, pa), 2f, 18f, fill, stroke)
            val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = sansBold
                textSize = 26f
                color = withAlpha(p.accent, pa)
            }
            canvas.drawText("0${i + 1}", left + 30f, 764f + dy, numPaint)
            val lbl = labels.getOrElse(i) { "Pillar ${i + 1}" }
            val pl = buildTextLayout(lbl, sansBold, 27f, withAlpha(p.text, pa), (colW - 60f).toInt(), maxLines = 2, lineMult = 1.25f)
            canvas.save()
            canvas.translate(left + 30f, 782f + dy)
            pl.draw(canvas)
            canvas.restore()
        }
    }

    private fun drawActionRoadmap(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        beat: SlideBeatState
    ) {
        val fEase = SlideBeatState.easeOutCubic(maxOf(beat.setupAlpha * 0.85f, beat.flipProgress))
        drawBanner(canvas, RectF(108f, 276f, 1812f, 434f), "THE NEW PLAYBOOK", conciseCopy(slide.visualReframe, 18), p, fill, stroke, fEase)

        val arrowSpace = 68f
        val colW = (1704f - arrowSpace * 2f) / 3f
        val stepAlphas = listOf(
            SlideBeatState.easeOutCubic(beat.detail1Alpha),
            SlideBeatState.easeOutCubic(beat.detail2Alpha),
            SlideBeatState.easeOutCubic(beat.detail3Alpha)
        )

        for (i in 0 until 3) {
            val sa = stepAlphas[i]
            val left = 108f + i * (colW + arrowSpace)
            val cr = RectF(left, 472f, left + colW, 888f)
            if (sa < 0.04f) {
                drawCard(canvas, cr, withAlpha(p.surface, 0.25f), withAlpha(p.border, 0.35f), 1.5f, 22f, fill, stroke)
            } else {
                val dy = (1f - sa) * 24f
                val shifted = RectF(cr.left, cr.top + dy, cr.right, cr.bottom + dy)
                drawCard(canvas, shifted, withAlpha(p.surface, sa), withAlpha(p.accent, sa * (0.45f + 0.55f * beat.settleGlow)), 2f, 22f, fill, stroke)

                val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = sansBold
                    textSize = 30f
                    color = withAlpha(p.accent, sa)
                    textAlign = Paint.Align.CENTER
                }
                val badge = RectF(left + 38f, 514f + dy, left + 104f, 580f + dy)
                fill.color = withAlpha(p.accentSoft, sa)
                canvas.drawRoundRect(badge, 14f, 14f, fill)
                canvas.drawText("0${i + 1}", badge.centerX(), 558f + dy, numPaint)

                val lbl = labels.getOrElse(i) { "Step ${i + 1}" }
                val sl = buildTextLayout(lbl, sansBold, 34f, withAlpha(p.text, sa), (colW - 76f).toInt(), maxLines = 4, lineMult = 1.25f)
                canvas.save()
                canvas.translate(left + 38f, 616f + dy)
                sl.draw(canvas)
                canvas.restore()

                if (i < 2 && stepAlphas[i + 1] > 0.05f) {
                    val arrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = sansBold
                        textSize = 44f
                        color = withAlpha(p.accent, stepAlphas[i + 1])
                        textAlign = Paint.Align.CENTER
                    }
                    canvas.drawText("→", left + colW + arrowSpace / 2f, 694f, arrowPaint)
                }
            }
        }
    }

    private fun drawAnticipationCard(
        canvas: Canvas,
        rect: RectF,
        kicker: String,
        subtext: String,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        pulse: Float
    ) {
        val alpha = 0.25f + 0.20f * pulse
        fill.color = withAlpha(p.surface, alpha)
        canvas.drawRoundRect(rect, 20f, 20f, fill)
        stroke.color = withAlpha(p.accent, 0.22f + 0.35f * pulse)
        stroke.strokeWidth = 2f
        stroke.pathEffect = DashPathEffect(floatArrayOf(14f, 12f), 0f)
        canvas.drawRoundRect(rect, 20f, 20f, stroke)
        stroke.pathEffect = null
        drawKicker(canvas, kicker, rect.left + 36f, rect.top + 48f, withAlpha(p.muted, 0.7f), size = 15f)
        val hint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansRegular
            textSize = 23f
            color = withAlpha(p.muted, 0.55f + 0.25f * pulse)
        }
        canvas.drawText(subtext, rect.left + 36f, rect.top + 88f, hint)
    }

    private fun drawBanner(
        canvas: Canvas,
        rect: RectF,
        kicker: String,
        body: String,
        p: Palette,
        fill: Paint,
        stroke: Paint,
        alpha: Float = 1f
    ) {
        if (alpha <= 0.02f) return
        drawCard(canvas, rect, withAlpha(p.surface, alpha), withAlpha(p.border, alpha), 1.5f, 16f, fill, stroke)
        fill.color = withAlpha(p.accent, alpha)
        canvas.drawRoundRect(RectF(rect.left, rect.top, rect.left + 7f, rect.bottom), 4f, 4f, fill)
        drawKicker(canvas, kicker, rect.left + 36f, rect.top + 40f, withAlpha(p.accent, alpha), size = 15f)
        val bl = buildTextLayout(body, sansMedium, 28f, withAlpha(p.text, alpha), (rect.width() - 72f).toInt(), maxLines = 2, lineMult = 1.34f)
        canvas.save()
        canvas.translate(rect.left + 36f, rect.top + 56f)
        bl.draw(canvas)
        canvas.restore()
    }

    private fun drawFooter(
        canvas: Canvas,
        slideNumber: Int,
        totalSlides: Int,
        deckTitle: String,
        p: Palette,
        fill: Paint
    ) {
        val footPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansMedium
            textSize = 18f
            color = p.muted
        }
        val leftTitle = TextUtils.ellipsize(deckTitle, footPaint, 720f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(leftTitle, 108f, 1044f, footPaint)

        val counter = "%02d / %02d".format(slideNumber.coerceAtLeast(1), totalSlides.coerceAtLeast(1))
        val counterW = footPaint.measureText(counter)
        canvas.drawText(counter, 1812f - counterW, 1044f, footPaint)

        val trackRight = 1812f - counterW - 22f
        val trackLeft = trackRight - 200f
        val trackRect = RectF(trackLeft, 1036f, trackRight, 1041f)
        fill.color = p.border
        canvas.drawRoundRect(trackRect, 3f, 3f, fill)

        val ratio = (slideNumber.toFloat() / maxOf(1, totalSlides).toFloat()).coerceIn(0.06f, 1f)
        fill.color = p.accent
        canvas.drawRoundRect(RectF(trackLeft, 1036f, trackLeft + trackRect.width() * ratio, 1041f), 3f, 3f, fill)
    }

    private fun drawCard(
        canvas: Canvas,
        rect: RectF,
        bgColor: Int,
        borderColor: Int,
        borderWidth: Float,
        radius: Float,
        fill: Paint,
        stroke: Paint
    ) {
        val cardAlpha = Color.alpha(bgColor) / 255f
        if (cardAlpha > 0.08f) {
            fill.color = Color.argb((42 * cardAlpha).roundToInt(), 2, 4, 10)
            canvas.drawRoundRect(
                RectF(rect.left + 2f, rect.top + 8f, rect.right + 2f, rect.bottom + 12f),
                radius, radius, fill
            )
        }
        fill.color = bgColor
        canvas.drawRoundRect(rect, radius, radius, fill)

        // Subtle glassmorphism top-edge specular gleam
        if (cardAlpha > 0.15f && rect.width() > radius * 3f) {
            val inset = minOf(radius, rect.width() * 0.25f)
            stroke.strokeWidth = 1.4f
            stroke.shader = LinearGradient(
                rect.left + inset, rect.top + 1.5f, rect.right - inset, rect.top + 1.5f,
                intArrayOf(Color.TRANSPARENT, Color.argb((46 * cardAlpha).roundToInt(), 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(rect.left + inset, rect.top + 1.5f, rect.right - inset, rect.top + 1.5f, stroke)
            stroke.shader = null
        }

        stroke.color = borderColor
        stroke.strokeWidth = borderWidth
        canvas.drawRoundRect(rect, radius, radius, stroke)
    }

    private fun drawKicker(
        canvas: Canvas,
        text: String,
        x: Float,
        baselineY: Float,
        color: Int,
        size: Float = 18f
    ) {
        val kp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = size
            letterSpacing = 0.14f
            this.color = color
        }
        canvas.drawText(text, x, baselineY, kp)
    }

    private fun buildTextLayout(
        text: String,
        typeface: Typeface,
        textSizePx: Float,
        color: Int,
        maxWidthPx: Int,
        maxLines: Int,
        lineMult: Float = 1.25f
    ): StaticLayout {
        val safeText = text.trim()
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            this.textSize = textSizePx
            this.color = color
        }
        return StaticLayout.Builder.obtain(safeText, 0, safeText.length, tp, maxOf(80, maxWidthPx))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineMult)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
    }
}
