# ParallelTick 1.1.0-alpha.17

Minecraft Java 1.20.1 · Forge 47.4.10 · JDK 17 · L4 实验版

同一区块里的村民、猪灵或猪灵蛮兵需要感知大量相同目标时，服务端把后续观察者的距离排序分给多个工作线程，自己继续执行当前调用。每份结果都要用当前调用的真实候选、当前距离和原始下标验证。任务过期或没赶上时，主线程立即算一次。所有候选查询、可见性记忆、AI 决策和写入仍按原版顺序运行。

Alpha 17 允许同一刻的多个观察者共用受支持目标的存活判断。每次仍按当前范围查询。实体被移除、健康状态变化、替换或换刻后都要重新判断。这项优化在服务端主线程上生效。

本版沿用游戏维护的矿车类型索引，减少每个盔甲架反复扫描其他实体的开销。调度器根据空闲线程和近期采用情况调整排序与按需诊断的分片数。权限等级 2 的管理员可用 `/paralleltick workload 600` 采集整刻和排序负载，`/paralleltick boxes` 检查同区块生物分布，`/paralleltick routes` 验证当前平面上的预测。三项命令分别运行。[负载报告](docs/Workload.md) · [包围盒实验](docs/Overlap.md) · [寻路实验](docs/Routes.md)

**实测**　七场景平均每刻 1.691 毫秒，比同轮 Alpha 16 降低 12.8%。吞吐为单逻辑 CPU 原版的 2.030 倍，常规原版的 2.144 倍。六组包含主动感知重放，自主村民一组的均值仍略慢于常规原版。没有在十核 E5-2680 v2 上验证通用七倍。

**线程选择**　默认模式较本版串行的整刻均值低 2.0%，主线程与排序线程 CPU 合计高 3.6%。512 个候选大幅重排时整刻均值低 6.2%，256 个候选时高 7.9%。CPU 预算紧张可以从 `-Dparalleltick.serial=true` 开始，保留感知复用和矿车索引。

[七倍目标与感知复用交互图](docs/ParallelTick-1.1.0-alpha.17-Target.html)可在本地离线切换七个固定场景、复用次数、极端密度和六档后台线程上限。[测量方法和完整结果](docs/Alpha17.md)列出本版与上版、同版串行、官方原版的对照，以及实际覆盖的行为。

**试用范围**　后台任务集中在同一区块内多个观察者需要同时大幅重排的压力场景。正常 AI 调度的静止交易区没有后台派发。请先核对下方的适用条件和实测报告。详细计时默认关闭，需要分析时用 `-Dparalleltick.costSampling=true` 启动后执行 `/paralleltick costs`。

[下载 Forge 1.20.1 实验版](artifacts/1.1.0-alpha.17/paralleltick-forge-1.20.1-1.1.0-alpha.17.jar) · [校验值](artifacts/1.1.0-alpha.17/SHA256SUMS) · [本版实测与限制](docs/Alpha17.md) · [排序对照](docs/ParallelTick-1.1.0-alpha.17-Performance.html) · [离线专项实验](docs/ParallelTick-1.1.0-alpha.17-Experiments.html)

[Alpha 16](docs/Alpha16.md) · [Alpha 15](docs/Alpha15.md) · [长期目标与开发计划](docs/Roadmap.md) · [第二阶段结果](docs/Phase2.md) · [第一阶段结果](docs/Phase1.md) · [验证指南](docs/Qualification.md) · [调度与保真设计](docs/ParallelTick-Design.md) · [测试方法](vanilla-bench/README.md) · [客户端](docs/Client.md) · [模组兼容](compat-srg/README.md) · [Alpha 9 结果](docs/Alpha9.md) · [Alpha 8 结果](docs/Alpha8.md) · [Alpha 7 结果](docs/Alpha7.md) · [Alpha 6 结果](docs/Alpha6.md) · [Alpha 5 结果](docs/Alpha5.md) · [Alpha 4 结果](docs/Alpha4.md) · [Alpha 3 历史结果](docs/Results.md)

## 试用和回滚

1. 备份存档，关闭游戏或服务器。移出旧版，将 `paralleltick-forge-1.20.1-1.1.0-alpha.17.jar` 单独放入目标 Forge 实例的 mods。单机装在本地客户端，联机要安装在服务器上才能影响模拟。
2. 默认支持仅含 Minecraft 1.20.1、Forge 47.4.10 和 ParallelTick 的三项清单。加载其他模组、其他 Forge 小版本、深度观察模式或未能注入时会关闭这条优化路径。控制台日志中的 reason 会说明原因。
3. 有管理权限时运行 `/paralleltick status`。分别在活动前后采集。只有 `parallelUsed` 增加才能说明后台顺序已经被采用。实际游戏中的感知调度较分散，达不到并行门槛时该值会持续为零。
4. 只想关闭同刻存活复用，可以在启动 JVM 时设置 `-Dparalleltick.disableSense=true`。此时保留矿车索引、排序和后台预测。
5. 需要保留复用及本地排序、关闭后台预测时，添加 JVM 参数 `-Dparalleltick.serial=true` 并重启。需要完全取消实时注入时用 `-Dparalleltick.disableLive=true`。要回滚，退出并换回上一版，两个版本不能同装。本模组没有新增存档格式。

## 状态计数

| 字段 | 含义 |
|---|---|
| live、policy | 实时路径是否可用，策略为 adaptive、serial 或 off |
| applied | 采用优化顺序的总次数，等于 reused、direct 与 parallelUsed 三项之和。这个字段从 1.1 起含义有变化 |
| budgetOrder、budgetLanes、budgetLight | 排序批次、排序与两项空间诊断的分片总数、小型包围盒直接计算次数。详见[调度预算](docs/WorkBudget.md) |
| sharedFrames | 已提交并共用实体编号数组的批次数。详见[快照说明](docs/SharedFrames.md) |
| senseQueries、senseHits、senseReads | 进入优化的感知查询数、同刻复用次数、重新执行原版判断的候选数。按采样增量计算复用率，分母取后两项之和 |
| senseOther | 未支持的其他候选，逐次交回原版谓词 |
| cartQueries | 盔甲架使用矿车类型索引的查询次数，包含查询为空的情况。这项计数不表示后台任务 |
| netherOrders、partitionRanks | 已采用的猪灵和猪灵蛮兵排序次数、主线程完整分桶排序成功次数。分桶次数不含工作线程 |
| reused | 上一次排列经当前完整校验后仍然有效 |
| direct | 主线程用当前距离计算并验证了新排列 |
| parallelUsed | 用了同刻后台计算并通过校验的新排列 |
| directRepairs、parallelRepairs | 主线程的增量修复次数、被采纳的后台增量修复次数。两项分别计入 direct 和 parallelUsed |
| fullChanges | 有同长旧排列，但增量修复超出预算，需要完整排序的次数。首次建序及长度变化不计入 |
| localOnly | 在允许并行的规模下，当前旧序失效，但上次排序开销或调用间隔不符合发批条件的次数。该计数不代表已取消的任务数 |
| smallGroups | 按观察者开销、间隔、维度、规模和快照身份筛选后，不足 8 个同伴而退出的次数 |
| localLeads | 中等规模的工作批次中，留给主线程计算的前几个同伴总数。只在成功派发时累计 |
| policyWaves、policyFullUsed | 已结算的批次数、其中采用的完整排序数。后者不含增量修复 |
| policySkip、policyBackoff、policyProbe、policyResume | 冷却中跳过派发的组次（同组每刻计一次）、进入或延长冷却的次数、试派批次、恢复常规派发的次数 |
| policySamples、policyDispatchNs、policyRankNs | 调度器抽样批次、累计派发和触发者本地排序的纳秒数。与详细计时分别运行 |
| costSampling、costSamples、waveSamples | 是否启用详细计时、抽中的调用和批次数。耗时为累计纳秒，使用两次读取的差值统计，见 [Alpha 5 分段说明](docs/Alpha5.md) |
| batches、submitted、completed | 已发批次、分派的观察者数、后台算出结果的数量。已算出不代表已采用 |
| workerLimit、backgroundLanes | 实时路径可用的共享池上限、后台诊断累计提交分片数。实时路径停用时这两项显示零 |
| orderThreads、maxContributors | 实时路径可见的共享池当前线程数（含诊断唤醒的线程）、单批被实际采用的结果来自多少个不同工作线程的历史最大值。不能用来推算物理核心利用率 |
| rejected、late、invalid | 原缓存失效、需要重算时没有可用的后台结果、后台返回的排列与当前顺序不符 |
| bypass、fallback | 超出支持范围跳过、进入尝试后回到原版排序。二者都不跳过逻辑刻 |
| cooldowns、throttled、faults | 低采用率冷却次数、资源压力或队列满时放弃的批次、异常计数。异常会停用对应实时会话 |

还可用 `/paralleltick compat` 检查清单，`/paralleltick profile 200` 测服务端 200 刻，`/ptframes 600` 测本地帧间隔。`/paralleltick sample 128` 是独立诊断，不能作为实时并行证据。服务端命令需权限级别 2。

服务器配置在存档的 `serverconfig/paralleltick-server.toml`。关闭世界后设置 `allowLive=false` 可按世界关闭实时路径。自动 `workers=0` 选择 1 到 4 个工作线程，内置服务器自动上限为 2。也可手动指定 1 到 9。这个上限约束共享池，深度观察会关闭实时优化，使用独立的影子校验池，最多 8 个线程。指定 1 表示一个后台工作线程，纯主线程对照请使用 serial 参数。`allowSamples=false` 关闭手动服务端诊断。深度观察需添加 JVM 参数 `-Dparalleltick.deepProfile=true` 并重启，`deepDisabledForMods` 列出仅允许整刻计时的模组 ID。

## 构建和复核

1.0.0 的原成品、完整源码和当时的 CPU 试验包锁定在 bench/frozen，SHA256SUMS 对应原始文件。Alpha 2 保存在 bench/prior。Alpha 3 起的成品保存在 artifacts，各版排序对照源文件和校验值在 bench/prior 下。历史版本的说明、旧工具和测量原始记录保留在冻结源码包内。不要把基准 JAR 和新版本一起加入游戏。

```sh
(cd bench/frozen && sha256sum -c SHA256SUMS)
(cd bench/prior && sha256sum -c SHA256SUMS)
bash scripts/check-archive.sh /path/to/paralleltick-forge-1.20.1-1.1.0-alpha.17.jar
bash scripts/check-core.sh
./gradlew clean build
./gradlew -PgameTests :forge-1.20.1:runGameTestServer
python3 -B scripts/qualify.py docs/measurements/1.1.0-alpha.17 --jar /path/to/paralleltick-forge-1.20.1-1.1.0-alpha.17.jar
python3 -B scripts/paired.py docs/measurements/1.1.0-alpha.17/paired --check
python3 -B scripts/balanced.py --version 17 --check
python3 -B scripts/sense_report.py docs/measurements/1.1.0-alpha.17 --check
python3 -B scripts/sense_audit.py docs/measurements/1.1.0-alpha.17/sense-audit.log --check
python3 -B scripts/piglin.py docs/measurements/1.1.0-alpha.17/piglins --check
python3 -B scripts/core-sweep.py docs/measurements/1.1.0-alpha.17/sweep --check
python3 -B scripts/target.py docs/measurements/1.1.0-alpha.17 --check
python3 -B scripts/target_chart.py docs/measurements/1.1.0-alpha.17 --check
python3 -B scripts/check-target-controls.py docs/measurements/1.1.0-alpha.17
bash scripts/box-bench.sh
```

完整构建包含 16 组 Java 测试、重映射 JAR 检查和三项离线性能对照。首次需要 ForgeGradle 开发依赖。成品位于 forge-1.20.1/build/libs。运行 check-archive.sh 需 Python 3.10 或更高版本及 JDK 17，可离线复算，无需游戏。提供随附成品路径时会核对确切文件身份。重跑游戏另需本地 1.20.1 原版服务端包和全新的输出目录。

```sh
bash scripts/release-check.sh /path/to/server.jar results/run01
```

[早期物理实验](docs/Physics.md)和[包围盒筛选](docs/Overlap.md)记录了数值筛选与世界状态校验的区别。

本版是多线程实验分支。只优化受支持的感知排序和盔甲架的矿车候选查询。推挤、实体 Tick、寻路、红石和存档写入仍由游戏执行。仅提供 L4，未移植到其他版本。
