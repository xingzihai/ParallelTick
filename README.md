# ParallelTick 1.1.0-alpha.5

Minecraft Java 1.20.1 · Forge 47.4.10 · JDK 17 · L4 实验版

同一区块里的多名村民需要感知大量相同目标时，服务端把后续观察者的距离排序分给多个工作线程，自己继续执行当前调用。每份结果都要用当前调用的真实候选、当前距离和原始下标验证。任务过期或没赶上时，主线程立即算一次。所有候选查询、可见性记忆、AI 决策和写入仍按原版顺序运行。

Alpha 5 增加了排序分段抽样。用 `/paralleltick costs` 查看当前会话的距离计算、验证、重排、快照、提交、调度延迟和后台工作。用 `-Dparalleltick.costSampling=false` 启动可关闭这组详细计时。客户端帧时间仍由 `/ptframes` 单独测量。

**实测限制**　开启采样后七种场景的主线程和排序线程 CPU 合计较关闭采样高 1.98%。未达到 0.5% 的目标。正常调度的静止交易区没有发生后台派发。本版供分析工作量和调度成本使用。

[下载 Forge 1.20.1 实验版](artifacts/1.1.0-alpha.5/paralleltick-forge-1.20.1-1.1.0-alpha.5.jar) · [校验值](artifacts/1.1.0-alpha.5/SHA256SUMS) · [本版实测与限制](docs/Alpha5.md) · [交互报告，下载后打开](docs/ParallelTick-1.1.0-alpha.5-Performance.html)

[验证指南](docs/Qualification.md) · [调度与保真设计](docs/ParallelTick-Design.md) · [测试方法](vanilla-bench/README.md) · [客户端](docs/Client.md) · [模组兼容](compat-srg/README.md) · [Alpha 4 结果](docs/Alpha4.md) · [Alpha 3 历史结果](docs/Results.md)

## 试用和回滚

1. 备份存档，关闭游戏或服务器。移出旧版，将 `paralleltick-forge-1.20.1-1.1.0-alpha.5.jar` 单独放入目标 Forge 实例的 mods。单机装在本地客户端，联机要安装在服务器上才能影响模拟。
2. 仅验证了 Minecraft 1.20.1、Forge 47.4.10 和 ParallelTick 三项清单。加载其他模组、其他 Forge 小版本、深度观察模式或未能注入时会关闭这条优化路径。控制台日志中的 reason 会说明原因。
3. 有管理权限时运行 `/paralleltick status`。分别在活动前后采集。只有 `parallelUsed` 增加才能说明后台顺序已经被采用。实际游戏中的感知调度较分散，达不到并行门槛时该值会持续为零。
4. 需要保留复用及本地排序、关闭后台预测时，添加 JVM 参数 `-Dparalleltick.serial=true` 并重启。需要完全取消实时注入时用 `-Dparalleltick.disableLive=true`。要回滚，退出并换回 1.0.0，两个版本不能同装。本模组没有新增存档格式。

## 状态计数

| 字段 | 含义 |
|---|---|
| live、policy | 实时路径是否可用，策略为 adaptive、serial 或 off |
| applied | 采用优化顺序的总次数，等于 reused、direct 与 parallelUsed 三项之和。这个字段从 1.1 起含义有变化 |
| reused | 上一次排列经当前完整校验后仍然有效 |
| direct | 主线程用当前距离计算并验证了新排列 |
| parallelUsed | 用了同刻后台计算并通过校验的新排列 |
| directRepairs、parallelRepairs | 主线程的增量修复次数、被采纳的后台增量修复次数。两项分别计入 direct 和 parallelUsed |
| fullChanges | 有同长旧排列，但增量修复超出预算，需要完整排序的次数。首次建序及长度变化不计入 |
| localOnly | 在允许并行的规模下，当前旧序失效，但上次排序开销或调用间隔不符合发批条件的次数。该计数不代表已取消的任务数 |
| smallGroups | 按观察者开销、间隔、维度、规模和快照身份筛选后，不足 8 个同伴而退出的次数 |
| costSampling、costSamples、waveSamples | 是否启用详细计时、抽中的调用和批次数。耗时为累计纳秒，使用两次读取的差值统计，见本版报告 |
| batches、submitted、completed | 已发批次、分派的观察者数、后台算出结果的数量。已算出不代表已采用 |
| orderThreads、maxContributors | 当前池中线程数、单批被实际采用的结果来自多少个不同工作线程的历史最大值。不能用来推算物理核心利用率 |
| rejected、late、invalid | 原缓存失效、需要重算时没有可用的后台结果、后台返回的排列与当前顺序不符 |
| bypass、fallback | 超出支持范围跳过、进入尝试后回到原版排序。二者都不跳过逻辑刻 |
| cooldowns、throttled、faults | 低采用率冷却次数、资源压力或队列满时放弃的批次、异常计数。异常会停用对应实时会话 |

还可用 `/paralleltick compat` 检查清单，`/paralleltick profile 200` 测服务端 200 刻，`/ptframes 600` 测本地帧间隔。`/paralleltick sample 128` 是独立诊断，不能作为实时并行证据。服务端命令需权限级别 2。

服务器配置在存档的 `serverconfig/paralleltick-server.toml`。关闭世界后设置 `allowLive=false` 可按世界关闭实时路径。自动 `workers=0` 选择 1 到 4 个工作线程，内置服务器自动上限为 2。也可手动指定 1 到 8。指定 1 表示一个后台工作线程，纯主线程对照请使用 serial 参数。`allowSamples=false` 关闭手动服务端诊断。深度观察需添加 JVM 参数 `-Dparalleltick.deepProfile=true` 并重启，`deepDisabledForMods` 列出仅允许整刻计时的模组 ID。

## 构建和复核

1.0.0 的原成品、完整源码和当时的 CPU 试验包锁定在 bench/frozen，SHA256SUMS 对应原始文件。Alpha 2 保存在 bench/prior。Alpha 3 起的成品保存在 artifacts，各版排序对照源文件和校验值在 bench/prior 下。历史版本的说明、旧工具和测量原始记录保留在冻结源码包内。不要把基准 JAR 和新版本一起加入游戏。

```sh
(cd bench/frozen && sha256sum -c SHA256SUMS)
(cd bench/prior && sha256sum -c SHA256SUMS)
bash scripts/check-archive.sh /path/to/paralleltick-forge-1.20.1-1.1.0-alpha.5.jar
bash scripts/check-core.sh
./gradlew clean build
./gradlew -PgameTests :forge-1.20.1:runGameTestServer
python3 -B scripts/qualify.py docs/measurements/1.1.0-alpha.5 --jar /path/to/paralleltick-forge-1.20.1-1.1.0-alpha.5.jar
python3 -B scripts/paired.py docs/measurements/1.1.0-alpha.5/paired --check
bash scripts/box-bench.sh
```

完整构建包含九组 Java 测试、重映射 JAR 检查和三项离线性能对照。首次需要 ForgeGradle 开发依赖。成品位于 forge-1.20.1/build/libs。只运行 check-archive.sh 可用 Python 3.10 或更高版本离线复算，无需游戏。--jar 指向随附成品时还会核对确切文件身份。重跑游戏另需本地 1.20.1 原版服务端包和全新的输出目录。

```sh
bash scripts/release-check.sh /path/to/server.jar results/run01
```

[碰撞和寻路实验](docs/Physics.md)列出数值筛选与世界状态校验的区别。

本版是多线程实验分支。没有并行整个实体 Tick，也没有启用碰撞、寻路、红石或存档写入替换。仅提供 L4，未移植到其他版本。
