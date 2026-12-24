# StressBench 1.1.1

适用于 **NeoForge 1.21.1** 的纯服务端阶梯压测 Mod，客户端无需安装。指定起始假人数、增量和上限，StressBench 会在每档预热、采样，再把逐轮 CSV 和 Markdown 报告写入服务端的 `reports/`。

**它能回答什么？** 例如同一份存档下，20 个假人聚集和分散时，哪种场景的 MSPT P95 更高。服内假人没有真实客户端网络开销，也不会开机器、翻箱子或组织战斗。报告只列实测假人档位，不推算真人在线上限。

## 先跑一次小测试

请在独立测试服使用。停服后将本版 JAR 和 BedSheet 放在 `mods/`，同一模组只留一个版本。1.0.3 和 1.1.0 的配置可以沿用，缺少新字段时每档采样一轮。使用专用世界，避免压测产生的区块和假人存档留在正式世界里。

```text
/stresstest mode mixed
/stresstest start 4 4 12 45 15
```

这会依次测试 4、8、12 个假人，每轮预热 15 秒，正式采样 45 秒。无参数的 `/stresstest start` 使用配置里的 `default_mode`，自定义阶梯保留手动选择的模式。

1.1.1 增加了单独的假人准备阶段。输入 `start` 后，服务端逐步请求起始区块，区块就绪后每个 Tick 最多加入一个假人。等待期间可以用 `/stresstest status` 看进度，或用 `/stresstest stop` 取消。人数到齐后才开始预热，初始位置越分散，准备通常越久。首次登录仍可能有短时尖峰。

可以在 `config/stressbench.toml` 中添加以下设置。旧配置缺少此段时使用相同的默认值。

```toml
[placement]
preload_concurrency = 2
preload_timeout_seconds = 90
```

`preload_concurrency` 限制同时等待的放置请求数，可填 1 到 4。初始区块生成压力较大时先试 1。`preload_timeout_seconds` 是单个请求的超时秒数，可填 15 到 300。超时会结束本次测试，释放临时区块票并清理已加入的压测假人。

| 模式 | 假人活动 | 对比时关注 |
| --- | --- | --- |
| `idle` | 分散驻留 | 分散区块的常驻开销、刷怪与实体 |
| `cluster` | 聚集在主世界出生点附近 | 视距重叠时的常驻负载 |
| `explore` | 分散出发，错开步行输入 | 新区块、地形阻挡和实际位移 |
| `mixed` | 奇数编号分散步行，偶数编号聚集驻留 | 混合活动下的表现 |

假人保留重力，优先在起始区块寻找能站立的地面，找不到干地时可从水面出发。步行使用 BedSheet 的移动输入，遇阻尝试跳跃和转向。地形、水流和碰撞都可能改变速度。首次放置会定位，之后没有定时瞬移。

`explore` 和 `mixed` 启动前检查本次开服记录、世界标记和部分路线的区域文件。检测到旧图时，需要在 60 秒内确认。检测结果只能提供线索。比较新地形生成开销时，建议每次用同一种子的独立新世界。

## 环境依赖

- Minecraft `1.21.1` + NeoForge `21.1.x`（实测 `21.1.268`）
- [BedSheet](https://modrinth.com/mod/bedsheet) `0.2.x`（`carpet.patches.EntityPlayerMPFake` 提供假人实体）
- Java `21`

## 从源码构建

使用 JDK 21。项目自带 Gradle 9.2.1 Wrapper，首次构建需要联网获取构建工具、Minecraft、NeoForge 和 BedSheet。无需预装 Gradle 或准备服务器目录。

在 Windows PowerShell 中运行

```powershell
.\gradlew.bat clean build
```

在 Linux 或 macOS 中运行

```sh
sh ./gradlew clean build
```

构建会运行自动测试。将 `build/libs/stressbench-1.1.1-neoforge-1.21.1.jar` 和 [BedSheet 0.2.1](https://modrinth.com/mod/bedsheet/version/HbBAModY) 分别放入测试服的 `mods/`。BedSheet 由构建工具解析，不会被打进 StressBench。版本配置在 `gradle.properties`，详见 [构建与复测](HANDOFF.md)。

## 如何读报告

- 在 `config/stressbench.toml` 的 `[default_ladder]` 下设置 `samples_per_tier = 3`，可选 1 到 5 轮，默认 1 轮。每轮重新预热，沿用同一世界与同一批假人，步行者从当前位置继续。连续轮次无法替代独立的新图复测。
- 按每档最差一轮评级，列出 TPS 和 MSPT P95 范围。中断、缺轮、人数不足和全体步行者净位移均小于 1 格的档位不计入达标结果。波动、短测、重复不足和外部干扰会分别标出。报告里的最高达标档位只描述已测范围。
- Tick 内耗时从 Pre 计到 Post。间隔从上一 Tick 的 Post 计到下一 Tick 的 Pre，包括等待和其他工作。每轮首个 Tick 没有对应间隔。加载区块净增是两个快照的差值，不能当成新生成区块总数。
- 飞行告警只统计 BetterGuard 的飞行 WARN，AFK 统计 NeoEssentials 报告进入挂机的去重人数。预热和正式采样分开统计。累计 AFK 是本次阶梯曾进入过挂机的去重人数，不能当作当前挂机人数。`NA` 表示未接入，`0` 表示没观察到匹配消息。不会修改反作弊或挂机策略。
- Markdown 单列了每档准备时间和最长单次处理时间。前者包含等待，后者只统计本模组每次处理准备队列的耗时。查看流畅度时也要看最长 Tick 和最低 5 秒 TPS，平均数与 P95 可能掩盖偶发卡顿。
- 准备、预热和采样分别按连续的 5 秒窗口检查负载。窗口内 TPS 低于 10 或平均 MSPT 超过 85 毫秒时，两种阶梯都会紧急停止，不等待确认。提前截断的记录不计入达标档位。常规过载仍按配置处理。
- 默认阶梯遇到连续过载会停止加压。自定义阶梯默认在过载后暂停步行输入，等待确认是否进入下一档。末档直接出表。过载优先于重复采样。

参见 [1.1.1 验证记录](docs/verification-1.1.1.md) 和 [1.1.0 兼容性实测](docs/verification-1.1.0.md)。旧版 1.0.3 的移动方式和计时口径不同，跨版本不宜直接比较。

## 常用指令（需 OP 权限等级 2，后台控制台省略 `/`）

| 指令 | 说明 |
| --- | --- |
| `/stresstest start` | 按 `config/stressbench.toml` 默认阶梯开跑 |
| `/stresstest start <起始> <步进> <上限> <采样秒数> [预热秒数]` | 自定义阶梯压测（例如 `20 20 120 45 20`） |
| `/stresstest mode explore \| idle \| cluster \| mixed` | 待命时切换场景 |
| `/stresstest confirm`（别名 `continue` / `yes`） | 旧图跑 `explore` 或 `mixed` 二次确认，或自定义阶梯过载后继续下一档 |
| `/stresstest cancel`（别名 `no`） | 取消旧图启动，或在过载暂停时停止并出表 |
| `/stresstest stop` | 立即停止压测、清理假人并导出当前已测档位报告 |
| `/stresstest status` | 查看实时 TPS、MSPT、在线假人、区块、实体、堆内存与 CPU |
| `/stresstest reload` | 待命且没有挂起的确认时重载配置 |
| `/stresstest cleanup` | 仅清理本控制器仍持有的压测假人 |

## 配置文件

首次启动会自动生成 `config/stressbench.toml`，示例见 [docs/stressbench.toml.example](docs/stressbench.toml.example)。

## 开源协议

[MIT License](LICENSE) — Copyright (c) 2026 Pkqa
