# ColorOS 17 Home Toolkit

面向 **ColorOS 17（`OplusLauncher 17.6.4`，兼容 17.5.5 符号表）** 的 Xposed / LSPosed 模块（**`v1.9.1-c17.6.4`**），为使用第三方桌面（如 **Niagara Launcher**）提供：小窗/分屏上滑手势恢复、横屏手势与小窗过渡衔接、iOS 27 利落型全面屏全手势弹簧与 G-A `240ms` 回桌死区缩短、可选 **`bitpit.launcher`** 作用域应用启动动画桥与双向可打断闭环（`rc9` 标准拒并退让 + `smoothstep` 160ms 无缝交接）、返回桌面黑屏守卫与 **Niagara 锁屏无障碍保活**。所有核心修复随模块加载自动生效，设置页不堆砌功能开关。

> An Xposed/LSPosed module (**`v1.9.1-c17.6.4`**) for **ColorOS 17 (`OplusLauncher 17.6.4`, keeping a 17.5.5 symbol table)** restoring third-party launcher gestures and transitions (Niagara, etc.): OEM floating-window/split-screen swipe-up panel, landscape gesture continuity, iOS 27 crisp full-screen gesture springs with G-A `240ms` home-return convergence, an **optional** `bitpit.launcher` scope (unchecked by default; 100% graceful zero-injection fallback) enabling the privileged launch animation bridge and bidirectional interruptible handover (`rc9`-compliant merge yielding + `160ms` smoothstep blend), return-to-home surface/wallpaper guards, and default-on Niagara accessibility keep-alive. Every core fix is always on; the settings screen exposes no feature toggles.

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
- **launcher 侧补丁的安装时机修复**：LSPosed 的 `handleLoadPackage` 回调发生在 `Application.attach` **之后**，因此原先以 `Application.attach` 作为安装触发点的写法在应用进程里永远等不到回调 —— `com.android.launcher` 侧的 13 个补丁（小窗/分屏面板注入、横屏衔接、图层可见性、最近任务样式等）在部分 LSPosed 版本上**从未安装**，且不报错。现改为以 launcher 自身 APK 中的 `com.android.common.LauncherApplication.onCreate()` 作为触发点（同时保留 `Instrumentation.callApplicationOnCreate` 与 `attach` 作为后备路径），已实测 13 个补丁全部正常安装。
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

### 4.2 全面屏全手势 iOS 27 弹簧、G-A 240ms 与双向可打断闭环（v1.9.0）

在 `v1.8.5` GNC 回桌面落点桥基础上，`v1.9.0` 升级为纯 Java 闭式弹簧与多槽位导演架构（**仅 `OplusLauncher 17.6.4` / `170060004` 独立自检激活，不修改 `LauncherSymbols.java` 152 符号契约**；刻意裁剪实验性 `setWarpEffect`/`Matrix4x4` 形变，保持纯净 7 通道闭式弹簧）：

- **竖屏回桌面 iOS 27 利落弹簧（`GestureDirectorBridge`，无需注入 Niagara）**：
  - 保持原生 `lra.e()` 返回值（避免 17.6.4 `$7.onUpdate` 空指针崩溃），改为被动缓存 `SwipeToHomeAnimRunner$Params.getVelocityPxPerMs()` 真实手指速度并在 `ck2.C` 整形（单位 `px/ms` ↔ `px/s` 严格双向换算，斜抛保留水平速度、`vy × 0.35` 限幅防冲屏顶、快甩平滑提刚度）；
  - 取消旧版 `6×` 过硬刚度放大，改为反射直写 `ck2` 6 通道（`l/t/B/L/T/b0` 与 `m/u/C/M/U/c0`，**严禁调 `ck2.z()`**）并统一调一次 `ck2.H()`；
  - 几何宽度进度 $p \in [0.68, 0.96]$ smoothstep 淡出，全透明连续 2 帧后调官方非取消 `ck2.D()` 杜绝亚像素尾拖；
  - 保持第三方桌面图层（`homeLeash`）在开/关双向恒为 `1.0` 原比例（已关闭 `<1.0` 整窗缩放以防壁纸遮罩露边割裂与收尾单帧轻跳），并在活跃竖屏 GNC 桥会话强置 `uoa.b(1.0f)` 消除桌面发灰淡入与结尾硬跳；接入 4 秒孤儿看门狗与持久化崩溃熔断器（60 秒内崩溃 ≥4 次自动退回基础桥与防黑屏守卫，熔断态在健康自检卡片可见）。
- **G-A `240ms` 与全面屏其余手势协同（`FullGestureTuningHook`）**：
  - 在竖屏普通回桌 `mState == 0` 路径将 `OverScroller` 自然时长从 `~488–500ms` 温和收敛至 `240ms`（不强写 bit 128、不强行 `abortAnimation`），实测将触摸放行死区从原厂 `~637ms` 压至 `~287ms`；
  - 横屏普通回桌保留 `160ms` 保护与临界阻尼退出曲线 + `lp3.y1` VSync 交接防黑帧；`RECENTS` 沿用保守 `M2-R1`（堆叠 `700ms`/平铺 `340ms`）；底部横滑切换应用（`NEW_TASK`/`LAST_TASK`）优化主插值曲线且支持连滑打断，不修改任务栈排序。
- **可选 `bitpit.launcher` 应用启动动画桥（`NiagaraLaunchBridgeHook` + `PrivilegedLaunchRunner`，默认不勾选）**：
  - **`bitpit.launcher` 为默认不勾选的可选作用域**：未勾选时 100% 优雅退回零注入原生启动模式，上述竖屏/横屏/最近任务/横滑修复（M1+M2）全部正常可用；
  - 勾选后，仅在 `bitpit.launcher` 进程内采集图标 `RectF`、圆角（透明线框图标回退 `0.23×iconW`）与 `≤210×210` 位图，经动态 `HOME` 角色 UID 鉴权 + `38ms` 服务端 TTL 去重 + `<40ms` 硬超时兜底 IPC（异步 ACK 后不阻塞 Niagara 主线程），在 `com.android.launcher` 后台特权拉起 `RemoteTransition` + `ck2`（`W0=true`，过阻尼 `0%` 超调，圆角裁剪图标层交叉淡化，`LAUNCH_SETTLE` `280–350ms` 提前释放）。
- **双向可打断闭环（`InterruptHandoverPolicy` + `InterruptHandoverAdapter`）**：
  - 启动途中上滑（`type=1021` / `flags&128`）严格遵循 AOSP / `rc9.txt` 协议：仅 `mergeT.close()` + `info.releaseAllSurfaces()`，绝不 `apply(mergeT)`、绝不调 `mergeCb`、绝不把 `openLeash` 复位成满屏方角；
  - 抓取 `ck2.g` 预测快照并经 `smoothstep`（`u²(3-2u)`，**`160ms`**，首尾零斜率）平滑混合矩形与圆角，消除 1 帧方角跳闪与硬切裸壁纸；
  - `homeLeash` 唯一写权仲裁消灭 `timeout_400ms` 跨态撞车；全退出路径调用 `TransitionInfo.releaseAllSurfaces()` 根治 `Transition Root: Task=` 泄漏；内置 `MAX_CONCURRENT_SESSIONS=4` 确定性驱逐与 `FinishOnceGuard` 单次幂等守卫。
- **双小窗防重叠自动摊开与慢滑邻卡防闪加固（`DualFlexibleSpreadHook` + `TriggerFocusHook`）**：
  - 第三方桌面下 `RecentsActivity (type=recents)` 收尾时系统 `TransitionControllerExtImpl` 跳过 `finishEnterZoomFromRecent` 导致双小窗叠压在右上角；现于 `com.android.launcher` 侧挂非混淆 `OplusZoomTaskManagerInternal.recentAnimationFinished`，延迟 `120ms` 调用 `OplusZoomWindowManager.hideZoomWindow(12)` 复用原生弹簧引擎平滑左右摊开（单小窗为 `0ms` 空操作，免冷重启、免扩作用域）。
  - `TriggerFocusHook` 引入纯 Java 迟滞门控、隐藏期轻量 `OnPreDrawListener` 重压制与 `OplusTaskView.setAlpha` 共享 `ValueAnimator` 同步淡入，消除缓慢上滑微停/回退时隔壁任务卡异常放大与闪烁，同时不误隐藏底部横滑邻卡。

#### 已知平台边界（诚实说明）
1. **飞行期 `100–250ms` 输入窗口垄断**：在手势回桌飞行前段，`recents_animation_input_consumer` 在系统输入层物理垄断触摸，模块刻意不劫持 `x57.onInputEvent`；已通过 G-A `240ms` 将放行窗口压至 `~287ms`，放行即点零间隙秒开。
2. **回桌 `100ms` 内横滑路由**：ColorOS 17 第三方桌面下该窗口可能由 `TYPE_OVERVIEW` 消费未进入 `D0(NEW_TASK)`，代码侧 `Event.QUICK_SWITCH` 打断链已就位且真机无残影。
3. **版本与作用域范围**：`GestureBridgeSymbols` 当前严格限定 `OplusLauncher 17.6.4`（`170060004`）；`NiagaraLaunchSymbols` 为 `bitpit.launcher 1.16.44`（`1651`）做精确签名校验 + 未知版本结构回退（不匹配时仅安全置 `INACTIVE`，绝不崩溃）。
4. **系统策略限制项**：ColorOS 17 对第三方默认桌面下的自动化分屏调用有 `checkCallingFromSystemUI` 校验限制；`l_autopip_float_home` 与横屏小窗 `32768` 视觉转场建议按需人工手滑复核。
5. **未纳入特性**：实验性 `uoa.j`（`Matrix4x4`）/`setWarpEffect` 形变已在 `v1.9.0` 正式裁剪，避免不必要复杂度与兼容风险。

---

### 5. Niagara 原生多任务与最近任务深度适配（v1.5.1，仅针对 `bitpit.launcher`）
- **原生双小窗配额恢复**（`PanoramaHomeHook`）：拦截系统桌面在检测到 Niagara 为默认桌面时将 `panoramic_forced_disable_state` 降级写为 `1` 的行为，保持原生 `maxFlexibleTaskNum = 2` 双浮窗配额。
- **横屏转小窗后最近任务偶发平铺修复**（`RecentsLayoutPresetHook`）：ColorOS 17 上滑手势会把 `LayoutEffectEngineManager` 切到 `LINEAR`；当手势结束在浮窗或桌面时，`FallbackRecentsView` 缺少原生桌面状态控制器的预设复位。在 `FallbackRecentsView` 状态稳定与手势结束节点按需恢复 `ActivePreset.STACK`（不干扰拖拽过渡与用户主动选择的平铺模式）。
- **Niagara 桌面主页卡片全路径拦截**（`RecentsHomeCardHook`）：同时拦截 `io7.N1` 任务组绑定、`FallbackRecentsView.W2` stub 卡片创建，以及 `FallbackRecentsView.E2(null, RECENTS, ...)` 后残留 `C6` 的清理；保留 Niagara 设置页卡片与分屏任务组。
- **浮窗最近任务预览上下黑边修复**（`RecentsThumbnailHook`）：在 `OplusLauncher 17.6.4` 上对满足 9:16 比例居中留白的浮窗任务卡片保留完整未裁切缩略图，并通过 `RenderNode` + `RenderEffect` 高斯模糊上下边缘平滑补齐外框（回收时主动释放 DisplayList）；在 `17.5.5` 等旧版本上自动降级回 QQ 浮窗 cover 缩放方案。
- **堆叠模式偶发超大卡片遮挡「清除」修复**（`RecentsTaskScaleHook`）：点击最近任务卡片启动应用时，`k49.f` 会将卡片的 `NativeScale`（`MultiPropertyFactory` slot 2）拉大至全屏比例（约 `1.54x`）；堆叠模式下 `OplusStackTaskView.A()` 为保住 `translationZ` 跳过了 `super.A()`，且 Stack V2 曲线只写 slot 3、重进最近任务时 `k29` 只复位第 0 张卡，导致复用到非第 0 张的卡片叠加为约 `1.46x` 铺满背后并盖住「清除」按钮。在非启动/非按压态下于 `OplusStackTaskView.A()`、任务绑定及 `FallbackRecentsView` 稳态节点自动归位 `NativeScaleX/Y` 与 `J` 为 `1.0f`。

### 6. 固化第三方默认桌面（v1.4.0，默认启用）

- **固化第三方默认桌面**（`android`）：在系统设置选好第三方默认桌面后，避免厂商的强制默认逻辑把 `HOME` 请求导向系统桌面。不锁死指定包、不修改 HOME 角色或厂商配置，仍可手动切换到其他桌面。专注模式、没有可用第三方候选等情况保留系统行为。
- 默认启用、不提供开关，适配 PJZ110（ColorOS 17 / API 37，`OplusLauncher 17.6.4` / `17.5.5`）。首次升级后保持 LSPosed 的「系统桌面」和「系统框架」作用域并重启手机即可。不要同时启用其他模块的同类功能。
- 真机验收：确认 Niagara 和系统桌面可手动双向切换，返回桌面始终落在选定的第三方桌面；再回归手势、三键 Home、堆叠／平铺、上滑小窗和分屏。

### 7. 桌面拉起应用不再弹「想要打开」确认（v1.6.0 起，需系统框架）

- ColorOS 的应用间跳转拦截在 `system_server` 侧由 `com.android.server.wm.OplusAppStartConfirmManager#checkStartActivityForConfirm` 决定：返回 `null` 表示「本次不需要确认」，返回非 `null` 才会拉起 `com.oplus.securitypermission` 的确认界面。ColorOS 17 该界面只有「30 天内允许 / 仅本次允许 / 取消」，**没有**「始终允许打开」勾选框，因此第三方桌面用户每拉起一次应用就被问一次。
- 本模块在 `android` 作用域 hook 该方法：**调用方是当前默认桌面**时把返回值置空直接放行；非桌面发起的跳转保持原生拦截，应用内广告跳转仍会被询问。
- 调用方判定以运行时解析的默认 HOME 包名为准（`getHomeActivities`，失败退回 `resolveActivity(CATEGORY_HOME)`，缓存 3 秒以响应切换默认桌面），因此 Niagara、系统桌面、其它第三方桌面都适用：**解析成功时严格只放行当前默认 HOME 包名**（非默认桌面的原生启动器不再额外放行），仅当 `homePkg` 解析失败时才回退已知启动器白名单。
- 不需要给模块新增 LSPosed 作用域，也不需要额外安装模块或在对话框中手工勾选。找不到目标类/方法时只记录日志并保留原生行为，不影响正常启动。


---

## 适用环境与版本说明

- **v1.9.1-c17.6.4 变更（启动动画桥加固与双小窗真横屏防抢跑门控）**：① **启动动画桥加固**：`PrivilegedLaunchRunner` 鉴权与就绪校验前移、投递失败同步回滚去重表、`PendingLaunchStore` 有界多槽位精确/同包回退匹配消除交替连点串台、补齐 `isIntent=`/`matchMode=`/`secondary_user` 诊断日志；② **`DualFlexibleSpread` 真横屏防抢跑门控**：实测 `RAF` 回调时 `Display.getRotation()` 已回转 `0`，改为 `display_rot → raf_arg3 (Lp39.a() Surface.ROTATION_*) → deferred_home (2500ms)` 三级横屏判定，维持 `ALLOW_LANDSCAPE_SPREAD = false` 避免 `120ms` 抢跑 `260ms` 横屏延后回桌，并区分 `unexpected_list_type` 与 `missing_key_fallback`；③ **PJZ110 真机复测**：A1 启动桥零泄漏、A2 交替连点零串台、C1 YouTube 真实播放态 Auto-PiP 切浮窗与原生画中画胶囊双向通过、D1 尾段横滑零熔断/看门狗异常；且 `bitpit.launcher 1.16.44` `QgwtZzVovWNWr3OAZ7b` 语义已核实为 `isPrimaryUser`。宿主纯 Java 单测仍为 **31 组**全绿，`LauncherSymbols.java` 152 符号契约不变。
- **实测环境**：OnePlus / OPPO ColorOS 17（PJZ110），系统桌面 `com.android.launcher` **`17.6.4`（`versionCode = 170060004`）**，第三方桌面 Niagara Launcher。17.5.5（`170050005`）符号表保留在 `LauncherSymbols` 中。
- **v1.9.0-c17.6.4 变更（全面屏全手势 iOS 27 弹簧、G-A `240ms`、可选启动桥、双向可打断闭环与双小窗/慢滑体验加固）**：① 落地 0 Android 依赖纯 Java 闭式物理与策略内核（`ClosedFormSpring`、`Ios27SpringSpec`、`TransitionDirectorPolicy`、`GestureCircuitBreakerPolicy/Store`、`LaunchBridgePolicy`、`FullGestureTuningPolicy`、`InterruptHandoverPolicy`、`DualFlexibleSpreadPolicy`、`AutoPipHomePolicy`、`TriggerFocusPolicy`），宿主纯 Java 单测扩充至 **31 组**；② `GestureDirectorBridge` 接管竖屏回桌面（被动速度缓存 + `ck2.C` `px/ms` 整形、6 通道直写 + `ck2.H()`、宽度进度 alpha 包络 + 隐形 2 帧后非取消 `ck2.D()`、`homeLeash` 恒 `1.0` 原比例且活跃会话强置 `uoa.b(1.0f)` 消除发灰与露边割裂、4s 看门狗与持久化崩溃熔断器）；③ `FullGestureTuningHook` 合入 G-A `240ms`（死区压至 `~287ms`）、横屏 VSync 交接防黑帧、`RECENTS` M2-R1 与底部横滑曲线优化/打断；④ 新增**默认不勾选的可选作用域** `bitpit.launcher`（`NiagaraLaunchSymbols` + `NiagaraLaunchBridgeHook`，含动态解析隐藏 `scrim_view_top` 消除顶部暗影突变）配合 `PrivilegedLaunchRunner` 实现路线 A 特权启动动画桥（`38ms` TTL + 异步 ACK + 圆角裁剪图标淡化 + `LAUNCH_SETTLE` `280–350ms`）；⑤ `InterruptHandoverAdapter` 实现 `rc9` 标准拒并退让 + `ck2.g` 快照 + `smoothstep` `160ms` 平滑交接、`homeLeash` 唯一写权仲裁、全退出路径 `TransitionInfo.releaseAllSurfaces()` 泄漏修复；⑥ 含 `v1.8.8` 基线累计改进（`AutoPipHomePolicy`、触发器焦点迟滞与慢滑防放大防闪、`SettingsActivity` 检测态与 `HealthProvider` 跨包容错修复）及 `DualFlexibleSpreadHook` 双小窗防重叠自动摊开，健康卡片完整展示 Launcher（22 功能 + 1 入口 + 熔断态）/ SystemServer（12 组）/ 可选 Niagara（1 组）；⑦ `LauncherSymbols.java` 152 符号契约与 `settings.xml` 无功能开关原则保持不变；正式裁剪实验性 `setWarpEffect` 形变。
- **v1.8.6 变更（可靠性、功耗/安全与体验综合加固）**：① **GNC 桥缺陷修复与无回包平滑兜底**：修复 `sendCallbackTo` 中 `src == null` 的潜在 NPE 并隔离定时任务异常；通过 `lp3.R3`（`fallbackPendingHomeFactoryField`）精准绑定本轮 `ip3`，避免慢回包跨手势错绑；仅采纳回包 `Bundle` 中经 `GncBridgePolicy.isValidIconRect` 校验的图标矩形，杜绝误读 `ip3.m()` 预填的底部虚拟槽；无回包超过 `60ms` 宽限期后亦施加平滑 alpha 淡出包络（`shouldApplyAlphaEnvelope`），并在桥分支清理残留 `pendingShow`；`isThirdPartyHome()` 优先走零 IPC 的进程内方法 `homeObserverIsOtherDeskMethod`。② **浮窗缩略图模糊边缘填充加固**（`RecentsThumbnailHook`）：`17.6.4` 的 12 个 ambient-fill 扩展字段收口至独立类型校验 `AmbientFields.tryResolve`，在 `17.5.5` 或未来 OTA 字段变化时自动优雅降级回 QQ cover-crop；首帧或尺寸变化时按需刷新原生平滑曲率圆角；改用 `WeakReference<Bitmap>` 并在回收时显式 `backdrop.discardDisplayList()`；`NiagaraCompatGate` 增加 `ContentObserver` 内存缓存减少同步读 `Settings.Secure`。③ **功耗、安全与性能**：取消双进程每 10s 常驻心跳，改为状态变更推送 + 设置页按需 `ACTION_HEALTH_PING` 拉取；`HealthProvider` 跳过语义未变化的写盘，`HealthReportReceiver` 复用单一后台线程；为 `HealthReportReceiver`、`HealthTracker` ping 接收器与 `system_server` 日志中继补齐 API 34+ 发送方 UID 鉴权并清理遗留 `c17_debug_defer_home` 开关；为自写 `XposedHelpers` 补齐 `ConcurrentHashMap` 反射缓存、移除误裁 `Class<?>` 实参的 `trailingExplicitTypes`，`XposedBridge` 0 参热路径复用 `EMPTY_ARGS`；`RuntimeSymbolResolver` 快速路径跳过重复全表校验、未知版本 APK 指纹改为首尾采样哈希且同步探测预算收紧至 `600ms`。④ **API 102 规范与工程卫生**：`META-INF/xposed/scope.list` 系统框架作用域按 API 102 规范改为 `system`；修正 `SettingsActivity.SOURCE_URL` 为当前仓库地址并改用 `LauncherSymbols.isKnownVersion`；CI 临时密钥产物改名 `ColorOS17HomeToolkit-ci-tempkey-apk` 防误装。验证：宿主 **17 组纯 Java 单测全绿**、本地正式签名构建通过（因改动涉及 `system_server` 与 `scope.list`，安装后建议重启手机并做真机复核）。
- **v1.8.5 变更（GNC 回桌面弹簧落点桥；自 v1.8.3 以来的完整版本，`1.8.4` 未单独发布 Release）**：① 新增第三方桌面竖屏回桌面 GNC 弹簧落点桥（见 4.2）：终点重定向到 Niagara 回传的真实图标矩形 + 四通道刚度 ×6 + `110–230ms` 输出 alpha 包络 + 238ms 单次真实收尾回调，独立 `GncBridgePolicy` / `GncFinishBridge` / `GncBridgeSymbols` 与 `GncBridgePolicyTest`；② 迁移至 **libxposed API 102**（包内 `XposedBridge` / `XC_MethodHook` / `XposedHelpers` 兼容门面，以及 `META-INF/xposed` 入口元数据，声明作用域为 `com.android.launcher` 与 `android`，运行时需 LSPosed 支持 API 102）；③ 增加分组健康自检与原子安装/回滚（`HookInstall`、`HealthTracker`、`HealthSummaryPolicy` 及设置页 Hook 健康自检卡片）、符号结构反射预检与有界运行时符号解析 L1 缓存（`SymbolShapePolicy`、`SymbolProbePolicy`、`RuntimeSymbolResolver`、`SymbolCachePolicy`）、自包含符号表与严格默认 HOME 放行策略（`AppStartConfirmPolicy` 等）。宿主纯 Java 单测 17 组全绿，PJZ110 / `OplusLauncher 17.6.4` / Niagara 真机回归通过。
- **v1.8.3 变更（符号收口、离线自动探测与补齐 17.6.4 横屏小窗延迟拉起 Home）**：① 将全部 `com.android.launcher` 侧 R8 混淆符号收口到 [LauncherSymbols.java](src/main/java/io/github/c17hometoolkit/LauncherSymbols.java)（命名 `Builder` + `baseBuilder` + `build1755()`/`build1764()`），消除分散在各 Hook 文件中的硬编码短名与版本三元分支；② 修正 `forVersion()` 未知版本回退方向（改为回退到最新表 `17.6.4`），并按历史提交恢复 5 个 Hook 的 `17.5.5` 映射（消除混写）；③ 新增离线符号探测脚本 [tools/find_launcher_symbols.py](tools/find_launcher_symbols.py)（基于 `androguard`，不膨胀 APK，支持 `--verify` / `--emit-java`）、[tests/LauncherSymbolsTest.java](tests/LauncherSymbolsTest.java) 及维护指南 [PORTING.md](PORTING.md)；④ 补齐 `17.6.4` 的面板复位（`t59.s1` + `er7.L2()`）与横屏小窗/分屏延迟拉起 Home（`lp3.M2(ip3, vc9)` + `c.g1(hac, Runnable)` + `s97.onAnimationCancel` + `gesture.c.z1` + `i79.j` + `j94.c`），旧 `fo3.D` 覆写分支仍保持停用。PJZ110 / `OplusLauncher 17.6.4` 实测：144/144 符号校验 0 差异，10 组单测全绿，横屏上滑切小窗两次完整触发 `deferred Home launch → 32768 transition → zoom-finish (delay=260ms)` 且零崩溃。
- **v1.8.2 变更（修复竖屏打开应用上滑切小窗时出现「一大一小」两张卡片）**：在 Niagara 等第三方桌面下，从应用上滑并把手指停在浮窗目标上时，原生桌面的正常画面是只显示当前应用卡片（背景虚化），而 `FallbackRecentsView` 仍保留堆叠的其他任务卡，导致旧任务（如微信）以另一张更大的卡片留在背景，盖住壁纸并与当前卡片重叠。新增 `TriggerFocusHook`：在 17.6.4 的触发面板选择动画监听 `t97.onAnimationStart` 显示非零目标类型时，将除运行任务卡外的其他 `OplusStackTaskView` 暂时设为 `INVISIBLE`，取消选择、面板 reset 或手势结束时恢复原可见性。真机（PJZ110 / OplusLauncher 17.6.4，Niagara）实测：手指停在「松手切换为浮窗」时仅显示当前时钟卡片，松手后正常缩成右上角浮窗并恢复桌面，其他任务卡可见性也随之复位。
- **v1.8.1 变更（修复横屏应用切后台画面异常）**：在横屏应用内上滑切后台时，v1.8.0 只给 `RecentsActivity` 设了 `NOSENSOR`，却未开启虚拟旋转，`RecentsActivity` 被 WindowManager 以固定旋转变换按竖屏缓冲渲染在横屏显示上，`RecentsController.start` 后转场一直不结束（`app switch boost timeout, transition isPlaying:true`），最近任务界面侧转并卡住。v1.8.1 补齐 17.6.4 的 R8 映射：`RecentsActivityInterface` `wo3.m`、`BaseActivityInterface` `eh0.a`、`RecentsOrientedState` `bq7(Context, eh0, boolean)`，在加载时和构造前把活动接口的虚拟旋转标志置为 `true`。真机 PJZ110 / OplusLauncher 17.6.4：从 B 站直播横屏全屏上滑切后台，转场约 1.1s 内正常结束（`RecentsController.finishInner` / `cleanup`），显示回到竖屏 Niagara 桌面，不再停留在侧转的最近任务画面。
- **v1.8.0 变更（17.6.4 适配）**：R8 混淆符号整体重映射——堆叠最近任务能力检查 `wq7.c → ot7.c`、Panorama 守卫 `l28 → h58`、FallbackRecentsView 基类 `io7 → er7`、任务组 `bc4 → id4`、布局引擎 `xu5/av5/w09/zn3 → ix5/lx5/w39/ap3`、任务缩放 `p09 → p39`、手势与表面 `io3 → lp3`、SurfaceProperties `wka → uoa`、Target `w99 → vc9`、设备状态 `b09 → w29`、旋转助手 `pi9 → hm9`、状态回调 `wo6 → nr6`、Home 键服务方法 `H(Z) → I(Z)`、动画管理器 `gra.s → dva.r`、ActivityManagerWrapper `f9 → i9`。触发器面板字段 `a2/X1 → e2/b2`、状态掩码 `r1/c1 → t1/e1`、选中类型 `q2 → u2`、栈按压字段 `k2 → i2`。真机（PJZ110 / ColorOS 17.0.2.300）重启后全部 launcher 侧 hook 安装成功，堆叠样式、任务缩放复位、触发器面板注入与绑定、手势回桌面均已实际触发。**遗留**：手势动画中旧 `fo3.D` 的强制 alpha/shift 覆写分支仍保持停用（横屏虚拟旋转已在 v1.8.1 补齐，横屏延迟拉起 Home 与面板复位已在 v1.8.3 补齐）。
- **v1.7.1 变更**：① 修复 framework 侧偏好读取被系统桌面版本校验门控的问题（此前若桌面版本校验失败，system_server 侧的偏好初始化会一并跳过，导致默认桌面固化等框架侧修复全部失效；现改为先初始化再校验）。② 修复 launcher 侧 13 个补丁从未安装的问题：LSPosed 的 `handleLoadPackage` 回调发生在 `Application.attach` 之后，原先以 `attach` 作为安装触发点在该 LSPosed 版本上永远等不到回调（且不报错），现改用 launcher 自身 APK 的 `com.android.common.LauncherApplication.onCreate()` 触发，并保留 `Instrumentation.callApplicationOnCreate` / `attach` 作为后备路径；已实测小窗/分屏面板注入、横屏衔接、图层可见性、最近任务样式等补丁全部正常安装。
- **v1.7.0 变更（破坏性，需重装）**：模块更名为 **ColorOS 17 Home Toolkit**，包名由 `io.github.c17launcherfix` 改为 `io.github.c17hometoolkit`，入口类 `ColorOS17HomeToolkitHook`，日志标签 `C17HomeToolkit`，Provider authority `io.github.c17hometoolkit.settings`。包名变化意味着这是一个新应用：需卸载旧模块，在 LSPosed 中重新启用并勾选「系统桌面 + 系统框架」，重启手机。旧版的最近任务样式设置不继承。功能逻辑与 v1.6.3 完全一致。
- **v1.6.3 变更**：修复应用内返回桌面黑屏（`OplusStartingSurface` 幽灵起始窗口 + 壁纸层被隐藏，见 4.1）。最小优化构建增加图层事务释放和桌面版本诊断，保持守卫判定不变。
- **v1.6.2 变更**：应用间跳转确认旁路的调用方判定改为运行时解析默认 HOME（`getHomeActivities` → `resolveActivity(CATEGORY_HOME)` 兜底），写死包名仅在解析失败时降级；新增一次性诊断日志（实参类型、`args[3..5]`、HOME 包名与 `arg0.isHome`），便于换机型时一轮定位。
- **v1.6.0 变更**：新增「桌面拉起应用不再弹『想要打开』确认」（system_server 侧 hook `OplusAppStartConfirmManager#checkStartActivityForConfirm`），只旁路桌面发起的跳转，非桌面跳转维持原生拦截。
- **v1.5.5 变更**：按跨家族审阅结论加固——Shizuku 通道给 `waitFor` 加 30s 超时并在超时后销毁远端进程；`LauncherSymbols` 增加父类 token 与字段静态性校验，符号错位时只禁用该 hook；force-stop 恢复改为 1.5s/5s/17s 三次复检，并在仍未绑定时拉起一次 Niagara 以解除系统的 stopped 状态；健康检查请求不再因「已有排程」被丢弃；模块刚装好时不再向桌面日志刷 provider 缺失。
- **v1.5.4 变更**：桌面侧同时支持 `com.android.launcher` 与 `com.oppo.launcher`；版本号不符时不再整体放弃 hook，改由每个 hook 自校验结构、失败只禁用自己；混淆符号集中到 `LauncherSymbols` 版本表；最近任务样式改用 Root→Shizuku 双通道；无障碍保活新增 force-stop 观察式恢复与抖动抑制；设置页新增「复制诊断信息 / 打开源码」并补英文资源。
- **v1.5.3 变更**：移除横滑任务排序功能（`QuickSwitchHook` / `QuickSwitchServer` / `SwipeTaskPromotion` 及其单测全部删除，system_server 侧不再注册相关广播），底部横滑恢复系统原生行为。
- **v1.5.2 变更**：全部修复项改为默认启用并移除设置页开关（设置页仅保留最近任务样式），避免误关造成半修复状态；旧版本中手动关闭过的项目在升级后同样恢复启用。
- **版本安全保护**：桌面侧 Hook 的 R8 混淆符号统一收口在 `LauncherSymbols`（当前已验证 `OplusLauncher 17.6.4` 与 `17.5.5`）。模块启动时会读取并记录 `com.android.launcher` 的 `versionCode`；**版本不匹配时不会整体放弃 hook**——每个 hook 自行校验结构（字段/方法类型、静态性、父类 token），符号错位时只禁用该 hook 并保留其余修复，不会导致系统桌面崩溃。
- **桌面侧 Hook 的逐项校验**：小窗面板、横屏衔接、最近任务、缩略图与缩放修复各自独立安装，任一结构不匹配只影响自己；系统框架侧 Hook（`SystemServerHook` / `NiagaraAccessibilityGuard`）针对未混淆的 `com.android.server.wm.*` 与 `com.android.server.accessibility.*` 类，跨小版本兼容性相对更好，但仍建议在 ColorOS 17 实测使用。

---

## 安装与使用

1. 下载并安装 APK（见 [Releases](../../releases) 或通过 GitHub Actions / 本地构建）。
2. 打开 **LSPosed 管理器 → 模块 → ColorOS 17 Home Toolkit**：
   - 勾选 **系统桌面 (`com.android.launcher`)**（必选）
   - 勾选 **系统框架 (`system`)**（推荐：启用横屏小窗原生 `32768` 衔接、第三方桌面无缝旋转与 Niagara 无障碍保活；`v1.8.6` 起 `scope.list` 已按 libxposed API 102 规范声明为 `system`）
   - **可选：Niagara Launcher (`bitpit.launcher`)**（**默认不勾选**。不勾选时 100% 优雅退回零注入原生启动模式，M1+M2 全手势弹簧与回桌优化完整可用；仅当需要启用图标启动动画桥与启动途中上滑双向可打断闭环时勾选，并消除 Niagara 顶部状态栏渐变遮罩在回桌交界处造成的明暗突变，勾选后重启 Niagara 进程即可生效）
3. **升级到 `v1.9.1`**：仅改动桌面侧与可选 Niagara 侧（未改 `system_server`），从 `v1.9.0` 覆盖安装后强停重启 `com.android.launcher`（及已勾选的 `bitpit.launcher`）即可生效。仅更新桌面侧时重启 `com.android.launcher` 即可生效；首次勾选/更新 **系统框架 (`system`)** 后需**重启手机一次**。**升级到 `v1.9.0`** 时，若从 `v1.8.3` 及更早版本跨 API 102 迁移，请确认 LSPosed 支持 API 102 并在覆盖安装后重启手机一次；若已在 `v1.8.6–v1.8.8` 基线且仅更新桌面/Niagara 侧，强停重启 `com.android.launcher`（及已勾选的 `bitpit.launcher`）即可生效。
4. 设置页仅保留「最近任务样式」与底部「记录模块日志」开关（以及可展开的 Hook 健康明细卡片，展示 `23` 项桌面 [`22` 功能 + `1` 入口] + `12` 组框架 + 可选 `1` 组 Niagara 及增强熔断态）。以下修复随模块加载自动生效，**不提供开关**（需系统框架作用域的项目已标注）：
   - 小窗 / 分屏上滑手势
   - 横屏手势、小窗过渡割裂与面板偏移修复（需系统框架）
   - 延迟显示桌面表面（消除返回桌面黑屏）
   - 固化第三方默认桌面（需系统框架）
   - 桌面拉起应用跳过「想要打开」确认（需系统框架）
   - Niagara 无障碍保活（需系统框架）
   - 全面屏全手势 iOS 27 弹簧、G-A `240ms` 回桌死区缩短、可选 `bitpit.launcher` 启动动画桥与双向可打断闭环（仅 `OplusLauncher 17.6.4` 独立自检通过；未勾选 `bitpit.launcher` 时启动桥保持零注入原生模式）
   - 跳过三键导航 Home 动画
   - 模块日志（LSPosed 日志标签 `C17HomeToolkit`）
5. **最近任务样式**：在 LSPosed 勾选「系统桌面」，并为本应用授予 **Root**（或安装并授权 **Shizuku**，二者其一），然后在设置页点击「堆叠」或「平铺」。应用通过 root / Shizuku 写入并回读当前用户的 `key_recent_style`，成功后重载系统桌面，无需重启手机。设置页底部「复制诊断信息」会输出模块版本、机型、默认桌面与当前样式，报障时一并附上即可。
   - **Niagara 兼容范围**：PJZ110、`OplusLauncher 17.6.4` / `17.5.5`，且 Niagara 为默认桌面。原厂 Launcher 在这条路径会忽略堆叠设置；兼容 Hook 仅在该场景选择「堆叠」时启用原生堆叠，选择「平铺」则保留原厂判断。无需安装旧 `recent_style_switcher` 模块，也不修改默认桌面或新增 LSPosed 作用域。

---

## 项目结构

```text
src/main/
├── AndroidManifest.xml
├── resources/META-INF/xposed/
│   ├── java_init.list / module.prop / scope.list  # libxposed API 102 入口、最低/目标 API 与作用域声明
├── java/io/github/c17hometoolkit/
│   ├── ColorOS17HomeToolkitHook.java      # 入口、版本校验与桌面侧核心手势/动画 Hook
│   ├── GestureDirectorBridge.java      # v1.9.0 竖屏回桌面 iOS 27 弹簧、速度整形、1.0 原比例守卫与熔断桥（仅 com.android.launcher）
│   ├── FullGestureTuningHook.java      # G-A 240ms、横屏 VSync 防黑帧、M2-R1 最近任务与底部横滑曲线/打断
│   ├── PrivilegedLaunchRunner.java     # 路线 A 特权启动 RemoteTransition + ck2 W0=true + 圆角裁剪图标淡化 + 泄漏释放
│   ├── InterruptHandoverAdapter.java   # rc9 标准拒并退让 + ck2.g 快照 + smoothstep 160ms 无缝交接适配器
│   ├── NiagaraLaunchBridgeHook.java    # 可选 bitpit.launcher 图标采集与 UID 鉴权 IPC 委托（未勾选零注入）
│   ├── NiagaraLaunchSymbols.java       # bitpit.launcher 版本化精确签名 + 未知版本结构回退自检
│   ├── GestureBridgeSymbols.java       # G-A/M1/M3/M4 独立反射形状自检（不改 LauncherSymbols 152 契约）
│   ├── GncBridgeSymbols.java           # GNC 基础桥独立符号与结构自检（仅 OplusLauncher 17.6.4 激活）
│   ├── GncBridgePolicy.java            # GNC 基础桥纯 Java 参数/会话状态机
│   ├── ClosedFormSpring.java / Ios27SpringSpec.java  # 闭式解析二阶弹簧内核与 iOS 27 参数表（0 Android 依赖）
│   ├── TransitionDirectorPolicy.java   # 多 taskId 槽位、代际令牌与双向状态机
│   ├── GestureCircuitBreakerPolicy.java / GestureCircuitBreakerStore.java  # 60s/4 次崩溃滑动熔断与原子落盘
│   ├── LaunchBridgePolicy.java / FullGestureTuningPolicy.java / InterruptHandoverPolicy.java / DualFlexibleSpreadPolicy.java  # M2–M5 纯 Java 策略
│   ├── DualFlexibleSpreadHook.java     # 双小窗防重叠自动摊开（非混淆 OplusZoomTaskManagerInternal）
│   ├── HookInstall.java / HealthTracker.java # 分组 Hook 安装、自检与原子回滚（配设置页健康卡片）
│   ├── RuntimeSymbolResolver.java      # 有界运行时符号解析与 L1 缓存（配 SymbolShape/Probe/Cache Policy）
│   ├── NiagaraCompatGate.java          # PJZ110 (API 37) + Niagara 统一门控与默认桌面读取
│   ├── PanoramaHomeHook.java           # 保持 Niagara 原生 Panorama 双小窗配额
│   ├── RecentsStackHook.java           # Niagara 堆叠最近任务能力放行
│   ├── RecentsLayoutPresetHook.java    # FallbackRecentsView 堆叠预设复位（防偶发平铺）
│   ├── RecentsHomeCardHook.java        # Niagara 主页占位卡拦截与 C6 清理
│   ├── RecentsThumbnailHook.java       # 浮窗最近任务缩略图模糊边缘填充（17.5.5 降级 QQ 裁剪）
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

本工程无需 Gradle，仅依赖 JDK 11+、Android SDK（`android-35.jar` 及 `build-tools` 中的 `aapt`/`d8`/`zipalign`/`apksigner`）与 libxposed API 102（模块运行时需 LSPosed 支持 API 102）：

```bash
# 方式 1：使用 Android SDK 环境变量 + libs/libxposed-api-102.jar（由官方 AAR 提取 classes.jar）
export ANDROID_HOME=/path/to/android-sdk
mkdir -p libs
curl -fsSL "https://repo1.maven.org/maven2/io/github/libxposed/api/102.0.0/api-102.0.0.aar" -o libs/api-102.0.0.aar
echo "423484a6e1807e7a423c4b88fcd8176d104318259d91791877fed88fe91479d0  libs/api-102.0.0.aar" | sha256sum -c -
python3 -c "import zipfile,shutil; z=zipfile.ZipFile('libs/api-102.0.0.aar'); z.extract('classes.jar','libs'); shutil.move('libs/classes.jar','libs/libxposed-api-102.jar')"
chmod +x build.sh
./build.sh

# 方式 2：自定义签名与输出路径
KEYSTORE=/path/to/your.jks KEY_ALIAS=your_alias KEYSTORE_PASS=... KEY_PASS=... \
  OUT_APK=dist/ColorOS17HomeToolkit.apk ./build.sh
```

> 构建脚本不会将任何密钥写入仓库；未指定 `KEYSTORE` 且仓库内不存在 `module-key.jks` 时，会自动在临时目录生成一次性调试密钥签名。

---

## 欢迎贡献 (Contributing)

非常欢迎提 Issue 和 PR！新版本适配流程、维护分层边界及离线符号探测脚本用法见 [PORTING.md](PORTING.md)。目前最欢迎的改进方向：

1. **多版本 `OplusLauncher` 适配**：使用 `tools/find_launcher_symbols.py` 生成新版 `LauncherSymbols` 映射表提交 PR，或评估在未来面向多版本发布时引入 DexKit + 空结果缓存。
2. **自定义无障碍保活目标**：在设置页支持用户自选需要保活的第三方桌面或工具类无障碍服务，不再局限于 Niagara。
3. **更多机型 / 折叠屏 / 平板验证**：完善大屏设备下的判断分支与实测反馈。

---

## 致谢与开源合规 (Credits)

完整的许可证合规表与净室独立实现声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

- 返回桌面图层可见性、配置重建保护、三键/手势动画修复思路及轻量设置架构受 [xieincz/Home_Visibility_Fix](https://github.com/xieincz/Home_Visibility_Fix)（MIT）启发。
- `system_server` 内事件驱动无障碍保活与退避冷却设计受 [Mangi-11/Eta](https://github.com/Mangi-11/Eta)（GPL-3.0）启发；force-stop 观察式恢复与抖动抑制参考 [jiemo9527/A11yKeeper](https://github.com/jiemo9527/A11yKeeper)。
- 弹簧手势、物理曲线与转场协议参考兼容许可项目（GPL-3.0：`Kostubet/OFlow`、`RakhaShi-0/ColorOS-FoldMotion`、`OrvexOS/iOneUi`、`thetvplus/customiuizer-a14`；MIT：`jtrivedi/Wave`、`zhangnew/OplusShortcutNoAnim`；Apache-2.0：`olilio3/HyperSpring`、`PoweredBySaintDiana/PixelMotionSuite`、AOSP Launcher3 / WMShell）。
- 对所有无协议 / 保留所有权利项目与 AGPL-3.0 项目，本项目严格执行**净室独立实现**（零源码复制或逐行翻译），详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
- 「按类型签名查找、不认混淆名」的做法参考 [Kepsilent/noclearbtn-module](https://github.com/Kepsilent/noclearbtn-module)；Root→Shizuku 双通道重启参考 [Tacrine/cos-gesture](https://github.com/Tacrine/cos-gesture)。
- 最近任务样式开关参考 Eta 的 `recent_style_switcher` KernelSU 模块。

## License

本项目采用 [GNU General Public License v3.0](LICENSE) 开源。
