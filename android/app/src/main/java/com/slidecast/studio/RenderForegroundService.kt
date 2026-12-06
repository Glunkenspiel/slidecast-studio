package com.slidecast.studio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class RenderJobRequest(
    val planJson: String,
    val voiceId: String,
    val slideTheme: String,
    val burnCaptions: Boolean,
    val crossfadeSec: Double,
    val splashStyle: String,
    val bgmFilePath: String?,
    val bgmVolume: Double,
    val ahaSfxStyle: String,
    val bgmFitMode: String,
    val apiKey: String
)

data class GallerySaveResult(
    val savedPath: String,
    val savedToGallery: Boolean,
    val finalDisplayName: String,
    val error: String? = null
)

/**
 * Process-scoped coordinator holding active render state, SharedPreferences/file paths,
 * and UI listener registration so background/screen-off renders survive Activity pauses
 * or recreations cleanly.
 */
object RenderJobCoordinator {

    private val lock = Any()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile var activeJob: Job? = null
    @Volatile var isRendering: Boolean = false
    @Volatile var latestProgressEvent: JSONObject? = null
    @Volatile var latestSlide1Event: JSONObject? = null
    @Volatile var latestCompleteEvent: JSONObject? = null
    @Volatile var latestMp4File: File? = null
    @Volatile var latestMp4DisplayName: String = "Conveyor Belt.mp4"
    @Volatile var latestVoiceBadge: String = ""

    private val recentLogs = ArrayList<String>(40)
    @Volatile private var listener: ((eventType: String, payload: JSONObject) -> Unit)? = null
    @Volatile private var serviceTtsEngine: AndroidTtsEngine? = null
    @Volatile private var activeTtsProvider: (() -> AndroidTtsEngine?)? = null
    @Volatile var pendingRequest: RenderJobRequest? = null

    fun setTtsEngineProvider(provider: () -> AndroidTtsEngine?) {
        activeTtsProvider = provider
    }

    fun attachUiListener(cb: (eventType: String, payload: JSONObject) -> Unit) {
        synchronized(lock) {
            listener = cb
        }
    }

    fun detachUiListener(cb: (eventType: String, payload: JSONObject) -> Unit) {
        synchronized(lock) {
            if (listener === cb) listener = null
        }
    }

    fun buildSyncPayload(): JSONObject? {
        synchronized(lock) {
            if (!isRendering && latestCompleteEvent == null && latestProgressEvent == null) {
                return null
            }
            return JSONObject().apply {
                put("is_rendering", isRendering)
                put("voice_badge", latestVoiceBadge)
                latestProgressEvent?.let { put("progress", it) }
                latestSlide1Event?.let { put("slide1", it) }
                latestCompleteEvent?.let { put("complete", it) }
                put("logs", JSONArray(recentLogs.takeLast(24)))
            }
        }
    }

    private fun emit(eventType: String, payload: JSONObject) {
        val cb = synchronized(lock) {
            when (eventType) {
                "render_progress" -> {
                    latestProgressEvent = payload
                    val msg = payload.optString("message", "")
                    if (msg.isNotBlank() && recentLogs.lastOrNull() != msg) {
                        recentLogs.add(msg)
                        if (recentLogs.size > 40) recentLogs.removeAt(0)
                    }
                }
                "slide1_voice_ready" -> latestSlide1Event = payload
                "render_complete" -> {
                    latestCompleteEvent = payload
                    isRendering = false
                }
            }
            listener
        }
        cb?.invoke(eventType, payload)
    }

    fun enqueueAndStartService(context: Context, request: RenderJobRequest) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            pendingRequest = request
            isRendering = true
            latestProgressEvent = JSONObject().apply {
                put("percent", 2)
                put("stage", "Starting Foreground Render")
                put("message", "Keeping app alive in background while rendering...")
            }
            latestSlide1Event = null
            latestCompleteEvent = null
            recentLogs.clear()
        }
        val intent = Intent(appCtx, RenderForegroundService::class.java).apply {
            action = RenderForegroundService.ACTION_START_RENDER
        }
        ContextCompat.startForegroundService(appCtx, intent)
    }

    internal fun launchWorker(
        service: RenderForegroundService,
        request: RenderJobRequest
    ): Job {
        val appCtx = service.applicationContext
        val rendersDir = File(appCtx.cacheDir, "renders").apply { mkdirs() }
        val exportsDir = File(appCtx.filesDir, "exports").apply { mkdirs() }
        val ttsCacheDir = File(appCtx.cacheDir, "tts_cache").apply { mkdirs() }

        fun ttsCacheKey(voiceId: String, script: String): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val bytes = md.digest("v2|$voiceId|${script.trim()}".toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }.take(32)
        }

        fun tryLoadCachedAudio(key: String, targetWav: File): SynthesizedAudio? = runCatching {
            val wavSrc = File(ttsCacheDir, "$key.wav")
            val metaSrc = File(ttsCacheDir, "$key.meta")
            if (!wavSrc.exists() || !metaSrc.exists() || wavSrc.length() < 1200L) return null
            val meta = JSONObject(metaSrc.readText(Charsets.UTF_8))
            val wavBytes = wavSrc.readBytes()
            targetWav.parentFile?.mkdirs()
            targetWav.writeBytes(wavBytes)
            val parsed = AndroidTtsEngine.parseWavBytes(wavBytes)
            val cuesArr = meta.optJSONArray("cues") ?: JSONArray()
            val cues = (0 until cuesArr.length()).mapNotNull { i ->
                val o = cuesArr.optJSONObject(i) ?: return@mapNotNull null
                CaptionCue(o.optDouble("s"), o.optDouble("e"), o.optString("t"))
            }
            val brkArr = meta.optJSONArray("breaks") ?: JSONArray()
            val breaks = (0 until brkArr.length()).mapNotNull { i ->
                val a = brkArr.optJSONArray(i) ?: return@mapNotNull null
                a.optDouble(0) to a.optDouble(1)
            }
            wavSrc.setLastModified(System.currentTimeMillis())
            SynthesizedAudio(
                wavFile = targetWav,
                sampleRate = parsed.sampleRate,
                channels = parsed.channels,
                pcmBytes = parsed.pcmBytes,
                durationSec = parsed.durationSec,
                cues = cues,
                breakOffsetsSec = breaks
            )
        }.getOrNull()

        fun saveCachedAudio(key: String, clip: SynthesizedAudio) {
            runCatching {
                val wavDest = File(ttsCacheDir, "$key.wav")
                val metaDest = File(ttsCacheDir, "$key.meta")
                clip.wavFile.copyTo(wavDest, overwrite = true)
                val meta = JSONObject().apply {
                    put("cues", JSONArray().apply {
                        for (c in clip.cues) {
                            put(JSONObject().put("s", c.startSec).put("e", c.endSec).put("t", c.text))
                        }
                    })
                    put("breaks", JSONArray().apply {
                        for ((b0, b1) in clip.breakOffsetsSec) {
                            put(JSONArray().put(b0).put(b1))
                        }
                    })
                }
                metaDest.writeText(meta.toString(), Charsets.UTF_8)
                val oldWavs = ttsCacheDir.listFiles { f -> f.extension == "wav" }
                    ?.sortedByDescending { it.lastModified() } ?: emptyList()
                oldWavs.drop(60).forEach { f ->
                    File(ttsCacheDir, "${f.nameWithoutExtension}.meta").delete()
                    f.delete()
                }
            }
        }

        return serviceScope.launch {
            val jobId = UUID.randomUUID().toString().take(8)
            val workDir = File(appCtx.cacheDir, "work_$jobId").apply { mkdirs() }
            val outMp4 = File(rendersDir, "conveyor_belt_$jobId.mp4")

            fun progress(pct: Int, stage: String, msg: String) {
                val safePct = pct.coerceIn(0, 100)
                service.updateProgressNotification(safePct, stage, msg)
                emit("render_progress", JSONObject().apply {
                    put("percent", safePct)
                    put("stage", stage)
                    put("message", msg)
                })
            }

            try {
                val plan = PresentationPlan.parseJson(request.planJson)
                val slides = plan.slides
                val total = slides.size

                val useEdgeTts = request.voiceId.startsWith("edge:")
                val useGeminiTts = request.voiceId.startsWith("gemini:")
                val shortVoice = request.voiceId.removePrefix("gemini:").removePrefix("edge:")
                val ttsStageLabel = when {
                    useEdgeTts -> "Edge Neural · $shortVoice"
                    useGeminiTts -> "Gemini Studio AI · $shortVoice"
                    else -> "Google / Android Neural · $shortVoice"
                }
                latestVoiceBadge = ttsStageLabel
                val slideAudioClips = mutableListOf<SynthesizedAudio>()

                progress(5, ttsStageLabel, "Locking voice: $ttsStageLabel · Synthesizing Slide 1/$total...")

                for ((idx, slide) in slides.withIndex()) {
                    val wavFile = File(workDir, "slide_${idx + 1}.wav")
                    val curPct = 5 + (idx * 34 / total)
                    val cacheKey = ttsCacheKey(request.voiceId, slide.narrationScript)
                    val cachedClip = tryLoadCachedAudio(cacheKey, wavFile)
                    val clip = if (cachedClip != null) {
                        cachedClip
                    } else {
                        val attempt = runCatching {
                            if (useGeminiTts) {
                                require(request.apiKey.isNotBlank()) { "Gemini API Key is not set in Settings." }
                                AndroidTtsEngine.synthesizeSinglePassWithPauseDetection(
                                    slide.narrationScript,
                                    wavFile
                                ) { combinedText, targetWav ->
                                    GeminiClient.synthesizeSpeech(request.apiKey, request.voiceId, combinedText, targetWav) { waitMsg ->
                                        progress(curPct, ttsStageLabel, "Slide ${idx + 1}/$total: $waitMsg")
                                    }
                                }
                            } else {
                                AndroidTtsEngine.synthesizeWithBreakBeats(slide.narrationScript, wavFile) { segText, segWav ->
                                    if (useEdgeTts) {
                                        EdgeTtsClient.synthesizeSpeech(request.voiceId, segText, segWav)
                                    } else {
                                        val engine = activeTtsProvider?.invoke()
                                            ?: serviceTtsEngine
                                            ?: AndroidTtsEngine(appCtx).also { serviceTtsEngine = it }
                                        engine.synthesizeSlide(segText, request.voiceId, segWav)
                                    }
                                }
                            }
                        }
                        if (attempt.isFailure) {
                            val errReason = attempt.exceptionOrNull()?.message ?: "TTS synthesis error"
                            throw RuntimeException("[$ttsStageLabel] failed on Slide ${idx + 1}/$total: $errReason")
                        }
                        attempt.getOrThrow().also { synthesized ->
                            saveCachedAudio(cacheKey, synthesized)
                        }
                    }
                    slideAudioClips.add(clip)
                    if (idx == 0) {
                        val previewFile = File(rendersDir, "slide1_preview.wav")
                        runCatching { clip.wavFile.copyTo(previewFile, overwrite = true) }
                        emit("slide1_voice_ready", JSONObject().apply {
                            put("audio_url", "https://appassets.androidplatform.net/renders/slide1_preview.wav")
                            put("voice_label", ttsStageLabel)
                            put("duration_sec", clip.durationSec)
                        })
                    }
                    val pct = 5 + ((idx + 1) * 34 / total)
                    val cacheTag = if (cachedClip != null) " [cached]" else ""
                    progress(pct, ttsStageLabel, "Voice ready ($ttsStageLabel)$cacheTag Slide ${idx + 1}/$total (${"%.1f".format(clip.durationSec)}s)")
                }

                val bgmFile = request.bgmFilePath?.let { File(it) }?.takeIf { it.exists() }
                val totalDur = MediaCodecVideoAssembler.assembleMp4(
                    slides = slides,
                    deckTitle = plan.deckTitle,
                    slideTheme = request.slideTheme,
                    audioClips = slideAudioClips,
                    workDir = workDir,
                    outputMp4 = outMp4,
                    burnCaptions = request.burnCaptions,
                    crossfadeSec = request.crossfadeSec,
                    splashStyle = request.splashStyle,
                    bgmFile = bgmFile,
                    bgmVolume = request.bgmVolume.toFloat().coerceIn(0f, 1f),
                    ahaSfxStyle = request.ahaSfxStyle,
                    bgmFitMode = request.bgmFitMode
                ) { pct, msg ->
                    progress(pct, "MediaCodec Mastering", msg)
                }

                val targetDisplayName = MainActivity.buildVideoFileName(plan.deckTitle)
                val saveResult = saveMp4ToGallery(appCtx, exportsDir, outMp4, targetDisplayName)
                workDir.deleteRecursively()

                emit("render_complete", JSONObject().apply {
                    put("ok", true)
                    put("video_url", "https://appassets.androidplatform.net/renders/${outMp4.name}")
                    put("duration_sec", totalDur)
                    put("slide_count", total)
                    put("saved_path", saveResult.savedPath)
                    put("filename", saveResult.finalDisplayName)
                    put("saved_to_gallery", saveResult.savedToGallery)
                    saveResult.error?.let { put("gallery_error", it) }
                })
                service.postCompletionNotification(true, saveResult.finalDisplayName)
            } catch (t: Throwable) {
                workDir.deleteRecursively()
                val errMsg = "${t.javaClass.simpleName}: ${t.message ?: "On-device render failed."}"
                emit("render_complete", JSONObject().apply {
                    put("ok", false)
                    put("error", errMsg)
                })
                service.postCompletionNotification(false, errMsg)
            } finally {
                activeJob = null
                service.finishForegroundWork()
            }
        }.also { activeJob = it }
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

    private suspend fun saveMp4ToGallery(
        appCtx: Context,
        exportsDir: File,
        mp4File: File,
        baseDisplayName: String
    ): GallerySaveResult = withContext(Dispatchers.IO) {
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
                    val uri = appCtx.contentResolver.insert(collection, values)
                        ?: appCtx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("MediaStore.insert returned null for $candidateName")
                    insertedUri = uri

                    val bytesCopied = appCtx.contentResolver.openOutputStream(uri)?.use { out ->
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
                    appCtx.contentResolver.update(uri, clearPending, null, null)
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
                        runCatching { appCtx.contentResolver.delete(staleUri, null, null) }
                    }
                }
            }

            val extMovies = appCtx.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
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
            val extMovies = appCtx.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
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
                        appCtx,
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
}

/**
 * Foreground Service keeping CPU + Wi-Fi awake across screen-off & app-switching
 * during TTS synthesis and 1080p MediaCodec video mastering.
 */
class RenderForegroundService : Service() {

    companion object {
        const val ACTION_START_RENDER = "com.slidecast.studio.ACTION_START_RENDER"
        private const val CHANNEL_ID = "conveyor_belt_render_channel"
        private const val PROGRESS_NOTIF_ID = 4201
        private const val DONE_NOTIF_ID = 4202
    }

    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastNotifUpdateMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initialNotif = buildProgressNotification(
            pct = 2,
            stage = "Preparing Render",
            message = "Keeping Conveyor Belt alive while rendering MP4..."
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                PROGRESS_NOTIF_ID,
                initialNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(PROGRESS_NOTIF_ID, initialNotif)
        }

        acquireLocks()

        val req = RenderJobCoordinator.pendingRequest
        if (req != null) {
            RenderJobCoordinator.pendingRequest = null
            RenderJobCoordinator.launchWorker(this, req)
        } else if (RenderJobCoordinator.activeJob == null) {
            finishForegroundWork()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseLocks()
        super.onDestroy()
    }

    fun updateProgressNotification(pct: Int, stage: String, message: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotifUpdateMs < 450L && pct < 99) return
        lastNotifUpdateMs = now
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(PROGRESS_NOTIF_ID, buildProgressNotification(pct, stage, message))
    }

    fun postCompletionNotification(ok: Boolean, detail: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            1,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (ok) "1080p MP4 Ready" else "Render Stopped"
        val body = if (ok) "Saved: $detail · Tap to play or share" else detail
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(DONE_NOTIF_ID, notif) }
    }

    fun finishForegroundWork() {
        releaseLocks()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun acquireLocks() {
        if (cpuWakeLock?.isHeld != true) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ConveyorBelt::RenderCpuLock").apply {
                setReferenceCounted(false)
                acquire(15 * 60_000L) // 15-minute safety cap
            }
        }
        if (wifiLock?.isHeld != true) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "ConveyorBelt::RenderWifiLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        cpuWakeLock = null
        wifiLock = null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Video Rendering",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows background progress while rendering 1080p MP4 videos."
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildProgressNotification(pct: Int, stage: String, message: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Conveyor Belt · $stage ($pct%)")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct.coerceIn(0, 100), false)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
