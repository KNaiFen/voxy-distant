# Neo Voxy 与 VSS 源码对照：当前值得学习的差异

审查日期：2026-10-10。目标是找出两份参考项目中，当前 **voxy-distant（Noxy）+ 配套 Voxy** 尚未具备、或只覆盖部分路径的机制，并判断学习价值。本文是静态源码对照，不是性能实测、移植计划或兼容性认证。

## 1. 结论与优先级

最值得先研究的是 **Forge 模型烘焙兼容、普通请求的已有区块 NBT 读取、客户端模型上传预算**。它们能改善当前产品的画面正确性和工作负载，且不需要先引入新的远景系统。群系混色、树叶模式也是适合配套 Voxy 的增量改进。

VSS 的世界生成预测，以及 Neo Voxy 的动态结构与特殊模型远景，是更大的产品方向；有独特价值，但需要新的数据、生命周期或渲染通道，不宜作为零碎优化混入现有传输链路。

优先级表示对当前项目的适用性，不表示参考项目已经比我们更快或更稳定。

| 编号 | 值得学习的点 | 当前差距 | 主要落点 | 建议 |
| --- | --- | --- | --- | --- |
| N1 | Forge 模型层、透明纹理与颜色处理 | 配套 Voxy 仍走较简单的模型烘焙路径 | Voxy | 优先研究，先复现具体模型问题 |
| V1 | 普通请求直接异步读取已有区块 NBT | 已有导入/后台刷新，普通缓存未命中请求仍走活区块路径 | Noxy | 优先研究，复用现有转换器 |
| N2 | 按帧率和积压调整模型上传预算 | Voxy 的预算参数未传到上传循环，循环排空队列 | Voxy | 优先研究；参考循环存在取出后丢失结果的风险 |
| N3 | 树叶三档与交叉植物模型识别 | Voxy 强制树叶为实心，未见对应植物识别 | Voxy | 画质增量，需资源包回归 |
| N4 | 网格阶段的群系混色调色板 | 已有单群系 tint，未有邻域混色 | Voxy | 画质增量，先限水体 |
| N5 | 静止帧复用命令列表和近景遮罩 | Voxy 每次执行主工作时构建 Hi-Z 并遍历 | Voxy | 有条件研究，涉及 GPU 资源失效 |
| N6 | uniform 区段的延迟数组分配 | Voxy 每个区段构造即获得完整数组 | Voxy + Noxy 兼容层 | 内存方向，影响面较大 |
| V2 | 列消费者接口与 Xaero 地图桥接 | 接收路径直接写 Voxy，未有独立地图消费者 | Noxy | 有明确地图需求时做 |
| N7 | 特殊模型/动态结构独立远景与统一 LOD 判据 | 当前列数据不携带模型数据、结构形状或姿态 | 两者 | 按实际整合包需求选择一项 |
| N8 | 季节外观与持久地形数据分离 | 未有季节网格视图 | Voxy | 有节气适配需求时研究 |
| V3 | 世界生成快照驱动的客户端预测地形 | 当前只有移动预测，没有世界生成预测 | 两者或独立模块 | 独立评估的大功能 |
| V4 | 预测工作的屏幕误差与望远镜焦点调度 | Voxy 绘制已有屏幕面积判据；Noxy 请求只按距离/移动选择 | Noxy 请求策略 | 借鉴调度原则，不照搬预测四叉树 |
| V5 | 远处玩家和载具独立同步 | 当前同步对象是地形列 | Noxy 或独立扩展 | 可选产品功能 |
| N9 | 接通改进后的 compute Hi-Z | Voxy 已有未启用的旧 compute 原型 | Voxy | 第二阶段 GPU 对照实验 |

## 2. 审查基线与证据边界

| 对象 | 实际目录 | 基线 |
| --- | --- | --- |
| 当前 Noxy | 仓库根目录 | `cbba0d4f76b5342584cee69c59416facb6dbc97c`；版本 0.2.27，协议 17 |
| 当前配套 Voxy | `.materials/voxy/` | `d3c0db2de8cf7f4a026fbab54abd9b0479a070cb` |
| Neo Voxy | `.codex-research/neo-voxy-multiversion-20261001/` | `59b103b4949434a8885cb1006687dfb56ab51648` |
| VSS Forge | `.codex-research/vss-forge-20261001/` | `da9725aecdc1ff99e347116afa0074b56392bccf`；配置/构建目标 1.20.1 Forge |

Noxy 开发指南固定依赖 Voxy `2294097bca526f6a629f7955afdd6d4c45b3cef0`。本地当前 Voxy 在此后有两个构建/发布提交；`git diff 2294097… HEAD -- src/main versions/1.20.1-forge` 无差异，因此本文的生产源码结论也适用于该固定依赖。[编译基线](../development.md#编译依赖)与[当前架构](../architecture.md)可交叉参考。

`.materials/voxy-compat-build/` 的引用同样指向 `2294097…`，但它的 Git alternates 仍引用已不存在的 `E:/Downloads/Code/voxy/.git/objects`，不能正常读取历史。因此最终基线身份和版本差异核对使用完整的 `.materials/voxy/` 仓库，没有修复或改动本地依赖。

Neo Voxy 必须分开看：根 `src/main/` 是 **1.21.1 NeoForge 主线**，`editions/forge-1.20.1-client/` 是单独的 **1.20.1 Forge 客户端实现**，另有 26.1.2 版本。下文标注了能力来源，主线功能不能自动视为 Forge 版已有。VSS README 含 1.21.1/NeoForge 的地形适配说明，本文只据此定位方向，再检查 Forge 快照中的实现；不把 README 的跨版本宣称当作验证结果。

“未有”指在上述两套当前生产源码、配置、协议及兼容入口中未发现对应实现；“部分已有”会明确指出路径差别。本文未证明任意资源包或模组一定出现故障，也未编译/运行参考项目，不能据源码和测试文件的存在宣布其实机功能通过。

## 3. Neo Voxy：渲染器侧的学习点

### N1. Forge 模型烘焙应遵循模型自己的渲染层和颜色语义

**来源：1.20.1 Forge。** [SoftwareModelTextureBakery.bakeBlockModel][n-forge-bakery] 调用模型的 `getRenderTypes(state, random, ModelData.EMPTY)`，再按每个 layer 调用 Forge 的 `getQuads(..., ModelData.EMPTY, modelLayer)`。当前 [SoftwareModelTextureBakery][o-bakery] 使用三参数 `getQuads`，并按传入的单个 layer 分类。对于自行声明渲染层的 Forge 模型，两者会产生实际行为差别；参考代码明确以 TFC 草模型为例。

[ReuseVertexConsumer][n-forge-vertex] 还处理两类输入：SOLID 模型的 sprite 实际有透明像素时启用 alpha discard；读取顶点 packed color，并在 alpha 字节为零时补为不透明。当前 [顶点捕获][o-vertex] 没有读取 quad 的 packed color，也没有 sprite 透明度探测，因此这里的差异还包含顶点颜色支持；不能直接声称当前实现一定触发“零 alpha 乘法抹掉纹理”的问题。参考 [ModelFactory][n-forge-colour] 通过 `BlockColors.getColor` 入口获取颜色，针对 TFC 草采用其空位置采样语义；当前 [ModelFactory][o-colour] 直接查颜色 provider 表。

**值得学什么：** 对 Forge 的模型 API、纹理 alpha 和颜色 provider 分别处理，不用一条“模型都相同”的规则烘焙全部模组方块。先用 TFC 草、带透明纹理的 SOLID 植物、零 alpha 顶点模型和普通方块建立视觉对照，再决定采用哪些规则。

**边界：** 参考代码仍使用 `ModelData.EMPTY`，不能据此声称支持依赖 BlockEntity/ModelData 的所有伪装方块。其 `catch (Throwable ignored)` 等兜底也不应照搬；某个模组需要真实世界上下文时，应有具体适配或明确诊断。该点主要属于 Voxy 模型烘焙，Noxy 的网络协议无需因此改变。

### N2. 模型上传预算需要真正到达上传循环

**来源：1.20.1 Forge。** [VoxyRenderSystem][n-forge-budget] 根据 FPS 和 `renderGen.getTaskCount()` 选择预算，五档压力对应低 FPS、繁忙、空闲三组纳秒值，并联动顶层节点处理速率。[ModelBakerySubsystem.tick][n-forge-subsystem] 将预算传给 `ModelFactory.processUploads(totalBudget)`。当前 [ModelBakerySubsystem.tick][o-subsystem] 虽然接收 `totalBudget`，却调用无参数的 `processUploads()`；当前 [上传循环][o-uploads] 持续取出结果直到队列为空。

**价值：** 冷缓存、刚进入大量新方块种类的整合包、快速移动等场景下，限制主渲染线程每帧处理量，让模型追赶速度和帧时间有可调取舍。Noxy 已有后台接收节奏和服务器负载控制，但它们不等于 Voxy 的渲染线程上传预算。

**不能原样复制的细节：** 参考 [processUploads][n-forge-uploads] 在上传/释放当前结果后，先 `poll()` 下一项，再在循环条件中检查 deadline。如果此时预算到期，下一项已经离开队列，却没有被上传、释放或重新入队。源码足以确认这条分支的所有权缺口；本文未运行参考项目测量其发生频率。借鉴预算机制时，应保证“只有确定本轮处理才取出结果”，或保留未处理结果，不能沿用该循环。

**验证标准：** 同一冷缓存路线比较帧时间 P95/P99、最长帧和模型追赶时间；同时证明全部入队结果最终处理、资源释放数量一致。每次至少处理一项意味着预算是软上限，不能把配置纳秒数写成严格的帧耗时保证。

### N3. 树叶质量模式与交叉植物识别

**来源：1.20.1 Forge。** [VoxyConfig][n-forge-config] 提供 FAST/BALANCED/QUALITY。参考 [烘焙入口][n-forge-bakery] 仅 FAST 强制树叶为实心；[ModelFactory][n-forge-leaf] 给 BALANCED 设置同类面剔除与专用模型标记。当前 [Voxy 的树叶处理][o-leaf] 直接将树叶 layer 改成 SOLID，当前烘焙还对树叶直接传 `forceSolid=true`。

参考烘焙通过无方向面、两组对角面和面中心位置识别居中的交叉植物，再由 [ModelFactory][n-forge-cross] 将侧面深度固定到中间位置。这是针对植物形状的模型表达改进，区别于增加采样距离或多传一层体素。

**价值与取舍：** 树冠在透明度、内部面数量和远处观感之间提供明确选择；植物避免被统一盒状深度表现破坏。提高质量可能增加 overdraw、面数和烘焙成本，不能默认质量档一定更快。

**最小落地：** 先改 FAST 与保留透明纹理两条路径，再评估是否需要 BALANCED；植物识别单独做视觉回归。无需新增 Noxy 传输层级。验证树叶资源包、稀疏树冠、交叉草花、藤蔓和含透明像素的非植物，防止误判。

### N4. 群系混色在网格阶段完成，持久体素保持原群系身份

**来源：1.20.1 Forge。** [RenderDataFactory.applyBiomeBlend][n-forge-blend] 对目标体素读取 X/Z 邻域群系，计算模型颜色平均值；默认只处理水，可选水与草。结果由 [BiomeBlendPalette][n-forge-palette] 量化、去重，上传到有限的 GPU 调色板，并用 quad 位字段标识混色索引。

当前 Voxy 已有群系颜色表，Noxy [LodColumn][d-column] 也传递群系编号，但“有群系颜色”不等于“有群系边界的邻域混色”。上述混色器和调色板在当前配套源码中未有。

**价值：** 水色交界可以更柔和，保持现有列和磁盘数据格式。代价在网格生成、调色板容量和着色器表达上，不在网络传输本身。

**边界：** 参考实现对区段外只读取已准备的侧面切片；缺失样本使用中心群系，不能称为任意半径的完整跨区段混色。半径按 LOD 体素计算，不应直接当作原版方块半径。建议先只做水体，验证区段边界、不同 LOD、调色板饱和与资源重载，再考虑草/树叶。

### N5. 静止画面可复用，但失效条件必须覆盖资源变化

**来源：1.21.1 主线；不是 Forge 版现成能力。** [AbstractRenderPipeline.innerPrimaryWork][n-hold] 将相机、MVP、viewport、分辨率、细分值与近景距离和“上次真正构建”比较，最多连续复用有限帧。仍然处理后台几何结果；只要 `nodeManager.tick()` 消费了结果就强制重建，因为移动/释放 geometry arena 会使旧命令中的 baseVertex 失效。

[ChunkBoundRenderer][n-mask] 对近景遮罩另设 content generation、相机、MVP、距离和 valid 标记；有光影管线时关闭该复用，避免 TAA jitter 与遮罩不一致。失败原因和复用次数可观测。当前 [Voxy 主工作][o-pipeline] 每次运行时构建 Hi-Z、tick 节点并遍历，未有这一组开关和失效记录。

**值得学什么：** 缓存键覆盖实际输入，且资源变动有硬失效路径；不能只看“玩家没有移动”。对 Noxy 尤其需要测试静止时仍持续收到列、精度补齐、节点合并和旧网格淘汰。

**取舍：** 遮挡变化可能延迟到强制重建帧；复用次数上限不是正确性的替代物。移植必须逐个核对我们已有的网格 generation 和父子替换补丁。[NodeCollapseMixin][d-node] 的正确性保证不能因跳过 traversal/cleaner 而失效。建议先测无光影静止帧，不同时引入两种复用。

### N6. uniform 区段避免立即分配 256 KiB 数组

**来源：1.21.1 主线。** [WorldSection][n-uniform] 用 `data == null` 表示全区段同一 mapping，保留 `uniformValue`，单体素读取不 materialize，需要密集数组访问时才创建并填充数组。[SaveLoadSystem3][n-uniform-io] 在调色板只有一项时保留 uniform，序列化保持原格式，避免仅为了保存就展开数组。数组池上限也能配置，缩小时主动 trim。

当前 [WorldSection][o-section] 构造时立即从池中取数组或分配 `32×32×32` 个 long，即每个约 256 KiB；池固定最多 400 个，已有池化，不是没有内存复用。新的差异是 **全同值区段不必拥有完整数组** 和 **可调整并实际收缩的池上限**。

**价值：** 空气/同光照区段和高层同值 LOD 可能显著减少常驻堆；收益取决于真实数据分布，本文没有量化比例。空气的光照 mapping 仍须保存，不能一律写零。

**影响面：** updater、网格读取、邻区读取、保存加载和释放语义都要接受 uniform。Noxy [CoarseLodReceiver][d-receiver] 调用 Voxy 的 insertLevel，兼容层也依赖原数组访问约定；这不是仅改一个字段即可完成的优化。建议独立进行读写/保存/重开/并发释放回归，再叠加传输场景。

### N7. 地形列之外的特殊模型和动态结构远景

**来源分两层：** Forge 版已有 [CreateSnapshotStore][n-create-store] 和 [DistantCreateRenderer][n-create-render]，缓存结构 mesh、局部矩阵、位置、signature 与光照；客户端采集已见结构，内置服务器路径每五 tick 采样旋转构件与车厢信息。轨道由 [TrackLodReplacement][n-track] 和专属模型联动替换。**这不能当作 Forge 专用多人服务器已提供同等实时姿态协议。**

1.21.1 主线进一步具有 Copycat、Domum、LittleTiles、PowerGrid 等专属模型渲染。可学习的关键是 [NativeLodSelection][n-native-lod]：在 CPU 使用地形区段的投影面积判据，跨区段模型采用覆盖范围中最细层级，避免每帧读回 GPU 列表。[DistantMeshLod][n-mesh-lod] 仅保留确实显著减少索引量的粗级别，并对细长物体按宽高共同判断 subpixel，避免轨道/电线因面积小而消失。[SectionHandoff][n-handoff] 依据本帧参与近景绘制的区段交接；动态结构的 [LiveHandoffState][n-live] 在重新接管前等待稳定。

当前 Noxy [LodColumn][d-column] 只包含 BlockState、群系、光照及各级体素，未携带 BlockEntity 模型数据、微型几何、结构形状或连续姿态。普通 terrain LOD 不能自然表达这些对象。

**值得学什么：** 将形状缓存和位置更新分开，保持专属网格与地形使用一致的细分/交接依据；先选一个确有需求的模组做闭环。它需要额外 CPU/GPU/磁盘预算和删除/卸载规则，不建议一开始引入全部联动框架。

### N8. 季节外观通过临时网格视图应用

**来源：1.21.1 主线。** [SeasonalLod][n-season] 把第三方模组类型放在可选实现后面；[SeasonalMeshView][n-season-view] 对缓存中的原 mapping 作判定，只有发生替换才复制本次输入数组，同时对邻面作同样替换，保持边界剔除一致。季节变更和资源重载清除判定缓存。

当前未有节气专用网格视图。独特价值是 **将可变的显示状态与地形存储分开**：季节改变不必把全库当作玩家修改来重新传输或污染真实列版本。可以借鉴到其他由客户端规则决定的外观变化。

**边界：** 这里肯定的是 `substituteSection` 的临时视图机制，不代表参考项目所有季节刷新代码都完全不改持久数据。适配仍需考虑季节数据来源、邻区未知、天空光、旧缓存和刷新量；没有节气需求时不必为其先创建抽象。

### N9. compute Hi-Z 的差异是完善与接通，不是从零发明

**来源：1.21.1 主线。** [HiZBuffer2][n-hiz] 使用 shared memory，一次 dispatch 最多输出六层，处理纹理尺寸、RenderProperties、barrier、失败诊断和 draw-chain 回退。[Viewport][n-viewport] 实际按实验开关选择后端。

当前配套 Voxy **已经有**旧 [HiZBuffer2][o-hiz] compute 原型，但 [Viewport][o-viewport] 的选择仍是 `HiZBuffer`，compute 声明被注释。不能把“有 Hi-Z / 有 compute 文件”算作 Neo 独有；值得学习的是接入完整管线、减少 dispatch 并明确兼容边界。

建议在已有帧时间测量确定 Hi-Z 占比后再做。GPU/驱动差异、正反深度、分辨率和光影都会改变结果；必须比较总 GPU 时间与画面正确性，不能以 dispatch 数下降直接推导 FPS 上升。

## 4. VSS Forge：数据与新用途的学习点

### V1. 普通缓存未命中也能读取已保存区块，而不先装入活世界

[ColumnStorageReadPipeline][v-nbt] 的存储读取顺序包含有效的内存/持久列缓存、已有区块 NBT、活区块及允许时的生成。具体是否尝试 NBT 受 `enableChunkNbtColumnSync`、生成许可和 cacheProbe 控制，不能概括为所有请求都必定先读 NBT。[startNbtRead][v-nbt-read] 通过 Minecraft `chunkMap.read(ChunkPos)` 异步读取，再到工作通道序列化；用生命周期、维度和列位置合并同列读取，并设置并发/等待入口。

我们不是没有 NBT 转换：[RegionNbtImporter][d-importer] 和 [submitSavedChunk][d-saved] 已用于导入和后台缺失/脏列处理。但 [RemoteServer.processWork][d-work] 的普通需求路径，在 LOD 缓存未命中且区块未载入时，会受 `SERVER_GENERATE` 限制，或申请 ticket 等待载入/生成；后台 saved-chunk 分支只在 `backgroundKind != 0` 且无 demands 时走。已保存但未载入的 region 不因此成为普通请求的独立数据来源。

**实际价值：** 服务器已有大面积存档、但 Noxy 库还未建立时，允许查询已有地形而不增加活区块/光照/ticking 负担；关闭生成时仍可读取已经保存的区块。也能减少必须先全量导入的使用门槛。

**最小落地：** 在普通缓存未命中与活区块路径之间复用现有 NBT→快照→列转换；沿用当前 Work 合并、字节预算和版本校验，无需仿制参考项目所有 coordinator/runtime 类。Minecraft 异步读取入口可避免另开 RegionFile 与游戏写入状态脱节，但其数据版本升级、线程和 light-correct 语义应单独核验。

**成功标准：** 已存盘且未载入的区块能在禁止新生成时返回；未存盘位置保持 unavailable；正在编辑的活区块最终以最新版本为准；多个玩家同列合并工作；取消/关服后不留下 ticket 或延迟写入。此处不能以旧磁盘快照覆盖我们已有的脏列与近景优先保证。

### V2. 一份列数据可同时服务地形渲染和世界地图

[VSSApi][v-api] 提供列消费者、带处理结果的消费者与会话查询；[VSSClientNetworking][v-dispatch] 在确认请求仍有效后分发，接收成功再记录真实覆盖。[XaeroMapCompat][v-xaero] 注册消费者，因此可以在没有 Voxy 的安装中使用地图用途。

桥接有具体值得学习的工作划分：[XaeroTileExtractor][v-tile] 在解码侧计算地表、群系、光照与透明覆盖层；主线程在 Xaero 的写入约束下提交。latest-wins 队列同时限制数量和估算字节，主线程有时间预算，高低水位控制接收，地图纹理更新按区域合并。全空气列也生成空地图块，用于擦除旧地形。

当前 [RemoteClient.fragment][d-apply] 直接解码 LodColumn 并调用 `CoarseLodReceiver.receive`；[会话建立][d-session] 需要 Voxy engine，未有外部列消费者或地图桥接。不能仅因有公共 `receive` 方法就称为稳定消费 API。

**取舍：** VSS 的 `VoxelColumnData` 是真实 `LevelChunkSection` 加光照；我们可只发送 L1～L4，粗体素不能还原 Xaero 的逐方块地表语义。若有地图需求，应先明确只消费 L0、独立表面摘要、还是接受近似地图，不能把粗列伪造为完整区块。

**最小落地：** 先做一个真实地图消费者，再抽取必要接口。明确回调线程、数组所有权、会话/版本以及失败是否影响地形；可选地图失败不应触发整圈重新下载。参考反射桥接覆盖面很大，需逐版本适配，不能照搬其所有 catch/静默 no-op 作为通用标准。

### V3. 种子加实际生成快照，在客户端先构建近似地平线

这是 VSS 最独特、也最昂贵的方向。它和我们的 MovementPrediction 不同：后者预测玩家将去哪里，仍请求服务端真实列；VSS 预测的是地形本身。

[WorldgenProfileBuilder][v-profile] 发送种子、维度高度、生成器编码及相关注册表快照，并建立 fingerprint；[ClientWorldgenProfileDecoder][v-decoder] 重建 Java 生成上下文，检查是否有可复现数据，再选择采样后端。[RustTerrainSampler][v-rust] 具备 JNI 原生核心、批量缓冲和明确算法身份，失败时保留 Java 路径；本快照内确实包含多个平台的原生资源，但本文没有验证其 ABI 或输出。

它不是“同步种子后调用原版生成器”这么简单。模组注册表、密度函数、群系路由、feature 与结构模板都会改变结果。缓存 [PredictionCacheStorage][v-predict-cache] 将世界身份、profile fingerprint、生成器数据、采样器/算法及选项纳入隔离范围，避免生成快照变了还复用旧预测。

真实列到来后，[分发入口][v-dispatch] 通知 `onExactColumn`；[PredictionExactCoverageMask][v-exact] 将真实覆盖快照与帧深度配对，抑制预测重叠。这种 **预测/真实数据来源隔离与交接** 比“多算几列”更值得学习。我们目前没有 worldgen profile 协议、采样后端、独立预测网格或预测缓存；现有 CoverageStore 证明的是真实接收精度，不能直接记录预测为已完成。

**适用场景：** 冷缓存或低带宽下尽早显示未知地平线；允许一定近似，且服务器愿意发送种子/生成信息。预测不包含玩家修改，也不能据 README 推导任意 Forge 整合包都准确。

**建议：** 作为独立功能评估。若需要试验，先只做一个受支持维度的粗地形，预测层与真实 Voxy 库完全分离，验证真实列替换、开关/断线/切维度、生成参数变化和失败停用，再讨论 Rust、植被与建筑。不能把大型预测系统作为当前传输优化的前置依赖。

### V4. 屏幕误差可以影响“要做什么工作”，而不仅是“画什么”

[PredictionLodPlanner][v-planner] 先保留有界径向骨架，再优先细分屏幕误差最大的 tile；替换父节点前保证可见子节点都能放进预算。还限制遍历展开数，而不仅限制返回列表长度。[VssLodFocus][v-focus] 为望远镜目标提供焦点放大并稳定小幅变化；[PredictionTransitionPlan][v-transition] 平衡相邻层级，且子网格未齐时继续保留父覆盖。

当前 Voxy 的 [screenspace.glsl][o-screenspace] 已有投影面积、Hi-Z 与 TAA 相关处理。因此“屏幕空间 LOD”本身不是当前缺失；差距在 Noxy 的 **网络/生成需求选择**：[DistanceBands][d-bands] 与 RequestShape 由水平距离、玩家位置和移动趋势决定，不携带 FOV、屏幕分辨率或望远镜目标。

**可借鉴的有限方向：** 放大观看远处时，对焦点范围提前请求更细真实列；传输预算紧张时优先改善画面中的显著区域，同时保留基础覆盖。服务器仍拥有允许的距离/层级边界。当前 [请求层级选择][d-request-level] 使用 `Math.max(want.desired(), bands.select(...))`，更小的层级值不能突破服务器距离档位；因此仅增加客户端焦点参数不会自动获得更细数据，需先明确服务端许可或只调整现有合法请求的顺序。

**成本：** 镜头转动可能造成请求抖动与重复工作；需要稳定焦点、老化公平性和近景优先。Voxy 是三维八叉树，VSS 预测是独立地表 tile 四叉树，不能直接复制其叶节点布局。我们已有 [NodeCollapseMixin][d-node] 保留替换网格的机制，“等网格真正就绪再交接”属于已有原则，应保留而不是重新发明。

### V5. 远处玩家与载具用单独低频状态通道

[FarPlayerBroadcaster][v-far] 按维度/空间桶筛选同世界内的玩家，以可配置 tick 间隔发送位置、姿态、装备、模型部件和载具；[FarVehicleSyncPolicy][v-vehicle] 将载具初始化信息与频繁姿态更新分开，并对完整数据刷新设置间隔。[FarPlayerClientRenderer][v-far-client] 处理客户端远处替身及已有原版玩家的交接。

当前 Noxy 协议和 Voxy terrain 路径没有远处玩家/载具状态同步。该功能能让多人远景具备活动对象，但不是地形传输算法的优化，也不等于完整远距离实体模拟。

**建议：** 有多人可见性需求时，先支持玩家的位置与基础外观；测原版实体进入/离开跟踪范围、重生、维度变化、载具链和断线清理。装备/Curios/复杂载具是后续独立成本。不要让实体同步挤占真实列接收信用，或让客户端替身参与玩法逻辑。

## 5. 值得记录，但不建议现在扩大范围的点

| 方向 | 已核对的参考机制 | 当前判断 |
| --- | --- | --- |
| 平滑近远交接 | 主线 [LodBoundaryFade][n-fade] 统一距离，着色器在过渡区分配覆盖；水下和脱离玩家的相机有独立处理 | 当前的圆形远景裁剪/粗节点恢复不等于平滑交接。可作为 Voxy 画质选项，需无光影与 Oculus/TAA 视觉对照 |
| 世界曲率 | Forge [MDICSectionRenderer][n-curve-uniform] 上传曲率参数，[quad_util.glsl][n-curve] 在 GPU 变换远景顶点 | 是视觉功能，收益不在传输性能；需深度/剔除/光影一致性，优先级低 |
| 可选功能按服务器能力启用 | 主线 [ServerCapabilities][n-capabilities] 分别探测远处实体和列车通道 | 我们已有 Noxy 通道存在性与协议检查。只有增加可选子功能时才需要更细能力位，当前不必另建能力框架 |
| FTB Chunks 强制加载分摊 | [FTBChunksForceLoadCompat][v-ftb] 对特定模组的加 ticket 操作排队，按 tick 预算执行 | 有特定启动卡顿问题时再复现；修改其他模组 ticket 行为超出普通 LOD 管线，不建议作为通用优化默认引入 |

## 6. 已有能力与不应重复学习的部分

以下不是当前缺失的独特点。参考项目可以用于细节对照，但没有证据支持整体替换我们的实现。

| 参考项目常见卖点 | 当前已有证据 | 结论 |
| --- | --- | --- |
| 移动预测、前方优先 | [MovementPrediction][d-motion]、RequestShape、PendingRequests | 已有；与 VSS 世界生成预测严格区分 |
| 多玩家共享带宽与公平轮询 | [RemoteServer.flushSends][d-send]、ByteBudget、玩家并发/内存预算 | 已有；不能把 round-robin 单列为 VSS 独有 |
| 分片、压缩、线程外解码 | Protocol、ColumnCodec、BatchCodec、[RemoteClient.fragment][d-apply] | 已有；我们还有按接收信用计算内存预留 |
| 脏列和版本刷新 | RemoteServer 的 block/light dirty、客户端版本和 request ID、[CoarseLodReceiver][d-receiver] | 已有；新功能须服从这些版本边界 |
| 磁盘存在性、持久索引、避免全库启动扫描 | CoverageStore、RegionDiscovery、LodDatabase；[现有架构](../architecture.md#线程与生命周期) | 已有；“当前内存没有”不意味着磁盘缺失 |
| 粗覆盖再补细、父子替换不留洞 | 稀疏 L0～L4、CoverageStore mesh generation、[NodeCollapseMixin][d-node] | 已有；VSS 预测交接值得看数据来源隔离，不应重复描述为我们没有父子覆盖 |
| 服务端负载减速/暂停/恢复 | [LoadGovernor][d-governor]、PriorityState、主线程快照预算 | 已有；区别于 N2 的渲染线程预算 |
| GUI、配置热应用、诊断、真实客户端验证 | ClientEvents、DistantScreen、ServerConfigScreen、DebugLog、`src/smoke/` 与 `tools/` | 已有；不因参考项目文件更多就判断工程机制更完善 |
| 多版本构建 | 当前 Voxy 已有 Stonecutter 的 Fabric/Forge/NeoForge 源码布局 | Neo 的多版本目录本身不是独有算法；它的 Forge/主线功能不齐更需要明确维护成本 |

## 7. 建议研究顺序与验收方式

1. **先复现 N1/N3 的模型差异。** 同存档、资源包、视角与距离对照普通方块、TFC 草、透明 SOLID 植物与树叶。没有目标用户问题时不扩展所有模型适配。
2. **独立验证 V1。** 复用小型 region 输入，用未载入的已保存区块和真正不存在的区块区分“读取”与“生成”。记录返回正确性、活区块/ticket 数、MSPT 和读取量。
3. **独立验证 N2。** 优先帧时间尾部和所有上传结果的完整性，其次才看平均 FPS；修正参考循环的结果所有权问题。
4. **确认瓶颈后再选 N4/N5/N6/N9。** 分别做画质、GPU 时间或堆/GC 测量，不同时修改多个机制，以便归因。
5. **产品需求决定 V2/N7/N8/V3/V5。** 地图、特定模组远景、季节、预测地形和远处实体各自闭环；不要为尚不存在的消费者或模组先搭通用框架。

研究“值得学习”不代表获得直接复制许可：Neo 快照根与 Forge edition 的 [LICENSE.md][n-license] 写明 “All rights reserved / Do not redistribute”；VSS 的 [LICENSE][v-license] 为 MIT。本文只整理机制与代码定位；若后续引入具体代码，需按相应来源和授权处理。

## 8. 本轮验证与产物

本轮仅修改本文及文档入口，没有修改运行代码。已核对四个仓库的本地版本身份、当前 Voxy 与固定依赖的生产源码差异、各学习点的入口/调用路径，以及当前源码中对应能力是否已有。相对链接、固定提交源码链接对应的本地文件及行号范围、Markdown 空白错误和 Git diff 检查通过。源码链接按本地 Git 对象核验，未联网检查 GitHub 可访问性。

没有运行 Gradle、游戏或参考项目测试；本文不报告性能提升数值。没有创建游戏副本、LOD 库、JAR、原始日志或截图，未启动测试进程，也没有新增需清理的大体积临时产物。仅保留正式 Markdown 对照文档；已有 `.materials/`、`.codex-research/` 与测试基线继续用于开发与对照，未清理用户资料。

<!-- 固定提交链接使报告在参考目录未随仓库分发时仍可定位源码。 -->
[n-forge-bakery]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/bakery/SoftwareModelTextureBakery.java#L104-L188
[n-forge-vertex]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/bakery/ReuseVertexConsumer.java#L145-L217
[n-forge-colour]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L877-L1020
[n-forge-budget]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/VoxyRenderSystem.java#L403-L415
[n-forge-subsystem]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelBakerySubsystem.java#L44-L50
[n-forge-uploads]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L335-L350
[n-forge-config]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/config/VoxyConfig.java#L26-L78
[n-forge-leaf]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L425-L427
[n-forge-cross]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L524-L564
[n-forge-blend]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/rendering/building/RenderDataFactory.java#L233-L301
[n-forge-palette]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/BiomeBlendPalette.java#L12-L62
[n-hold]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/AbstractRenderPipeline.java#L294-L365
[n-mask]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/ChunkBoundRenderer.java#L186-L215
[n-uniform]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/common/world/WorldSection.java#L41-L164
[n-uniform-io]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/common/world/SaveLoadSystem3.java#L37-L116
[n-create-store]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/compat/create/CreateSnapshotStore.java#L23-L118
[n-create-render]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/compat/create/DistantCreateRenderer.java#L391-L459
[n-track]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/compat/distant/TrackLodReplacement.java#L10-L55
[n-native-lod]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/NativeLodSelection.java#L47-L157
[n-mesh-lod]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/compat/create/DistantMeshLod.java#L27-L118
[n-handoff]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/compat/SectionHandoff.java#L9-L38
[n-live]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/compat/LiveHandoffState.java#L3-L34
[n-season]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/compat/eclipticseasons/SeasonalLod.java#L11-L46
[n-season-view]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/compat/eclipticseasons/SeasonalMeshView.java#L164-L264
[n-hiz]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/util/HiZBuffer2.java#L27-L153
[n-viewport]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/Viewport.java#L87-L90
[n-fade]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/LodBoundaryFade.java#L32-L75
[n-curve-uniform]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/rendering/section/backend/mdic/MDICSectionRenderer.java#L176-L177
[n-curve]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/resources/assets/voxy/shaders/lod/quad_util.glsl#L265-L276
[n-capabilities]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/ServerCapabilities.java#L11-L33
[n-license]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/LICENSE.md
[v-nbt]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/request/ColumnStorageReadPipeline.java#L215-L301
[v-nbt-read]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/request/ColumnStorageReadPipeline.java#L359-L416
[v-api]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/api/VSSApi.java#L11-L82
[v-dispatch]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/client/VSSClientNetworking.java#L322-L349
[v-xaero]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/compat/XaeroMapCompat.java#L27-L99
[v-tile]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/compat/XaeroTileExtractor.java#L29-L135
[v-profile]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/session/WorldgenProfileBuilder.java#L23-L78
[v-decoder]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/ClientWorldgenProfileDecoder.java#L54-L158
[v-rust]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/RustTerrainSampler.java#L18-L105
[v-predict-cache]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionCacheStorage.java#L13-L75
[v-exact]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionExactCoverageMask.java#L13-L85
[v-planner]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionLodPlanner.java#L104-L211
[v-focus]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/VssLodFocus.java#L3-L38
[v-transition]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionTransitionPlan.java#L16-L77
[v-far]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/broadcast/FarPlayerBroadcaster.java#L60-L179
[v-vehicle]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/broadcast/FarVehicleSyncPolicy.java#L14-L57
[v-far-client]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/client/FarPlayerClientRenderer.java#L221-L272
[v-ftb]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/compat/ftbchunks/FTBChunksForceLoadCompat.java#L31-L103
[v-license]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/LICENSE
[o-bakery]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/bakery/SoftwareModelTextureBakery.java#L98-L115
[o-vertex]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/bakery/ReuseVertexConsumer.java#L136-L147
[o-colour]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L810-L823
[o-subsystem]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelBakerySubsystem.java#L44-L50
[o-uploads]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L327-L341
[o-leaf]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L288-L290
[o-pipeline]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/AbstractRenderPipeline.java#L190-L217
[o-section]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/common/world/WorldSection.java#L38-L86
[o-hiz]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/rendering/util/HiZBuffer2.java#L22-L70
[o-viewport]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/rendering/Viewport.java#L12-L15
[o-screenspace]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/resources/assets/voxy/shaders/lod/hierarchical/screenspace.glsl#L34-L197
[d-column]: ../../src/main/java/dev/voxydistant/data/LodColumn.java
[d-receiver]: ../../src/main/java/dev/voxydistant/compat/CoarseLodReceiver.java
[d-node]: ../../src/main/java/dev/voxydistant/compat/mixin/NodeCollapseMixin.java
[d-importer]: ../../src/main/java/dev/voxydistant/server/RegionNbtImporter.java
[d-saved]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L644-L673
[d-work]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L861-L912
[d-request-level]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L712-L726
[d-apply]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/client/RemoteClient.java#L492-L524
[d-session]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/client/RemoteClient.java#L160-L187
[d-bands]: ../../src/main/java/dev/voxydistant/config/DistanceBands.java
[d-motion]: ../../src/main/java/dev/voxydistant/movement/MovementPrediction.java
[d-send]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L1258-L1324
[d-governor]: ../../src/main/java/dev/voxydistant/server/LoadGovernor.java
