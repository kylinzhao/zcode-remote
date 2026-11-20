package dev.zcode.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 静态凭据加密：Android Keystore AES-256-GCM 信封。
 *
 * 存储内容（实例绑定 URL、ntfy topic/key、额度 API Key/JWT）属于凭据，明文落盘会随
 * 云备份/adb backup/设备转移外泄。这里把整段 JSON 用 Keystore 密钥加密后才写
 * SharedPreferences；密钥本身不出安全硬件、不进任何备份——备份里只有密文，恢复后不可解密
 * （有意取舍：宁可重绑，不把凭据交给备份链路）。
 *
 * 失败即关闭：加解密失败一律返回 null，调用方不得回退明文写入。解密失败（如换机恢复后
 * 密钥不存在）按空数据处理，等待下一次 save 重写。
 *
 * 不引第三方库：androidx.security-crypto 已废弃且带资源依赖，违反本项目「零资源依赖」红线
 * （app/build.gradle T8 注），Keystore 原生 API 即可。
 */
object SecurePrefs {
    private const val KEY_ALIAS = "zcode_secure_prefs_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val GCM_TAG_BITS = 128
    private const val PREFIX = "enc1:"
    private const val IV_LEN = 12

    /** 加密 [plaintext]；成功返回 "enc1:" + base64(iv‖密文)，Keystore 异常返回 null。 */
    fun encrypt(plaintext: String): String? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        PREFIX + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(cipher.iv + ct)
    }.getOrNull()

    /** 解密 [envelope]；格式/密钥/标签校验失败返回 null。 */
    fun decrypt(envelope: String): String? {
        if (!envelope.startsWith(PREFIX)) return null
        val data = runCatching {
            Base64.getUrlDecoder().decode(envelope.removePrefix(PREFIX))
        }.getOrNull() ?: return null
        if (data.size <= IV_LEN) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(GCM_TAG_BITS, data, 0, IV_LEN)
            )
            val pt = cipher.doFinal(data, IV_LEN, data.size - IV_LEN)
            String(pt, Charsets.UTF_8)
        }.getOrNull()
    }

    /** Keystore 密钥：不存在则生成（GCM/无填充/256 位，无需用户认证——解锁即用）。 */
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
