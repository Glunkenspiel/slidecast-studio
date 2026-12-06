package com.slidecast.studio

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    companion object {
        fun sanitizeTitleForFilename(deckTitle: String): String {
            val cleaned = deckTitle
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .trimEnd('.', ' ')
                .take(64)
                .trimEnd('.', ' ')
            return cleaned.ifBlank { "Conveyor Belt" }
        }

        fun buildVideoFileName(deckTitle: String, date: Date = Date()): String {
            val titlePart = sanitizeTitleForFilename(deckTitle)
            val stamp = SimpleDateFormat("yyyy MM dd HH mm", Locale.US).format(date)
            return "$titlePart $stamp.mp4"
        }
    }

    private data class GallerySaveResult(
        val savedPath: String,
        val savedToGallery: Boolean,
        val finalDisplayName: String,
        val error: String? = null
    )

    private lateinit var webView: WebView
    private lateinit var ttsEngine: AndroidTtsEngine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var latestMp4File: File? = null
    private var latestMp4DisplayName: String = "Conveyor Belt.mp4"
    private var selectedBgmFile: File? = null
    private var selectedBgmName: String? = null
    @Volatile private var selectedBgmAnalysis: BgmSmartSlicer.BgmAnalysis? = null

    private val prefs by lazy { getSharedPreferences("slidecast_prefs", Context.MODE_PRIVATE) }
    private val rendersDir by lazy { File(cacheDir, "renders").apply { mkdirs() } }
    private val exportsDir by lazy { File(filesDir, "exports").apply { mkdirs() } }
    private val bgmDir by lazy { File(cacheDir, "bgm").apply { mkdirs() } }

    private val saveVideoLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val src = latestMp4File
        if (src == null || !src.exists()) {
            emitJsEvent("video_saved_as", JSONObject().apply {
                put("ok", false)
                put("error", "No rendered MP4 is currently available.")
            })
            return@registerForActivityResult
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { inp ->
                        inp.copyTo(out)
                        out.flush()
                    }
                } ?: throw IOException("Could not open destination file for writing.")
            }.onSuccess {
                emitJsEvent("video_saved_as", JSONObject().apply {
                    put("ok", true)
                    put("filename", resolveDisplayName(uri) ?: latestMp4DisplayName)
                })
            }.onFailure { err ->
                emitJsEvent("video_saved_as", JSONObject().apply {
                    put("ok", false)
                    put("error", err.message ?: "Failed to save MP4 copy.")
                })
            }
        }
    }

    private val bgmPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val displayName = resolveDisplayName(uri) ?: "background.mp3"
                val dest = File(bgmDir, "selected_bgm.mp3")
                contentResolver.openInputStream(uri)?.use { inp ->
                    dest.outputStream().use { out -> inp.copyTo(out) }
                } ?: throw RuntimeException("Could not read selected audio file.")
                selectedBgmFile = dest
                selectedBgmName = displayName
                val analysis = runCatching { BgmSmartSlicer.analyzeAudioFile(dest) }.getOrNull()
                selectedBgmAnalysis = analysis
                emitJsEvent("bgm_selected", JSONObject().apply {
                    put("ok", true)
                    put("filename", displayName)
                    put("size_kb", (dest.length() / 1024L).coerceAtLeast(1L))
                    if (analysis != null) {
                        put("duration_sec", (analysis.durationSec * 10.0).toInt() / 10.0)
                        put("bpm", analysis.bpm.toInt())
                        put("peak_time_sec", (analysis.peakTimeSec * 10.0).toInt() / 10.0)
                    }
                })
            } catch (t: Throwable) {
                emitJsEvent("bgm_selected", JSONObject().apply {
                    put("ok", false)
                    put("error", t.message ?: "Failed to load background MP3.")
                })
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ttsEngine = AndroidTtsEngine(this)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/renders/", WebViewAssetLoader.InternalStoragePathHandler(this, rendersDir))
            .build()

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            setBackgroundColor(0xFF0C0F14.toInt())
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)
            }
            addJavascriptInterface(StudioBridge(), "AndroidStudio")
        }

        val container = android.widget.FrameLayout(this).apply {
            setBackgroundColor(0xFF0C0F14.toInt())
            addView(webView)
        }
        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setContentView(container)
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        ttsEngine.shutdown()
    }

    private fun emitJsEvent(eventType: String, payload: JSONObject) {
        val wrapped = JSONObject().apply {
            put("type", eventType)
            put("data", payload)
        }
        val js = "window.__onNativeEvent && window.__onNativeEvent(${JSONObject.quote(wrapped.toString())});"
        runOnUiThread {
            webView.evaluateJavascript(js, null)
        }
    }

    private fun uniqueTargetFile(dir: File, baseDisplayName: String): File {
        val baseStem = baseDisplayName.removeSuffix(".mp4")
        var candidate = File(dir, baseDisplayName)
        var counter = 2
        while (candidate.exists()) {
            candidate = File(dir, "$baseStem ($counter).mp4")
            counter++
        }
        return candidate
    }

    private suspend fun saveMp4ToGallery(mp4File: File, baseDisplayName: String): GallerySaveResult =
        withContext(Dispatchers.IO) {
            // Keep a persistent app-owned export copy using the clean <Title> YYYY MM DD HH MM.mp4 filename
            val persistentCopy = runCatching {
                val oldExports = exportsDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
                oldExports.drop(6).forEach { it.delete() }
                val dest = uniqueTargetFile(exportsDir, baseDisplayName)
                mp4File.inputStream().use { inp ->
                    dest.outputStream().use { out ->
                        inp.copyTo(out)
                        out.flush()
                    }
                }
                dest
            }.getOrNull()

            if (persistentCopy != null && persistentCopy.exists()) {
                latestMp4File = persistentCopy
                latestMp4DisplayName = persistentCopy.name
            } else {
                latestMp4File = mp4File
                latestMp4DisplayName = baseDisplayName
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val baseStem = baseDisplayName.removeSuffix(".mp4")
                val secSuffix = SimpleDateFormat("ss", Locale.US).format(Date())
                val candidates = listOf(
                    baseDisplayName,
                    "$baseStem (2).mp4",
                    "$baseStem (3).mp4",
                    "$baseStem-$secSuffix.mp4"
                )
                var lastError: String? = null
                val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

                for (candidateName in candidates) {
                    var insertedUri: Uri? = null
                    val attempt = runCatching {
                        val nowSec = System.currentTimeMillis() / 1000L
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.DISPLAY_NAME, candidateName)
                            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ConveyorBelt")
                            put(MediaStore.Video.Media.IS_PENDING, 1)
                            put(MediaStore.Video.Media.DATE_ADDED, nowSec)
                            put(MediaStore.Video.Media.DATE_MODIFIED, nowSec)
                        }
                        val uri = contentResolver.insert(collection, values)
                            ?: contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                            ?: throw IOException("MediaStore.insert returned null for $candidateName")
                        insertedUri = uri

                        val bytesCopied = contentResolver.openOutputStream(uri)?.use { out ->
                            mp4File.inputStream().use { inp ->
                                val n = inp.copyTo(out)
                                out.flush()
                                n
                            }
                        } ?: throw IOException("MediaStore.openOutputStream returned null for $candidateName")

                        if (bytesCopied <= 0L) {
                            throw IOException("Zero bytes written to MediaStore for $candidateName")
                        }

                        val clearPending = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        contentResolver.update(uri, clearPending, null, null)
                        candidateName
                    }

                    if (attempt.isSuccess) {
                        val savedName = attempt.getOrThrow()
                        latestMp4DisplayName = savedName
                        return@withContext GallerySaveResult(
                            savedPath = "Movies/ConveyorBelt/$savedName",
                            savedToGallery = true,
                            finalDisplayName = savedName
                        )
                    } else {
                        lastError = attempt.exceptionOrNull()?.message ?: "MediaStore write failed"
                        insertedUri?.let { staleUri ->
                            runCatching { contentResolver.delete(staleUri, null, null) }
                        }
                    }
                }

                // Fallback to app-specific external Movies directory (always writable without runtime permissions)
                val extMovies = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                    ?.let { File(it, "ConveyorBelt").apply { mkdirs() } }
                if (extMovies != null) {
                    val fallbackDest = runCatching {
                        val dest = uniqueTargetFile(extMovies, baseDisplayName)
                        mp4File.inputStream().use { inp ->
                            dest.outputStream().use { out ->
                                inp.copyTo(out)
                                out.flush()
                            }
                        }
                        dest
                    }.getOrNull()
                    if (fallbackDest != null && fallbackDest.exists()) {
                        return@withContext GallerySaveResult(
                            savedPath = fallbackDest.absolutePath,
                            savedToGallery = false,
                            finalDisplayName = fallbackDest.name,
                            error = lastError
                        )
                    }
                }

                return@withContext GallerySaveResult(
                    savedPath = persistentCopy?.absolutePath ?: mp4File.absolutePath,
                    savedToGallery = false,
                    finalDisplayName = baseDisplayName,
                    error = lastError
                )
            } else {
                val extMovies = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                    ?.let { File(it, "ConveyorBelt").apply { mkdirs() } }
                val dest = if (extMovies != null) {
                    val target = uniqueTargetFile(extMovies, baseDisplayName)
                    runCatching {
                        mp4File.inputStream().use { inp ->
                            target.outputStream().use { out ->
                                inp.copyTo(out)
                                out.flush()
                            }
                        }
                        MediaScannerConnection.scanFile(
                            this@MainActivity,
                            arrayOf(target.absolutePath),
                            arrayOf("video/mp4"),
                            null
                        )
                        target
                    }.getOrNull()
                } else {
                    null
                }
                val finalFile = dest ?: persistentCopy ?: mp4File
                return@withContext GallerySaveResult(
                    savedPath = finalFile.absolutePath,
                    savedToGallery = dest != null,
                    finalDisplayName = finalFile.name
                )
            }
        }

    inner class StudioBridge {

        @JavascriptInterface
        fun getSplashStyle(): String {
            return IntroSplashGenerator.normalizeStyle(
                prefs.getString("splash_style", IntroSplashGenerator.DEFAULT_STYLE)
            )
        }

        @JavascriptInterface
        fun saveSplashStyle(style: String) {
            val clean = IntroSplashGenerator.normalizeStyle(style)
            prefs.edit().putString("splash_style", clean).apply()
        }

        @JavascriptInterface
        fun saveAhaSfx(style: String) {
            val clean = IntroSplashGenerator.normalizeAhaSfxStyle(style)
            prefs.edit().putString("aha_sfx", clean).apply()
        }

        @JavascriptInterface
        fun previewAhaSfx(style: String) {
            val clean = IntroSplashGenerator.normalizeAhaSfxStyle(style)
            prefs.edit().putString("aha_sfx", clean).apply()
            if (clean == "off") {
                emitJsEvent("aha_preview_ready", JSONObject().apply {
                    put("ok", false)
                    put("error", "Aha sound effect is turned Off.")
                })
                return
            }
            scope.launch(Dispatchers.IO) {
                val pcm = IntroSplashGenerator.synthesizeAhaSfxStereo44k(clean, 44100)
                val outWav = File(rendersDir, "aha_preview_$clean.wav")
                AndroidTtsEngine.writeWavFile(outWav, pcm, 44100, 2)
                runCatching {
                    val track = android.media.AudioTrack.Builder()
                        .setAudioAttributes(
                            android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        .setAudioFormat(
                            android.media.AudioFormat.Builder()
                                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(44100)
                                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                                .build()
                        )
                        .setBufferSizeInBytes(maxOf(4096, pcm.size))
                        .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                        .build()
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    kotlinx.coroutines.delay((pcm.size / (44100.0 * 4.0) * 1000.0).toLong() + 180L)
                    track.stop()
                    track.release()
                }
                emitJsEvent("aha_preview_ready", JSONObject().apply {
                    put("ok", true)
                    put("style", clean)
                    put("native_played", true)
                    put("audio_url", "https://appassets.androidplatform.net/renders/${outWav.name}")
                })
            }
        }

        @JavascriptInterface
        fun loadInitAsync() {
            scope.launch {
                val apiKey = prefs.getString("gemini_api_key", "") ?: ""
                val voiceData = ttsEngine.listVoicesJson(apiKey.isNotBlank())
                val savedDeck = prefs.getString("saved_deck", null)
                val splashStyle = IntroSplashGenerator.normalizeStyle(
                    prefs.getString("splash_style", IntroSplashGenerator.DEFAULT_STYLE)
                )
                val ahaSfx = IntroSplashGenerator.normalizeAhaSfxStyle(
                    prefs.getString("aha_sfx", "chime")
                )
                val bgmFitMode = BgmSmartSlicer.normalizeFitMode(
                    prefs.getString("bgm_fit_mode", "smart")
                )
                val defaultMode = if (apiKey.isNotBlank()) "api" else "json"
                val inputMode = prefs.getString("input_mode", defaultMode) ?: defaultMode
                val savedEngine = prefs.getString("tts_engine", "edge") ?: "edge"
                val savedVoice = prefs.getString("saved_voice", voiceData.getString("recommended"))
                    ?: voiceData.getString("recommended")
                val payload = JSONObject().apply {
                    put("voices", voiceData.getJSONArray("voices"))
                    put("recommended_voice", voiceData.getString("recommended"))
                    put("recommended_engine", voiceData.optString("recommended_engine", "edge"))
                    put("saved_engine", savedEngine)
                    put("saved_voice", savedVoice)
                    put("sample_deck", PresentationPlan.SAMPLE_DECK.toJson())
                    put("api_key", apiKey)
                    put("model", prefs.getString("gemini_model", "gemini-1.5-pro"))
                    put("has_saved_deck", !savedDeck.isNullOrBlank())
                    put("splash_styles", IntroSplashGenerator.catalogJson())
                    put("splash_style", splashStyle)
                    put("aha_sfx", ahaSfx)
                    put("bgm_fit_mode", bgmFitMode)
                    put("input_mode", if (inputMode == "json") "json" else "api")
                }
                emitJsEvent("init", payload)
            }
        }

        @JavascriptInterface
        fun saveVoiceSelection(engine: String, voiceId: String) {
            val cleanEng = when (engine.trim().lowercase()) {
                "gemini" -> "gemini"
                "google" -> "google"
                else -> "edge"
            }
            prefs.edit()
                .putString("tts_engine", cleanEng)
                .putString("saved_voice", voiceId)
                .apply()
        }

        @JavascriptInterface
        fun saveApiKey(apiKey: String) {
            prefs.edit().putString("gemini_api_key", apiKey.trim()).commit()
        }

        @JavascriptInterface
        fun saveSettings(apiKey: String, model: String, splashStyle: String, inputMode: String) {
            val trimmedKey = apiKey.trim()
            val cleanSplash = IntroSplashGenerator.normalizeStyle(splashStyle)
            val cleanMode = if (inputMode.trim().lowercase() == "json") "json" else "api"
            prefs.edit()
                .putString("gemini_api_key", trimmedKey)
                .putString("gemini_model", model.trim().ifBlank { "gemini-1.5-pro" })
                .putString("splash_style", cleanSplash)
                .putString("input_mode", cleanMode)
                .commit()
            scope.launch {
                val voiceData = ttsEngine.listVoicesJson(trimmedKey.isNotBlank())
                emitJsEvent("voices_updated", voiceData)
            }
        }

        @JavascriptInterface
        fun saveBgmFitMode(mode: String) {
            prefs.edit().putString("bgm_fit_mode", BgmSmartSlicer.normalizeFitMode(mode)).apply()
        }

        @JavascriptInterface
        fun previewBgmPlan(targetDurationSec: Double, mode: String): String {
            val analysis = selectedBgmAnalysis ?: return JSONObject().put("ok", false).toString()
            val cleanMode = BgmSmartSlicer.normalizeFitMode(mode)
            val slices = BgmSmartSlicer.planSlices(analysis, maxOf(0.5, targetDurationSec), cleanMode)
            val summary = BgmSmartSlicer.describePlan(analysis, slices, maxOf(0.5, targetDurationSec), cleanMode)
            return JSONObject().apply {
                put("ok", true)
                put("summary", summary)
                put("bpm", analysis.bpm.toInt())
                put("duration_sec", (analysis.durationSec * 10.0).toInt() / 10.0)
                put("slice_count", slices.size)
            }.toString()
        }

        @JavascriptInterface
        fun pickBackgroundMusic() {
            runOnUiThread {
                bgmPickerLauncher.launch(arrayOf("audio/mpeg", "audio/*"))
            }
        }

        @JavascriptInterface
        fun clearBackgroundMusic() {
            selectedBgmFile?.delete()
            selectedBgmFile = null
            selectedBgmName = null
            selectedBgmAnalysis = null
        }

        @JavascriptInterface
        fun auditionVoice(voiceId: String, apiKeyOverride: String = "") {
            val trimmedOverride = apiKeyOverride.trim()
            if (trimmedOverride.isNotBlank()) {
                prefs.edit().putString("gemini_api_key", trimmedOverride).commit()
            }
            val apiKey = trimmedOverride.ifBlank { prefs.getString("gemini_api_key", "") ?: "" }
            scope.launch {
                val sampleText = "Welcome to Conveyor Belt. Ideas in motion, narrated cleanly and naturally."
                val outWav = File(rendersDir, "voice_audition.wav")
                try {
                    when {
                        voiceId.startsWith("edge:") -> {
                            EdgeTtsClient.synthesizeSpeech(voiceId, sampleText, outWav)
                        }
                        voiceId.startsWith("gemini:") -> {
                            GeminiClient.synthesizeSpeech(apiKey, voiceId, sampleText, outWav)
                        }
                        else -> {
                            ttsEngine.synthesizeSlide(sampleText, voiceId, outWav)
                        }
                    }
                    emitJsEvent("audition_result", JSONObject().apply {
                        put("ok", true)
                        put("audio_url", "https://appassets.androidplatform.net/renders/voice_audition.wav")
                    })
                } catch (t: Throwable) {
                    emitJsEvent("audition_result", JSONObject().apply {
                        put("ok", false)
                        put("error", t.message ?: "Voice audition failed.")
                    })
                }
            }
        }

        @JavascriptInterface
        fun saveDeck(planJson: String, voice: String, slideTheme: String) {
            val wrapper = JSONObject().apply {
                put("plan", JSONObject(planJson))
                put("voice", voice)
                put("slide_theme", slideTheme)
            }
            prefs.edit().putString("saved_deck", wrapper.toString()).apply()
        }

        @JavascriptInterface
        fun getSavedDeck(): String = prefs.getString("saved_deck", "") ?: ""

        @JavascriptInterface
        fun copyStandalonePrompt(theme: String, storyAngle: String, durationMinutes: Double): String {
            val prompt = GeminiClient.buildStandalonePrompt(theme, storyAngle, durationMinutes)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Conveyor Belt Epiphany Prompt", prompt))
            return prompt
        }

        @JavascriptInterface
        fun parseImportedJson(rawJson: String): String {
            return try {
                val plan = PresentationPlan.parseJson(rawJson)
                JSONObject().apply {
                    put("ok", true)
                    put("plan", plan.toJson())
                }.toString()
            } catch (e: Exception) {
                JSONObject().apply {
                    put("ok", false)
                    put("error", e.message ?: "Invalid JSON format.")
                }.toString()
            }
        }

        @JavascriptInterface
        fun renderSlidePreviewHtml(
            slideJson: String,
            deckTitle: String,
            totalSlides: Int,
            slideTheme: String
        ): String {
            return runCatching {
                val slide = EpiphanySlide.fromJson(JSONObject(slideJson), 1)
                SlideHtmlBuilder.renderHtml(slide, deckTitle, totalSlides, slideTheme)
            }.getOrDefault("<html><body style='background:#0d1015;color:#fff;padding:40px'>Preview error</body></html>")
        }

        @JavascriptInterface
        fun generateWithGemini(theme: String, storyAngle: String, durationMinutes: Double) {
            val apiKey = prefs.getString("gemini_api_key", "") ?: ""
            val model = prefs.getString("gemini_model", "gemini-3.5-flash") ?: "gemini-3.5-flash"
            scope.launch {
                try {
                    val plan = GeminiClient.generatePlan(apiKey, model, theme, storyAngle, durationMinutes)
                    emitJsEvent("generate_result", JSONObject().apply {
                        put("ok", true)
                        put("plan", plan.toJson())
                    })
                } catch (e: Exception) {
                    emitJsEvent("generate_result", JSONObject().apply {
                        put("ok", false)
                        put("error", e.message ?: "Gemini generation failed.")
                    })
                }
            }
        }

        @JavascriptInterface
        fun regenerateSlide(slideIndex: Int, deckTitle: String, slideJson: String, instructions: String) {
            val apiKey = prefs.getString("gemini_api_key", "") ?: ""
            val model = prefs.getString("gemini_model", "gemini-3.5-flash") ?: "gemini-3.5-flash"
            scope.launch {
                try {
                    val current = EpiphanySlide.fromJson(JSONObject(slideJson), slideIndex + 1)
                    val updated = GeminiClient.regenerateSlide(apiKey, model, deckTitle, current, instructions)
                    emitJsEvent("regen_result", JSONObject().apply {
                        put("ok", true)
                        put("index", slideIndex)
                        put("slide", updated.toJson())
                    })
                } catch (e: Exception) {
                    emitJsEvent("regen_result", JSONObject().apply {
                        put("ok", false)
                        put("index", slideIndex)
                        put("error", e.message ?: "Regeneration failed.")
                    })
                }
            }
        }

        @JavascriptInterface
        fun previewIntroBumper(splashStyle: String) {
            val style = IntroSplashGenerator.normalizeStyle(splashStyle)
            prefs.edit().putString("splash_style", style).apply()
            scope.launch {
                if (style == IntroSplashGenerator.STYLE_NONE) {
                    emitJsEvent("intro_preview_ready", JSONObject().apply {
                        put("ok", false)
                        put("error", "Splash is set to None — choose Edison, Arctic Fox, Minimalist, or Falling Bulb to preview.")
                    })
                    return@launch
                }
                val workDir = File(cacheDir, "work_intro_$style").apply { mkdirs() }
                val outMp4 = File(rendersDir, "conveyor_belt_intro_${style}_v3.mp4")
                try {
                    val dur = if (outMp4.exists() && outMp4.length() > 15_000L) {
                        IntroSplashGenerator.durationForStyle(style)
                    } else {
                        MediaCodecVideoAssembler.assembleIntroOnlyMp4(workDir, outMp4, style)
                    }
                    latestMp4File = outMp4
                    workDir.deleteRecursively()
                    emitJsEvent("intro_preview_ready", JSONObject().apply {
                        put("ok", true)
                        put("style", style)
                        put("video_url", "https://appassets.androidplatform.net/renders/${outMp4.name}")
                        put("duration_sec", dur)
                    })
                } catch (t: Throwable) {
                    workDir.deleteRecursively()
                    emitJsEvent("intro_preview_ready", JSONObject().apply {
                        put("ok", false)
                        put("error", "${t.javaClass.simpleName}: ${t.message ?: "Intro preview failed."}")
                    })
                }
            }
        }

        @JavascriptInterface
        fun startOnDeviceRender(
            planJson: String,
            voiceId: String,
            slideTheme: String,
            burnCaptions: Boolean,
            crossfadeSec: Double,
            splashStyle: String,
            bgmVolume: Double,
            ahaSfxStyle: String = "chime",
            bgmFitMode: String = "smart",
            apiKeyOverride: String = ""
        ) {
            val trimmedOverride = apiKeyOverride.trim()
            if (trimmedOverride.isNotBlank()) {
                prefs.edit().putString("gemini_api_key", trimmedOverride).commit()
            }
            val apiKey = trimmedOverride.ifBlank { prefs.getString("gemini_api_key", "") ?: "" }
            val cleanSplash = IntroSplashGenerator.normalizeStyle(splashStyle)
            val cleanAha = IntroSplashGenerator.normalizeAhaSfxStyle(ahaSfxStyle)
            val cleanBgmFit = BgmSmartSlicer.normalizeFitMode(bgmFitMode)
            val cleanEng = when {
                voiceId.startsWith("gemini:") -> "gemini"
                voiceId.startsWith("edge:") -> "edge"
                else -> "google"
            }
            prefs.edit()
                .putString("splash_style", cleanSplash)
                .putString("aha_sfx", cleanAha)
                .putString("bgm_fit_mode", cleanBgmFit)
                .putString("tts_engine", cleanEng)
                .putString("saved_voice", voiceId)
                .apply()

            scope.launch {
                val jobId = UUID.randomUUID().toString().take(8)
                val workDir = File(cacheDir, "work_$jobId").apply { mkdirs() }
                val outMp4 = File(rendersDir, "conveyor_belt_$jobId.mp4")

                fun progress(pct: Int, stage: String, msg: String) {
                    emitJsEvent("render_progress", JSONObject().apply {
                        put("percent", pct)
                        put("stage", stage)
                        put("message", msg)
                    })
                }

                try {
                    val plan = PresentationPlan.parseJson(planJson)
                    val slides = plan.slides
                    val total = slides.size

                    // 1. Synthesize narration for all slides with strict voice consistency:
                    //    - Gemini Studio TTS uses 1 single request/slide (fits under Tier 1 10 RPM cap)
                    //    - If Gemini hits quota/rate limits, falls back cleanly to free Edge Neural HD first,
                    //      then Android Google Neural if offline.
                    var activeVoiceId = voiceId
                    val triedFallbacks = mutableSetOf<String>()
                    val slideAudioClips = mutableListOf<SynthesizedAudio>()

                    while (true) {
                        slideAudioClips.clear()
                        val useEdgeTts = activeVoiceId.startsWith("edge:")
                        val useGeminiTts = activeVoiceId.startsWith("gemini:")
                        val ttsStageLabel = when {
                            useEdgeTts -> "Edge Neural TTS (Free HD)"
                            useGeminiTts -> "Gemini Studio TTS (1-Call/Slide)"
                            else -> "Google / Android Neural TTS"
                        }
                        progress(5, ttsStageLabel, "Synthesizing narration for $total slides...")

                        var failedSlideNum = -1
                        var failureReason = ""

                        for ((idx, slide) in slides.withIndex()) {
                            val wavFile = File(workDir, "slide_${idx + 1}.wav")
                            val curPct = 5 + (idx * 34 / total)
                            val attempt = runCatching {
                                if (useGeminiTts) {
                                    require(apiKey.isNotBlank()) { "Gemini API Key is not set." }
                                    AndroidTtsEngine.synthesizeSinglePassWithPauseDetection(
                                        slide.narrationScript,
                                        wavFile
                                    ) { combinedText, targetWav ->
                                        GeminiClient.synthesizeSpeech(apiKey, activeVoiceId, combinedText, targetWav) { waitMsg ->
                                            progress(curPct, ttsStageLabel, "Slide ${idx + 1}/$total: $waitMsg")
                                        }
                                    }
                                } else {
                                    AndroidTtsEngine.synthesizeWithBreakBeats(slide.narrationScript, wavFile) { segText, segWav ->
                                        when {
                                            useEdgeTts -> {
                                                EdgeTtsClient.synthesizeSpeech(activeVoiceId, segText, segWav)
                                            }
                                            else -> {
                                                ttsEngine.synthesizeSlide(segText, activeVoiceId, segWav)
                                            }
                                        }
                                    }
                                }
                            }
                            if (attempt.isFailure) {
                                failedSlideNum = idx + 1
                                failureReason = attempt.exceptionOrNull()?.message ?: "TTS synthesis error"
                                break
                            }
                            val clip = attempt.getOrThrow()
                            slideAudioClips.add(clip)
                            val pct = 5 + ((idx + 1) * 34 / total)
                            progress(pct, ttsStageLabel, "Voice ready for Slide ${idx + 1}/$total (${"%.1f".format(clip.durationSec)}s)")
                        }

                        if (failedSlideNum == -1) {
                            break // All slides succeeded with the exact same voice!
                        }

                        val nextFallback = when {
                            activeVoiceId.startsWith("gemini:") && !triedFallbacks.contains("edge") -> {
                                triedFallbacks.add("edge")
                                "edge:en-US-ChristopherNeural"
                            }
                            activeVoiceId != "default" && !triedFallbacks.contains("default") -> {
                                triedFallbacks.add("default")
                                "default"
                            }
                            else -> null
                        }
                        if (nextFallback != null) {
                            val targetLabel = if (nextFallback.startsWith("edge:")) {
                                "Edge Neural HD (Free Unlimited)"
                            } else {
                                "Google / Android Neural"
                            }
                            val notice = "Voice failed on Slide $failedSlideNum ($failureReason). Switching to $targetLabel fallback and restarting from Slide 1 so all slides match."
                            progress(5, "Voice Fallback (Restarting)", notice)
                            emitJsEvent("voice_fallback", JSONObject().apply {
                                put("message", notice)
                            })
                            activeVoiceId = nextFallback
                        } else {
                            throw RuntimeException("Narration failed on Slide $failedSlideNum: $failureReason")
                        }
                    }

                    // 2. Hardware MediaCodec H.264 + AAC MP4 assembly using deterministic NativeSlideRenderer
                    val totalDur = MediaCodecVideoAssembler.assembleMp4(
                        slides = slides,
                        deckTitle = plan.deckTitle,
                        slideTheme = slideTheme,
                        audioClips = slideAudioClips,
                        workDir = workDir,
                        outputMp4 = outMp4,
                        burnCaptions = burnCaptions,
                        crossfadeSec = crossfadeSec,
                        splashStyle = cleanSplash,
                        bgmFile = selectedBgmFile,
                        bgmVolume = bgmVolume.toFloat().coerceIn(0f, 1f),
                        ahaSfxStyle = cleanAha,
                        bgmFitMode = cleanBgmFit
                    ) { pct, msg ->
                        progress(pct, "MediaCodec Mastering", msg)
                    }

                    val targetDisplayName = buildVideoFileName(plan.deckTitle)
                    val saveResult = saveMp4ToGallery(outMp4, targetDisplayName)
                    workDir.deleteRecursively()

                    emitJsEvent("render_complete", JSONObject().apply {
                        put("ok", true)
                        put("video_url", "https://appassets.androidplatform.net/renders/${outMp4.name}")
                        put("duration_sec", totalDur)
                        put("slide_count", total)
                        put("saved_path", saveResult.savedPath)
                        put("filename", saveResult.finalDisplayName)
                        put("saved_to_gallery", saveResult.savedToGallery)
                        saveResult.error?.let { put("gallery_error", it) }
                    })
                } catch (t: Throwable) {
                    workDir.deleteRecursively()
                    emitJsEvent("render_complete", JSONObject().apply {
                        put("ok", false)
                        put("error", "${t.javaClass.simpleName}: ${t.message ?: "On-device render failed."}")
                    })
                }
            }
        }

        @JavascriptInterface
        fun saveLatestVideoAs() {
            val file = latestMp4File ?: return
            if (!file.exists()) return
            val suggested = latestMp4DisplayName.ifBlank { file.name }
            runOnUiThread {
                saveVideoLauncher.launch(suggested)
            }
        }

        @JavascriptInterface
        fun shareLatestVideo() {
            val file = latestMp4File ?: return
            if (!file.exists()) return
            runOnUiThread {
                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "${applicationContext.packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, latestMp4DisplayName.removeSuffix(".mp4"))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Share Presentation Video"))
            }
        }
    }
}
