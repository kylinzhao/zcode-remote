#!/usr/bin/env python3
"""quota-qr：把电脑端的 LLM 账号凭据导出成二维码，手机 ZCode Remote 扫码导入额度页。

数据来源（按优先级）：
  1. ~/.zcode-switch/accounts/*.json  —— zcode-switch（zsv）的账号库，全部已保存账号；
  2. ~/.zcode/v2/credentials.json     —— ZCode 当前登录账号（没有 zsv 时兜底）。

凭据里的加密值本地解密（不联网、不落明文盘）：
  enc:v1（v3 桌面端）：AES-256-GCM，密钥 = SHA256("zcode-credential-fallback:{platform}:{home}:{username}")；
  enc:v2（v4 桌面端）  ：同算法，密钥是 32 字节随机数，来自系统密钥库（Windows 凭据管理器 /
                        macOS 钥匙串 / Secret Service）或托管密钥（ZCODE_CREDENTIAL_SECRET 等）。
  v2 的密钥只在本进程内存里用，不打印、不落盘——所以脚本要在**运行 ZCode 桌面端的同一用户**下执行。
企业席位配置从 ~/.zcode-switch/quota-extra.json 读取（按账号名或 id 匹配）。

用法：
  python3 scripts/quota-qr.py            # 生成 HTML 并用浏览器打开，手机扫码导入
  python3 scripts/quota-qr.py --no-open  # 只生成文件

依赖：python3 + cryptography（pip3 install --user cryptography）；
二维码由页面内嵌 JS 绘制（脚本会缓存一份到 ~/.cache/zcode-quota-qr/）。
"""

from __future__ import annotations

import argparse
import glob
import json
import os
import re
import subprocess
import sys
import urllib.parse
import urllib.request
from base64 import urlsafe_b64decode
from hashlib import sha256
from pathlib import Path
from typing import Iterator

HOME = Path.home()
ZSV_DIR = HOME / ".zcode-switch"
LIVE_CREDS = HOME / ".zcode" / "v2" / "credentials.json"
CACHE_DIR = HOME / ".cache" / "zcode-quota-qr"
OUT_HTML = CACHE_DIR / "accounts-qr.html"
OUT_JSON = CACHE_DIR / "accounts.json"
QR_LIB_URLS = [
    "https://cdn.jsdelivr.net/npm/qrcode-generator@1.4.4/qrcode.js",
    "https://unpkg.com/qrcode-generator@1.4.4/qrcode.js",
]
# SSRF 防护：拉取前校验协议与目标域名白名单（固定常量，双保险）
QR_LIB_ALLOWED = {
    ("https", "cdn.jsdelivr.net"),
    ("https", "unpkg.com"),
}
# 手机端 QuotaImport.parse 兼容的载荷；单个二维码超过 ~1800 字符会拆成每账号一个码
PAYLOAD_LIMIT = 1800

# —— 凭据加密格式（与桌面端 createSystemCredentialCipher 对齐）——
V1_PREFIX = "enc:v1:"
V2_PREFIX = "enc:v2:"
# v2「os」来源的密钥库条目：service 固定，account = sha256(credentials.json 绝对路径).hex，
# 条目内存放 43 字符 base64url 的密钥本身
KEYRING_SERVICE = "ZCode Credential Encryption"
# 密文 enc:v2:<os|env>:<sha256(key) 前 24 位 hex>:<nonce>.<tag>.<ct>，指纹随密文走
_V2_FINGERPRINT = re.compile(r"^[a-f0-9]{24}$")
_KEYRING_SECRET = re.compile(r"^[A-Za-z0-9_-]{43}$")
# 本次导出用到的 v2 密钥来源（os/env），仅用于结尾提示
_V2_SOURCES_USED: set[str] = set()


class CredentialKeyUnavailable(Exception):
    """enc:v2 凭据在当前用户环境下取不到匹配的密钥（密钥在运行桌面端那位用户的系统密钥库里）。"""


def enc_secret() -> str:
    env = os.environ.get("ZCODE_CREDENTIAL_SECRET")
    if env:
        return env
    platform = {"darwin": "darwin", "win32": "win32"}.get(sys.platform, "linux")
    username = os.environ.get("USER") or os.environ.get("LOGNAME") or "unknown"
    return f"zcode-credential-fallback:{platform}:{HOME}:{username}"


def _b64url(s: str) -> bytes:
    return urlsafe_b64decode(s + "=" * (-len(s) % 4))


def _open(payload: str, key: bytes) -> str:
    """{nonce}.{tag}.{ct}（base64url）→ 明文；AES-256-GCM，无 AAD（桌面端 seal/open 同款）。"""
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    nonce_b, tag_b, ct_b = payload.split(".")
    plain = AESGCM(key).decrypt(_b64url(nonce_b), _b64url(ct_b) + _b64url(tag_b), None)
    return plain.decode("utf-8", "replace")


def decrypt(value: str) -> str:
    """enc:v1: / enc:v2: → 明文；其他值原样返回。

    解不开的 enc:* 一律抛错：旧版这里把不认识的密文原样放行，v4 桌面端升级后整段密文
    被当成 JWT 导出，手机端拿着密文去请求只会得到 401。
    """
    if value.startswith(V1_PREFIX):
        return _open(value[len(V1_PREFIX):], sha256(enc_secret().encode()).digest())
    if value.startswith(V2_PREFIX):
        return _open_v2(value)
    if value.startswith("enc:"):
        raise ValueError(f"未知的凭据加密格式 {value[:8]}…，请更新本脚本")
    return value


def _open_v2(value: str) -> str:
    source, fingerprint, payload = value[len(V2_PREFIX):].split(":", 2)
    if source not in ("os", "env") or not _V2_FINGERPRINT.match(fingerprint):
        raise ValueError("enc:v2 载荷格式异常")
    for key in _v2_keys(source):
        if sha256(key).hexdigest()[:24] == fingerprint:
            _V2_SOURCES_USED.add(source)
            return _open(payload, key)
    raise CredentialKeyUnavailable(
        f"enc:v2（{source}）凭据取不到匹配的密钥——请在运行 ZCode 桌面端的同一用户下执行"
    )


def _v2_keys(source: str) -> Iterator[bytes]:
    if source == "env":
        # 托管密钥：环境变量或文件内容的 SHA-256（文件 32–4096 字节，与桌面端 resolveManagedSecret 一致）
        secret = os.environ.get("ZCODE_CREDENTIAL_SECRET")
        if secret:
            yield sha256(secret.encode()).digest()
        managed = Path(os.environ["ZCODE_CREDENTIAL_SECRET_FILE"]) \
            if os.environ.get("ZCODE_CREDENTIAL_SECRET_FILE") else LIVE_CREDS.parent / "credential-secret"
        try:
            text = managed.read_text(encoding="utf-8")
        except OSError:
            text = ""
        if 32 <= len(text.encode("utf-8")) <= 4096:
            yield sha256(text.encode()).digest()
        return
    yield from _os_keyring_keys(direct_only=True)
    yield from _os_keyring_keys(direct_only=False)


def _keyring_account(creds_path: Path = LIVE_CREDS) -> str:
    """密钥库条目名里的 account：sha256(credentials.json 绝对路径).hex，路径为平台原生分隔符。"""
    return sha256(str(Path(os.path.abspath(creds_path))).encode()).hexdigest()


def _keys_from_stored_secret(secret: str) -> Iterator[bytes]:
    stored = secret.strip()
    if _KEYRING_SECRET.match(stored):
        yield urlsafe_b64decode(stored + "=")


def _os_keyring_keys(direct_only: bool) -> Iterator[bytes]:
    """系统密钥库里的 ZCode 凭据密钥（条目名 = <account>.<service>，只读这一类条目）。"""
    if sys.platform == "win32":
        yield from _windows_keyring_keys(direct_only)
        return
    if sys.platform == "darwin":
        # macOS 钥匙串：security find-generic-password 只输出该项的密码，参数逐个传入、不经 shell
        try:
            out = subprocess.run(
                ["security", "find-generic-password", "-s", KEYRING_SERVICE, "-a", _keyring_account(), "-w"],
                capture_output=True, text=True, check=False,
            )
        except OSError:
            return
    else:
        # Linux Secret Service 的 libsecret 命令行（没装时安静跳过）
        try:
            out = subprocess.run(
                ["secret-tool", "lookup", "service", KEYRING_SERVICE, "username", _keyring_account()],
                capture_output=True, text=True, check=False,
            )
        except OSError:
            return
    if out.returncode == 0:
        yield from _keys_from_stored_secret(out.stdout)


def _windows_keyring_keys(direct_only: bool) -> Iterator[bytes]:
    """Windows 凭据管理器（keyring-rs 同一存法）：先按条目名直读，必要时再枚举同一 service 的条目。"""
    import ctypes
    from ctypes import wintypes

    class CREDENTIALW(ctypes.Structure):
        _fields_ = [
            ("Flags", wintypes.DWORD), ("Type", wintypes.DWORD),
            ("TargetName", wintypes.LPWSTR), ("Comment", wintypes.LPWSTR),
            ("LastWritten", wintypes.FILETIME), ("CredentialBlobSize", wintypes.DWORD),
            ("CredentialBlob", ctypes.POINTER(ctypes.c_ubyte)), ("Persist", wintypes.DWORD),
            ("AttributeCount", wintypes.DWORD), ("Attributes", ctypes.c_void_p),
            ("TargetAlias", wintypes.LPWSTR), ("UserName", wintypes.LPWSTR),
        ]

    cred_ptr = ctypes.POINTER(ctypes.POINTER(CREDENTIALW))  # PCREDENTIALW*（也是返回的条目数组类型）
    cred_ptr_ref = ctypes.POINTER(cred_ptr)  # PCREDENTIALW**（CredEnumerateW 的出参）
    advapi = ctypes.WinDLL("Advapi32.dll", use_last_error=True)
    advapi.CredReadW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, cred_ptr]
    advapi.CredReadW.restype = wintypes.BOOL
    advapi.CredEnumerateW.argtypes = [
        wintypes.LPCWSTR, wintypes.DWORD, ctypes.POINTER(wintypes.DWORD), cred_ptr_ref,
    ]
    advapi.CredEnumerateW.restype = wintypes.BOOL
    advapi.CredFree.argtypes = [ctypes.c_void_p]

    targets = [f"{_keyring_account()}.{KEYRING_SERVICE}"]
    if not direct_only:
        count, creds = wintypes.DWORD(0), cred_ptr()
        if advapi.CredEnumerateW(None, 0, ctypes.byref(count), ctypes.byref(creds)):
            try:
                targets += [
                    creds[i].contents.TargetName for i in range(count.value)
                    if (creds[i].contents.TargetName or "").endswith(f".{KEYRING_SERVICE}")
                ]
            finally:
                advapi.CredFree(creds)
    for target in dict.fromkeys(targets):
        entry = ctypes.POINTER(CREDENTIALW)()
        if not advapi.CredReadW(target, 1, 0, ctypes.byref(entry)):
            continue
        try:
            size = entry.contents.CredentialBlobSize
            blob = bytes(entry.contents.CredentialBlob[i] for i in range(size)) if size else b""
        finally:
            advapi.CredFree(entry)
        # keyring-rs 在 Windows 上以 UTF-16 存放；旧版本用过 UTF-8，两种都试
        for encoding in ("utf-16-le", "utf-8"):
            try:
                yield from _keys_from_stored_secret(blob.decode(encoding))
            except UnicodeDecodeError:
                continue


def looks_like_token(v) -> bool:
    return isinstance(v, str) and len(v.strip()) > 20


def account_name_from_creds(creds: dict) -> str:
    active = decrypt(creds.get("oauth:active_provider", "bigmodel"))
    ui = creds.get(f"oauth:{active}:user_info")
    if isinstance(ui, str):
        try:
            info = json.loads(decrypt(ui))
            name = info.get("displayName") or info.get("username") or info.get("email")
            if name:
                return str(name)
        except Exception:
            pass
    return "当前账号"


def _warn_decrypt(field: str, e: Exception) -> None:
    print(f"  解密失败，已跳过 {field}：{e}", file=sys.stderr)


def extract_from_creds(creds: dict, config: dict | None) -> tuple[list[str], str | None]:
    """从 credentials 快照提取 (coding-plan keys, jwt)。"""
    keys: list[str] = []
    for k, v in creds.items():
        if "coding-plan" in k and k.endswith(":api-key") and isinstance(v, str):
            try:
                plain = decrypt(v)
            except Exception as e:
                _warn_decrypt(k, e)
                continue
            if looks_like_token(plain) and not plain.startswith("enc:") and plain not in keys:
                keys.append(plain)
    if config:
        for pid, p in (config.get("provider") or {}).items():
            if "coding-plan" not in pid:
                continue
            k = (p.get("options") or {}).get("apiKey")
            if looks_like_token(k) and not k.startswith("enc:") and k not in keys:
                keys.append(k)
    jwt = creds.get("zcodejwttoken")
    if isinstance(jwt, str):
        try:
            jwt = decrypt(jwt)
        except Exception as e:
            _warn_decrypt("zcodejwttoken", e)
            jwt = None
    # 兜底：任何仍是 enc:* 的值都绝不导出
    if not looks_like_token(jwt) or jwt.startswith("enc:"):
        jwt = None
    return keys, jwt


def load_team_config() -> dict:
    """quota-extra.json：{"accounts": {"<账号名或id>": {"key":…, "organization_id":…, "project_id":…}}}"""
    path = ZSV_DIR / "quota-extra.json"
    if not path.exists():
        return {}
    try:
        data = json.loads(path.read_text())
        return data.get("accounts") or {}
    except Exception:
        return {}


def build_accounts() -> list[dict]:
    teams = load_team_config()
    out: list[dict] = []

    def emit(name: str, keys: list[str], jwt, ident: str | None):
        if not keys and not jwt:
            return
        team_cfg = teams.get(name) or (teams.get(ident) if ident else None) or {}
        # JWT 兜底优先判断：只有 JWT、没有 coding-plan key 时不能索引 keys[0]
        if jwt and not keys:
            entry = {"n": name, "jwt": jwt}
        else:
            entry = {"n": name, "k": keys[0]}
        org = team_cfg.get("organization_id")
        proj = team_cfg.get("project_id")
        if org:
            entry["team"] = {"org": org, "proj": proj or ""}
        if entry not in out:
            out.append(entry)

    for path in sorted(glob.glob(str(ZSV_DIR / "accounts" / "*.json"))):
        try:
            data = json.loads(Path(path).read_text())
        except Exception as e:
            print(f"  跳过 {os.path.basename(path)}：{e}", file=sys.stderr)
            continue
        keys, jwt = extract_from_creds(data.get("credentials") or {}, data.get("config"))
        emit(data.get("name") or "未命名账号", keys, jwt, data.get("id"))

    have = {a["n"] for a in out}
    if LIVE_CREDS.exists():
        try:
            creds = json.loads(LIVE_CREDS.read_text())
            keys, jwt = extract_from_creds(creds, None)
            name = account_name_from_creds(creds)
            if name not in have:
                emit(name, keys, jwt, None)
        except Exception as e:
            print(f"  读取当前登录凭据失败：{e}", file=sys.stderr)
    return out


def build_payload(accounts: list[dict]) -> dict:
    return {"v": 1, "type": "zcode-remote-accounts", "accounts": accounts}


def fetch_qr_lib() -> str | None:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    cached = CACHE_DIR / "qrcode.js"
    if cached.exists() and cached.stat().st_size > 10000:
        return cached.read_text()
    for url in QR_LIB_URLS:
        parts = urllib.parse.urlparse(url)
        if (parts.scheme, parts.hostname) not in QR_LIB_ALLOWED:
            continue  # 不在白名单内的地址一律不请求
        try:
            with urllib.request.urlopen(url, timeout=10) as r:
                lib = r.read().decode("utf-8")
            cached.write_text(lib)
            return lib
        except Exception:
            continue
    return None


def html_page(payload: dict, accounts: list[dict]) -> str:
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    chunks = [raw] if len(raw) <= PAYLOAD_LIMIT else [
        json.dumps({"v": 1, "type": "zcode-remote-accounts", "accounts": [a]},
                   ensure_ascii=False, separators=(",", ":"))
        for a in accounts
    ]
    lib = fetch_qr_lib()
    lib_block = f"<script>{lib}</script>" if lib else \
        '<script src="https://cdn.jsdelivr.net/npm/qrcode-generator@1.4.4/qrcode.js"></script>'
    cards = ""
    for i, text in enumerate(chunks):
        cards += f"""
  <div class="card"><div id="qr{i}"></div>
  <p class="label">{('全部账号（' + str(len(accounts)) + ' 个）') if len(chunks) == 1 else '账号：' + accounts[i].get('n', '')}</p></div>"""
    return f"""<!doctype html>
<html lang="zh"><meta charset="utf-8">
<title>ZCode Remote 账号二维码</title>
<style>
  body {{ font-family: -apple-system, sans-serif; background: #f6f7f9; text-align: center; padding: 40px 16px; }}
  h1 {{ font-size: 20px; }}
  .card {{ display: inline-block; margin: 16px; background: #fff; border-radius: 16px; padding: 24px;
          box-shadow: 0 1px 4px rgba(0,0,0,.08); }}
  .label {{ color: #5c6068; font-size: 13px; margin: 10px 0 0; }}
  details {{ margin-top: 24px; color: #5c6068; font-size: 12px; text-align: left; max-width: 720px;
           margin-inline: auto; white-space: pre-wrap; word-break: break-all; }}
  .warn {{ color: #b45309; font-size: 13px; }}
</style>
<h1>ZCode Remote · 账号额度二维码</h1>
<p class="warn">二维码内含账号凭据，只给信任的设备扫，用完可关闭页面。</p>
{cards}
<p>打开手机 ZCode Remote → 右上角「账号额度」→「＋」扫码导入</p>
{lib_block}
<script>
const texts = {json.dumps(chunks, ensure_ascii=False)};
// 库默认按单字节编码，中文名会被搅成乱码——切到 UTF-8 编码（库内建支持）
if (qrcode.stringToBytesFuncs && qrcode.stringToBytesFuncs['UTF-8']) {{
  qrcode.stringToBytes = qrcode.stringToBytesFuncs['UTF-8'];
}}
texts.forEach((t, i) => {{
  try {{
    const qr = qrcode(0, 'M'); qr.addData(t); qr.make();
    document.getElementById('qr' + i).innerHTML = qr.createSvgTag({{ cellSize: 5, margin: 2 }});
  }} catch (e) {{
    document.getElementById('qr' + i).textContent = '二维码生成失败：' + e + '，请展开下方文本手动复制粘贴';
  }}
}});
</script>
<details><summary>无法扫码？点开复制这段 JSON，到手机 App「账号额度 → ＋ → 手动添加账号」整段粘进任意一个输入框</summary>
{raw}
</details>
</html>"""


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--no-open", action="store_true", help="只生成文件，不自动打开浏览器")
    args = parser.parse_args()

    try:
        import cryptography  # noqa: F401
    except ImportError:
        print("缺少 cryptography 库：请先运行  pip3 install --user cryptography", file=sys.stderr)
        return 1

    accounts = build_accounts()
    if not accounts:
        print("没有找到任何账号凭据（~/.zcode-switch/accounts/ 与 ~/.zcode/v2/credentials.json 都为空）", file=sys.stderr)
        return 1

    payload = build_payload(accounts)
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    OUT_JSON.write_text(json.dumps(payload, ensure_ascii=False, indent=1))
    OUT_HTML.write_text(html_page(payload, accounts))
    os.chmod(OUT_JSON, 0o600)

    print(f"共导出 {len(accounts)} 个账号：")
    for a in accounts:
        kind = "席位key" if a.get("team") else ("jwt" if a.get("jwt") else "coding-plan key")
        print(f"  · {a['n']}  ({kind})")
    if _V2_SOURCES_USED:
        sources = "/".join(sorted(_V2_SOURCES_USED))
        print(f"\n凭据解密：桌面端 v4 enc:v2（密钥来源 {sources}，仅在本进程内存中使用，不打印不落盘）")
    print(f"\n二维码页面：{OUT_HTML}")
    print(f"JSON（手动粘贴用）：{OUT_JSON}")
    if not args.no_open:
        if sys.platform == "win32":
            os.startfile(str(OUT_HTML))  # 系统默认浏览器（HTML 文件关联）
        elif sys.platform == "darwin":
            subprocess.run(["open", str(OUT_HTML)], check=False)
        else:
            subprocess.run(["xdg-open", str(OUT_HTML)], check=False)
    return 0


if __name__ == "__main__":
    sys.exit(main())
