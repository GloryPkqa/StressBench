# StressBench

**Minecraft 1.21.1 · NeoForge · Java 21 · 纯服务端**

把视距从 8 调到 6，跑图时还会卡吗？StressBench 让假人按计划分批进服，在相同人数下重复测试。你可以直接在游戏里对比两次结果，也可以打开离线报告，找出哪一档、哪一轮开始掉速。

[下载 StressBench 1.2.1](https://github.com/GloryPkqa/StressBench/releases/download/v1.2.1/stressbench-1.2.1-neoforge-1.21.1.jar) · [下载必需的 BedSheet](https://modrinth.com/mod/bedsheet/version/HbBAModY) · [更新记录](https://github.com/GloryPkqa/StressBench/releases) · [配置示例](docs/stressbench.toml.example) · [English quickstart](#english-quickstart)

![混合场景下 4 人和 8 人档各测三轮。8 人档第 2 轮最低五秒 TPS 降至 13，最长 Tick 达到 1509 毫秒。](docs/images/report-preview.svg)

**平均值会掩盖短时卡顿。** 图中 `8b#2` 是 8 个假人的第 2 轮。整轮平均 **18.54 TPS**，最差的 5 秒只有 **13.00 TPS**，最慢的一个 Tick 用了 **1.51 秒**。图表取自 [1.2.1 候选包的隔离服实测](docs/verification-1.2.1.md)，每轮采样 5 分钟。

## 第一次试跑

> [!WARNING]
> 请使用独立测试服和可丢弃的世界副本。压测会生成区块，也可能留下 `sb_bot_*` 玩家数据。停止测试会清理本次假人和区块票，已生成的世界数据仍会保留。

1. **安装。** 停服，把上方的 StressBench 和 BedSheet 两个 JAR 放进服务端 `mods/`，同一模组只留一个版本。实测环境为 NeoForge `21.1.268`、BedSheet `0.2.1`、Java `21`。客户端无需安装，服务端也无需安装 Spark。
2. **预览。** 开服后，OP 等级 2 及以上的玩家输入 `/stresstest` 打开聊天菜单。也可以直接执行下面两条命令。服务端控制台省略开头的 `/`。

   ```text
   /stresstest mode mixed
   /stresstest preview quick
   ```

3. **开始。** 预览只显示计划，不会加入假人。核对人数、名额和地图提示后，在 **60 秒内**点击启动，或复制预览里带编号的 `stresstest start preview` 命令。遇到旧图或超额提示时，先确认风险再按提示操作。
4. **看进度。** 假人数量依次为 **2 → 4 → 6** 个。每档预热 10 秒、采样 30 秒，合计约 2 分钟，另计区块准备和暂停时间。`/stresstest status` 查看进度，**`/stresstest stop` 随时停测**。
5. **看结果。** 结束后输入 `/stresstest last` 看摘要。把服务器 `reports/` 下对应的 `stress_report_<ID>.html` 下载到本机，双击即可离线查看图表和逐轮明细。

首次建议用 `preview quick`。直接输入不带参数的 `/stresstest start` 会使用配置中的默认阶梯，出厂设置从 **10** 个假人起步，最高到 **120** 个。

## 怎么测一次配置改动

以对比视距 8 和 6 为例。先从同一份未测试的存档复制两份世界，固定模拟距离、模组版本、JVM 参数和目标速率（20 TPS）。两次只改 `server.properties` 的 `view-distance`，依次运行，避免两个服务端抢占资源。

**先测视距 8。** 将 `config/stressbench.toml` 中 `[default_ladder]` 下已有的 `samples_per_tier` 改成 `3`。使用视距 8 的副本，依次输入以下命令，再从预览启动。

```text
/stresstest mode mixed
/stresstest name vd8
/stresstest preview 4 4 8 45 15
```

五个数字依次表示起始人数、每档增加人数、人数上限、采样秒数、预热秒数。这次会测 **4 人和 8 人**两档，每档 3 轮，每轮先预热 15 秒、再采样 45 秒。两档合计约 6 分钟，另计准备和暂停时间。

**再测视距 6。** 换用另一份副本，保留相同采样配置，重新执行上面的命令，把名称改为 `vd6`。如果用了两个服务端目录，把两次报告按原文件名各保留一整套，放到同一个 `reports/` 下。

**比较结果。** 用 `history` 找到两次测试的 ID，替换下面的占位符（含尖括号）。基准放在前面，新结果放在后面。

```text
/stresstest history 10
/stresstest compare <vd8的ID> <vd6的ID>
```

先对齐**同场景、同人数**的结果。如果第二次步行假人被地形卡住，跑过的距离少了很多，即使 TPS 升高，也应该换一组可比的样本再下结论。建议在两次测试中都使用控制台操作，避免额外玩家干扰采样。

## 怎么读报告

| 想知道什么 | 看哪里 |
| --- | --- |
| 大部分时间跑得动吗？ | 目标 20 TPS 时，每个 Tick 有 50 ms 的时间预算。MSPT P95 为 42 ms，表示约 95% 的 Tick 耗时不超过 42 ms。 |
| 平均 TPS 很高，为什么还会卡？ | 看最低 5 秒 TPS、MSPT P99、最长单 Tick 和超过 50 ms 的比例，区分偶发尖峰与持续掉速。 |
| 这一档能稳定复现吗？ | 区分「本次达标」与「已重复验证」。后者要求至少 3 轮、每轮至少 30 秒，还要通过完整性、干扰和稳定性等检查。`quick` 每档只跑一轮。 |
| 假人真的在跑图吗？ | 看步行位移达标人数和平均水平位移。位移按采样起点和终点的直线距离计算，绕回原地也会偏低。驻留假人触发 AFK 与步行受阻会分开标注。 |
| 数据缺失怎么办？ | 告警源显示 `NA` 表示该指标未被监测，不能当成零次告警。测试中断时先看停止原因和保护触发窗口。 |

**测试边界**　服内假人能触发区块加载和实体计算，但无法复现真实客户端的网络开销、容器交互、红石机器操作和战斗。报告只给出实测假人档位，不按比例换算真人上限。目标速率偏离 20 TPS 或中途调速的实验会保留数据，单独标注。

<details>
<summary><strong>报告文件与历史兼容</strong></summary>

同一次测试的四个文件共享一个 ID，都保存在服务端 `reports/` 下。

| 文件 | 用途 |
| --- | --- |
| `stress_report_<ID>.html` | 独立离线网页，含摘要、趋势图、逐轮筛选和告警，无需联网 |
| `stress_report_<ID>.md` | 便于分享和归档的文字摘要与明细 |
| `stress_results_<ID>.csv` | 55 列原始统计，UTF-8 BOM，可用 Excel 或脚本读取 |
| `stress_meta_<ID>.json` | 版本、场景、整合包标识、视距、模拟距离、目标速率和紧急保护触发信息 |

旧报告缺少的环境信息会显示为未知。历史列表会跳过损坏或不完整的记录并提示原因。翻页命令绑定原报告 ID，即使有新测试完成也不会切换到新报告。

</details>

## 预设与场景

| 预设 | 假人数 | 每轮预热 / 采样 | 每档轮数 |
| --- | --- | --- | --- |
| `quick` | 2 → 4 → 6 | 10 秒 / 30 秒 | 固定 1 轮 |
| `normal` | 10 → 50，每档加 10 | 15 秒 / 45 秒 | 跟随 `samples_per_tier` |
| `heavy` | 20 → 120，每档加 20 | 15 秒 / 60 秒 | 跟随 `samples_per_tier`，需显式确认 `heavy` |

| 场景模式 | 假人活动 | 对比时关注 |
| --- | --- | --- |
| `explore` | 分散出发，错开步行输入 | 新区块生成、地形阻挡和实际水平位移 |
| `idle` | 分散驻留 | 分散区块常驻开销、刷怪与实体 |
| `cluster` | 聚集在主世界出生点附近 | 视距重叠时的常驻负载 |
| `mixed` | 奇数分散步行，偶数聚集驻留 | 混合活动下的表现 |

用 `/stresstest mode idle` 等命令切换场景。手选场景在 `reload` 后仍然生效，`/stresstest mode default` 恢复跟随配置。步行假人遇到障碍会尝试转向，狭窄地形仍可能困住它们。

<details>
<summary><strong>展开查看全部常用命令</strong></summary>

| 指令 | 说明 |
| --- | --- |
| `/stresstest`（或 `menu`） | 打开原版可点击聊天菜单（控制台显示精简状态与命令） |
| `/stresstest help` | 显示完整指令帮助 |
| `/stresstest preview [default\|config\|quick\|normal\|heavy\|<起始> <步进> <上限> <采样s> [预热s]]` | 只读预览计划、基础时长、名额、地图风险与过载策略 |
| `/stresstest start preview <编号>` | 启动本人刚预览的计划，60 秒内有效，高风险操作仍需确认 |
| `/stresstest quick \| normal \| heavy [名称]` | 启动对应预设（`heavy` 需显式确认） |
| `/stresstest start` / `/stresstest start config` | 按默认阶梯开跑（前者尊重手选场景，后者强制按配置 `default_mode`） |
| `/stresstest start <起始> <步进> <上限> <采样秒数> [预热秒数]` | 自定义阶梯压测 |
| `/stresstest mode explore \| idle \| cluster \| mixed \| default` | 切换场景或恢复配置默认场景 |
| `/stresstest confirm [编号] [heavy] [overlimit]`（别名 `continue` / `yes`） | 确认待启动计划或继续过载暂停 |
| `/stresstest cancel [编号]`（别名 `no`） | 仅取消待确认启动或结束过载暂停（采样中不误停） |
| `/stresstest stop` | 随时安全停止压测、清理假人并导出报告 |
| `/stresstest status` | 查看档位、轮次、人数、阶段耗时、预计剩余基础时间、额外准备/暂停耗时及真实近 5 秒 TPS/MSPT |
| `/stresstest last` / `report <ID> [页码]` / `history [数量]` / `compare [基准ID] [对比ID] [页码]` | 查看精简摘要、按报告 ID 分页查看明细、历史列表与同档分页对比 |
| `/stresstest name <名称\|clear>` | 为下一次测试命名或清除名称 |
| `/stresstest monitor [on\|off\|status]` | 管理员订阅或关闭实时进度与动作栏推送 |
| `/stresstest lang zh_cn \| en_us` | 切换服务端简体中文 / 英文输出与报告语言 |
| `/stresstest reload` / `/stresstest cleanup` | 校验并重载配置 / 待命时清理本控制器残留假人 |

</details>

<details>
<summary><strong>升级、权限与过载保护</strong></summary>

- **升级**　1.0.3、1.1.x 和 1.2.0 的配置可以沿用。缺失的新字段取默认值。对照[示例](docs/stressbench.toml.example)修改已有键，避免重复添加。拼写、范围或人数冲突会阻止新测试，修正后用 `/stresstest reload` 检查。
- **预览与确认**　启动编号仅限本人使用一次。改名、切换场景、更改配置或名额变化后请重新预览。默认按剩余名额检查，专用测试服若确需超额，按提示确认 `overlimit`。
- **通知**　详细进度和动作栏发给发起人及开启 `monitor on` 的管理员。普通玩家只收到简短的开始和结束提示。
- **停测**　`no` 和 `cancel` 只用于待确认或过载暂停。正式采样中用 `stop`，未完成的轮次会保留并标明中断。
- **紧急保护**　准备、预热、采样、换轮和暂停共用滚动 5 秒窗口。完整窗口内 TPS 低于 10 或平均 MSPT 超过 85 ms 会触发保护，采样时还会检查堆内存峰值。主线程阻塞时无法立即执行清理，需等它恢复执行。

</details>

## English quickstart

StressBench is a server-side benchmark for **Minecraft 1.21.1, NeoForge 21.1.x and Java 21**. Install [StressBench 1.2.1](https://github.com/GloryPkqa/StressBench/releases/tag/v1.2.1) and [BedSheet 0.2.1](https://modrinth.com/mod/bedsheet/version/HbBAModY) in the server's `mods/` folder. Clients need no extra mods.

Use a **disposable test world**. Generated chunks and bot player data can persist. As an operator (level 2+) run the commands below, or omit the leading slash in the server console. The language setting applies server-wide and to new reports.

```text
/stresstest lang en_us
/stresstest mode mixed
/stresstest preview quick
```

Review the plan and start it within 60 seconds using the button or numbered command shown. The quick preset tests 2, 4 and 6 bots for one round each. Use `/stresstest stop` to end the run early and `/stresstest last` to see the summary. Open `reports/stress_report_<ID>.html` offline. For repeatable comparisons, use a custom ladder with at least three 30-second samples per tier. Compare runs with `/stresstest compare <baseId> <candidateId>`. Bot counts do not predict real-player capacity.

## 构建与验证

安装 JDK 21，在项目根目录运行 `.\gradlew.bat build`（Windows）或 `./gradlew build`（Linux / macOS）。构建会运行单元测试，输出 `build/libs/stressbench-1.2.1-neoforge-1.21.1.jar`。BedSheet 需单独安装。

[1.2.1 验证记录](docs/verification-1.2.1.md) · [1.2.0 验证记录](docs/verification-1.2.0.md) · [开发交接](HANDOFF.md) · [MIT License](LICENSE)
