
package com.shoptimemaster.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView

    private var assetServer: LoopbackAssetServer? = null

    private var pendingGoogleTokensJson: String = ""
    private var pageFinished = false

    // Pending WebView GPS permission request
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    companion object {
        private const val NOTIFICATION_REQUEST_CODE = 1001
        private const val GEOLOCATION_REQUEST_CODE = 1002
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ShopLocationService.ensureChannels(this)

        handleAuthDeepLink(intent)
        requestStartupPermissions()

        // Start local asset server
        val server = LoopbackAssetServer(assets, "www")
        val port = server.start()
        assetServer = server

        // Initialize WebView
        webView = WebView(this).apply {

            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.setGeolocationEnabled(true)

            settings.allowFileAccess = true
            settings.allowContentAccess = true

            settings.mixedContentMode =
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mediaPlaybackRequiresUserGesture = false

            // JavaScript bridge
            addJavascriptInterface(
                AndroidBridge(
                    activity = this@MainActivity,
                    pendingGoogleTokensProvider = {
                        pendingGoogleTokensJson
                    },
                    pendingGoogleTokensConsumer = {
                        pendingGoogleTokensJson = ""
                    }
                ),
                "AndroidBridge"
            )

            // WebChromeClient
            webChromeClient = object : WebChromeClient() {

                // Correct Android WebView geolocation callback
                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {

                    if (origin == null || callback == null) {
                        callback?.invoke(origin ?: "", false, false)
                        return
                    }

                    val hasFineLocation =
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.ACCESS_FINE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED

                    val hasCoarseLocation =
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED

                    // Permission already granted
                    if (hasFineLocation || hasCoarseLocation) {
                        callback.invoke(origin, true, false)
                        return
                    }

                    // Save pending WebView permission request
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback

                    // Request Android GPS permissions
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ),
                        GEOLOCATION_REQUEST_CODE
                    )
                }
            }

            // WebView navigation
            webViewClient = object : WebViewClient() {

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {

                    val uri = request?.url ?: return false

                    // Google authentication deep link
                    if (uri.scheme == "shoptimemaster") {
                        handleAuthUri(uri)
                        return true
                    }

                    val host = uri.host ?: ""

                    // Allow local application server
                    if (host == "127.0.0.1" || host == "localhost") {
                        return false
                    }

                    // Open external links outside WebView
                    return try {
                        startActivity(
                            Intent(Intent.ACTION_VIEW, uri)
                        )
                        true
                    } catch (_: Exception) {
                        false
                    }
                }

                override fun onPageFinished(
                    view: WebView?,
                    url: String?
                ) {
                    super.onPageFinished(view, url)

                    pageFinished = true
                    flushPendingTokensToJs()
                }
            }

            // File download support
            setDownloadListener { url, _, _, _, _ ->
                try {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(url)
                        )
                    )
                } catch (_: Exception) {
                    // Ignore unsupported download handlers
                }
            }
        }

        // Display application
        setContentView(webView)

        webView.loadUrl("http://127.0.0.1:$port/")

        // Android back button handling
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {

                override fun handleOnBackPressed() {

                    if (
                        ::webView.isInitialized &&
                        webView.canGoBack()
                    ) {
                        webView.goBack()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )
    }

    // Handle permission results
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == GEOLOCATION_REQUEST_CODE) {

            val granted =
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

            val origin = pendingGeoOrigin
            val callback = pendingGeoCallback

            // Clear pending request
            pendingGeoOrigin = null
            pendingGeoCallback = null

            // Respond to WebView
            if (origin != null && callback != null) {
                callback.invoke(origin, granted, false)
            }
        }
    }

    // Startup notification permission
    private fun requestStartupPermissions() {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {

            if (
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {

                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(
                        Manifest.permission.POST_NOTIFICATIONS
                    ),
                    NOTIFICATION_REQUEST_CODE
                )
            }
        }
    }

    // Handle new authentication intents
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        setIntent(intent)
        handleAuthDeepLink(intent)
    }

    // Authentication deep link
    private fun handleAuthDeepLink(intent: Intent?) {

        val uri = intent?.data ?: return

        if (
            uri.scheme == "shoptimemaster" &&
            uri.host == "auth"
        ) {
            handleAuthUri(uri)
        }
    }

    // Extract Google authentication tokens
    private fun handleAuthUri(uri: Uri) {

        val params = linkedMapOf<String, String>()

        val fragment = uri.encodedFragment ?: ""
        val query = uri.encodedQuery ?: ""

        for (rawPart in listOf(query, fragment)) {

            if (rawPart.isEmpty()) continue

            for (pair in rawPart.split("&")) {

                val eq = pair.indexOf("=")

                if (eq > 0) {

                    val key = Uri.decode(
                        pair.substring(0, eq)
                    )

                    val value = Uri.decode(
                        pair.substring(eq + 1)
                    )

                    params[key] = value
                }
            }
        }

        val idToken = params["id_token"] ?: ""
        val accessToken = params["access_token"] ?: ""

        if (idToken.isEmpty() && accessToken.isEmpty()) {
            return
        }

        pendingGoogleTokensJson = JSONObject().apply {
            put("idToken", idToken)
            put("accessToken", accessToken)
        }.toString()

        if (pageFinished) {
            flushPendingTokensToJs()
        }
    }

    // Send authentication tokens to JavaScript
    private fun flushPendingTokensToJs() {

        if (
            pendingGoogleTokensJson.isEmpty() ||
            !::webView.isInitialized
        ) {
            return
        }

        val obj = try {
            JSONObject(pendingGoogleTokensJson)
        } catch (_: Exception) {
            return
        }

        val idQuoted = JSONObject.quote(
            obj.optString("idToken", "")
        )

        val accessQuoted = JSONObject.quote(
            obj.optString("accessToken", "")
        )

        webView.post {

            webView.evaluateJavascript(
                """
                if (window.__stmReceiveNativeGoogleTokens) {
                    window.__stmReceiveNativeGoogleTokens(
                        $idQuoted,
                        $accessQuoted
                    );
                }
                """.trimIndent(),
                null
            )
        }
    }

    // Destroy resources
    override fun onDestroy() {

        pendingGeoCallback?.invoke(
            pendingGeoOrigin ?: "",
            false,
            false
        )

        pendingGeoCallback = null
        pendingGeoOrigin = null

        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }

        assetServer?.stop()
        assetServer = null

        super.onDestroy()
    }
}
