# StressBench 1.2.0 验证记录

验证日期：2026-12-24。环境：Windows 11、Temurin JDK 21、Minecraft 1.21.1、NeoForge 21.1.268、BedSheet 0.2.1、Gradle 9.2.1 Wrapper（全程离线构建）。标准回归使用全新空白独立副本（仅监听 `127.0.0.1`、关闭 RCON/Query、种子 `123456`、`view-distance=6`、`simulation-distance=4`、`max-players=12`、堆 `2G–4G`）。另用 `max-players=2`、堆 `1G–3G` 的独立空白服复测边界情况。两台隔离服仅监听本机，未改动正式服务器或旧存档。

## 一、构建与自动化单元测试汇总

- **交付产物**：`build/libs/stressbench-1.2.0-neoforge-1.21.1.jar`
  - 大小：`240,049` 字节
  - SHA-256：`BC04E4757BE4EA8FA35E3E2DA3D71FE124D2FA164492591411BEE34ED3D7BBE9`
  - 独立副本 `clean build` 一致性：在全新源码副本运行 `./gradlew --offline --no-daemon clean build`，产出 JAR 大小与 SHA-256 逐字节一致。
  - 包内检查：`META-INF/neoforge.mods.toml` 版本解析为 `1.2.0`，`displayTest="IGNORE_SERVER_VERSION"`，三条依赖均为 `side="SERVER"`；包含 `stressbench/lang/zh_cn.properties`、`stressbench/lang/en_us.properties` 和 `LICENSE-StressBench.txt`；未打包 `carpet/`、`net/minecraft/` 或 `org/junit/`。
  - 旧版历史构建产物保留：`build/libs/stressbench-1.1.1-neoforge-1.21.1.jar`（`84,930` 字节，SHA-256 `D55815BF5DA572DE86CD8C40AECB6B438D2B94FC2835A88A2EFB3A03785563F5`）未被覆盖或删除。
  - 兼容脚本检查：`scripts/build.ps1` 成功编译全部 20 个 Java 源文件，输出 218,937 字节的独立 JAR。发布和实机测试均使用上方 Gradle 产物。
- **JUnit 5 自动化测试**：共 **57 项**，全部通过（0 失败，0 跳过）。
  - `PlacementQueueTest`：8/8 通过
  - `StressBenchTest`：15/15 通过
  - `Phase1RegressionTest`：7/7 通过（修复前在 1.1.1 基线逻辑上先跑出 **7/7 失败**复现，修复后全部转绿）
  - `Phase2And3Test`：10/10 通过
  - `ReleaseRegressionTest`：17/17 通过。修复前的 51 项测试中有 8 项失败。追加的英文对比测试也复现了中文评级混入英文界面的问题。
- **原 23 项测试中随 1.2.0 行为有意变更而更新的 4 处断言**：
  1. `PlacementQueueTest.configDefaultsAndLimits`：`preload_concurrency = 99` 与 `preload_timeout_seconds = 0` 原断言静默钳制为 `4` 和 `15`；1.2.0 改为断言 `loadOrCreateValidated` 报错拒绝，并对合法边界值 `4` 和 `15` 断言通过。
  2. `StressBenchTest.configHandlesBomCommentsAndBounds`：越界值与 `default_start_bots = 900 > default_max_bots = 1` 原断言静默钳制并抬高上限；1.2.0 改为断言 `loadOrCreateValidated` 检出多处错误，并另行验证带 BOM/注释的合法边界值 `500/500/1/5/0`。
  3. `StressBenchTest.overloadBelowStartingTierIsReportedAsAnUpperBound`：首档 10 人过载原断言文案以 `"< 10 "` 开头；1.2.0 按评审 #09 改为明确说明“无达标档位”及“未测范围”，更新为断言包含 `"无达标档位"` 与 `"未测"`。
  4. `StressBenchTest.roundLimitsAndInterferenceAreVisible`：`samples_per_tier = 99` 与 `0` 原断言静默钳制为 `5` 和 `1`；1.2.0 改为断言严格校验拒绝，并验证合法边界 `5` 和 `1`。

---

### 发布前补充回归

| 场景 | 通过条件 |
| --- | --- |
| 首次使用 | 当 `reports/` 不存在或为空时，`last` 和 `history` 提示暂无报告。无参数 `compare` 提示至少需要两份报告。 |
| 预览后修改计划 | 先预览 1 人，再把配置改为 3 人。执行旧编号应被拒绝。新的 1 人预览只能由本人在 60 秒内使用一次，重放、过期、切换模式及剩余名额变化均不可启动。高负载预设仍需显式确认。 |
| 等待确认及放入假人时名额减少 | 对未授权超额的计划，先复查剩余名额。确认时不足则取消启动。准备时不足则释放区块票、移除本次假人，在报告中记录 `SLOT_LIMIT_PROTECTED`。 |
| 缺轮或无效档位 | 1/3 轮与 3/3 轮对比时，前者只标记进度。重复轮次、计划轮数不符、人数不足或所有步行假人位移不足时都跳过该档。 |
| 中英文切换 | 两次同地图状态的报告按 `mapStatusCode` 比较。旧报告按可识别的地图状态归类。英文 `last` 展示档位和轮次，`last` 与 `compare` 均按当前语言显示评级，CSV 格式保持不变。 |

**实机复核结果**

- 最终 JAR 的 `smoke_test.ps1 -Extended` 通过 17/17 项，正常关服，生成 12 组报告。
- 两人服先用 BedSheet 创建 1 个外部假人。确认 2 人计划时提示只剩 1 个名额，`list` 只列出外部假人。Minecraft 查询该假人的档案时出现一次连接超时警告，随后外部假人正常加入和退出。
- 两人服另生成 5 组报告。中途停止的 `20261224_193744_539` 只完成 1/3 轮，与 `20261224_193809_396` 比较时排除该档。再与英文完整记录 `20261224_193834_431` 比较时没有地图变化误报，评级为 `Optimal`。采样中停服的 `20261224_193844_446` 保留未完成样本和 `SERVER_STOPPING` 原因。
- 逐组核对 17 组报告共 21 条采样记录。日志、Markdown、HTML 与元数据中的运行编号和停止原因一致。CSV 的 55 列表头、采样轮次、人数、TPS、MSPT 和完整性标记通过校验。

## 二、评审问题 1–10 逐项验证

### 01. 人数上限与在线名额保护
- **改动位置**：`StressBenchConfig.validateLadderParams`、`StressBenchEngine.submitPlan` / `checkSlotsBeforePlacement`
- **复现步骤**：在 `max-players=12` 隔离服执行 `stresstest start 3 1 1 5 3`；在 JUnit 模拟 `maxPlayers=4`、1 名真人在线时发起 `2->4` 及运行中新增真人后升档至 `3`。
- **修复前失败证据**：`Phase1RegressionTest.issue1_*` 返回 `1`（静默将上限抬高为 3 并启动准备）。
- **预期与实测**：
  - `start 3 1 1 5 3` 直接拒绝（返回 `0`），提示 `起始假人数 (3) 不能大于上限假人数 (1)`，`/list` 确认 `0/12`，无区块票和旧图标记写入。
  - 超出剩余名额时进入待确认高风险门禁，需显式 `overlimit`；升档复查排除本控制器已有假人，在线真人挤占剩余名额时安全停止并出表。
- **证据位置**：`Phase1RegressionTest.issue1_*`、`Phase2And3Test.slotPrecheckPromotionRecheckAndExplicitOverlimitOptIn`、`smoke_test.ps1` Case 10 & Case 15。

### 02. 过载暂停期间仍须紧急保护
- **改动位置**：`StressBenchEngine.enterWaitingConfirm` / `onTickPost`、`TierMetrics.RunMetadata`（记录 `targetTickRateStart/Min/Max`）
- **复现步骤**：配置 `custom_confirm_timeout_seconds = 0`，`tick rate 15` 跑 `cluster 1 1 2 5 3` 进入过载暂停，再执行 `tick rate 5` 观察 5 秒后是否自动清理，并检查暂停界面按钮顺序及恢复 `tick rate 20` 后的可复用性。
- **修复前失败证据**：`Phase1RegressionTest.issue2_*` 失败（暂停界面未优先显示“停止并清理”，且 `WAITING_CONFIRM` 提前 `return` 跳过 `LoadGuard`）。
- **预期与实测**：
  - 暂停提示显示保留在线假人数（`1 人`）与超时/熔断状态，优先输出 `[■ 停止并清理]` 按钮。
  - `tick rate 5` 下约 5 秒触发 `过载暂停等待确认阶段触发紧急熔断`，自动清理 1 个假人并释放区块票，`/list` 显示 `0/12`，仅输出 1 份报告，且报告记录目标 Tick 速率 `5.0–15.0 TPS` 并提醒非硬件原因。
  - 恢复 `tick rate 20` 后控制器正常执行后续测试，无迟到假人。
  - 另于 Case 7 验证 `tick rate 15` 过载暂停后恢复 `tick rate 20` 并 `continue` 顺利完成 4 人档。
- **证据位置**：`Phase1RegressionTest.issue2_*`、`smoke_test.ps1` Case 7 & Case 16、实机报告 `stress_report_20261224_173401_111.md`（注：此处使用 `/tick rate` 模拟低速控制逻辑，未模拟物理 CPU 饱和）。

### 03. 场景选择一致
- **改动位置**：`StressBenchEngine.manualMode` / `setMode` / `reloadConfigCommand` / `startDefaultTest`、`StressBenchCommands`（新增 `mode default` 与 `start config`）
- **复现步骤**：配置 `default_mode = "explore"`，依次执行 `stresstest mode idle`、`stresstest reload`、无参数 `stresstest start`，随后测试 `stresstest mode default`。
- **修复前失败证据**：`Phase1RegressionTest.issue3_*` 失败（`reload` 将模式静默重置为 `EXPLORE`）。
- **预期与实测**：`reload` 保留手选 `idle` 并提示如何恢复；无参数 `start` 与带参数 `start` 均按 `idle` 执行；`mode default` 恢复跟随配置默认场景；`start config` 可显式强制使用配置 `default_mode`。
- **证据位置**：`Phase1RegressionTest.issue3_*`、`smoke_test.ps1` Case 12。

### 04. 配置错误可见
- **改动位置**：`StressBenchConfig.parseAndValidate` / `loadOrCreateValidated` / `closestMatch`
- **复现步骤**：在 `stressbench.toml` 写入 `default_max_bot = 2`（第 3 行）和 `default_mode = "cluser"`（第 4 行）执行 `reload` 与 `start`；另在 JUnit 测试非法布尔值、重复键、越界整数、人数冲突及缺失新字段的旧版 1.1.1 配置。
- **修复前失败证据**：`Phase1RegressionTest.issue4_*` 失败（`reload` 返回 `1` 并按 `explore` 和 `120` 提示成功）。
- **预期与实测**：`reload` 返回 `0`，逐条输出行号、错误键/值及拼写建议（`default_max_bots`、`cluster`），保留上次有效配置并阻止按损坏配置启动；旧配置缺少 1.2.0 字段时无缝沿用默认值。
- **证据位置**：`Phase1RegressionTest.issue4_*`、`Phase2And3Test.configStrictValidationChecksBooleansDuplicatesAndLegacyCompatibility`、`smoke_test.ps1` Case 11。

### 05. 待确认状态与防误操作
- **改动位置**：`StressBenchEngine.PendingStart` / `printStatus` / `confirmCommand` / `cancelCommand` / `onFirstChunkTicketRequested`
- **复现步骤**：空白新图启动后未申请区块票前立刻 `stop`；旧图触发待确认后查 `status`、再发第二次 `start 2 1 2 5 3`；JUnit 测试不同管理员裸 `confirm`、过期编号 `p999`、以及待确认期间修改配置文件。
- **修复前失败证据**：`Phase1RegressionTest.issue5_*` 失败（未请求区块即写入 `stressbench_world_dirty.txt`，`status` 显示待命，第二次 `start` 静默覆盖 1 人计划）。
- **预期与实测**：未申请首张区块票前取消不写旧图标记；`status` 明确显示 `待确认启动 #pN`、风险类型、场景、人数、发起者、剩余秒数与可执行指令；第二次 `start` 被拒；不同管理员裸 `confirm` 与旧编号被拒；待确认期间修改配置自动失效原计划。
- **证据位置**：`Phase1RegressionTest.issue5_*`、`Phase2And3Test.multiAdminConfirmIsolationStaleTokenAndConfigChangeInvalidation`、`smoke_test.ps1` Case 13。

### 06. 首次读取预热值与单次配置快照
- **改动位置**：`StressBenchCommands`（省略预热时调用 `startCustomTestOmittedWarmup`）、`StressBenchEngine.validateAndLoadSnapshot` / `RunPlan`
- **复现步骤**：将 `default_warmup_seconds` 改为 `3`，不执行 `reload`，直接执行 `stresstest start 1 1 1 5`。
- **修复前失败证据**：`Phase1RegressionTest.issue6_*` 失败（首次启动日志输出 `预热 15s + 采样 5s`）。
- **预期与实测**：首次启动即使用 `3s` 预热，预览、确认、执行与最终 Markdown/HTML/Meta 报告完全一致。
- **证据位置**：`Phase1RegressionTest.issue6_*`、`smoke_test.ps1` Case 11、实机报告 `stress_report_20261224_173329_435.md`。

### 07. 停止原因准确与截断展示
- **改动位置**：`StressBenchEngine.noCommand` / `cancelCommand` / `stopTest` / `StopKind` / `broadcastTierSummary`、`TierMetrics.effectiveGradeLabel`
- **复现步骤**：正常 `HOLD` 采样期间输入 `stresstest no` 和 `cancel`，随后执行 `stresstest stop`。
- **修复前失败证据**：`Phase1RegressionTest.issue7_*` 失败（`no` 中止采样并记录为过载警告停止，且截断样本打印 `完成 ... -> 流畅(最佳)`）。
- **预期与实测**：正常采样期间 `no` 和 `cancel` 返回 `0` 并提示使用 `stop`；执行 `stop` 后准确记录 `管理员手动停止（阶段: 正式采样）`，截断样本在日志、Markdown、HTML 与 CSV 中均标为 `采样未完成` 且不计入达标档。
- **证据位置**：`Phase1RegressionTest.issue7_*`、`smoke_test.ps1` Case 14、实机报告 `stress_report_20261224_173346_244.csv` & `.md`。

### 08. 权限与消息隔离
- **改动位置**：`StressBenchEngine.checkAdmin` / `isAuthorizedRecipient` / `monitorCommand` / `sendActionBarProgress` / `notifyPublicPlayers`
- **复现步骤**：JUnit 模拟 OP 管理员（发起人）、普通非 OP 玩家及被撤销 OP 的玩家，测试按钮、动作栏、报告路径推送与命令执行权限复查。
- **预期与实测**：非 OP 玩家收到 0 条动作栏、0 个管理按钮、0 条报告路径，仅在测试实际起止收到 1 行简短通知；被取消 OP 后点击旧按钮在执行期被拒绝；管理员可通过 `/stresstest monitor on|off` 订阅或关闭实时推送。
- **证据位置**：`Phase2And3Test.permissionIsolationMenuPresetsPreviewAndAntiBypass`。

### 09. 卡顿尖峰风险提示与达标口径分离
- **改动位置**：`TierSummary`、`TierMetrics.isSevereSpike` / `isWindowTpsDrop` / `Verdict`
- **复现步骤**：使用 `docs/examples/stress_report_20261224_160811_345.md` 中 100 人档精确观测数据（`8.1s`、1 轮、平均 TPS `20.00`、最低 5s TPS `15.20`、MSPT P95 `26.94 ms`、P99 `31.36 ms`、最长 Tick `1229.91 ms`、超 50ms `0.62%`）生成报告。
- **预期与实测**：摘要与首页表同时呈现 `流畅(有尖峰风险)`、`1229.91 ms`、`15.20`、`短测`、`重复不足`，区分“本次达标 100 假人”与“已重复验证：尚未完成重复验证”，诊断说明引用实测指标并给出复测与 Spark 剖析方法，不凭单指标断言根因。
- **证据位置**：`Phase2And3Test.hundredBotClusterSpikeRegressionFlagsSpikeShortTestAndUnverified`。

### 10. 命名、历史列表、同档对比与旧报告兼容
- **改动位置**：`ReportHistory`、`StressBenchEngine.setNameCommand` / `lastReportCommand` / `historyCommand` / `compareCommand`
- **复现步骤**：
  1. 用现有两份 1.1.1 整合包报告 `docs/examples/stress_report_20261224_161227_012.md` 与 `stress_report_20261224_161516_430.md` 运行 `ReportHistory.compare`。
  2. 在隔离服测试 `name smoke-en-v120`、`last`、`history`、`compare` 及路径穿越输入 `compare "../server.properties" ...`。
- **预期与实测**：
  - 两份整合包报告仅对完整的 20 人档输出数值差值（`18.93 -> 16.82` TPS 等）；40 人档因基准在准备阶段中断（`13/40`，`10.21s`）被单列提示且不补零；旧报告缺失的 `StressBench 版本`、`preload_concurrency`、`modpack_id`、`目标 Tick 速率` 均标为 `未知`；结论明确提示两次单轮结果不能证明哪种并发更优。
  - 路径穿越输入全部被 `ReportHistory.sanitizeRunId` 拒绝，读写严格限定在 `reports/` 内。
- **证据位置**：`Phase2And3Test.compareRealLegacyModpackReportsSkipsInterrupted40BotTierAndWarnsSingleRound`、`Phase2And3Test.pathTraversalIsBlockedInReportHistoryAndCompare`、`smoke_test.ps1` Case 17。

---

## 三、新增功能验证

| 功能 | 验证方式 | 实测结果 |
| --- | --- | --- |
| 交互式聊天菜单 `/stresstest` 与控制台纯文本等价操作 | JUnit + 隔离服控制台 Case 17 | 控制台输出精简状态与命令，游戏内生成含点击/建议/悬停提示的组件；保留 `help` 与 Brigadier 补全 |
| 快捷预设 `quick` / `normal` / `heavy` 与只读 `preview` | JUnit + 隔离服 Case 15 | `preview` 展示 8 项信息且 0 区块/0 假人/0 标记；`heavy` 与超额计划拦截普通 `confirm` 防绕过 |
| 真实 5 秒时间窗口 `LiveTickTracker` 与增强 `status` | JUnit + 隔离服 Case 1/6/13 | 20 TPS 降至 5 TPS 后 5.2s 准确收敛为 `5.00 TPS`（不再沿用固定 100 Tick 缓冲区）；`status` 展示档位/轮次/预计剩余基础时间与额外准备/暂停耗时 |
| 独立离线 HTML 可视化报告与关服异步落盘 | JUnit + 隔离服 12 组产物 + `node --check` | 12 组 CSV/MD/HTML/Meta 与 `latest.log` 全部一致；零 `http://`/`https://` 外部请求；XSS 动态字符转义通过；空样本与截断样本正常渲染；内联 JS 语法零错误 |
| 纯服务端中英文双语 (`zh_cn` / `en_us`) | JUnit + 隔离服 Case 17 | 中英文键集 100% 对齐，缺失键自动回退；切换 `en_us` 后菜单、提示、Markdown 与 HTML 均为英文，命令名与 55 列 CSV 表头保持稳定 |

---

## 四、未验证项与已知限制

1. **未接入真人 Minecraft 客户端**：本次隔离服实机验证均由服务端控制台自动化驱动，未在真人客户端游戏窗口内人工点击聊天菜单按钮、检查悬停提示排版或查看动作栏显示效果（按钮组件数据结构与权限隔离已由 JUnit 覆盖）。
2. **浏览器测试范围**　使用桌面 Chrome 在 1350 px 和 390 px 宽度分别加载全部 12 份离线 HTML 报告。24 次检查均通过，覆盖页内导航、筛选、图表悬停、页面宽度与外部网络请求。抽查了中文桌面和英文窄屏截图。尚未在实体手机或其他浏览器上测试。
3. **未进行 30–60 分钟多轮长测与满负载物理 CPU 饱和测试**：过载暂停与暂停期 5 秒紧急熔断均通过测试副本的 `/tick rate 15` / `/tick rate 5` 验证控制逻辑；未在 66 模组整合包上重跑 30 分钟长测。
