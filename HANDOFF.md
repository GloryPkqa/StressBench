# StressBench 1.2.0 项目交接

当前项目面向 Minecraft 1.21.1、NeoForge 21.1.268、BedSheet 0.2.1 和 JDK 21。纯服务端运行，OP 权限等级 2 或控制台手动触发。详见 [使用说明](README.md)、[1.2.0 验证记录](docs/verification-1.2.0.md)、[1.1.1 验证记录](docs/verification-1.1.1.md) 和 [社区项目对比](docs/related-projects.md)。

## 当前交付

- 默认构建产物：`build/libs/stressbench-1.2.0-neoforge-1.21.1.jar`（本地保留历史版本 JAR；清理构建请在独立副本执行）。服务端需单独安装 BedSheet 0.2.1，不得将 BedSheet 或游戏类打入 StressBench JAR。
- 1.0.3 / 1.1.0 / 1.1.1 的配置文件可继续使用，缺失的 1.2.0 `[general]` 字段（`language`、`allow_exceed_max_players`、`modpack_id`）自动取默认值；但存在拼写错误、越界、非法布尔值、重复键或人数冲突时将明确报错并阻止启动。
- 每次测试在 `reports/` 下生成四件套：`stress_results_<ID>.csv`（保持原 55 列顺序与稳定表头）、`stress_report_<ID>.md`、`stress_report_<ID>.html`（零外部请求离线可视化）、`stress_meta_<ID>.json`（`schemaVersion: "1.2.0"`）。旧版 1.0.x / 1.1.x 报告可直接被 `last` / `history` / `compare` 读取，未记录字段标为“未知”。

## 代码入口

源码位于 `src/main/java/com/pkqa/stressbench/`，语言资源位于 `src/main/resources/stressbench/lang/`，单元测试位于 `src/test/java/com/pkqa/stressbench/`。

| 入口 | 职责 |
| --- | --- |
| `StressBenchMod`、`StressBenchCommands` | 注册 NeoForge 事件与全部 `/stresstest` 子命令、补全、Tick 前后回调及关服落盘 |
| `ServerAccess`、`MinecraftServerAccess` | 纯 Java 服务端抽象接口与 Minecraft/BedSheet 适配层，隔离主逻辑以便 JUnit 确定性测试 |
| `StressBenchController`、`StressBenchEngine` | 控制器外观与纯 Java 核心状态机：计划快照、风险门禁、令牌确认、暂停紧急熔断、权限与订阅隔离、异步报告与历史命令 |
| `StressBenchConfig` | 逐行 TOML 严格校验（行号、重复键、Levenshtein 拼写建议、范围与逻辑冲突）、不可变快照与默认模板 |
| `StressBenchI18n`、`zh_cn.properties`、`en_us.properties` | 纯服务端简体中文 / 英文翻译表、缺失键回退与时长格式化 |
| `LiveTickTracker` | 真实单调时钟 5 秒滑动窗口 TPS / MSPT 统计（修复低 TPS 下固定 100 Tick 窗口失真） |
| `Scenario`、`GroundBot` | 确定性路线布局、落点筛选、重力、BedSheet 移动输入与位移统计 |
| `PlacementQueue`、`LoadGuard` | 限制并发区块票、每 Tick 最多放置 1 个假人、按阶段独立运行 5 秒紧急保护窗口 |
| `TickWindow`、`AlertMonitor` | 正式采样耗时与间隔记录；测试期间接入 Log4j 观察 BetterGuard 飞行 WARN 与 NeoEssentials AFK |
| `Trial`、`TierSummary`、`TierMetrics` | 单轮与单档汇总、尖峰/5s 掉速/短测检测、“本次达标”与“已重复验证”分离、55 列 CSV 与双语 Markdown |
| `HtmlReportRenderer` | 零依赖离线 HTML5 + 内联 SVG 图表渲染、动态内容 XSS 转义、空样本/截断/尖峰展示 |
| `ReportHistory` | `reports/` 沙箱路径校验（防路径穿越与符号链接）、旁车 JSON 读写、旧报告解析与同档对比 |
| `PlacementQueueTest`、`StressBenchTest` | 保留原 23 项核心单元测试覆盖（4 处随严格校验/未测范围语义更新断言） |
| `FakeServerHarness`、`Phase1RegressionTest`、`Phase2And3Test` | 1.2.0 确定性测试框架、评审 1–7 项回归测试及第二/三阶段 10 项功能与安全测试 |

## 1.2.0 关键运行约束

1. **统一校验与名额保护**：配置和命令共用 `StressBenchConfig.validateLadderParams`，拒绝 `start > max` 及越界参数。启动前按 `max-players - (真人 + 其他假人)` 检查剩余名额，确认、升档、`continue` 和每次放入假人前复查。通过对象身份排除本次已放入的假人。准备中名额不足时释放区块票并清理本次假人。默认保护剩余名额，超额测试须显式确认 `overlimit` 或配置 `allow_exceed_max_players = true`。
2. **手选场景与配置快照**：`manualMode` 独立于 `config.defaultMode`，对无参数 `start`、自定义 `start` 和预设均生效且不被 `reload` 覆盖；`/stresstest mode default` 恢复跟随配置，`/stresstest start config` 强制使用配置默认场景。每次启动先校验配置并冻结 `RunPlan.configSnapshot`，`start preview <编号>` 只接受当前操作者最近 60 秒内的单次预览，重新检查配置哈希与名额。直接 `start` 仍创建新计划。待确认期间配置文件哈希变更会失效原计划。
3. **待确认令牌与防绕过**：`PendingStart` 和 `WAITING_CONFIRM` 均绑定递增编号（`pN` / `wN`）和发起者。待确认期间禁止第二次 `start` 覆盖；过期或编号不匹配的旧按钮会被拒绝；不同管理员执行裸 `confirm`/`cancel` 会被拒绝并提示查看 `status` 后显式带编号操作；含 `heavy` 或 `overlimit` 风险的计划无法被普通旧图确认绕过。
4. **延迟写入旧图标记**：仅在 `PlacementQueue` 实际向服务端申请第一张 `PLACEMENT_TICKET` 区块票时才标记 `sessionWorldTouched` 并写入 `stressbench_world_dirty.txt`。预览、无效参数、待确认取消或在首张票申请前停止均不污染空白新图。
5. **暂停期紧急保护与停止语义**：进入 `WAITING_CONFIRM` 时重置独立 5 秒 `LoadGuard` 窗口，即便 `custom_confirm_timeout_seconds = 0`，持续 TPS < 10 或平均 MSPT > 85 ms 也会自动清理假人、释放区块票并出表注明阶段。`no`/`cancel` 仅对确认与暂停态生效；`stop` 随时安全结束；截断轮次标为 `采样未完成` 且不计入达标档。
6. **权限隔离与异步 I/O**：每条命令执行时重新验证 OP 等级 2 或控制台权限。详细进度、动作栏、确认按钮和报告路径只发给发起人（需仍具权限且未静音）和已订阅 `/stresstest monitor on` 的管理员；普通玩家只看简短开始/结束提示。CSV/MD/HTML/Meta 写入与历史目录扫描运行在单线程守护线程池 `stressbench-report-io`，不阻塞主线程，`onServerStopping` 会等待所有待写任务落盘后返回。

## 构建与复测

### 离线编译与测试

在项目根目录运行（使用 JDK 21，保留原有 `build/libs/` 历史 JAR 时不要加 `clean`）：

```powershell
.\gradlew.bat --offline build
```

如需验证全新清理构建的一致性，请将源码复制到独立工作目录后执行 `.\gradlew.bat --offline --no-daemon clean build`，比对输出 JAR 的 SHA-256。旧版兼容脚本 `scripts\build.ps1` 仍可用于基于本地 NeoForge 服务端库编译。

### 在独立空白测试服复测

1. 在 D 盘临时工作目录创建空白副本，仅复制 `jre-21/`、`libraries/`、`user_jvm_args.txt`、已同意的 `eula.txt` 与 `mods/bedsheet-*.jar`（不复制旧 StressBench JAR、世界、日志或报告，不使用符号链接）。
2. `server.properties` 设置 `server-ip=127.0.0.1`、本地空闲端口、`level-name=world_stress`、`enable-rcon=false`、`enable-query=false`、`max-players=12`、`view-distance=6`、`simulation-distance=4`。
3. 执行扩展冒烟与 1.2.0 全量回归脚本（共 17 项实机用例 + 12 组四件套产物校验）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\smoke_test.ps1 -ServerDir <测试副本绝对路径> -Extended
```

注意：`scripts\smoke_test.ps1` 包含中文，Windows PowerShell 5.1 要求该文件必须保持 **UTF-8 WITH BOM (`EF BB BF`)** 编码。`.github/workflows/verify.yml` 会检查 JAR 版本、服务端依赖、核心类与中英文语言资源文件且排除任何误打包依赖。

## 已知边界与后续建议

- 本次实机回归通过控制台驱动独立 NeoForge 1.21.1 服务端完成，未连接真人 Minecraft 客户端实测聊天按钮点击、悬停提示与动作栏渲染（相关消息结构、权限与按钮指令已通过 JUnit 断言覆盖）。
- 12 份离线 HTML 报告已在 Chrome 的 1350 px 和 390 px 窗口下检查导航、筛选、悬停提示、页面宽度和网络请求。抽查了中英文截图，未使用实体手机。
- 仍建议在正式更新整合包前，于独立副本进行 30–60 分钟多轮（`samples_per_tier >= 3`）长测以验证长期 AFK、反作弊与周期性存档尖峰。
