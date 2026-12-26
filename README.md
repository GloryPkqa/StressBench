# StressBench 1.2.1

适用于 **NeoForge 1.21.1** 的纯服务端阶梯压测 Mod，客户端无需安装。提供交互式聊天菜单、快捷预设、启动前风险预览、严格配置校验、跨阶段连续 5 秒紧急保护、离线 HTML 可视化报告、损坏/孤立历史报告容错、绑定报告 ID 的分页查看、历史同档对比以及服务端简体中文 / 英文双语界面。

**它能回答什么？** 例如在同一份测试存档下，调整视距或整合包配置后，20 个假人在相同场景中的 TPS、MSPT P95、最长单 Tick 尖峰和准备耗时是否改善。服内假人不含真实客户端网络开销，也不会操作容器、开启红石机器或组织战斗。报告只展示实测假人档位，不按固定比例推算真人上限。

## 快速上手（请务必在独立测试服使用）

停服后将 `stressbench-1.2.1-neoforge-1.21.1.jar` 与 [BedSheet](https://modrinth.com/mod/bedsheet) `0.2.x` 放入测试服 `mods/`（同一模组只留一个版本）。建议使用独立空白世界，避免压测区块和 `sb_bot_*` 玩家存档留在正式世界。

1. 进服后输入 `/stresstest` 打开可点击聊天菜单（服务端控制台会输出等价纯文本状态与指令）。
2. 先执行 `/stresstest preview quick` 查看人数序列、预计基础时长、剩余玩家名额、地图风险与过载策略（只读，不加载区块、不写标记、不加假人）。
3. 核对计划后，60 秒内点击预览中的启动按钮，或在控制台复制带编号的 `stresstest start preview <编号>`。这次试跑会依次加入 `2 → 4 → 6` 个假人。也可直接使用 `/stresstest quick`、`/stresstest normal`、`/stresstest heavy` 或自定义阶梯。

```text
/stresstest mode mixed
/stresstest start 4 4 12 45 15
```

| 预设 | 阶梯序列 | 预热 / 采样 | 轮数 | 说明 |
| --- | --- | --- | --- | --- |
| `quick` | `2 → 4 → 6`（3 档） | `10s / 30s` | 固定 `1` 轮 | 首次低负载试跑 |
| `normal` | `10 → 20 → 30 → 40 → 50`（5 档） | `15s / 45s` | 跟随 `samples_per_tier` | 常规容量评估 |
| `heavy` | `20 → 40 → 60 → 80 → 100 → 120`（6 档） | `15s / 60s` | 跟随 `samples_per_tier` | 高负载压测，**必须显式确认 `heavy`** |

| 场景模式 | 假人活动 | 对比时关注 |
| --- | --- | --- |
| `explore` | 分散出发，错开步行输入 | 新区块生成、地形阻挡和实际水平位移 |
| `idle` | 分散驻留 | 分散区块常驻开销、刷怪与实体 |
| `cluster` | 聚集在主世界出生点附近 | 视距重叠时的常驻负载 |
| `mixed` | 奇数分散步行，偶数聚集驻留 | 混合活动下的表现 |

在 `explore` 和 `mixed` 中，步行假人每隔 5 个 Tick 检查前方 3 格，只查看已经加载的区块。遇到陡坎、障碍或持续原地踏步时，它们会尝试换方向。狭窄地形仍可能困住假人。看报告时请同时检查每轮的「位移达标人数」和「步行平均水平位移」。后者按采样起点到终点的水平直线距离计算，绕回起点也可能很小。

## 1.2.1 重点改进（相对 1.2.0）

1. **紧急保护跨阶段连续计时**。准备、预热、采样、换轮和暂停共用最近 5 秒的数据。完整窗口内 TPS < 10 或平均 MSPT > 85 ms 时，服务器会在能执行检查的首个 Tick 停测并清理。主线程阻塞期间无法执行检查。
2. **轻量统计与瞬时干扰捕获**：`preview`、动作栏与名额检查不再扫描全服实体；`status` 复用近 5 秒世界快照并标明新鲜度；`HOLD` 阶段每 Tick 执行轻量人口统计，能捕获持续仅数个 Tick 的外部假人、真人进退与人数短缺。
3. **调速实验与标准 20 TPS 容量结论分离**：保留真实未截断的平均 TPS 与最低 5 秒 TPS（不再把 `/tick rate 40` 静默截断为 `20.0`）；凡目标速率偏离 `20.0 TPS` 或中途变更的运行，会在聊天、Markdown、HTML、JSON 与 `compare` 中明确标为调速实验，保留原始数据但置零标准容量结论（`qualifiedOptimalBots = 0`、`verifiedOptimalBots = 0`），不把人为限速误判为硬件瓶颈。
4. **损坏与孤立历史报告处理**：校验必填指标、列数与 CSV/元数据场景一致性，损坏档位跳过并说明文件与原因且不输出 `NaN`；`last`、`history` 和默认 `compare` 自动跳过更新的孤立 `.html` 或半截 JSON 并提示跳过条数；显式指定损坏 ID 时明确报错；报告先写临时文件再原子落盘，最后提交 `stress_meta_<ID>.json`。
5. **精简输出与绑定报告 ID 的分页**：`/stresstest last` 默认压缩在 12 行以内；新增 `/stresstest report <ID> [页码]` 与 `/stresstest compare <基准ID> <对比ID> [页码]`，翻页按钮与控制台命令严格绑定原报告编号，翻页期间有新测试完成也不会跳到另一份报告，且每次翻页都会重验 OP ≥ 2 权限。

## 从 1.1.x 升级到 1.2.x 的行为变化

旧版 `1.0.3` / `1.1.0` / `1.1.1` 的 `config/stressbench.toml` 可直接继续使用，缺失的新增字段会自动取默认值（`language = "zh_cn"`、`allow_exceed_max_players = false`、`modpack_id = ""`）。升级时请注意以下有意调整的行为：

1. **人数校验与剩余名额保护**：起始人数大于上限（如 `/stresstest start 3 1 1 5 3` 或配置冲突）会直接拒绝，不再静默抬高上限。默认检查 `max-players` 减去已有真人和其他假人后的剩余名额，确认、升档和每次放入假人前都会复查，排除本次已加入的假人。专用测试服如需超额测试，需管理员显式确认 `overlimit` 或在配置中开启 `allow_exceed_max_players = true`。
2. **手选场景统一生效**：执行 `/stresstest mode idle` 后，无参数 `/stresstest start`、自定义阶梯和预设都会沿用 `idle`，`/stresstest reload` 也不会静默覆盖。执行 `/stresstest mode default` 可恢复跟随配置 `default_mode`；脚本如需强制按配置默认场景启动，可使用 `/stresstest start config`。
3. **配置严格校验**：键名或枚举拼写错误（如 `default_max_bot`、`cluser`）、非法布尔值、数字越界、重复键和人数冲突会直接指出行号、键、错误值与建议拼法，保留上次有效配置，并在修复前阻止启动新压测。
4. **单次配置快照**：预览的启动编号只限本人使用一次。重新预览、切换场景、改名、修改配置或剩余名额变化后，请重新预览。直接输入 `start`、`quick` 等命令会按当前配置创建新计划。修改 `default_warmup_seconds` 后无需先 `reload`，首次省略预热参数的启动即可生效。待确认期间如果修改了配置文件，原计划会失效并要求重新确认。
5. **待确认与防误操作**：待确认状态会在菜单、帮助和 `status` 中完整显示类型、编号、场景、人数、发起者与倒计时。第二次 `start` 不再静默覆盖第一次计划；旧按钮、过期确认和不同管理员的裸 `confirm` 不会误启动另一计划；高风险计划（`heavy` 或超出名额）不会被普通旧图确认绕过。仅在实际申请第一张区块票时才写入旧图标记。
6. **`no` / `cancel` 与 `stop` 语义分离**：`no` 和 `cancel` 只作用于待确认启动和过载暂停，正常采样期间执行不会误停或写成过载停止；随时中断压测请使用 `/stresstest stop`。提前截断的样本会保留供诊断，状态标为“采样未完成”，不再标成“完成”或“流畅”。
7. **过载暂停期间仍保持紧急保护**：进入自定义过载暂停后，继续运行独立的 5 秒紧急窗口检测（即使 `custom_confirm_timeout_seconds = 0`），持续 TPS < 10 或平均 MSPT > 85 ms 会自动终止、清理假人及区块票并出表注明阶段。暂停界面优先显示“停止并清理”。
8. **权限与消息隔离**：进度、实时指标、确认按钮、动作栏和报告路径只推送给发起人和开启了 `/stresstest monitor on` 的 OP（等级 2+）管理员；普通玩家不会收到管理按钮和动作栏刷屏，只在测试实际开始和结束时收到简短提示。

## 报告与历史对比

每次运行会在后台线程写入四份同时间戳文件（关服时确保写完落盘，不阻塞主线程）：

- `reports/stress_results_<ID>.csv`：沿用原 **55 列**含义、顺序与稳定表头（UTF-8 with BOM，兼容旧脚本与 Excel）。
- `reports/stress_report_<ID>.md`：首页同屏展示短测、轮次不足、干扰、无效档、最低 5 秒 TPS、MSPT P95 / P99、最长 Tick 和超 50 ms 占比；分开列出“本次达标”与“已重复验证（≥3 轮且 ≥30s、无干扰、无严重尖峰）”；首档未通过时写明未测范围，不将首档当成上限。
- `reports/stress_report_<ID>.html`：完全离线的独立可视化页面，双击即可查看摘要卡片、实测粒度 SVG 趋势图、逐轮筛选明细、异常告警与准备成本，零外部网络请求与 CDN。
- `reports/stress_meta_<ID>.json`：版本化元数据旁车文件（`schemaVersion: "1.2.1"`，记录 StressBench、NeoForge、BedSheet 版本、整合包标识、视距、模拟距离、预加载并发、目标 Tick 速率范围与调速实验标记等）。

使用 `/stresstest name <名称>` 给测试命名，用 `/stresstest last` 看最近摘要，`/stresstest report <ID> [页码]` 按报告编号分页查看逐轮明细，`/stresstest history` 列历史记录，`/stresstest compare [基准ID] [对比ID] [页码]` 做同人数、同场景差值对比。读取 1.0.x / 1.1.x 旧报告时缺失元数据标为“未知”，损坏字段、截断行或场景不匹配的档位会被跳过并注明原因（绝不输出 `NaN`），孤立 `.html` 或半截 JSON 不会遮蔽较早的有效记录。所有读写严格限制在 `reports/` 目录内。

## 常用指令（需 OP 等级 2 或控制台，后台省略 `/`）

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

## 环境依赖与构建

- Minecraft `1.21.1` + NeoForge `21.1.x`（实测 `21.1.268`）+ [BedSheet](https://modrinth.com/mod/bedsheet/version/HbBAModY) `0.2.1` + Java `21`
- 使用项目自带 Gradle 9.2.1 Wrapper 编译与测试：

```powershell
.\gradlew.bat build
```

产物位于 `build/libs/stressbench-1.2.1-neoforge-1.21.1.jar`（不会将 BedSheet 或游戏类打入 JAR）。完整配置项见 [docs/stressbench.toml.example](docs/stressbench.toml.example)，验证记录见 [docs/verification-1.2.1.md](docs/verification-1.2.1.md)（历史基线见 [docs/verification-1.2.0.md](docs/verification-1.2.0.md)），项目交接见 [HANDOFF.md](HANDOFF.md)。

---

## English Quickstart & 1.2.1 Notes

**StressBench 1.2.1** is a pure server-side ladder benchmark mod for **NeoForge 1.21.1** (requires **BedSheet 0.2.x**, Java 21; no client mod required).

- Switch server-side output & new reports to English anytime with `/stresstest lang en_us` (or set `language = "en_us"` under `[general]` in `config/stressbench.toml`). Command names, the 55-column CSV headers, and JSON metadata keys stay stable across languages.
- Run `/stresstest` for the interactive clickable chat menu (console receives plain-text equivalents), `/stresstest preview quick` for a read-only risk preview, and `/stresstest quick` / `normal` / `heavy` for presets (`heavy` and slot-oversubscribed plans require explicit confirmation flags).
- **1.2.1 Highlights**:
  - Cross-phase rolling 5-second emergency guard (`TPS < 10`, avg `MSPT > 85 ms`, or sampling heap peak `> 95%`) no longer resets on phase transitions.
  - Lightweight population/memory reads keep `preview`, action bars, and slot checks off full-world entity scans, reuse cached world snapshots with age labels in `status`, and track per-tick transient interference during `HOLD`.
  - Speed-adjusted runs (target tick rate deviating from `20.0 TPS` or changed mid-run) preserve real uncapped TPS (e.g. `40.00 TPS`), scale HTML TPS charts dynamically, and stay separated from standard 20 TPS capacity verdicts.
  - Corrupted CSV rows, scenario mismatches, orphan `.html` files, and truncated sidecars are detected and skipped cleanly (no `NaN` deltas), and report files are committed atomically with `stress_meta_<ID>.json` last.
  - `/stresstest last` stays compact (`<= 12` lines), with report-ID-bound pagination via `/stresstest report <runId> [page]` and `/stresstest compare <baseId> <candidateId> [page]`.
- Each run generates 4 files under `reports/`: the 55-column CSV, Markdown summary, standalone zero-network interactive HTML report, and `stress_meta_<ID>.json`.

## License

[MIT License](LICENSE) — Copyright (c) 2026 Pkqa
