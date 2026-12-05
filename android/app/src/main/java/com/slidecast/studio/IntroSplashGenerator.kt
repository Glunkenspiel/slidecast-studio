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
 * Illumination-parody 3.60s Studio Bumper ("CONVEYOR BELT"):
 * A glowing floating incandescent lightbulb glides proudly along a moving conveyor belt
 * under a grand theatrical spotlight + angelic choir swell... rolls right off the edge,
 * plummets with a falling whistle, and cracks on the studio floor with sparks & glass shards!
 */
object IntroSplashGenerator {

    const val INTRO_DURATION_SEC = 3.60
    private const val IMPACT_SEC = 2.35
    private const val WIDTH = 1920f
    private const val HEIGHT = 1080f

    private data class ShardSpec(
        val vx: Float,
        val vy: Float,
        val rotSpeed: Float,
        val size: Float
    )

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

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 94f
        letterSpacing = 0.06f
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 22f
        letterSpacing = 0.32f
        textAlign = Paint.Align.CENTER
    }

    /** Draw exact 1920x1080 animation frame at time [tSec] (0.0 .. 3.60s). */
    fun drawIntroFrame(canvas: Canvas, tSec: Double) {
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

        // 1. Deep cinema dark stage
        canvas.drawColor(Color.rgb(7, 9, 14))

        // 2. Grand "Illumination"-style overhead theatrical spotlight cone
        val spotPath = Path().apply {
            moveTo(820f, -20f)
            lineTo(1100f, -20f)
            lineTo(1620f, 900f)
            lineTo(300f, 900f)
            close()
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

        // Floor horizon line
        strokePaint.color = Color.argb(56, 148, 163, 184)
        strokePaint.strokeWidth = 2f
        canvas.drawLine(160f, 888f, 1760f, 888f, strokePaint)

        // 3. "CONVEYOR BELT" Illuminated Studio Title (final 'T' tilts slightly when bulb cracks!)
        val titleAlpha = (min(1f, t / 0.55f) * 255).roundToInt().coerceIn(0, 255)
        titlePaint.color = if (isLit) {
            Color.argb(titleAlpha, 255, 249, 235)
        } else {
            Color.argb(titleAlpha, 220, 227, 238)
        }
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

        subPaint.color = if (isLit) {
            Color.argb(titleAlpha, 232, 168, 56)
        } else {
            Color.argb(titleAlpha, 100, 116, 139)
        }
        canvas.drawText("ILLUMINATED STORIES IN MOTION", 960f, 405f, subPaint)

        // 4. Industrial Conveyor Belt (x = 430..1310, y = 660..712)
        val beltLeft = 430f
        val beltRight = 1310f
        val beltTop = 660f
        val beltH = 52f

        // Support legs
        strokePaint.color = Color.rgb(40, 50, 68)
        strokePaint.strokeWidth = 14f
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(540f, beltTop + beltH, 510f, 888f, strokePaint)
        canvas.drawLine(1190f, beltTop + beltH, 1220f, 888f, strokePaint)

        // Belt housing
        val beltRect = RectF(beltLeft, beltTop, beltRight, beltTop + beltH)
        fillPaint.color = Color.rgb(21, 28, 39)
        canvas.drawRoundRect(beltRect, 26f, 26f, fillPaint)
        strokePaint.color = if (isLit) Color.rgb(234, 179, 8) else Color.rgb(71, 85, 105)
        strokePaint.strokeWidth = 4f
        canvas.drawRoundRect(beltRect, 26f, 26f, strokePaint)

        // Moving belt treads along top
        val beltDist = if (tSec < IMPACT_SEC) {
            (tSec * 240.0).toFloat()
        } else {
            (IMPACT_SEC * 240.0 + (tSec - IMPACT_SEC) * 40.0).toFloat()
        }
        canvas.save()
        canvas.clipRect(beltLeft + 20f, beltTop - 8f, beltRight - 20f, beltTop + 4f)
        fillPaint.color = if (isLit) Color.rgb(251, 191, 36) else Color.rgb(100, 116, 139)
        var tx = beltLeft - 40f + (beltDist % 44f)
        while (tx < beltRight + 40f) {
            canvas.drawRoundRect(RectF(tx, beltTop - 5f, tx + 18f, beltTop + 1f), 2f, 2f, fillPaint)
            tx += 44f
        }
        canvas.restore()

        // Spinning rollers inside belt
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

        // 5. Floating -> Edge-Hang -> Falling -> Cracked Incandescent Lightbulb!
        val bx: Float
        val by: Float
        val rotDeg: Float

        when {
            tSec < 1.85 -> {
                val u = (tSec / 1.85).toFloat()
                bx = 510f + u * (1332f - 510f)
                by = 538f + sin(t * 7.5f) * 11f
                rotDeg = sin(t * 5.2f) * 3.5f

                // Warm levitation glow on belt below floating bulb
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
        drawBulb(canvas, isLit, isCracked, if (isLit) (if (isCracked) 0.55f else 1f) else 0f)
        canvas.restore()

        // 6. Impact spark flash + skittering glass shards + smoke wisp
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
                        1428f + cos(ang).toFloat() * r1,
                        860f + sin(ang).toFloat() * r1,
                        1428f + cos(ang).toFloat() * r2,
                        860f + sin(ang).toFloat() * r2,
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
                canvas.rotate((s.rotSpeed * physT * 57.3f))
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

    private fun drawBulb(canvas: Canvas, isLit: Boolean, isCracked: Boolean, glowStrength: Float) {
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

            strokePaint.color = Color.argb((216 * glowStrength).roundToInt(), 255, 218, 110)
            strokePaint.strokeWidth = 4f
            strokePaint.strokeCap = Paint.Cap.ROUND
            var a = -PI * 0.85
            while (a <= PI * 0.85) {
                canvas.drawLine(
                    (cos(a) * 68.0).toFloat(), -22f + (sin(a) * 68.0).toFloat(),
                    (cos(a) * 96.0).toFloat(), -22f + (sin(a) * 96.0).toFloat(),
                    strokePaint
                )
                a += PI * 0.24
            }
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
            globe.lineTo(-10f, -48f)
            globe.lineTo(2f, -66f)
            globe.lineTo(14f, -40f)
            globe.lineTo(34f, -52f)
            globe.lineTo(26f, -18f)
            globe.lineTo(44f, -4f)
            globe.lineTo(22f, 12f)
            globe.lineTo(20f, 34f)
            globe.close()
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

        if (isCracked) {
            strokePaint.color = Color.argb(165, 226, 232, 240)
            strokePaint.strokeWidth = 2.2f
            val cracks = Path().apply {
                moveTo(-10f, -48f); lineTo(-4f, -12f); lineTo(-22f, 6f)
                moveTo(14f, -40f); lineTo(6f, -6f); lineTo(18f, 14f)
            }
            canvas.drawPath(cracks, strokePaint)
        }

        // Tungsten filament
        strokePaint.color = if (isLit) Color.rgb(255, 251, 235) else Color.rgb(71, 85, 105)
        strokePaint.strokeWidth = if (isLit) 3.8f else 2.8f
        val fil = Path().apply {
            moveTo(-10f, 34f)
            lineTo(-13f, -14f)
            lineTo(-6f, -26f)
            lineTo(0f, -14f)
            lineTo(6f, -26f)
            lineTo(13f, -12f)
            lineTo(10f, 34f)
        }
        canvas.drawPath(fil, strokePaint)

        // Screw base
        fillPaint.color = Color.rgb(51, 65, 85)
        strokePaint.color = Color.rgb(148, 163, 184)
        strokePaint.strokeWidth = 2f
        val r1 = RectF(-20f, 34f, 20f, 44f)
        val r2 = RectF(-18f, 45f, 18f, 54f)
        canvas.drawRoundRect(r1, 3f, 3f, fillPaint)
        canvas.drawRoundRect(r1, 3f, 3f, strokePaint)
        canvas.drawRoundRect(r2, 3f, 3f, fillPaint)
        canvas.drawRoundRect(r2, 3f, 3f, strokePaint)

        val tip = Path().apply {
            moveTo(-11f, 54f); lineTo(11f, 54f); lineTo(6f, 63f); lineTo(-6f, 63f); close()
        }
        fillPaint.color = Color.rgb(30, 41, 59)
        canvas.drawPath(tip, fillPaint)
    }

    /** Synthesize 3.60s 44100Hz Stereo 16-bit PCM jingle matching the Illumination-parody gag. */
    fun synthesizeIntroStereo44k(sampleRate: Int = 44100): ByteArray {
        val numSamples = (INTRO_DURATION_SEC * sampleRate).roundToInt()
        val left = DoubleArray(numSamples)
        val right = DoubleArray(numSamples)
        val rng = Random(42L)

        // 1. 0.00s - 1.85s: Grand angelic Fmaj9 choir swell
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
                val sig = (
                    0.70 * sin(2.0 * PI * f * vib * t) +
                        0.22 * sin(2.0 * PI * (f * 2.0) * t) +
                        0.08 * sin(2.0 * PI * (f * 3.0) * t)
                    ) * amp
                lSum += sig * (0.5 - 0.35 * pan)
                rSum += sig * (0.5 + 0.35 * pan)
            }
            left[i] += lSum * env
            right[i] += rSum * env
        }

        // Subtle conveyor roller ticks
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

        // 2. 1.96s - 2.35s: Falling whistle pitch drop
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

        // 3. 2.35s: Glass lightbulb CRACK + crystal shard tinkles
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
            val pop = hpN * exp(-dt * 58.0) * 0.55
            val hollow = sin(2.0 * PI * 410.0 * dt) * exp(-dt * 42.0) * 0.28
            var sig = pop + hollow
            for (p in pings) {
                if (dt >= p[0]) {
                    val pdt = dt - p[0]
                    sig += sin(2.0 * PI * p[1] * pdt) * exp(-pdt * (5.0 / p[2])) * p[3]
                }
            }
            left[idx] += sig * 0.80
            right[idx] += sig * 1.20
        }

        // 4. 2.50s & 2.68s: Two electric filament buzz-flickers + comedic C3 pluck at 2.88s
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

        val fadeSamples = (0.16 * sampleRate).roundToInt()
        val out = ByteBuffer.allocate(numSamples * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until numSamples) {
            val fade = if (i >= numSamples - fadeSamples) {
                (numSamples - i).toDouble() / maxOf(1, fadeSamples)
            } else 1.0
            val lv = (tanh(left[i] * fade).coerceIn(-0.95, 0.95) * 32767.0).roundToInt().toShort()
            val rv = (tanh(right[i] * fade).coerceIn(-0.95, 0.95) * 32767.0).roundToInt().toShort()
            out.putShort(lv)
            out.putShort(rv)
        }
        return out.array()
    }
}
