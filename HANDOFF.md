# StressBench 1.1.1 项目交接

当前项目面向 Minecraft 1.21.1、NeoForge 21.1.268、BedSheet 0.2.1 和 JDK 21。纯服务端运行，OP 权限 2 或控制台手动启动。先看 [服主使用说明](README.md)、[实测记录](docs/verification-1.1.1.md) 和 [社区项目对比](docs/related-projects.md)。

## 当前交付

- 默认构建产物为 `build/libs/stressbench-1.1.1-neoforge-1.21.1.jar`。本地保留的 `dist/` 是旧交接包。测试服只装一个 StressBench 版本，另装 BedSheet。
- 1.0.3 的配置可以继续使用。首次生成的配置包含 `samples_per_tier = 1`。已有文件不会自动重写，需要重复时在 `[default_ladder]` 中设置 1 到 5。
- 1.1.0 改变了移动、区块负载和采样方法。不要把 1.0.x 的结果与新版结果合并拟合。报告不再按固定比例推算真人在线人数。
- `docs/examples/` 下 20261223 开头的时间戳属于 1.0.3 历史样例，20261224 的样例按版本见各自验证记录。源码仓库为 [GloryPkqa/StressBench](https://github.com/GloryPkqa/StressBench)，旧版预编译 JAR 见 [v1.1.0 Release](https://github.com/GloryPkqa/StressBench/releases/tag/v1.1.0)。

## 代码入口

源码位于 `src/main/java/com/pkqa/stressbench/`，测试位于 `src/test/java/com/pkqa/stressbench/`。

| 入口 | 职责 |
| --- | --- |
| `StressBenchMod`、`StressBenchCommands` | 注册 NeoForge 事件、命令、Tick 前后回调和关服处理 |
| `StressBenchConfig` | 读取配置、约束范围并生成默认文件。新字段同步更新 [示例配置](docs/stressbench.toml.example) |
| `StressBenchController` | 档位、轮次、旧图确认、假人生命周期、CPU 线程和快照 |
| `Scenario`、`GroundBot` | 布局、落点筛选、重力、输入与位移 |
| `PlacementQueue`、`LoadGuard` | 限制同时预加载的区块数，逐 Tick 放置与释放，按阶段检查 5 秒紧急阈值 |
| `PlacementQueueTest` | 并发上限、乱序就绪、停止、失败、超时、负载窗口和配置边界 |
| `TickWindow` | 正式采样期间的 Tick 内耗时、相邻间隔和 5 秒滑动窗口 |
| `AlertMonitor` | 在测试期间接入 Log4j，按来源、级别、假人名和轮次计数，停止时解除监听 |
| `Trial`、`TierMetrics`、`TierSummary` | 每轮的观测值与评级、每档的最差评级与质量提示、CSV 和 Markdown |
| `StressBenchTest` | 元数据、配置、计时边界、模式布局、日志过滤、汇总和报告回归测试 |

### 运行约束

1. 无参数 `start` 读取默认模式，自定义阶梯保留手动模式。运行时禁止换模式和重载配置。旧图确认挂起时切换模式会取消待启动的测试。含步行的场景共用旧图检测，包含会话标记、世界根目录的 `stressbench_world_dirty.txt` 和部分路线区域文件。命中后等待 60 秒，超时取消。
2. 状态为待命 → 准备假人 → 预热 → 正式采样 → 重复预热、升档、等确认或结束。新一轮不重新放置假人。过载档不强制凑足重复次数，按配置优先暂停或结束。关服或手动停止保留已采到的 Tick，并标记该轮中断。
3. 假人名为 `sb_bot_1` 起的序号。只对登记的同一实体计数和清理。若名字被占用，不接管占名者。落点或人数不足时停止加压。其他 BedSheet 假人和真人按采样快照记录峰值。
4. 分散模式以原点为中心，半径为 `500 + 260 × √i`，角度为 `i × 2.3999632297` 弧度。聚集以主世界出生点为中心，半径为 `3.5 × √i`。混合模式下，奇数走分散路线，偶数按编号除以二聚集驻留。初始落点在目标区块内找可站立位置，可回退到水面。使用生存模式、正常重力、抗性、饱和和水下呼吸。
5. 使用 BedSheet 的 `EntityPlayerActionPack`，按 `(7 × i) % 20` 错开启动与方向检查。遇障碍尝试跳跃，停滞时换方向，不保证直线路径或恒定速度。水平净位移是起止点距离，不能当作累计行程。驻留者也可能受水流、碰撞影响。
6. 准备耗时、5 秒紧急熔断和正式采样使用单调时钟。每轮 N 个有效 Tick 有 N−1 个相邻间隔，间隔中包含主动等待和其他执行时间。首个 Tick 不借用预热数据。MSPT 是事件内耗时，区块净增是采样起止快照差。CPU 仍在后台线程读取。
7. 告警只接收 BetterGuard 的飞行 WARN 与 NeoEssentials 的进入 AFK 消息。同一次飞行的 INFO 不重复计数。按预热和正式采样分别统计进入 AFK 的人数，另保留跨轮去重的累计人数。累计值表示曾经进入过 AFK，不表示当前状态。不抑制第三方日志或踢人。不同版本、日志过滤和异步输出可能影响边界计数。
8. 每档汇总要求轮次齐全、目标人数达成且步行者没有全部停滞。按最差一轮给出流畅和可用的最高实测档。带干扰的结果仍有评级，比较时需复核。单轮短于 30 秒、少于 3 轮、TPS 极差超过 1 或 P95 极差超过其均值的 15% 会分别提示。它们是复测提示，不代表统计置信度。

### 1.1.1 的准备与熔断逻辑

- `start` 只创建队列。每个 Post 最多新申请一张票，轮询所有未完成项，最多放置一个假人。Minecraft 主线程的 `getChunk` 和 `getChunkFuture` 都有阻塞路径，准备逻辑只用 `getChunkNow` 检查中心及 3×3 邻域。落点搜索直接使用已加载区块。
- 票键包含独立票类型、区块、半径和假人编号，同一块内的不同请求分别释放。准备、关服、异常和手动停止共用 `finishPlacement`。角色创建和世界访问都保留在服务端线程。
- 每档到齐后再预热，重复轮次不重复放置。准备期的警告并入预热。准备过程中断时 Markdown 单列已加入人数和耗时，不虚构采样行。CSV 保持 1.1.0 的 55 列。
- 在准备、预热和正式采样阶段分别检查 5 秒非重叠窗口。TPS < 10 或 MSPT 均值 > 85 ms 时停止。原有采样汇总时的堆峰值 > 95% 熔断仍生效。发出停服或停止指令不会取消 Minecraft 已调度的世界生成任务，但不会再从旧队列加入假人。

## 历史版本与构建约束

| 版本 | 实机发现的问题 | 已落地的修复 |
| --- | --- | --- |
| `1.0.0` | 初始版本，9950X 实机压测跑通 | 阶梯加压、双模式、自定义过载暂停确认、CSV/MD 报告 |
| `1.0.1` | 先执行 `/stresstest mode idle` 再跑自定义阶梯 `start 20 20 120 45 20`，内部重载配置把模式重置回了 `explore` | `reloadConfig(server, boolean applyDefaultMode)`，`startCustomTest` 传 `false` 保留手动模式 |
| `1.0.2` | **重大发现（Spark 火焰图实锤）**：在 32 线程 Windows 9950X 上，主线程里调 `osBean.getProcessCpuLoad()` + `getCpuLoad()` 吃掉了 **13%~16% 的 MC 主线程 CPU**！同时起始档就过载时报告写“最佳承载 0 假人”容易误解 | 1) CPU 采样挪到后台守护线程 `stressbench-cpu-sampler`；<br>2) 无真人在线时跳过 `sendActionBarProgress` 的全服实体快照；<br>3) 低于起始档改为显示 `< N 假人 (低于本次起始档)` |
| `1.0.3` | 假人固定出生点与路径导致复用旧图跑 `explore` 时大量读取硬盘旧区块而非现场生成，跑图成绩虚高 | 新增 `explore` 脏图三重检测 + 强烈警告 + 60 秒二次确认（`confirm`/`cancel`）+ 报告标注地图状态（`idle` 不受影响直接放行） |

### Windows 构建要点

1. 若 PATH 默认指向 Java 8，请将 `JAVA_HOME` 和 PATH 指向 JDK 21。Gradle 验证使用 Temurin JDK 21。旧脚本使用 `JAVA_HOME` 或 `-JdkBin` 指定的 JDK 21+，按 `--release 21` 编译。
2. **NeoForge 1.21.1 类路径顺序坑**：使用服务端 `libraries/` 直接 `javac` 编译时，必须把：
   - `libraries/net/neoforged/neoforge/21.1.268/neoforge-21.1.268-server.jar`
   - `libraries/net/minecraft/server/1.21.1-20240808.144430/server-1.21.1-20240808.144430-srg.jar`（NeoForge 1.21.1 里这个才是 Mojang 映射完整服务端类！）
   - `libraries/net/neoforged/neoforge/21.1.268/neoforge-21.1.268-universal.jar`
   排在最前面，并且**排除**原始混淆的 `server-1.21.1.jar`、`*-slim.jar`、`*-unpacked.jar`。`scripts/build.ps1` 已帮你处理好。
3. **PowerShell 5.1 编码坑**：Windows PowerShell 5.1 执行含中文的 `.ps1` 脚本必须保存为 **UTF-8 WITH BOM (`EF BB BF`)**，否则会报解析错误；`.bat` 则保持纯 ASCII。


## 构建与复测

### 在项目根目录编译

```powershell
.\gradlew.bat clean build
```

Gradle 从 Maven 仓库获取依赖，首次构建需要联网。项目使用 [NeoForge 1.21.1 MDK](https://github.com/NeoForgeMDKs/MDK-1.21.1-ModDevGradle) 的配置思路，保留 [模板许可](TEMPLATE_LICENSE.txt)。[BedSheet 0.2.1](https://modrinth.com/mod/bedsheet/version/HbBAModY) 固定到 Modrinth 文件 ID `HbBAModY`。服务端仍需单独安装 BedSheet。

- 修改 `gradle.properties` 的 `mod_version` 即可同步 JAR 文件名和包内版本。源文件 `neoforge.mods.toml` 使用占位符，勿把未处理的模板直接打包。
- Windows 运行测试出现 `GradleWorkerMain` 找不到时，先检查 `GRADLE_USER_HOME`。本次验证将缓存路径切换为纯英文后通过。需要代理的网络请在本机配置，项目不保存代理地址或凭据。
- 兼容脚本 `scripts\build.ps1` 仍依赖相邻测试服。它默认读取相同的版本配置，传入 `-Version` 可临时覆盖文件名和包内版本。中间文件写入 `build\legacy`，要保留旧包时用 `-OutputDir` 指定单独目录。

### 在独立测试服复测

1. 在当次任务的 `work/` 下创建空目录。从已有测试环境复制 `jre-21/`、`libraries/`、`user_jvm_args.txt`、已生效的 `eula.txt` 和 `mods/` 下的 BedSheet 0.2.1。各目录均用独立副本，避免链接回原服。
2. 在副本的 `server.properties` 中设置 `server-ip=127.0.0.1`、空闲端口和 `level-name=world_stress`。基础冒烟测试使用视距 6、模拟距离 4，默认每档采样一轮。
3. 执行 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\smoke_test.ps1 -ServerDir $testServer`，其中 `$testServer` 为该副本的绝对路径。默认读取 `build/libs/` 下的 StressBench JAR，存在多个版本时按 `gradle.properties` 筛选，也可用 `-JarPath` 显式指定。脚本临时使用 2–4 GB 堆，退出时恢复 JVM 参数文件。再次复测请使用新的空白副本。
4. 检查 5 个 `[PASS]`、`[DONE] ExitCode=0`、三组报告的模式、地图状态、实际假人数、位移和间隔样本数。

追加 `-Extended` 会测试准备中止、降速暂停再继续、提前熔断和恢复。脚本用 `tick rate` 改变测试副本的目标速率，只适合一次性副本。可选 `-ClusterMax 200` 逐档增加到 200 人，要求副本配置 `max-players` 不低于目标。大档位会增加本机负载，请单独运行。

`.github/workflows/verify.yml` 用 JDK 21 执行构建、JUnit 及 JAR 元数据检查，不启动游戏服，不发布 Release。

## 后续工作

- 对照相同种子、整合包、视距与机器环境，另做分散驻留长测。验证运行数分钟后的 AFK 行为、踢出策略以及更复杂地形下的位移分布。不要关闭反作弊来消除告警。
- 持续跟踪首次假人登录和存档保存时的 Tick 尖峰。分批准备不能消除第三方模组在玩家登录时执行的同步操作。
- 目前仅观察指定来源与消息格式。确认期间、测试结束后、日志被过滤时，缺少事件不代表没有发生。可评估基于公开事件的兼容方式。
- 后续可做中英文资源、分场景的多份 CSV 对比和独立发布流程。BedSheet 仍是硬依赖。
