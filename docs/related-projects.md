# 哪些项目和 StressBench 相似

2026-12-23 查阅了 Modrinth、CurseForge、GitHub 和中文社区的公开资料。最接近的是 **Stressmark**。对 NeoForge 1.21.1 的服主，关键区别在于如何逐档施压、如何区分新图和旧图，以及测试结束后能否复查每一档的数据。

## Stressmark 要分版本看

| 项目与平台 | 已公开的功能 | 与 StressBench 的关系 |
| --- | --- | --- |
| [Stressmark 1.1.0](https://modrinth.com/mod/stressmark/version/6SOtZOyM) · NeoForge 1.21.1 | [项目页](https://modrinth.com/mod/stressmark)介绍了假人移动加载区块、性能评级和容量估算。该版本还记录滚动 TPS/MSPT、基线、GC 和瓶颈。 | 与 StressBench 的使用场景高度重合。这个版本的发布说明没有列出自定义阶梯、旧图确认或分档 CSV。 |
| [Stressmark 2.0.1](https://modrinth.com/mod/stressmark/version/NMP9uLE2) · NeoForge 26.3 | [该版本的发布记录](https://api.modrinth.com/v2/version/NMP9uLE2)说明，假人沿圆环分散，每隔 30 秒加入四分之一，按多档数据估算单个假人的额外开销。 | 已经覆盖分散起点和阶梯加压。它要求 Minecraft 26.3、Java 25，无法装到当前 1.21.1 服。 |
| StressBench 1.0.3 · NeoForge 1.21.1 | 指定起始人数、步长、上限、预热和采样时长。支持 `explore` 和 `idle`，过载时可暂停或自动停止。 | 旧图启动 `explore` 需确认。Markdown 记录地图状态，CSV 每档一行，可对比相同参数下的多轮测试。 |

对两份 Stressmark 发行包均核对了 Modrinth 公布的 SHA-512 和包内 NeoForge 元数据。没有运行它们，也没有使用其代码。表中未列出的能力仍需实测，不能据此断定某个版本缺少该功能。

## 其他可参考的工具

- [Better StressBots](https://modrinth.com/mod/betterstressbots) 是 Paper 插件，支持服内假人和贴地移动。适合参考走路行为，无法直接作为 NeoForge Mod 安装。
- [Benchmark Severside](https://www.curseforge.com/minecraft/mc-mods/benchmark-severside) 支持 NeoForge 1.21.1，重点是 CPU 采样、运行环境收集及 JSON 和文本报告。可与假人负载测试配合定位瓶颈。
- [mcload](https://github.com/Lafa02/mcload) 通过外部客户端产生负载，并从 RCON 获取服务端指标。若需要测登录、连接和网络开销，应把这类结果与服内假人测试分开记录。

## 发布时值得展示的场景

用同一套阶梯分别跑新图 `explore` 与熟图 `idle`，展示旧图警告、过载时的处理方式和每档 CSV。以上对比以 StressBench 1.0.3 为准。1.1.0 已移除固定系数，改为按场景记录每轮的实际位移、告警和最差评级，增加聚集驻留与混合场景。公开说明应给出测试参数、模组列表和地图状态，避免宣称首创或保证真人承载人数。
