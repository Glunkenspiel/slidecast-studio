package com.slidecast.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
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

/**
 * Deterministic 100% native Android Canvas 1920x1080 renderer for all 6 EpiphanySlide layouts.
 * Eliminates detached-WebView tile-freezing and display-DPI scaling bugs on Android 15 / One UI.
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
        slideTheme: String
    ): Bitmap {
        val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawSlide(canvas, slide.copy(slideNumber = slideIndexOneBased), totalSlides, deckTitle, slideTheme)
        return bmp
    }

    fun drawSlide(
        canvas: Canvas,
        slide: EpiphanySlide,
        totalSlides: Int,
        deckTitle: String,
        slideTheme: String
    ) {
        val p = PALETTES[slideTheme] ?: PALETTES.getValue("obsidian")
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        // 1. Base background + ambient corner glows
        canvas.drawColor(p.bg)

        fill.shader = RadialGradient(
            1690f, 86f, 820f,
            p.accentSoft, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fill)

        fill.shader = RadialGradient(
            230f, 994f, 680f,
            p.accentAltSoft, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fill)
        fill.shader = null

        val labels = slide.screenVisualElements
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
            .ifEmpty { listOf("Old Habit", "Hidden Friction", "New Leverage") }

        // 2. Header (for non-title slides)
        if (slide.layoutType != "title") {
            drawHeader(canvas, slide, p, fill)
        }

        // 3. Layout body
        when (slide.layoutType) {
            "title" -> drawTitleLayout(canvas, slide, labels, p, fill, stroke)
            "before-after-flip" -> drawBeforeAfterFlip(canvas, slide, labels, p, fill, stroke)
            "threshold-radar" -> drawThresholdRadar(canvas, slide, labels, p, fill, stroke)
            "conductor-network" -> drawConductorNetwork(canvas, slide, labels, p, fill, stroke)
            "value-inversion" -> drawValueInversion(canvas, slide, labels, p, fill, stroke)
            else -> drawActionRoadmap(canvas, slide, labels, p, fill, stroke)
        }

        // 4. Footer with deck title + progress indicator (sits cleanly at bottom edges)
        drawFooter(canvas, slide.slideNumber, totalSlides, deckTitle, p, fill)
    }

    private fun drawHeader(canvas: Canvas, slide: EpiphanySlide, p: Palette, fill: Paint) {
        val tagText = slide.layoutType.replace('-', ' ').uppercase()
        val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 17f
            letterSpacing = 0.13f
            color = p.accent
        }
        val tagW = tagPaint.measureText(tagText) + 32f
        val tagRect = RectF(108f, 68f, 108f + tagW, 106f)
        fill.color = p.accentSoft
        canvas.drawRoundRect(tagRect, 8f, 8f, fill)
        canvas.drawText(tagText, 124f, 93f, tagPaint)

        val crumbPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansMedium
            textSize = 22f
            color = p.muted
        }
        val crumb = TextUtils.ellipsize(slide.title, crumbPaint, 1200f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(crumb, 108f + tagW + 20f, 94f, crumbPaint)

        // Headline (auto-fit 68f -> 54f to fit <= 2 lines cleanly)
        val headline = slide.screenHeadline.ifBlank { slide.title }
        var headSize = 68f
        var layout = buildTextLayout(headline, sansBold, headSize, p.text, 1704, maxLines = 2, lineMult = 1.06f)
        if (layout.lineCount > 2 || headline.length > 48) {
            headSize = 56f
            layout = buildTextLayout(headline, sansBold, headSize, p.text, 1704, maxLines = 2, lineMult = 1.06f)
        }
        canvas.save()
        canvas.translate(108f, 122f)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawTitleLayout(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        // Eyebrow
        val eyePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 22f
            letterSpacing = 0.18f
            color = p.accent
        }
        canvas.drawText(slide.title.uppercase(), 108f, 200f, eyePaint)

        // Hero headline
        val heroText = slide.screenHeadline.ifBlank { slide.title }
        val heroSize = if (heroText.length > 46) 78f else 92f
        val heroLayout = buildTextLayout(heroText, sansBold, heroSize, p.text, 1620, maxLines = 3, lineMult = 1.05f)
        val heroY = 234f
        canvas.save()
        canvas.translate(108f, heroY)
        heroLayout.draw(canvas)
        canvas.restore()

        // Subtitle (visualReframe)
        val subY = heroY + heroLayout.height + 34f
        val subLayout = buildTextLayout(
            slide.visualReframe,
            sansRegular,
            36f,
            p.muted,
            1420,
            maxLines = 3,
            lineMult = 1.35f
        )
        canvas.save()
        canvas.translate(108f, subY)
        subLayout.draw(canvas)
        canvas.restore()

        // Chips row
        val chipY = minOf(800f, subY + subLayout.height + 54f)
        val chipTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 26f
            color = p.text
        }
        var cx = 108f
        for (lbl in labels) {
            val tw = chipTextPaint.measureText(lbl)
            val cw = tw + 82f
            if (cx + cw > 1812f) break
            val rect = RectF(cx, chipY, cx + cw, chipY + 72f)
            fill.color = p.surface
            canvas.drawRoundRect(rect, 16f, 16f, fill)
            stroke.color = p.border
            stroke.strokeWidth = 2f
            canvas.drawRoundRect(rect, 16f, 16f, stroke)

            fill.color = p.accent
            canvas.drawCircle(cx + 32f, chipY + 36f, 7f, fill)
            canvas.drawText(lbl, cx + 52f, chipY + 45f, chipTextPaint)
            cx += cw + 22f
        }
    }

    private fun drawBeforeAfterFlip(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        val top = 276f
        val bottom = 892f
        val leftRect = RectF(108f, top, 876f, bottom)
        val rightRect = RectF(1016f, top, 1812f, bottom)

        // Left Card: OLD MENTAL MODEL
        drawCard(canvas, leftRect, p.surface, p.border, 2f, 24f, fill, stroke)
        drawKicker(canvas, "OLD MENTAL MODEL", 152f, top + 54f, p.tension)

        val anchorLayout = buildTextLayout(
            slide.familiarAnchor,
            sansRegular,
            30f,
            p.muted,
            680,
            maxLines = 5,
            lineMult = 1.34f
        )
        canvas.save()
        canvas.translate(152f, top + 82f)
        anchorLayout.draw(canvas)
        canvas.restore()

        // Tension Callout at bottom of left card
        val tensionLayout = buildTextLayout(
            slide.cognitiveTension,
            sansMedium,
            25f,
            p.text,
            628,
            maxLines = 4,
            lineMult = 1.34f
        )
        val calloutH = maxOf(154f, tensionLayout.height + 76f)
        val calloutTop = bottom - 40f - calloutH
        val calloutRect = RectF(152f, calloutTop, 832f, bottom - 40f)
        fill.color = p.tensionSoft
        canvas.drawRoundRect(calloutRect, 14f, 14f, fill)
        fill.color = p.tension
        canvas.drawRoundRect(RectF(152f, calloutTop, 159f, bottom - 40f), 4f, 4f, fill)
        drawKicker(canvas, "THE HIDDEN TRAP", 178f, calloutTop + 34f, p.tension, size = 15f)
        canvas.save()
        canvas.translate(178f, calloutTop + 50f)
        tensionLayout.draw(canvas)
        canvas.restore()

        // Center Flip Badge
        val midX = 946f
        val midY = (top + bottom) / 2f - 10f
        fill.color = p.accent
        canvas.drawCircle(midX, midY, 38f, fill)
        stroke.color = p.bg
        stroke.strokeWidth = 4f
        stroke.strokeCap = Paint.Cap.ROUND
        // Upper right-pointing arrow & lower left-pointing arrow
        canvas.drawLine(midX - 16f, midY - 8f, midX + 16f, midY - 8f, stroke)
        canvas.drawLine(midX + 8f, midY - 16f, midX + 16f, midY - 8f, stroke)
        canvas.drawLine(midX + 8f, midY, midX + 16f, midY - 8f, stroke)
        canvas.drawLine(midX + 16f, midY + 8f, midX - 16f, midY + 8f, stroke)
        canvas.drawLine(midX - 8f, midY, midX - 16f, midY + 8f, stroke)
        canvas.drawLine(midX - 8f, midY + 16f, midX - 16f, midY + 8f, stroke)

        val flipLbl = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 15f
            letterSpacing = 0.14f
            color = p.accent
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("THE FLIP", midX, midY + 66f, flipLbl)

        // Right Card: NEW MENTAL MODEL
        drawCard(canvas, rightRect, p.surfaceAlt, p.accent, 2.5f, 24f, fill, stroke)
        drawKicker(canvas, "NEW MENTAL MODEL", 1060f, top + 54f, p.accent)

        val reframeLayout = buildTextLayout(
            slide.visualReframe,
            sansBold,
            33f,
            p.text,
            708,
            maxLines = 4,
            lineMult = 1.28f
        )
        canvas.save()
        canvas.translate(1060f, top + 82f)
        reframeLayout.draw(canvas)
        canvas.restore()

        // 3 Pills at bottom of right card
        val pillH = 70f
        val pillGap = 16f
        val totalPillsH = labels.size * pillH + maxOf(0, labels.size - 1) * pillGap
        var py = bottom - 40f - totalPillsH
        val checkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 26f
            color = p.accent
        }
        val pillTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 25f
            color = p.text
        }
        for (lbl in labels) {
            val pr = RectF(1060f, py, 1768f, py + pillH)
            drawCard(canvas, pr, p.surface, p.border, 1.5f, 14f, fill, stroke)
            canvas.drawText("✓", 1086f, py + 45f, checkPaint)
            val clipped = TextUtils.ellipsize(lbl, pillTextPaint, 625f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(clipped, 1124f, py + 45f, pillTextPaint)
            py += pillH + pillGap
        }
    }

    private fun drawThresholdRadar(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        val top = 276f
        val bottom = 892f
        val radarCard = RectF(108f, top, 728f, bottom)
        drawCard(canvas, radarCard, p.surface, p.border, 2f, 24f, fill, stroke)

        val cx = 418f
        val cy = 536f
        // Outer dashed ring
        stroke.color = p.border
        stroke.strokeWidth = 2.5f
        stroke.pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
        canvas.drawCircle(cx, cy, 184f, stroke)
        stroke.pathEffect = null

        // Middle tension ring
        fill.color = p.tensionSoft
        canvas.drawCircle(cx, cy, 126f, fill)
        stroke.color = p.tension
        stroke.strokeWidth = 2.5f
        canvas.drawCircle(cx, cy, 126f, stroke)

        // Inner accent core
        fill.color = p.accentSoft
        canvas.drawCircle(cx, cy, 64f, fill)
        stroke.color = p.accent
        stroke.strokeWidth = 3f
        canvas.drawCircle(cx, cy, 64f, stroke)

        // Crosshairs
        stroke.color = p.border
        stroke.strokeWidth = 1.5f
        canvas.drawLine(cx - 190f, cy, cx + 190f, cy, stroke)
        canvas.drawLine(cx, cy - 190f, cx, cy + 190f, stroke)

        // Plotted nodes
        fill.color = p.muted
        canvas.drawCircle(cx + 142f, cy - 78f, 10f, fill)
        fill.color = p.tension
        canvas.drawCircle(cx + 90f, cy + 68f, 11f, fill)
        fill.color = p.accent
        canvas.drawCircle(cx, cy, 12f, fill)

        // Legend items along bottom of radar card
        val legColors = listOf(p.muted, p.tension, p.accent)
        val legPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 19f
            color = p.text
        }
        var ly = 768f
        for (i in 0 until minOf(3, labels.size)) {
            fill.color = legColors[i]
            canvas.drawCircle(156f, ly - 6f, 6.5f, fill)
            val txt = TextUtils.ellipsize(labels[i], legPaint, 510f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(txt, 174f, ly, legPaint)
            ly += 34f
        }

        // Right 3 Insight Blocks
        val blocks = listOf(
            Triple("FAMILIAR BASELINE", slide.familiarAnchor, 0),
            Triple("WHERE IT BREAKS", slide.cognitiveTension, 1),
            Triple("THE REFRAME", slide.visualReframe, 2)
        )
        val gap = 20f
        val cardH = (bottom - top - gap * 2f) / 3f
        var by = top
        for ((tag, body, mode) in blocks) {
            val r = RectF(772f, by, 1812f, by + cardH)
            when (mode) {
                0 -> {
                    drawCard(canvas, r, p.surface, p.border, 2f, 18f, fill, stroke)
                    drawKicker(canvas, tag, 808f, by + 40f, p.muted, size = 16f)
                }
                1 -> {
                    drawCard(canvas, r, p.surface, p.border, 2f, 18f, fill, stroke)
                    fill.color = p.tension
                    canvas.drawRoundRect(RectF(772f, by, 779f, by + cardH), 4f, 4f, fill)
                    drawKicker(canvas, tag, 808f, by + 40f, p.tension, size = 16f)
                }
                else -> {
                    drawCard(canvas, r, p.surfaceAlt, p.accent, 2.2f, 18f, fill, stroke)
                    drawKicker(canvas, tag, 808f, by + 40f, p.accent, size = 16f)
                }
            }
            val bl = buildTextLayout(body, if (mode == 2) sansBold else sansRegular, 26f, p.text, 968, maxLines = 3, lineMult = 1.32f)
            canvas.save()
            canvas.translate(808f, by + 56f)
            bl.draw(canvas)
            canvas.restore()
            by += cardH + gap
        }
    }

    private fun drawConductorNetwork(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        // Left Hub Node
        val hubRect = RectF(108f, 326f, 740f, 654f)
        drawCard(canvas, hubRect, p.surfaceAlt, p.accent, 3f, 24f, fill, stroke)
        drawKicker(canvas, "CONDUCTOR", 150f, 384f, p.accent, size = 17f)
        val hubLayout = buildTextLayout(slide.screenHeadline, sansBold, 40f, p.text, 548, maxLines = 4, lineMult = 1.18f)
        canvas.save()
        canvas.translate(150f, 408f)
        hubLayout.draw(canvas)
        canvas.restore()

        // Right 3 Spoke Nodes
        val spokeCentersY = listOf(338f, 490f, 642f)
        val hubOutX = 740f
        val hubOutY = 490f
        val spokeInX = 940f

        stroke.color = p.accent
        stroke.strokeWidth = 4f
        for (sy in spokeCentersY) {
            val path = Path().apply {
                moveTo(hubOutX, hubOutY)
                cubicTo(hubOutX + 95f, hubOutY, spokeInX - 95f, sy, spokeInX, sy)
            }
            canvas.drawPath(path, stroke)
            fill.color = p.accent
            canvas.drawCircle(spokeInX, sy, 6f, fill)
        }
        fill.color = p.accent
        canvas.drawCircle(hubOutX, hubOutY, 7f, fill)

        val idxPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 22f
            color = p.accent
            textAlign = Paint.Align.CENTER
        }
        val spokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 30f
            color = p.text
        }
        for (i in 0 until 3) {
            val cy = spokeCentersY[i]
            val sr = RectF(spokeInX, cy - 58f, 1812f, cy + 58f)
            drawCard(canvas, sr, p.surface, p.border, 2f, 18f, fill, stroke)
            val badge = RectF(spokeInX + 28f, cy - 28f, spokeInX + 90f, cy + 28f)
            fill.color = p.accentSoft
            canvas.drawRoundRect(badge, 10f, 10f, fill)
            canvas.drawText("0${i + 1}", badge.centerX(), cy + 8f, idxPaint)

            val lbl = labels.getOrElse(i) { "Station ${i + 1}" }
            val clipped = TextUtils.ellipsize(lbl, spokePaint, 720f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(clipped, spokeInX + 114f, cy + 10f, spokePaint)
        }

        // Bottom Reframe Banner
        drawBanner(canvas, RectF(108f, 738f, 1812f, 892f), "MENTAL MODEL SHIFT", slide.visualReframe, p, fill, stroke)
    }

    private fun drawValueInversion(
        canvas: Canvas,
        slide: EpiphanySlide,
        labels: List<String>,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        // Row 1: Collapsing Cost
        val r1 = RectF(108f, 276f, 1812f, 466f)
        drawCard(canvas, r1, p.surface, p.border, 2f, 20f, fill, stroke)
        drawKicker(canvas, "COLLAPSING COST / OLD BOTTLENECK", 146f, 318f, p.tension, size = 16f)
        val tLayout = buildTextLayout(slide.cognitiveTension, sansRegular, 27f, p.text, 1628, maxLines = 2, lineMult = 1.30f)
        canvas.save()
        canvas.translate(146f, 334f)
        tLayout.draw(canvas)
        canvas.restore()

        val track1 = RectF(146f, 424f, 1774f, 444f)
        fill.color = p.bg
        canvas.drawRoundRect(track1, 10f, 10f, fill)
        fill.color = p.tension
        canvas.drawRoundRect(RectF(146f, 424f, 146f + track1.width() * 0.24f, 444f), 10f, 10f, fill)

        // Row 2: New Scarcity / Leverage
        val r2 = RectF(108f, 492f, 1812f, 682f)
        drawCard(canvas, r2, p.surface, p.border, 2f, 20f, fill, stroke)
        drawKicker(canvas, "NEW SCARCITY / COMPOUNDING LEVERAGE", 146f, 534f, p.accent, size = 16f)
        val vLayout = buildTextLayout(slide.visualReframe, sansBold, 28f, p.text, 1628, maxLines = 2, lineMult = 1.30f)
        canvas.save()
        canvas.translate(146f, 550f)
        vLayout.draw(canvas)
        canvas.restore()

        val track2 = RectF(146f, 640f, 1774f, 660f)
        fill.color = p.bg
        canvas.drawRoundRect(track2, 10f, 10f, fill)
        fill.color = p.accent
        canvas.drawRoundRect(RectF(146f, 640f, 146f + track2.width() * 0.92f, 660f), 10f, 10f, fill)

        // Bottom 3 Pillars
        val gap = 22f
        val colW = (1704f - gap * 2f) / 3f
        val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 26f
            color = p.accent
        }
        for (i in 0 until 3) {
            val left = 108f + i * (colW + gap)
            val pr = RectF(left, 712f, left + colW, 892f)
            drawCard(canvas, pr, p.surfaceAlt, p.border, 2f, 18f, fill, stroke)
            canvas.drawText("0${i + 1}", left + 30f, 764f, numPaint)
            val lbl = labels.getOrElse(i) { "Pillar ${i + 1}" }
            val pl = buildTextLayout(lbl, sansBold, 27f, p.text, (colW - 60f).toInt(), maxLines = 2, lineMult = 1.25f)
            canvas.save()
            canvas.translate(left + 30f, 782f)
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
        stroke: Paint
    ) {
        drawBanner(canvas, RectF(108f, 276f, 1812f, 434f), "THE NEW PLAYBOOK", slide.visualReframe, p, fill, stroke)

        val arrowSpace = 68f
        val colW = (1704f - arrowSpace * 2f) / 3f
        val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 30f
            color = p.accent
            textAlign = Paint.Align.CENTER
        }
        val arrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansBold
            textSize = 44f
            color = p.accent
            textAlign = Paint.Align.CENTER
        }

        for (i in 0 until 3) {
            val left = 108f + i * (colW + arrowSpace)
            val cr = RectF(left, 472f, left + colW, 888f)
            drawCard(canvas, cr, p.surface, p.border, 2f, 22f, fill, stroke)

            val badge = RectF(left + 38f, 514f, left + 104f, 580f)
            fill.color = p.accentSoft
            canvas.drawRoundRect(badge, 14f, 14f, fill)
            canvas.drawText("0${i + 1}", badge.centerX(), 558f, numPaint)

            val lbl = labels.getOrElse(i) { "Step ${i + 1}" }
            val sl = buildTextLayout(lbl, sansBold, 34f, p.text, (colW - 76f).toInt(), maxLines = 4, lineMult = 1.25f)
            canvas.save()
            canvas.translate(left + 38f, 616f)
            sl.draw(canvas)
            canvas.restore()

            if (i < 2) {
                canvas.drawText("→", left + colW + arrowSpace / 2f, 694f, arrowPaint)
            }
        }
    }

    private fun drawBanner(
        canvas: Canvas,
        rect: RectF,
        kicker: String,
        body: String,
        p: Palette,
        fill: Paint,
        stroke: Paint
    ) {
        drawCard(canvas, rect, p.surface, p.border, 1.5f, 16f, fill, stroke)
        fill.color = p.accent
        canvas.drawRoundRect(RectF(rect.left, rect.top, rect.left + 7f, rect.bottom), 4f, 4f, fill)
        drawKicker(canvas, kicker, rect.left + 36f, rect.top + 40f, p.accent, size = 15f)
        val bl = buildTextLayout(body, sansMedium, 28f, p.text, (rect.width() - 72f).toInt(), maxLines = 2, lineMult = 1.34f)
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
        fill.color = bgColor
        canvas.drawRoundRect(rect, radius, radius, fill)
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
