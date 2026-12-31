package dev.zcode.remote

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.SslErrorHandler
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.PopupMenu
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.zcode.remote.databinding.ActivityWebBinding
import org.json.JSONObject

class WebActivity : Activity() {

    private lateinit var binding: ActivityWebBinding
    /** 实际承载页面的 WebView（可能带实例隔离 Profile，顶替了 XML 里的占位）。 */
    private lateinit var web: WebView
    private var instance: Instance? = null
    private var resumed = false
    /** 当前主框架页面是否为实例自己的域：注入脚本与 bridge 只在此为 true 时生效。 */
    private var trustedPage = false
    /** 换链接后新页面加载完清一次历史：返回键不再退回已失效的旧链接页。 */
    private var clearHistoryOnFinish = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val id = intent.getStringExtra(EXTRA_ID)
        instance = id?.let { target -> InstanceStore.load(this).firstOrNull { it.id == target } }
        if (instance == null) {
            finish(); return
        }
        instance?.let {
            it.lastOpenedAt = System.currentTimeMillis()
            InstanceStore.upsert(this, it)
        }

        web = createIsolatedWebView(instance!!.id)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnMore.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menuInflater.inflate(R.menu.menu_web, popup.menu)
            popup.setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    R.id.action_add -> {
                        // 从页面内添加新实例：扫完/存完用 CLEAR_TOP 复用本页切换到新实例，返回栈保持 列表→页面
                        startActivity(
                            Intent(this, ScanActivity::class.java)
                                .putExtra(ScanActivity.EXTRA_CLEAR_TOP, true)
                        )
                        true
                    }
                    R.id.action_refresh -> { hideError(); web.reload(); true }
                    R.id.action_browser -> { openExternally(instance?.url ?: ""); true }
                    R.id.action_copy -> { copyUrl(); true }
                    R.id.action_edit -> {
                        instance?.let {
                            startActivity(
                                InstanceEditActivity.createIntent(this, instanceId = it.id, url = null, name = null)
                            )
                        }
                        true
                    }
                    R.id.action_delete -> {
                        instance?.let {
                            InstanceStore.remove(this, it.id)
                            finish()
                        }
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }
        binding.btnRetry.setOnClickListener {
            hideError()
            instance?.let { web.loadUrl(it.url) }
        }
        // 旧版链接已死（官方域 404）：就地扫新二维码换链接，名称/提醒设置保留
        binding.btnRebind.setOnClickListener { startRebind() }
        // 下拉刷新：页面卡死时的就地恢复手段
        binding.pull.setup(web, binding.refreshSpinner) {
            hideError()
            web.reload()
        }

        configureWebView()
        applyInstanceState()
        web.loadUrl(instance!!.url)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // 用户正在看这台电脑，红点与提醒就地消化
        instance?.let {
            InstanceStore.clearDone(this, it.id)
            Notifier.cancel(this, it.id)
        }
        // 编辑页可能改了名称/常亮开关/网址，回来时同步
        val id = instance?.id ?: return
        val fresh = InstanceStore.load(this).firstOrNull { it.id == id } ?: run {
            finish(); return
        }
        val old = instance
        instance = fresh
        applyInstanceState()
        LastPage.markPage(this, fresh.id)
        if (old != null && old.url != fresh.url && binding.error.visibility != View.VISIBLE) {
            web.loadUrl(fresh.url)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val fresh = InstanceStore.load(this).firstOrNull { it.id == id } ?: return
        val switched = fresh.id != instance?.id
        instance = fresh
        applyInstanceState()
        LastPage.markPage(this, fresh.id)
        if (switched) {
            hideError()
            web.loadUrl(fresh.url)
        }
    }

    override fun onBackPressed() {
        when {
            binding.error.visibility == View.VISIBLE -> finish()
            web.canGoBack() -> web.goBack()
            else -> super.onBackPressed()
        }
    }

    private fun applyInstanceState() {
        val instance = this.instance ?: return
        binding.tvTitle.text = instance.name
        binding.tvHost.text = runCatching { Uri.parse(instance.url).host }.getOrNull().orEmpty()
        // 非官方域常驻警示条：仿冒站拿不到注入脚本，但用户输入凭据前仍需口头提醒
        binding.tvBanner.visibility =
            if (TrustPolicy.isOfficial(instance.url)) View.GONE else View.VISIBLE
        if (instance.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /**
     * 创建绑定到该实例隔离 Profile 的 WebView，顶替 XML 里的占位（同位置、同布局参数）。
     * 每实例一个 Profile：cookie/登录态按电脑隔离，不同电脑可各登各的智谱账号。
     * 老内核不支持 MULTI_PROFILE 时留在默认 Profile（全局共享，只能同时登一个账号）。
     */
    private fun createIsolatedWebView(instanceId: String): WebView {
        val created = WebView(this)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getOrCreateProfile(webViewProfileName(instanceId))
            WebViewCompat.setProfile(created, webViewProfileName(instanceId))
        }
        val parent = binding.web.parent as ViewGroup
        parent.addView(created, parent.indexOfChild(binding.web), binding.web.layoutParams)
        parent.removeView(binding.web)
        return created
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        web.addJavascriptInterface(TaskBridge(), DetectorJs.BRIDGE_NAME)

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                // 页面脚本执行前注入检测器（包一层 WebSocket 统计流量）。
                // 只注入实例自己的域：仿冒站/第三方页拿不到检测脚本与 bridge。
                trustedPage = instance?.let { TrustPolicy.isAllowedInjection(url, it.url) } ?: false
                if (trustedPage) {
                    view.evaluateJavascript(DetectorJs.source, null)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                binding.pull.setRefreshing(false)
                trustedPage = instance?.let { TrustPolicy.isAllowedInjection(url, it.url) } ?: false
                // 兜底：脚本内幂等，重复注入无害
                if (trustedPage) {
                    view.evaluateJavascript(DetectorJs.source, null)
                }
                if (clearHistoryOnFinish) {
                    clearHistoryOnFinish = false
                    view.clearHistory()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme?.lowercase()
                if (!request.isForMainFrame) {
                    return scheme == "http"  // 子框架同样拒绝明文资源
                }
                val url = request.url.toString()
                return when (scheme) {
                    "https" ->
                        if (TrustPolicy.isAllowedNavigation(url, instance?.url ?: "")) {
                            false // 站内/同注册域继续用 WebView 加载（保持会话）
                        } else {
                            confirmOpenExternal(url); true
                        }
                    "http" -> {
                        Toast.makeText(this@WebActivity, R.string.toast_not_supported, Toast.LENGTH_SHORT).show()
                        true
                    }
                    "mailto", "tel", "sms", "geo", "intent" -> {
                        openExternally(url)
                        true
                    }
                    else -> true
                }
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                // 安全策略：一律不放行证书错误
                handler.cancel()
                binding.pull.setRefreshing(false)
                showError(getString(R.string.error_ssl))
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    binding.pull.setRefreshing(false)
                    showError(getString(R.string.error_network))
                }
            }

            override fun onReceivedHttpError(
                view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse
            ) {
                if (request.isForMainFrame) {
                    binding.pull.setRefreshing(false)
                    // 官方域主框架 404 = v4 之前的旧版链接（/remote/<id>、/remote/v3 线上已下线）：
                    // 给出原因和出路，而不是一句裸的 HTTP 状态码
                    val deadLink = errorResponse.statusCode == 404 &&
                        (instance?.url?.let { TrustPolicy.isOfficial(it) } ?: false)
                    showError(getString(R.string.error_http, errorResponse.statusCode), deadLink)
                }
            }
        }
        web.setDownloadListener { url, _, _, _, _ ->
            // 只把 https 下载交给系统浏览器：blob:/data:/intent: 等地址外送没有意义，
            // intent: 还会被外部应用当成可执行意图处理（与导航策略同一口径）
            if (TrustPolicy.isDownloadAllowed(url)) {
                openExternally(url)
            } else if (url.isNotBlank()) {
                Toast.makeText(this, R.string.toast_not_supported, Toast.LENGTH_SHORT).show()
            }
        }
        web.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                binding.progress.visibility =
                    if (newProgress < 100 && binding.error.visibility != View.VISIBLE) View.VISIBLE
                    else View.GONE
            }
        }
    }

    /** 供注入脚本回调：任务结束提醒 + 下拉刷新防误触探测。仅实例域页面可触发。 */
    private inner class TaskBridge {
        @JavascriptInterface
        fun onTaskFinished(payload: String) {
            if (!trustedPage) return  // 非实例域调用一律忽略（防仿冒页伪造本地提醒）
            val target = instance ?: return
            if (resumed) return // 双保险：页面认为不可见但本页其实在前台
            // payload: {"watchedMs":N}=正常结束；{"interrupted":true}=执行中断连，任务状态未知
            val interrupted = runCatching {
                JSONObject(payload).optBoolean("interrupted")
            }.getOrDefault(false)
            runOnUiThread {
                InstanceStore.markDone(this@WebActivity, target.id)
                Notifier.post(this@WebActivity, target.id, target.name, interrupted = interrupted)
            }
        }

        /** touchstart 探测：触点是否落在可上滚的内层滚动容器（见 DetectorJs / PullRefreshLayout）。 */
        @JavascriptInterface
        fun onPullGate(blocked: Boolean) {
            if (!trustedPage) return
            runOnUiThread { binding.pull.onInnerScrollProbe(blocked) }
        }
    }

    /** 白名单外的 https 主框架导航：不留在 WebView，弹确认后转系统浏览器。 */
    private fun confirmOpenExternal(url: String) {
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: url
        // 第三方登录授权（官方门禁 Global 区的 Google/Github）：在浏览器里完成后登录态存不回
        // 本 WebView，转出去之前先说清楚，免得用户绕一圈还卡在登录页
        val loginNote =
            if (TrustPolicy.isThirdPartyLogin(url)) "\n\n" + getString(R.string.nav_external_login_note)
            else ""
        AlertDialog.Builder(this)
            .setTitle(R.string.nav_external_title)
            .setMessage(getString(R.string.nav_external_msg, host) + loginNote)
            .setPositiveButton(R.string.nav_external_ok) { _, _ -> openExternally(url) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** deadLink：官方域主框架 404（v4 之前的旧版链接已停用）——说明原因并给出扫码重新绑定入口。 */
    private fun showError(message: String, deadLink: Boolean = false) {
        binding.errorTitle.setText(if (deadLink) R.string.error_link_dead_title else R.string.error_title)
        binding.errorMsg.text = if (deadLink) getString(R.string.error_link_dead) else message
        binding.btnRebind.visibility = if (deadLink) View.VISIBLE else View.GONE
        binding.error.visibility = View.VISIBLE
        binding.progress.visibility = View.GONE
    }

    private fun hideError() {
        binding.error.visibility = View.GONE
    }

    private fun openExternally(url: String) {
        if (url.isBlank()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.toast_not_supported, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyUrl() {
        val url = instance?.url ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", url))
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPause() {
        resumed = false
        instance?.let {
            InstanceStore.upsert(this, it)
            LastPage.markPage(this, it.id)
        }
        super.onPause()
    }

    override fun onDestroy() {
        web.apply {
            loadUrl("about:blank")
            onPause()
            destroy()
        }
        super.onDestroy()
    }

    /** 旧版链接已死：直接扫电脑端新二维码换链接，名称/提醒设置保留（与编辑页「扫码重新绑定」同一流程）。 */
    private fun startRebind() {
        val current = instance ?: return
        startActivityForResult(ScanActivity.rebindIntent(this, current.id), RC_REBIND)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != RC_REBIND || resultCode != RESULT_OK) return
        val url = data?.getStringExtra(ScanActivity.EXTRA_OUT_URL)?.let { Urls.sanitize(it) } ?: return
        val current = instance ?: return
        if (TrustPolicy.isOfficial(url)) {
            applyRebind(current, url)
            return
        }
        // 扫到的是非官方域：与添加流程一致，显式确认后才换链接
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_unofficial_title)
            .setMessage(getString(R.string.confirm_unofficial_msg, TrustPolicy.normalizeHost(url) ?: url))
            .setPositiveButton(R.string.confirm_unofficial_ok) { _, _ -> applyRebind(current, url) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyRebind(current: Instance, url: String) {
        current.url = url
        InstanceStore.upsert(this, current)
        // 先同步内存里的 instance：紧随其后的 onResume 据 old.url != fresh.url 判断是否重载
        instance = current
        applyInstanceState()
        clearHistoryOnFinish = true
        hideError()
        web.loadUrl(url)
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val RC_REBIND = 43

        fun intent(context: Context, instanceId: String, clearTop: Boolean = false): Intent =
            Intent(context, WebActivity::class.java).putExtra(EXTRA_ID, instanceId).apply {
                if (clearTop) {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            }
    }
}
