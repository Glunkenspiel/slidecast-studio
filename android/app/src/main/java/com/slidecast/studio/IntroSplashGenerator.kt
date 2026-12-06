package com.slidecast.studio

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Multi-style 1920x1080 Studio Splash & Opening Bumper Generator ("CONVEYOR BELT"):
 *  - "edison": Legitimate antique ST64 squirrel-cage Edison bulb that flickers on, then rolls down a geared mechanical conveyor belt (3.60s)
 *  - "arctic_fox": Moonlit polar scene where a snowy Arctic Fox perks its ears and looks up toward the glowing Conveyor Belt logo (3.60s)
 *  - "minimalist": Ultra-clean Swiss architectural precision line, gliding amber capsule, and geometric wordmark (2.80s)
 *  - "falling_bulb": Illumination-parody floating bulb that rides the belt, plummets off the edge, and cracks on the floor (3.60s)
 *  - "none": No splash screen / start directly on Slide 1 (0.00s)
 */
object IntroSplashGenerator {

    const val STYLE_EDISON = "edison"
    const val STYLE_ARCTIC_FOX = "arctic_fox"
    const val STYLE_MINIMALIST = "minimalist"
    const val STYLE_FALLING_BULB = "falling_bulb"
    const val STYLE_NONE = "none"

    const val DEFAULT_STYLE = STYLE_EDISON
    const val INTRO_DURATION_SEC = 3.60

    fun normalizeStyle(raw: String?): String {
        return when (raw?.trim()?.lowercase()) {
            STYLE_EDISON -> STYLE_EDISON
            STYLE_ARCTIC_FOX -> STYLE_ARCTIC_FOX
            STYLE_MINIMALIST -> STYLE_MINIMALIST
            STYLE_FALLING_BULB -> STYLE_FALLING_BULB
            STYLE_NONE -> STYLE_NONE
            else -> DEFAULT_STYLE
        }
    }

    fun durationForStyle(style: String?): Double {
        return when (normalizeStyle(style)) {
            STYLE_NONE -> 0.0
            STYLE_MINIMALIST -> 2.80
            else -> 3.60
        }
    }

    fun catalogJson(): JSONArray = JSONArray().apply {
        put(JSONObject().put("id", STYLE_EDISON).put("label", "Vintage Edison Bulb & Mechanical Belt (3.6s)"))
        put(JSONObject().put("id", STYLE_ARCTIC_FOX).put("label", "Arctic Fox Looking Up at Logo (3.6s)"))
        put(JSONObject().put("id", STYLE_MINIMALIST).put("label", "Minimalist Precision Track (2.8s)"))
        put(JSONObject().put("id", STYLE_FALLING_BULB).put("label", "Parody Gag: Falling & Cracking Bulb (3.6s)"))
        put(JSONObject().put("id", STYLE_NONE).put("label", "None (No Splash / Start Immediately)"))
    }

    private data class ShardSpec(val vx: Float, val vy: Float, val rotSpeed: Float, val size: Float)

    private val SHARDS = listOf(
        ShardSpec(-260f, -320f, -5.2f, 22f),
        ShardSpec(-175f, -410f,  6.4f, 18f),
        ShardSpec( -95f, -260f, -4.1f, 25f),
        ShardSpec( -25f, -450f,  7.8f, 16f),
        ShardSpec(  55f, -350f, -6.5f, 21f),
        ShardSpec( 130f, -290f,  5.1f, 24f),
        ShardSpec( 210f, -390f, -7.2f, 17f),
        ShardSpec( 290f, -240f,  4.6f, 20f),
        ShardSpec(-330f, -190f, -3.8f, 15f)
    )

    private data class StarSpec(val x: Float, val y: Float, val r: Float, val phase: Float)

    private val STARS = listOf(
        StarSpec(160f, 92f, 2.4f, 0.2f), StarSpec(285f, 168f, 1.8f, 1.4f), StarSpec(410f, 84f, 2.8f, 2.7f),
        StarSpec(530f, 210f, 1.6f, 0.8f), StarSpec(680f, 118f, 2.2f, 3.5f), StarSpec(825f, 74f, 3.0f, 1.9f),
        StarSpec(960f, 140f, 1.7f, 4.2f), StarSpec(1140f, 88f, 2.6f, 0.5f), StarSpec(1290f, 156f, 2.0f, 2.3f),
        StarSpec(1450f, 96f, 3.1f, 3.9f), StarSpec(1610f, 182f, 1.9f, 1.1f), StarSpec(1760f, 112f, 2.5f, 4.8f),
        StarSpec(220f, 310f, 1.5f, 2.1f), StarSpec(390f, 275f, 2.1f, 5.2f), StarSpec(1540f, 290f, 2.2f, 0.9f),
        StarSpec(1710f, 265f, 1.7f, 3.1f), StarSpec(135f, 440f, 1.8f, 1.7f), StarSpec(1810f, 390f, 2.0f, 2.9f)
    )

    private val strokePaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }
    private val fillPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    private val titlePaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 94f
            letterSpacing = 0.06f
        }
    }
    private val subPaint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 22f
            letterSpacing = 0.32f
            textAlign = Paint.Align.CENTER
        }
    }

    fun drawIntroFrame(canvas: Canvas, style: String, tSec: Double) {
        when (normalizeStyle(style)) {
            STYLE_EDISON -> drawEdisonFrame(canvas, tSec)
            STYLE_ARCTIC_FOX -> drawArcticFoxFrame(canvas, tSec)
            STYLE_MINIMALIST -> drawMinimalistFrame(canvas, tSec)
            STYLE_FALLING_BULB -> drawFallingBulbFrame(canvas, tSec)
            STYLE_NONE -> canvas.drawColor(Color.rgb(13, 16, 21))
        }
    }

    // =========================================================================
    // 1. VINTAGE EDISON BULB & MECHANICAL CONVEYOR BELT (3.60s)
    // =========================================================================
    private fun edisonGlowCurve(t: Double): Float {
        return when {
            t < 0.16 -> 0.02f
            t < 0.23 -> 0.48f
            t < 0.32 -> 0.07f
            t < 0.40 -> 0.82f
            t < 0.47 -> 0.18f
            t < 0.56 -> 0.92f
            t < 0.63 -> 0.34f
            t < 1.06 -> {
                val u = ((t - 0.63) / 0.43).toFloat().coerceIn(0f, 1f)
                0.42f + 0.58f * (u * u * (3f - 2f * u))
            }
            else -> (0.97f + 0.03f * sin(t * 36.0).toFloat()).coerceIn(0f, 1f)
        }
    }

    private fun edisonBeltTravel(t: Double): Float {
        if (t <= 1.12) return 0f
        val dt = (t - 1.12).toFloat()
        // Smooth torque ramp over first 0.45s, then steady mechanical drive
        val accelT = 0.45f
        val vMax = 295f // px/sec
        return if (dt < accelT) {
            0.5f * (vMax / accelT) * dt * dt
        } else {
            0.5f * vMax * accelT + vMax * (dt - accelT)
        }
    }

    private fun drawEdisonFrame(canvas: Canvas, tSec: Double) {
        val glow = edisonGlowCurve(tSec)
        val travel = edisonBeltTravel(tSec)

        // 1. Dark vintage machine-shop iron backdrop + warm 2200K candlelight ambient room bloom
        canvas.drawColor(Color.rgb(10, 9, 8))

        val bulbCenterX = 560f + travel
        val beltSlope = 0.038f // subtle industrial downward grade left-to-right
        val beltTopAtBulb = 656f + (bulbCenterX - 300f) * beltSlope
        val bulbCenterY = beltTopAtBulb - 68f

        if (glow > 0.03f) {
            fillPaint.shader = RadialGradient(
                bulbCenterX, bulbCenterY, 820f,
                intArrayOf(
                    Color.argb((118 * glow).roundToInt(), 255, 168, 52),
                    Color.argb((46 * glow).roundToInt(), 184, 96, 24),
                    Color.argb(0, 10, 9, 8)
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, 1920f, 1080f, fillPaint)
            fillPaint.shader = null
        }

        // Subtle workshop background steel columns
        fillPaint.color = Color.argb(45, 28, 26, 24)
        canvas.drawRect(210f, 0f, 246f, 1080f, fillPaint)
        canvas.drawRect(1674f, 0f, 1710f, 1080f, fillPaint)

        // 2. Vintage Brass & Warm Ivory Studio Title ("CONVEYOR BELT") illuminated by the Edison filament
        val titleVis = (0.18f + 0.82f * glow).coerceIn(0f, 1f)
        titlePaint.textAlign = Paint.Align.CENTER
        titlePaint.textSize = 90f
        titlePaint.letterSpacing = 0.09f
        titlePaint.color = Color.argb(
            (255 * titleVis).roundToInt(),
            (180 + 75 * glow).roundToInt(),
            (158 + 78 * glow).roundToInt(),
            (126 + 74 * glow).roundToInt()
        )
        if (glow > 0.2f) {
            titlePaint.setShadowLayer(32f, 0f, 0f, Color.argb((150 * glow).roundToInt(), 255, 152, 36))
        } else {
            titlePaint.clearShadowLayer()
        }
        canvas.drawText("CONVEYOR BELT", 960f, 272f, titlePaint)
        titlePaint.clearShadowLayer()

        subPaint.color = Color.argb(
            (230 * titleVis).roundToInt(),
            (140 + 105 * glow).roundToInt(),
            (108 + 64 * glow).roundToInt(),
            (68 + 18 * glow).roundToInt()
        )
        subPaint.textSize = 20f
        subPaint.letterSpacing = 0.34f
        canvas.drawText("VINTAGE CRAFT  •  MECHANICAL PRECISION", 960f, 332f, subPaint)

        // 3. Heavy Mechanical Geared Conveyor Belt (inclined from x=250,y=654 to x=1670,y=708)
        canvas.save()
        canvas.translate(300f, 656f)
        canvas.rotate(2.18f) // ~0.038 rad mechanical incline
        val span = 1320f
        val girderH = 88f

        // Heavy cast-iron support stanchions
        fillPaint.color = Color.rgb(24, 23, 22)
        canvas.drawRect(130f, girderH, 168f, 380f, fillPaint)
        canvas.drawRect(span - 168f, girderH, span - 130f, 380f, fillPaint)
        strokePaint.color = Color.rgb(58, 52, 44)
        strokePaint.strokeWidth = 3f
        canvas.drawLine(130f, girderH, 130f, 380f, strokePaint)
        canvas.drawLine(span - 130f, girderH, span - 130f, 380f, strokePaint)

        // Side steel I-beam girder with warm brass/amber rim reflection
        val girderRect = RectF(-10f, 8f, span + 10f, girderH)
        fillPaint.color = Color.rgb(28, 27, 26)
        canvas.drawRoundRect(girderRect, 18f, 18f, fillPaint)
        strokePaint.color = Color.rgb(
            (72 + 110 * glow).roundToInt(),
            (64 + 68 * glow).roundToInt(),
            (54 + 20 * glow).roundToInt()
        )
        strokePaint.strokeWidth = 3.5f
        canvas.drawRoundRect(girderRect, 18f, 18f, strokePaint)

        // Warm pool of amber reflection directly on the steel slats beneath the Edison bulb
        val localBulbX = bulbCenterX - 300f
        if (glow > 0.05f) {
            fillPaint.shader = RadialGradient(
                localBulbX, 4f, 220f,
                Color.argb((165 * glow).roundToInt(), 255, 174, 62),
                Color.argb(0, 255, 150, 40),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(localBulbX - 230f, -14f, localBulbX + 230f, 34f, fillPaint)
            fillPaint.shader = null
        }

        // Articulated interlocking metal conveyor slats moving along top surface
        val slatStep = 38f
        val slatOffset = travel % slatStep
        var sx = -slatStep + slatOffset
        while (sx < span + slatStep) {
            if (sx >= 14f && sx <= span - 36f) {
                val dist = abs((sx + 14f) - localBulbX)
                val sheen = (maxOf(0f, 1f - dist / 260f) * glow)
                fillPaint.color = Color.rgb(
                    (46 + 145 * sheen).roundToInt(),
                    (44 + 98 * sheen).roundToInt(),
                    (42 + 40 * sheen).roundToInt()
                )
                val sr = RectF(sx, -7f, sx + 29f, 7f)
                canvas.drawRoundRect(sr, 3f, 3f, fillPaint)
                // Hinge pin dot on each metal slat
                fillPaint.color = Color.rgb(96, 88, 76)
                canvas.drawCircle(sx + 6f, 0f, 2.2f, fillPaint)
            }
            sx += slatStep
        }

        // Left & Right Toothed Cast-Iron Drive Sprockets + Idler Rollers
        val gearRotDeg = travel * 1.15f
        drawToothedSprocket(canvas, 26f, girderH / 2f + 4f, 48f, 12, gearRotDeg, glow)
        drawToothedSprocket(canvas, span - 26f, girderH / 2f + 4f, 48f, 12, gearRotDeg, glow)

        var rx = 185f
        while (rx <= span - 180f) {
            canvas.save()
            canvas.translate(rx, girderH / 2f + 4f)
            canvas.rotate(gearRotDeg * 1.8f)
            fillPaint.color = Color.rgb(38, 36, 34)
            canvas.drawCircle(0f, 0f, 20f, fillPaint)
            strokePaint.color = Color.rgb(108, 96, 80)
            strokePaint.strokeWidth = 2.8f
            canvas.drawCircle(0f, 0f, 20f, strokePaint)
            canvas.drawLine(-14f, 0f, 14f, 0f, strokePaint)
            canvas.drawLine(0f, -14f, 0f, 14f, strokePaint)
            fillPaint.color = Color.rgb(168, 134, 78)
            canvas.drawCircle(0f, 0f, 5f, fillPaint)
            canvas.restore()

            // Brass rivet bolts between rollers
            fillPaint.color = Color.rgb(112, 94, 68)
            canvas.drawCircle(rx + 82f, 22f, 3.5f, fillPaint)
            canvas.drawCircle(rx + 82f, girderH - 14f, 3.5f, fillPaint)
            rx += 164f
        }

        // 4. Legitimate Antique ST64 Squirrel-Cage Edison Bulb resting & rolling down the slats!
        // As the belt moves, the bulb rolls around its longitudinal axis (3D filament cage revolves!)
        // and gently rocks over the articulated steel slats.
        val rollRad = (travel / 46f).toDouble()
        val slatRockDeg = if (travel > 0f) sin(travel * 0.16f) * 1.6f else 0f

        canvas.save()
        canvas.translate(localBulbX, -58f)
        canvas.rotate(slatRockDeg)
        drawVintageEdisonBulb(canvas, glow, rollRad)
        canvas.restore()

        canvas.restore()
    }

    private fun drawToothedSprocket(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        teeth: Int,
        rotDeg: Float,
        glow: Float
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotDeg)

        // Gear teeth
        fillPaint.color = Color.rgb((58 + 52 * glow).roundToInt(), (52 + 36 * glow).roundToInt(), 44)
        for (i in 0 until teeth) {
            canvas.save()
            canvas.rotate(i * (360f / teeth))
            canvas.drawRoundRect(RectF(-7f, -radius - 9f, 7f, -radius + 5f), 2f, 2f, fillPaint)
            canvas.restore()
        }

        // Gear wheel rim & spokes
        fillPaint.color = Color.rgb(34, 32, 30)
        canvas.drawCircle(0f, 0f, radius, fillPaint)
        strokePaint.color = Color.rgb((105 + 80 * glow).roundToInt(), (88 + 52 * glow).roundToInt(), 64)
        strokePaint.strokeWidth = 4f
        canvas.drawCircle(0f, 0f, radius, strokePaint)
        canvas.drawCircle(0f, 0f, radius * 0.62f, strokePaint)

        strokePaint.strokeWidth = 5f
        for (k in 0 until 4) {
            canvas.save()
            canvas.rotate(k * 45f)
            canvas.drawLine(-radius * 0.85f, 0f, radius * 0.85f, 0f, strokePaint)
            canvas.restore()
        }

        // Brass axle hub
        fillPaint.color = Color.rgb(176, 132, 66)
        canvas.drawCircle(0f, 0f, 11f, fillPaint)
        fillPaint.color = Color.rgb(28, 26, 24)
        canvas.drawCircle(0f, 0f, 4.5f, fillPaint)
        canvas.restore()
    }

    /**
     * Draws a horizontal ST64 elongated pear vintage Edison bulb (length ~226px, max diameter ~104px):
     *  - Left (-112..-68): Tarnished antique brass E26 threaded screw base + black vitrite insulator
     *  - Middle/Right (-68..+108): Smoked-amber hand-blown ST64 teardrop glass envelope + crown exhaust pip
     *  - Inside: Glass pinch stem + central arbor + 6 revolving 3D squirrel-cage hairpin carbon/tungsten loops!
     */
    private fun drawVintageEdisonBulb(canvas: Canvas, glow: Float, rollRad: Double) {
        // Outer warm 2200K halo around the glass envelope
        if (glow > 0.02f) {
            fillPaint.shader = RadialGradient(
                18f, 0f, 240f,
                intArrayOf(
                    Color.argb((170 * glow).roundToInt(), 255, 196, 92),
                    Color.argb((76 * glow).roundToInt(), 238, 132, 32),
                    Color.argb(0, 210, 100, 20)
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(18f, 0f, 240f, fillPaint)
            fillPaint.shader = null
        }

        // 1. Black vitrite contact tip + Antique Brass E26 Threaded Base (x = -116..-66)
        val tipPath = Path().apply {
            moveTo(-108f, -13f)
            lineTo(-118f, -7f)
            lineTo(-118f, 7f)
            lineTo(-108f, 13f)
            close()
        }
        fillPaint.color = Color.rgb(22, 20, 19)
        canvas.drawPath(tipPath, fillPaint)

        // Brass base body with rolling helical screw ridges
        val brassRect = RectF(-108f, -25f, -66f, 25f)
        fillPaint.shader = LinearGradient(
            -108f, -25f, -108f, 25f,
            intArrayOf(
                Color.rgb(208, 166, 90),
                Color.rgb(152, 112, 50),
                Color.rgb(88, 62, 26),
                Color.rgb(168, 126, 60)
            ),
            floatArrayOf(0f, 0.35f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(brassRect, 6f, 6f, fillPaint)
        fillPaint.shader = null

        val threadShift = ((rollRad / (2.0 * PI)) * 10.0).toFloat() % 10f
        strokePaint.color = Color.argb(170, 70, 48, 18)
        strokePaint.strokeWidth = 2.6f
        var tx = -102f + threadShift
        while (tx <= -70f) {
            canvas.drawLine(tx, -24f, tx - 3f, 24f, strokePaint)
            tx += 9.5f
        }
        strokePaint.color = Color.rgb(222, 182, 108)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(brassRect, 6f, 6f, strokePaint)

        // 2. Classic ST64 Elongated Teardrop Amber Glass Envelope (x = -66..+106, exhaust pip to +118)
        val glassPath = Path().apply {
            moveTo(-66f, -24f)
            // Straight-ish vintage ST64 neck widening into full rounded shoulder near x = +38
            cubicTo(-28f, -28f, 4f, -52f, 44f, -52f)
            cubicTo(82f, -52f, 106f, -28f, 107f, -5f)
            // Hand-blown antique exhaust tip (pip) at crown!
            lineTo(118f, 0f)
            lineTo(107f, 5f)
            cubicTo(106f, 28f, 82f, 52f, 44f, 52f)
            cubicTo(4f, 52f, -28f, 28f, -66f, 24f)
            close()
        }

        // Smoked antique amber glass tint
        fillPaint.shader = RadialGradient(
            26f, -6f, 92f,
            intArrayOf(
                Color.argb((48 + 145 * glow).roundToInt(), 255, 214, 128),
                Color.argb((38 + 95 * glow).roundToInt(), 218, 134, 42),
                Color.argb(68, 92, 58, 28)
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(glassPath, fillPaint)
        fillPaint.shader = null

        // 3. Internal Glass Pinch-Seal Stem & Central Arbor Rod (x = -66..+68)
        strokePaint.color = Color.argb(150, 210, 190, 160)
        strokePaint.strokeWidth = 5f
        canvas.drawLine(-66f, 0f, 64f, 0f, strokePaint)
        fillPaint.color = Color.argb(180, 226, 204, 172)
        canvas.drawRoundRect(RectF(-56f, -9f, -36f, 9f), 4f, 4f, fillPaint)
        // Arbor anchor button near tip
        canvas.drawCircle(64f, 0f, 5.5f, fillPaint)

        // 4. 3D Revolving Squirrel-Cage Hairpin Carbon/Tungsten Filament Loops!
        // 6 long hairpin loops anchored from x = -28 to x = +64 at radius ~30px around the central arbor
        val numLoops = 6
        for (i in 0 until numLoops) {
            val theta = rollRad + (i.toDouble() * 2.0 * PI / numLoops)
            val yProj = (sin(theta) * 31.0).toFloat()
            val depth = cos(theta).toFloat() // -1 back .. +1 front

            val filPath = Path().apply {
                moveTo(-40f, yProj * 0.22f)
                lineTo(-22f, yProj * 0.78f)
                cubicTo(8f, yProj, 40f, yProj, 64f, yProj * 0.88f)
                cubicTo(70f, yProj * 0.82f, 70f, yProj * 0.56f, 64f, yProj * 0.52f)
                lineTo(-38f, yProj * 0.12f)
            }

            // Tiny molybdenum support whisker from glass button to filament loop
            strokePaint.color = Color.argb(110, 210, 185, 145)
            strokePaint.strokeWidth = 1.2f
            canvas.drawLine(64f, 0f, 64f, yProj * 0.88f, strokePaint)

            if (glow > 0.03f) {
                // Warm orange outer filament bloom
                val haloAlpha = ((135 + 55 * depth) * glow).roundToInt().coerceIn(20, 235)
                strokePaint.color = Color.argb(haloAlpha, 255, 142, 28)
                strokePaint.strokeWidth = 6.5f
                canvas.drawPath(filPath, strokePaint)

                // Incandescent white-gold filament core
                val coreAlpha = ((185 + 65 * depth) * glow).roundToInt().coerceIn(30, 255)
                strokePaint.color = Color.argb(
                    coreAlpha,
                    255,
                    (205 + 48 * glow).roundToInt().coerceIn(0, 255),
                    (120 + 115 * glow).roundToInt().coerceIn(0, 255)
                )
                strokePaint.strokeWidth = 2.4f
                canvas.drawPath(filPath, strokePaint)
            } else {
                // Cold dark carbon wire before ignition
                strokePaint.color = Color.argb(170, 78, 68, 58)
                strokePaint.strokeWidth = 2.0f
                canvas.drawPath(filPath, strokePaint)
            }
        }

        // 5. Glass specular rim & curved studio reflection streak
        strokePaint.color = Color.argb((120 + 115 * glow).roundToInt(), 245, 192, 108)
        strokePaint.strokeWidth = 3f
        canvas.drawPath(glassPath, strokePaint)

        val specPath = Path().apply {
            moveTo(-42f, -18f)
            cubicTo(-8f, -24f, 22f, -40f, 62f, -38f)
        }
        strokePaint.color = Color.argb(115, 255, 246, 225)
        strokePaint.strokeWidth = 3.5f
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawPath(specPath, strokePaint)
    }

    // =========================================================================
    // 2. ARCTIC FOX LOOKING UP TOWARDS CONVEYOR BELT LOGO (3.60s)
    // =========================================================================
    private fun drawArcticFoxFrame(canvas: Canvas, tSec: Double) {
        val t = tSec.toFloat()

        // 1. Polar Twilight Sky Gradient
        fillPaint.shader = LinearGradient(
            960f, 0f, 960f, 920f,
            intArrayOf(
                Color.rgb(5, 10, 22),
                Color.rgb(11, 24, 44),
                Color.rgb(19, 40, 68)
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 1920f, 1080f, fillPaint)
        fillPaint.shader = null

        // 2. Twinkling Arctic Stars
        for (st in STARS) {
            val tw = 0.45f + 0.55f * (0.5f + 0.5f * sin(t * 3.4f + st.phase))
            fillPaint.color = Color.argb((220 * tw).roundToInt(), 232, 244, 255)
            canvas.drawCircle(st.x, st.y, st.r, fillPaint)
        }

        // 3. Gentle Northern Lights (Aurora Borealis) Ribbon sweeping behind the logo
        val auroraPath = Path().apply {
            moveTo(180f, 340f)
            cubicTo(620f, 180f + sin(t * 1.4f) * 22f, 1180f, 410f + cos(t * 1.2f) * 24f, 1780f, 220f)
            lineTo(1780f, 380f)
            cubicTo(1180f, 530f + cos(t * 1.2f) * 24f, 620f, 310f + sin(t * 1.4f) * 22f, 180f, 450f)
            close()
        }
        fillPaint.shader = LinearGradient(
            300f, 220f, 1650f, 420f,
            intArrayOf(
                Color.argb(0, 45, 212, 191),
                Color.argb(42, 45, 212, 191),
                Color.argb(48, 232, 168, 56),
                Color.argb(0, 56, 189, 248)
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(auroraPath, fillPaint)
        fillPaint.shader = null

        // 4. Overhead Illuminated "CONVEYOR BELT" Logo (positioned up-and-right at x=1080, y=260 so the fox gazes right at it!)
        val logoFade = ((t - 0.32f) / 0.95f).coerceIn(0f, 1f)
        val logoEase = logoFade * logoFade * (3f - 2f * logoFade)
        val logoX = 1080f
        val logoY = 258f

        if (logoEase > 0.01f) {
            // Warm golden sky halo around the logo
            fillPaint.shader = RadialGradient(
                logoX, logoY, 440f,
                Color.argb((96 * logoEase).roundToInt(), 255, 204, 102),
                Color.argb(0, 255, 204, 102),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(logoX, logoY, 440f, fillPaint)
            fillPaint.shader = null

            // Sleek Conveyor Belt Pill Emblem above wordmark
            val embRect = RectF(logoX - 92f, logoY - 108f, logoX + 92f, logoY - 68f)
            fillPaint.color = Color.argb((210 * logoEase).roundToInt(), 16, 28, 48)
            canvas.drawRoundRect(embRect, 20f, 20f, fillPaint)
            strokePaint.color = Color.argb((245 * logoEase).roundToInt(), 232, 168, 56)
            strokePaint.strokeWidth = 3.5f
            canvas.drawRoundRect(embRect, 20f, 20f, strokePaint)

            // 3 luminous nodes gliding smoothly inside the emblem
            for (k in 0..2) {
                val u = ((t * 0.45f + k / 3f) % 1f)
                val nx = (logoX - 64f) + u * 128f
                fillPaint.color = Color.argb((245 * logoEase).roundToInt(), 255, 224, 140)
                canvas.drawCircle(nx, embRect.centerY(), 7f, fillPaint)
            }

            titlePaint.textAlign = Paint.Align.CENTER
            titlePaint.textSize = 84f
            titlePaint.letterSpacing = 0.08f
            titlePaint.color = Color.argb((255 * logoEase).roundToInt(), 248, 251, 255)
            titlePaint.setShadowLayer(30f, 0f, 0f, Color.argb((145 * logoEase).roundToInt(), 232, 168, 56))
            canvas.drawText("CONVEYOR BELT", logoX, logoY + 12f, titlePaint)
            titlePaint.clearShadowLayer()

            subPaint.color = Color.argb((220 * logoEase).roundToInt(), 232, 168, 56)
            subPaint.textSize = 19f
            subPaint.letterSpacing = 0.34f
            canvas.drawText("IDEAS IN NORTHERN MOTION", logoX, logoY + 62f, subPaint)
        }

        // 5. Layered Moonlit Snow Hills + Warm Logo Light Wash on Snow
        val backHill = Path().apply {
            moveTo(0f, 845f)
            cubicTo(480f, 770f, 1120f, 795f, 1920f, 735f)
            lineTo(1920f, 1080f)
            lineTo(0f, 1080f)
            close()
        }
        fillPaint.color = Color.rgb(22, 40, 66)
        canvas.drawPath(backHill, fillPaint)

        val frontSnow = Path().apply {
            moveTo(0f, 805f)
            cubicTo(420f, 748f, 820f, 818f, 1340f, 855f)
            cubicTo(1580f, 872f, 1760f, 850f, 1920f, 838f)
            lineTo(1920f, 1080f)
            lineTo(0f, 1080f)
            close()
        }
        fillPaint.shader = LinearGradient(
            960f, 760f, 960f, 1080f,
            intArrayOf(
                Color.rgb(212, 228, 248),
                Color.rgb(154, 180, 214),
                Color.rgb(98, 126, 166)
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(frontSnow, fillPaint)
        fillPaint.shader = null

        // Soft golden reflection on snow beneath logo & fox
        if (logoEase > 0.05f) {
            fillPaint.shader = RadialGradient(
                860f, 825f, 420f,
                Color.argb((58 * logoEase).roundToInt(), 255, 206, 112),
                Color.argb(0, 255, 206, 112),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(360f, 740f, 1420f, 980f, fillPaint)
            fillPaint.shader = null
        }

        // 6. Seated White Arctic Fox at (585, 792) looking up toward the Conveyor Belt logo!
        val lookProgress = ((t - 0.68f) / 1.15f).coerceIn(0f, 1f)
        val lookEase = lookProgress * lookProgress * (3f - 2f * lookProgress)
        // Head tilts smoothly from +4 deg (looking slightly down/across snow) to -33 deg (gazing up at logo!)
        val headTiltDeg = 4f - 37f * lookEase
        val earTwitchDeg = if (t in 0.46f..0.72f) sin((t - 0.46f) * 24f) * 6f else 0f

        drawArcticFoxCharacter(
            canvas = canvas,
            baseX = 585f,
            baseY = 796f,
            headTiltDeg = headTiltDeg,
            earTwitchDeg = earTwitchDeg,
            tailSway = sin(t * 2.4f) * 7f,
            logoGlow = logoEase,
            tSec = tSec
        )

        // 7. Gentle Drifting Arctic Snowflakes
        fillPaint.color = Color.argb(165, 240, 248, 255)
        for (i in 0 until 20) {
            val sx = ((i * 137f + t * (18f + (i % 4) * 5f) + sin(t * 1.5f + i) * 14f) % 1960f) - 20f
            val sy = ((i * 89f + t * (42f + (i % 3) * 14f)) % 1060f)
            val sr = 2.0f + (i % 3) * 1.1f
            canvas.drawCircle(sx, sy, sr, fillPaint)
        }
    }

    private fun drawArcticFoxCharacter(
        canvas: Canvas,
        baseX: Float,
        baseY: Float,
        headTiltDeg: Float,
        earTwitchDeg: Float,
        tailSway: Float,
        logoGlow: Float,
        tSec: Double
    ) {
        canvas.save()
        canvas.translate(baseX, baseY)

        // Ground contact shadow on snow
        fillPaint.color = Color.argb(85, 62, 88, 128)
        canvas.drawOval(RectF(-135f, -14f, 115f, 22f), fillPaint)

        // A. Lush Fluffy Curled Arctic Tail (behind & wrapping around haunch)
        val tailPath = Path().apply {
            moveTo(-58f, -12f)
            cubicTo(-148f, -26f + tailSway * 0.4f, -210f, -92f + tailSway, -176f, -146f + tailSway)
            cubicTo(-146f, -186f + tailSway, -72f, -162f + tailSway * 0.6f, -44f, -110f)
            cubicTo(-28f, -78f, -32f, -34f, -58f, -12f)
            close()
        }
        fillPaint.shader = LinearGradient(
            -190f, -160f, -40f, -10f,
            intArrayOf(
                Color.rgb(255, 255, 255),
                Color.rgb(232, 242, 254),
                Color.rgb(176, 198, 228)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(tailPath, fillPaint)
        fillPaint.shader = null

        // Pure snowy white tail tip highlight
        val tailTip = Path().apply {
            moveTo(-176f, -146f + tailSway)
            cubicTo(-194f, -122f + tailSway, -174f, -92f + tailSway * 0.7f, -142f, -102f + tailSway * 0.7f)
            cubicTo(-152f, -126f + tailSway, -140f, -158f + tailSway, -176f, -146f + tailSway)
            close()
        }
        fillPaint.color = Color.WHITE
        canvas.drawPath(tailTip, fillPaint)

        // B. Seated Torso & Hind Haunch
        val bodyPath = Path().apply {
            moveTo(-66f, 2f)
            cubicTo(-82f, -58f, -56f, -142f, 4f, -166f)
            cubicTo(42f, -180f, 68f, -148f, 66f, -92f)
            cubicTo(65f, -46f, 62f, -10f, 54f, 4f)
            close()
        }
        fillPaint.shader = LinearGradient(
            -75f, -90f, 72f, -90f,
            intArrayOf(
                Color.rgb(184, 204, 232),
                Color.rgb(238, 245, 255),
                Color.rgb(255, 252, 246)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(bodyPath, fillPaint)
        fillPaint.shader = null

        // Seated Front Forelegs & Paws resting on snow
        fillPaint.color = Color.rgb(226, 236, 250)
        canvas.drawRoundRect(RectF(26f, -72f, 52f, 6f), 12f, 12f, fillPaint)
        fillPaint.color = Color.rgb(246, 250, 255)
        canvas.drawRoundRect(RectF(42f, -76f, 70f, 8f), 13f, 13f, fillPaint)
        canvas.drawOval(RectF(38f, -6f, 82f, 12f), fillPaint)

        // Fluffy Winter Chest Ruff (catches golden glow from logo overhead!)
        val ruffPath = Path().apply {
            moveTo(6f, -162f)
            cubicTo(48f, -172f, 84f, -142f, 82f, -104f)
            lineTo(68f, -96f)
            lineTo(76f, -82f)
            cubicTo(54f, -64f, 22f, -78f, 8f, -114f)
            close()
        }
        fillPaint.color = Color.rgb(255, (251 + 4 * logoGlow).roundToInt().coerceAtMost(255), 250)
        canvas.drawPath(ruffPath, fillPaint)

        // C. Articulated Head, Pointed Ears & Muzzle pivoting upward around neck (28, -162)
        canvas.save()
        canvas.translate(28f, -162f)
        canvas.rotate(headTiltDeg)

        // Far (left) ear
        canvas.save()
        canvas.rotate(-8f + earTwitchDeg)
        val farEar = Path().apply {
            moveTo(-10f, -34f)
            cubicTo(-18f, -72f, -2f, -96f, 10f, -94f)
            cubicTo(20f, -76f, 22f, -50f, 14f, -30f)
            close()
        }
        fillPaint.color = Color.rgb(214, 228, 246)
        canvas.drawPath(farEar, fillPaint)
        canvas.restore()

        // Fox Skull, Cheek Ruff & Delicate Pointed Muzzle
        val headPath = Path().apply {
            moveTo(-36f, -6f)
            cubicTo(-44f, -34f, -24f, -60f, 12f, -58f)
            cubicTo(38f, -56f, 54f, -38f, 86f, -24f) // bridge of snout
            cubicTo(94f, -20f, 94f, -10f, 84f, -6f)  // snout tip
            cubicTo(62f, 2f, 44f, 8f, 22f, 12f)      // jaw
            lineTo(6f, 20f)                          // fluffy cheek tuft
            lineTo(-6f, 12f)
            lineTo(-22f, 16f)
            close()
        }
        fillPaint.shader = LinearGradient(
            -36f, 14f, 88f, -48f,
            intArrayOf(
                Color.rgb(212, 226, 246),
                Color.rgb(248, 251, 255),
                Color.rgb(255, (249 + 5 * logoGlow).roundToInt().coerceAtMost(255), (242 + 8 * logoGlow).roundToInt().coerceAtMost(255))
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(headPath, fillPaint)
        fillPaint.shader = null

        // Near (right) ear with soft slate-silver inner fur
        canvas.save()
        canvas.rotate(earTwitchDeg * 0.6f)
        val nearEar = Path().apply {
            moveTo(-26f, -30f)
            cubicTo(-34f, -68f, -18f, -96f, -2f, -92f)
            cubicTo(10f, -72f, 10f, -46f, 2f, -24f)
            close()
        }
        fillPaint.color = Color.rgb(245, 250, 255)
        canvas.drawPath(nearEar, fillPaint)
        val innerEar = Path().apply {
            moveTo(-18f, -34f)
            cubicTo(-22f, -60f, -12f, -78f, -3f, -76f)
            cubicTo(4f, -62f, 4f, -44f, -2f, -30f)
            close()
        }
        fillPaint.color = Color.rgb(100, 118, 146)
        canvas.drawPath(innerEar, fillPaint)
        canvas.restore()

        // Tiny dark button nose at tip of muzzle
        fillPaint.color = Color.rgb(20, 25, 36)
        canvas.drawOval(RectF(80f, -22f, 93f, -12f), fillPaint)

        // Expressive Almond Eye + Golden Logo Catchlight Sparkle
        fillPaint.color = Color.rgb(18, 24, 38)
        canvas.save()
        canvas.translate(36f, -27f)
        canvas.rotate(-8f)
        canvas.drawOval(RectF(-8.5f, -6f, 8.5f, 6f), fillPaint)
        // Warm amber iris crescent + bright catchlight dot
        fillPaint.color = Color.rgb(217, 155, 56)
        canvas.drawCircle(1.5f, 0.5f, 3.6f, fillPaint)
        fillPaint.color = Color.rgb(15, 20, 32)
        canvas.drawCircle(1.8f, 0.2f, 2.1f, fillPaint)
        fillPaint.color = Color.WHITE
        canvas.drawCircle(3.2f, -2.0f, 2.0f + 0.8f * logoGlow, fillPaint)
        canvas.restore()

        // Frosty Breath Wisp rising from muzzle in cold night air (2.00s .. 3.40s)
        if (tSec in 2.00..3.45) {
            val bu = ((tSec - 2.00) / 1.45).toFloat()
            val ba = (sin(bu * PI.toFloat()) * 78f).roundToInt().coerceIn(0, 255)
            fillPaint.color = Color.argb(ba, 224, 240, 255)
            canvas.drawCircle(104f + bu * 36f, -24f - bu * 44f, 8f + bu * 14f, fillPaint)
            canvas.drawCircle(118f + bu * 52f, -34f - bu * 62f, 6f + bu * 11f, fillPaint)
        }

        canvas.restore() // head
        canvas.restore() // fox root
    }

    // =========================================================================
    // 3. MINIMALIST PRECISION STUDIO SPLASH (2.80s)
    // =========================================================================
    private fun drawMinimalistFrame(canvas: Canvas, tSec: Double) {
        val t = tSec.toFloat()
        canvas.drawColor(Color.rgb(11, 13, 18))

        // 1. Hair-thin precision architectural track expanding from center
        val lineU = (t / 0.78f).coerceIn(0f, 1f)
        val lineEase = 1f - (1f - lineU).pow(3)
        val halfSpan = 310f * lineEase

        strokePaint.color = Color.argb(72, 226, 232, 240)
        strokePaint.strokeWidth = 2f
        canvas.drawLine(960f - halfSpan, 558f, 960f + halfSpan, 558f, strokePaint)

        // Gliding luminous amber precision capsule along the track
        if (lineEase > 0.1f) {
            val capU = ((t - 0.08f) / 1.45f).coerceIn(0f, 1f)
            val capEase = capU * capU * (3f - 2f * capU)
            val capW = 68f
            val cx = (960f - halfSpan + capW / 2f) + capEase * maxOf(0f, halfSpan * 2f - capW)
            fillPaint.color = Color.rgb(232, 168, 56)
            canvas.drawRoundRect(RectF(cx - capW / 2f, 555.5f, cx + capW / 2f, 560.5f), 3f, 3f, fillPaint)
        }

        // 2. Clean Geometric Wordmark rising gently above the line
        val textU = ((t - 0.24f) / 0.82f).coerceIn(0f, 1f)
        val textEase = 1f - (1f - textU).pow(3)
        if (textEase > 0.01f) {
            titlePaint.clearShadowLayer()
            titlePaint.textAlign = Paint.Align.CENTER
            titlePaint.textSize = 64f
            titlePaint.letterSpacing = 0.22f
            titlePaint.color = Color.argb((255 * textEase).roundToInt(), 243, 245, 248)
            val yOffset = (1f - textEase) * 14f
            canvas.drawText("CONVEYOR BELT", 960f, 514f + yOffset, titlePaint)
        }

        // 3. Three minimal sequential cadence dots below the line
        val dotTimes = floatArrayOf(0.68f, 0.92f, 1.16f)
        for (i in 0..2) {
            val du = ((t - dotTimes[i]) / 0.28f).coerceIn(0f, 1f)
            if (du > 0f) {
                fillPaint.color = if (i == 0) {
                    Color.argb((255 * du).roundToInt(), 232, 168, 56)
                } else {
                    Color.argb(((135 - i * 35) * du).roundToInt(), 148, 163, 184)
                }
                canvas.drawCircle(936f + i * 24f, 594f, 4f, fillPaint)
            }
        }
    }

    // =========================================================================
    // 4. ILLUMINATION-PARODY FALLING & CRACKING BULB (3.60s)
    // =========================================================================
    private const val IMPACT_SEC = 2.35

    private fun drawFallingBulbFrame(canvas: Canvas, tSec: Double) {
        val t = tSec.toFloat()
        val isCracked = tSec >= IMPACT_SEC
        val flicker1 = tSec in 2.50..2.56
        val flicker2 = tSec in 2.68..2.73
        val isLit = (!isCracked) || flicker1 || flicker2
        val stageGlow = when {
            !isCracked -> min(1f, t / 0.5f)
            flicker1 || flicker2 -> 0.65f
            else -> 0.22f
        }

        canvas.drawColor(Color.rgb(7, 9, 14))

        val spotPath = Path().apply {
            moveTo(820f, -20f); lineTo(1100f, -20f); lineTo(1620f, 900f); lineTo(300f, 900f); close()
        }
        val topAlpha = ((0.24f * stageGlow + 0.05f) * 255).roundToInt().coerceIn(0, 255)
        val midAlpha = ((0.10f * stageGlow + 0.03f) * 255).roundToInt().coerceIn(0, 255)
        fillPaint.shader = LinearGradient(
            960f, 0f, 960f, 920f,
            intArrayOf(
                Color.argb(topAlpha, 255, 220, 130),
                Color.argb(midAlpha, 232, 168, 56),
                Color.argb(0, 7, 9, 14)
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(spotPath, fillPaint)
        fillPaint.shader = null

        strokePaint.color = Color.argb(56, 148, 163, 184)
        strokePaint.strokeWidth = 2f
        canvas.drawLine(160f, 888f, 1760f, 888f, strokePaint)

        val titleAlpha = (min(1f, t / 0.55f) * 255).roundToInt().coerceIn(0, 255)
        titlePaint.textSize = 94f
        titlePaint.letterSpacing = 0.06f
        titlePaint.color = if (isLit) Color.argb(titleAlpha, 255, 249, 235) else Color.argb(titleAlpha, 220, 227, 238)
        if (isLit) {
            titlePaint.setShadowLayer(34f, 0f, 0f, Color.argb((140 * stageGlow).roundToInt(), 255, 204, 92))
        } else {
            titlePaint.clearShadowLayer()
        }

        val fullText = "CONVEYOR BELT"
        val prefix = "CONVEYOR BEL"
        if (!isCracked) {
            titlePaint.textAlign = Paint.Align.CENTER
            canvas.drawText(fullText, 960f, 340f, titlePaint)
        } else {
            titlePaint.textAlign = Paint.Align.LEFT
            val fullW = titlePaint.measureText(fullText)
            val prefW = titlePaint.measureText(prefix)
            val tW = titlePaint.measureText("T")
            val startX = 960f - fullW / 2f
            canvas.drawText(prefix, startX, 340f, titlePaint)
            canvas.save()
            val tiltDeg = min(1f, ((tSec - IMPACT_SEC) / 0.12).toFloat()) * 8f
            canvas.translate(startX + prefW + tW / 2f, 340f)
            canvas.rotate(tiltDeg)
            titlePaint.textAlign = Paint.Align.CENTER
            canvas.drawText("T", 0f, 6f, titlePaint)
            canvas.restore()
        }
        titlePaint.clearShadowLayer()

        subPaint.textSize = 22f
        subPaint.letterSpacing = 0.32f
        subPaint.color = if (isLit) Color.argb(titleAlpha, 232, 168, 56) else Color.argb(titleAlpha, 100, 116, 139)
        canvas.drawText("ILLUMINATED STORIES IN MOTION", 960f, 405f, subPaint)

        val beltLeft = 430f
        val beltRight = 1310f
        val beltTop = 660f
        val beltH = 52f

        strokePaint.color = Color.rgb(40, 50, 68)
        strokePaint.strokeWidth = 14f
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(540f, beltTop + beltH, 510f, 888f, strokePaint)
        canvas.drawLine(1190f, beltTop + beltH, 1220f, 888f, strokePaint)

        val beltRect = RectF(beltLeft, beltTop, beltRight, beltTop + beltH)
        fillPaint.color = Color.rgb(21, 28, 39)
        canvas.drawRoundRect(beltRect, 26f, 26f, fillPaint)
        strokePaint.color = if (isLit) Color.rgb(234, 179, 8) else Color.rgb(71, 85, 105)
        strokePaint.strokeWidth = 4f
        canvas.drawRoundRect(beltRect, 26f, 26f, strokePaint)

        val beltDist = if (tSec < IMPACT_SEC) (tSec * 240.0).toFloat() else (IMPACT_SEC * 240.0 + (tSec - IMPACT_SEC) * 40.0).toFloat()
        canvas.save()
        canvas.clipRect(beltLeft + 20f, beltTop - 8f, beltRight - 20f, beltTop + 4f)
        fillPaint.color = if (isLit) Color.rgb(251, 191, 36) else Color.rgb(100, 116, 139)
        var tx = beltLeft - 40f + (beltDist % 44f)
        while (tx < beltRight + 40f) {
            canvas.drawRoundRect(RectF(tx, beltTop - 5f, tx + 18f, beltTop + 1f), 2f, 2f, fillPaint)
            tx += 44f
        }
        canvas.restore()

        val rollerDeg = beltDist * 3.4f
        var rx = beltLeft + 46f
        while (rx <= beltRight - 40f) {
            canvas.save()
            canvas.translate(rx, beltTop + beltH / 2f)
            canvas.rotate(rollerDeg)
            fillPaint.color = Color.rgb(38, 49, 66)
            canvas.drawCircle(0f, 0f, 15f, fillPaint)
            strokePaint.color = Color.rgb(100, 116, 139)
            strokePaint.strokeWidth = 2.5f
            canvas.drawCircle(0f, 0f, 15f, strokePaint)
            canvas.drawLine(-11f, 0f, 11f, 0f, strokePaint)
            canvas.drawLine(0f, -11f, 0f, 11f, strokePaint)
            canvas.restore()
            rx += 132f
        }

        val bx: Float
        val by: Float
        val rotDeg: Float
        when {
            tSec < 1.85 -> {
                val u = (tSec / 1.85).toFloat()
                bx = 510f + u * (1332f - 510f)
                by = 538f + sin(t * 7.5f) * 11f
                rotDeg = sin(t * 5.2f) * 3.5f
                if (bx <= beltRight + 20f) {
                    fillPaint.shader = RadialGradient(
                        bx, beltTop, 95f,
                        Color.argb(140, 255, 210, 90),
                        Color.argb(0, 255, 210, 90),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(bx - 100f, beltTop - 16f, bx + 100f, beltTop + 16f, fillPaint)
                    fillPaint.shader = null
                }
            }
            tSec < 1.98 -> {
                val u = ((tSec - 1.85) / 0.13).toFloat()
                bx = 1332f + u * 26f
                by = 538f + u * 8f
                rotDeg = u * 24f
            }
            tSec < IMPACT_SEC -> {
                val u = ((tSec - 1.98) / (IMPACT_SEC - 1.98)).toFloat()
                bx = 1358f + u * 66f
                by = 546f + (u * u) * (846f - 546f)
                rotDeg = 24f + u * 82f
            }
            else -> {
                val dt = (tSec - IMPACT_SEC).toFloat()
                val bounce = maxOf(0f, 1f - dt / 0.16f) * abs(sin(dt * 28f)) * 12f
                bx = 1428f
                by = 852f - bounce
                rotDeg = 106f
            }
        }

        canvas.save()
        canvas.translate(bx, by)
        canvas.rotate(rotDeg)
        drawCrackingBulb(canvas, isLit, isCracked, if (isLit) (if (isCracked) 0.55f else 1f) else 0f)
        canvas.restore()

        if (isCracked) {
            val dt = (tSec - IMPACT_SEC).toFloat()
            if (dt < 0.13f) {
                val fa = ((1f - dt / 0.13f) * 255).roundToInt().coerceIn(0, 255)
                strokePaint.color = Color.argb(fa, 255, 245, 180)
                strokePaint.strokeWidth = 4f
                for (i in 0 until 10) {
                    val ang = (i / 10.0) * PI * 2.0
                    val r1 = 18f + dt * 180f
                    val r2 = 48f + dt * 360f
                    canvas.drawLine(
                        1428f + cos(ang).toFloat() * r1, 860f + sin(ang).toFloat() * r1,
                        1428f + cos(ang).toFloat() * r2, 860f + sin(ang).toFloat() * r2,
                        strokePaint
                    )
                }
            }
            for (s in SHARDS) {
                val physT = min(dt, 0.72f)
                val sx = 1428f + s.vx * physT
                var sy = 855f + s.vy * physT + 0.5f * 1350f * physT * physT
                if (sy > 882f) {
                    val over = sy - 882f
                    sy = 882f - min(26f, over * 0.25f) * maxOf(0f, 1f - dt * 1.3f)
                }
                canvas.save()
                canvas.translate(sx, min(883f, sy))
                canvas.rotate(s.rotSpeed * physT * 57.3f)
                val shardPath = Path().apply {
                    moveTo(0f, -s.size * 0.5f)
                    lineTo(s.size * 0.45f, s.size * 0.4f)
                    lineTo(-s.size * 0.4f, s.size * 0.3f)
                    close()
                }
                fillPaint.color = Color.argb(166, 226, 240, 255)
                canvas.drawPath(shardPath, fillPaint)
                strokePaint.color = Color.argb(140, 251, 191, 36)
                strokePaint.strokeWidth = 1.5f
                canvas.drawPath(shardPath, strokePaint)
                canvas.restore()
            }
            if (dt in 0.08f..1.25f) {
                val su = (dt - 0.08f) / 1.17f
                val sa = (sin(min(1f, su) * PI.toFloat()) * 90f).roundToInt().coerceIn(0, 255)
                fillPaint.color = Color.argb(sa, 148, 163, 184)
                for (k in 0..2) {
                    val py = 830f - su * 110f - k * 24f
                    val px = 1424f + sin(su * 6f + k) * 16f
                    canvas.drawCircle(px, py, 10f + k * 5f + su * 12f, fillPaint)
                }
            }
        }
    }

    private fun drawCrackingBulb(canvas: Canvas, isLit: Boolean, isCracked: Boolean, glowStrength: Float) {
        if (glowStrength > 0.01f) {
            fillPaint.shader = RadialGradient(
                0f, -18f, 220f,
                intArrayOf(
                    Color.argb((184 * glowStrength).roundToInt(), 255, 244, 196),
                    Color.argb((87 * glowStrength).roundToInt(), 255, 200, 75),
                    Color.argb(0, 255, 180, 40)
                ),
                floatArrayOf(0f, 0.35f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(0f, -18f, 220f, fillPaint)
            fillPaint.shader = null
        }

        val globe = Path()
        if (!isCracked) {
            globe.addArc(RectF(-48f, -72f, 48f, 24f), 140f, 260f)
            globe.quadTo(24f, 18f, 20f, 34f)
            globe.lineTo(-20f, 34f)
            globe.quadTo(-24f, 18f, -37f, 7f)
            globe.close()
        } else {
            globe.moveTo(-20f, 34f)
            globe.quadTo(-24f, 18f, -37f, 6f)
            globe.arcTo(RectF(-48f, -72f, 48f, 24f), 140f, 98f, false)
            globe.lineTo(-10f, -48f); globe.lineTo(2f, -66f); globe.lineTo(14f, -40f)
            globe.lineTo(34f, -52f); globe.lineTo(26f, -18f); globe.lineTo(44f, -4f)
            globe.lineTo(22f, 12f); globe.lineTo(20f, 34f); globe.close()
        }

        if (isLit) {
            fillPaint.shader = RadialGradient(
                0f, -25f, 50f,
                intArrayOf(
                    Color.argb(250, 255, 253, 235),
                    Color.argb(210, 255, 212, 102),
                    Color.argb(90, 232, 158, 36)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            strokePaint.color = Color.rgb(251, 191, 36)
        } else {
            fillPaint.shader = null
            fillPaint.color = Color.argb(28, 148, 163, 184)
            strokePaint.color = Color.rgb(100, 116, 139)
        }
        strokePaint.strokeWidth = 3.5f
        canvas.drawPath(globe, fillPaint)
        fillPaint.shader = null
        canvas.drawPath(globe, strokePaint)

        strokePaint.color = if (isLit) Color.rgb(255, 251, 235) else Color.rgb(71, 85, 105)
        strokePaint.strokeWidth = if (isLit) 3.8f else 2.8f
        val fil = Path().apply {
            moveTo(-10f, 34f); lineTo(-13f, -14f); lineTo(-6f, -26f); lineTo(0f, -14f)
            lineTo(6f, -26f); lineTo(13f, -12f); lineTo(10f, 34f)
        }
        canvas.drawPath(fil, strokePaint)

        fillPaint.color = Color.rgb(51, 65, 85)
        strokePaint.color = Color.rgb(148, 163, 184)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(RectF(-20f, 34f, 20f, 44f), 3f, 3f, fillPaint)
        canvas.drawRoundRect(RectF(-18f, 45f, 18f, 54f), 3f, 3f, fillPaint)
    }

    // =========================================================================
    // CUSTOM STEREO 44.1kHz SOUNDTRACK SYNTHESIS FOR EACH SPLASH STYLE
    // =========================================================================
    fun synthesizeIntroStereo44k(style: String, sampleRate: Int = 44100): ByteArray {
        return when (normalizeStyle(style)) {
            STYLE_EDISON -> synthesizeEdisonStereo(sampleRate)
            STYLE_ARCTIC_FOX -> synthesizeArcticFoxStereo(sampleRate)
            STYLE_MINIMALIST -> synthesizeMinimalistStereo(sampleRate)
            STYLE_FALLING_BULB -> synthesizeFallingBulbStereo(sampleRate)
            else -> ByteArray(0)
        }
    }

    private fun packStereoWithTailFade(left: DoubleArray, right: DoubleArray, sampleRate: Int): ByteArray {
        val n = left.size
        val fadeSamples = minOf(n, (0.18 * sampleRate).roundToInt())
        val out = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            val fade = if (i >= n - fadeSamples) (n - i).toDouble() / maxOf(1, fadeSamples) else 1.0
            val lv = (tanh(left[i] * fade).coerceIn(-0.95, 0.95) * 32767.0).roundToInt().toShort()
            val rv = (tanh(right[i] * fade).coerceIn(-0.95, 0.95) * 32767.0).roundToInt().toShort()
            out.putShort(lv)
            out.putShort(rv)
        }
        return out.array()
    }

    /** Vintage Edison: filament stutter-zaps + warm 2200K analog chord + heavy mechanical gear clunk & chain clicks. */
    private fun synthesizeEdisonStereo(sampleRate: Int): ByteArray {
        val dur = durationForStyle(STYLE_EDISON)
        val n = (dur * sampleRate).roundToInt()
        val left = DoubleArray(n)
        val right = DoubleArray(n)
        val rng = Random(1879L)

        // 1. Electrical filament ignition flickers at 0.16s, 0.33s, 0.49s
        for ((tStart, lenSec, gain) in listOf(Triple(0.16, 0.065, 0.16), Triple(0.33, 0.070, 0.20), Triple(0.49, 0.075, 0.22))) {
            val i0 = (tStart * sampleRate).roundToInt()
            val i1 = min(n, ((tStart + lenSec) * sampleRate).roundToInt())
            for (i in i0 until i1) {
                val dt = (i - i0).toDouble() / sampleRate
                val crackle = (rng.nextDouble() * 2.0 - 1.0) * exp(-dt * 55.0) * 0.45
                val hum = (0.6 * sin(2.0 * PI * 120.0 * dt) + 0.4 * sin(2.0 * PI * 240.0 * dt)) * gain
                left[i] += (crackle + hum) * 1.1
                right[i] += (crackle + hum) * 0.9
            }
        }

        // 2. Warm vintage analog chord (BbMaj7 / F warm brass-pad: F2, C3, A3, D4, F4) blooming with bulb glow
        val warmNotes = arrayOf(
            Triple(87.31, 0.14,  0.00),
            Triple(174.61, 0.13, -0.15),
            Triple(220.00, 0.11,  0.15),
            Triple(293.66, 0.10, -0.22),
            Triple(349.23, 0.10,  0.22),
            Triple(440.00, 0.07,  0.00)
        )
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val glow = edisonGlowCurve(t).toDouble()
            val env = glow * (if (t > 0.65) min(1.0, (t - 0.50) / 0.65) else 0.35)
            var ls = 0.0
            var rs = 0.0
            for ((f, amp, pan) in warmNotes) {
                val wow = 1.0 + 0.0018 * sin(2.0 * PI * 3.8 * t)
                val sig = (0.76 * sin(2.0 * PI * f * wow * t) + 0.24 * sin(2.0 * PI * f * 2.0 * t)) * amp
                ls += sig * (0.5 - 0.35 * pan)
                rs += sig * (0.5 + 0.35 * pan)
            }
            left[i] += ls * env
            right[i] += rs * env
        }

        // 3. Heavy cast-iron gear engagement CLUNK at 1.12s
        val clunk0 = (1.12 * sampleRate).roundToInt()
        val clunk1 = min(n, (1.28 * sampleRate).roundToInt())
        for (i in clunk0 until clunk1) {
            val dt = (i - clunk0).toDouble() / sampleRate
            val thud = sin(2.0 * PI * 92.0 * dt) * exp(-dt * 28.0) * 0.36
            val clank = sin(2.0 * PI * 680.0 * dt) * exp(-dt * 65.0) * 0.16
            left[i] += thud + clank
            right[i] += thud + clank
        }

        // 4. Rhythmic articulated steel slat / sprocket clicks from 1.26s .. 3.45s panning gently left -> right
        var clickT = 1.26
        var step = 0
        while (clickT < 3.46) {
            val ci0 = (clickT * sampleRate).roundToInt()
            val ci1 = min(n, ci0 + (0.04 * sampleRate).roundToInt())
            val pan = -0.3 + 0.6 * ((clickT - 1.26) / 2.2)
            for (i in ci0 until ci1) {
                val dt = (i - ci0).toDouble() / sampleRate
                val cenv = exp(-dt * 120.0) * 0.13
                val metal = sin(2.0 * PI * 310.0 * dt) + 0.55 * sin(2.0 * PI * 1180.0 * dt) + 0.35 * (rng.nextDouble() * 2.0 - 1.0)
                left[i] += metal * cenv * (0.5 - 0.35 * pan)
                right[i] += metal * cenv * (0.5 + 0.35 * pan)
            }
            clickT += if (step < 2) 0.21 else 0.155
            step++
        }

        return packStereoWithTailFade(left, right, sampleRate)
    }

    /** Arctic Fox: airy northern Borealis pad + crystalline celesta starlight arpeggio as the fox gazes upward. */
    private fun synthesizeArcticFoxStereo(sampleRate: Int): ByteArray {
        val dur = durationForStyle(STYLE_ARCTIC_FOX)
        val n = (dur * sampleRate).roundToInt()
        val left = DoubleArray(n)
        val right = DoubleArray(n)
        val rng = Random(77L)

        // 1. Shimmering Dmaj9 Aurora Borealis Pad (D3, A3, F#4, A4, C#5, E5)
        val aurora = arrayOf(
            Triple(146.83, 0.13,  0.00),
            Triple(220.00, 0.12, -0.18),
            Triple(369.99, 0.11,  0.18),
            Triple(440.00, 0.10, -0.25),
            Triple(554.37, 0.09,  0.25),
            Triple(659.25, 0.08,  0.00)
        )
        var lpWind = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val env = min(1.0, t / 0.75)
            var ls = 0.0
            var rs = 0.0
            for ((f, amp, pan) in aurora) {
                val shimmer = 1.0 + 0.0022 * sin(2.0 * PI * 4.4 * t)
                val sig = (0.82 * sin(2.0 * PI * f * shimmer * t) + 0.18 * sin(2.0 * PI * f * 2.0 * t)) * amp
                ls += sig * (0.5 - 0.35 * pan)
                rs += sig * (0.5 + 0.35 * pan)
            }
            // Whisper-soft snowy night breeze
            val white = rng.nextDouble() * 2.0 - 1.0
            lpWind = 0.96 * lpWind + 0.04 * white
            val wind = lpWind * 0.045 * sin(min(1.0, t / 3.4) * PI)
            left[i] += ls * env + wind
            right[i] += rs * env + wind
        }

        // 2. Crystalline Celesta / Starlight upward arpeggio timed as the fox lifts its gaze
        val chimes = arrayOf(
            Triple(0.52, 587.33, -0.20), // D5
            Triple(0.78, 739.99, -0.05), // F#5
            Triple(1.04, 880.00,  0.10), // A5
            Triple(1.32, 1108.73, 0.20), // C#6
            Triple(1.62, 1174.66, 0.05)  // D6
        )
        for ((startSec, freq, pan) in chimes) {
            val i0 = (startSec * sampleRate).roundToInt()
            val i1 = min(n, ((startSec + 1.45) * sampleRate).roundToInt())
            for (i in i0 until i1) {
                val dt = (i - i0).toDouble() / sampleRate
                val env = min(1.0, dt / 0.006) * exp(-dt * 3.2) * 0.18
                val bell = sin(2.0 * PI * freq * dt) + 0.28 * sin(2.0 * PI * freq * 2.0 * dt) * exp(-dt * 6.0)
                left[i] += bell * env * (0.5 - 0.35 * pan)
                right[i] += bell * env * (0.5 + 0.35 * pan)
            }
        }

        return packStereoWithTailFade(left, right, sampleRate)
    }

    /** Minimalist: clean, warm two-note architectural chime with studio decay. */
    private fun synthesizeMinimalistStereo(sampleRate: Int): ByteArray {
        val dur = durationForStyle(STYLE_MINIMALIST)
        val n = (dur * sampleRate).roundToInt()
        val left = DoubleArray(n)
        val right = DoubleArray(n)

        val tones = arrayOf(
            Triple(0.16, 349.23, -0.12), // F4
            Triple(0.48, 523.25,  0.12), // C5
            Triple(0.48, 880.00,  0.00)  // A5 soft harmonic
        )
        for ((idx, spec) in tones.withIndex()) {
            val (startSec, freq, pan) = spec
            val gain = if (idx == 2) 0.08 else 0.22
            val i0 = (startSec * sampleRate).roundToInt()
            val i1 = min(n, ((startSec + 2.1) * sampleRate).roundToInt())
            for (i in i0 until i1) {
                val dt = (i - i0).toDouble() / sampleRate
                val env = min(1.0, dt / 0.010) * exp(-dt * 2.4) * gain
                val sig = sin(2.0 * PI * freq * dt) + 0.16 * sin(2.0 * PI * freq * 2.0 * dt) * exp(-dt * 5.0)
                left[i] += sig * env * (0.5 - 0.3 * pan)
                right[i] += sig * env * (0.5 + 0.3 * pan)
            }
        }
        return packStereoWithTailFade(left, right, sampleRate)
    }

    /** Illumination-parody swell -> falling whistle -> glass bulb crack & buzz. */
    private fun synthesizeFallingBulbStereo(sampleRate: Int): ByteArray {
        val numSamples = (INTRO_DURATION_SEC * sampleRate).roundToInt()
        val left = DoubleArray(numSamples)
        val right = DoubleArray(numSamples)
        val rng = Random(42L)

        val choir = arrayOf(
            Triple(174.61, 0.11, -0.10),
            Triple(261.63, 0.11,  0.10),
            Triple(349.23, 0.13, -0.20),
            Triple(440.00, 0.12,  0.20),
            Triple(523.25, 0.11, -0.15),
            Triple(659.25, 0.09,  0.15),
            Triple(783.99, 0.08,  0.00)
        )
        val swellEnd = min(numSamples, (1.86 * sampleRate).roundToInt())
        for (i in 0 until swellEnd) {
            val t = i.toDouble() / sampleRate
            val attack = min(1.0, t / 0.55)
            val cutoff = if (t > 1.83) min(1.0, (1.86 - t) / 0.03) else 1.0
            val env = attack * cutoff * (0.85 + 0.15 * (t / 1.85))
            var lSum = 0.0
            var rSum = 0.0
            for ((f, amp, pan) in choir) {
                val vib = 1.0 + 0.0025 * sin(2.0 * PI * 5.2 * t)
                val sig = (0.70 * sin(2.0 * PI * f * vib * t) + 0.22 * sin(2.0 * PI * (f * 2.0) * t) + 0.08 * sin(2.0 * PI * (f * 3.0) * t)) * amp
                lSum += sig * (0.5 - 0.35 * pan)
                rSum += sig * (0.5 + 0.35 * pan)
            }
            left[i] += lSum * env
            right[i] += rSum * env
        }

        var tickT = 0.12
        while (tickT < 1.84) {
            val ti0 = (tickT * sampleRate).roundToInt()
            val ti1 = min(numSamples, ti0 + (0.035 * sampleRate).roundToInt())
            for (i in ti0 until ti1) {
                val dt = (i - ti0).toDouble() / sampleRate
                val tenv = exp(-dt * 110.0) * 0.08
                val click = sin(2.0 * PI * 145.0 * dt) + 0.4 * (rng.nextDouble() * 2.0 - 1.0)
                left[i] += click * tenv
                right[i] += click * tenv
            }
            tickT += 0.16
        }

        val fallStart = (1.96 * sampleRate).roundToInt()
        val fallEnd = min(numSamples, (2.35 * sampleRate).roundToInt())
        var phase = 0.0
        for (i in fallStart until fallEnd) {
            val u = (i - fallStart).toDouble() / maxOf(1, fallEnd - fallStart)
            val freq = 940.0 * (230.0 / 940.0).pow(u.pow(1.25))
            phase += 2.0 * PI * freq / sampleRate
            val fenv = sin(PI * min(1.0, u * 1.15)) * 0.22
            val w = sin(phase)
            left[i] += w * fenv * 0.85
            right[i] += w * fenv * 1.15
        }

        val crackI0 = (2.35 * sampleRate).roundToInt()
        val crackLen = (0.42 * sampleRate).roundToInt()
        var prevN = 0.0
        val pings = arrayOf(
            doubleArrayOf(0.000, 2480.0, 0.11, 0.24),
            doubleArrayOf(0.006, 3720.0, 0.09, 0.20),
            doubleArrayOf(0.015, 5180.0, 0.08, 0.16),
            doubleArrayOf(0.055, 4250.0, 0.12, 0.13),
            doubleArrayOf(0.110, 3190.0, 0.10, 0.11),
            doubleArrayOf(0.175, 4860.0, 0.09, 0.09),
            doubleArrayOf(0.240, 3620.0, 0.08, 0.07)
        )
        for (k in 0 until crackLen) {
            val idx = crackI0 + k
            if (idx >= numSamples) break
            val dt = k.toDouble() / sampleRate
            val rawN = rng.nextDouble() * 2.0 - 1.0
            val hpN = rawN - prevN
            prevN = rawN
            var sig = hpN * exp(-dt * 58.0) * 0.55 + sin(2.0 * PI * 410.0 * dt) * exp(-dt * 42.0) * 0.28
            for (p in pings) {
                if (dt >= p[0]) {
                    val pdt = dt - p[0]
                    sig += sin(2.0 * PI * p[1] * pdt) * exp(-pdt * (5.0 / p[2])) * p[3]
                }
            }
            left[idx] += sig * 0.80
            right[idx] += sig * 1.20
        }

        for ((zs, zd) in arrayOf(2.50 to 0.055, 2.68 to 0.048)) {
            val zi0 = (zs * sampleRate).roundToInt()
            val zi1 = min(numSamples, ((zs + zd) * sampleRate).roundToInt())
            for (i in zi0 until zi1) {
                val dt = (i - zi0).toDouble() / sampleRate
                val sq = if (sin(2.0 * PI * 980.0 * dt) > 0.0) 1.0 else -1.0
                val buzz = (0.5 * sin(2.0 * PI * 120.0 * dt) + 0.35 * sin(2.0 * PI * 360.0 * dt) + 0.25 * sq) * 0.14
                left[i] += buzz * 0.85
                right[i] += buzz * 1.15
            }
        }

        val p0 = (2.88 * sampleRate).roundToInt()
        val p1 = min(numSamples, (3.32 * sampleRate).roundToInt())
        for (i in p0 until p1) {
            val dt = (i - p0).toDouble() / sampleRate
            val penv = min(1.0, dt / 0.008) * exp(-dt * 9.5) * 0.22
            val pluck = sin(2.0 * PI * 130.81 * dt) + 0.35 * sin(2.0 * PI * 261.63 * dt)
            left[i] += pluck * penv
            right[i] += pluck * penv
        }

        return packStereoWithTailFade(left, right, sampleRate)
    }

    // =========================================================================
    // AHA MOMENT SOUND EFFECTS (Chime | Lightbulb Spark & Ding | Warm Bell | Off)
    // =========================================================================
    fun normalizeAhaSfxStyle(style: String?): String {
        return when (style?.trim()?.lowercase()) {
            "off", "none", "false" -> "off"
            "bulb_ding", "lightbulb", "bulb" -> "bulb_ding"
            "warm_ding", "ding", "bell" -> "warm_ding"
            else -> "chime"
        }
    }

    fun synthesizeAhaSfxStereo44k(style: String, sampleRate: Int = 44100): ByteArray {
        val clean = normalizeAhaSfxStyle(style)
        if (clean == "off") return ByteArray(0)

        val durSec = 1.35
        val numSamples = (durSec * sampleRate).roundToInt()
        val left = DoubleArray(numSamples)
        val right = DoubleArray(numSamples)

        fun addTone(startSec: Double, freq: Double, amp: Double, decay: Double, pan: Double = 0.0) {
            val i0 = (startSec * sampleRate).roundToInt().coerceAtLeast(0)
            val lGain = 1.0 - kotlin.math.max(0.0, pan) * 0.25
            val rGain = 1.0 + min(0.0, pan) * 0.25
            for (i in i0 until numSamples) {
                val dt = (i - i0).toDouble() / sampleRate
                val attack = min(1.0, dt / 0.005)
                val env = attack * exp(-dt * decay) * amp
                if (dt > 0.02 && env < 0.0004) break
                val sig = sin(2.0 * PI * freq * dt)
                left[i] += sig * env * lGain
                right[i] += sig * env * rGain
            }
        }

        when (clean) {
            "bulb_ding" -> {
                // Audible warm tungsten switch-on spark + bright resonant lightbulb glass ding
                val rng = java.util.Random(42L)
                var prev = 0.0
                val sparkLen = (0.065 * sampleRate).roundToInt()
                for (i in 0 until min(numSamples, sparkLen)) {
                    val dt = i.toDouble() / sampleRate
                    val n = rng.nextDouble() * 2.0 - 1.0
                    val hp = n - prev
                    prev = n
                    val snap = (hp * 0.42 + sin(2.0 * PI * 2150.0 * dt) * 0.45 + sin(2.0 * PI * 4300.0 * dt) * 0.22) *
                        exp(-dt * 68.0) * 0.36
                    left[i] += snap * 0.95
                    right[i] += snap * 1.05
                }
                addTone(0.045, 880.00, 0.52, 2.8, -0.05)   // A5 warm fundamental
                addTone(0.045, 1318.51, 0.44, 3.2, 0.06)   // E6 crisp fifth shimmer
                addTone(0.045, 1760.00, 0.34, 4.1, 0.0)    // A6 resonant octave
                addTone(0.045, 2637.02, 0.16, 7.5, 0.04)   // E7 glass strike partial
            }
            "warm_ding" -> {
                // Focused studio brass bell ding
                addTone(0.0, 659.25, 0.48, 2.6, -0.04)     // E5 warmth
                addTone(0.0, 1318.51, 0.54, 3.1, 0.04)     // E6 clarity
                addTone(0.0, 1975.53, 0.26, 4.8, 0.0)      // B6 harmonic ring
                addTone(0.0, 2637.02, 0.12, 8.0, 0.0)      // E7 strike attack
            }
            else -> {
                // Soft Crystal Chime (arpeggiated G5 -> D6 -> G6 bloom with warm octave sustain)
                addTone(0.000, 783.99, 0.44, 2.8, -0.10)   // G5
                addTone(0.065, 1174.66, 0.48, 3.0, 0.05)   // D6
                addTone(0.115, 1567.98, 0.40, 3.4, 0.12)   // G6 sparkle
                addTone(0.115, 2349.32, 0.14, 5.2, -0.06)  // D7 air shimmer
            }
        }

        // Peak-normalize cleanly to 1.05 pre-tanh (~0.78 / -2.1 dBFS output peak) so cues ring clearly
        var peak = 0.01
        for (i in 0 until numSamples) {
            val m = kotlin.math.max(abs(left[i]), abs(right[i]))
            if (m > peak) peak = m
        }
        val gain = 1.05 / peak
        for (i in 0 until numSamples) {
            left[i] *= gain
            right[i] *= gain
        }

        return packStereoWithTailFade(left, right, sampleRate)
    }

    fun writeAhaSfxWav(style: String, outWav: java.io.File, sampleRate: Int = 44100) {
        val pcm = synthesizeAhaSfxStereo44k(style, sampleRate)
        AndroidTtsEngine.writeWavFile(outWav, pcm, sampleRate, 2)
    }
}
