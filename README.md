# ColorOS 17 Launcher Fix

面向 **ColorOS 17（`OplusLauncher 17.5.5`）** 的 Xposed / LSPosed 模块，修复使用第三方桌面（如 **Niagara Launcher**）时缺失原生上滑小窗/分屏手势、横屏手势闪烁与横屏上滑小窗动画割裂、返回桌面可见性异常等问题，并提供可选的 **Niagara 锁屏无障碍保活**。

> An Xposed/LSPosed module for **ColorOS 17 (`OplusLauncher 17.5.5`)** fixing third-party launcher gestures (Niagara, etc.): restores OEM floating-window/split-screen swipe-up panel, fixes landscape gesture rotation flicker & fractured landscape-to-floating-window transitions, restores Home surface visibility, and provides optional Niagara accessibility keep-alive.

---

## 核心功能

### 1. 小窗 / 分屏上滑手势恢复（`com.android.launcher`）
- ColorOS 17 原生仅在系统桌面 `Launcher` 中加载 `MultiTriggerPanelView`，第三方桌面走 `RecentsActivity` + `FallbackSwipeHandler` 时被完全跳过。
- 本模块在 `RecentsActivity` 的 `RecentsDragLayer` 中按需注入 ColorOS 原生 `rapid_multi_trigger_panel_stub`，并完整绑定 `SwipeUpHandler` 与 `FallbackRecentsView`，恢复上滑顶部触发小窗与分屏。

### 2. 横屏手势、面板偏移与横屏上滑小窗无缝衔接（`com.android.launcher` + `android`）
- **锁定 `RecentsActivity` 竖屏虚拟旋转**：将 `RecentsActivity` 锁定为 `SCREEN_ORIENTATION_NOSENSOR` 并开启 `un3.m.a` 虚拟旋转（与系统桌面行为一致），消除横屏起手重建卡顿与触发面板二次旋转偏移。
- **延迟横屏小窗/分屏期间的 Home 拉起**：拦截 `FallbackSwipeHandler` 在横屏触发小窗/分屏时于 `T = 0ms` 抢跑拉起竖屏第三方桌面的行为，待 420ms 横屏缩小淡出动画及旋屏衔接完成后再无动画拉起桌面到小窗背后。
- **系统框架侧原生衔接（需勾选 `系统框架`）**：放行 `FlexibleTaskController.isFixRotationLandScapeRecentToFlexible`、`DisplayContentExtImpl.isLauncherActivity` 及 `FlexibleTaskController` 固定旋转判断对第三方 Home / `RecentsActivity` 的识别，恢复 ColorOS 原生 `32768` 横屏转竖屏小窗平滑淡入。

### 3. Niagara 无障碍保活（`android`，可选开关）
- 针对 Niagara 锁屏无障碍服务（`bitpit.launcher/bitpit.launcher.lock_screen.LockScreenService`），在 `system_server` 内采用事件驱动守护（零轮询、独立后台 `HandlerThread`、指数退避与冷却）：
  - 监听 `Settings.Secure` 无障碍设置、包变化及开机/解锁广播，开关被系统清掉时自动恢复；
  - Hook `AccessibilityUserState.serviceDisconnectedLocked`，当服务异常断开或进入故障态（`mCrashedServices`）时，优先直接清除故障标记并触发 `onUserStateChangedLocked(userState, true)` 无感重绑，若 4 秒后仍未绑定再降级走开关切换重绑。
- 在模块设置页关闭该开关后，会自动注销监听，方便手动关闭无障碍。

### 4. 常驻与可选桌面动画修复（`com.android.launcher`）
- **返回桌面图层可见性**：在 `FallbackSwipeHandler.setHomeScaleAndAlpha` 后补齐 `SurfaceProperties.setShow()`。
- **关闭动画目标保护**：防止底层 Home 被错误纳入 `SWIPE_TO_HOME` 应用关闭缩放动画。
- **配置变更手势保留**：在 `RecentsActivity` 因配置变更重建时保留当前 `FallbackSwipeHandler`。
- **三键 Home 修复 & 可选跳过手势/按键收尾动画**：可在模块设置页按需开关（跳过手势动画严格避开小窗/分屏/胶囊触发状态）。

---

### 5. 固化默认桌面与横滑任务排序（v1.4.0，可分别开关）

- **固化第三方默认桌面**（`android`）：在系统设置选好第三方默认桌面后，避免厂商的强制默认逻辑把 `HOME` 请求导向系统桌面。不锁死指定包、不修改 HOME 角色或厂商配置，仍可手动切换到其他桌面。专注模式、没有可用第三方候选等情况保留系统行为。
- **横滑任务排序**（`com.android.launcher` + `android`）：沿用原生手势和动画。底部横滑切到第 3 个及之后的全屏任务并连续停留 2.5 秒后，尝试将该任务提到最近任务首位；中途离开、锁屏或任务已被原厂提前移到前两位时跳过。它改变的是任务顺序，不改变堆叠／平铺布局，不接管输入，也不重新启动应用。
- 两项默认关闭，只适配 PJZ110（ColorOS 17 / API 37，OplusLauncher 17.5.5）。首次升级后保持 LSPosed 的「系统桌面」和「系统框架」作用域并重启手机，再按需开关。不要同时开启其他模块的同类功能。
- 真机验收：先确认 Niagara 和系统桌面可手动双向切换，并验证手势与三键 Home。再准备至少三个全屏任务，横滑至第 3 个及之后，分别检查停留不足 2.5 秒、停留超过 2.5 秒、中途离开／锁屏及前两项互切；用 `dumpsys activity recents` 和 `C17LauncherFix[quick-switch]` 日志核对实际排序。最后回归堆叠／平铺、上滑小窗和分屏。

---

## 适用环境与版本说明

- **实测环境**：OnePlus / OPPO ColorOS 17（PJZ110），系统桌面 `com.android.launcher` **`17.5.5`（`versionCode = 170050005`）**，第三方桌面 Niagara Launcher。
- **版本安全保护**：桌面侧 Hook 依赖 `OplusLauncher 17.5.5` 的 R8 混淆符号。模块启动时会校验 `com.android.launcher` 的 `versionCode`；**版本不匹配时会自动跳过桌面侧 Hook，不会导致系统桌面崩溃**。
- 系统框架侧 Hook（`SystemServerHook` / `NiagaraAccessibilityGuard`）针对未混淆的 `com.android.server.wm.*` 与 `com.android.server.accessibility.*` 类，跨小版本兼容性相对更好，但仍建议在 ColorOS 17 实测使用。

---

## 安装与使用

1. 下载并安装 APK（见 [Releases](../../releases) 或通过 GitHub Actions / 本地构建）。
2. 打开 **LSPosed 管理器 → 模块 → ColorOS 17 Launcher Fix**：
   - 勾选 **系统桌面 (`com.android.launcher`)**（必选）
   - 勾选 **系统框架 (`android`)**（推荐：启用横屏小窗原生 `32768` 衔接、第三方桌面无缝旋转与 Niagara 无障碍保活）
3. 仅更新桌面侧时重启 `com.android.launcher` 即可生效；首次勾选/更新 **系统框架 (`android`)** 后需**重启手机一次**。
4. 可从桌面图标或 LSPosed 模块设置入口打开设置页，以下原有开关即时热更新：
   - 启用小窗 / 分屏上滑手势（默认开）
   - 修复横屏手势、小窗过渡割裂与面板偏移（默认开）
   - Niagara 无障碍保活（默认开，需系统框架作用域）
   - 跳过全面屏手势返回桌面动画（默认关）
   - 跳过三键导航 Home 动画（默认关）
   - 记录模块日志（默认开，LSPosed 日志标签 `C17LauncherFix`）
5. **最近任务样式**：在 LSPosed 勾选「系统桌面」，在 Root 管理器（如 KernelSU、Magisk、APatch）中为本应用授权，然后在设置页点击「堆叠」或「平铺」。应用通过通用 `su` 写入并回读当前用户的 `key_recent_style`，成功后重载系统桌面，无需重启手机。
   - **Niagara 兼容范围**：PJZ110、OplusLauncher 17.5.5（`170050005`），且 Niagara 为默认桌面。原厂 Launcher 在这条路径会忽略堆叠设置；兼容 Hook 仅在该场景选择「堆叠」时启用原生堆叠，选择「平铺」则保留原厂判断。无需安装旧 `recent_style_switcher` 模块，也不修改默认桌面或新增 LSPosed 作用域。

---

## 项目结构

```text
src/main/
├── AndroidManifest.xml
├── assets/xposed_init
├── java/io/github/c17launcherfix/
│   ├── ColorOS17LauncherHook.java      # 入口与 com.android.launcher 全部桌面侧 Hook
│   ├── SystemServerHook.java           # system_server 侧 WM 无缝旋转/小窗衔接 + AMS Hook
│   ├── NiagaraAccessibilityGuard.java  # Niagara 无障碍事件驱动保活与直连重绑
│   ├── HookSettings.java               # 跨进程配置读取与 ContentObserver 热更新
│   ├── ModuleSettings.java             # DeviceProtectedStorage 配置定义
│   ├── SettingsProvider.java           # 只读跨进程配置 ContentProvider
│   └── SettingsActivity.java           # 原生设置界面
└── res/
    ├── layout/settings.xml
    └── values/{arrays,strings,styles}.xml
```

---

## 本地构建

本工程无需 Gradle，仅依赖 JDK 11+、Android SDK（`android-35.jar` 及 `build-tools` 中的 `aapt`/`d8`/`zipalign`/`apksigner`）与 `xposed-api-82.jar`：

```bash
# 方式 1：使用 Android SDK 环境变量 + libs/xposed-api-82.jar
export ANDROID_HOME=/path/to/android-sdk
mkdir -p libs
curl -fsSL "https://maven.aliyun.com/repository/public/de/robv/android/xposed/api/82/api-82.jar" -o libs/xposed-api-82.jar
chmod +x build.sh
./build.sh

# 方式 2：自定义签名与输出路径
KEYSTORE=/path/to/your.jks KEY_ALIAS=your_alias KEYSTORE_PASS=... KEY_PASS=... \
  OUT_APK=dist/ColorOS17LauncherFix.apk ./build.sh
```

> 构建脚本不会将任何密钥写入仓库；未指定 `KEYSTORE` 且仓库内不存在 `module-key.jks` 时，会自动在临时目录生成一次性调试密钥签名。

---

## 欢迎贡献 (Contributing)

非常欢迎提 Issue 和 PR！目前最欢迎的改进方向：

1. **多版本 `OplusLauncher` 适配**：补充其他 ColorOS 16/17 `OplusLauncher` 版本的混淆符号映射，或引入 DexKit / 字节码特征动态查找以摆脱硬编码版本号。
2. **自定义无障碍保活目标**：在设置页支持用户自选需要保活的第三方桌面或工具类无障碍服务，不再局限于 Niagara。
3. **更多机型 / 折叠屏 / 平板验证**：完善大屏设备下的判断分支与实测反馈。

---

## 致谢 (Credits)

- 返回桌面图层可见性、配置重建保护、三键/手势动画修复思路及轻量设置架构受 [xieincz/Home_Visibility_Fix](https://github.com/xieincz/Home_Visibility_Fix)（MIT License）启发。
- `system_server` 内事件驱动无障碍保活与退避冷却设计受 [Mangi-11/Eta](https://github.com/Mangi-11/Eta)（GPL-3.0 License）启发。
- 最近任务样式开关参考 Eta 的 `recent_style_switcher` KernelSU 模块。

## License

本项目采用 [GNU General Public License v3.0](LICENSE) 开源。
