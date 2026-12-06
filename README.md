# ColorOS 17 Home Toolkit

面向 **ColorOS 17（`OplusLauncher 17.5.5`）** 的 Xposed / LSPosed 模块，修复使用第三方桌面（如 **Niagara Launcher**）时缺失原生上滑小窗/分屏手势、横屏手势闪烁与横屏上滑小窗动画割裂、返回桌面可见性异常等问题，并默认启用 **Niagara 锁屏无障碍保活**。所有修复项随模块加载自动生效，设置页不再提供开关。

> An Xposed/LSPosed module for **ColorOS 17 (`OplusLauncher 17.5.5`)** fixing third-party launcher gestures (Niagara, etc.): restores OEM floating-window/split-screen swipe-up panel, fixes landscape gesture rotation flicker & fractured landscape-to-floating-window transitions, restores Home surface visibility, and keeps the Niagara accessibility service alive by default. Every fix is always on; the settings screen exposes no toggles.

---

## 核心功能

### 1. 小窗 / 分屏上滑手势恢复（`com.android.launcher`）
- ColorOS 17 原生仅在系统桌面 `Launcher` 中加载 `MultiTriggerPanelView`，第三方桌面走 `RecentsActivity` + `FallbackSwipeHandler` 时被完全跳过。
- 本模块在 `RecentsActivity` 的 `RecentsDragLayer` 中按需注入 ColorOS 原生 `rapid_multi_trigger_panel_stub`，并完整绑定 `SwipeUpHandler` 与 `FallbackRecentsView`，恢复上滑顶部触发小窗与分屏。

### 2. 横屏手势、面板偏移与横屏上滑小窗无缝衔接（`com.android.launcher` + `android`）
- **锁定 `RecentsActivity` 竖屏虚拟旋转**：将 `RecentsActivity` 锁定为 `SCREEN_ORIENTATION_NOSENSOR` 并开启 `un3.m.a` 虚拟旋转（与系统桌面行为一致），消除横屏起手重建卡顿与触发面板二次旋转偏移。
- **延迟横屏小窗/分屏期间的 Home 拉起**：拦截 `FallbackSwipeHandler` 在横屏触发小窗/分屏时于 `T = 0ms` 抢跑拉起竖屏第三方桌面的行为，待 420ms 横屏缩小淡出动画及旋屏衔接完成后再无动画拉起桌面到小窗背后。
- **系统框架侧原生衔接（需勾选 `系统框架`）**：放行 `FlexibleTaskController.isFixRotationLandScapeRecentToFlexible`、`DisplayContentExtImpl.isLauncherActivity` 及 `FlexibleTaskController` 固定旋转判断对第三方 Home / `RecentsActivity` 的识别，恢复 ColorOS 原生 `32768` 横屏转竖屏小窗平滑淡入。

### 3. Niagara 无障碍保活（`android`，默认启用）
- 针对 Niagara 锁屏无障碍服务（`bitpit.launcher/bitpit.launcher.lock_screen.LockScreenService`），在 `system_server` 内采用事件驱动守护（零轮询、独立后台 `HandlerThread`、指数退避与冷却）：
  - 监听 `Settings.Secure` 无障碍设置、包变化及开机/解锁广播，开关被系统清掉时自动恢复；
  - Hook `AccessibilityUserState.serviceDisconnectedLocked`，当服务异常断开或进入故障态（`mCrashedServices`）时，优先直接清除故障标记并触发 `onUserStateChangedLocked(userState, true)` 无感重绑，若 4 秒后仍未绑定再降级走开关切换重绑。
- 保活默认常开、不提供开关；需要临时停用时，在 LSPosed 中停用本模块（或取消「系统框架」作用域）后重启。

### 4. 常驻与可选桌面动画修复（`com.android.launcher`）
- **返回桌面图层可见性**：在 `FallbackSwipeHandler.setHomeScaleAndAlpha` 后补齐 `SurfaceProperties.setShow()`。
- **关闭动画目标保护**：防止底层 Home 被错误纳入 `SWIPE_TO_HOME` 应用关闭缩放动画。
- **配置变更手势保留**：在 `RecentsActivity` 因配置变更重建时保留当前 `FallbackSwipeHandler`。
- **三键 Home 修复 & 跳过手势/按键收尾动画**：默认全部启用，不提供开关（跳过手势动画严格避开小窗/分屏/胶囊触发状态）。

### 4.1 应用内回桌面黑屏修复（v1.6.3，需系统框架）

真机（PJZ110）逐帧取证定位到两层原因，二者叠加才产生「回到桌面瞬间纯黑 + 旧快照残影」：

- **`OplusStartingSurface` 幽灵起始窗口**（`SystemServerHook#installOplusStartingSurfaceHook`）：`FallbackSwipeHandler` 用 `startActivity(HOME intent)` 回桌面，WM 把这次返回当成「新启动桌面 Activity」，ColorOS 便挂上一层不透明的 `[BBQ] OplusStartingSurface`（内容取自缓存的应用快照，存活约 1.9 s）。Niagara 是透明绘制，这层快照直接盖在壁纸上 → 黑底 + 残影。控制器入口尝试抑制第三方 Home 的起始窗口；仍创建图层时，对已运行的第三方 Home 将图层 `alpha` 设为 `0`。事务用后关闭，跳过失效图层，沿用原重试时序。
- **壁纸层被隐藏**（`SystemServerHook#installWallpaperVisibilityHook`）：同一路径下 WM 认为桌面是新 App，在等首帧期间把壁纸 `clientVisible` 置 false；Niagara 的背景就是壁纸，于是等首帧的那段（实测 0.3–8.8 s）是纯黑。守卫在 `WallpaperController.hideWallpapers` 与真正的隐层入口 `WindowToken.setClientVisible(false)` 上判断「当前壁纸目标是运行中的非系统第三方 Home」时保持可见。

针对 PJZ110 上 Niagara 返回桌面偶发闪现旧画面或深蓝底的问题，在 `applyAndPostDelay` 前将已运行 Niagara Home 的快照、位图或纯色占位图层设为透明。ColorOS 把起始图层移到桌面后方时也可能写回 `alpha=1`；模块只对同一个占位图层在原事务内覆盖透明度，不提前提交或关闭系统事务。对同一场景的异步位图路径，还在位图入队前跳过属于 Niagara Home 自己的旧画面绘制；位图加载、回收和图层生命周期仍由系统处理。保留原守卫与壁纸判定，不引入新的默认桌面缓存。真机回归需覆盖连续手势返桌面、第三方桌面冷启动、锁屏解锁、从桌面打开普通应用。

**真机实测结论**：上述图层守卫能挡住 ColorOS 起始窗口与壁纸层对透明桌面的干扰，但 PJZ110 上从 B 站视频详情页上滑回 Niagara 时偶发的约 1 秒黑屏/旧画面残影，最终确认由 **Niagara 的媒体播放器浮层与 ColorOS 转场叠加**触发；**关闭 Niagara 的媒体播放器功能后，该上滑黑屏消失**。因此这些 Hook 属于通用缓解，不替代该设置项。


---

### 5. Niagara 原生多任务与最近任务深度适配（v1.5.1，仅针对 `bitpit.launcher`）
- **原生双小窗配额恢复**（`PanoramaHomeHook`）：拦截系统桌面在检测到 Niagara 为默认桌面时将 `panoramic_forced_disable_state` 降级写为 `1` 的行为，保持原生 `maxFlexibleTaskNum = 2` 双浮窗配额。
- **横屏转小窗后最近任务偶发平铺修复**（`RecentsLayoutPresetHook`）：ColorOS 17 上滑手势会把 `LayoutEffectEngineManager` 切到 `LINEAR`；当手势结束在浮窗或桌面时，`FallbackRecentsView` 缺少原生桌面状态控制器的预设复位。在 `FallbackRecentsView` 状态稳定与手势结束节点按需恢复 `ActivePreset.STACK`（不干扰拖拽过渡与用户主动选择的平铺模式）。
- **Niagara 桌面主页卡片全路径拦截**（`RecentsHomeCardHook`）：同时拦截 `io7.N1` 任务组绑定、`FallbackRecentsView.W2` stub 卡片创建，以及 `FallbackRecentsView.E2(null, RECENTS, ...)` 后残留 `C6` 的清理；保留 Niagara 设置页卡片与分屏任务组。
- **QQ 浮窗最近任务预览上下黑边修复**（`RecentsThumbnailHook`）：在 QQ 浮窗缩略图满足比例居中裁切条件时，同步清空异形裁切、应用 cover 缩放，并临时绕过 `OplusTaskThumbnailViewImpl.onDraw` 的浮窗内缩绘制分支（视图复用时还原原值）。
- **堆叠模式偶发超大卡片遮挡「清除」修复**（`RecentsTaskScaleHook`）：点击最近任务卡片启动应用时，`k49.f` 会将卡片的 `NativeScale`（`MultiPropertyFactory` slot 2）拉大至全屏比例（约 `1.54x`）；堆叠模式下 `OplusStackTaskView.A()` 为保住 `translationZ` 跳过了 `super.A()`，且 Stack V2 曲线只写 slot 3、重进最近任务时 `k29` 只复位第 0 张卡，导致复用到非第 0 张的卡片叠加为约 `1.46x` 铺满背后并盖住「清除」按钮。在非启动/非按压态下于 `OplusStackTaskView.A()`、任务绑定及 `FallbackRecentsView` 稳态节点自动归位 `NativeScaleX/Y` 与 `J` 为 `1.0f`。

### 6. 固化第三方默认桌面（v1.4.0，默认启用）

- **固化第三方默认桌面**（`android`）：在系统设置选好第三方默认桌面后，避免厂商的强制默认逻辑把 `HOME` 请求导向系统桌面。不锁死指定包、不修改 HOME 角色或厂商配置，仍可手动切换到其他桌面。专注模式、没有可用第三方候选等情况保留系统行为。
- 默认启用、不提供开关，只适配 PJZ110（ColorOS 17 / API 37，OplusLauncher 17.5.5）。首次升级后保持 LSPosed 的「系统桌面」和「系统框架」作用域并重启手机即可。不要同时启用其他模块的同类功能。
- 真机验收：确认 Niagara 和系统桌面可手动双向切换，返回桌面始终落在选定的第三方桌面；再回归手势、三键 Home、堆叠／平铺、上滑小窗和分屏。

### 7. 桌面拉起应用不再弹「想要打开」确认（v1.6.0 起，需系统框架）

- ColorOS 的应用间跳转拦截在 `system_server` 侧由 `com.android.server.wm.OplusAppStartConfirmManager#checkStartActivityForConfirm` 决定：返回 `null` 表示「本次不需要确认」，返回非 `null` 才会拉起 `com.oplus.securitypermission` 的确认界面。ColorOS 17 该界面只有「30 天内允许 / 仅本次允许 / 取消」，**没有**「始终允许打开」勾选框，因此第三方桌面用户每拉起一次应用就被问一次。
- 本模块在 `android` 作用域 hook 该方法：**调用方是当前默认桌面**时把返回值置空直接放行；非桌面发起的跳转保持原生拦截，应用内广告跳转仍会被询问。
- 调用方判定以运行时解析的默认 HOME 包名为准（`getHomeActivities`，失败退回 `resolveActivity(CATEGORY_HOME)`），因此 Niagara、系统桌面、其它第三方桌面都适用；写死包名只在解析失败时兜底。
- 不需要给模块新增 LSPosed 作用域，也不需要额外安装模块或在对话框中手工勾选。找不到目标类/方法时只记录日志并保留原生行为，不影响正常启动。

---

## 适用环境与版本说明

- **实测环境**：OnePlus / OPPO ColorOS 17（PJZ110），系统桌面 `com.android.launcher` **`17.5.5`（`versionCode = 170050005`）**，第三方桌面 Niagara Launcher。
- **v1.7.0 变更（破坏性，需重装）**：模块更名为 **ColorOS 17 Home Toolkit**，包名由 `io.github.c17launcherfix` 改为 `io.github.c17hometoolkit`，入口类 `ColorOS17HomeToolkitHook`，日志标签 `C17HomeToolkit`，Provider authority `io.github.c17hometoolkit.settings`。包名变化意味着这是一个新应用：需卸载旧模块，在 LSPosed 中重新启用并勾选「系统桌面 + 系统框架」，重启手机。旧版的最近任务样式设置不继承。功能逻辑与 v1.6.3 完全一致。
- **v1.6.3 变更**：修复应用内返回桌面黑屏（`OplusStartingSurface` 幽灵起始窗口 + 壁纸层被隐藏，见 4.1）。最小优化构建增加图层事务释放和桌面版本诊断，保持守卫判定不变。
- **v1.6.2 变更**：应用间跳转确认旁路的调用方判定改为运行时解析默认 HOME（`getHomeActivities` → `resolveActivity(CATEGORY_HOME)` 兜底），写死包名仅在解析失败时降级；新增一次性诊断日志（实参类型、`args[3..5]`、HOME 包名与 `arg0.isHome`），便于换机型时一轮定位。
- **v1.6.0 变更**：新增「桌面拉起应用不再弹『想要打开』确认」（system_server 侧 hook `OplusAppStartConfirmManager#checkStartActivityForConfirm`），只旁路桌面发起的跳转，非桌面跳转维持原生拦截。
- **v1.5.5 变更**：按跨家族审阅结论加固——Shizuku 通道给 `waitFor` 加 30s 超时并在超时后销毁远端进程；`LauncherSymbols` 增加父类 token 与字段静态性校验，符号错位时只禁用该 hook；force-stop 恢复改为 1.5s/5s/17s 三次复检，并在仍未绑定时拉起一次 Niagara 以解除系统的 stopped 状态；健康检查请求不再因「已有排程」被丢弃；模块刚装好时不再向桌面日志刷 provider 缺失。
- **v1.5.4 变更**：桌面侧同时支持 `com.android.launcher` 与 `com.oppo.launcher`；版本号不符时不再整体放弃 hook，改由每个 hook 自校验结构、失败只禁用自己；混淆符号集中到 `LauncherSymbols` 版本表；最近任务样式改用 Root→Shizuku 双通道；无障碍保活新增 force-stop 观察式恢复与抖动抑制；设置页新增「复制诊断信息 / 打开源码」并补英文资源。
- **v1.5.3 变更**：移除横滑任务排序功能（`QuickSwitchHook` / `QuickSwitchServer` / `SwipeTaskPromotion` 及其单测全部删除，system_server 侧不再注册相关广播），底部横滑恢复系统原生行为。
- **v1.5.2 变更**：全部修复项改为默认启用并移除设置页开关（设置页仅保留最近任务样式），避免误关造成半修复状态；旧版本中手动关闭过的项目在升级后同样恢复启用。
- **版本安全保护**：桌面侧 Hook 依赖 `OplusLauncher 17.5.5` 的 R8 混淆符号。模块启动时会读取并记录 `com.android.launcher` 的 `versionCode`；**版本不匹配时不会整体放弃 hook**——每个 hook 自行校验结构（字段/方法类型、静态性、父类 token），符号错位时只禁用该 hook 并保留其余修复，不会导致系统桌面崩溃。
- **桌面侧 Hook 的逐项校验**：小窗面板、横屏衔接、最近任务、缩略图与缩放修复各自独立安装，任一结构不匹配只影响自己；系统框架侧 Hook（`SystemServerHook` / `NiagaraAccessibilityGuard`）针对未混淆的 `com.android.server.wm.*` 与 `com.android.server.accessibility.*` 类，跨小版本兼容性相对更好，但仍建议在 ColorOS 17 实测使用。

---

## 安装与使用

1. 下载并安装 APK（见 [Releases](../../releases) 或通过 GitHub Actions / 本地构建）。
2. 打开 **LSPosed 管理器 → 模块 → ColorOS 17 Home Toolkit**：
   - 勾选 **系统桌面 (`com.android.launcher`)**（必选）
   - 勾选 **系统框架 (`android`)**（推荐：启用横屏小窗原生 `32768` 衔接、第三方桌面无缝旋转与 Niagara 无障碍保活）
3. 仅更新桌面侧时重启 `com.android.launcher` 即可生效；首次勾选/更新 **系统框架 (`android`)** 后需**重启手机一次**。
4. 设置页只保留「最近任务样式」一项操作。以下修复随模块加载自动生效，**不提供开关**（需系统框架作用域的项目已标注）：
   - 小窗 / 分屏上滑手势
   - 横屏手势、小窗过渡割裂与面板偏移修复（需系统框架）
   - 延迟显示桌面表面（消除返回桌面黑屏）
   - 固化第三方默认桌面（需系统框架）
   - 桌面拉起应用跳过「想要打开」确认（需系统框架）
   - Niagara 无障碍保活（需系统框架）
   - 跳过全面屏手势返回桌面动画
   - 跳过三键导航 Home 动画
   - 模块日志（LSPosed 日志标签 `C17HomeToolkit`）
5. **最近任务样式**：在 LSPosed 勾选「系统桌面」，并为本应用授予 **Root**（或安装并授权 **Shizuku**，二者其一），然后在设置页点击「堆叠」或「平铺」。应用通过 root / Shizuku 写入并回读当前用户的 `key_recent_style`，成功后重载系统桌面，无需重启手机。设置页底部「复制诊断信息」会输出模块版本、机型、默认桌面与当前样式，报障时一并附上即可。
   - **Niagara 兼容范围**：PJZ110、OplusLauncher 17.5.5（`170050005`），且 Niagara 为默认桌面。原厂 Launcher 在这条路径会忽略堆叠设置；兼容 Hook 仅在该场景选择「堆叠」时启用原生堆叠，选择「平铺」则保留原厂判断。无需安装旧 `recent_style_switcher` 模块，也不修改默认桌面或新增 LSPosed 作用域。

---

## 项目结构

```text
src/main/
├── AndroidManifest.xml
├── assets/xposed_init
├── java/io/github/c17hometoolkit/
│   ├── ColorOS17HomeToolkitHook.java      # 入口、版本校验与桌面侧核心手势/动画 Hook
│   ├── NiagaraCompatGate.java          # PJZ110 (API 37) + Niagara 统一门控与默认桌面读取
│   ├── PanoramaHomeHook.java           # 保持 Niagara 原生 Panorama 双小窗配额
│   ├── RecentsStackHook.java           # Niagara 堆叠最近任务能力放行
│   ├── RecentsLayoutPresetHook.java    # FallbackRecentsView 堆叠预设复位（防偶发平铺）
│   ├── RecentsHomeCardHook.java        # Niagara 主页占位卡拦截与 C6 清理
│   ├── RecentsThumbnailHook.java       # QQ 浮窗最近任务预览黑边修复
│   ├── RecentsTaskScaleHook.java       # 堆叠模式残留 NativeScale 超大卡片修复
│   ├── SystemServerHook.java           # system_server 侧 WM 无缝旋转/小窗衔接、返回桌面黑屏守卫与默认桌面固化
│   ├── AppStartConfirmHook.java        # system_server 侧跳过桌面发起跳转的「想要打开」确认
│   ├── NiagaraAccessibilityGuard.java  # Niagara 无障碍事件驱动保活与直连重绑
│   ├── *Policy.java / RecentsStyle.java# 纯 Java 策略逻辑（配 tests/ 宿主单元测试）
│   ├── LauncherSymbols.java            # OplusLauncher 混淆符号版本表（新增版本只改一处）
│   ├── PrivilegedShell.java            # Root→Shizuku 双通道 privileged shell
│   └── HookSettings / ModuleSettings / SettingsProvider / SettingsActivity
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
  OUT_APK=dist/ColorOS17HomeToolkit.apk ./build.sh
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
- `system_server` 内事件驱动无障碍保活与退避冷却设计受 [Mangi-11/Eta](https://github.com/Mangi-11/Eta)（GPL-3.0 License）启发；force-stop 观察式恢复与抖动抑制参考 [jiemo9527/A11yKeeper](https://github.com/jiemo9527/A11yKeeper)。
- 「按类型签名查找、不认混淆名」的做法参考 [Kepsilent/noclearbtn-module](https://github.com/Kepsilent/noclearbtn-module)；Root→Shizuku 双通道重启参考 [Tacrine/cos-gesture](https://github.com/Tacrine/cos-gesture)。
- 最近任务样式开关参考 Eta 的 `recent_style_switcher` KernelSU 模块。

## License

本项目采用 [GNU General Public License v3.0](LICENSE) 开源。
