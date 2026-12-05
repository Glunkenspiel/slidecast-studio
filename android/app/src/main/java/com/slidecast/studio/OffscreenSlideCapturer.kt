package com.slidecast.studio

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object OffscreenSlideCapturer {

    const val WIDTH = 1920
    const val HEIGHT = 1080

    private val NORMALIZE_VIEWPORT_JS = """
        (function() {
          var vw = (window.visualViewport && window.visualViewport.width) || window.innerWidth || 1920;
          var vh = (window.visualViewport && window.visualViewport.height) || window.innerHeight || 1080;
          var root = document.querySelector('.canvas') || document.querySelector('.stage');
          if (root && vw > 100 && Math.abs(vw - 1920) > 2) {
            var s = Math.min(vw / 1920, vh / 1080);
            document.documentElement.style.width = vw + 'px';
            document.documentElement.style.height = vh + 'px';
            document.body.style.width = vw + 'px';
            document.body.style.height = vh + 'px';
            root.style.transformOrigin = '0 0';
            root.style.transform = 'scale(' + s + ')';
            void root.offsetHeight;
          }
          return vw + 'x' + vh;
        })();
    """.trimIndent()

    suspend fun captureSlideBitmaps(
        context: Context,
        slides: List<EpiphanySlide>,
        deckTitle: String,
        slideTheme: String,
        onSlideCaptured: (Int, Int) -> Unit
    ): List<Bitmap> {
        val total = slides.size
        val htmlDocs = slides.mapIndexed { idx, slide ->
            SlideHtmlBuilder.renderHtml(
                slide = slide.copy(slideNumber = idx + 1),
                deckTitle = deckTitle,
                totalSlides = total,
                slideTheme = slideTheme
            )
        }
        return captureHtmlBitmaps(context, htmlDocs) { done, count ->
            onSlideCaptured(done, count)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun captureHtmlBitmaps(
        context: Context,
        htmlDocs: List<String>,
        onItemCaptured: ((Int, Int) -> Unit)? = null
    ): List<Bitmap> = withContext(Dispatchers.Main) {
        val webView = WebView(context).apply {
            // 100% physical scale ignores Android display density (fixes 2.75x zoom crop on high-DPI phones)
            setInitialScale(100)
            settings.apply {
                javaScriptEnabled = true
                useWideViewPort = false
                loadWithOverviewMode = false
                textZoom = 100
                domStorageEnabled = false
                allowFileAccess = false
            }
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, WIDTH, HEIGHT)
        }

        val bitmaps = mutableListOf<Bitmap>()
        try {
            val total = htmlDocs.size
            for ((idx, html) in htmlDocs.withIndex()) {
                val loaded = CompletableDeferred<Unit>()
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!loaded.isCompleted) loaded.complete(Unit)
                    }
                }
                webView.setInitialScale(100)
                webView.loadDataWithBaseURL("https://slidecast.local/", html, "text/html", "UTF-8", null)
                withTimeoutOrNull(4_000) { loaded.await() }

                // Fallback scale adjustment if any OEM WebView still applies devicePixelRatio
                withTimeoutOrNull(1_500) {
                    evalJs(webView, NORMALIZE_VIEWPORT_JS)
                }
                webView.measure(
                    View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
                )
                webView.layout(0, 0, WIDTH, HEIGHT)
                delay(180)

                val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                webView.draw(Canvas(bmp))
                bitmaps.add(bmp)
                onItemCaptured?.invoke(idx + 1, total)
            }
        } finally {
            webView.destroy()
        }
        bitmaps
    }

    private suspend fun evalJs(webView: WebView, script: String): String =
        suspendCancellableCoroutine { cont ->
            webView.evaluateJavascript(script) { result ->
                if (cont.isActive) cont.resume(result ?: "")
            }
        }
}
