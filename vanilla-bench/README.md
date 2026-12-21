# 1.1 游戏内对照协议

从项目根目录运行 `bash scripts/release-check.sh /path/to/server.jar results/unique`。需要 Linux、JDK 17、Python 3.10+、Gradle 开发依赖和自行取得的 1.20.1 Mojang 原版服务端包。有完整缓存可在末尾追加 --offline。脚本校验输入，创建独立目录，使用游戏测试入口，完全不读取玩家存档。单独运行旧版五场景原版组可用 `bash vanilla-bench/run.sh /path/to/server.jar results-new`。

## Alpha 5 起的三组交替测试

`release-check.sh` 先构建成品及离线对照，再单独启动原版和 Forge，Alpha 5 随后运行开、关各 12 项 GameTest。Alpha 6 在默认、禁用、启用详细计时三种模式下各运行 14 项。从 Alpha 7 起，每增加一项实机功能增加一个对应的游戏测试。它要求全新输出目录。进一步的 SRG 验收需要自备四个模组，单机验收还需要显示环境，参阅 [兼容测试](../compat-srg/README.md) 与 [单机测试](../docs/Client.md)。原版独立服务端输入按 SHA-256 校验，游戏包和模组不随仓库分发。

原版沿用七场景协议，每场景 1,536 个计时刻。Forge 使用临时副本将上一版的排序实现移动到独立包，复用同一处注入点，在同一个世界、同一组实体间轮换三种策略 A、B、C。A 是上一版默认模式，B 是本版默认模式。Alpha 5 的 C 是关闭详细采样，Alpha 6 的 C 是本版串行。三种策略各自预热一次，重放 640 刻，自主 AI 1,920 刻。采用 ABC、BCA、CAB、ACB、CBA、BAC 六种顺序，每窗清空会话再预热 32 刻、记录 128 刻。每个场景每种策略 768 刻，七场景合计 16,128 刻，另有原版 10,752 刻。各场景的轨迹、计时边界和断言见下方 Alpha 4 协议。

`vanilla_report.py` 和 `paired.py` 只保留复算所需的标记和原始样本。summary.csv 合并所有样本后按最近秩算分位数。pairs.csv 每行比较同组三个连续窗口中的两个，以 baseline 列为分母。逐窗数据另存 windows.csv。线程 CPU 来自 ThreadMXBean 两次累计值之差，进程 CPU 含其他线程。时间采样来自 nanoTime，三者不可相加。默认得出的百分比只适用于该协议和该机器。

附加的 NaturalGameTest 不手动调用感知。每组 60 刻，保持实体位置固定，观察村民脑内候选列表的引用变化，独立查询并逐项核对原版稳定排序，记录每刻最多同时更新的村民数量。该测试不计入七场景耗时或加速统计。验证关闭、开启各运行一次，天然调度的峰值可能不同。

历史协议可用对应 Git 提交复现。当前脚本还保留了 Alpha 4 与 Alpha 3 的源码恢复步骤，供原有 scale、tail 和 crossover 测试使用。

Alpha 6 发布前曾运行一次调度试验，保存于该版本的 pilot 子目录。它与交付版共用完全相同的独立原版测量，各自在 Forge 内与重新编译的上版和同版串行对照交替执行。试验版使用全局抽样序号，在检查快照之前截断同伴，退避桶会阻止本刻后续派发。可在 Alpha 6 提交的独立源码副本内用 `patch -p1 < bench/alpha6-pilot.patch` 恢复试验源码并用 `python3 -B scripts/paired.py results/pilot` 重跑。这个补丁只用于性能重放，勿用作安装版本。新增加的多组隔离回归测试专门检验这些修复。

## 第一阶段的比较范围

Alpha 7 至 9 采用同一份重新采集并核验过的 Mojang 七场景原版基线，各版本独立启动 Forge 三组对照。每次都重新编译并切换到上版排序与调度实现。上版使用本轮的引导和计时环境，切换的是热路径代码。前版快照保存在 bench/prior。每次新构建还执行独立的离线数值基准，其中 frozen 基线仍为 1.0.0。重跑 release-check.sh 会重新采集原版。发布归档另含独立的客户端和兼容测试。

本轮新增的负载分析、碰撞与寻路诊断为手动触发，七组排序对照期间不开启。不要把排序时间的变化解释为这些功能的收益。各版的 Alpha 文档另外报告功能边界和专项测试。每版用 `python3 -B scripts/phase_report.py 7 --check` 复算文档中的七组表格，数字按版本替换。

## Alpha 4 七场景协议

`scripts/scale.py` 依次在临时副本启动原版、Alpha 3、Alpha 4 和反转窗口顺序的 Alpha 4。新测量不复用以前的原版结果。Alpha 3 通过恢复 bench/prior/a3 中三个已校验的排序源文件和版本号重建。新协议只替换测试场景、轨迹、计时、标识及窗口顺序，临时副本不会替换安装包。两版分别比较同版串行 S 和自适应 P。

- 原版每场景 4 窗。Alpha 3 与第一轮 Alpha 4 用 SPPS PSSP，第二轮 Alpha 4 用 PSSP SPPS。每条路径先预热 640 刻，村民场景为 1,920 刻。每窗再预热 128 刻，计时 384 刻。CPU 与内存参数见下文。两轮合并时先合并原始刻，再按最近秩计算分位数。
- 保留 villagers、fixed、churn、crowd。turn256、turn384、turn512 分别放置 225、353、481 个盔甲架及 32 名关闭自主 AI 的村民。每名村民每刻沿 X 轴前进三个位置并循环回绕，同一区段中所有其他对象均为候选。PTSTEPS 测量重放函数，含移动、身份验证、32 次感知与参考顺序断言。PTNS 测量整刻，已经包含该函数的工作。
- `scripts/scale_report.py` 复核日志、精确采样量、调度记账、两线程实际采用和轻负载零提交。summary.csv 包含每轮和合并结果，windows.csv 对应原始独立计时窗口，pairs.csv 为相邻窗口自适应相对串行的百分比变化。合并行不可再次计入样本量。功能验收和性能采样分开运行。
- `python3 -B scripts/crossover.py results/comparison` 在另一个独立临时副本里保留相同的触发位置和观察者输入，把 Alpha 3 的排序实现放入单独的命名空间，共用同一个注入标记。测试入口分别选择上版 A 或本版 B。每次切换都会关闭两个会话，再为本窗口新建一个双工作线程会话。每个场景同一世界、同一批实体。两版先各预热一次，再按 ABBA BAAB 重复三轮。每窗新预热 32 刻再测 128 刻。每组每版本共 1,536 刻。窗口短，容易受预热、后台负载和 GC 干扰。该测试副本仅供开发，不会打包。用 `python3 -B scripts/crossover.py results/comparison --create results/cross` 提取结果。
- `bash scripts/rank-check.sh` 把两版排序实现在同一 JVM 的同一线程交替运行。对上述五个移动场景预先构造 16 帧距离键，逐对象比对 Java 稳定排序。先预热 6 对，再测 12 对，交替谁先运行。每窗 4,096 次旧序验证及必要的重排。CPU 计时不含坐标读取、感知、快照、线程调度和世界操作。

## Alpha 1 至 3 历史短测

1. 原版组直接在原版 GameTestServer 中运行。1.0 组由冻结源码重新编译，在同版本 Forge 开发环境下运行。每种独立启动一次。三次正式归档的 alpha 短测 使用同一对原版和 1.0 基准。每次 alpha 都独立启动一个 JVM，在其中交错运行只用主线程版本 S 与自适应版本 P，顺序 SPPS PSSP。每次切换重建优化会话和缓存。两种模式使用相同的局部排序和完整验证。
2. 每组用 JDK 17、512 MiB 初始堆、1 GiB 上限、JVM 可见 4 个逻辑处理器、-Xbatch、种子 0、区块 (0,0)。每个场景每种策略先预热 640 刻，村民场景为 1,920 刻。随后四个窗口各额外预热 128 刻，计时 384 刻。共 1,536 个计时刻。每个 alpha 的四种比较口径合计 30,720 刻，三次短测共享两份基线，合计实际计时 61,440 刻，不含门槛调整前的试验和独立长测。
3. villagers 使用 48 名原版 AI 调度且移动速度为零的村民。其他四组有 32 名关闭自主 AI 的村民，每刻手动调用各自的实际感知方法，外加 128 个盔甲架，crowd 为 448 个盔甲架。fixed 保持不动。moving 每四刻按轨迹移动 8 名村民。churn 和 crowd 每刻移动 8 名。几何输入按 16 帧循环，预生成独立的稳定顺序，逐个比较全部 159 或 479 个候选的身份，计时包含断言。高频重放不能代表普通生存。
4. 从 tickTimes 取已结束的游戏刻。分位数按最近秩合并。PTCOST 来自每个窗口两端的 ThreadMXBean 累计计数差。依次为场景、窗口、模式、计时刻数、线程数、主线程 CPU 纳秒、排序线程合计 CPU 纳秒、进程 CPU 纳秒、主线程分配字节、排序线程分配字节、经过纳秒。跨窗口任务可能带来少量边界误差。进程还包括 GC、编译等，不能与按线程的结果相加。PTJVM 记录编译及垃圾回收。PTBEFORE 和 PTAFTER 是状态统计，差值给出对应窗口的工作量。
5. 归档内含被核验的游戏记录摘录、summary.csv、windows.csv、核心测量和独立功能测试标记。每个 alpha 的 `scripts/verify.py` 输入为相应的 docs/measurements 子目录。多个窗口不等于多个独立进程，CPU 没有独占。比较原版还包含加载器差异。固定组与小村民组若没有实际提交，不应把快慢解释为线程收益。

## 两种高频场景的长测

`scripts/tail-check.py` 分别恢复 Alpha 2 和 Alpha 3 到不同临时目录。脚本只改变 TickSeries 的场景列表、预热、窗口长度、窗口顺序和批次标识。每个构建独立启动一个 JVM，保留 159 和 479 个目标的每刻移动场景。每条路径先预热 1,024 刻，随后按 SPPS PSSP SPPS 交错。每窗再次预热 256 刻后计时 1,024 刻。各版本、各场景每条路径共有 6,144 个计时刻，196,608 次计时感知。每版每场景含两种路径及预热共 557,056 次逐对象比对。长测无单独原版组。不要把这组分位数与短测合并。

若需单独重跑长测，在工程根目录执行以下命令。输出目录应为新目录。已有完整缓存时第一条命令可以追加 --offline。

```sh
python3 -B scripts/tail-check.py results/long
python3 -B scripts/tail-report.py results/long --create results/normalized
```

归档的 pilot 子目录保留调整中等负载并行门槛前的短测和长测，两者与交付版分开。pilot 中的 alpha3 为内部试验构建，未作为安装包交付。它与交付版只在 LiveSort 的发批次条件和记账上有区别。可在 Alpha 3 原提交的独立源码副本中运行 `patch -p1 < bench/ungated.patch` 复原这一逻辑。重跑其长测后，给 tail-report.py 追加 --pilot。两组长测共享同一次 Alpha 2 对照，短测共享同一对原版和 1.0 对照。每个版本只启动一次进程，复测与试验之间有负载差异，不能将两个进程之间的全部时间变化归因于策略调整。

## 第二阶段逐版对照

Alpha 10 至 14 共用一份新跑的 Mojang 原版对照，避免重复计入样本量。每次交付构建后重新运行 Forge 交叉试验，逐一与原版、本次复测的上版排序以及同版串行比较。使用一个服务端线程、两个排序工作线程。平均耗时从原始游戏刻时长复算，包含极端慢刻。上版对照加载的是上一版本的排序和派发源码，和本版共用 Forge 适配层。没有启动手动命令的场景不衡量这些命令的优化。

开发下一版时，先在未改动源码的 Git 检出目录执行 `python3 -B scripts/freeze-prior.py 11`，将参数改为目标版本。脚本核实 HEAD 和工作树中的排序源码，冻结上一版并更新版本。可在上版 Git 提交仍可用时用 `--rev` 配合 `--verify-only` 复查。归档副本无需 Git 历史即可运行 `bash scripts/check-archive.sh`。

### Alpha 14 额外复测

在首轮结束、其他性能或游戏测试已经退出后，使用同一份代码再次执行以下命令。目标目录须为空或尚未创建，原版使用首轮对照。归档时 `repeat` 与 `paired` 并列，两个目录各自保存自己的计数和每刻时长。运行 `python3 -B scripts/repeat_report.py --check` 可复核第二阶段文档的双轮对照。

```sh
python3 -B scripts/paired.py /path/to/new-run --offline
python3 -B scripts/paired.py /path/to/new-run --create /path/to/results/1.1.0-alpha.14/repeat
python3 -B scripts/paired.py /path/to/results/1.1.0-alpha.14/repeat --check
```

### 均衡窗口位置的三轮对照

从 Alpha 14 起，`scripts/release-check.sh` 会在首轮后再启动两次 Forge，生成 `Comparison.md`。额外的同顺序复测保留为诊断记录，不参与三轮汇总。已完成首轮的目录可单独执行以下命令。

```sh
bash scripts/rotate.sh /path/to/new-rotations /path/to/results/1.1.0-alpha.14 --offline
python3 -B scripts/balanced.py --data /path/to/results/1.1.0-alpha.14
```

在 18 个窗口内，所有六种排列各出现一次，每个三窗口小组都包含全部三种模式。各进程保持预热顺序不变，仅循环改变计时窗口对应的模式。逐一核对每个场景、每个窗口的分配，要求三个进程中上版、本版、串行各出现一次。每组保留全部 16,128 个计时刻。若复测时只跑首轮，周期性慢刻会落在固定窗口，需在解释均值时说明。

## Alpha 15 的补充测量

沿用七场景、三进程的窗口位置轮换。重新运行一份官方原版对照。每个 Forge 进程都内置冻结的 Alpha 14 排序源码、本版默认和本版串行。分组汇总见 [Alpha 15](../docs/Alpha15.md)。原版与 Forge 的进程不同。跨版本判断优先使用同一进程里的旧版和新版。只复核已归档数据可运行以下命令。

```sh
d=docs/measurements/1.1.0-alpha.15
python3 -B scripts/balanced.py --version 15 --check
python3 -B scripts/piglin.py "$d/piglins" --check
for trial in sweep sweep2 sweep3; do
    python3 -B scripts/core-sweep.py "$d/$trial" --check
done
```

### 猪灵自主 AI

在同一 Forge 世界放置 40 只猪灵、40 只猪灵蛮兵和 80 个盔甲架。观察者保留 AI，移动速度为零，免疫僵尸化。每五刻改变盔甲架位置，感知由游戏触发。测量四种路径，分别为直接调用原版比较器、Alpha 14、Alpha 15、Alpha 15 串行。四组共用测试重定向，各预跑一窗，再按 ABDC、BCAD、CDBA、DACB 交错。每窗先用 60 刻校验每次候选身份和顺序，再测 200 刻。跨窗口保留 AI 内部状态，感知初始相位和世界活动仍可能波动。排序正确性比较在预热期间执行。计时期间检查观察者存活、调用数量、主线程和工作线程计数。测试类仅复制到隔离目录。

```sh
python3 -B scripts/piglin.py /path/to/new-piglin-run --offline
python3 -B scripts/piglin.py /path/to/new-piglin-run --create /path/to/new-piglin-data
```

### Linux CPU 绑定

执行 `python3 -B scripts/core-sweep.py /path/to/new-sweep`。需要 JDK 17、Linux、taskset 和 /proc。按当前允许的逻辑 CPU 编号升序使用 1、2、4、6、8、10 路，也包含不足十路时的最大可用数量。若要选择特定物理核，先从宿主机拓扑核实同核线程，再用 taskset 将整个脚本限制到选定的 CPU。Java 在启动时核对实际掩码。绑定不能排除虚拟机超售、频率变化和邻居负载。

复测脚本串行执行三轮，分别留在 sweep、sweep2、sweep3。每档独立 JVM，固定 192 MiB 堆、Serial GC 和同步编译。每批 384 个查询，每个 512 个候选。小幅移动用增量修复，方向翻转用上次全排后的入口。距离和上次排列在计时前生成。每个场景 12 轮预热，16 轮正式样本，轮换两个版本各自串行与并行的四种顺序。并行组由调用方负责一片，其余每条通道一片。整批耗时包含交接和等待，线程 CPU 合计包含主线程与工作线程执行体，不含进程其他线程。计时后逐下标核对 JDK 稳定排序。speedup 为同掩码同版串行总耗时除以本组总耗时。cpu_ratio 为相应 CPU 总耗时比。单路的两个入口均为串行，用作波动参照。实际游戏不等待整批返回。

## Alpha 16 的整刻吞吐与线程数

七场景保留原先的窗口和轮换方式。Alpha 15 对照使用冻结的排序及调度类。工作负载切到旧版会话时，本版线程局部会话已被清除，盔甲架查询仍走原始入口。对新版默认和串行两组，按每窗实测盔甲架数量 × 刻数核对 `cartQueries`。全部实体的 Tick 仍由游戏驱动。

### 七倍目标

`scripts/single-control.py` 在单独的 Linux 子进程设置 CPU 亲和性。选择当前可用的第一个逻辑 CPU，使用未修改的 Mojang 服务端和相同七场景，JVM 核对 /proc/self/status 及可见处理器数。基线还保留未绑核的独立原版和同一 Forge 进程的上一版、本版串行。两种原版各测 10,752 刻。绑核限制整个 JVM，不能隔离单个物理核的超线程，不能模拟老 CPU 的频率、指令吞吐与缓存。

`scripts/target.py` 从每刻原始耗时求各场景均值。七种场景同权。用原版平均耗时除以 Alpha 16 平均耗时衡量同工作量吞吐。单路原版的七分之一是本版要达到的时间预算。专项密度、纯数值排序和不同线程预算不并入总分。判断使用未四舍五入的总耗时。

### 同区块密度

`bench/Density.java` 在官方原版和 Forge 中执行相同日程。每档 128、512、1,024、2,048 或 4,096 个无重力盔甲架，每层最多 256 个，坐标跨 16 × 16 × 16 个方块。上下层包围盒可能相交。没有矿车、玩家或其他负载。每档各组预跑 60 刻，每窗再预热 12 刻、计时 48 刻，各组六窗。Forge 按 ABBA 重复三次，A 为上版，B 为本版。每窗前后核对位置、存活、数量及年龄增量。常规原版和 Forge 合计 4,320 个完整游戏刻。Linux 下再用单逻辑 CPU 运行 1,440 刻独立官方原版。独立原版组会受到不同启动、JIT 和 GC 时机影响。极端密度仅适合展示大量无关候选造成的开销，无法预测混合生存世界的玩家上限。

### 真实游戏中的工作线程

`scripts/worker-scale.py` 在同一 Forge JVM 中轮换后台线程上限 0、1、2、4、6、8。0 表示只运行主线程。JVM 可见处理器数保持不变，未绑定每个线程。每档先预热 640 刻，再采用六行交叉顺序，每档在六个位置各出现一次。每窗预热 32 刻，计时 128 刻。256、384、512 三种候选数量共计 13,824 刻，每次感知验证候选顺序。限额不等于实际使用的物理核心。收集主线程与排序线程 CPU 时间、进程 CPU 时间、整刻耗时、同一批次有结果被采用的最大贡献线程数以及提交和采用总数。

### 离线复核

```sh
d=docs/measurements/1.1.0-alpha.16
python3 -B scripts/balanced.py --version 16 --check
python3 -B scripts/single-control.py "$d/single" --check
python3 -B scripts/density.py "$d/density" --check
python3 -B scripts/single-control.py "$d/density-single" --density --check
python3 -B scripts/worker-scale.py "$d/workers" --check
python3 -B scripts/target.py "$d" --check
python3 -B scripts/target_chart.py "$d" --check
```

需要从头重测时，在具备游戏开发依赖和 JDK 17 的 Linux 机器上执行 `bash scripts/release-check.sh /path/to/server.jar /path/to/new-output`。单路部分需要 /proc 与 CPU 亲和性支持，纯数值绑核曲线还需要 taskset。请让不同测试进程顺序运行。性能数据不涵盖多人容量、整合包长期稳定性或物理十核机器。

### JFR 定位

运行 `python3 -B scripts/tick-profile.py /path/to/new-trace --offline`。采样间隔 2 毫秒，筛选 Server thread 的 jdk.ExecutionSample 和 GameTestServer.tickServer 栈。使用 48 名村民、479 候选小幅移动与 512 候选大幅重排三个场景。采样包含预热与游戏测试自身执行的工作，多个嵌套方法可以同时计数，百分比不能相加。脚本单独运行，采样时间不计入速度对照。旧版本可从其检出目录用同样的分析驱动与 TickSamples.java 复测。JFR 文件可能含机器路径和 JVM 选项，只保留在本地。

## Alpha 17 的存活判断与失效验证

每轮从冻结的 Alpha 16 中还原上版排序、线程池、调度器和矿车查询计数。切换到上版时没有新版会话。两版都验证每个盔甲架实际完成矿车查询。新版默认和新版串行还要核对原始判断次数、复用次数、候选总数以及查询总数。每次主动重放有 32 名观察者。受控场景每刻重新判断的目标数必须恰好等于区段内的实体总数，含观察者。自主 AI 组按实际调用次数核算，不假设同样的重叠率。

在测试目录运行的单独差分实验不计时。每次感知前用当前包围盒、原始谓词和原始比较器独立计算结果，再逐个对象用引用相等比对脑内记忆。固定随机种子为 17012001，三类观察者共 32 个，目标为 128 个盔甲架。每刻穿插状态改变、同 ID 替换、死亡与恢复、重叠、跨区段和距查询边界正负 0.0000001 方块的移动。额外运行关闭复用的 GameTest，确认已有排序和矿车索引仍然工作。

```sh
d=docs/measurements/1.1.0-alpha.17
python3 -B scripts/sense_report.py "$d" --check
python3 -B scripts/sense_audit.py "$d/sense-audit.log" --check
python3 -B scripts/balanced.py --version 17 --check
python3 -B scripts/target_chart.py "$d" --check
./gradlew -PgameTests -PdisableSense :forge-1.20.1:runGameTestServer
```

### 密度的反向复测

Alpha 17 起，盔甲架压力场景不调用生物感知。先按 ABBA、再用新进程按 BAAB 各重复三次，预跑顺序也从 AB 改为 BA。两次都做年龄与位置核验。两组官方原版各用自己的全部 288 个计时刻，Forge 组每版每档使用 576 个计时刻的原始值重算均值和 P99。交互图采用合并值，版本报告同时显示两个进程各自的结果。改变顺序可以检查窗口位置偏差，不能消除不同进程的所有编译和主机负载差异。

### 单路十核机器的复测

Linux 下可以用下面的命令选出同一插槽、不同核心各一个逻辑 CPU，排除同核的另一个硬件线程。需要本地的 1.20.1 官方服务端文件、JDK 17 以及足够的测试资源。输出目录使用新路径。若只找到更少核心，第一条命令会报错，后面的测试不会启动。

```sh
mask=$(python3 -B scripts/core-mask.py --cores 10) &&
taskset -c "$mask" bash scripts/release-check.sh /path/to/server.jar results/ten-cores
```

也可以给第一条命令附加 `--socket 1` 指定插槽。进程绑核不保证独占核心。工具只能核对操作系统报告的拓扑，虚拟机中的核心编号不证明宿主机的物理布局。保留固定套件的 JVM 处理器数和双排序线程配置，另用线程档位实验观察扩大工作线程上限的影响。对照中的单路原版仍另行绑定到一个逻辑 CPU。额外的 `topology.json` 只记录允许的处理器编号、插槽、核心及虚拟化标记，不保存整份系统信息。

## 1.1.0 的移动村民与连续运行

`bench/Roaming.java` 在每个计时窗口前后逐一检查 80 名村民。活动范围所在的两个区块保持加载，石台宽 24 格、深 16 格，外围有三格高的围墙。保留原版重力、移动速度和自然感知。每组计时六窗，每窗 160 刻。Forge 的三种模式依次轮换窗口位置。每个位置的两端各读取一次坐标，报告净水平位移至少一格和首尾位于不同区块的次数。每次查询的范围、目标数量和路径可以不同。

以下命令在仓库根目录运行。`server.jar` 指单独提供的 1.20.1 官方服务端。已缓存依赖时可在 Forge 和采样命令末尾追加 `--offline`。请使用新的输出目录。

```bash
python3 -B scripts/roaming.py results/mobile --server /path/to/server.jar
python3 -B scripts/roaming.py results/mobile --forge
python3 -B scripts/roaming.py results/mobile --create results/checked
python3 -B scripts/roaming.py results/checked --check
python3 -B scripts/tick-profile.py results/mobile-profile --roaming
python3 -B scripts/roaming.py results/mobile-profile/continuous.log --endurance
```

采样进程只运行本版默认设置，首次预热后继续使用同一会话。每个窗口前另有 40 刻预热，75 窗共计时 12,000 刻。保留全部窗口，单独记录主线程的 JFR 调用栈分布。采样数据不混入速度对照，不把测试服务器的模拟刻折算成长时间多人在线证据。

同进程 Alpha 17 对照使用 `bench/prior/a17` 中冻结的旧排序和策略、原有感知过滤器和原版列表分配。旧版与本版共用没有改动的存活标记类和同步更新注入。感知器的整数提示字段随共同的混入存在，旧版不使用该提示。两个版本的基准和可分发包均分开核对。原始档案号 18 表示正式版，标签为 `release`，纯排序核数实验沿用 `a18` 标记。
