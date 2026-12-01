# Noxy Railways Compat

客户端兼容补丁，为 Steam 'n' Rails **1.7.3 / Forge 1.20.1** 的转向架提供远景显示。覆盖该版本的 35 个款式、37 个款式与尺寸组合，包括宽轨、窄轨、单轨、手摇车、隐形转向架与多轴款式。

客户端需要同时安装 **Voxy Distant 0.2.65+、Noxy 0.1.30+、Create 6.0.8+、Steam 'n' Rails 1.6.14-beta+**。依赖采用最低版本范围，不锁定某个发行号，也不预设后续版本上限；当前编译与验证基线为 Create 6.0.8 与 S&R 1.7.3+forge-mc1.20.1，保留 S&R 1.6.14-beta 的最低版本要求。将本补丁的独立 JAR 放入 `mods/`；不要把开发版 JAR 用于正式游戏。多人服务器不需要安装本补丁，继续使用支持对象频道 5 的 VD 服务端。Photon 需要带 Noxy 对象补丁的配套版本。

补丁必须配合 VD：VD 负责车厢同步、近远交接与有界模型构建，Noxy 提供通用对象渲染。S&R 的款式注册、顶板许可、部件和动画适配全部位于本补丁；未安装补丁时，VD 仍支持 Create 原版大小转向架。

静态几何按需捕获并共享，每帧只复用 S&R 的动画变换。多于 16 个部件的转向架由 VD 分组提交，Noxy 无需添加 S&R 特例。资源重载会重新捕获模型。手摇车使用第三人称远景把手，第一人称乘坐由原版近景渲染；隐形转向架遵循原模型的无动态几何表现。本补丁不提供 Copycat 车体适配。

NeoForge 1.21.1 变体使用 Voxy Distant 0.2.65+、Noxy 0.1.33+、Create 6.0.10 与 Railways 0.3.0-beta.2，沿用同一套转向架注册。安装 `noxy-railways-compat-1.0.2-neoforge-1.21.1.jar`（Forge 1.20.1 安装 `noxy-railways-compat-1.0.2-forge-1.20.1.jar`）。

从 VD 仓库根目录运行 `./gradlew :railways-compat:1.20.1-forge:build :railways-compat:1.21.1-neoforge:build`。Forge 开发依赖固定为本地 Maven 中与 NCraft 相同的 `dev.local.ncraft:steamrails:1.7.3-local`，位于工作区 `.upstream/maven/`；不将 S&R 或其资源打入补丁。NeoForge 默认从工作区 `.upstream/railways-1.21.1/` 读取 Railways 0.3.0-beta.2，可使用 `-PrailwaysJar=/绝对路径/railways.jar` 覆盖。正式包位于 `railways-compat/versions/<变体>/build/libs/`，Forge 开发包位于对应的 `build/devlibs/`。

本次更新与验证结果见工作区报告：`docs/voxy-distant/reports/sr-bogey-compat-update-20261024.md`；旧版完整验证见 `docs/voxy-distant/reports/sr-bogey-compat-test-summary-20261018.md`。
