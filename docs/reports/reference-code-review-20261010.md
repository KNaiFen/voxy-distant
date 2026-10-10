# Neo Voxy 和 VSS 有什么值得我们学？从玩游戏的变化说起

审查日期：2026-10-10。对比对象是我们现在的 **voxy-distant（也叫 Noxy）+ 配套 Voxy**，以及 `.codex-research` 里的 Neo Voxy 和 VSS Forge。

这份报告主要回答：**如果我们学会了这些功能，你玩游戏时能多看见什么，画面会变好在哪里，会不会更卡，又有什么限制。** 后面的建议只是研究方向，本次没有把这些功能加进项目。效果根据代码判断，尚未用同一台电脑、同一个存档实际对照，不能承诺具体涨多少帧。

## 先看哪些变化最有感觉

| 你玩游戏时想要的变化 | 可以学谁 | 我们现在的情况 | 好处和代价 |
| --- | --- | --- | --- |
| 站在山上，看到远处的 Create 火车、旋转构件和轨道 | Neo Voxy | 远景主要是地形，没有这些对象的专门显示功能 | 世界更有生气；要额外记录形状和位置，单人和多人支持不一样 |
| 远处的精细装饰、小方块建筑、电线别糊成普通方块 | Neo Voxy 的 1.21.1 主线 | 远景数据不足以保留这些特殊形状 | 建筑更像近处看到的样子；更吃显卡和内存，需要逐个模组适配 |
| 朋友走出普通实体显示范围后，我仍能看见他 | VSS | 没有远处玩家和载具同步 | 多人世界更有活动感；远处动作更新较慢，也要额外传数据 |
| Xaero 世界地图显示服务器提供的远处地形 | VSS | 远景数据只交给 Voxy，没有写入地图 | 不必亲自走遍每个角落才填地图；占地图存储和处理时间 |
| 刚进服务器，远处还没下载完就先看到山和地平线 | VSS | 要等真实地形数据或已有缓存 | 减少空白；先看到的是估算地形，可能和真实世界不一样 |
| 用望远镜看远山时，优先补清楚正在看的地方 | VSS 的预测系统 | 请求远景不根据望远镜目标调整 | 放大后有机会更清楚；增加计算或下载量，需遵守服务器的精度限制 |
| 冬天远山也积雪、结冰，换季后能更新 | Neo Voxy 的 1.21.1 主线 | 没有节气模组的专门适配 | 近处和远处季节更一致；换季时要重新处理画面 |
| 整合包里的草、树叶、特殊方块在远处少出颜色或透明错误 | Neo Voxy | 这部分处理更简单 | 提高画面正确性；要针对模组和资源包验证 |
| 远处树冠能选“更好看”或“更省性能” | Neo Voxy | 当前主要把树叶当实心处理 | 树叶更自然或更省事；好看档通常要多画一些内容 |
| 沼泽和普通河水交界别突然换一大块颜色 | Neo Voxy | 有不同群系的水色，没有邻近颜色的平滑过渡 | 水色更柔和；生成远景画面时多做一些计算 |
| 飞行、探索新区域时少突然顿一下 | Neo Voxy | 一部分模型处理会连续做完 | 可以把工作分摊到多帧；远景细节可能稍晚补齐 |
| 老服务器已有存档，没先导入也能逐步显示远处旧地形 | VSS | 已有导入和后台读取，但普通请求还没充分用上 | 少折腾、少打扰正常游戏；仍然需要磁盘读取和传输 |
| 停下来赏景时，电脑少做重复工作 | Neo Voxy 的 1.21.1 主线 | 仍会重复进行部分画面计算 | 有机会降低负担；移动时帮助有限，光影下限制更多 |
| 同样的远景距离，少占一些内存 | Neo Voxy 的 1.21.1 主线 | 空白或完全相同的区域也会准备完整数据数组 | 可能减轻内存压力；不是所有地形都能省，也不保证提高帧率 |

这里的“1.21.1 主线”表示功能来自 Neo Voxy 的另一个版本，**不能认为它的 1.20.1 Forge 版也已经具备**。我们目前是 1.20.1 Forge，需要重新适配。

## 能多看见什么

### 1. 能看见远处的 Create 火车，但必须分清它是不是在实时跑

**游戏里的变化：** 现在我们主要让远处的山、地面和普通建筑留在画面里。火车和旋转构件是会活动的对象，不会因为地形能显示得很远，就自动跟着显示很远。Neo Voxy 另外记录这些对象的样子和位置，所以能把它们放进远景；轨道也有专门处理。

对于你举的“看远处火车”，答案是：**这是值得学的实际新功能，但“能看见车厢”和“看见车厢一直准确地往前跑”是两件事。**

- **单人世界：** Neo 的 Forge 代码会向内置服务器读取车厢和旋转构件的信息，因此具备在近处对象离开普通显示范围后继续更新远处位置的路径。仍受它能取得哪些对象数据、距离设置和模组适配影响。
- **多人服务器：** 只有客户端记下以前见过的火车，不足以知道它后来开到哪里。旧记录可能停在最后一次知道的位置。不能把这份 Forge 代码当成“随便进一个多人服务器就能看到远处火车实时运行”。要做到实时显示，服务器也得提供位置更新；Neo 的 1.21.1 主线有这方面的额外通道。

**其他能带来的变化：** 1.21.1 主线还专门处理伪装方块（Copycat）、装饰构件（Domum）、小方块（LittleTiles）和电网（PowerGrid）等模组的外观。远处的小方块建筑、装饰构件和电线可以保留更多形状，而不是只剩粗略轮廓。它支持的是具体适配过的模组，不是所有模组方块都能自动变精细。

**好处：** 山上看铁路、工厂或城市时，远景不再只剩地形。**代价：** 多占显卡和内存，动态位置还需要更新；做不好会看到旧车厢、重复显示，或近处和远处切换时突然消失。我们的数据目前不包含这些活动对象和特殊形状，属于需要单独做的新功能。最适合从“Create 火车”这一项开始，不必一次把所有联动都搬过来。

### 2. 朋友和载具走远后，仍能在远景里看见

**游戏里的变化：** 比如朋友沿着铁路跑到远处，已经超过原版通常显示玩家的范围，你还能看到他的简化形象和位置。VSS 有单独传送远处玩家、装备和载具状态的功能。我们现在没有。

**好处：** 多人世界不再是“地形很远，人物一走远就没了”。站在高处观察朋友的活动会更直观。

**代价和限制：** 远处信息不是每个游戏刻都更新，动作可能不如近处流畅。还会多用服务器处理时间和带宽。显示出来不等于把远处玩家变成可以正常交互的近处实体，也不代表所有模组载具都支持。朋友进入近处范围后，需要顺利换回原版显示，避免画出两个同样的人。

### 3. Xaero 世界地图也能用上远景数据

**游戏里的变化：** 开地图时，服务器已经提供的远处地形也能被画进去，不必只靠你亲自走近、让普通区块加载来逐块填图。VSS 能把收到的地形交给 Xaero 世界地图，甚至可以只用地图、不装 Voxy。

**好处：** 规划铁路、挑选路线、了解服务器已有地形更方便。一份远景数据除了供你看风景，还能供地图使用。

**代价和限制：** 地图要多做处理，也会保存更多内容。它画的是服务器提供的数据，不会凭空显示任何地方。我们现在会把很远的地形简化后再传，简化地形不能直接还原成精确地图；如果要做，得决定是多下载完整信息，还是接受粗略地图。还有 Xaero 版本适配成本。这是一个有明确玩法用途的功能，不是单纯加一个接口就结束。

### 4. 真实地形没下载完，先显示一个“估算版地平线”

**游戏里的变化：** 刚进服务器或飞到没看过的地方，远处数据还没传完，VSS 可以先根据服务器提供的世界种子和生成设置，在你的电脑上估算山脉、水面及部分地表内容。你先看到一个大致地平线，随后再由真实数据替换。

**好处：** 网速慢、第一次进入世界、已有缓存少的时候，远处不必一直空着。这是 VSS 很独特的方向。我们当前的“移动预测”只是提前猜测你会往哪里走、早点请求真实地形，**不会自己猜出山长什么样**。

**坏处：** 先显示的地形可能有偏差。你造的房子、挖掉的山不会自然出现在估算中；某些模组生成的地形也可能不一致。真实数据来了之后，画面可能发生变化。它还会占用你电脑的计算资源和存储，服务器也要愿意提供种子与生成信息。

**是否值得做：** 适合“先有大致风景，再慢慢变准确”的目标；如果重点是准确显示服务器的建筑和玩家改动，它不能代替真实远景。实现规模大，建议单独评估，别和普通传输优化混在一起。

### 5. 用望远镜看哪里，就优先把哪里补清楚

**游戏里的变化：** 你用望远镜看一座远山，或者远处的一片树林，系统优先给这个小区域增加细节，不必把周围整圈都提到同样质量。VSS 的预测系统有这类按观看目标安排工作的做法。

**好处：** 比较适合放大观察和摄影。相比一口气提高全部远景质量，资源可以用在你正在看的地方。

**代价和限制：** 频繁转动镜头会让系统不断换目标；更细的地形需要更多计算或下载。我们现在并不是完全不会根据画面选择显示精度，但下载请求没有专门照顾望远镜目标。服务器还限制各个距离能给多细的数据，所以只改客户端、加一个“望远镜优先”开关，并不能突破服务器给出的精度。这个思路可学，实际效果需要两边配合。

### 6. 冬天的远山也能变白，换季时跟着更新

**游戏里的变化：** 安装节气模组后，近处已经是冬季积雪，远山也能按相应规则显示雪和结冰效果。季节改变后，远景外观能刷新，而不是一直保留先前看到的样子。Neo 的 1.21.1 主线有专门适配，我们没有。

**好处：** 同一片风景的近处和远处更一致，季节变化更完整。值得学习的一点是：可以从原来的地形记录重新画季节外观，不必每换季就把整个世界重新下载一遍。

**代价和限制：** 换季时仍要重新处理一部分画面，可能出现一段时间的更新过程。积雪条件、天空光和边界要处理对；这里说的是适配节气模组，不是给所有天气模组自动提供支持。只有确实要照顾这个模组时才值得做。

## 画面能好看在哪里

### 7. 整合包里的特殊方块、草和透明贴图，远处少出错

**游戏里的变化：** 一些模组方块在近处看着正常，转成远景后可能颜色不对、草变成黑色方片，或者某些面没显示出来。Neo 的 Forge 版针对模型的显示方式、贴图透明部分和颜色增加了处理，代码中还专门照顾了群峦传说（TFC）的草。

**好处：** 这是让远景更像原物体的改进。比如你玩含 TFC 或特殊植物贴图的整合包，收益可能比单纯把视距加远更明显。

**代价和限制：** 要逐个模组、资源包验证。我们当前的处理更简单，但本次没有实机证明上述每种错误都能在我们这里出现；如果你的整合包一直显示正常，这项收益可能不明显。它也不能解决所有伪装方块和精细模型，后者可能需要第 1 项那样的专门支持。

### 8. 树叶和草能更自然，也能给性能留一个省事档

**游戏里的变化：** 我们当前主要把远处树叶按实心处理。Neo 的 Forge 版提供三档：偏性能、折中、偏质量。质量方向保留更多透明纹理，远处树冠有机会少一些厚重的“实心块”感觉；它还识别一类交叉形状的草花，改善远处的形状表现。

**好处：** 喜欢看森林的人可以选更自然的树冠，电脑吃力的人可以选省性能的处理。

**代价和限制：** 保留更多树叶细节通常意味着多画一些内容，密林里可能更吃显卡。远景本身仍然会简化，不能承诺每片叶子都像近处。资源包、树种和草的模型不同，也会影响效果。适合先做两档可对照的效果，再决定是否需要第三档。

### 9. 河水跨过不同群系时，颜色过渡更柔和

**游戏里的变化：** 河流从普通群系进入沼泽，水色本来就会变。我们已经有不同群系的颜色，但远处的交界可能是一块颜色突然接上另一块。Neo 的 Forge 版会把附近的颜色混合，让过渡更平滑；默认主要照顾水，也可以扩大到草地。

**好处：** 航拍、海岸和长河的远景更自然，不那么像拼接的色块。

**代价和限制：** 生成远景画面时需要多算一些颜色。相邻区域还没准备好时，过渡也可能暂时不完整。它改善颜色，不会增加建筑细节或扩大视距。建议先只做水，收益容易观察，也比较好控制成本。

## 哪些东西有机会让游戏更顺

下面几项主要改善卡顿、计算负担或内存，**不会让你多看见一种新物体**。本次没有测量实际提升，因此不能把“少做工作”直接写成“帧率一定更高”。

### 10. 把一口气做完的画面准备工作，分摊到多帧

**游戏里的变化：** 刚进世界、快速飞行、遇到大量新方块种类时，远景需要准备很多模型。Neo 的 Forge 版会根据当前帧率和工作积压，限制每帧做多少。我们现在有一部分模型处理仍会连续做到队列清空。

**好处：** 如果卡顿确实来自这部分工作，有机会少出现突然的一顿，转镜头和飞行更稳。

**代价：** 每帧少做一点，远处的新细节就可能稍晚出现。想更快补齐和想更少卡顿，需要有一个取舍。它不一定提高平均帧率，更可能改善偶尔很长的一帧。

**参考代码也有问题：** 我发现其上传循环可能先拿走下一份结果，随后发现本帧时间用完，却没有把这份结果处理或放回去。学习的是“分摊工作”的思路，不能原样复制这个循环。真做时，既要比较卡顿，也要确认没有模型丢失。

### 11. 服务器已有旧地形，直接读存档来补远景

**游戏里的变化：** 比如一个老服务器的玩家早已探索了很大片区域，后来才装上我们的模组。那些远处地形已经存在硬盘里，但还没进入我们的远景库。VSS 的普通请求可以先读这些已保存的区块，不必先把它们变成正在运行的游戏区块。

**好处：** 新装模组后，可以按玩家需求逐步显示旧地形，减少必须先跑一遍导入的麻烦；关闭“生成新地形”时，也仍然能利用已经存在的存档。读这些地形有机会少打扰服务器正常游戏。

**我们不是完全没有：** 已有手动导入和后台读取。缺的是把这条路充分用于普通玩家请求。因此这一项比从零做火车或地形预测更接近现有项目。

**代价和限制：** 仍然要读磁盘、制作远景、通过网络传给你，不会马上把整张地图填满。硬盘上没有的区域也不能凭空读取。正在被玩家修改的区块必须使用新数据，不能拿旧存档覆盖刚建好的房子。

### 12. 停下来赏景时，复用没变的画面计算

**游戏里的变化：** 你站在原地，镜头也没动，Neo 的 1.21.1 主线可以少做一部分重复计算。

**好处：** 有机会让静止赏景时电脑负担小一点，帧率更稳；如果游戏有帧率上限，也可能表现为较低的使用率，而不是数字继续涨。

**代价和限制：** 飞行和转镜头时帮助有限。不能只判断“玩家没动”就偷懒：这时服务器可能还在送新地形，或者旧远景正在补细节。处理错了会更新迟缓、闪烁或缺块。带光影时条件更复杂，参考代码本身也对部分复用设了限制。我们当前没有这套复用，但应该先在无光影的静止场景里试。

### 13. 空白或完全相同的远景区域，少占内存

**游戏里的变化：** 画面原则上不变，主要是内存占用有机会下降。比如一整片区域都是同样的空气和光照，就记成“这里全一样”，不用为里面每个位置都准备一份数据。Neo 的 1.21.1 主线这么做，我们当前还会准备完整数组。

**好处：** 电脑内存紧张、远景距离较大时，可能减轻内存压力和由此带来的停顿。

**代价和限制：** 地形越复杂，可省的比例越不确定；它不会减少所有数据，更不能直接承诺省一半内存。改动还会碰到读取、更新、保存和退出世界等多处代码。做不好可能损坏远景记录，因此应独立验证。它比增加一个设置开关复杂得多。

### 14. 让显卡更省事地排除被挡住的远景

**游戏里的变化：** 理想情况下你看见的内容相同，显卡用更省事的方法判断哪些远景被挡住，不需要画出来。Neo 的 1.21.1 主线接通并完善了这种计算方式。

**好处：** 如果这部分判断是显卡的主要负担，有机会省一些时间。

**代价和限制：** 不同显卡、驱动、分辨率和光影，效果都可能不同，也可能没有提升。我们的 Voxy 已经有遮挡处理，还留有一份未启用的旧计算版本，所以这里值得学的是完善和接通，不是“别人有遮挡优化，我们没有”。优先级应低于已经明确出现的卡顿或画面问题。

## 还有几项，效果明确，但没必要急着加

| 项目 | 游戏里会有什么变化 | 需要注意什么 |
| --- | --- | --- |
| 近处和远处平滑交接 | 飞近一座山时，普通地形和简化远景逐渐切换，减少突然换样子的感觉 | Neo 1.21.1 主线有；过渡带可能有噪点或闪烁，和光影自己的过渡效果叠加也可能出问题 |
| 世界曲率 | 特别远的地形会向下弯，产生类似地球曲面的地平线观感 | Neo Forge 有；属于审美选项，不是修复地形，也不保证更流畅 |
| FTB Chunks 强制加载分批处理 | 特定整合包启动或恢复大量强制加载区块时，有机会少一次性卡很久 | VSS 有针对性处理；没有这个场景就未必有用，不应该默认修改其他模组行为 |
| 按服务器支持情况显示设置 | 服务器不支持远处火车或实体时，相关选项显示不可用，不让你误以为开了就有效 | Neo 主线有细分检查；我们已有基本的服务器支持检查，增加新功能时再补细项即可 |

## 我觉得哪些最值得做

**如果你主要关心“多看见什么”：** 最有感觉的是远处 Create 火车和特殊建筑，其次是远处朋友、Xaero 地图。它们是真正扩展游玩体验的功能。火车要首先定清楚“单人可用”还是“多人实时”，两者成本不同。

**如果你主要关心“看起来更好”：** 先处理你正在用的整合包里实际有问题的方块和植物，再考虑树叶档位、水色过渡。这样容易直接看出改进，不必先增加很大的系统。

**如果你主要关心“少卡一点”：** 先研究每帧分摊模型工作，以及普通请求读取旧存档。之后根据实际测量，再选静止复用或省内存。不要一次改好几种优化，否则很难知道哪种有用、哪种带来问题。

**地形预测建议单独考虑。** 它能明显减少刚进世界的空白，但也最容易出现“远处看着有，走近发现不一样”。如果你更重视真实建筑和准确地形，这个取舍未必符合你的习惯。

本次也排除了我们已经有的东西：提前照顾移动方向、多人共享下载带宽、地形改动后刷新、记住本地远景、先显示粗略地形再补细节，以及服务器忙时减速。不能把这些再包装成“从别人那里新增的功能”。

## 附录：代码依据与版本范围

前面可以直接按游戏体验阅读。这里保留代码位置，方便开发时确认结论；“源码中有实现”不等于已经在我们的环境中测试通过。

| 对象 | 代码基线 |
| --- | --- |
| 我们的 Noxy | `cbba0d4f76b5342584cee69c59416facb6dbc97c`，0.2.27，协议 17 |
| 配套 Voxy | `.materials/voxy/`，`d3c0db2de8cf7f4a026fbab54abd9b0479a070cb` |
| Neo Voxy | `59b103b4949434a8885cb1006687dfb56ab51648`；根源码是 1.21.1 主线，Forge 版在 `editions/forge-1.20.1-client/` |
| VSS Forge | `da9725aecdc1ff99e347116afa0074b56392bccf`，构建目标是 1.20.1 Forge |

[开发指南](../development.md#编译依赖)固定依赖的 Voxy 是 `2294097…`；它与上述当前 Voxy 的生产源码无差异。`.materials/voxy-compat-build/` 的 Git 历史依赖旧路径，无法正常读取，因此版本核对使用完整的 `.materials/voxy/`。VSS README 混有其他游戏版本的说明，本报告按 Forge 快照的代码判断，没有据此承诺所有地形模组兼容。

| 对应体验 | 参考代码依据 | 我们的差距或移植时要保留的约束 |
| --- | --- | --- |
| 远处火车、旋转构件、轨道 | Forge 的 [结构记录][n-create-store]、[单人位置读取][n-create-render]、[轨道替换][n-track] | [当前地形数据][d-column] 不包含结构形状和连续姿态；多人实时需要额外服务端信息 |
| 特殊建筑保留形状 | 主线的 [细节选择][n-native-lod]、[形状简化][n-mesh-lod]、[近远交接][n-handoff] | 专属模型和地形保持一致的细节规则；这几项不是 Forge 版现成能力 |
| 远处朋友、载具 | [服务端更新][v-far]、[载具信息刷新][v-vehicle]、[客户端显示][v-far-client] | 当前没有这条同步链路，不能当成完整实体模拟 |
| Xaero 地图 | [地图桥接][v-xaero]、[地图地表提取][v-tile]、[数据分发][v-api] | [当前接收][d-apply] 直接写 Voxy，[会话][d-session] 也需要 Voxy；粗略数据不足以恢复精确地图 |
| 估算地平线 | [服务器生成信息][v-profile]、[客户端重建][v-decoder]、[原生计算后端][v-rust]、[独立缓存][v-predict-cache]、[真实地形覆盖][v-exact] | [当前移动预测][d-motion] 预测玩家方向；不能把估算地形记成已收到的真实地形 |
| 望远镜目标优先 | [工作选择][v-planner]、[观看目标][v-focus]、[细节交接][v-transition] | 当前 [下载精度][d-bands] 按距离选择，[服务端限制][d-request-level] 不允许客户端任意提高远处精度 |
| 季节外观 | 主线的 [季节入口][n-season]、[临时显示替换][n-season-view] | 当前无节气专门适配；这里只确认临时显示机制，不断言参考项目所有刷新都不改存储 |
| 模组方块颜色与透明度 | Forge 的 [模型读取][n-forge-bakery]、[透明与顶点颜色][n-forge-vertex]、[颜色采样][n-forge-colour] | 对照当前 [模型读取][o-bakery]、[顶点捕获][o-vertex]；参考仍用 `ModelData.EMPTY`，并非所有特殊模型都支持 |
| 树叶、草花 | Forge 的 [树叶设置][n-forge-config]、[植物形状处理][n-forge-cross] | 当前 [树叶处理][o-leaf] 强制实心；需分别核对资源包 |
| 水色过渡 | Forge 的 [邻近颜色混合][n-forge-blend]、[颜色表][n-forge-palette] | 当前有单群系颜色，没有此邻域混合；参考跨区域取样也不是完全无缝 |
| 分摊模型工作 | Forge 的 [预算选择][n-forge-budget]、[上传循环][n-forge-uploads] | 当前 [预算入口][o-subsystem] 没有把参数传到 [上传循环][o-uploads]；参考循环先取下一项再检查时间，有丢失未处理结果的缺口 |
| 读取旧地形 | VSS 的 [读取链路][v-nbt]、[异步读存档][v-nbt-read] | 当前已有 [导入][d-importer] 和 [后台读取][d-saved]；[普通请求][d-work] 尚未充分复用，最新改动仍须优先 |
| 静止少做重复工作 | 主线的 [绘制结果复用][n-hold]、[近景遮罩复用][n-mask] | 对照当前 [每次主工作][o-pipeline]；新地形到来、显卡数据变化时必须重新计算，保留 [父子替换保证][d-node] |
| 省内存 | 主线的 [同值区域表示][n-uniform]、[保存加载][n-uniform-io] | 当前 [区段构造][o-section] 即获得完整数组；需核对 [接收写入][d-receiver] 等依赖 |
| 显卡遮挡计算 | 主线的 [改进后端][n-hiz]；当前已有 [旧原型][o-hiz]，但 [入口][o-viewport] 未启用 | 不是缺少遮挡处理；仅适合作为经过测量的后端对照 |
| 平滑交接、世界曲率 | 主线 [过渡距离][n-fade]，Forge [曲率变换][n-curve] | 当前粗节点恢复不等于平滑交接；与光影的深度和画面过渡要配合 |
| 特定整合包与服务器选项 | VSS 的 [FTB Chunks 处理][v-ftb]、Neo 主线的 [服务器能力检查][n-capabilities] | 只在对应场景有需求时扩展，不必先做通用框架 |

我们已有的带宽轮询见 [发送链路][d-send]，服务器减速与恢复见 [负载控制][d-governor]；整体数据流程见 [架构说明](../architecture.md)。

另外，Neo 快照的 [许可证][n-license] 标明保留所有权利、禁止再分发；VSS 的 [许可证][v-license] 为 MIT。学习设计和直接复制代码是不同的事，后续引入代码需按来源处理。

本轮只重写文档并更新入口，保留原先代码结论，补充玩家能感受到的好处与代价。已检查源码引用、链接和文档格式，没有运行游戏或新增业务测试。没有创建游戏副本、远景缓存、JAR 或录制，没有测试进程和大体积临时产物需要清理。

<!-- 固定提交链接使参考目录未随仓库分发时仍可定位源码。 -->
[n-create-store]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/compat/create/CreateSnapshotStore.java#L23-L118
[n-create-render]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/compat/create/DistantCreateRenderer.java#L391-L459
[n-track]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/compat/distant/TrackLodReplacement.java#L10-L55
[n-native-lod]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/NativeLodSelection.java#L47-L157
[n-mesh-lod]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/compat/create/DistantMeshLod.java#L27-L118
[n-handoff]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/compat/SectionHandoff.java#L9-L38
[n-season]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/compat/eclipticseasons/SeasonalLod.java#L11-L46
[n-season-view]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/compat/eclipticseasons/SeasonalMeshView.java#L164-L264
[n-forge-bakery]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/bakery/SoftwareModelTextureBakery.java#L104-L188
[n-forge-vertex]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/bakery/ReuseVertexConsumer.java#L145-L217
[n-forge-colour]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L877-L1020
[n-forge-config]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/config/VoxyConfig.java#L26-L78
[n-forge-cross]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L524-L564
[n-forge-blend]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/rendering/building/RenderDataFactory.java#L233-L301
[n-forge-palette]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/BiomeBlendPalette.java#L12-L62
[n-forge-budget]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/VoxyRenderSystem.java#L403-L415
[n-forge-uploads]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L335-L350
[n-hold]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/AbstractRenderPipeline.java#L294-L365
[n-mask]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/ChunkBoundRenderer.java#L186-L215
[n-uniform]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/common/world/WorldSection.java#L41-L164
[n-uniform-io]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/common/world/SaveLoadSystem3.java#L37-L116
[n-hiz]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/util/HiZBuffer2.java#L27-L153
[n-fade]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/core/rendering/LodBoundaryFade.java#L32-L75
[n-curve]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/editions/forge-1.20.1-client/src/main/resources/assets/voxy/shaders/lod/quad_util.glsl#L265-L276
[n-capabilities]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/src/main/java/me/cortex/voxy/client/ServerCapabilities.java#L11-L33
[n-license]: https://github.com/NHblock-Johnsnow/neo-voxy-multiversion/blob/59b103b4949434a8885cb1006687dfb56ab51648/LICENSE.md
[v-far]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/broadcast/FarPlayerBroadcaster.java#L60-L179
[v-vehicle]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/broadcast/FarVehicleSyncPolicy.java#L14-L57
[v-far-client]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/client/FarPlayerClientRenderer.java#L221-L272
[v-xaero]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/compat/XaeroMapCompat.java#L27-L99
[v-tile]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/compat/XaeroTileExtractor.java#L29-L135
[v-api]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/api/VSSApi.java#L11-L82
[v-profile]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/session/WorldgenProfileBuilder.java#L23-L78
[v-decoder]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/ClientWorldgenProfileDecoder.java#L54-L158
[v-rust]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/RustTerrainSampler.java#L18-L105
[v-predict-cache]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionCacheStorage.java#L13-L75
[v-exact]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionExactCoverageMask.java#L13-L85
[v-planner]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionLodPlanner.java#L104-L211
[v-focus]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/VssLodFocus.java#L3-L38
[v-transition]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/client/prediction/PredictionTransitionPlan.java#L16-L77
[v-nbt]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/request/ColumnStorageReadPipeline.java#L215-L301
[v-nbt-read]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/networking/server/request/ColumnStorageReadPipeline.java#L359-L416
[v-ftb]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/src/main/java/dev/xantha/vss/compat/ftbchunks/FTBChunksForceLoadCompat.java#L31-L103
[v-license]: https://github.com/wish131400/voxy-server-side-forge/blob/da9725aecdc1ff99e347116afa0074b56392bccf/LICENSE
[o-bakery]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/bakery/SoftwareModelTextureBakery.java#L98-L115
[o-vertex]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/bakery/ReuseVertexConsumer.java#L136-L147
[o-subsystem]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelBakerySubsystem.java#L44-L50
[o-uploads]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L327-L341
[o-leaf]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/model/ModelFactory.java#L288-L290
[o-pipeline]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/AbstractRenderPipeline.java#L190-L217
[o-section]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/common/world/WorldSection.java#L38-L86
[o-hiz]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/rendering/util/HiZBuffer2.java#L22-L70
[o-viewport]: https://github.com/KNaiFen/voxy-forge-1.20.1/blob/d3c0db2de8cf7f4a026fbab54abd9b0479a070cb/src/main/java/me/cortex/voxy/client/core/rendering/Viewport.java#L12-L15
[d-column]: ../../src/main/java/dev/voxydistant/data/LodColumn.java
[d-apply]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/client/RemoteClient.java#L492-L524
[d-session]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/client/RemoteClient.java#L160-L187
[d-motion]: ../../src/main/java/dev/voxydistant/movement/MovementPrediction.java
[d-bands]: ../../src/main/java/dev/voxydistant/config/DistanceBands.java
[d-request-level]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L712-L726
[d-importer]: ../../src/main/java/dev/voxydistant/server/RegionNbtImporter.java
[d-saved]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L644-L673
[d-work]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L861-L912
[d-node]: ../../src/main/java/dev/voxydistant/compat/mixin/NodeCollapseMixin.java
[d-receiver]: ../../src/main/java/dev/voxydistant/compat/CoarseLodReceiver.java
[d-send]: https://github.com/KNaiFen/noxy/blob/cbba0d4f76b5342584cee69c59416facb6dbc97c/src/main/java/dev/voxydistant/server/RemoteServer.java#L1258-L1324
[d-governor]: ../../src/main/java/dev/voxydistant/server/LoadGovernor.java
