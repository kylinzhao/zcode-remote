# ZCode Remote — Android / iOS / macOS 客户端

一个可直接安装的客户端：内嵌 WebView 打开电脑端 ZCode 的「远程访问」页面，
并支持管理多个实例 —— 家里电脑、公司电脑各一个，一键切换。

- **Android**：见下文「安装」「从源码构建」，APK 在 Release 页直接下载；
- **iOS / iPadOS**：见文末「iOS 版」，应用内扫码 + 多实例，iPad 以桌面形态（PC 形式）加载；
- **macOS**：见文末「macOS 版」，在公司 Mac 上遥控家里电脑的 ZCode——纯 swiftc 构建，
  无需 Xcode，无需开发者账号。

**工作原理**：ZCode 桌面端（**v4.2+**，v3.14–3.18 未随 v4 验证）内置「远程访问」，会生成一个经
`zcode.z.ai` 云中继的扫码网址（v4 格式：`https://zcode.z.ai/remote/v4?sid=…&mid=…&name=…&app_version=…`）。
手机打开该网址即可在浏览器里操控那台电脑上的 ZCode；**v4 起手机端首次打开需在页面内登录与电脑端
相同的 ZCode 账号**（OAuth，登录态保存在该实例的 WebView 中，无需重复登录）。登录门禁里 China 区
（手机号/密码）与 Global 区的邮箱登录全程在 App 内完成；Global 区的 Google / Github 社交登录需要跳到
第三方授权页，App 只放行 ZCode 自家域，转系统浏览器后登录态不会同步回 App——请改用手机号或邮箱登录。
旧版链接（带 `hash`/`t` 参数，或 `/remote/<id>`、`/remote/v3` 路径）线上已 404：编辑实例时 App 会识别
并提示重新生成，打开旧实例遇到 404 也能就地「扫码重新绑定」。本客户端把这个「网址」变成一个可管理的
**实例**：安全存储、一键打开、随时切换，并补充了深链接接入、屏幕常亮、中文错误页等体验。

```
手机 App（WebView 壳） ──HTTPS──> zcode.z.ai 云中继 <──> 电脑端 ZCode 桌面应用
                                       ↑ 不需要 VPN / 端口转发 / 自签证书
```

## 安装

1. 把 `dist/ZCodeRemote-v1.9.1-release.apk` 传到手机（微信文件传输助手 / AirAndroid / 数据线均可）；
2. 点击安装（需允许「安装未知来源应用」）；
3. 打开 ZCode Remote，点右上角「＋」添加第一台电脑。

要求：Android 8.0（API 26）及以上。`dist/` 里同时保留着旧版本（v1.6.0、v1.9.0）。
注意：本分支的发布包用分支维护者自己的密钥签名（`CN=ZCode Remote, O=cafeemand`），
与上游 v1.9.0 及更早版本的签名不同——手机上装过旧版时无法覆盖安装，需先卸载再装
（实例与账号数据会清空，重新扫码即可）。macOS 的 `.dmg` 需在 Mac 上构建，`dist/` 里
仍是上游的 v1.9.0。

**发给别人用？** 电脑端基本零配置（扫码即用）；可选的任务结束推送通道需要在那台电脑跑一条
安装命令，见 [docs/desktop-setup.md](docs/desktop-setup.md)。

## 添加实例（每台电脑做一次）

1. 在**电脑端 ZCode** 打开「远程访问」，屏幕上会出现绑定二维码；
2. 手机打开 ZCode Remote，点右上角「＋」，**对准电脑屏幕扫码**即可——
   App 会自动识别链接、按电脑名命名实例并保存、直接打开该电脑的远程页面；
   （同一链接重复扫描不会产生重复实例）
3. 没法扫码时，扫码页底部有「手动粘贴链接」兜底；也可以扫后在浏览器打开再
   「分享 → 添加到 ZCode Remote」，或系统弹出「打开方式」时直接选 ZCode Remote；
4. 只接受 `https://` 链接；网址内含凭证，粘贴前留意来源。

之后在列表里点击实例即可打开对应电脑；远程链接失效（电脑端重启/重新生成）时，
长按实例 → 编辑 → **扫码重新绑定**，扫电脑端新二维码即可换链接，
实例名称、任务提醒等设置原样保留（不会像重新添加那样另存一个实例）。

## 两台电脑的注意事项

- **家里电脑**：ZCode 桌面应用保持运行、远程访问开启即可；手机在任何网络下都能连
  （走云中继，不依赖同一 WiFi）。
- **公司电脑**：同上。若公司网络限制访问 `zcode.z.ai`，需确认电脑端能连上 ZCode 云服务；
  手机侧无特殊要求。
- 实例的网址含设备会话标识（v4 起连接还需登录同一 ZCode 账号），只保存在手机 App 私有目录中，
  请勿把链接发给他人——拿到链接且登录了同一账号的人可以操控你的 ZCode。

## 功能

- 多实例管理：列表展示（主机名 · 最近打开时间）、长按菜单编辑/删除/复制链接
- **页面状态保持 / 冷启动直达**：回前台回到退出前所在页面；冷启动（含后台被系统
  回收后再打开）直接进入上一次使用的电脑页面，不必再选一次主机。
  细节见 wayfinder/tickets/T12-page-state-restore.md
- **应用内扫码绑定**：点「＋」直接扫电脑端二维码，识别后自动保存并打开（zxing core 解码，
  相机权限仅用于扫码）；扫码页带手电筒与「手动粘贴链接」兜底
- **编辑实例支持扫码重新绑定**：链接失效时长按 → 编辑 → 扫码换新链接，
  名称、任务提醒设置保持不变（双端一致；扫到已绑定其他实例的链接会直接打开那个实例）
- 深链接接入：`zcode.z.ai/remote/*` 的链接可直接选择本应用打开；支持系统分享接收
- WebView：JavaScript/DOM 存储、缩放、返回键映射网页历史、外部链接（mailto/tel 等）交给系统
- 打开实例时可开启「保持屏幕常亮」（盯长时间任务时有用）
- **任务结束提醒（双通道）**：任务跑完时，列表里对应实例点亮小红点，并发一条系统通知
  （桌面图标角标即来自通知）；打开该实例即消化。通道一「页面检测」零配置开箱即用；
  通道二「ntfy 推送」锁屏/进程被杀也能收到，见下文「任务结束提醒」。
  失败/中断不静默：任务失败的推送带 ❌ 标记；执行中连接断开单独发「任务异常中断」提醒
- **账号额度**：多个 GLM Coding Plan 账号的 5 小时/每周额度、套餐等级、到期时间、重置卡
  余量一屏总览（参考 zcode-switch 的额度能力做了移动端版）；手机直连官方接口查询，
  不需要电脑在线。凭据用电脑端导出脚本生成的二维码扫码导入（也支持手动粘贴），
  见下文「账号额度」。
- 深色模式跟随系统；加载进度条；断网/证书异常时显示中文错误页并可一键重试

## 账号额度

手机上总览多个 ZCode/Coding Plan 账号的额度：每账号一张卡片（套餐徽章 Max/Pro/Lite、
「每 5 小时」「每周」额度条、用量/总量、重置时间、重置卡余量、套餐到期时间），
额度 ≥75% 变琥珀色、≥90% 变红色。查询走智谱官方接口（coding-plan API Key，
双域名自动回退 + JWT 兜底），**手机直连、不经过电脑**；点右上角 ↻ 全部刷新，
打开页面时未刷新过的账号会自动查一次。

**导入凭据（推荐扫码）**：在电脑端运行导出脚本（读取 `~/.zcode-switch/accounts/` 账号库，
没有则用当前登录的 `~/.zcode/v2/credentials.json` 兜底；自动解密 `enc:v1` 与桌面端 v4 的 `enc:v2`
凭据——v2 密钥取自本机系统密钥库，所以脚本要在**运行 ZCode 桌面端的同一用户**下执行；
自动带上 `quota-extra.json` 里的企业席位配置），生成二维码页面后用手机扫码：

```bash
python3 scripts/quota-qr.py        # 生成并打开二维码页面（依赖：pip3 install --user cryptography）
```

手机 App → 主页右上角「📊」→「＋」扫码导入。无法扫码时同一页面里有 JSON 文本可复制，
到「＋」→「手动添加账号」把**整段 JSON 粘进任意一个输入框**即可导入（也可以只填单个 API Key；
单个输入框最多 64 KB，再大只可能是误粘贴）。

安全：凭据（API Key/JWT）只保存在手机应用私有目录，与实例链接同一安全模型，请勿外传；
二维码页面用完即关。

## 任务结束提醒

### 通道一：页面检测（默认，零配置）

打开实例页面时，App 向远程页注入一段检测脚本（`WebActivity` / `WebScreen`）：统计页面
WebSocket 的**流量形态**——任务流式执行时收包字节持续高位，结束后回落到只剩心跳（约 10s
一次）——「持续高位 → 回落」即判定任务结束。不解析 ZCode 中继协议本身，远程页升级大概率
不影响检测；判定完成时若你不在该页面（页面不可见），才点亮红点并提醒，正在盯着看则不打扰。

**异常中断**：任务执行中若与电脑的连接断开（3 秒内没有自动重连），且你不在页面上，
会单独发一条「任务异常中断」提醒——正常收尾不会有断连，执行中掉线即异常（电脑关机、
网络切换、中继重启等）；任务最终是成是败，打开页面确认。

边界：检测依赖 App 进程存活、页面 WebView 存活。Android 上切到后台一般仍有效（进程被系统
杀死后失效）；iOS 上退到后台 WebView 会暂停脚本，回前台后恢复检测。

### 通道二：ntfy 推送（可选，锁屏/进程被杀也能收到）

电脑端装一个 task-notify 插件（Stop hook，任务结束时推 ntfy.sh），手机端 App 内嵌订阅
（macOS 版为进程常驻订阅，同一机制）。
推送文案 =「电脑名 · 项目名」+ 任务内容摘要（任务收尾回复的首行，截 100 字）。
失败识别：摘要开头命中失败特征（「任务/构建/测试…失败」「无法完成」「Error:」等）时，
标签换 ❌、正文加 ❌ 前缀，兜底文案「任务执行失败」。识别是启发式的，宁漏勿误报；
安装后可用 `--test-fail` 预览失败样式推送。

1. 编辑实例 → 点「生成」得到私有 topic 与配套的**端到端加密密钥**（topic 只做路由；
   内容保密与防伪造靠密钥——知道 topic 的人只能看到密文，也无法伪造能通过校验的推送）；
2. 电脑端安装（二选一）：
   - **手动（推荐，最安全）**：点「复制电脑端安装命令」（含 topic 与加密密钥，请当作
     密码保管，不要粘贴到聊天/工单等他人可见的地方），到**这台电脑**的终端粘贴运行
     （需要 `bash` 与 `python3`；脚本幂等，重复运行无害，注册信息按 UTF-8 原子写入、
     中途失败不会留下写坏的配置；安装后凭据文件 `~/.zcode/task-notify.conf` 权限为 0600）；
   - **让电脑端 Agent 代劳**：把下面的提示词发给那台电脑上的 ZCode——注意安装命令
     含加密密钥，经聊天转交等于让该会话知晓密钥，介意请走上面的手动方式：

     ```text
     请帮我在这台电脑上安装 ZCode 的「任务结束推送」插件 task-notify。装好后，我手机上的 ZCode Remote 应用能在任何时刻（包括锁屏）收到任务结束提醒。

     步骤：
     1. 获取安装脚本：git clone --depth 1 https://github.com/kylinzhao/zcode-remote /tmp/zcode-remote（目录已存在则 git -C /tmp/zcode-remote pull）；git 不可用时改为下载 https://raw.githubusercontent.com/kylinzhao/zcode-remote/main/desktop-hook/install.sh 保存为 /tmp/install.sh。
     2. 运行安装：bash /tmp/zcode-remote/desktop-hook/install.sh <topic> [加密密钥]（用 /tmp/install.sh 时相应替换路径）。topic 与加密密钥在我手机的 ZCode Remote「编辑实例 → 任务结束提醒」里生成（点「生成」后用「复制电脑端安装命令」可取到两者），topic 为字母/数字/-/_ 组成，密钥为 43 位字母/数字/-/_；如果我没有提供，先向我要，不要自己编造。
     3. 验证：安装脚本会打印验证命令。运行 python3 ~/.zcode/cli/plugins/cache/dev-task-notify-local/task-notify/hooks/task_notify.py --test 发送测试推送，手机应收到「测试推送」通知（收不到就等 60 秒重试一次：hook 有 60 秒限流）。
     4. 完成后明确告诉我「重启 ZCode 桌面端后生效」。除本插件相关文件外，不要改动 ~/.zcode 下的任何其他文件。
     ```
3. 重启电脑端 ZCode 桌面端，hook 即生效；
4. 收到推送即点亮红点并提醒。Android 出现常驻的「正在监听」通知（前台服务，耗电极低）；
   macOS 无前台服务概念——App 进程在（含关窗口、锁屏）即自动订阅，退出 App（⌘Q）才停。

推送经 `ntfy.sh` 公共服务中转（免费、无需注册）。默认配置下内容**端到端加密**：公共服
与知道 topic 的第三方只能看到密文和大致时刻，看不到主机名/项目名/摘要，也无法伪造能
通过手机端校验的「任务完成」通知。旧版未加密配置仍可用，但手机端不再透传其原文（只
显示固定提醒文案），点「生成」重装插件即升级为加密通道。hook 默认 60s 限流，过滤
交互式连续短回复。
插件源码在 `desktop-hook/`。电脑端的完整设置/卸载/常见问题见
[docs/desktop-setup.md](docs/desktop-setup.md)。iOS 未实现推送通道（APNs 需付费开发者账号），仅支持通道一；
macOS 版已支持通道二（App 进程常驻即订阅，关窗口/锁屏也能收到，见文末「macOS 版」）。

## 安全设计

- 仅接受 `https://` 实例；证书校验失败一律**阻止加载**（不提供「继续访问」）
- 实例网址默认仅信任官方域 `zcode.z.ai`；其他域名在添加、编辑、换链接时都要显式确认
  （Android / iOS / macOS 一致），打开时页面顶部常驻「非官方域名」警示条；
  WebView 主框架导航按域名白名单放行（实例同域 + 已知登录域），检测脚本与
  native bridge 只在实例自己的域生效
- 禁用 WebView 文件访问；明文 HTTP 被拒绝；页面触发的下载只把 `https://` 地址交给
  系统浏览器（`blob:` / `data:` / `intent:` 等一律不外送）
- 凭据（实例绑定 URL、ntfy 主题与加密密钥、额度 API Key/JWT）静态加密保存：
  Android 用 Keystore AES-256-GCM 且 `allowBackup=false`（密钥不随备份走，换机恢复
  后密文不可解密，重新扫码即可）；iOS/macOS 用 Keychain 密钥 + CryptoKit 加密文件
  （密钥 ThisDeviceOnly 不随备份迁移）。旧明文文件首次启动自动迁移后删除
- ntfy 推送端到端加密（详见「通道二」）：公共服只见密文；信封带认证标签，无法伪造
- 自动添加实例的调试启动参数 `-ZCODE_AUTOPEN_URL` 只在 Debug 构建里生效，正式包不认
- 电脑端导出脚本读取系统密钥库时按条目名直取 ZCode 自己的那一条，不枚举整个凭据库
- 签名口令不入源码（从 local.properties/环境变量读取）

## 从源码构建

```bash
# 依赖：JDK 17、Android SDK（platform 34 + build-tools 34）
# local.properties 里已写 sdk.dir（按需修改）
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

仓库用 `.gitattributes` 把 `*.sh` 固定为 LF 行尾：Windows 上即使 git 配了
`core.autocrlf=true`，打进 APK 的「电脑端安装命令」也不会带 `\r`（CRLF 的命令粘到
bash 里无法运行）。

零第三方依赖：UI 全部基于 `android.*` 平台控件实现（不引入 AndroidX/Material，
构建仅需 Kotlin 标准库与 zxing core 纯 Java 解码库），APK 约 880KB。

签名密钥与口令均**不入库**：本机存在 `keystore/release.keystore` 且在 `local.properties`
（或环境变量）配置了口令时用正式签名，否则自动回退 debug 签名（同样可直接安装）。
要发自己的正式版：

```bash
keytool -genkeypair -keystore keystore/release.keystore -alias zcode-remote \
  -keyalg RSA -keysize 2048 -validity 10950
# 然后在 local.properties 追加（勿提交）：
#   zcode.release.storePassword=…
#   zcode.release.keyPassword=…
#   zcode.release.keyAlias=zcode-remote
# 也可用环境变量 ZCODE_RELEASE_STORE_PASSWORD / ZCODE_RELEASE_KEY_PASSWORD / ZCODE_RELEASE_KEY_ALIAS
```

注意：换签名密钥后需卸载重装（Android 校验签名一致性）。历史版本源码里内置过
签名口令，若该 keystore 曾用于对外分发，建议直接生成新 keystore 轮换。

## 工程结构

```
app/src/main/java/dev/zcode/remote/
  MainActivity.kt          实例列表 + 深链接/分享接入
  InstanceEditActivity.kt  添加/编辑实例
  WebActivity.kt           WebView 壳（错误页/菜单/常亮）
  Instances.kt             实例模型与本地存储、URL 清洗
wayfinder/                 决策地图（技术选型与验证记录）
```

## iOS 版（iPhone / iPad）

SwiftUI 原生实现，功能与 Android 版对齐：

- **应用内扫码绑定**：点「＋」用系统数据扫描器（VisionKit DataScanner）扫电脑端二维码，
  自动按电脑名保存实例并打开；粘贴兜底始终可用；
- **多实例管理**：列表按最近打开排序，长按编辑/复制/删除，按链接去重；
- **账号额度**：与 Android 版对齐——主页工具条「📊」进额度页，扫码/粘贴/手动导入账号，
  下拉或点 ↻ 刷新，额度条配色阈值一致；
- **页面状态保持 / 冷启动直达**：与 Android 版对齐——回前台回到退出前所在页面
  （进程未杀由系统保留导航栈），冷启动直接进入上一次使用的电脑页面；
- **iPad 桌面形态**：iPad 默认以 **PC 形式**加载远程页（macOS Safari UA + desktop content
  mode，页面自动呈现桌面布局），并支持多窗口并排访问两台电脑；
  该能力同时做成每实例开关（"以桌面版网页加载"），iPhone 需要时也可打开；
- **安全**：仅 https；WKWebView 不提供证书绕过；实例数据存 App 沙盒**加密 JSON**
  （Keychain 密钥 + AES-GCM，旧明文文件自动迁移删除）；非官方域名需显式确认，
  Web 页顶部常驻警示；屏幕常亮开关；断连中文错误页 + 重试。

### 构建（需要一台装有 Xcode 的 Mac）

```bash
brew install xcodegen
cd ios && xcodegen
open ZCodeRemote.xcodeproj
# 在 Signing & Capabilities 里选择你的 Apple ID Team（免费个人账号即可）
# 连接 iPhone/iPad，选中设备后 Run
```

免费签名 7 天有效，到期重跑一次；持续使用建议加入 99 美元/年的开发者计划。
仓库 CI（`ios-build` workflow）会在每次 iOS 代码变更时自动构建并生成模拟器截图（Artifacts）。

> 已在 CI 实测：iPhone 以移动 UA 加载；iPad 以 macOS Safari UA（PC 形式）加载，
> `httpbin.org/user-agent` 回显截图见最近一次 `ios-build` 运行的 Artifacts。

> 调试用：Debug 构建支持启动参数 `-ZCODE_AUTOPEN_URL <url>`（自动添加并打开一个实例，
> 上面的 CI 截图就靠它）；正式包不响应该参数，避免绕过非官方域确认。

> **行为提示**：只绑定了一个电脑时，打开 App 会直接进入该页面；页面右上角菜单第一项
> 即「添加新实例」，添加后自动切换过去；左上返回随时回到实例列表。

## macOS 版（在公司 Mac 上遥控家里电脑的 ZCode）

公司发的电脑是 Mac、又想在大屏上盯家里电脑跑的任务时，在公司 Mac 上装 ZCode Remote，
直接遥控家里电脑的 ZCode。与 iOS 版功能对齐：多实例管理、冷启动直达上次实例、
任务结束提醒（含异常中断，双通道——通道二为 mac 独有优势，无需 APNs）、账号额度；
并针对桌面形态做了适配。

### 构建（无需 Xcode，有 Command Line Tools 即可）

```bash
bash mac/build-mac.sh        # 编译 mac/Sources/ 全部 .swift → 组装 .app → ad-hoc 签名
# 产物：mac/build/ZCodeRemote.app
open mac/build/ZCodeRemote.app
```

- 最低系统 macOS 14.0；依赖仅 Command Line Tools（`swiftc` / `codesign`），
  不需要完整 Xcode，也没有 .xcodeproj / xcodegen——所有源码编译为单一目标；
- `build-mac.sh` 不带 `-DDEBUG`，产物里没有 `-ZCODE_AUTOPEN_URL` 调试通道；本地调试
  需要时在脚本的 `swiftc` 命令里加 `-DDEBUG`，分发用的包不要带；
- **ad-hoc 签名本地分发**：不申请 Developer ID、不做公证。本机构建本机 `open` 直跑；
  把 `.app` 拷给别的 Mac 时若被 Gatekeeper 拦下，到「系统设置 → 隐私与安全性」
  点「仍要打开」放行；
- 仓库 CI（`mac-build` workflow）在 `mac/` 代码变更时自动构建，并把
  `ZCodeRemote.app` 打成 zip 上传（Artifacts），下载解压即可用。

### 添加实例（无相机扫码，粘贴 / 二维码截图导入）

1. 在**电脑端 ZCode** 打开「远程访问」，屏幕上出现绑定二维码；
2. Mac 上打开 ZCode Remote，点右上角「＋」，两种导入方式：
   - **粘贴链接**：把远程链接 `https://zcode.z.ai/remote/v4?…`（电脑端复制，或手机扫过
     再转发给自己）粘进输入框；
   - **识别二维码截图**：对着电脑屏幕拍不了照没关系——把二维码截图
     （`⇧⌘4` 框选存文件，或 `⇧⌃⌘4` 直接截进剪贴板），在「或识别二维码截图」区
     **⌘V 粘贴 / 拖入图片 / 选择图片…**，App 用 CoreImage 解出链接后自动保存；
3. 识别成功后自动按电脑名命名实例并打开；同一链接重复导入不会产生重复实例；
4. 链接失效（电脑端重启/重新生成）时：右键实例 → 编辑 → **换链接**
   （同样支持粘贴链接与二维码截图），名称、提醒设置原样保留。

### 任务结束推送（通道二，可选）

公司 Mac 想在**不开着 App 窗口**时也知道家里任务跑完了，配置一次 ntfy 推送：

1. 右键实例 → **编辑** → 「任务结束推送（ntfy）」区 → 点「**生成**」得到私有主题与
   配套加密密钥；
2. 点「**复制电脑端安装命令**」（含主题与加密密钥，请当作密码保管），把命令发到家里
   电脑的终端粘贴运行一次（脚本幂等），随后**重启家里电脑的 ZCode 桌面端**；
3. 此后家里任务结束，推送经 ntfy.sh 中转到本机：实例红点 + 系统通知 + Dock 角标，
   失败带 ❌、中断有专属文案（推送规则与手机版完全一致，见上文「通道二」）。

行为边界：**App 进程在就一直在收**——关掉窗口、锁屏、切到别的应用都不影响（mac 无需
Android 的前台服务，也绕开了 iOS 的 APNs 付费门槛）；⌘Q 退出 App 后停收，重新打开即恢复。
正盯着某实例页面时不对该实例重复弹提醒。隐私与手机版同模型：推送经 ntfy.sh 公共服务
中转，内容默认端到端加密（公共服只见密文）。

### 与 iOS 版的功能差异

| 能力 | iOS | macOS |
| --- | --- | --- |
| 添加实例 / 换链接 | 相机扫码（VisionKit）+ 粘贴兜底 | **无相机扫码**：粘贴链接 + 二维码截图解码（CoreImage） |
| 网页形态 | 每实例「以桌面版网页加载」开关，iPad 默认桌面 | **恒桌面形态**（无条件桌面 UA，无开关） |
| 任务结束提醒 | 通道一 + 系统通知 / 桌面角标 | 通道一 + 系统通知 / **Dock 角标**（未读实例数） |
| ntfy 推送（通道二） | 未实现（APNs 需付费开发者账号） | ✅ 进程常驻订阅：关窗口/锁屏可收，退出 App 停 |
| 屏幕常亮开关 | 有（打开实例时可开启） | 无（Mac 通常接电源，休眠交给系统设置） |
| 下拉刷新 | 有（UIRefreshControl + 防误触） | 无（页面菜单「刷新」） |
| 构建 / 分发 | 需 Xcode + xcodegen，免费签名 7 天有效 | **纯 swiftc + ad-hoc 签名**，CLT 即可，本地分发 |

其余与 iOS 版一致：仅接受 `https://`、证书校验失败一律阻止加载、非官方域名需显式确认
（「＋」里粘贴链接、识别二维码截图同样先弹确认），Web 页顶部常驻警示；
实例与账号数据存本机 `~/Library/Application Support/ZCodeRemote/` 下**加密 JSON**
（密钥在 Keychain，旧明文文件首次启动自动迁移删除；mac ad-hoc 重编译可能弹一次
钥匙串访问确认，点「始终允许」即可）；账号额度页（主页工具栏「📊」）
支持相机扫码（有摄像头时）、粘贴 JSON、二维码截图导入与手动填 Key，
查询同样由本机直连智谱官方接口、不需要家里电脑在线。
