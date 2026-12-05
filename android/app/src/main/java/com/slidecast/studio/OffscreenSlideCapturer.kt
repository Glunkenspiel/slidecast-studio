package com.slidecast.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object OffscreenSlideCapturer {

    const val WIDTH = 1920
    const val HEIGHT = 1080

    suspend fun captureSlideBitmaps(
        context: Context,
        slides: List<EpiphanySlide>,
        deckTitle: String,
        slideTheme: String,
        onSlideCaptured: (Int, Int) -> Unit
    ): List<Bitmap> = withContext(Dispatchers.Main) {
        val webView = WebView(context).apply {
            settings.javaScriptEnabled = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = false
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, WIDTH, HEIGHT)
        }

        val bitmaps = mutableListOf<Bitmap>()
        try {
            val total = slides.size
            for ((idx, slide) in slides.withIndex()) {
                val html = SlideHtmlBuilder.renderHtml(
                    slide = slide.copy(slideNumber = idx + 1),
                    deckTitle = deckTitle,
                    totalSlides = total,
                    slideTheme = slideTheme
                )
                val loaded = CompletableDeferred<Unit>()
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!loaded.isCompleted) loaded.complete(Unit)
                    }
                }
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                loaded.await()
                delay(180) // Allow layout & SVG paint settle

                val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                webView.draw(canvas)
                bitmaps.add(bmp)
                onSlideCaptured(idx + 1, total)
            }
        } finally {
            webView.destroy()
        }
        bitmaps
    }

    suspend fun captureHtmlBitmaps(
        context: Context,
        htmlDocs: List<String>
    ): List<Bitmap> = withContext(Dispatchers.Main) {
        val webView = WebView(context).apply {
            settings.javaScriptEnabled = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = false
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, WIDTH, HEIGHT)
        }
        val bitmaps = mutableListOf<Bitmap>()
        try {
            for (html in htmlDocs) {
                val loaded = CompletableDeferred<Unit>()
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!loaded.isCompleted) loaded.complete(Unit)
                    }
                }
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                loaded.await()
                delay(140)
                val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                webView.draw(Canvas(bmp))
                bitmaps.add(bmp)
            }
        } finally {
            webView.destroy()
        }
        bitmaps
    }
}
