"""task_notify 端到端加密信封的单测（纯 stdlib，python -m unittest 可跑）。

跨端对齐：Kotlin 端同向量见 app/src/test/.../NtfyCryptoTest.kt。
运行：python -m unittest desktop-hook/tests/test_task_notify.py 或
      cd desktop-hook/tests && python -m unittest test_task_notify
"""
import base64
import importlib.util
import json
import os
import sys
import unittest

_HERE = os.path.dirname(os.path.abspath(__file__))
_HOOK = os.path.join(_HERE, "..", "hooks", "task_notify.py")
_spec = importlib.util.spec_from_file_location("task_notify", _HOOK)
task_notify = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(task_notify)

# 固定密钥（32 字节的 base64url，仅测试用途的合成值，非真实凭据）
KEY = "0123456789abcdef0123456789abcdef0123456789ABCD"[:43]
TOPIC = "zcode-0f1e2d3c4b5a69870123fedcba9876543210abcdef123456"
PLAINTEXT = json.dumps(
    {"v": 1, "t": "MacBook-Pro · demo", "m": "完成:修复推送注册", "f": 0},
    ensure_ascii=False,
).encode("utf-8")


def _b64d(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


class EnvelopeTests(unittest.TestCase):
    def test_key_len(self):
        self.assertEqual(len(_b64d(KEY)), 32)

    def test_roundtrip(self):
        envelope = task_notify.encrypt_envelope(KEY, TOPIC, PLAINTEXT)
        self.assertTrue(envelope.startswith("zce1:"))
        plain = task_notify.decrypt_envelope(KEY, TOPIC, envelope)
        self.assertEqual(plain, PLAINTEXT)

    def test_wrong_key_rejected(self):
        envelope = task_notify.encrypt_envelope(KEY, TOPIC, PLAINTEXT)
        other = "F" * 43
        self.assertIsNone(task_notify.decrypt_envelope(other, TOPIC, envelope))

    def test_wrong_topic_rejected(self):
        envelope = task_notify.encrypt_envelope(KEY, TOPIC, PLAINTEXT)
        self.assertIsNone(task_notify.decrypt_envelope(KEY, "zcode-other", envelope))

    def test_tamper_rejected(self):
        envelope = task_notify.encrypt_envelope(KEY, TOPIC, PLAINTEXT)
        raw = bytearray(_b64d(envelope[len("zce1:"):]))
        raw[len(raw) // 2] ^= 0x01
        broken = "zce1:" + base64.urlsafe_b64encode(bytes(raw)).decode().rstrip("=")
        self.assertIsNone(task_notify.decrypt_envelope(KEY, TOPIC, broken))

    def test_short_payload_rejected(self):
        self.assertIsNone(task_notify.decrypt_envelope(KEY, TOPIC, "zce1:AAAA"))

    def test_plaintext_rejected_when_prefix_required(self):
        self.assertIsNone(task_notify.decrypt_envelope(KEY, TOPIC, "任务完成"))

    def test_invalid_key_rejected(self):
        self.assertIsNone(task_notify.encrypt_envelope("short", TOPIC, PLAINTEXT))


class KnownAnswerTests(unittest.TestCase):
    """与手机端共享的已知答案向量（KAT）：同一 key/nonce/topic/明文逐字节互通。

    Kotlin 端同向量见 app/src/test/java/dev/zcode/remote/NtfyCryptoTest.kt。
    常量为合成测试值，非真实凭据。
    """
    KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
    TOPIC = "zcode-0f1e2d3c4b5a69780123fedcba9876543210abcdef123456"
    PLAINTEXT = '{"v":1,"t":"MacBook-Pro · demo","m":"完成:修复推送注册","f":0}'.encode("utf-8")
    ENVELOPE = (
        "zce1:AAECAwQFBgcICQoLDA0OD9LYVP1bYpZZaDeWOq9HVDaq6FK1_nixBgXLH4gqiSNuOUtez_"
        "hYWfxC0a8cQOOVT9ncvDHmdLAN2a-cinUB2xEHyyFwT-haVrGiW_YCyAOoMhk5vijk2A"
    )

    def test_known_answer_roundtrip(self):
        self.assertEqual(
            task_notify.decrypt_envelope(self.KEY, self.TOPIC, self.ENVELOPE), self.PLAINTEXT
        )

    def test_known_answer_wrong_topic_rejected(self):
        self.assertIsNone(
            task_notify.decrypt_envelope(self.KEY, self.TOPIC + "x", self.ENVELOPE)
        )


if __name__ == "__main__":
    unittest.main()
