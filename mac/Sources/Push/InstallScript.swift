import Foundation

/// 电脑端一键安装脚本模板（desktop-hook/install.sh 的 __TOPIC__ 占位副本）。
/// 「复制电脑端安装命令」把模板里的 __TOPIC__ 换成实例主题后整段进剪贴板,
/// 用户粘贴到家里电脑的终端运行——与 Android res/raw/install_hook.sh 同一来源:
/// 改 desktop-hook/install.sh 时两处副本都要同步(与 DetectorJs 三副本同规)。
/// 再生成:python3 读模板,包成 #"""…"""# 原始字符串(定界符须独占一行;多行字面量
/// 会吃掉收尾换行,故 + "\n" 补齐,保证与模板逐字节一致)。
enum InstallScript {
    static let template = #"""
#!/bin/bash
# ZCode 任务结束提醒 hook 安装脚本（在电脑端运行一次）。
# 用法: bash install.sh <ntfy-topic> [加密密钥]
#
# 重要：仅写插件文件不够——ZCode 只加载「已注册 marketplace 且在 enabledPlugins
# 里启用」的插件（否则静默跳过，Stop hook 一次都不会跑）。本脚本补齐全部三件：
#   1. marketplace 源目录 + marketplaces 缓存副本 + known_marketplaces.json 注册
#   2. installed_plugins.json 条目（source "./task-notify"，与本地插件同形状）
#   3. ~/.zcode/cli/config.json 的 plugins.enabledPlugins 启用
# 全程幂等，重复运行无害。
#
# 注意：app 内 res/raw/install_hook.sh 是本文件的模板副本（TOPIC 换成 __TOPIC__），
#       改动请两处同步。
set -e

# HOME 未设或为空时立刻退出：否则下面所有路径都会落到根目录（/.zcode/…），rm -rf 也指向那里
: "${HOME:?未设置 HOME，拒绝安装：所有路径都会落到根目录。请在正常登录的终端里重新运行}"

TOPIC="__TOPIC__"
KEY="__KEY__"
if [ -z "$TOPIC" ] || [ "$TOPIC" = "__TOPIC__" ]; then
  echo "用法: bash install.sh <ntfy-topic> [加密密钥]"
  exit 1
fi
case "$TOPIC" in
  *[!A-Za-z0-9_-]*) echo "topic 只允许字母/数字/-/_（1-64 位）"; exit 1 ;;
esac
if [ -n "$KEY" ] && ! printf '%s' "$KEY" | grep -qE '^[A-Za-z0-9_-]{43}$'; then
  echo "密钥格式不对（应为 43 位 base64url）"; exit 1
fi

SRC="$HOME/.zcode/task-notify-marketplace"
CACHE="$HOME/.zcode/cli/plugins/cache/dev-task-notify-local/task-notify"
MP="$HOME/.zcode/cli/plugins/marketplaces/dev-task-notify-local"

# 凭据文件（topic + 加密密钥）只给本人可读写：umask 先收紧再写，chmod 显式兜底
umask 077
{
  printf '%s\n' "$TOPIC"
  if [ -n "$KEY" ]; then printf '%s\n' "$KEY"; fi
} > "$HOME/.zcode/task-notify.conf"
chmod 600 "$HOME/.zcode/task-notify.conf" 2>/dev/null || true

# ---- 1. marketplace 源目录（稳定路径；脚本内容内联，不依赖本仓库在场）----
mkdir -p "$SRC/task-notify/.zcode-plugin" "$SRC/task-notify/hooks"

cat > "$SRC/marketplace.json" <<'JSON'
{
  "name": "dev-task-notify-local",
  "plugins": [
    {
      "name": "task-notify",
      "source": "./task-notify",
      "version": "0.1.0",
      "description": "任务结束提醒：Stop 事件推送 ntfy 到手机 ZCode Remote"
    }
  ]
}
JSON

cat > "$SRC/task-notify/.zcode-plugin/plugin.json" <<'JSON'
{
  "name": "task-notify",
  "version": "0.1.0",
  "description": "任务结束提醒：Stop 事件推送 ntfy 到手机 ZCode Remote",
  "author": { "name": "zcode-remote" },
  "hooks": "./hooks/hooks.json"
}
JSON

cat > "$SRC/task-notify/hooks/hooks.json" <<'JSON'
{
  "hooks": {
    "Stop": [
      {
        "hooks": [
          {
            "type": "command",
            "command": "python3 \"${CLAUDE_PLUGIN_ROOT}/hooks/task_notify.py\"",
            "timeout": 10
          }
        ]
      }
    ]
  }
}
JSON

cat > "$SRC/task-notify/hooks/task_notify.py" <<'PY'
#!/usr/bin/env python3
"""task-notify: ZCode Stop hook → ntfy 推送。

Stop 事件（一轮任务结束）触发，把通知 POST 到 ntfy.sh 的私有 topic，
手机端 ZCode Remote 内嵌订阅接收并点亮红点。所有异常静默，绝不打断会话。

推送文案：标题 = 主机名 · 项目名；正文 = 任务内容摘要（Stop 事件的
last_assistant_message，兜底读本会话 rollout 流的最后一条模型回复），
取第一条非空行、去 markdown 记号、截 100 字。
失败识别：对摘要同样的开头 1-2 行做行首锚定的失败特征匹配（任务/构建/…失败、
无法完成、Error:/FAILED 等），命中则 ❌ 标签 + 正文加 ❌ 前缀，兜底文案改
「任务执行失败」；识别是启发式的，宁漏勿误报。

配置：~/.zcode/task-notify.conf 0600；第一行 = topic，第二行 = 加密密钥（可选，
      安装脚本写入）；环境变量 ZCODE_TASK_NOTIFY_TOPIC / ZCODE_TASK_NOTIFY_KEY 优先。
安全模型：topic 是公共服上唯一的路由标识，知道即可订阅与投递；加密密钥与 topic
      相互独立——内容端到端加密后才出电脑，知道 topic 只见密文；信封带认证标签，
      不知道密钥无法伪造能通过手机端校验的推送。配置了密钥绝不降级明文。
限流：默认 60s 内只推一条（过滤交互式连续短回复），ZCODE_TASK_NOTIFY_MIN_GAP 覆盖（0=关闭）。
测试：python3 task_notify.py --test        成功样式
      python3 task_notify.py --test-fail   失败样式
"""
import base64
import hashlib
import hmac
import http.client
import json
import os
import re
import secrets
import socket
import sys
import time
from pathlib import Path

# 规范化为绝对路径并解析符号链接，防配置/状态文件被符号链接劫持
CONF = os.path.realpath(os.path.expanduser("~/.zcode/task-notify.conf"))
STATE = Path(os.path.realpath(os.path.expanduser("~/.zcode/task-notify.state")))
SUMMARY_MAX = 100  # 推送正文截断长度

# 发布目标固定为公共服务：协议 https、主机/路径写死为常量，不读环境/配置里的 URL，
# 从根上排除「配置被改成内网地址」这类 SSRF 面。
NTFY_HOST = "ntfy.sh"
NTFY_PUBLISH_PATH = "/"

# ---- 端到端加密（与手机端 NtfyCrypto.kt / NtfyCrypto.swift 逐位对齐）----
_PREFIX = "zce1:"
_VERSION = b"zce1"
_LABEL_ENC = b"zcode-ntfy-v1-enc"
_LABEL_MAC = b"zcode-ntfy-v1-mac"
_KEY_BYTES = 32
_NONCE_BYTES = 16
_TAG_BYTES = 16
_MAX_PLAINTEXT = 4096

# 失败特征：行首锚定，避免「修复了测试失败的问题」这类成功回顾误报；
# 失败词后紧跟「的问题/情况/原因」等回顾性宾语也不算。主语与失败词之间
# 的填充不含句读标点，「任务完成。附：上次失败…」这类跨句拼接不会命中。
FAIL_LINE_RES = [
    re.compile(
        r"^(?:任务|执行|构建|编译|测试|运行|部署|发布|命令|操作|验证|检查|安装|卸载"
        r"|推送|请求|调用|上传|下载)"
        r"[^。！？；，,\n]{0,8}?"
        r"(?:失败|出错|报错|未完成|无法完成|未能完成|未通过|不通过|中止|中断|异常终止|超时)"
        r"(?!\s*的?(?:问题|情况|原因|风险|告警|提示))"
    ),
    re.compile(r"^(?:失败|出错|报错|超时)(?!\s*的?(?:问题|情况|原因|风险|告警|提示))"),
    re.compile(r"^(?:无法|未能)(?:完成|实现|继续|执行|定位|找到|创建|打开|读取|写入)"),
    re.compile(r"^(?:出了|出现)(?:点)?(?:问题|错误|异常)|^遇到(?:了)?(?:错误|异常|问题)"),
    re.compile(r"^(?:error|failed|fatal|exception|traceback)\b", re.IGNORECASE),
]


def read_topic():
    env = os.environ.get("ZCODE_TASK_NOTIFY_TOPIC", "").strip()
    if env:
        return env
    try:
        with open(CONF, encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line and not line.startswith("#"):
                    return line
    except OSError:
        pass
    return None


def read_key():
    """加密密钥：环境变量优先，否则 conf 第二个非注释行（旧配置无此行 = 明文模式）。"""
    env = os.environ.get("ZCODE_TASK_NOTIFY_KEY", "").strip()
    if env:
        return env
    try:
        with open(CONF, encoding="utf-8") as f:
            lines = [ln.strip() for ln in f if ln.strip() and not ln.strip().startswith("#")]
        return lines[1] if len(lines) >= 2 else None
    except OSError:
        pass
    return None


def _b64url_decode(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def _mac_input(topic, nonce, ct):
    return _VERSION + topic + b"\x00" + nonce + ct


def _xor_keystream(enc_key, nonce, data):
    """CTR 式 HMAC-SHA256 密钥流异或（块 i = HMAC(encKey, nonce+u32be(i))）。"""
    out = bytearray(data)
    counter = 0
    offset = 0
    while offset < len(out):
        ks = _hmac(enc_key, nonce + counter.to_bytes(4, "big"))
        n = min(len(ks), len(out) - offset)
        for i in range(n):
            out[offset + i] ^= ks[i]
        offset += n
        counter += 1
    return bytes(out)


def _hmac(key, data):
    return hmac.new(key, data, hashlib.sha256).digest()


def encrypt_envelope(key_b64, topic, plaintext):
    """信封 = zce1 前缀 + base64url(nonce 密文 认证标签)；先加密后认证，topic 参与认证。"""
    try:
        key = _b64url_decode(key_b64)
        if len(key) != _KEY_BYTES or not plaintext or len(plaintext) > _MAX_PLAINTEXT:
            return None
        nonce = secrets.token_bytes(_NONCE_BYTES)
        enc_key = _hmac(key, _LABEL_ENC)
        ct = _xor_keystream(enc_key, nonce, plaintext)
        tag = _hmac(_hmac(key, _LABEL_MAC), _mac_input(topic.encode("utf-8"), nonce, ct))
        raw = nonce + ct + tag[:_TAG_BYTES]
        return _PREFIX + base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")
    except Exception:
        return None


def decrypt_envelope(key_b64, topic, envelope):
    """校验并解密信封；签名不符或格式异常返回 None（测试与跨端对齐用）。"""
    try:
        key = _b64url_decode(key_b64)
        if len(key) != _KEY_BYTES or not envelope.startswith(_PREFIX):
            return None
        raw = _b64url_decode(envelope[len(_PREFIX):])
        if len(raw) <= _NONCE_BYTES + _TAG_BYTES:
            return None
        nonce = raw[:_NONCE_BYTES]
        tag = raw[-_TAG_BYTES:]
        ct = raw[_NONCE_BYTES:-_TAG_BYTES]
        if len(ct) > _MAX_PLAINTEXT:
            return None
        mac_key = _hmac(key, _LABEL_MAC)
        expect = _hmac(mac_key, _mac_input(topic.encode("utf-8"), nonce, ct))[:_TAG_BYTES]
        if not hmac.compare_digest(expect, tag):
            return None
        enc_key = _hmac(key, _LABEL_ENC)
        return _xor_keystream(enc_key, nonce, ct)
    except Exception:
        return None


def under_rate_limit(min_gap):
    if min_gap <= 0:
        return False
    try:
        last = float(Path(STATE).read_text(encoding="utf-8").strip())
        if time.time() - last < min_gap:
            return True
    except (OSError, ValueError):
        pass
    return False


def mark_pushed():
    try:
        Path(STATE).write_text(str(time.time()), encoding="utf-8")
    except OSError:
        pass


def clean_lines(text):
    """逐行去 markdown 记号，返回非空行；摘要与失败识别共用。"""
    lines = []
    for ln in text.splitlines():
        ln = ln.strip().lstrip("#").strip()
        ln = ln.replace("**", "").replace("__", "").replace("`", "")
        ln = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", ln)
        ln = re.sub(r"\s+", " ", ln).strip()
        ln = ln.lstrip("-* ").strip()
        if not ln or ln.startswith(("•",)):
            continue
        lines.append(ln)
    return lines


def looks_failed(lines):
    """失败识别：只看消息开头 1-2 行——推送摘要同样取自这里，❌ 与推送正文永不矛盾。"""
    return any(rx.search(ln) for ln in lines[:2] for rx in FAIL_LINE_RES)


def summarize(lines):
    """任务内容摘要：首段太短（纯「## 完成」式标题）才拼下一段。"""
    parts = []
    for ln in lines:
        parts.append(ln)
        if len(parts[0]) >= 15 or len(parts) >= 2:
            break
    summary = ":".join(parts)
    if len(summary) > SUMMARY_MAX:
        summary = summary[:SUMMARY_MAX].rstrip() + "…"
    return summary or None


def last_rollout_text(session_id):
    """rollout 兜底：本会话 rollout 文件里最后一条模型文本回复。

    会话 id 先经白名单校验（只允许字母/数字/_/-，天然排除路径分隔符与点点），
    再仅用于和目录枚举出的文件名做精确相等比较；实际打开的路径经规范化 +
    目录包含校验后才使用——不可信字符串全程不参与任何路径表达式。
    任何异常返回空，由调用方退回默认文案。
    """
    if not re.fullmatch(r"[A-Za-z0-9_-]+", session_id):
        return ""
    if "/" in session_id or "\\" in session_id or ".." in session_id:
        return ""
    target = "model-io-sess_" + session_id + ".jsonl"  # 仅用于名字相等比较
    roll_dir = os.path.join(os.path.expanduser("~"), ".zcode", "cli", "rollout")
    base_real = os.path.realpath(roll_dir)
    try:
        real = None
        with os.scandir(roll_dir) as entries:
            for entry in entries:
                if entry.name == target:
                    real = os.path.realpath(entry.path)
                    break
        if real is None or os.path.commonpath([real, base_real]) != base_real:
            return ""
        with open(real, "rb") as f:
            f.seek(0, os.SEEK_END)
            size = f.tell()
            f.seek(max(0, size - 512 * 1024))
            tail = f.read()
        for raw in reversed(tail.splitlines()):
            line = raw.strip()
            if not line or not line.startswith(b"{"):
                continue
            try:
                rec = json.loads(line)
            except ValueError:
                continue  # 截断的大行，跳过
            text = str((rec.get("response") or {}).get("text") or "").strip()
            if text:
                return text
    except (OSError, ValueError):
        pass
    return ""


def publish(body):
    """固定 https + 固定主机发布；主机/路径写死为常量并显式断言，无动态 URL。"""
    if NTFY_HOST != "ntfy.sh" or NTFY_PUBLISH_PATH != "/":
        return
    try:
        conn = http.client.HTTPSConnection(NTFY_HOST, timeout=5)
        try:
            conn.request("POST", NTFY_PUBLISH_PATH, body=body,
                         headers={"Content-Type": "application/json"})
            resp = conn.getresponse()
            resp.read()
        finally:
            conn.close()
    except Exception:
        pass


def main():
    failed = False
    if "--test" in sys.argv or "--test-fail" in sys.argv:
        project = "测试推送"
        summary = "推送文案验证：标题=电脑·项目，正文=任务内容摘要。"
        failed = "--test-fail" in sys.argv
    else:
        try:
            data = json.load(sys.stdin)
        except Exception:
            data = {}
        cwd = (data.get("cwd") or "").rstrip("/")
        project = os.path.basename(cwd) if cwd else ""
        text = str(data.get("last_assistant_message") or "").strip()
        if not text:
            text = last_rollout_text(str(data.get("session_id") or ""))
        lines = clean_lines(text)
        failed = looks_failed(lines)
        summary = summarize(lines)
    topic = read_topic()
    if not topic or under_rate_limit(min_gap()):
        return
    key = read_key()
    if key is not None and not re.fullmatch(r"[A-Za-z0-9_-]{43}", key):
        return  # 密钥格式不对：宁可不发，也不降级明文
    host = socket.gethostname()
    if host.endswith(".local"):
        host = host[:-len(".local")]
    title = f"{host} · {project}" if project else host
    suffix = ('（' + project + '）') if project else ''
    if failed:
        message = f"❌ {summary}" if summary else f"任务执行失败{suffix}"
        tags = ["x"]
    else:
        message = summary or f"任务执行完毕{suffix}"
        tags = ["white_check_mark"]
    if key:
        # 加密模式：业务内容整体进密文；ntfy 侧 title 固定、不带 tags（避免元数据泄露）。
        payload = json.dumps(
            {"v": 1, "t": title[:120], "m": message[:200], "f": 1 if failed else 0},
            ensure_ascii=False,
        ).encode("utf-8")
        envelope = encrypt_envelope(key, topic, payload)
        if envelope is None:
            return  # 加密失败：静默放弃，不降级明文
        push_title = "zcode"
        push_message = envelope
        push_tags = []
    else:
        # 旧配置（无密钥）：沿用明文推送，手机端不再透传原文显示
        push_title = title
        push_message = message
        push_tags = tags
    body = json.dumps({
        "topic": topic,
        "title": push_title,
        "message": push_message,
        "tags": push_tags,
    }).encode("utf-8")
    publish(body)
    mark_pushed()


def min_gap():
    raw = os.environ.get("ZCODE_TASK_NOTIFY_MIN_GAP", "60").strip()
    try:
        return max(0.0, float(raw))
    except ValueError:
        return 60.0


if __name__ == "__main__":
    try:
        main()
    except Exception:
        pass
    sys.exit(0)
PY

# ---- 2. 缓存副本：installPath 与 marketplaces 缓存 ----
rm -rf "$HOME/.zcode/cli/plugins/cache/dev-task-notify-local" "$MP"
mkdir -p "$(dirname "$CACHE")" "$(dirname "$MP")"
cp -R "$SRC/task-notify" "$CACHE"
cp -R "$SRC" "$MP"

# ---- 3. 三处 JSON 注册（marketplace / 安装表 / 启用开关）----
python3 - "$SRC" "$CACHE" <<'PY'
import datetime, json, os, sys, uuid
from pathlib import Path

src, cache = sys.argv[1], sys.argv[2]
home = os.path.expanduser("~")
now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000Z")
txn = str(uuid.uuid4())
pid = "task-notify@dev-task-notify-local"


def load(path):
    # ZCode 桌面端读写这些文件一律 UTF-8；Windows 上 open() 默认跟随系统代码页，必须显式指定，
    # 否则含中文的配置会解码失败，或被按 GBK 写回去把文件写坏
    return json.loads(Path(path).read_text(encoding="utf-8"))


def save(path, data):
    # 先写临时文件再原子替换：中途出错不会留下被截断的半个 JSON（桌面端会因此读不出插件配置）
    tmp = Path(path + ".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    if os.path.exists(path):
        # 沿用原文件的权限位（脚本前面 umask 077，新建的临时文件默认是 0600）
        os.chmod(tmp, os.stat(path).st_mode & 0o777)
    os.replace(tmp, path)


p = home + "/.zcode/cli/plugins/known_marketplaces.json"
d = load(p)
d["marketplaces"] = [m for m in d.get("marketplaces", []) if m.get("id") != "dev-task-notify-local"]
d["marketplaces"].append({
    "id": "dev-task-notify-local",
    "source": {"source": "directory", "path": src},
    "name": "dev-task-notify-local",
    "description": "task-notify：ZCode 任务结束推送到手机 ZCode Remote",
    "addedAt": now, "lastUpdated": now, "pluginCount": 1, "cacheTransactionId": txn,
})
save(p, d)

p = home + "/.zcode/cli/plugins/installed_plugins.json"
d = load(p)
d["plugins"] = [x for x in d.get("plugins", []) if x.get("id") != pid]
d["plugins"].append({
    "id": pid, "name": "task-notify", "marketplace": "dev-task-notify-local",
    "version": "0.1.0", "installPath": cache,
    "installedAt": now, "updatedAt": now, "scope": "user",
    "source": "./task-notify", "cacheTransactionId": txn,
})
save(p, d)

p = home + "/.zcode/cli/config.json"
d = load(p)
d.setdefault("plugins", {}).setdefault("enabledPlugins", {})[pid] = True
save(p, d)
print("插件已注册并启用:", pid)
PY

echo "安装完成。重启 ZCode 桌面端后生效（必须重启，插件在启动时加载）。"
echo "立即验证推送: python3 \"$SRC/task-notify/hooks/task_notify.py\" --test"
"""# + "\n"
}
