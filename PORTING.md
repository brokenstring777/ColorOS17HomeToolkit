# 维护减负与新版本适配指南

本文记录 `ColorOS17HomeToolkit` 的分层维护策略、同类项目借鉴结论，以及每次 ColorOS / `OplusLauncher` OTA 后的标准化适配流程。

---

## 1. 分层维护边界（降低单人负担）

| 层级 | 文件 | 混淆依赖 | 维护策略 |
|---|---|---|---|
| **核心稳定层 (`system_server`)** | `DefaultHomeHook.java`、`AppStartConfirmHook.java`、`SystemServerHook.java`、`NavigationServerHooks.java` | 无（未混淆系统 API） | **重点保留**：跨小版本寿命长，是相对其他模块的核心差异化能力 |
| **独立保活层 (`system_server`)** | `NiagaraAccessibilityGuard.java`（863 行） | 无 | **建议冻结不再扩张**：功能与 `jiemo9527/A11yKeeper` 高度重合，后续仅修关键故障 |
| **易碎适配层 (`com.android.launcher`)** | `ColorOS17HomeToolkitHook.java`、`PanoramaHomeHook.java`、`Recents*Hook.java`、`TriggerFocusHook.java` | 有（全部收口至 `LauncherSymbols.java`） | **只改一张表**：新增版本只向 `LauncherSymbols.java` 加 `build17XX()`；OTA 后先裸机复测，官方已修的分支及时删掉 |

### 同类项目借鉴定位

- **`mostrowski123/homesnap`**：免 Root + Shizuku 监听 Recents → Home 任务切换提前结束等待。若未来大版本追不动 `FallbackSwipeHandler` 混淆，任务/窗口级方案是零混淆兜底思路（代价是退出动画略被截断）。
- **`OOSHomeDelayFix`（XDA / MasterPhi）**：优先挂在 `OplusBaseSwipeUpHandler` 等父类稳定入口。排查新 Hook 时先看未混淆父类/框架入口，尽量少钻混淆子类。
- **`fabien0008/launcher-lag-guard`**：冷启动后清残留系统桌面任务卡；遇到“重启后首次卡顿”先排查是否为状态残留而非转场 Bug。
- **`suqi8/OShin` / `MiToverG422/ONextBox`**：如果未来要面向更多用户长期维护十几个小版本，可迁移 **DexKit + 按版本缓存（含空结果缓存）+ 清缓存入口**；当前阶段离线脚本 + 无 Gradle 小包成本更低。
- **`xitc/windowdeck`**：严格声明基线版本、不背负多代历史包袱。建议长期只维护“当前主力版 + 上一稳定版”。
- **`xieincz/Home_Visibility_Fix` / `Tacrine/cos-gesture` / `ColorOS-Enhance` / `ColorOS Mod`**：小白条、Dock、布局美化、图标重绘交给这些专项模块，不重复造轮子。

---

## 2. 新版本 `OplusLauncher` OTA 适配步骤

### 步骤 1：用离线脚本扫描新 `OplusLauncher.apk`

依赖：Python 3 + `androguard`（无需把 DexKit / Kotlin / `.so` 打进模块 APK）。

```powershell
# 校验已有版本表（17.6.4 实测：OK=141, OPTIONAL_NULL=1, ISSUES=0, mismatches=0；另有 10 个未探测可选字段在表中显式为 null）
python tools\find_launcher_symbols.py `
  --apk path\to\OplusLauncher.apk `
  --verify src\main\java\io\github\c17hometoolkit\LauncherSymbols.java `
  --version 17.6.4

# 为新版本生成 LauncherSymbols builder 候选代码与 JSON 报告
# 生成的 builder 使用 new Builder(...) 完全自足：对全部 152 个声明 String 字段显式赋值（含 null），
# 不使用 baseBuilder、不跨版本继承；不加 --verify 时也会默认读取仓库内的 LauncherSymbols.java 拿声明字段表。--verify 会单独列出 unprobed_null 字段，
# 若某个未探测字段在 Java 表里被手工填了非 null 值（unverified_non_null），verify 会以退出码 1 失败提醒人工核实。
python tools\find_launcher_symbols.py `
  --apk path\to\new_OplusLauncher.apk `
  --verify src\main\java\io\github\c17hometoolkit\LauncherSymbols.java `
  --emit-java --version 17.7.0 --version-code 170070000 `
  --json symbols-17.7.0.json
```

> **诚实说明**：脚本大部分类/方法/字段通过继承链、描述符、稳定日志字符串与字节码引用自动推导；少数无日志锚点的短名字段（如 `RecentsThumbnailHook` 的 `c/A/y/M/B/d/b/c/a/b/c/i`、`RecentsTaskScaleHook` 的 `l2/m2/i2/r1/L1/J/L`、`remoteTargetActivityTypeField`、`rotHelperActiveRotMethod`、`rotHelperDisplayRotField`、`swipeUiStatesField`、`swipeInvalidatedField`、`swipeParallelAnimField`、`panelAlreadyResetField`、`recentsStateDefaultField`、`recentsStateHomeField`）会按当前已知名称做类型/静态性校验。若新版本 R8 重命名了这些字段，脚本会显式报 `MISSING`，按提示人工核对即可，不会静默填错。

### 步骤 2：更新 `LauncherSymbols.java`

1. 增加 `static final long V17_X_Y = ...L;`。
2. 粘贴生成的 `build17XY()` 方法，核对任何 `MISSING` / `AMBIGUOUS` 项以及可选功能开关（`hasTriggerFocus` / `hasFoldHelper` / `hasPanelReset` / `hasDeferredHomeLaunch` / `hasHomeFactoryOverride` / `hasLayoutV2Flag`）。
3. 更新 `isKnownVersion()` 与 `forVersion()`（`forVersion` 严格精确匹配、未知返回 `null`；未知 OTA 由 `priorCandidateFor()` 显式取最新表作未验证先验，健康卡片会标「先验表(未验证)」）。
4. 在 `tests/LauncherSymbolsTest.java` 增加新版本表的断言。

### 步骤 3：跑宿主单测 + 构建 APK

```powershell
# 宿主单测（在仓库根目录执行）
$tmp = Join-Path $env:TEMP "c17_test_classes"
if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
New-Item -ItemType Directory -Path $tmp | Out-Null
$srcs = Get-ChildItem "src\main\java\io\github\c17hometoolkit\*Policy.java","src\main\java\io\github\c17hometoolkit\RecentsStyle.java","src\main\java\io\github\c17hometoolkit\LauncherSymbols.java" | Select-Object -ExpandProperty FullName
$tests = Get-ChildItem "tests\*Test.java" | Select-Object -ExpandProperty FullName
javac --release 11 -encoding UTF-8 -d $tmp $srcs $tests
Get-ChildItem "tests\*Test.java" | ForEach-Object {
  java -cp $tmp ("io.github.c17hometoolkit." + $_.BaseName)
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

# 上层工作区构建 APK
cd ..
.\build.ps1
```

### 步骤 4：真机回归清单

1. 重启后确认日志 `C17HomeToolkit` 打印正确的 `using launcher symbol table: <ver>`，且无 `unsupported ... API` / `disabled ... patch`。
2. 连续手势返回第三方桌面（无黑屏/闪壁纸/旧快照残影）。
3. 桌面拉起普通应用（不弹「想要打开」确认），应用内跳转广告仍正常询问。
4. 竖屏应用上滑停在浮窗/分屏目标（只显示当前应用卡，不出现「一大一小」两张卡）。
5. 横屏全屏应用上滑切后台与切小窗（不侧转卡死、转场正常结束）。
6. 最近任务堆叠/平铺切换、清除按钮不被超大卡片遮挡、QQ 浮窗缩略图无上下黑边。
7. 三键 Home 导航与默认桌面双向切换（系统桌面 ↔ 第三方桌面）。
8. Niagara 无障碍锁屏服务在重启与被杀后可恢复（若启用）。

---

## 3. 17.6.4 已补齐的延迟拉起 Home 与面板复位映射

以下映射已由 `tools/find_launcher_symbols.py` 与 DEX 字节码核实并接入 `build1764()`（`144/144` 校验 `mismatches=0`，真机桌面重启后两项 Hook 均已成功安装且零异常；旧 `fo3.D` alpha/shift 覆写分支仍保持停用）：

- 面板复位：`t59.s1` + `er7.L2()`（对应 `17.5.5` 的 `u29.s1` + `io7.K2()`）
- 横屏小窗/分屏延迟拉起 Home：`lp3.M2(ip3, vc9)` + `gesture.c.g1(hac, Runnable)` + `gesture.c.v()` + `s97.onAnimationCancel` + `gesture.c.z1`（`isLandscape`）+ `i79.j`（`isInSelected`）+ `j94.c`（`homeIntent`）

> 仍建议实机手动回归一次「横屏全屏上滑停到浮窗/分屏松手」，确认日志出现 `deferred Home launch` / `launched deferred Home` 与画面过渡平滑。

## 模块运行时防线（P2）

1. **自足符号表与严格版本路由**：`build1755()` 与 `build1764()` 各自完整列出全部 152 个 String 与 2 个 boolean 字段（无隐式父表继承）。`LauncherSymbols.forVersion()` 仅对精确已知 versionCode 返回表，未知版本返回 `null`；模块入口显式使用 `priorCandidateFor()` 选择最近邻先验表（17.6.4），并在健康状态中标注「先验表(未验证)」。`--emit-java` 同样按字段声明顺序输出自足表。
2. **SymbolShape 形状预检**：分组 Hook 安装前，`SymbolShapePolicy` 用纯反射（`Class.forName(..., initialize=false)`，不触发 `<clinit>`）对表中非空符号逐一校验 owner/父类/参数类型/返回类型/静态标志与符号键引用约束。结果写入 `HealthTracker`（`symbolShapeSummary` 等）并展示在设置页。
3. **有限补缺（RuntimeSymbolResolver）**：仅当非空键形状预检失败时触发：
   - **L1 缓存**：读取 `<launcher files>/c17_sym_cache/symbols_<versionCode>.cache`，校验魔数、`schema=1`、versionCode 与 APK SHA-256；每个缓存值在采纳前都重新过 `SymbolShape` 检查（防脏缓存/投毒）。写入使用 `.tmp` + fsync + rename 原子替换并保留 `.bak`，最多保留 4 个缓存文件。
   - **纯反射探测（SymbolProbePolicy）**：在规则 owner 及父类链（不含 `java.lang.Object`）上收集匹配成员名并集，**仅当搜索在预算（600 类 / 1500ms）内完整结束且候选唯一时才采纳**。多候选记 `AMBIGUOUS(n)`、零候选记 `NOT_FOUND`、超预算记 `BUDGET_EXCEEDED`，绝不取第一个猜测；纯 CLASS 规则（仅靠 `isInterface` 布尔条件）不由运行时盲猜。
   - **兜底**：补缺后仍未通过的键保持原值，交由各 Hook 组自校验失败回滚/降级，`HealthTracker` 记录 `symbolSourceCounts`（BUILTIN/CACHE/PROBE/FAILED/NULL）和精确失败键及原因。

---

## 4. `v1.9.0` 独立符号自检架构（`GestureBridgeSymbols` / `NiagaraLaunchSymbols`）

> **核心契约不变**：`LauncherSymbols.java` 的 **152 个字符串符号契约保持字节级不动**，绝不向其中追加 `v1.9.0` 弹簧/启动桥/打断交接字段，以确保 `tools/find_launcher_symbols.py --verify` 持续兼容。

### 4.1 独立分层自检

| 自检类 | 作用域进程 | 职责 | 失败行为 |
| :--- | :--- | :--- | :--- |
| `GncBridgeSymbols.java` | `com.android.launcher` | 基础 GNC 桥形状门控（限定 `OplusLauncher 17.6.4` / `170060004`） | 仅 `l_gnc_finish_bridge` 置 `INACTIVE` |
| `GestureBridgeSymbols.java` | `com.android.launcher` | `resolve`（M1 6 通道弹簧/被动速度/`lp3.T3`/`uoa.i`）、`resolveGate2`（M2 `OverScroller` 与 `er7.g1()`）、`resolveLaunchBridge`（M3 路线 A + `ck2` + `TransitionInfo`）、`resolveInterruptHandover`（M4 `ck2.g` + `h99.a` + 可选 `m2b.d`）四段独立反射校验 | 对应功能组单独 `INACTIVE`，互不牵连，不影响基础桥与 17 组旧修复 |
| `NiagaraLaunchSymbols.java` | `bitpit.launcher`（可选） | 按 `versionCode` 精确签名校验（当前已验证 `1.16.44` / `1651`），未知版本仅在结构唯一且无歧义时回退匹配 | `n_launch_bridge` 安全置 `INACTIVE`，Niagara 100% 退回原生启动 |

### 4.2 `OplusLauncher 17.6.4`（`170060004`）新增关键符号清单

| 子系统 | 类 / 混淆名 | 字段 / 方法与类型 | 迁移关键红线 |
| :--- | :--- | :--- | :--- |
| **闭式弹簧内核** | `ck2`（`CustomRectFSpringAnim`） | 刚度 `float`: `l`(X), `t`(Y), `B`(W), `L`(Ratio), `T`(Radius), `b0`(Alpha), `k0`(Rotate)<br>阻尼 `float`: `m`(X), `u`(Y), `C`(W), `M`(Ratio), `U`(Radius), `c0`(Alpha), `l0`(Rotate)<br>标志 `boolean`: `W0`/`H0`；枚举 `v0`(`AnimationType.c`)； Rect `d`/`e`/`y0`；速度 `k/s/A/S`；锚点 `q0`；取消标志 `D0`<br>方法：`C(FFFF)V`、`D()V`、`E()V`、`G(RectF,F)V`、`H()V`、`A(F)V`、`w(F)V`、`b(uj2)`、`g(RectF,F,F,RotationConversion,Z,Z,Z,Z)->ck2` | **严禁调 `ck2.z()`**（会除缩放系数平方）；`ck2.C` 入参单位是 **`px/ms`**（内部 `×1000f`）；调 `ck2.H()` 后严禁再调会重置槽位的 `ck2.E()` |
| **被动速度源** | `lra` / `SwipeToHomeAnimRunner$Params` | `lra.e()Z`（`ip3` 继承，恒 `false`）、`Params.getVelocityPxPerMs() -> PointF`、`i3.R(TouchInteractionService, InputEvent)Z` | **严禁强改 `lra.e()` 返回 `true`**（否则 `$7.onUpdate` 空指针崩溃），仅做被动预绑定与速度缓存 |
| **回桌与桌面矩阵** | `SwipeToHomeAnimCreator$Companion$buildSpringAnimation$7` / `lp3` / `uoa` / `vc9` | `$7.$appWindowFullScreenRectF`、`$appCurDisplayWindowRectF`（`RectF`）；`lp3.T3`（`Matrix`）；`uoa.i(Matrix)`、`uoa.n(Rect)`、`uoa.e(FF)V`、`uoa.d(F)`；`vc9.a`(`taskId`)、`vc9.d`(`SurfaceControl`)、`vc9.i`(`Rect`)、`vc9.s`(`activityType`，`2=HOME`) | `lp3.T3` 呼吸缩放会话结束/异常必须复位 `1.0f`（v1.9.0 M5-fix 起运行时锁定 `1.0f` 原比例，防壁纸遮罩露边割裂） |
| **Gate 2 G-A** | `com.oplus.quickstep.views.a` / `OverScroller` / `er7` | `views.a.F`（`OverScroller`）、`OverScroller.mScroller`（`SplineOverScroller`）：`mState`/`mDuration`/`mSplineDuration`/`mStartTime`/`mFinished`；自然完成观测 `er7.g1()V` | 仅在竖屏普通回桌且 `mState==0 && oldDur>240ms` 时缩至 `240ms` 并平移 `mStartTime`；**严禁硬写 bit 128 或 `abortAnimation()`** |
| **特权启动与交接** | `GridCustomizationsProvider` / `TransitionInfo` / `h99` / `g99` / `m2b` / `hc7` | `GridCustomizationsProvider.call(String,String,Bundle)`；`TransitionInfo.getType()/getFlags()/releaseAllSurfaces()`；`RotationConversion.r(NONE)`；`h99.a(g99,vc9[],int,voa,n6c,RectF,Z,RectF,vc9)`；`g99.a`(scale)、`g99.j`(radius)；可选 `m2b.d(uoa,vc9,zhb)`、`m2b.l()F`、`hc7.s`(`RectF`) | `type=1021` / `flags&128` 必须严格遵守 `rc9.txt`（仅 `mergeT.close()` + `releaseAllSurfaces()`，**禁 `apply(mergeT)`、禁调 `mergeCb`、禁复位 `openLeash`**）；所有退出路径必须调 `releaseAllSurfaces()` 防 `Transition Root` 泄漏 |
| **Niagara 委托端** | `bitpit.launcher 1.16.44`（`1651`） | `b.FF22sm4C9o8GGgfGPbW0XWNSzGy.fkOWlsUwN6R0Gt77(?,View,?,Bundle)`、父类 `b.JLD4nEwpK8SsCEzlCsJJDQ7eaMR5.QgwtZzVovWNWr3OAZ7b`（`isPrimaryUser`，字段名在代码中保留 `isIntent` 契约）、`SIjDywJS0rt4jL`（lazy Intent）、`y5OW96mwTmPlqtf`（`ComponentKey`）、`b.M7kHSCzj1O8JORUZUGTUuq8Rnz.pXuGl64NOUVIFwsDPnbqp`（`Context` hint） | `QgwtZzVovWNWr3OAZ7b` 语义已核实为 `isPrimaryUser`：`PRIMARY` 走 `Intent`，非主用户走 `LauncherApps.startMainActivity`，模块已前置按 `secondary_user` 放行原生；升级 Niagara 后先跑结构验证，若变化只更新 `NiagaraLaunchSymbols.KNOWN_TABLES` |

### 4.3 后续 OTA 迁移清单

1. 先按第 2 节用 `tools/find_launcher_symbols.py --verify` 校验 `LauncherSymbols.java`（152 字段保持契约不变）。
2. 在新版本反汇编中逐项核对 `GestureBridgeSymbols` 四组字段与签名；确认无误后再扩充 `GncBridgeSymbols.isSupportedVersion(versionCode)`。
3. 若 `bitpit.launcher` 升级且 `n_launch_bridge` 上报 `INACTIVE`，用目标版本 DEX 核对 4 参 `(?, View, ?, Bundle) -> void` 启动入口、`isIntent`、`lazy Intent`、`ComponentKey` 并追加至 `NiagaraLaunchSymbols.KNOWN_TABLES`。
4. 核对 `l_autopip_float_home` 依赖的 `FallbackSwipeHandler.q(...)`：该方法**未纳入 `LauncherSymbols` 的 152 符号契约**，迁移时需单独在目标版本 DEX 中确认其签名与位置。
5. 核对 `DualFlexibleSpreadHook` 依赖的 `OplusZoomTaskManagerInternal.recentAnimationFinished` **第 4 参 `arg3`**（来自 `Lp39.a()` 的 `Surface.ROTATION_*`）：真横屏判定为 `display_rot → raf_arg3 → deferred_home (2500ms)` 三级，任一环节符号漂移都会退化为竖屏判定。
6. 每次迁移后跑通全部 **31 组**宿主单测 + `build.ps1` + PJZ110 真机场景 A/B/C 与 `Transition Root` 归零验证（确认 `C17M3Icon=0`、`Transition Root: Task=0`）。
