package com.slidecast.studio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Generates the 2.65s "Conveyor Belt" intro splash keyframes (1920x1080 HTML/SVG)
 * and matching synthesized studio jingle PCM synced to the incandescent bulb ignition.
 */
object IntroSplashGenerator {

    private data class Note(
        val startSec: Double,
        val freqHz: Double,
        val durSec: Double,
        val amp: Double,
        val warmth: Double
    )

    private val JINGLE_NOTES = listOf(
        Note(0.14, 261.63, 0.32, 0.18, 0.35),  // C4 conveyor pulse 1
        Note(0.46, 392.00, 0.34, 0.19, 0.35),  // G4 conveyor pulse 2
        Note(0.76, 440.00, 0.28, 0.15, 0.30),  // A4 lift
        // Bulb ignites at 1.05s:
        Note(1.05, 523.25, 1.45, 0.24, 0.50),  // C5 warm glow
        Note(1.11, 659.25, 1.38, 0.20, 0.45),  // E5
        Note(1.17, 783.99, 1.32, 0.19, 0.45),  // G5
        Note(1.24, 1174.66, 1.25, 0.15, 0.35)  // D6 incandescent sparkle
    )

    // 3 timed visual stages matching the jingle (total = 2.65s)
    val STAGE_SPECS = listOf(
        "text_only" to 0.55,
        "bulb_off" to 0.50,
        "bulb_on" to 1.60
    )

    fun introHtmlList(): List<String> = STAGE_SPECS.map { (stage, _) -> splashFrameHtml(stage) }

    fun synthesizeIntroAudioClips(
        sampleRate: Int,
        channels: Int,
        workDir: File
    ): List<SynthesizedAudio> {
        val totalSec = STAGE_SPECS.sumOf { it.second }
        val totalSamples = (totalSec * sampleRate).roundToInt()
        val mix = DoubleArray(totalSamples)

        for (note in JINGLE_NOTES) {
            val startI = (note.startSec * sampleRate).roundToInt().coerceIn(0, totalSamples)
            val endI = ((note.startSec + note.durSec) * sampleRate).roundToInt().coerceIn(0, totalSamples)
            val attack = maxOf(1, (0.012 * sampleRate).roundToInt())
            for (i in startI until endI) {
                val t = (i - startI).toDouble() / sampleRate
                val env = min(1.0, (i - startI).toDouble() / attack) * exp(-t * (3.2 / maxOf(0.25, note.durSec)))
                val s = sin(2.0 * PI * note.freqHz * t) +
                    note.warmth * 0.38 * sin(2.0 * PI * (note.freqHz * 2.0) * t) +
                    note.warmth * 0.14 * sin(2.0 * PI * (note.freqHz * 3.0) * t)
                mix[i] += s * note.amp * env
            }
        }

        val fadeSamples = (0.18 * sampleRate).roundToInt()
        val clips = mutableListOf<SynthesizedAudio>()
        var sampleCursor = 0

        for ((idx, spec) in STAGE_SPECS.withIndex()) {
            val durSec = spec.second
            val count = if (idx == STAGE_SPECS.lastIndex) {
                totalSamples - sampleCursor
            } else {
                (durSec * sampleRate).roundToInt()
            }.coerceAtLeast(1)

            val buf = ByteBuffer.allocate(count * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (k in 0 until count) {
                val globalIdx = sampleCursor + k
                var v = if (globalIdx < mix.size) mix[globalIdx] else 0.0
                if (globalIdx >= totalSamples - fadeSamples) {
                    v *= (totalSamples - globalIdx).toDouble() / maxOf(1, fadeSamples)
                }
                val pcm16 = (tanh(v).coerceIn(-0.95, 0.95) * 32767.0).roundToInt().toShort()
                for (c in 0 until channels) {
                    buf.putShort(pcm16)
                }
            }
            sampleCursor += count

            clips.add(
                SynthesizedAudio(
                    wavFile = File(workDir, "intro_$idx.pcm"),
                    sampleRate = sampleRate,
                    channels = channels,
                    pcmBytes = buf.array(),
                    durationSec = count.toDouble() / sampleRate,
                    cues = emptyList()
                )
            )
        }
        return clips
    }

    private fun splashFrameHtml(stage: String): String {
        val showBulb = stage == "bulb_off" || stage == "bulb_on"
        val isLit = stage == "bulb_on"
        val bulbOpacity = if (showBulb) "1" else "0"
        val glowOpacity = if (isLit) "1" else "0"
        val filamentStroke = if (isLit) "#fff6cc" else "#4b5563"
        val glassFill = if (isLit) "url(#litGlass)" else "rgba(255,255,255,0.03)"
        val glassStroke = if (isLit) "#f5b841" else "#475569"
        val wordColor = if (isLit) "#fff8e7" else "#e5e9f0"
        val wordShadow = if (isLit) "0 0 42px rgba(255, 200, 87, 0.42)" else "none"
        val beltAccent = if (isLit) "#f5b841" else "#64748b"
        val tagColor = if (isLit) "#e8a838" else "#6b7688"

        return """<!DOCTYPE html>
<html>
<head>
<meta charset="UTF-8" />
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  html, body { width: 1920px; height: 1080px; overflow: hidden; background: #0c0f14; font-family: 'Roboto', sans-serif; }
  .stage { position: relative; width: 1920px; height: 1080px; display: flex; flex-direction: column; align-items: center; justify-content: center; background: #0c0f14; }
  .ambient-glow { position: absolute; width: 980px; height: 980px; top: 40px; left: 50%; transform: translateX(-50%); border-radius: 50%; background: radial-gradient(circle, rgba(255,209,102,0.34) 0%, rgba(232,168,56,0.13) 38%, transparent 70%); opacity: $glowOpacity; }
  .bulb-wrap { position: relative; z-index: 2; margin-bottom: 34px; opacity: $bulbOpacity; }
  .wordmark { position: relative; z-index: 2; font-size: 112px; font-weight: 800; letter-spacing: -0.03em; color: $wordColor; text-shadow: $wordShadow; line-height: 1; }
  .belt-track { position: relative; z-index: 2; margin-top: 30px; width: 680px; height: 14px; border-radius: 99px; border: 2px solid $beltAccent; background: rgba(255,255,255,0.03); display: flex; align-items: center; justify-content: space-between; padding: 0 18px; }
  .roller { width: 6px; height: 6px; border-radius: 50%; background: $beltAccent; }
  .tagline { position: relative; z-index: 2; margin-top: 26px; font-size: 24px; font-weight: 600; letter-spacing: 0.22em; text-transform: uppercase; color: $tagColor; }
</style>
</head>
<body>
  <div class="stage">
    <div class="ambient-glow"></div>
    <div class="bulb-wrap">
      <svg width="320" height="320" viewBox="0 0 320 320" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <radialGradient id="litGlass" cx="50%" cy="44%" r="55%">
            <stop offset="0%" stop-color="#fffbeb" stop-opacity="0.98"/>
            <stop offset="42%" stop-color="#ffd166" stop-opacity="0.72"/>
            <stop offset="85%" stop-color="#e89a25" stop-opacity="0.28"/>
            <stop offset="100%" stop-color="#e89a25" stop-opacity="0.06"/>
          </radialGradient>
        </defs>
        <g stroke="#ffd166" stroke-width="5" stroke-linecap="round" opacity="$glowOpacity">
          <line x1="160" y1="16" x2="160" y2="42"/>
          <line x1="68" y1="54" x2="86" y2="72"/>
          <line x1="252" y1="54" x2="234" y2="72"/>
          <line x1="34" y1="142" x2="62" y2="142"/>
          <line x1="286" y1="142" x2="258" y2="142"/>
          <line x1="66" y1="224" x2="88" y2="208"/>
          <line x1="254" y1="224" x2="232" y2="208"/>
        </g>
        <path d="M160 58 C110 58 76 94 76 142 C76 174 96 196 112 218 C119 228 122 238 122 248 L198 248 C198 238 201 228 208 218 C224 196 244 174 244 142 C244 94 210 58 160 58 Z"
              fill="$glassFill" stroke="$glassStroke" stroke-width="5"/>
        <path d="M138 248 L142 174 M182 248 L178 174" stroke="$filamentStroke" stroke-width="3.5" fill="none"/>
        <path d="M142 174 Q148 152 154 172 Q160 152 166 172 Q172 152 178 174"
              stroke="$filamentStroke" stroke-width="5" stroke-linecap="round" stroke-linejoin="round" fill="none"/>
        <rect x="124" y="248" width="72" height="16" rx="4" fill="#334155" stroke="#64748b" stroke-width="2.5"/>
        <rect x="128" y="266" width="64" height="14" rx="4" fill="#273244" stroke="#64748b" stroke-width="2.5"/>
        <path d="M138 280 L182 280 L172 296 L148 296 Z" fill="#1e293b" stroke="#64748b" stroke-width="2.5"/>
      </svg>
    </div>
    <div class="wordmark">Conveyor Belt</div>
    <div class="belt-track">
      <span class="roller"></span><span class="roller"></span><span class="roller"></span>
      <span class="roller"></span><span class="roller"></span><span class="roller"></span>
      <span class="roller"></span><span class="roller"></span><span class="roller"></span>
    </div>
    <div class="tagline">IDEAS IN MOTION</div>
  </div>
</body>
</html>"""
    }
}
