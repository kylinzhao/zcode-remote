import SwiftUI
import WebKit
import UIKit

/// 实例的 WebView 页。iPad 或开启"桌面版"时用 macOS UA + desktop content mode。
struct WebScreen: View {
    let instanceID: UUID

    @ObservedObject private var store = InstanceStore.shared
    @EnvironmentObject private var router: Router
    @Environment(\.dismiss) private var dismiss
    @State private var editing = false
    @State private var confirmingDelete = false
    @State private var showingScan = false

    private var instance: Instance? { store.instance(instanceID) }

    var body: some View {
        Group {
            if let instance {
                WebViewContainer(instance: instance, confirmingDelete: $confirmingDelete, showingScan: $showingScan)
                    .navigationTitle(instance.name)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbarBackground(.visible, for: .navigationBar)
            } else {
                // 实例已被删除
                Color.clear.onAppear { dismiss() }
            }
        }
        .sheet(isPresented: $editing) {
            if let instance {
                InstanceEditView(existing: instance)
            }
        }
        .confirmationDialog("删除实例", isPresented: $confirmingDelete, titleVisibility: .visible) {
            Button("删除「\(instance?.name ?? "")」", role: .destructive) {
                store.remove(instanceID)
                dismiss()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("仅删除本机入口，不影响电脑端。")
        }
        .sheet(isPresented: $showingScan) {
            ScanSheet { instanceID in
                // 先替换栈顶（本页被替换，sheet 随之消失），返回键直达列表
                router.replaceTop(with: instanceID)
                showingScan = false
            }
        }
    }
}

/// 承载 WebView 与工具条（刷新/添加新实例/删除等）。
private struct WebViewContainer: View {
    let instance: Instance
    @Binding var confirmingDelete: Bool
    @Binding var showingScan: Bool
    @ObservedObject private var store = InstanceStore.shared
    @EnvironmentObject private var router: Router

    @State private var progress: Double = 0
    @State private var loading = false
    @State private var errorText: String?
    @State private var reloadToken = 0
    /// 白名单外的主框架 https 导航被拦截后弹出的提示条
    @State private var externalLink: URL?

    var body: some View {
        VStack(spacing: 0) {
            // 非官方域常驻警示条（与 Android WebActivity 的 tv_banner 同构）：仿冒站拿不到注入脚本
            // 与 handler，但用户在页面里输入凭据之前，得一眼看得出这不是官方域
            if !Urls.isOfficial(instance.url) {
                Label("非官方域名 · 警惕仿冒登录页", systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote)
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
                    .background(Color.red)
            }
            if loading {
                ProgressView(value: progress)
                    .progressViewStyle(.linear)
                    .tint(.indigo)
            }
            ZStack {
                WebView(instance: instance,
                        reloadToken: reloadToken,
                        onProgress: { p in
                            progress = p
                            loading = p < 1.0
                        },
                        onError: { message in
                            errorText = message
                            loading = false
                        },
                        onPullRefresh: {
                            // 下拉刷新走既有 reloadToken 通道，与菜单里的"刷新"同一条路
                            errorText = nil
                            reloadToken += 1
                        },
                        onExternalLink: { url in
                            externalLink = url
                        })
                if let errorText {
                    errorView(errorText)
                }
                if let externalLink {
                    externalLinkView(externalLink)
                }
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 1) {
                    Text(instance.name).font(.subheadline.weight(.semibold))
                    Text(host)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button {
                        showingScan = true
                    } label: { Label("添加新实例", systemImage: "plus") }

                    Button {
                        reloadToken += 1
                        errorText = nil
                    } label: { Label("刷新", systemImage: "arrow.clockwise") }

                    Button {
                        UIPasteboard.general.string = instance.url
                    } label: { Label("复制链接", systemImage: "doc.on.doc") }

                    Button {
                        if let url = URL(string: instance.url) {
                            UIApplication.shared.open(url)
                        }
                    } label: { Label("在 Safari 打开", systemImage: "safari") }

                    Divider()
                    Button { confirmingDelete = true } label: { Label("删除", systemImage: "trash") }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
            }
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = instance.keepScreenOn
            store.markOpened(instance.id)
            // 用户正在看这台电脑：标记可见并消化已有的红点与提醒
            TaskDone.pageVisible = true
            TaskDone.clear(for: instance.id)
        }
        .onDisappear {
            TaskDone.pageVisible = false
            if instance.keepScreenOn {
                UIApplication.shared.isIdleTimerDisabled = false
            }
        }
    }

    private var host: String {
        URL(string: instance.url)?.host() ?? ""
    }

    /// 拦截到的白名单外链接：用户确认后才离开 App（防页面自动跳转把会话带出去）。
    @ViewBuilder
    private func externalLinkView(_ url: URL) -> some View {
        VStack(spacing: 10) {
            Text("外部链接已拦截：\(url.host() ?? url.absoluteString)")
                .font(.footnote)
                .multilineTextAlignment(.center)
            HStack(spacing: 16) {
                Button("在浏览器打开") {
                    UIApplication.shared.open(url)
                    externalLink = nil
                }
                .buttonStyle(.borderedProminent)
                Button("忽略") { externalLink = nil }
                    .buttonStyle(.bordered)
            }
        }
        .padding(16)
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))
        .padding(.horizontal, 32)
    }

    @ViewBuilder
    private func errorView(_ message: String) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "exclamationmark.circle")
                .font(.system(size: 44))
                .foregroundStyle(.secondary)
            Text("无法打开页面").font(.headline)
            Text(message)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 32)
            Button("重试") {
                errorText = nil
                reloadToken += 1
            }
            .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(uiColor: .systemBackground))
    }
}

// MARK: - WKWebView 封装

private struct WebView: UIViewRepresentable {
    let instance: Instance
    let reloadToken: Int
    let onProgress: (Double) -> Void
    let onError: (String) -> Void
    let onPullRefresh: () -> Void
    let onExternalLink: (URL) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self)
    }

    func makeUIView(context: Context) -> WKWebView {
        let desktop = instance.desktopMode
        let config = WKWebViewConfiguration()
        // 每实例独立存储区：不同电脑可各登各的智谱账号，互不顶会话
        config.websiteDataStore = WKWebsiteDataStore(forIdentifier: instance.id)
        config.defaultWebpagePreferences.preferredContentMode = desktop ? .desktop : .mobile
        // 任务结束检测：页面脚本执行前注入，通过 message handler 回传 native
        config.userContentController.addUserScript(
            WKUserScript(source: TaskDetector.source, injectionTime: .atDocumentStart, forMainFrameOnly: true)
        )
        config.userContentController.add(context.coordinator, name: TaskDetector.messageHandlerName)
        config.userContentController.add(context.coordinator, name: TaskDetector.pullGateHandlerName)
        let view = WKWebView(frame: .zero, configuration: config)
        if desktop {
            view.customUserAgent = Urls.desktopUserAgent
        }
        view.allowsBackForwardNavigationGestures = true
        view.navigationDelegate = context.coordinator
        // 下拉刷新：页面卡死时的就地恢复手段。远程页的滚动都在内层容器里，
        // 触点命中可上滚容器时（zcodePullGate 探测）摘掉控件让手势归页面，防误刷新。
        let refresh = UIRefreshControl()
        // UIColor 没有 .indigo（那是 SwiftUI Color 的成员），UIKit 对应色是 systemIndigo
        refresh.tintColor = .systemIndigo
        refresh.addTarget(context.coordinator, action: #selector(Coordinator.pullRefreshTriggered), for: .valueChanged)
        view.scrollView.refreshControl = refresh
        context.coordinator.pullRefreshControl = refresh
        context.coordinator.progressObservation = view.observe(\.estimatedProgress, options: [.new]) { obj, _ in
            let p = obj.estimatedProgress
            DispatchQueue.main.async { self.onProgress(p) }
        }
        if let url = URL(string: instance.url) {
            view.load(URLRequest(url: url))
        }
        context.coordinator.webView = view
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {
        context.coordinator.parent = self
        // reloadToken 变化 → 重新加载
        if context.coordinator.lastReloadToken != reloadToken {
            context.coordinator.lastReloadToken = reloadToken
            uiView.reload()
        }
    }

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        // 打断 message handler 对 coordinator 的强引用
        uiView.configuration.userContentController.removeAllScriptMessageHandlers()
        // 下拉刷新随 WebView 一起拆掉
        coordinator.cancelRefreshSafety()
        uiView.scrollView.refreshControl = nil
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate, WKScriptMessageHandler {
        var parent: WebView
        var progressObservation: NSKeyValueObservation?
        var lastReloadToken = 0
        weak var webView: WKWebView?
        var pullRefreshControl: UIRefreshControl?
        private var refreshSafetyWork: DispatchWorkItem?

        init(parent: WebView) {
            self.parent = parent
        }

        /// 下拉刷新触发
        @objc func pullRefreshTriggered() {
            parent.onPullRefresh()
            cancelRefreshSafety()
            // 页面卡死时 didFinish 永远不来，超时兜底收起指示器
            let work = DispatchWorkItem { [weak self] in
                self?.endPullRefresh()
            }
            refreshSafetyWork = work
            DispatchQueue.main.asyncAfter(deadline: .now() + 20, execute: work)
        }

        func endPullRefresh() {
            cancelRefreshSafety()
            webView?.scrollView.refreshControl?.endRefreshing()
        }

        func cancelRefreshSafety() {
            refreshSafetyWork?.cancel()
            refreshSafetyWork = nil
        }

        /// 检测脚本上报。注入脚本在所有主框架页面都会执行（WKUserScript 是静态配置），
        /// 因此这里按域校验：只有实例自己域的页面才允许触发，其他页面的调用一律忽略。
        func userContentController(_ userContentController: WKUserContentController,
                                   didReceive message: WKScriptMessage) {
            let pageHost = message.frameInfo.securityOrigin.host.lowercased()
            guard pageHost == Urls.normalizeHost(parent.instance.url) else { return }
            switch message.name {
            case TaskDetector.messageHandlerName:
                // payload: {"watchedMs":N}=正常结束；{"interrupted":true}=执行中断连
                var interrupted = false
                if let data = (message.body as? String)?.data(using: .utf8),
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                    interrupted = obj["interrupted"] as? Bool ?? false
                }
                TaskDone.handleFinished(instanceID: parent.instance.id, interrupted: interrupted)
            case TaskDetector.pullGateHandlerName:
                // touchstart 探测：1 = 触点在可上滚的内层容器里，本次手势归页面滚动
                pullGate(blocked: (message.body as? Int ?? 0) == 1)
            default:
                break
            }
        }

        /// 命中内层滚动时摘掉 refreshControl（仅本次手势，下次 touchstart 重新决定）。
        private func pullGate(blocked: Bool) {
            guard let scrollView = webView?.scrollView, let control = pullRefreshControl else { return }
            guard !control.isRefreshing else { return }
            scrollView.refreshControl = blocked ? nil : control
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url else {
                decisionHandler(.cancel)
                return
            }
            let isMainFrame = navigationAction.targetFrame?.isMainFrame ?? true
            switch url.scheme?.lowercased() {
            case "https":
                if isMainFrame && !Urls.isAllowedNavigation(url.absoluteString,
                                                            instanceURL: parent.instance.url) {
                    // 白名单外的主框架导航不留在 WebView（保持会话域隔离），确认后转系统浏览器
                    parent.onExternalLink(url)
                    decisionHandler(.cancel)
                } else {
                    decisionHandler(.allow)
                }
            case "http":
                if isMainFrame {
                    parent.onError("明文 http 链接已被阻止（安全策略）。")
                }
                decisionHandler(.cancel)
            case "mailto", "tel", "sms", "geo", "intent":
                UIApplication.shared.open(url)
                decisionHandler(.cancel)
            default:
                decisionHandler(.cancel)
            }
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation?,
                     withError error: Error) {
            endPullRefresh()
            parent.onError(Self.friendly(error))
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation?) {
            endPullRefresh()
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation?, withError error: Error) {
            endPullRefresh()
            parent.onError(Self.friendly(error))
        }

        private static func friendly(_ error: Error) -> String {
            let ns = error as NSError
            if ns.domain == NSURLErrorDomain {
                switch ns.code {
                case NSURLErrorNotConnectedToInternet:
                    return "网络连接失败。请检查手机网络，并确认电脑端 ZCode 正在运行、远程访问已开启。"
                case NSURLErrorTimedOut:
                    return "连接超时。请确认电脑端 ZCode 正在运行。"
                default:
                    break
                }
            }
            return "加载失败：\(ns.localizedDescription)"
        }
    }
}
