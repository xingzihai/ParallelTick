# ParallelTick 1.3.0

Minecraft Java 1.20.1 · Forge 47.4.10 · Java 17 · L4

[安装包 JAR](artifacts/1.3.0/paralleltick-forge-1.20.1-1.3.0.jar) · [校验清单](artifacts/1.3.0/SHA256SUMS) · [安装与实测](docs/Release-1.3.0.md) · [1.1.0 基准](docs/Release-1.1.0.md)

ParallelTick 优化同一区域内的生物感知和盔甲架查询。在已验证的环境里，服务端把多名观察者的距离排序分给后台线程。工作线程只读数字快照。采用结果前，主线程会根据当下的候选、距离与原始顺序重新核对。失效或晚到时，主线程立即自行计算。

**支持范围**　单机集成服务端与专用服均可安装。默认实时优化只在 Minecraft 1.20.1、Forge 47.4.10 和 ParallelTick 三项清单下启用。组合测试覆盖机械动力、暮色森林、ModernFix 和 FerriteCore 的保护性回退。其他模组环境不承诺加速。只有 L4 模式。推挤、寻路、红石、实体更新和存档写入仍由游戏执行。

**实测范围**　80 名移动村民的独立测量中，本版平均每刻 3.785 毫秒、P99 为 32.357 毫秒。相较 1.2.0，每刻分配量下降 10.7%，超过 50 毫秒的刻数仍为 7。七项固定场景交换启动顺序测了两轮，平均每刻 1.534 毫秒，比上版高 5.2%。以固定负载为主的服务器建议保留 [1.2.0](docs/Release-1.2.0.md)，村民密集的存档可在副本上试用本版。详情见[并行成本与慢刻](docs/measurements/1.3.0/Costs.md)和[交换启动顺序后的结果](docs/measurements/1.3.0/reverse/comparison.csv)。尚未验证 E5-2680 v2 上的七倍综合吞吐或多人容量。

**空间查询**　推挤时按原版顺序定位小范围区段，兴趣点搜索跳过已经证实为空的区块列。分别查看 `pushDirect` 和 `poiEmpty`。用 `-Dparalleltick.disableSpatial=true` 重启可关闭这两项改动。详见[实现和回退](docs/Release-1.2.0.md)。

**行为调度**　村民、猪灵和猪灵蛮兵可以复用自己的行为遍历顺序。每刻重新检查行为状态，保留原来的调用顺序和重复项。添加、移除、复制行为配置时失效。启动时加 `-Dparalleltick.disableBrain=true` 可单独关闭。

## 首次使用

1. 关闭游戏或服务器并备份存档。移走旧版，只将 `paralleltick-forge-1.20.1-1.3.0.jar` 放入目标实例的 `mods` 目录。联机模拟需要在服务端安装。
2. 进入世界后用管理员权限运行 `/paralleltick status`。检查 `live=true` 和 `reason=verified`。先在实际活动区域预热，再查看计数增量。
3. 只有 `parallelUsed` 增长才说明采用了后台结果。负载较小时它可能一直为零。先比较相同存档、相同路线下的默认模式与 `-Dparalleltick.serial=true`。后者仍保留本地排序、感知复用、容量提示、矿车索引、空间查询和行为顺序复用。
4. 用 `-Dparalleltick.disableSense=true` 可单独关闭查询复用和容量提示。`-Dparalleltick.disableLive=true` 可关闭全部实时优化。更改 JVM 参数后重启。回滚请移除本版 JAR，再按需换回旧版。

## 采集慢刻

用管理员权限运行 `/paralleltick analyze 1200`，再用 `/paralleltick bottleneck` 查看耗时分布，`/paralleltick slowticks` 查看最慢的五个超时刻，`/paralleltick efficiency` 查看 CPU、GC、即时编译和排序计数。范围为 20 到 1,200 刻。详见[指令说明和分项开销](docs/Release-1.1.1.md)。

## 状态计数

| 字段 | 含义 |
|---|---|
| brainBuilds、brainHits | 行为遍历顺序的构建尝试次数与复用次数。两项都发生在主线程 |
| sizedQueries、changedSizes | 按上次数量分配新列表的次数，其中实际数量与提示不同的次数 |
| stalePauses | 因已返回的排列大面积失效而触发退避的次数，包含再次延长退避 |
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

发布物在 `artifacts/1.3.0`，测量在 [docs/measurements/1.3.0](docs/measurements/1.3.0)。1.0.0 的冻结包保留在 `bench/frozen`，Alpha 17 排序源码保存在 `bench/prior/a17`。各对照组不得作为模组同时安装。

已安装 JDK 17 和 Python 3.10 或更高版本时，可在仓库根目录使用以下命令离线验证交付文件、历史数据和核心测试。

```bash
bash scripts/check-core.sh
bash scripts/check-archive.sh
```

完整构建还需要本地 ForgeGradle 依赖。构建执行核心测试、重映射检查和三项纯计算性能对照。原版整刻对照需要另备对应的 1.20.1 官方服务端 JAR 和全新的输出目录。

```bash
./gradlew clean build
./gradlew -PgameTests :forge-1.20.1:runGameTestServer
PT_REFERENCE=/path/to/ParallelTick-1.2.0 bash scripts/release-check.sh /path/to/server.jar results/run01
```

[验证范围](docs/Qualification.md) · [技术设计](docs/ParallelTick-Design.md) · [长期目标](docs/Roadmap.md) · [单机测试](docs/Client.md) · [模组兼容测试](compat-srg/README.md) · [上版报告](docs/Release-1.2.0.md)
