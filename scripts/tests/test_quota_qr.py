"""quota-qr 凭据解密的单测（v1 固定口令 / v2 托管密钥 / 绝不导出密文）。

运行：python scripts/tests/test_quota_qr.py
依赖 cryptography（与脚本本身相同）；没装则跳过加解密用例。
测试里的凭据/密钥一律由下面的种子在运行时派生，不是任何真实值。
"""
import base64
import contextlib
import importlib.util
import io
import os
import tempfile
import unittest
from hashlib import sha256
from pathlib import Path
from unittest import mock

_HERE = os.path.dirname(os.path.abspath(__file__))
_SCRIPT = os.path.join(_HERE, "..", "quota-qr.py")
_spec = importlib.util.spec_from_file_location("quota_qr", _SCRIPT)
quota_qr = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(quota_qr)

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
except ImportError:  # pragma: no cover
    AESGCM = None


def _synthetic(label: str) -> str:
    return sha256(f"quota-qr-unit-test:{label}".encode()).hexdigest()


# 运行时派生的合成值：托管密钥（64 hex，落在 32–4096 字节内）、JWT 形状的明文、coding-plan key 形状的明文
MANAGED = _synthetic("managed")
PLAIN_TOKEN = "eyJ" + _synthetic("token") + "." + _synthetic("sig")
PLAIN_KEY = _synthetic("key") + "." + _synthetic("key2")


def _b64(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def _seal(plain: str, key: bytes) -> str:
    """桌面端 seal 同款：AES-256-GCM，{nonce}.{tag}.{ct}（base64url）。"""
    nonce = os.urandom(12)
    ct = AESGCM(key).encrypt(nonce, plain.encode(), None)
    return f"{_b64(nonce)}.{_b64(ct[-16:])}.{_b64(ct[:-16])}"


def _env_value(plain: str, secret: str) -> str:
    key = sha256(secret.encode()).digest()
    return f"enc:v2:env:{sha256(key).hexdigest()[:24]}:{_seal(plain, key)}"


@unittest.skipIf(AESGCM is None, "需要 cryptography")
class QuotaQrDecryptTest(unittest.TestCase):
    def setUp(self):
        # 隔离：不读真实用户环境（HOME 下的 credential-secret、环境变量、系统密钥库）
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        patchers = [
            mock.patch.object(quota_qr, "LIVE_CREDS", Path(self.tmp.name) / "credentials.json"),
            mock.patch.object(quota_qr, "_os_keyring_keys", lambda direct_only: iter(())),
        ]
        for p in patchers:
            p.start()
            self.addCleanup(p.stop)
        clean_env = {k: v for k, v in os.environ.items() if not k.startswith("ZCODE_CREDENTIAL_SECRET")}
        env_patcher = mock.patch.dict(os.environ, clean_env, clear=True)
        env_patcher.start()
        self.addCleanup(env_patcher.stop)
        quota_qr._V2_SOURCES_USED.clear()

    def test_plain_value_passes_through(self):
        self.assertEqual(quota_qr.decrypt(PLAIN_TOKEN), PLAIN_TOKEN)
        self.assertEqual(quota_qr.decrypt("not-encrypted"), "not-encrypted")

    def test_v1_decrypts_with_managed_secret(self):
        key = sha256(MANAGED.encode()).digest()
        value = "enc:v1:" + _seal(PLAIN_TOKEN, key)
        with mock.patch.dict(os.environ, {"ZCODE_CREDENTIAL_SECRET": MANAGED}):
            self.assertEqual(quota_qr.decrypt(value), PLAIN_TOKEN)

    def test_v2_env_decrypts_with_env_secret(self):
        with mock.patch.dict(os.environ, {"ZCODE_CREDENTIAL_SECRET": MANAGED}):
            self.assertEqual(quota_qr.decrypt(_env_value(PLAIN_TOKEN, MANAGED)), PLAIN_TOKEN)
        self.assertEqual(quota_qr._V2_SOURCES_USED, {"env"})

    def test_v2_env_decrypts_with_secret_file(self):
        (Path(self.tmp.name) / "credential-secret").write_text(MANAGED, encoding="utf-8")
        self.assertEqual(quota_qr.decrypt(_env_value(PLAIN_TOKEN, MANAGED)), PLAIN_TOKEN)

    def test_v2_os_without_matching_key_raises(self):
        fingerprint = "0123456789abcdef01234567"
        value = f"enc:v2:os:{fingerprint}:{_seal(PLAIN_TOKEN, bytes(32))}"
        with self.assertRaises(quota_qr.CredentialKeyUnavailable):
            quota_qr.decrypt(value)

    def test_v2_wrong_fingerprint_raises(self):
        key = sha256(MANAGED.encode()).digest()
        value = f"enc:v2:env:{'f' * 24}:{_seal(PLAIN_TOKEN, key)}"
        with mock.patch.dict(os.environ, {"ZCODE_CREDENTIAL_SECRET": MANAGED}):
            with self.assertRaises(quota_qr.CredentialKeyUnavailable):
                quota_qr.decrypt(value)

    def test_v2_malformed_payload_raises(self):
        # 来源/指纹不合法：格式校验阶段就拒绝
        for bad in ("enc:v2:os:zzz:a.b.c", "enc:v2:other:0123456789abcdef01234567:a.b.c"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                quota_qr.decrypt(bad)
        # 头部合法但正文不是三段：只能等到取密钥解密时才会暴露（无密钥环境 → 取不到密钥）
        with self.assertRaises(quota_qr.CredentialKeyUnavailable):
            quota_qr.decrypt("enc:v2:os:0123456789abcdef01234567:short")

    def test_unknown_enc_prefix_raises(self):
        with self.assertRaises(ValueError):
            quota_qr.decrypt("enc:v9:whatever")

    def test_extract_never_returns_ciphertext(self):
        sealed = f"enc:v2:os:0123456789abcdef01234567:{_seal(PLAIN_TOKEN, bytes(32))}"
        creds = {"zcodejwttoken": sealed, "x:coding-plan:y:api-key": sealed}
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            keys, jwt = quota_qr.extract_from_creds(creds, None)
        self.assertEqual(keys, [])
        self.assertIsNone(jwt)
        self.assertIn("解密失败", err.getvalue())

    def test_extract_returns_decrypted_values(self):
        creds = {
            "zcodejwttoken": _env_value(PLAIN_TOKEN, MANAGED),
            "x:coding-plan:y:api-key": _env_value(PLAIN_KEY, MANAGED),
        }
        with mock.patch.dict(os.environ, {"ZCODE_CREDENTIAL_SECRET": MANAGED}):
            keys, jwt = quota_qr.extract_from_creds(creds, None)
        self.assertEqual(keys, [PLAIN_KEY])
        self.assertEqual(jwt, PLAIN_TOKEN)

    def test_keyring_account_is_sha256_of_native_abs_path(self):
        creds_path = Path(self.tmp.name) / "credentials.json"
        expected = sha256(str(Path(os.path.abspath(creds_path))).encode()).hexdigest()
        self.assertEqual(quota_qr._keyring_account(creds_path), expected)


if __name__ == "__main__":
    unittest.main()
