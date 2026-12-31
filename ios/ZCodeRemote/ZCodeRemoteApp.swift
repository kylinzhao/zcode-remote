import SwiftUI

@main
struct ZCodeRemoteApp: App {
    /// CI/调试入口：`-ZCODE_AUTOPEN_URL <url>` 启动参数可自动添加并打开一个实例。
    /// 只在 Debug 构建里认这个参数：它绕过「非官方域保存确认」，正式包不该留这种入口
    /// （CI 截图步骤用的是 Debug 构建，不受影响）。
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
                .onChange(of: scenePhase) { phase in
                    TaskDone.appActive = phase == .active
                    if phase == .active {
                        // 回前台时按未读实例数刷新角标
                        TaskDone.syncBadge()
                    }
                }
                .task { TaskDone.requestAuthorization() }
        }
    }
}
