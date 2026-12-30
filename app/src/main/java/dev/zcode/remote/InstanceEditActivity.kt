package dev.zcode.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import dev.zcode.remote.databinding.ActivityEditBinding
import java.util.UUID

class InstanceEditActivity : Activity() {

    private lateinit var binding: ActivityEditBinding
    private var editingId: String? = null
    /** 「生成」或换主题后待保存的端到端加密密钥；null = 沿用现状（旧实例保持明文通道）。 */
    private var pendingKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        editingId = intent.getStringExtra(EXTRA_ID)
        if (editingId != null) {
            val existing = InstanceStore.load(this).firstOrNull { it.id == editingId }
            if (existing == null) {
                finish(); return
            }
            binding.tvTitle.setText(R.string.title_edit_instance)
            binding.inputName.setText(existing.name)
            binding.inputUrl.setText(existing.url)
            binding.switchKeepScreenOn.isChecked = existing.keepScreenOn
            binding.inputTopic.setText(existing.ntfyTopic.orEmpty())
            binding.btnRebind.visibility = View.VISIBLE
            binding.tvRebindHelper.visibility = View.VISIBLE
        } else {
            val url = intent.getStringExtra(EXTRA_URL)
            binding.inputUrl.setText(url)
            binding.inputName.setText(
                intent.getStringExtra(EXTRA_NAME) ?: url?.let { Urls.suggestName(it) }
            )
            if (url != null) binding.inputUrl.requestFocus()
            else binding.inputName.requestFocus()
        }
        updateUrlWarning()

        binding.btnSave.setOnClickListener { save() }
        binding.btnCancel.setOnClickListener { finish() }
        binding.btnRebind.setOnClickListener {
            val id = editingId ?: return@setOnClickListener
            startActivityForResult(ScanActivity.rebindIntent(this, id), RC_REBIND)
        }
        binding.btnGenTopic.setOnClickListener {
            // 生成 = 新主题 + 新端到端加密密钥；旧 topic 即刻作废（重装 hook 后生效）
            pendingKey = Ntfy.randomKey()
            binding.inputTopic.setText(Ntfy.randomTopic())
        }
        binding.btnCopyInstall.setOnClickListener { copyInstallCommand() }
        // 网址非官方域时给常驻警示（核对域名再保存）
        binding.inputUrl.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateUrlWarning()
        })
    }

    private fun updateUrlWarning() {
        val url = binding.inputUrl.text?.toString()?.trim().orEmpty()
        val unofficial = url.isNotEmpty() && !TrustPolicy.isOfficial(url)
        binding.tvUrlWarning.visibility = if (unofficial) View.VISIBLE else View.GONE
        updateQrInfo(url, unofficial)
    }

    /** 官方 v4 二维码参数识别：设备名/桌面版本/旧格式提示（非官方域不重复提示）。 */
    private fun updateQrInfo(url: String, unofficial: Boolean) {
        val info = binding.tvQrInfo
        if (unofficial || url.isEmpty()) {
            info.visibility = View.GONE
            return
        }
        val qr = Urls.parseQrParams(url)
        if (qr == null) {
            info.visibility = View.GONE
            return
        }
        if (qr.legacyCredential || qr.legacyPath) {
            info.setText(
                if (qr.legacyCredential) R.string.qr_legacy_format else R.string.qr_legacy_path
            )
            info.setTextColor(getColor(R.color.danger_c))
            info.visibility = View.VISIBLE
            return
        }
        if (TrustPolicy.isOfficial(url)) {
            when {
                qr.sid != null -> {
                    info.text = when {
                        qr.name != null && qr.appVersion != null ->
                            getString(R.string.qr_v4_with_sid, qr.name, qr.appVersion)
                        else -> getString(R.string.qr_v4_with_sid_min)
                    }
                    info.setTextColor(getColor(R.color.on_surface_variant_c))
                    info.visibility = View.VISIBLE
                }
                qr.sid == null && (qr.mid != null || qr.name != null || qr.appVersion != null) -> {
                    info.text = getString(R.string.qr_v4_no_sid)
                    info.setTextColor(getColor(R.color.on_surface_variant_c))
                    info.visibility = View.VISIBLE
                }
                else -> info.visibility = View.GONE
            }
        } else {
            info.visibility = View.GONE
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RC_REBIND && resultCode == RESULT_OK) {
            val url = data?.getStringExtra(ScanActivity.EXTRA_OUT_URL) ?: return
            binding.inputUrl.setText(url)
            updateUrlWarning()
            Toast.makeText(this, R.string.rebind_done, Toast.LENGTH_LONG).show()
        }
    }

    /** 当前主题对应的生效密钥（保存与复制安装命令共用，一次生成、缓存复用）。 */
    private fun ensurePendingKey(topic: String): String? {
        if (topic.isEmpty()) return null
        pendingKey?.let { return it }
        val existing = editingId?.let { id -> InstanceStore.load(this).firstOrNull { it.id == id } }
        val key = when {
            // 主题没动过的老实例：沿用现状（null = 旧版明文通道，不悄悄换密钥致推送失联）
            existing != null && existing.ntfyTopic == topic -> existing.ntfyKey
            existing?.ntfyKey != null -> existing.ntfyKey
            else -> Ntfy.randomKey()
        }
        pendingKey = key
        return key
    }

    /** 复制电脑端一键安装命令（raw 模板把 __TOPIC__/__KEY__ 换成本实例的值）。 */
    private fun copyInstallCommand() {
        val topic = binding.inputTopic.text?.toString()?.trim().orEmpty()
        if (topic.isEmpty()) {
            Toast.makeText(this, R.string.topic_needed, Toast.LENGTH_LONG).show()
            return
        }
        val key = ensurePendingKey(topic).orEmpty()
        val script = resources.openRawResource(R.raw.install_hook)
            .bufferedReader().use { it.readText() }
            .replace("__TOPIC__", topic)
            .replace("__KEY__", key)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("install", script))
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, R.string.install_copied, Toast.LENGTH_LONG).show()
        }
    }

    private fun save() {
        val url = Urls.sanitize(binding.inputUrl.text?.toString().orEmpty())
        if (url == null) {
            Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_LONG).show()
            return
        }
        val name = binding.inputName.text?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
            ?: Urls.suggestName(url)
            ?: getString(R.string.app_name)

        val topic = binding.inputTopic.text?.toString()?.trim().orEmpty()
        if (topic.isNotEmpty() && !Ntfy.isValidTopic(topic)) {
            Toast.makeText(this, R.string.topic_invalid, Toast.LENGTH_LONG).show()
            return
        }
        val id = editingId ?: UUID.randomUUID().toString()
        if (topic.isNotEmpty()) {
            val duplicate = InstanceStore.load(this)
                .any { it.id != id && it.ntfyTopic == topic }
            if (duplicate) {
                Toast.makeText(this, R.string.topic_duplicate, Toast.LENGTH_LONG).show()
                return
            }
        }
        if (!TrustPolicy.isOfficial(url)) {
            confirmUnofficial(url, name, topic, id)
            return
        }
        doSave(url, name, topic, id)
    }

    private fun confirmUnofficial(url: String, name: String, topic: String, id: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_unofficial_title)
            .setMessage(getString(R.string.confirm_unofficial_msg, TrustPolicy.normalizeHost(url) ?: url))
            .setPositiveButton(R.string.confirm_unofficial_ok) { _, _ -> doSave(url, name, topic, id) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun doSave(url: String, name: String, topic: String, id: String) {
        val existing = if (editingId != null) {
            InstanceStore.load(this).firstOrNull { it.id == id }
        } else null
        val instance = existing ?: Instance(
            id = id, name = name, url = url,
            keepScreenOn = false, createdAt = System.currentTimeMillis(), lastOpenedAt = 0L,
        )
        instance.name = name
        instance.url = url
        instance.keepScreenOn = binding.switchKeepScreenOn.isChecked
        instance.ntfyTopic = topic.ifEmpty { null }
        instance.ntfyKey = ensurePendingKey(topic)
        InstanceStore.upsert(this, instance)
        // 新增/删除 topic 都要同步监听服务的连接
        TaskListenService.ensure(this)

        if (existing == null) {
            val web = WebActivity.intent(this, id, intent.getBooleanExtra(EXTRA_CLEAR_TOP, false))
            startActivity(web)
        }
        finish()
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_URL = "url"
        private const val EXTRA_NAME = "name"
        private const val RC_REBIND = 42
        const val EXTRA_CLEAR_TOP = "clearTop"

        fun createIntent(context: Context, instanceId: String?, url: String?, name: String?): Intent =
            Intent(context, InstanceEditActivity::class.java).apply {
                putExtra(EXTRA_ID, instanceId)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_NAME, name)
            }
    }
}
