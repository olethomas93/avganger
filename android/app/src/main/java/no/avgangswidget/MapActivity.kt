package no.avgangswidget

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

/** Fullskjermkart som viser hvor bussen er nå (GPS fra Entur, eller beregnet ut fra sanntidstider). */
class MapActivity : Activity() {
    private lateinit var web: WebView

    private lateinit var params: JSONObject

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        params = JSONObject()
        listOf(EXTRA_SJ, EXTRA_DSJ, EXTRA_QUAY, EXTRA_LINE, EXTRA_DEST, EXTRA_COLOR, EXTRA_TEXT).forEach { k ->
            params.put(k, intent.getStringExtra(k).orEmpty())
        }
        Log.d(TAG, "Åpner kart: $params")

        // Siden serveres fra en https-adresse (ikke file://), slik at kartfliser og API-kall får en gyldig opprinnelse.
        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web = WebView(this).apply {
            fitsSystemWindows = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(Bridge(), "Android")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? =
                    assets.shouldInterceptRequest(req.url)

                // Lenker (f.eks. attribusjon) åpnes i nettleseren, ikke i kartet.
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    if (req.url.host == ASSET_HOST) return false
                    startActivity(Intent(Intent.ACTION_VIEW, req.url))
                    return true
                }
            }
        }
        setContentView(web)
        web.loadUrl("https://$ASSET_HOST/assets/map.html")
    }

    override fun onPause() { super.onPause(); web.onPause(); web.pauseTimers() }
    override fun onResume() { super.onResume(); web.onResume(); web.resumeTimers() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }

    inner class Bridge {
        @JavascriptInterface
        fun close() = runOnUiThread { finish() }

        /** Avgangen som skal vises, som JSON. */
        @JavascriptInterface
        fun params(): String = params.toString()
    }

    companion object {
        private const val TAG = "Avganger"
        private const val ASSET_HOST = "appassets.androidplatform.net"
        const val EXTRA_SJ = "sj"
        const val EXTRA_DSJ = "dsj"
        const val EXTRA_QUAY = "quay"
        const val EXTRA_LINE = "line"
        const val EXTRA_DEST = "dest"
        const val EXTRA_COLOR = "color"
        const val EXTRA_TEXT = "text"

        /** Extras for en avgang – brukes både direkte og som fill-in-intent fra widgetlisten. */
        fun extras(d: EnturApi.Departure) = Intent()
            .putExtra(EXTRA_SJ, d.serviceJourneyId)
            .putExtra(EXTRA_DSJ, d.datedServiceJourneyId)
            .putExtra(EXTRA_QUAY, d.quayId)
            .putExtra(EXTRA_LINE, d.publicCode)
            .putExtra(EXTRA_DEST, d.destination)
            .putExtra(EXTRA_COLOR, d.color ?: LineColors.fallbackHex(d.mode))
            .putExtra(EXTRA_TEXT, d.textColor ?: "FFFFFF")

        fun template(ctx: Context) = Intent(ctx, MapActivity::class.java)
    }
}
