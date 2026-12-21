# ParallelTick 1.1.0 安装与回滚

适用于 Minecraft Java 版 1.20.1、Forge 47.4.10、Java 17。单机优化集成服务器。联机优化安装了模组的服务端。客户端帧时间诊断需要在本地安装。

## 安装前

- 先关闭游戏或服务器并备份存档。升级前将旧的 ParallelTick JAR 移出 `mods`，保留一份以便回滚。
- 解压交付包。只将 `mods/paralleltick-forge-1.20.1-1.1.0.jar` 放进目标实例的 `mods` 目录。直接下载 JAR 的用户可以跳过解压。压缩包、校验文件、报告都留在游戏目录外。
- 校验值见发布目录的 `SHA256SUMS`。在下载目录可以用以下命令计算单独下载的 JAR 的 SHA-256，与发布目录中的同名文件对照。

Windows PowerShell

```powershell
Get-FileHash -Algorithm SHA256 .\paralleltick-forge-1.20.1-1.1.0.jar
```

Linux

```bash
sha256sum paralleltick-forge-1.20.1-1.1.0.jar
```

## 启动后

1. 在管理员账户或开启命令的测试世界中运行 `/paralleltick status`。观察 `live` 和 `reason`。只有 `live=true` 且 `reason=verified` 时实时优化才生效。原版启动器需选中 Forge 实例。
2. 进入村民交易区或实体密集区域。预热后运行 `/paralleltick profile 200`，等采集完毕再查看状态。需要了解具体负载时单独运行 `/paralleltick workload 600`。单机可另用 `/ptframes 600` 查看客户端帧间隔。
3. 比较活动前后的计数变化。`sizedQueries` 增长代表新列表使用过初始容量提示。`senseHits` 增长代表复用了当刻的正向存活判断。`parallelUsed` 增长代表实际采用了后台计算的排序。三个指标分别统计。少量实体或自然 AI 调度时，后台计数可能一直为零。
4. 如果看到 `reason=unverified-mods`，实时路径已停用。只有 Minecraft 1.20.1、Forge 47.4.10 和 ParallelTick 三项的组合默认启用优化。含其他模组的实例以回退兼容为主。请勿为提高计数而强制绕过兼容检查。

## 选择运行方式

默认模式根据近期可用结果和预算决定是否派发。以下参数是可选的 JVM 参数，修改后需要重启。使用专用服务器时将参数加入 Forge 的 `user_jvm_args.txt`，单机请在对应实例的 Java 参数里设置。对照测试一次只改一个参数。

| 目的 | JVM 参数 | 仍生效的功能 |
|---|---|---|
| 测量后台排序成本 | `-Dparalleltick.serial=true` | 本地排序、感知复用、列表容量提示和矿车索引 |
| 隔离感知查询变化 | `-Dparalleltick.disableSense=true` | 排序和矿车索引 |
| 禁用实时优化 | `-Dparalleltick.disableLive=true` | 基础诊断 |

## 排查与回滚

- 出现异常顺序、卡顿或 `faults` 增长时，保留日志和模组版本列表。在同一份存档的副本上先关闭全部实时优化，再移除模组对照。使用相同路线和实体数量，比较多轮平均耗时与慢刻。短时间保持 20 TPS 无法说明服务器还能容纳多少人。
- 回滚时先正常保存并退出。移除本版 JAR，按需换回备份的旧版。移除排查用的 JVM 参数。模组没有添加世界数据格式。如果存档本身异常，先保留问题副本，再恢复安装前的备份。
- 离线报告 `ParallelTick-1.1.0-Target.html` 可用浏览器本地打开。固定七场景、自由移动和极端密度分别统计。实测使用云主机，不代表特定十核老至强、多人物理服务器或任意整合包的表现。
