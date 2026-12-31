# 电脑端 ZCode 设置指南

把 ZCode Remote 发给别人用时，对方的电脑需要做什么。手机侧只装 APK 即可，本文只讲电脑端。

## 前提

- 电脑端 **ZCode 桌面版 v4.2+**（「远程访问」内置于该版本）。v4 的入口是 `https://zcode.z.ai/remote/v4?…`；
  v3 时代的链接（带 `hash`/`t` 参数，或 `/remote/<id>`、`/remote/v3` 路径）线上已 404——电脑端升级后
  请在「远程访问」重新生成二维码，手机 App 里旧实例会提示「链接已失效」并可就地扫码重新绑定
- 能正常登录 ZCode

## 基础功能：什么都不用调

扫码绑定、远程操控、**任务结束小红点（页面检测通道）** 都是开箱即用的——对方只需：

1. 打开电脑端 ZCode → 「远程访问」；
2. 用 ZCode Remote 扫屏幕上的二维码。

App 自动识别、保存、连接。电脑端不装任何东西。

**手机第一次打开要先登录**（v4 起）：页面会要求用**与电脑端相同的账号**登录 ZCode。

- 登录页选 **China** → 跳到 `zchat.z.ai`，用手机号验证码或密码登录，全程在 App 内完成；
- 选 **Global** → 跳到 `chat.z.ai`，用邮箱登录可以在 App 内完成；**Google / Github 登录不行**——
  它们要跳到第三方授权页，App 只放行 ZCode 自家域名（防仿冒登录），转系统浏览器后登录态不会同步回
  App。电脑端是用 Google / Github 登录的，请先在门禁页改用同账号的手机号/邮箱登录。

登录态保存在该实例的 WebView 里，之后不用重复登录。

## 可选：锁屏也能收到的任务结束推送（ntfy 通道）

页面检测依赖 App 进程存活：锁屏久了、进程被系统杀了，红点/通知就不会来。想要**任何时刻**
都能收到，电脑端装一个 `task-notify` 插件（ZCode 的 Stop hook，任务结束时推送到手机）。

推送文案 = **「电脑名 · 项目名」+ 任务内容摘要**（取自任务收尾回复的首行，截 100 字），
一眼知道是哪台电脑、做完的是什么事。默认配置下内容**端到端加密**后才发往 ntfy.sh：
公共服与知道 topic 的第三方只能看到密文和大致时刻，也**无法伪造**能通过手机端校验的
推送（详见下方隐私条）。

### 安装（每台电脑一次，约一分钟）

最省事的方式：把 README「通道二」里的 **Agent 安装提示词**整段复制，发给那台电脑上的
ZCode（其余由 agent 代劳；注意安装命令含加密密钥，经聊天转交等于让该会话知晓密钥，
介意请走下面的手动方式）。

手动方式：

1. **手机**：ZCode Remote → 长按该实例（或编辑）→ 「生成」得到私有 topic 与配套
   加密密钥 → 点「复制电脑端安装命令」（含两者，请当作密码保管）；
2. **电脑**：把命令粘贴进终端，回车。脚本做的事：
   - 写入插件到 `~/.zcode/cli/plugins/cache/dev-task-notify-local/task-notify/`
     （含 Stop hook，源码见本仓库 `desktop-hook/`）；
   - 把 topic 与加密密钥写进 `~/.zcode/task-notify.conf`（权限 0600，仅本人可读写）；
   - 在 `known_marketplaces.json` / `installed_plugins.json` 注册市场与插件，并在
     `config.json` 里启用（三处都按 UTF-8 原子写入，中途失败不会留下写坏的配置；
     幂等，重复运行无害）；
3. **重启电脑端 ZCode 桌面端**——插件在启动时加载，不重启不生效；
4. **验证**：终端运行
   ```bash
   python3 ~/.zcode/cli/plugins/cache/dev-task-notify-local/task-notify/hooks/task_notify.py --test
   ```
   手机应立刻收到「电脑名 · 测试推送」标题的推送（加密通道由手机端解密显示；
   用 curl 查 ntfy.sh 只能看到密文属正常现象）。

不用手机复制命令也行：克隆本仓库后 `bash desktop-hook/install.sh <你的topic> <加密密钥>`
（密钥留空则退回旧版明文模式，手机端只显示固定提醒文案）。

### 它改了什么 / 怎么卸载

不改 ZCode 本体，只加了一个用户级插件 + 一个 topic 配置文件。卸载：

```bash
rm -rf ~/.zcode/cli/plugins/cache/dev-task-notify-local \
       ~/.zcode/task-notify.conf ~/.zcode/task-notify.state
python3 - <<'EOF'
import json, os
p = os.path.expanduser("~/.zcode/cli/plugins/installed_plugins.json")
d = json.load(open(p))
d["plugins"] = [x for x in d["plugins"] if x.get("id") != "task-notify@dev-task-notify-local"]
json.dump(d, open(p, "w"), ensure_ascii=False, indent=1)
EOF
```

然后重启 ZCode 桌面端。

### 常见问题

- **装完没反应？** 九成是没重启 ZCode 桌面端。
- **Windows 上重启后 ZCode 报配置解析失败，或配置里的中文乱了？** 旧版安装命令在没开
  Python UTF-8 模式（`PYTHONUTF8`）的中文 Windows 上会按 GBK 读写这几个 JSON。在手机上
  重新「复制电脑端安装命令」（现已显式按 UTF-8 读写）再运行一次即可；若重跑时报
  `UnicodeDecodeError`，说明有一个文件已被旧脚本按 GBK 写坏：用编辑器（如 VS Code）
  「通过编码重新打开 → GBK」再「通过编码保存 → UTF-8」转回来，然后重跑。
- **收到的频率？** hook 默认 60 秒限流（交互式连续短回复只推一条，避免轰炸）；
  环境变量 `ZCODE_TASK_NOTIFY_MIN_GAP=0` 可关闭限流。
- **隐私？** 推送经公共服务 ntfy.sh 中转（免费、无需注册）。默认配置下内容**端到端
  加密**：公共服与知道 topic 的第三方只能看到密文和大致时刻，看不到主机名/项目名/
  摘要，也无法伪造能通过手机端校验的「任务完成」通知（手机端只认带合法认证标签的
  密文信封，伪造/篡改/明文一律静默丢弃）。保密与防伪造靠的是与 topic 相互独立的
  加密密钥——topic 和密钥都请像密码一样保管，勿外传。旧版未加密配置仍可用，但手机端
  不再透传其原文（只显示固定提醒文案），在手机上点「生成」并重装插件即升级加密通道。
- **公司网络封了 ntfy.sh？** 该通道不可用，但基础功能（走 `zcode.z.ai` 中继）不受影响；
  页面检测通道照常工作。
- **iOS？** 推送通道未实现（APNs 需付费开发者账号），iPhone 上只有页面检测通道。

## 可选：手机上看各账号额度

App 的「账号额度」页直接调智谱官方接口查额度，**不经过电脑**——唯一要做的就是把
各账号的查询凭据（coding-plan API Key，长期有效；没有 Key 的账号用登录 JWT 兜底）弄到手机上。电脑端运行：

```bash
python3 scripts/quota-qr.py     # 依赖：pip3 install --user cryptography
```

> 桌面端 **v4 起**凭据改为 `enc:v2` 加密，密钥在**系统密钥库**里（Windows 凭据管理器 / macOS 钥匙串 /
> Linux Secret Service）。脚本会自动从本机密钥库取用（只在内存里用，不打印不落盘），所以必须在
> **运行 ZCode 桌面端的同一用户**下执行；换台电脑或换个用户跑脚本会提示「取不到匹配的密钥」，
> 并且**不会**把解不开的密文导出。

脚本会：

1. 读取 zcode-switch 账号库 `~/.zcode-switch/accounts/*.json`（没装 zsv 则用当前登录的
   `~/.zcode/v2/credentials.json` 兜底），本地解密 `enc:v1` / `enc:v2` 凭据，抽出每个账号的
   coding-plan Key（没有 Key 的账号用 JWT 兜底）；
2. 顺带读 `~/.zcode-switch/quota-extra.json`，企业席位账号自动带上组织/项目 ID；
3. 生成二维码页面并在浏览器打开 —— 手机 App →「账号额度」→「＋」扫码导入。

无法扫码时，点开页面底部「无法扫码？」复制那段 JSON，到 App「账号额度 → ＋ → **手动添加账号**」，
把**整段 JSON 粘进任意一个输入框**再保存，App 会按导入处理（也可以只填单个 API Key）。

注意：二维码与 JSON 里是明文凭据，等于账号额度查询权（查不到你的对话内容），
用完关闭页面即可；不要截图外发。
