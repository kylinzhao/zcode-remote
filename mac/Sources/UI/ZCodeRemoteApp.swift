import SwiftUI

@main
struct ZCodeRemoteApp: App {
    /// CI/调试入口：`-ZCODE_AUTOPEN_URL <url>` 启动参数可自动添加并打开一个实例。
    /// 只在 Debug 构建里认这个参数：它绕过「非官方域保存确认」，正式包里不能被别的进程用
    /// `open --args` 塞进一个仿冒域名的实例（build-mac.sh 不带 -DDEBUG，产物里该通道关闭）。
    @State private var autoOpenURL: String? = {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        guard let idx = args.firstIndex(of: "-ZCODE_AUTOPEN_URL"), idx + 1 < args.count else { return nil }
        return args[idx + 1]
        #else
        return nil
        #endif
    }()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView(autoOpenURL: autoOpenURL)
                // iOS 用的单参 onChange 在 macOS 14 已弃用，这里换等价双参版（行为一致）
                .onChange(of: scenePhase) { _, phase in
                    TaskDone.appActive = phase == .active
                    if phase == .active {
                        // 回前台时按未读实例数刷新角标
                        TaskDone.syncBadge()
                    }
                }
                .task {
                    TaskDone.requestAuthorization()
                    // 通道二（ntfy 推送）：进程常驻即订阅，此后跟随实例表自动增删连接
                    PushListener.shared.start()
                }
        }
    }
}
