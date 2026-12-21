# R1 的测量方法与复现

本目录只用于 Minecraft Java 版 1.20.1 的本地 GameTest。它沿用项目已有的 [官方服务端启动器](../../vanilla-bench/Launcher.java)、[Forge SRG 启动参数生成器](../../compat-srg/prep.py) 和测试结构。请勿将测试夹具或探针装入生产服务器。

## 场景

[Arena.java](Arena.java) 为四个对照组安排同一套场景。每个游戏进程使用新建的种子 0 测试世界。在同一个区块内搭建 16×16 地板及四格高围墙，生成点位于 Y=220。实体都设为持久化，关闭挤压伤害以保持密度。保留游戏原有的实体更新和推挤逻辑。没有玩家、客户端渲染、脚本调用 AI 传感器或批量重置位置。

| 场景 | 实体和初始布局 | AI | 运动 |
|---|---|---|---|
| empty | 空围栏 | 无 | 无 |
| grid64 | 64 只猪，8×8 网格 | 关闭 | 无重力，移速为零 |
| pile256 | 256 只猪，同一点 | 关闭 | 同上 |
| pile512 | 512 只猪，同一点 | 关闭 | 同上 |
| pen256 | 256 只猪，16×16 网格 | 开启 | 正常移动，受围栏限制 |
| village96 | 96 名村民，10 列网格 | 开启 | 正常移动，受围栏限制 |
| brain192 | 192 名村民，同一点 | 开启 | 无重力，移速为零 |

正序按上表执行，逆序颠倒场景顺序。每个场景预热 120 刻，随后连续采集 180 刻。每刻从 MinecraftServer.tickTimes 读取上一刻的槽位，校验时间连续性。每个场景结束时核对实体存活、累计更新次数、所在区块以及同点组的坐标。切换场景时移除实体。初始化、切换、最终写文件与退出均在采样窗口之外。无客户端、无网络玩家。GameTestServer 快速连续推进，时间不含为维持 20 TPS 的休眠。AI 随机性和进程内部状态未锁定。

## 实验组

- 无探针对照包括官方原版、Forge 47.4.10 加测试夹具、Forge 加 ParallelTick 1.2.0 和 1.3.0。后两组在私有 JAR 副本中加入夹具，逐项核对原版成品条目的字节，避免额外的模组 ID 改变兼容策略。退出前查询 L4 状态。[status.csv](results/status.csv) 包含预热与正式窗口合计的会话计数，空值表示该版本没有相应字段。
- 原版 timing 组在 13 个方法上挂接 [Probe.java](Probe.java)。[Meter.java](Meter.java) 只计服务端主线程，按嵌套栈最内层归属时间。分母为相同 180 刻的整刻纳秒总和。other 是 tickChildren 内未分类部分，outside 是整刻其余时间。实体更新、AI、推挤均从自身时间里扣除了已计入子项的耗时。pushQuery 是 pushEntities 直接调用的无类型 Level.getEntities，push 是该方法剩余时间，包含查询前后处理。其他查询包含另两类计时项 query 和 typed。AI 合并 ai、brain、sensor、nearest、path 五项。move 是 Entity.move 内剩余时间，不含已单列的实体查询。探针也会影响编译和缓存，结果只用来定位大项。
- 原版 audit 组在 EntitySection 内记录实际取出的包围盒及相交结果，单独统计推挤查询扫描数、相交数、返回列表长度和有序签名。wide 表示一次查看至少 128 个包围盒。changed 是同一刻内所有被观察到的重复检查中，包围盒与该实体本刻第一次被检查时不同的次数。该指标按检查次数加权，无法检测第一次观察前的变化、变化后又恢复的情况或未访问的对象。签名按对象首次出现在推挤结果中的顺序编号，每刻对各次结果长度和成员顺序滚动计算 64 位摘要。它只能提示同一进程内的结果是否变化，不能证明语义等价。
- 原版 sample 组仅在 tickChildren 入口和出口记录 JFR 时间窗，使用 1 ms 目标周期采集 jdk.ExecutionSample。[Samples.java](Samples.java) 过滤服务端线程，按时间窗匹配游戏刻。输出为含指定栈帧的样本数，父子项可重叠。pushData 是推挤查询中包含 SynchedEntityData.get 的样本，pushSelector、pushBox 和 pushSection 分别要求 EntitySelector、AABB 和 EntitySection 的栈帧。JIT 内联、栈截断和稀疏采样会改变这些计数。样本占比不能换算为精确墙钟耗时。
- [overhead.csv](results/overhead.csv) 使用各探针组的整刻中位数除以同序原版中位数。独立进程间存在波动，比值小于 1 也可能出现。audit 的时间不用于热点归因。版本表的倍率均以参考耗时除以目标耗时，p95 取向上取整的秩，所有正式样本均保留。

## 复核

在本目录运行以下命令，使用 Python 3.10 或更新版本即可复核已有 CSV。它会重新计算摘要并检查散列值。

```bash
python3 -B report.py results
```

完整重跑使用 Linux、Bash、GNU coreutils、Python 3.10+、JDK 17、ASM 9.8、官方服务端捆绑包、仓库里的两个成品和 ForgeGradle 的 GameTest 缓存。先在仓库根目录按原项目方式生成 Forge 测试类路径及映射，再回到本目录。PT_CPFILE 和 PT_MAP 可覆盖 forge.sh 中的默认绝对路径。只使用受信任的本地输入。

```bash
export SERVER=/absolute/path/to/server-1.20.1.jar
export ASM=/absolute/path/to/asm-9.8.jar
work=$(mktemp -d)
bash controls.sh "$work/controls"
bash profiles.sh "$work/profiles"
python3 -B report.py "$work/results" --collect "$work"
python3 -B report.py "$work/results"
python3 -B chart.py "$work/results"
```

每个模式使用独立 JVM，目标进程设置 ActiveProcessorCount=4，未绑定物理核心。原版堆为 512–1600 MiB，Forge 沿用原兼容测试参数 256–1700 MiB。测试机器为 Linux 云环境，处理器标识 AMD EPYC 9V74，JVM 默认可见 9 个逻辑处理器，Temurin 17.0.21.1+2。两种启动器有环境差异，跨加载器比较反映整个配置。脚本按顺序运行，避免其他压力测试同时占用资源。原始 JFR、日志、世界和第三方字节码只在临时目录中保留。

| 本次输入 | SHA-256 |
|---|---|
| 官方 1.20.1 捆绑包 | `3af73a9dc5a102e38147946360dd27d4d70bae7055bf91cf2151cd5d121b79e0` |
| ASM 9.8 | `876eab6a83daecad5ca67eb9fcabb063c97b5aeb8cf1fca7a989ecde17522051` |
| 1.2.0 | `4bacf0b86aa7357e1aa6a744e2a86b8a4bda223d3796e772b5a727a7a87d119b` |
| 1.3.0 | `cd299c042286450c357d4c4484212966951ecd360604599848e037b44e202e0c` |
| 测试结构 | `7a24f5fe1edc1a289b4db4902ff23e121dd8110bcd171ef2b88b99711ce68765` |

初次试跑发现外圈活动猪与围墙相交，存活和位置检查未通过。随后将网格生成坐标收至区块内 1.75–14.25。正式统计只包含修正后的场景。正序 1.3.0 与正序 timing 曾并发运行，均已排除并在两轮对照结束后各自单独补跑，故表中正逆序指场景顺序。
