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
