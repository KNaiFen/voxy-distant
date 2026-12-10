# Voxy Distant

Voxy Distant 是 [Voxy](https://github.com/MCRcortex/voxy) 的附属 Mod，它让 Voxy 除了在本地生成 LOD，还能从多人服务器接收预先生成或缓存的远景。并且能让客户端按距离接收所需精度的LOD，远的只接受低精度LOD，靠近时再补齐高精度LOD；这样减少了需要下载的数据量和服务器出口流量：载荷**降低十倍**的同时保持画面质量基本不变（只要你不放大看🤓）。让 Voxy 远景在多人服务器上实际可用。

Voxy 的 LOD 分为 L0～L4，每个体素的边长分别约为 1、2、4、8、16 个方块。默认设置 `32:0,64:1,96:2`：近处约 32 区块传 L0，中距离传 L1，更远处传 L2；由近到远接受的LOD精度逐渐降低，远处少传看不清的小方块，多列 LOD 再合并压缩，最大限度在保留画面表现的基础上，节省传输带宽。

## 传输表现

测试场景：Forge 1.20.1 服务端，预生成了半径 **256 区块**内的地形和完整 L0～L4 远景 LOD，带宽上限 30 Mbps。

接收客户端是无LOD缓存，角色站在原地不动，接收半径 **256 区块**内的 **205,548** 列 LOD 远景。

| 同一半径 256 区块范围 | 数据量 |
| --- | ---: |
| 服务端缓存中的完整 LOD 数据（205,548 列） | **1,500.46 MB** |
| Voxy Distant 默认设置下，客户端实际收到的 LOD 载荷 | **117.93 MB** |
| 相比完整 LOD，减少的流量载荷 | **1,382.53 MB（92.14%）** |

表中服务端数据量是这 **205,548列** 完整 LOD 在硬盘上占用的空间。如果把这些数据直接发给玩家，就需要约 1,500.46 MB；Voxy Distant 优化下，本轮实际只发了 117.93 MB，按此口径每位玩家少用约 **1,382.53 MB（92.14%）** 的 LOD 流量载荷。
LOD 从首片传输到末片约 **62.34 秒**，平均载荷吞吐 **15.13 Mbps**；客户端应用速度约 **3,287 列/秒**。

[完整测试条件与结果](../docs/voxy-distant/reports/cold-client-transfer.md)。

## 安装

支持 **Minecraft 1.20.1（Forge 47.4.0～47.x）** 和 **Minecraft 1.21.1（NeoForge 21.1.228+）**，均需要 Java 21；Windows x64、Linux x64 和 macOS ARM64 原生库分别打包。macOS ARM64 包已恢复所需依赖，客户端 OpenGL 渲染兼容性尚未在真机验证。

| 安装位置 | 所需 Mod |
| --- | --- |
| Forge 1.20.1 客户端 | Voxy Distant、[Noxy](https://github.com/KNaiFen/noxy) `0.1.39+`、[Embeddium 0.3.31](https://modrinth.com/mod/embeddium/version/UTbfe5d1) |
| NeoForge 1.21.1 客户端 | Voxy Distant、[Noxy](https://github.com/KNaiFen/noxy) `0.1.39+`、Sodium（实测 `0.8.13`） |
| S&R 转向架远景（客户端可选） | 独立 [Noxy Railways Compat](railways-compat/README.md)，配合已有 Create 和 Steam 'n' Rails |
| 专用服务器 | Voxy Distant；无需安装 Noxy 或客户端渲染 Mod |

把对应平台的安装版 JAR 放入游戏或服务器的 `mods/`：文件名以 `-windows.jar`、`-linux.jar` 或 `-macos-arm64.jar` 结尾。Windows 客户端配套 Noxy 推荐使用 `noxy-0.1.41+1.20.1-legacyforge-windows.jar` 或 `noxy-0.1.41+1.21.1-neoforge-windows.jar`，其他平台选择同名平台后缀；替换旧 Voxy/Noxy JAR，并移除已迁入本体的独立 Voxy SR/Shadows；开发包仅用于编译。服务器安装 Voxy Distant 不会强制客户端安装；未安装的客户端可正常进服，仅不接收服务端远景。多人远景传输需要两端安装兼容的 Voxy Distant；客户端仍可连接没有 Voxy Distant 的服务器，但不能从中下载服务端远景。

当前源码已将 Voxy 内部的接收、网格、节点与保存修改迁入配套 Noxy，使用客户端 VD 时必须使用上述 Noxy 版本。公开发行的旧包仍按对应发行说明安装；本次迁移尚未发布。

进入游戏后，在原版“选项”页点击 **VD** 按钮，或从 Mod 列表打开 Voxy Distant 配置。**LOD 玩家与载具**子菜单设置玩家、载具和火车的总开关、范围与数量；**LOD 轨道**子菜单设置轨道开关、曲轨简化、范围与数量，保存后生效。配置文件为 `config/voxy_distant.toml`；OP 可在 VD 页面远程调整服务器设置。远程设置对象与轨道需服务端 VD 0.2.62+，旧版本仍可编辑原有服务端参数。

服务端的 `[server]` 下有 `uuid = ""`：留空时沿用已有 LOD 数据库 UUID 或自动生成，并将值写回配置；也可自定义 1～64 位字母、数字、下划线或连字符，修改后重启服务端生效。服务端把配置值与存档专属 UUID 做 SHA-256 摘要，取 URL-safe Base64 中间 5 位作为后缀，下发身份为 `<配置值>-<后缀>`。同一存档的域名、IP、端口别名共用 `.voxy/saves/<身份>/`；同配置的不同局域网存档、重建后的服务端存档使用不同后缀。旧 UUID 与地址缓存保留，不自动合并。仅删除 LOD 数据库也会重新生成存档标识。VD 设置页面的其他保存与重读操作会保留文件中的配置值。

`0.2.48` 配套 Noxy `0.1.22` 等待支持 VD 的服务器下发身份后再打开缓存，避免登录时先创建地址目录。身份和维度目录格式沿用上一版，现有身份缓存继续使用。

`0.2.49` 配套 Noxy `0.1.23` 修复地图身份切换后错误扣减服务线程的问题；持续接收掉速的实机采样、缓存局部性分析与修复边界见 [调查报告](../docs/voxy-distant/reports/receive-slowdown-20261015.md)。

`0.2.50` 配套 Noxy `0.1.24` 按 32×32 区域连续补齐远处缺失数据，并合并等待快照期间的保存任务；近处补齐和已有缓存更新仍按距离优先，移动后重新排列区域。[验证结果与适用范围](../docs/voxy-distant/reports/receive-locality-fix-20261015.md)。

`0.2.52` 配套 Noxy `0.1.26` 在接收会话内合并相邻响应的父节点保存，渲染与占用信息仍立即发布；每个接收 tick、达到节点阈值及关闭会话时提交。服务端请求准入保留相同持续速率，允许结转一个 tick 的未用额度，减少客户端与服务端 tick 错位造成的重试。`0.2.51` / Noxy `0.1.25` 方案已撤回。[接收批次优化验证](../docs/voxy-distant/reports/receive-batch-optimization-20261015.md)。

## 功能与当前状态

- 单人世界在玩家周围生成远景，复用已经保存的完整 LOD。
- 多人服务端缓存 L0～L4，按距离选择精度并合批压缩；移动、转向和靠近时继续补齐。
- 支持已有世界导入、预生成、带宽与内存预算、服务端负载节流，以及客户端手动重建覆盖索引。
- 当前版本 **0.2.76**（支持 Forge 1.20.1 与 NeoForge 1.21.1），地形协议 **20**，独立对象频道 **8**（NeoForge 1.21.1 安装 Vettura 时额外启用可选赛道频道 `voxy_distant:vettura` v1）。配套 Noxy（Forge 1.20.1 与 NeoForge 1.21.1 最低依赖 `0.1.39+`，推荐 `0.1.41`）仅保留 RocksDB 数据库，原生依赖按平台分包；已包含原生 SR 深度、可选客户端握手、后台接收、接收节流修复，以及结构化诊断、高速移动恢复、节点与缓存版本一致性、死亡重生、维护后原地恢复、单人缓存识别修复。源码状态与公开发行包应分别核对，下载版本以发行页为准。

`0.2.76` 新增 NeoForge 1.21.1 的 **Vettura 赛道斜坡与标线远景** 支持并按新开发标准完成安全与一致性加固，地形协议（`20`）、对象频道（`8`）、配置版本（`7`）与既有 RocksDB / `.voxy` 缓存格式均零破坏（`displayTest="IGNORE_ALL_VERSION"`，与 `0.2.71`～`0.2.75` 服务端/客户端及未装 Vettura 的环境**完全双向兼容**，老缓存无需清理）：
- **Vettura 赛道斜坡与标线远景（仅 NeoForge 1.21.1 且检测到 `vettura` 时启用）**：新增独立可选网络频道 `voxy_distant:vettura`（`1`）与独立磁盘索引 `data/voxy-distant-vettura/road-index.bin`（与地形 RocksDB 隔离，支持异步读取 `vettura_road_pieces.dat` 种子），客户端在独立虚拟世界与 Noxy `GlStateGuard` 渲染隔离框架内分帧烘焙斜坡与标线远景网格，并随原版区块加载/编译状态自动近远交接、随资源包与光影热切换重建；未装 Vettura 时零依赖、零注册、零开销，Forge 1.20.1 变体完全裁除。
- **审查加固与一致性修复**：修复 `ObjectServer.resetObserver()` 误清仲裁器整个玩家节点导致同 tick 紧接发送赛道包抛 `NullPointerException` 的回归；对齐 `VetturaRoadData` 编解码 `NbtAccounter(1 MiB)` 预算并将单列解码异常隔离在单列上，防止坏列拉崩整维赛道订阅；活区块与保存/导入路径改为精确核查 `BlockEntity` 消除 `GlobalPalette.maybeHas()` 误把复杂 Mod 区块塞进赛道索引的问题；放置/修改道路块立即登记索引防 10 tick 内卸载/停服丢段；服务端高载 `PAUSED` 态同步暂停活体赛道采集；新增同维度 >32 区块长距 TP 复用现有 `Reset` 即时清场重订与客户端超距即时裁除。双版本全量离线单测通过（Forge 1.20.1 **374/374** + Smoke 编译通过，NeoForge 1.21.1 **391/391**）。

`0.2.75` 聚焦实机 JFR 热点降 GC/去卡顿、区域发现与队列算法提速、深水区稳定性不变量修复及大范围代码去重，协议、配置版本与 RocksDB 存储格式均零改动（`displayTest="IGNORE_ALL_VERSION"`，与 `0.2.71`～`0.2.74` 服务端/客户端**双向兼容**，老缓存无需清理；客户端需与 **`Noxy 0.1.39`** 同步升级）：
- **实机 JFR 热点减配与接收/渲染减负**：`ColumnCodec` 新增可复用线程局部 `Scratch` 与 `decodeRawInto` 复用解码缓冲（消除绝大部分解码临时数组），`CoarseLodReceiver.applyPrepared` 增加同段行程缓存；`RetryQueue` 切至 fastutil `Long2ObjectOpenHashMap` 并跳过未变化重试项，彻底消除 `HashMap$TreeNode` 退化与反射开销；`RemoteClient` 将状态表迁至原始集合并限制追赶期单 tick 原生快照采集上限，`ChunkSnapshot.captureForClient` 复用共享空段/满天光数组并对全空气段返回 `biomes = null`（配合 `Noxy 0.1.39` 快路径）；`SubLevelLighting` / `SubLevelMeshes` / `SubLevelClient` 消除每帧光照集合分配并池化临时构建缓冲。
- **区域发现、队列调度提速与结构性去重**：`LocalDiscovery` 与 `RegionDiscovery` 优化候选位图提取与区域遍历；`LodColumn` 与 `LodDatabase` 优化热路径位运算与解析；抽出 `ObjectWireCodec`、`ObjectMeshUpload`、`ShapeClientSupport` 等公共层统一远景对象编解码、上传与统计格式化，精简重复模板代码。
- **17 项深水区边界与并发反例修复 + 全面属性测试**：修复 `ByteBudget` 零时间戳与非法速率钳制、`MovementPrediction` 倒置阈值/NaN 污染、`DistanceBands` 极远坐标 `long` 减法、`ObjectFrustum` 异常曲率回退、`QuaternionPoseTimeline` 非法四元数防护、`PendingRequests` 堆同步与惰性删除、`LodColumn` 位域串扰、`LodDatabase` 截断旧记录恢复、`SubLevelLighting` 异常 Mod 光照/阻光钳制、`RegionDiscovery` 退化视域恢复、`RemoteServer` 脱离列重试与跨世代额度守卫、`SableSources` 卸载休眠等待扫描防版本回退、`ObjectServer` 过早额度归零与旧发送清理等隐患，并补齐历史缺陷属性测试。双版本离线单元测试各 **372/372 通过**（56 套测试）、Forge Smoke 通过；在 NeoForge 1.21.1 真实 289 Mod 256 区块双机四轮验收（含新客连旧服 `0.2.74`、旧客连新服、旧 `.voxy` 缓存直接升级及 Iris `Photon-Noxy` 光影、主世界↔下界往返切维）中全程 0 报错/0 断连/零残留粗节点，同剧本冷流对比旧客户端 1% Low 提升 **`+13.2%`**（长距 TP `+23.7%`、切维返回 `+23.3%`）、`>33.3ms` 卡顿帧减少 **`26.6%`**、G1GC 堆回收总量减少 **`31.1%`**（`-14.8 GB`）、`CLIENT_APPLY` 耗时 `-22.1%`、覆盖锁尖刺 `-71.0%`。

`0.2.74` 面向客户端远程远景 LOD 接收链路全面优化解码吞吐、锁粒度、跨微批保存合并与原生区块交接，协议、配置版本与 RocksDB 存储格式均零改动（`displayTest="IGNORE_ALL_VERSION"`，与 `0.2.71`～`0.2.73` 服务端/客户端及 `Noxy 0.1.37`/`0.1.38` 双向兼容，客户端可单独直接升级）：
- **锁外微批解码映射与热路径去分配**：`ColumnCodec` 新增有界切片 `decodeRaw(byte[], int, int, int)`、零拷贝 `decompressUnowned`、1~2 字节 VarInt 快路径与有界线程局部 NBT 原字节到 `BlockState` 缓存（最多 4096 项 / 单键 ≤ 1024 B）；`LodColumn` 与 `CoarseLodReceiver` 复用线程局部降采缓冲与群系 ID 缓存；`RemoteClient.batchFragment` 将解压、帧校验、无效列预过滤、解码与方块/群系映射全部移出 `synchronized(coverage)`，按有界微批（≤16 列 / ≤4 MiB）仅获取一次外层覆盖锁完成写入与收口，同时将 `checked`/`invalid` 迁至 fastutil 原始类型集合、为超时 `RegionQuery` 补发 `RegionCancel` 并精简单分片与多列批次分配。
- **跨微批保存合并与故障即时止损**：批量接收路径复用 Noxy 既有 `RemoteLodWorld.Batch.flushIfFull()` 合并相邻微批的共享 L1~L4 父节落盘（公开单列 `CoarseLodReceiver.receive(...)` 保持立即保存语义），并在每 20 tick checkpoint 前、传送、维护与会话关闭时可靠排空；`ownsCoverage` 新增 `!s.failed.get()` 围栏，确保异常失败后已排队任务立即停写。
- **原生区块交接与光照等待去头阻塞**：`ClientLightMixin` 在 `updateLevelChunk` HEAD 仅清理 `lightReady`、TAIL 经实际缓存确认再登记 `loadedFull`，`RemoteClient` 统一收敛原生缺失区块剔除路径（含视距收缩或移动 >4 区块的窄范围核查），并通过 `waitingLightSections` 与非阻塞 `latestSnapshots` 跳过消除光照未就绪导致的队列头阻塞。双版本离线单元测试各 **295/295 通过**（含 `Noxy 0.1.37` 定向兼容回归 7/7）、Forge Smoke 通过；在 NeoForge 1.21.1 真实 292 Mod 256 区块双机冷/热压测（对接旧版 `0.2.73` 服务端，配套 `Noxy 0.1.38`）中，冷缓存首轮完成由 `70.0s` 缩至 `62.2s`（`-11.1%`）、解码累计耗时 `-63.6%`、单批最坏尖刺 `-71.4%`、冷下载期落盘 `-27.0%`、同期出图网格 `+38.6%`、`mesh_wait` 尾部等待 `-95.4%`，热缓存首次校验由 `24.4s` 缩至 `20.2s`（`-17.2%`）、光照等待 `-97.5%`、诊断告警归零且全程零卡死粗糙节点。

`0.2.73` 面向高负载联机服务端集中优化缓存命中、主线程调度、光照过滤与远景对象采样性能，协议、配置版本与 RocksDB 存储格式均零改动，与 `0.2.71`/`0.2.72` 客户端双向兼容（服务端可单独直接升级生效）：
- **缓存命中与主线程零冗余路径**：`ColumnCodec` 新增 Schema v3 零 NBT 反序列化按级切片提取（`ExtractResult` 固定五槽数组 + `ThreadLocal` 缓冲复用），`RemoteServer` 缓存命中路径融合单任务读盘并直接按槽单趟入队（保留失效守卫与发送内存预算），新增 1 GiB 惰性 LRU `RegionMetaCache` 与进服/跨区只读异步预热；`accept()` 对 `RequestShape` 增加迟滞防抖以消除飞行期频繁重建优先级堆，共享单 tick `pump` 时间预算，同时修复 `finish()` 提前清理 `latestRequestIds` 吞掉重试回复与 `DistantConfig.serverLimits()` 重复查询核心数的问题。
- **NeoForge `BundlePacket` 漏拦与区块加载假脏修复**：`VanillaSendMixin` 改为钩住 `send(Packet, PacketSendListener)` 并递归解包 `BundlePacket`，彻底修复 NeoForge 1.21.1 原版区块与附属光照打包下发被漏拦导致的双倍序列化与 `RevisionRequest` 风暴；新增 `ServerLightStorageMixin` / `SkyLightFillMixin` 精准过滤区块加载期光照通知，避免误标脏列，并给 `PAUSED` 态 `PriorityState.tick()` 加上门控且循环外缓存 `SableBridge.plotFilter`。
- **远景对象与 Sable / Create 采样减负**：`ObjectServer` 复用每 tick 集合、按观察者缓存维度名、空集合早退并延迟分配 `PoseBatches` 批次列表；`SableSources` 先计入边界变化再按 4 tick 节流 Create 装置扫描（新实例、边界变更与卸载强制抓取均即时全量采样），`CreateSubLevelContraptions` 无装置时零分配返回。双版本离线单元测试各 **281/281 通过**、Forge Smoke 三项通过，并在 NeoForge 1.21.1 真实 292 Mod 高载服完成旧版 `0.2.71` 客户端四轮 105s 对照实测（LOD 发送量由 `10.97 MiB` 升至 `82.14–91.56 MiB`，缓存命中率由 `71.47%` 升至 `99.62%`，跑图净增 MSPT 降幅 `62.8%`，主线程 Voxy 总占比降至 `0.74%` 且零报错/零断连），配套 `Noxy 0.1.37+`。

`0.2.72` 面向 Sable 2.0 远景载具修复两类客户端渲染缺失与接缝问题，协议与服务端均零改动、与 `0.2.71` 服务端/客户端双向兼容：
- **物品默认方块图集层 BER 捕获**：`SubLevelBerCapture` 定向放行原版/NeoForge/Forge 物品默认回退层（`entityTranslucentCull(BLOCK_ATLAS)` 与 `itemEntityTranslucentCull(BLOCK_ATLAS)`），保留对通用半透明层、附魔光效（glint）及非方块图集纹理的过滤与 4096 顶点上限，修复航空学 Offroad 标准轮胎及置物台/传送带等方块内普通物品在远景 LOD 中消失的问题。
- **离线主结构绝对坐标还原**：客户端直接复用既有 `SubLevelData.Shape` 中的 `originX/Y/Z`，将主结构离线 `BlockEntity`、模型数据、邻居查询与遮光采样还原至真实 Plot 坐标，同时将内部映射键、网格顶点与光照索引严格保持在相对局部坐标内（防止百万级坐标浮点抖动或打包越界，且不影响 Create 子动态结构局部坐标系），修复 Create 流体储罐/保险库 CTM 接缝与同船绝对坐标配对异常。双版本离线单元测试全部通过（各 260/260），并已完成 NeoForge 1.21.1 新客户端连接旧版 `0.2.71` 服务端双机 A/B 实机验证，配套 `Noxy 0.1.37+`。

`0.2.71` 新增通用 Mod 盔甲远景显示、查漏补缺导入命令并集中修复全链路高/中危稳定性与渲染缺陷：
- **通用 Mod 盔甲与远景对象协议 `8`**：支持 4 槽 Mod 盔甲标准贴图染色与受限静态 `ModelPart` 3D 几何提取（移除 `renderType` 误拒、补齐 `protected` `headParts`/`bodyParts` 继承链校验与同帧两遍纹理收集，确保动态贴图替换不失效）；因对象协议由 `7` 升至 `8`，多人服建议双端同步升级。
- **服务端与导入/统计能力**：新增 `/voxydistant import missing` 查漏补缺导入命令、导入预清点/剩余时间估算与 Spark 风格 `/voxydistant stats` 输出；在线导入改走原版 `IOWorker` 消除 `.mca` 并发竞态；补齐 `ServerStoppedEvent` 崩服 RocksDB 锁兜底、`RemoteServer` 全量 `LinkageError`/队列拒收回滚与 `flushDirty`/plot 限流、`ServerChunkMapMixin` 保存返回值校验、`LodDatabase` 持久版本高水位防时钟回拨、直轨卸载交接校验与瞬态重试、高维度快照内存校验及单槽公平轮转。
- **客户端与 Sable / Create 稳定性**：修复 `RemoteClient.close()` 并发日志死锁与 `Batch.abort()`、停收远景通过 `CoverageStore.local()` 恢复本地 Voxy 采集、`GenerationController` 发现任务失败与退服释放、`TrackClient` 压力换出与模板淘汰、`TrainShapes` 异常隔离、`ObjectServer` 玩家/载具/火车/子世界三类姿态跨类与类内公平轮转；修复 Sable 飞船卸载休眠持久化预算与状态清理、五处曲率感知视锥预剔除、轨道零法线兜底与转向架层过滤、Create 装置旋转防采集饥饿、Sable 部分代理交接、火车/Sable 升版旧网格防闪隐、天光预算边界、世界边界预测钳制及弯轨覆盖清理。双版本离线单元测试全部通过（各 257/257），最低配套 `Noxy 0.1.37+`，建议同步升级 `Photon-Noxy 0.4.48`。

`0.2.70` 修复远景对象网格捕获法线退化问题并加固多 Mod 兼容容错：在 `SubLevelBerCapture`、`VehicleMeshes` 与 `MeshNormals` 统一归一化有效法线并将零/过短/非有限法线回退为 `(0, 1, 0)`，阻断退化法线传播至光影与阴影着色；全面加固 Sable / Create / Steam 'n' Rails 反射桥接的空值安全、定长调用签名、异常隔离与字节码门禁，双版本 157 项离线单元测试全部通过。协议不变，与 `0.2.66`～`0.2.69` 双向兼容，推荐同步升级 Noxy `0.1.36` 与 Photon-Noxy `0.4.47`。

`0.2.69` 修复启用远景对象渲染且加载 Sable 2.0 时，客户端渲染线程检查原版载具抑制状态触发 `ClassCastException` 闪退的问题：`SableBridge` 移除泛型返回与 `Object...` 可变参数组合的 `call` 签名、改为定长参数重载以从编译期消除 `Object[]` 误推断，同时将 `renderDataId` 拆步并补齐空值安全返回。协议不变，与 `0.2.66`～`0.2.68` 双向兼容，推荐继续搭配 Noxy `0.1.35`。

`0.2.68` 重点加固高负载高速收流与切维/断连稳定性：原版区块快照捕获接入 `VoxyBridge.backedUp` 反压；远景对象客户端（列车/轨道/Sable 载具）实现协议失步、收件箱溢出、跨维错包与单对象网格/上传故障隔离；`RemoteClient` 增加工作队列半满提前节流、非原版 `Dirty` 按列合并、`discardedBatches` 有界 LRU 淘汰、传送/移动状态清理与后台断线发包防护；`close()`/`shutdown()` 支持 `LockSupport.unpark` 立即唤醒限速工作线程并加限时兜底停机。协议不变，与 `0.2.66`/`0.2.67` 双向兼容，推荐与 Noxy `0.1.35` 配套升级。

`0.2.67` 修复客户端原版渲染距离高于 `64`（如使用视距解锁模组或手动改高视距）时，服务端处理 `voxy_distant:lod/1` 触发 `LOD value outside bounds` 异常并持续刷屏的问题：服务端改为校验非负后直接按服务端 `view-distance` 裁剪，客户端改用有效视距并裁剪至 `[0, 64]`，协议保持不变且与 `0.2.66` 双向兼容。

`0.2.66` 新增 Sable 2.0 远景载具完整支持（全链路 Plot 隔离、姿态插值同步、休眠磁盘持久化、近远平滑交接），并实现远景载具视觉保真阶段 1–3：逐顶点染色与稀疏局部光照（兼容伪装方块动态发光）、离线块实体 `ModelData` 恢复（伪装栅栏/船帆与连接纹理）、通用离屏 `BlockEntityRenderer` 捕获（陀螺仪/齿轮/轴承等）及附着在子世界上的 Create 子动态结构（螺旋桨/船帆等）统一烘焙；对象协议升至 `7`，双端配套 Noxy `0.1.34`。

`0.2.65` 正式支持 Forge 1.20.1 与 NeoForge 1.21.1 双版本，配套 Noxy `0.1.33` 与 Noxy Railways Compat `1.0.2`；修复切维度替换玩家会话时旧维度在途请求串包、联机状态机边界与一致性问题，并优化服务端与远景对象热点。

`0.2.64` 修复后台地形刷新绕过原版待保存队列、可能读到旧区块数据的问题；通过异步读取等待 I/O，完成后再使用现有转换线程。客户端最低依赖沿用 `0.2.63` 的 Noxy `0.1.31`；本版为本地交付，完整验证范围见 [可靠性与性能修复记录](../docs/noxy/reliability-performance-repair-plan-20261023.md)。

`0.2.62` 将 S&R 专属转向架兼容抽为独立 Noxy Railways Compat；VD 提供共享注册、模型预算与分帧构建，Noxy 本体无需修改。该补丁接入 S&R 1.6.14-beta 的 35 款式、37 个款式与尺寸组合，保留最低版本范围。新增游戏内对象与轨道设置，并补齐服务端配置保存时对这些参数的保留。[实现与验证范围](../docs/voxy-distant/reports/sr-bogey-compat-20261018.md)。Photon 在独立 `mc-shaders/photon` 项目维护并以 **Photon-Noxy-SR** 名称交付，VD 不包含光影包。

`0.2.61` 修复已加载区块边缘提前撤掉直轨LOD造成的交接缺口，当时内置了S&R默认宽轨大小两款适配；从0.2.62起这些专属实现由上述独立补丁提供。[当时的宽轨交接与转向架验收](../docs/voxy-distant/reports/lod-wide-track-handoff-20261017.md)。

`0.2.60` 修复车厢形状版本切换时旧发送槽未释放、导致新请求丢失后持续等待的问题；开启诊断日志后会记录对象订阅、火车形状进度和轨道状态，便于定位远景缺失。当时S&R宽轨转向架尚未适配，后续由0.2.61补齐上述默认样式；Copycat车体仍未适配。[现场问题复查](../docs/voxy-distant/reports/lod-train-wide-track-investigation-20261017.md)。

`0.2.59` 为对象姿态、轨道和列车形状加入共享发送额度仲裁，避免持续地形积压耗尽全服/个人信用。及时消息与大包按需保留发送机会，轨道和列车形状按字节轮转；总限速、每tick工作上限、协议和 Noxy `0.1.30` 配套不变。[发送公平性修复](../docs/voxy-distant/reports/lod-sender-fairness-20261017.md)。

`0.2.58` 修复低内存下磁盘轨道读取阻塞后续可执行请求，以及低带宽下完整轨道包永远无法发送。读取按有界轮转推进，预算桶可容纳最大合法轨道包；内存额度、长期带宽速率和配套 Noxy `0.1.30` 不变。[修复与验收](../docs/voxy-distant/reports/lod-admission-budget-fix-20261017.md)。

`0.2.57` 修复直轨更新积压阻塞玩家/火车姿态、多人轨道配额抖动和临时容量不足后不恢复，并通过世界存储队列读取保存中的最新轨块。配套 Noxy `0.1.30` 修复望远镜等放大视角下轨道误剔除；已有对象协议保持5。[提交复审与扩展验收](../docs/voxy-distant/reports/lod-tracks-review-20261017.md)。

`0.2.56` 接入 Create 远景直轨、曲轨、坡曲轨及标准支架，使用真实铁路图和方块状态，不为显示加载区块。与火车共用后台线程、分帧上传和对象渲染；远处曲轨按屏幕大小简化。开关在 `[client.tracks]` / `[server.tracks]`，独立于动态对象和地形下载；孤立未入图轨、tilt/casing 等特殊外观不在本轮范围。客户端与服务端需配套对象频道 5，详见[轨道实现与验收](../docs/voxy-distant/reports/lod-tracks-stage-e-implementation-20261017.md)。本地开发版尚未公开发布。

`0.2.55` 新增远景玩家、有限原版船/矿车与 Create 火车，复用对象会话、形状预算、乘坐关系和 Noxy 深度/motion。已验标准small/large转向架、真实弯坡、实体卸载、多车厢拆装、单人和指定NCraft组合；透明/数据相关车体模型及自定义转向架尚不完整支持。对象开关位于配置的 `[client.objects]` / `[server.objects]`，Photon需配套对象补丁；[使用范围与验收](../docs/voxy-distant/lod-objects-usage-20261017.md)。这批源码尚未公开发布。

`0.2.54` 将 Noxy 依赖改为最低版本范围 `0.1.26+`，允许后续兼容版本；当前使用 `0.1.27` 构建并验证其 Serene Seasons Forge `9.1.0.2` 客户端覆雪。协议仍为19，服务端无需因季节显示升级。`0.2.53` 修复跨维度返回时版本通知先于握手造成的粗节点滞留，并为已加载但缺版本的区块增加主动确认与原地恢复；这项修复需要客户端和服务端 VD 同步升级。

Voxy 的 **Chunk Ingest（区块摄入）** 与 VD 的“接收服务端远景”独立。远程接收需要开启 Voxy 渲染；单人本地生成仍需开启区块摄入。

`0.2.32` 直接复制原版群系调色板，减少主线程快照工作；单人生成复用检查点间隔。配套 Noxy `.9` 合并网格交接期间的重复构建、直接解码快照光照，并限制群系重排后的模型上传尾部。验证和性能适用范围见 [CPU 突发优化记录](../docs/noxy/cpu-surge-optimization-20261012.md)。

`0.2.33` 修复快速往返时粗层响应可能丢失后续细化需求。客户端兼容 Noxy `.9`～`.10`，推荐 `.10`；Photon 为可选光影，服务端仍独立运行。组合采样与阴影优化见 [Photon 组合优化](../docs/noxy/photon-combination-optimization-20261012.md)。

## 日志诊断

在客户端和服务端 `config/voxy_distant.toml` 中设置：

```toml
[debug]
enabled = true
verbose = false
meshDetails = false
intervalSeconds = 5
```

输出位于各自 `logs/voxy-diagnostics/`。`summary.json` 汇总异常次数、首末样本、请求受阻/重试原因、阶段耗时与传输区间，适合先交给 AI 阅读；`latest.jsonl` 保留时间线，完整异常栈和详细字段，历史按 8 MiB gzip 轮转且最多 4 个。正常游戏日志继续保留 WARN/ERROR；其他模组的信息仍需结合 `logs/latest.log`。逐列 `verbose=true` 只建议短时定位。性能对照与字段说明见 [日志系统验证](../docs/noxy/logging-system-20261012.md)。

## 文档与开发

- [文档索引与当前验证状态](../docs/voxy-distant/README.md)
- [使用、配置与管理命令](../docs/voxy-distant/usage.md)
- [构建、测试与目录约定](../docs/voxy-distant/development.md)
- [代码结构与数据流程](../docs/voxy-distant/architecture.md)

源码构建使用 Java 21 和配套 Noxy 的开发版 JAR。需在同级 `noxy/` 检出配套源码，日志实现由两项目共用源码编译：

```sh
./gradlew :1.20.1-forge:build :1.21.1-neoforge:build
./gradlew :railways-compat:1.20.1-forge:build :railways-compat:1.21.1-neoforge:build
# 单独构建其他平台
./gradlew :1.21.1-neoforge:build -PnativePlatform=linux
./gradlew :1.21.1-neoforge:build -PnativePlatform=macos-arm64
```

本地 `build` 默认只生成 Windows x64 包，可安装 JAR 输出到对应 `versions/<变体>/build/libs/`。可用 `-PvoxyJar=/绝对路径/包.jar` 覆盖单个变体的 Noxy 依赖。NeoForge 默认从 Maven 解析 Create；离线有 Create 6.0.10 完整发行包时，可用 `-PcreateJar=/绝对路径/create-1.21.1-6.0.10.jar` 作为编译依赖。Windows 使用 `./gradlew.bat`；依赖的固定提交及完整步骤见开发指南。

## 致谢与许可

本项目为纯 **VibeCoding** 项目，遵循 [MIT 协议](LICENSE)。

感谢 [Codex](https://chatgpt.com/codex)、[Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 和 [Voxy](https://github.com/MCRcortex/voxy)。
