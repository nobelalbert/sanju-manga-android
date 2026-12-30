package com.sanju.manga.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.sanju.manga.R
import com.sanju.manga.data.SourceCatalog
import com.sanju.manga.databinding.ActivityPortalWebviewBinding
import com.sanju.manga.engine.UrlPolicy
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

/**
 * Banking-Safe hardened HTTPS-only WebView for official manga & manhwa portals.
 * Blocks non-HTTPS schemes (file://, content://, javascript:, intent:) and strips ad/tracker requests.
 */
class PortalWebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPortalWebviewBinding
    private val blockedTrackers = AtomicInteger(0)
    private var searchUrlTemplate: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPortalWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EdgeToEdgeHelper.applyTopSystemBarInset(binding.portalTopBar)
        EdgeToEdgeHelper.applyBottomSystemBarInset(binding.portalRoot)

        val initialUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val initialTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { getString(R.string.app_name) }
        searchUrlTemplate = intent.getStringExtra(EXTRA_SEARCH_TEMPLATE).orEmpty()

        binding.portalTitleText.text = initialTitle
        updateTrackerBadge()
        configureHardenedWebView()
        setupToolbarAndSearch()
        setupBackNavigation()

        if (UrlPolicy.isSafeHttpsUrl(initialUrl)) {
            updateHostLabel(initialUrl)
            binding.portalWebView.loadUrl(initialUrl)
        } else {
            Toast.makeText(this, R.string.portal_blocked_non_https, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureHardenedWebView() {
        val webView = binding.portalWebView
        webView.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptEnabled = true
            domStorageEnabled = true
            setSupportMultipleWindows(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.portalProgressBar.progress = newProgress
                binding.portalProgressBar.visibility =
                    if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    binding.portalTitleText.text = title
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url?.toString().orEmpty()
                if (!UrlPolicy.isSafeHttpsUrl(targetUrl)) {
                    runOnUiThread {
                        Toast.makeText(
                            this@PortalWebViewActivity,
                            R.string.portal_blocked_non_https,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return true
                }
                if (UrlPolicy.shouldBlockTrackerRequest(targetUrl)) {
                    blockedTrackers.incrementAndGet()
                    runOnUiThread { updateTrackerBadge() }
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString().orEmpty()
                if (UrlPolicy.shouldBlockTrackerRequest(reqUrl)) {
                    blockedTrackers.incrementAndGet()
                    runOnUiThread { updateTrackerBadge() }
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank()) {
                    updateHostLabel(url)
                }
            }
        }
    }

    private fun setupToolbarAndSearch() {
        binding.portalBackButton.setOnClickListener {
            if (binding.portalWebView.canGoBack()) {
                binding.portalWebView.goBack()
            } else {
                finish()
            }
        }

        binding.portalRefreshButton.setOnClickListener {
            binding.portalWebView.reload()
        }

        binding.portalSearchEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
                val input = binding.portalSearchEditText.text?.toString()?.trim().orEmpty()
                if (input.isNotEmpty()) {
                    handlePortalSearchOrUrl(input)
                    hideKeyboard()
                }
                true
            } else {
                false
            }
        }
    }

    private fun handlePortalSearchOrUrl(rawInput: String) {
        if (rawInput.startsWith("https://", ignoreCase = true) ||
            rawInput.startsWith("http://", ignoreCase = true)
        ) {
            if (UrlPolicy.isSafeHttpsUrl(rawInput)) {
                binding.portalWebView.loadUrl(rawInput)
            } else {
                Toast.makeText(this, R.string.portal_blocked_non_https, Toast.LENGTH_SHORT).show()
            }
            return
        }

        val sanitized = UrlPolicy.sanitizeSearchQuery(rawInput)
        if (sanitized.isEmpty()) return

        val targetUrl = if (searchUrlTemplate.contains("{query}")) {
            val encoded = URLEncoder.encode(sanitized, StandardCharsets.UTF_8.name())
            searchUrlTemplate.replace("{query}", encoded)
        } else {
            val defaultPortal = SourceCatalog.defaultSources()
                .firstOrNull { it.id == "mangaplus" }
            if (defaultPortal != null) {
                SourceCatalog.buildSearchUrl(defaultPortal, sanitized)
            } else {
                "https://mangaplus.shueisha.co.jp/search_result?keyword=${
                    URLEncoder.encode(sanitized, StandardCharsets.UTF_8.name())
                }"
            }
        }

        if (UrlPolicy.isSafeHttpsUrl(targetUrl)) {
            binding.portalWebView.loadUrl(targetUrl)
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.portalWebView.canGoBack()) {
                    binding.portalWebView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun updateHostLabel(url: String) {
        val host = try {
            Uri.parse(url).host.orEmpty()
        } catch (_: Exception) {
            url
        }
        binding.portalHostText.text = host
    }

    private fun updateTrackerBadge() {
        binding.trackerCounterText.text = getString(
            R.string.portal_trackers_blocked,
            blockedTrackers.get()
        )
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(binding.portalSearchEditText.windowToken, 0)
    }

    override fun onDestroy() {
        binding.portalWebView.apply {
            stopLoading()
            loadUrl("about:blank")
            clearHistory()
            destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SEARCH_TEMPLATE = "extra_search_template"
    }
}
