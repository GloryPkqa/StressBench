# StressBench 1.2.1 项目交接

当前项目面向 Minecraft `1.21.1`、NeoForge `21.1.268`、BedSheet `0.2.1` 和 JDK `21`。纯服务端运行，OP 权限等级 2 或控制台手动触发。详见 [使用说明](README.md)、[1.2.1 验证记录](docs/verification-1.2.1.md)、[1.2.0 验证记录](docs/verification-1.2.0.md)、[1.1.1 验证记录](docs/verification-1.1.1.md) 和 [社区项目对比](docs/related-projects.md)。

## 当前交付

- 主目录 `build/libs/stressbench-1.2.1-neoforge-1.21.1.jar` 保留早期实测与首轮 JFR 取证所用的候选包原样（`273,677` 字节，SHA-256 `714120C4580E1185C4C73E6F2FA91AC6EB7DB7678BE7B226E30EFEE33A85FFD4`）；66 模组整合服 Spark 单变量 A/B 对照实测所用的候选包另存原样（`290,950` 字节，SHA-256 `EE5828522C2066A73E82C97B99A81D19C39D7D77BAD92DB46D46AB319D5BCAE8`）；按假人真实注册角色记录 AFK 分类后的最新离线 `clean build` 候选包另存于独立输出目录（`300,779` 字节，SHA-256 `4586ADA090E8F2A219FFB0F3C86A5D4129713746366C05BFC300764D775D0648`，内含 `LICENSE-StressBench.txt`），已完成 92 项 JUnit 单测、基础服 18 项回归（14 组报告）、本地合成重放与带 `NeoEssentials` 隔离服短测验证。`build/libs/` 内同时保留了 `1.0.3`、`1.1.0`、`1.1.1`、`1.2.0`，请在独立副本执行 `clean`。
- 服务端需单独安装 BedSheet `0.2.1`，不得将 BedSheet 或游戏类打入 StressBench JAR。
- 1.0.3 / 1.1.x / 1.2.0 的 `config/stressbench.toml` 均可直接沿用，缺失字段自动取默认值。
- 每次测试在 `reports/` 下生成四件套，采用临时文件原子落盘并在最后提交 `stress_meta_<ID>.json`：
  - `stress_results_<ID>.csv`（保持原 55 列顺序与稳定中文表头）
  - `stress_report_<ID>.md`
  - `stress_report_<ID>.html`（零外部网络请求离线可视化，动态 TPS 纵轴支持 > 20 TPS 调速实验，紧急熔断时展示保护窗口实测快照）
  - `stress_meta_<ID>.json`（`schemaVersion: "1.2.1"`，含兼容字段 `speedAdjusted`、`experimentType` 及紧急熔断时的可选 `emergencyTrigger` 对象）

## 代码入口

源码位于 `src/main/java/com/pkqa/stressbench/`，语言资源位于 `src/main/resources/stressbench/lang/`，单元测试位于 `src/test/java/com/pkqa/stressbench/`。

| 入口 | 职责 |
| --- | --- |
| `StressBenchMod`、`StressBenchCommands` | 注册 NeoForge 事件与 `/stresstest` 子命令（含 1.2.1 新增 `report <runId> [page]` 与 `compare <baseId> <candId> [page]`）、Tick 回调与关服落盘 |
| `ServerAccess`、`MinecraftServerAccess` | 纯 Java 服务端抽象与 Minecraft/BedSheet 适配；1.2.1 拆分轻量 `capturePopulation()` / `captureMemory()` 与全服 `captureLiveSnapshot()` |
| `StressBenchController`、`StressBenchEngine` | 核心状态机：计划快照、风险门禁、令牌确认、跨阶段 5 秒紧急保护、`HOLD` 逐 Tick 轻量人口监测、`status` 世界快照复用、精简 `last` 与绑定 ID 分页 |
| `StressBenchConfig` | 逐行 TOML 严格校验（行号、重复键、Levenshtein 拼写建议、范围与逻辑冲突）、不可变快照与默认模板 |
| `StressBenchI18n`、`zh_cn.properties`、`en_us.properties` | 纯服务端简体中文 / 英文翻译表（键集严格一致）与时长格式化 |
| `LiveTickTracker`、`TickWindow` | 真实单调时钟 5 秒滑动窗口 TPS / MSPT 统计（1.2.1 移除 20.0 硬截断并修正不足 5 秒时的边界差一偏移） |
| `LoadGuard`、`PlacementQueue` | 1.2.1 升级为跨阶段连续单调时钟 5 秒滑动窗口熔断（仅新运行重置，并保留触发时的真实 5 秒保护窗口快照）；限制并发区块票、每 Tick 最多放 1 个假人 |
| `Scenario`、`GroundBot`、`WalkingGuide`、`AlertMonitor` | 初始路线、地面落点、局部绕障、移动与位移统计、BetterGuard 飞行 WARN 与按当次运行真实注册角色（`WALKER` / `STATIONARY` / `UNKNOWN`）归因的 NeoEssentials AFK 监听 |
| `Trial`、`TierSummary`、`TierMetrics` | 单轮与单档汇总、调速实验分离、按实际采样时长/计划轮数生成诊断建议、紧急熔断触发窗口记录、按真实身份区分驻留/步行/混合/角色未知 AFK 与步行起止位移不足（`< 1` 格，不写为已证实全程受阻）及告警源未安装（`NA`）、原子落盘、55 列 CSV 与双语 Markdown |
| `HtmlReportRenderer` | 零依赖离线 HTML5 + 内联 SVG 渲染（动态 TPS 纵轴、紧急保护触发实测卡片、XSS 转义、窄屏防溢出） |
| `ReportHistory` | `reports/` 沙箱校验、严格 CSV/JSON 损坏检测（零 `NaN`）、孤立 HTML/半截 JSON 跳过统计、旧报告（含无 `emergencyTrigger` 报告）兼容解析与同档对比 |
| `StressBenchTest`、`PlacementQueueTest`、`Phase1RegressionTest`、`Phase2And3Test`、`ReleaseRegressionTest`、`Regression121Test`、`Acceptance121Test`、`WalkingGuideTest`、`SoakDiagnosticsAndGuardTest`、`AfkRoleIdentityTest` | 共 92 项 JUnit 测试。保留原 57 项（其中 1 项调整了滑动窗口断言），另有 13 项版本回归、6 项验收回归、4 项绕障测试、6 项长测诊断与紧急保护窗口测试及 6 项真实角色 AFK 双语测试 |

## 1.2.1 关键工程约定

1. **跨阶段连续 5 秒紧急保护与触发快照**：`LoadGuard` 只在 `launchPlan` 重置，不再在 `beginRound`、`beginWarmup`、`beginTierHold`、`enterWaitingConfirm` 清空。即使 `custom_confirm_timeout_seconds = 0`，持续 TPS < 10 或平均 MSPT > 85 ms 也会在完整的 5 秒窗口满足条件后，于首个可执行的 Tick 停测，清理本次假人和区块票并保留外部假人。触发 `EMERGENCY_GUARD` 时记录实际运行阶段、5 秒保护窗口 TPS、5 秒窗口均值 MSPT、堆占用与实际触发条件（未满 5 秒或旧报告无法观测项标为 `未知` / `Unknown`，不拿整轮均值冒充 5 秒保护窗口）。主线程阻塞会推迟检查。
2. **轻量统计与全服扫描分离**：`preview`、动作栏、名额检查、准备与预热期人数检查均改走 `capturePopulation()` / `captureMemory()`，不遍历世界实体。`status` 复用 5 秒内的主线程完整世界快照并标明 `(快照 x.xs 前)` / `(实时)`。`HOLD` 阶段每 Tick 仅调用轻量 `capturePopulation()` 捕获 1–6 Tick 级别的瞬时外部假人、真人进退与人数短缺，轮次间独立清零。
3. **调速实验分离与真实 TPS 保留**：`TickWindow`、`LiveTickTracker` 与 `TierMetrics` 不再把 TPS 静默截断为 `20.0`。每轮与整次运行记录 `targetTickRateMin` / `targetTickRateMax`；偏离 `20.0 TPS`（`> 0.05`）或中途变更时，整次运行标为调速实验，保留真实数据但将标准容量指标（`qualifiedOptimalBots`、`qualifiedAcceptableBots`、`verifiedOptimalBots`、`verifiedAcceptableBots`）全部置 `0`。
4. **历史报告容错与原子落盘**：`ReportHistory.parseCsv` 严格校验列数、必填数值与 CSV `测试模式` 对元数据 `scenario` 的一致性，允许合法 `最低5秒TPS=NA` 和旧版 1.0.3 缺失列，拒绝空值与非有限值，损坏档位记入跳过说明且永不输出 `NaN`。`scanRecent` 越过更新的孤立 `.html` 与半截 JSON 收集有效记录并报告跳过数；显式指定损坏或孤立 ID 时返回明确原因。写入顺序先写 `.tmp` 再原子替换，最后提交 `stress_meta_<ID>.json`。
5. **精简输出与绑定 ID 分页**：`last` 对多档大报告默认不超过 12 行；`report <runId> [page]` 与 `compare <baseId> <candId> [page]` 严格绑定原始运行编号，聊天端提供可点击上下页按钮，控制台输出无前导 `/` 的可复制命令，每次调用重新验证 OP ≥ 2 权限。

## 构建与复测

### 离线独立纯净构建

在项目外独立副本目录执行（避免 `clean` 清理主目录 `build/libs/` 中的历史 JAR）：

```powershell
.\gradlew.bat --offline --no-daemon --no-build-cache --rerun-tasks clean build
```

### 隔离基础服 18 项实机回归

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\smoke_test.ps1 -ServerDir <空白测试服副本> -JarPath .\build\libs\stressbench-1.2.1-neoforge-1.21.1.jar -Extended
```

注意：`scripts\smoke_test.ps1` 包含中文，Windows PowerShell 5.1 要求必须保持 **UTF-8 WITH BOM (`EF BB BF`)** 编码。

## 已知边界

- 全部实服测试由控制台驱动，未连接真人 Minecraft 客户端验证游戏内按钮点击、悬停提示与动作栏视觉呈现（消息与权限逻辑由 JUnit 覆盖）。
- 步行假人在已加载区块内错峰检查前方 3 格，最多试 8 个方向。绕行通常持续 16 次检查，约 4 秒（20 TPS）。假人仍受碰撞、重力和水流影响。复核时按轮检查位移，留意原地打转、掉坑和驻留假人触发的 AFK 记录。旧长测和当前候选包的结果分开记录在[验证文档](docs/verification-1.2.1.md)中。
- 在 Windows 环境（不支持 `async-profiler`）下，若整合包安装了 Spark 且开启 `backgroundProfiler=true`，Spark 会回退使用内置 Java 采样引擎（每秒约 100 次 `ThreadDump` 全局安全点），可能将其他低优先级后台工作线程（如区块并发线程）的安全点收敛延迟放大并触发 5 秒紧急熔断。StressBench 不会修改其他模组配置；Windows 服主在跑基准压测前可自行在 `config/spark/config.json` 中临时将 `backgroundProfiler` 设为 `false`，测完按需恢复。
