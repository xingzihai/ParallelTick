# Forge 47.4.10 的 SRG 成品兼容测试

此处只放测试代码。所有测试在 Minecraft 1.20.1、JDK 17、Forge 用户开发环境的无界面 GameTest 目标下进行。把用户开发类路径中的映射游戏库换成同版本 ForgeGradle 生成的 SRG 游戏库，使已重映射的成品 JAR、真实第三方模组和 Mixin refmap 都按交付时的符号名工作。未使用面向玩家的正式专服或单人启动器。未测试在线验证、多人连入、客户端渲染或整合包长期运行。

## 运行条件

使用 Linux、Bash、Python 3、JDK 17、GNU coreutils 及工程中的 Gradle Wrapper。先在工程根目录生成 JAR，再启动一次常规 Forge 开发 GameTest，保留生成的映射与类路径文件。示例假定本目录位于项目根目录的 `compat-srg/`。

```bash
./gradlew clean build
./gradlew -PgameTests :forge-1.20.1:runGameTestServer
bash compat-srg/verify.sh forge-1.20.1/build/libs/paralleltick-forge-1.20.1-1.3.0.jar \
    /path/to/local/mods results/srg01 \
    active pack off deep separate baseline create twilightforest modernfix ferritecore
```

只测不需要外部模组的场景时，可以把第二个参数设为 `.`，最后只指定 `active off deep separate`。结果目录必须尚不存在。运行过程中每个场景会在结果目录内分别创建全新世界和独立的 mods 目录，记录 `run.log`、`checksums.txt`、`measurements.txt`。不要将测试生成的 JAR 用于日常游玩。

需要四种外部模组时，使用有权使用且来自可信来源的文件。文件名和 SHA-256 见 `mods.sha256`。这些文件不随源码包分发。复测使用 [Create 6.0.8](https://modrinth.com/mod/create/version/8amzvn9x)、[暮色森林 4.3.2508](https://www.curseforge.com/minecraft/mc-mods/the-twilight-forest/files/5468648)、[ModernFix 5.28.14](https://modrinth.com/mod/modernfix/version/LIS9Aj7N)、[FerriteCore 6.0.1](https://modrinth.com/mod/ferrite-core/version/DG5Fn9Sz)。Flywheel、Ponder、MixinExtras 等随本次对应依赖加载。检查版本和输出中实际加载的模组清单。

## 差异检查

| 场景 | 输入 | 目的 |
|---|---|---|
| active | Forge 和待测 JAR 的私有测试副本 | 保留默认实时排序资格 |
| off | 同一方式追加测试，设置 JVM 参数关闭实时排序 | 比较纯原路径 |
| separate | 未改动成品与独立测试模组 ptlab | 验证有其他模组时的自动回退 |
| deep | 未改动成品、ptlab、深度诊断 JVM 参数 | 检查观察回调、无效快照及 128 与 129 候选 |
| baseline | 四种第三方模组及 ptlab | 不加载 ParallelTick |
| previous | 四种第三方模组、ptlab 和 1.0.0 成品 | 比较旧版行为 |
| pack | 四种第三方模组、ptlab 和当前成品 | 验证组合加载、实时排序关闭及回退行为 |
| create、twilightforest、modernfix、ferritecore | 各自单装、ptlab 和当前成品 | 验证单个模组及其依赖下的加载与回退 |

- `active` 和 `off` 需要保留恰好三项模组清单。测试程序复制待测 JAR，向副本中追加测试类及其内部类和测试房间，逐条核对所有原有条目内容完全一致。运行中的测试副本与成品文件哈希不同。其他包含 ParallelTick 的场景使用原封不动的 JAR。
- `ptlab` 本身会触发未验证模组保护。因此装有第三方模组的用例只检验回退路径的行为及模拟交互，不能推出这些模组下已启用多核优化。配置中的第三方模组均未修改。未切换模组版本，未覆盖全部配方、机械结构、维度交互或自定义 AI。
- 固定测试场景有一名村民和 64 个盔甲架。第 30 刻移动候选，第 60 刻删除并替换候选，第 80 刻将所有候选重叠。每刻读取感知记忆并按实体身份与稳定顺序逐一核验。100 刻的顺序摘要仅用于跨运行检索，完整比较在游戏内进行。每个场景还检查 40 刻漏斗转移和活塞状态。
- 在暮色森林条件下，额外验证鹿推进 20 刻且被村民感知。机械动力条件下，在第 20 刻读取创造马达和相邻传动轴，随后移除动力并于第 40 刻核对停转。
- Create 6.0.8 发布包自带测试生成器在这套 SRG 用户开发环境中报告缺少测试模板。Forge 在检查允许的测试命名空间之前调用生成器。只有含 Create 的对照试验启用独立测试模组中的 `LimitGenerated`，从测试注册表中排除 `CreateGameTests.generateTests`，让夹具只跑指定的 ParallelTick 用例。所有含 Create 的场景均核对排除标记。此项不属于玩家成品，不表示 Create 自带测试已通过。
- 兼容测试的命令采样值只用于检查功能。硬件调度、同期的其他功能测试、初次加载和加速推进都会造成波动，不可据此报告游戏性能。

## 当前覆盖

各个 alpha 版本分别重跑 active 和 pack。测量标记见各版本 docs/measurements 子目录中的 checks/active.txt 与 checks/pack.txt。其他组合为可运行的扩展用例，1.0 的历史记录见冻结源码。

### Alpha 17 的同步数据验证

在第 100 刻完成原有的轨迹记录后，连续追加三次查询，分别检查目标仍存活、生命值归零和恢复时的候选身份与排序。原有的 100 刻摘要不计入这些追加查询。重映射 JAR 在纯 Forge 下必须出现实际复用和足量的重新读取，未验证的整合包必须保持所有存活优化计数为零。测试代码只进入测试环境。

## 1.1.0 的成品验收

上面的十组配置对应 [本版记录](../docs/measurements/1.1.0/checks)。启用和关闭实时功能时使用追加测试类的副本并逐个核对原条目，其余安装组把原始 JAR 和测试模组分开加载。单独的扩展测试模组也会触发清单保护。四个第三方模组分别验证启停和组合加载，组合另设不装 ParallelTick 的基线。1.1.0 的 `active` 组要求 103 次查询中 102 次使用初始容量提示，实际大小改变两次。其余安装组不允许报告优化计数。

这些配置检验生产映射、启停和限定轨迹。原有服务端、真实登录、多人模组同步和存档迁移仍需分别验收。

## 1.2.0 的空间查询

`active` 与 `off` 各有五项测试。向测试副本追加区段遍历、推挤与兴趣点查询的测试类。逐条比对原有 JAR 内容。独立测试模组和不装 ParallelTick 的对照会剔除这三项新增测试，仍使用原有的组合检查。发布记录覆盖启用、关闭、深度采样和四模组组合四组。测试世界关闭 Forge 自动版本检查，游戏实例不受影响。

## 1.3.0 的行为遍历

`active` 与 `off` 在原有五项基础上都增加一项。给村民增加、移除和复制行为配置，反复切换运行状态。将每次调用的对象身份、顺序和重复次数与原版 `getRunningBehaviors` 逐项对照。独立模组场景仍使用未改动的成品。这里的 `off` 通过 JVM 关闭全部实时优化，常规开发环境另测仅关闭行为优化的情况。历史版本的复现请使用相应版本的测试目录。
