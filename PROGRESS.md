# 开发进度

> [本地七轮优化记录](LOCAL_2555BBC3.md)  ·  本地七轮改动与尚待复核项目。

2026-12-22 针对大型 GTNH 基地（密集发光灯面、大面积透明/无色玻璃、大量机器与动态图集）在独立分支 `gemini/base-fps-optimization`（基线 `e5fb8a5`）落地 5 项无损/可控性能优化：区块级同平面方块面光贪心合并（严格保总光通量，默认 `MAX_LIGHTS=384` 并在 `/rtx` 光照页开放 `128–768` 实时调节）；移除 `rtx.pathMinBounces=3` 硬编码以恢复 Russian Roulette 提前终止，并在 `/rtx` 画质页开放 `1/2` 反弹上限及 DLSS 超级性能档位；将清玻璃透明掩码从 128 位 `GL_RGBA32F` 降为 64 位 `GL_RG32F` 并解锁静态帧掩码复用（合成器实时采样纹理单元 17 的 `terrainPreviewDepth`）；解锁 `COVERED_WITH_COLOR` 下的透明层与实体/箱子只写深度渲染（跳过宿主透明着色与全屏颜色拷贝，保留 DH 雾化兼容）；以零分配 `visitBlockEntities`（全球 TESR 优先短路、扫描上限 `512`、`BasicMachinePass` 缓存 `Class`/`MethodHandle`）替换每帧 `blockEntityIterator()` 分配，并为 `AtlasAnimations` 补齐 128 位帧内容去重与离堆草稿缓冲复用。`329/329` JVM 单测、RTX 5070 离屏 `RenderOwnershipProbe`（含清玻璃 `GL_RG32F` 复用与 `COVERED_WITH_COLOR` 只写深度新断言）及 `NightCutoutProbe`（`224/224`）全部通过，产出干净发布包 `rtxremixgtnh-0.1.0-alpha.1.jar`（`1,156,038` bytes，零 QA 类，SHA-256 `35D240F68499B484D5C618CAE347039B07D7EB9C90A104FFF7C2DCD9421BB7E5`）。用户实机基地帧率待测。见[源码映射](UPSTREAM_MAPPING.md#大型-gtnh-基地帧率优化2026-12-22分支-geminibase-fps-optimization基线-e5fb8a5)与[交接文档](GEMINI_HANDOFF.md)。

2026-12-20 修复用户实机反馈的三项天空与夜水问题：恢复 `TerrainComposite.visiblePhysicalSurface` 中 `beforeWaterColor` 与 `afterWaterColor` 的完整 RGBA 对比以解决午夜宿主暗水 `.rgb=(0,0,0)` 仅改 Alpha 被误判丢弃导致的整片纯黑水面；移植上游 `AtmosphericSkyGenerator.atmosphereScatteringScale`（昼间 `16×`、夜间 `70×`）至大气与体积云光照并接入云层日月遮挡透射与大气透视色调缩放，彻底解决清晨/正午暗灰乌云及过暗夜空；将 `SkyCelestials` 纹理上传改为 `TextureFormat.RGBA8_SRGB`，消除原版月亮贴图暗蓝外晕在低 EV 下放大为巨型像素蓝方块的问题。`320/320` JVM 单测、RTX 5070 `RenderOwnershipProbe`（新增午夜暗水 Alpha 变化断言）、`NightCutoutProbe`（224/224）及 8 场景隔离实机（`skywater_v2`）全项通过。干净发布包 `rtxremixgtnh-0.1.0-alpha.1-20261220-7.jar`（`1,136,948` bytes，零 QA 类，SHA-256 `6AB7A92DAFD4EAE668013B2C89769CE7892FE9E99DF72272EB11CEFBB1C9804E`）。见[源码映射](UPSTREAM_MAPPING.md#2026-12-20-上游大气散射倍率srgb-天体纹理与午夜水面合成修复)与[实机基准](BENCHMARKS.md#2026-12-20-夜间水面纯黑月亮巨型蓝晕与清晨暗云修复)。

2026-12-20 承接 Codex 对 `2a755b0` 的独立复核并完成全套修复与 DH 开/关双轮实机验收：修复 `SkyCelestials` 顶点步长（36→64 字节 `HardcodedVertex.writeTo`，月旁红蓝三角全分档归零）、`OvercastDome` 纹理场景归属与释放顺序（消除首次降雨 `Texture is outside this scene` 崩溃）、`rain_refraction.fsh` / `TerrainComposite` 原生天空与 DH 远山合成颜色取样（消除雨天 DH 远山黑白竖条纹 `393 → 0`），以及 `DirectFrameProof` / `TerrainComposite` 仅比对可见 `.rgb` 通道（修复 DH Pass 1 清零天空 alpha 导致夜空回退到宿主天空，DH 开启下月亮/星空/夜云与 DH 关闭逐像素一致）。`319/319` JVM 单测、`RenderOwnershipProbe`、`NightCutoutProbe`（224/224）及自定义预设 DH 开/关两轮实机（Native / DLSS Q / DLSS P 月亮、小雨/大雨/雷暴/降雪、洞穴/水下/出水）全部通过。干净发布包 `rtxremixgtnh-0.1.0-alpha.1-20261220-6.jar`（`1,135,886` bytes，零 QA 类，SHA-256 `28649A6E054285B0CBD18F10D2612445E944311E68987090303F44F60874D6CE`）。见[源码映射](UPSTREAM_MAPPING.md#2026-12-20-天体顶点阴云归属与-dh-雨雪夜空修复)与[实机基准](BENCHMARKS.md#2026-12-20-复核修复月旁红蓝三角雨天崩溃dh-远山雨滴条纹与-dh-夜空一致性)。

2026-12-20 在独立分支 `gemini/upstream-sky-full-parity` 完成与 NVIDIA 1.21.1（`bf4d8711`）的全量天空、光照、时段/天气/洞穴配置层及 Runtime `2555bbc3`（C API `0.19.0`）整合对齐：合入双独立日月平行光与 1:1 太阳/天空散射光比（`30.0` 日光、`0.06` 月光、Mie `0.9`、`evMin=-2.5`、`shadows=1.4`）、3D 太阳/8 相月亮/1,500 颗星空光追网格、雨天 HDR 阴天穹顶、原生 RTX 天空输出（保留 DH/实体/手部与自定义维度兼容）及 10 个官方 `minecraft-logic/confs` 动态配置层。315/315 JVM 单测、RTX 5070 离屏 `RenderOwnershipProbe` 与 `NightCutoutProbe`（224/224）全项通过；RTX 5070 隔离实机（Runtime `2555bbc3`）完成 288 帧昼间、400 帧夜间 16 模式与 11 步全功能回归。干净发布包 `rtxremixgtnh-0.1.0-alpha.1-20261220-5.jar`（零 QA 类，SHA-256 `ED093AD5B4B6706379ED9035B03DBD93AF87F2F23C11C7EC0402227249B04E00`）。见[源码映射](UPSTREAM_MAPPING.md#上游-1211-全量天空光照时段配置层与-2555bbc3-对齐2026-12-20)与[实机基准](BENCHMARKS.md#2026-12-20-上游-1211-全量天空光照与-2555bbc3-实机对照)。

2026-12-20 按 NVIDIA 上游 1.21.1 `SkyRenderer`（`bf4d8711`）重构天空穹顶与高空环境光，消除 DLSS 下昼间方块与天空交界白边，并同步合入 Codex 的昼间镂空双面修复（`removeIdenticalQuads`）。将 `skyDome` 恢复为自然 `1.0` 曝光，异步读回上半球大气均值驱动黄昏/夜间高空矩形环境光 `SKY_AMBIENT`（昼间遵循高版本 `0.0` 避免水面镜面反白，夜间默认 `2.5×` 并受 `SKY_FILL` 缩放）。300/300 JVM 单测、RTX 5070 离屏 `RenderOwnershipProbe` 与 `NightCutoutProbe`（224/224）全部通过；隔离实机昼间轮廓亮边像素下降 `75%–78%`、水面与地面亮度 1:1 一致、夜间 16 模式树冠蓝边归零且死黑下降 `33%`。发布包 `rtxremixgtnh-0.1.0-alpha.1-20261220-4.jar`（零 QA 类，SHA-256 `C6381F40FB3435566995ECDF5EBC8FF2F52E8A10CC242F9B033F5EB6EC13EF97`）。见[源码映射](UPSTREAM_MAPPING.md#上游-10-天空穹顶与高空矩形环境光2026-12-20)与[实机基准](BENCHMARKS.md#2026-12-20-上游-10-天空穹顶与高空矩形环境光)。

2026-12-19 完成 RTX Remix 底层 Runtime 升级至 NVIDIA `bf4d8711` / `minecraft-rtx2-2555bbc3-win64-release` / C API `0.19.0`（分支 `gemini/runtime-2555bbc3`，基线 `da7ebb24`）。同步上游 `bf4d871` 的原生桥源码与 Java 绑定（`TextureFormat` 对齐 `VkFormat`、`StructType` 升级至 `0.19.0`），新增可复现桥构建脚本 `tools/Build-RemixBridge.ps1`、双 profile 安装与原子回滚脚本 `tools/Stage-RemixRuntime.ps1` 及加载前 ABI 防混载校验 `RuntimeCompatibility`。**升级与功能验收通过**：307/307 JVM 单测、RTX 5070 离屏探针（`RenderOwnershipProbe` 全过、`NightCutoutProbe` 224/224）、独立原生 GPU 纹理读回冒烟、隔离 GTNH 11 项功能回归与真实 B→A 回滚冷启动全部通过；`TranslucentRuntimeCapabilities.PINNED_0_19_0` 仍无粗糙透射（`roughTransmission=false`）。**画质与性能 A/B 实测结论（与升级成功分开判定）**：在相同 GTNH 合成策略下，`2555bbc3` **未改善**午夜叶隙蓝白边与白天静止远树/工业框架闪烁（仅横移工业框架遮挡恢复 `|Δ²Y|>60` 在 DLSS Quality 下降 10.9%），且 4 轮 A/B/B/A 720p 稳态 P50 帧时间较 `a00da12a` 高约 +4.7%～+8.9%（+0.27～+0.77 ms，显存峰值持平约 7.24 GiB）；因此**暂不建议直接替换 Test**，保留在开发分支待 Codex 审查。详见 [实机 A/B 对照](BENCHMARKS.md#2026-12-19-rtx-remix-runtime-2555bbc3-与-a00da12a-实机-ab-对照)、[兼容性记录](COMPATIBILITY.md#rtx-remix-runtime-2555bbc3--c-api-0190-兼容性与回滚验证) 与 [交接记录](GEMINI_HANDOFF.md)。

2026-12-15 用 GTNH 2.9.3 的三项渲染依赖完成构建与隔离实例验证。夜间降分辨率追踪在合成时校正混入镂空轮廓的照明穹顶颜色。283 项 JVM 测试和 RTX 5070 离屏回归通过。见[夜间镂空对照](BENCHMARKS.md#夜间镂空对照)。完整 2.9.3 及实际基地仍待验证。

2026-12-13 [陆地分界复查](BENCHMARKS.md#陆地分界复查)。调整近远景陆地亮度过渡与网格预算，277 项测试及离屏验证通过。

2026-12-13 [DH 分层过渡对照](BENCHMARKS.md#分层过渡对照)。参照 Complementary Unbound r5.9 + EuphoriaPatches 1.10.0，为 Forge17 preview8 接入独立远景颜色、深度、材质光照与水面过渡。保留可验证的光追命中，补充光栅远景的短距离阴影。275 项 JVM 测试和 RTX 5070 离屏验证通过。独立实例雪山白天对照的变化集中在树冠和坡面，远处仍有局部缺块。用户存档和移动中效果待验证。

2026-12-12 [GPU 批次回退与 LV 打粉机](BENCHMARKS.md#gpu-条件绘制与-lv-打粉机)已完成隔离实机验证。运行路径不再阻塞读取实体查询。272 项 JVM 测试和 RTX 5070 离屏测试通过。正午注入失败后对象可见。未确认基地、多方块机器、运行中机器或性能收益。

2026-12-12 猪与单箱子 Pass 0 直出实验通过原生实机首次验证。270 项 JVM 测试和离屏测试通过。Angelica 2.2.43 不支持返回 int 的 glGetQueryObjectui 重定向，改用 glGetQueryObjecti。查询等待开销较高，实验默认关闭。

2026-12-12 [可见性与纹理](BENCHMARKS.md#可见性与纹理)实机对照完成。最初两帧箱子未列入区段，猪出现一帧纹理冷启动。269 项 JVM 测试与 RTX 5070 离屏测试通过。Pass 0 尚须验证全部可见对象、冷启动回退及重复绘制抑制。

2026-12-12 [实体提前采集对照](BENCHMARKS.md#提前采集对照)完成第一轮。267 项 JVM 测试与 RTX 5070 离屏测试通过。移动猪与单箱子在原生和 DLSS 下已观察到的回调均匹配，箱子初期有两帧缺少回调。后续先验证可见集合与材质，再考虑更改直出条件。

2026-12-12 修正机器场景强制降级为部分覆盖的问题。加入夜间远墙内部漏采及区段交界回归，保留待更新前景保护。普通日志间隔至少 30 秒记录未完成覆盖的原因和距离。

2026-12-12 处理 DLSS 机器特效后方区块切换及远处平台白边。265 项 JVM 测试和 RTX 5070 离屏测试通过。用户原场景的新版复测和帧率对照尚未完成。

2026-12-12 修复直出回退及远处区段更新使已覆盖背景换色的问题。原生分辨率的 GPU 测试交替绘制 32 帧叠层，背景颜色保持不变。实际机器场景待复测。

2026-12-12 修复午夜提前直出用照明天空盒覆盖叶缝及地平线的问题。保留昼间行为、原有雾密度和 GPU 条件回退。263 项 JVM 测试及 RTX 5070 离屏测试通过。[验证范围](COMPATIBILITY.md#夜空与叶缝)

2026-12-12 修复转动视角时局部区块更新导致的原版水下蓝色叠层闪烁。实机 900 帧内叠层切换从 84 次降至 0 次。水下保留 Angelica 遮挡深度，省去可替代的颜色绘制。[实测](BENCHMARKS.md#水下转向与区块更新)

2026-12-12 Native Present 分段计时完成。720p、1440p 对照中，主线程派发和返回耗时较小，保留上游同步选项。下一步需用 GPU 时间线核对原生等待期间的工作。[数据](BENCHMARKS.md#2026-12-12-native-present-分段计时)

2026-12-12 独立水面与箱子合成各省去一次全屏颜色复制。已验证离屏像素和实机玻璃回退。下一步分离 Native Present 的主线程调度和原生调用时间。[测试记录](BENCHMARKS.md#2026-12-12-独立箱子和水面合成)

2026-12-11 普通水面接入 NVIDIA 默认光学参数和发行配套法线图。首次加入 RTX 相机水介质和水下体积配置层。原版水线判断复用 1.7.10 液体角点高度，保留混合路径及宿主叠层回退。独立源码复核、发布构建和 252 项 JVM 测试通过，实际入水、出水和折射待实机。 [源码映射](UPSTREAM_MAPPING.md#nvidia-水面与水下介质移植) · [验收记录](COMPATIBILITY.md#高版本水面与水下介质)

2026-12-11 完成 Angelica Pass 0 混合场景的源码审计，记录原版水、染色玻璃、无色玻璃和原版箱子的早期排除条件、终帧绘制顺序及实机验收指标。两组核心 JVM 测试共 30 项通过。 [验收清单](COMPATIBILITY.md#angelica-pass-0-混合场景回退验收)

2026-12-11 RTX 3060 Laptop 上完成 Angelica 早期 Pass 0 的纯不透明场景验证。Vulkan Native Present 的颜色和主深度同为 1280×720，共提交 36 个早期候选，三个角度各抽查一帧且 GPU 判定均通过。近处石墙遮挡与阴影正常，远处细紫纹待定位。混合场景回退、实际性能和 RTX 5070 验收待完成。 [实机记录](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

2026-12-11 对照 NVIDIA 的 `TextureOverlay`、`DepthSeeder` 和 Native Present 审计 Angelica Pass 0 的准入与回退。当前早期直出省去地形预览、后置绘制前检查点和终帧合成输入三组颜色与深度快照。实体、透明层及最终呈现的剩余依赖已记录，未修改渲染代码。 [源码审计](UPSTREAM_MAPPING.md#pass-0-资格条件与全屏复制审计)

2026-12-11 GTNH 2.9.0 测试图出现昼夜植被亮边。日志显示 DLSS Quality 下未进入 Pass 0 直出，开启直出实验却使宿主恢复了已覆盖地形的颜色绘制。按帧校验原生尺寸，恢复低分辨率下既有地形深度和 RTX 颜色归属，保留共享图像的 GPU Alpha 校验。发布构建与 251 项 JVM 用例通过，GPU 夹具待运行。用户实机复测确认大片亮边已消退，清晨斜视坡面的零星接缝亮线待定位。 [源码映射](UPSTREAM_MAPPING.md#angelica-直出实验在低分辨率下的颜色归属) · [复测记录](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

2026-12-11 移除整帧直出的逐帧统计读回，GPU 继续选择当帧直出或混合回退。加入默认关闭的 Angelica Pass 0 提前接管实验，在已完整覆盖的纯不透明场景先提供 RTX 颜色和深度，GPU 条件执行宿主回退。发布构建、JVM 测试和离线着色器编译通过，游戏内画面与性能待测。 [源码映射](UPSTREAM_MAPPING.md#angelica-pass-0-提前交付颜色和深度)

2026-12-10 整帧 RTX 直出实验接入 Angelica 和 Vulkan Native Present。当帧通过场景覆盖、宿主快照及 RTX 输出三项检查后，直接输出 RTX 颜色和深度。实验默认关闭，宿主绘制仍可服务回退。下一阶段先实机验证，再扩大到实体和透明层。 [源码映射](UPSTREAM_MAPPING.md#整帧-rtx-颜色与深度直出的第一轮实验)

2026-12-10 箱子和实体深度遮罩沿用 Angelica 实例化提交方式，合并同网格的重复绘制，覆盖静止缓存失效后的移动机位。RTX 3060 离屏样例将 70 次绘制减少至 5 次，深度逐像素相同。已保留现有遮挡和回退，待实机确认收益。 [源码映射](UPSTREAM_MAPPING.md#箱子和实体深度遮罩的实例化提交)

2026-12-10 在 `a05ad71` 的优化基础上，合成阶段的地形提交复用当次已校验的帧缓冲目标，Angelica 箱子与实体可在网格、变换和输出尺寸一致时复用离屏深度遮罩。加入默认关闭的 RTX 原生分辨率深度回填实验，仅作用于终帧合成内已确认为 RTX 的不透明像素。离线构建、251 项 JVM 测试与 RTX 3060 OpenGL 4.5 离屏探针通过。RTX 5070 游戏画面、帧时间 A/B，以及整帧直出与宿主深度重绘移除待完成。 [源码映射](UPSTREAM_MAPPING.md#终帧-rtx-深度回填与宿主遮罩复用)

2026-12-05 AE2 复审修订将共面处理限定在已识别的模组贴图和驱动器灯面。终端亮灯读取客户端部件状态，Angelica 单独读取 AE2 资源包的 LabPBR 发光数据。发布构建、207 项 JVM 单测和 RTX 5070 离屏探针通过。独立的 Angelica Compact 实机验证了线缆近景、重载后的展台恢复以及终端的通电、断电和复电。 [源码映射](UPSTREAM_MAPPING.md#ae2-复审修订)

2026-12-05 修复 AE2 智能线缆与致密线缆中间通道消失及 AE2 发光贴图缺失问题。默认地形管线对 `Layer.CUTOUT` 共面叠层按外法线做微距分离，避免 `PartCableSmart`、`PartDenseCable`、各类终端/监视器及空间塔在 RTX BVH 中共面丢面；同时将不透明底面上的 AE2 状态/控制器灯层接入原生 `Layer.DECAL`，并为预着色/黑底通道灯接入图集发光掩码（保留资源包 LabPBR `_s` 优先）、为纯白顶点染色屏灯按实际顶点色拆分 `emissiveColorConstant` 自发光材质（未通电暗顶点保持不发光）。发布构建、206 项离线 JVM 测试（主模块 125，Renderer Core 81）与 RTX 5070 OpenGL 4.5 离屏探针全部通过；RTX 5070 实机（Angelica 2.2.43 Compact 原生、`captureAe2=false`）同机位前后对照与 `F3+T` 重载确认线缆通道和终端/控制器/空间塔发光完整恢复，深度匹配率从 `78.52%～96.78%` 提升至 `99.85%～99.92%`。 [源码映射](UPSTREAM_MAPPING.md#ae2-共面镂空叠层与发光贴图)

2026-12-04 匠魂染色连接玻璃板接入原生 RTX 透射并保留端盖和连接纹理。Chisel 的五款染色玻璃保留原染色与贴图，分别调整透光和表面反光。 [源码映射](UPSTREAM_MAPPING.md#匠魂染色连接板与-chisel-同色玻璃表面)

2026-12-04 接入 GalaxySpace 染色未来玻璃与匠魂染色连接玻璃。各染色的透射色来自原图集，漫反射表层保留原纹路、透明度与连接边框，法线细节提供轻微磨砂效果。发布构建、209 项 JVM 测试与 OpenGL 离屏探针通过。RTX 5070 与 Angelica Compact 在淡蓝和淡灰玻璃的同机位、跨区块拼接和资源重载中通过实机检查。 [源码映射](UPSTREAM_MAPPING.md#未来玻璃与匠魂染色玻璃) · [实机记录](COMPATIBILITY.md#未来玻璃与匠魂染色玻璃)

2026-12-04 校正 Extra Utilities 光屏材质的颜色编码，恢复灰色和深绿色的表面亮度。萤石亮斑按上游默认强度发光，给石底保留较低亮度，在全亮和近黑的两版之间调整。207 项 JVM 测试通过；RTX 5070、Angelica Compact 的夜间同机位对照与资源重载通过。 [灯具记录](LIGHT_SOURCES.md#rtx-5070-对照)

2026-12-04 为 Extra Utilities 光屏及其 Forge Microblocks 切割件添加随外露面尺寸变化的 RTX 矩形灯。原版萤石保留矩形照明，表面沿原纹理增加自发光。发布构建、206 项 JVM 和 RTX 5070 离屏探针通过。同机位 Angelica Compact 实机复核整块灰光屏、原版萤石、绿色半高光屏与黑色对照，资源重载前后各亮灯的 5 个外露面和黑色件的 0 个光源一致。 [源码映射](UPSTREAM_MAPPING.md#光屏切割件与萤石表面发光) · [实机记录](LIGHT_SOURCES.md#rtx-5070-对照)

2026-12-04 将原版萤石的 RTX 照明从球灯换成朝外的矩形面光源，复用区块收集、图集颜色与常规灯光预算。六面无遮挡时的标称总功率按旧球灯标定。发布构建、204 项 JVM 测试和 RTX 3060 Laptop 的离屏原生矩形灯创建及销毁通过。游戏内阴影待对照。 [源码映射](UPSTREAM_MAPPING.md#原版萤石矩形灯)

2026-12-04 用户报告紧贴染色玻璃的白色光屏消失，隔一格时可见但颜色接近白。继续使用 Runtime 原生体积透射，按染色给方块和玻璃板提交来自当前图集的线性吸收常量。Extra Utilities 光屏与实心染色玻璃的共面边界使用既有介质分离。发布构建、203 项 JVM 测试和 OpenGL 离屏合成通过。RTX 3060 Laptop 实机确认紧贴红蓝玻璃的光屏重新可见，留空的红蓝光屏也得到对应染色。日光和墙面反弹光待单独复验。 [源码映射](UPSTREAM_MAPPING.md#染色玻璃体积吸收与光屏接触) · [实机记录](COMPATIBILITY.md#染色玻璃与白色光屏)

2026-12-04 用户对照同款小机器在不同位置的缺面。测试存档中输入总线旁为 UV 电路组装机。原版 GregTech 机壳为全不透明贴图，普通面板和发光面板共面叠在机壳上，Angelica 可将机壳和叠层分到不同网格。RTX 现将已知 GregTech 单方块机器的面板和发光图块交给现有静态贴花路径，保留独立机壳和发光取样。新增回归重现旧版不分流，并验证三种顶点格式中的跨批次机壳、顶部、正面和发光顺序。发布构建、200 项 JVM 测试和 OpenGL 4.5 离屏合成通过。游戏画面待原机位复验。 [源码映射](UPSTREAM_MAPPING.md#gregtech-单方块机器面板与发光贴花)

2026-12-04 用户在 GTNH 2.9.0 测试档对照确认 LV 输入总线和高级 ME 输入总线的正面叠层仍缺失。Forge 和 Celeritas 都会把 `gt.blockmachines` 分到 `MACHINE`，上一版贴花筛选遗漏该层。现让匹配到同向共面底图的已识别叠层进入原生贴花，并识别高级 ME 输入总线的闲置和工作贴图。新增回归从 Celeritas 实际机器分类入口验证两种布局，也覆盖 Forge 机器层。发布构建、199 项 JVM 测试和 OpenGL 4.5 离屏合成通过。游戏画面待原机位复验。 [兼容记录](COMPATIBILITY.md#gregtech-输入输出总线前面板贴花)

2026-12-04 将 GregTech 输入/输出总线与仓室的共面管道口、色环及输入/输出标识（`OVERLAY_PIPE*`、`*_SIGN`）按真实图集 RGBA Alpha 接入原生 `DECAL_STATIC` 静态贴花通道，修复 Angelica 下机壳 `SOLID` 与 `OVERLAY_PIPE_IN` `CUTOUT` 共面竞争导致黑色方形输入口消失的问题，同时保持现有草边、矿斑、加热线圈、`_glow` 指示灯、其他机器 Alpha 语义及 Forge `Layer.MACHINE` 路径不变。198 项离线 JVM 测试通过（主模块 117，Renderer Core 81），普通/染色输入总线与输出总线的 Forge 及 Angelica 同机位切换对照待 RTX 5070 实机验收。 [源码映射](UPSTREAM_MAPPING.md#gregtech-输入输出总线与仓室面板静态贴花bc原生贴花扩展) · [验收清单](COMPATIBILITY.md#gregtech-输入输出总线前面板贴花)

2026-12-04 解除 BuildCraft 原油直接接触原版水时的整块回退，按上游 `BlockQuadEmitter#emitFluidQuads` 流体身份规则新增 `WaterOilContactFaces` 在 Forge 与 Angelica/Celeritas 两条路径为相接的原版水补齐朝外边界，结合 1.7.10 角点高度与 `TranslucentMediaBoundary` 分离间隙形成彼此闭合、无重叠的油水 RTX 体积，同时在禁水、关闭来源校验、网格过期或邻格变更时保持安全回退。196 项离线 JVM 测试通过（主模块 115，Renderer Core 81），油水接触画面待 RTX 5070 实机验收。 [源码映射](UPSTREAM_MAPPING.md#buildcraft-原油与原版水直接接触b流体身份边界闭合) · [验收清单](COMPATIBILITY.md#buildcraft-原油实验)

2026-12-04 调优 BuildCraft 原油默认光学外观（`gtnh:buildcraft_oil`）：在固定 C API 0.16.1 下将默认 IOR 提高到 1.55、透射色压低至 `0.02/0.016/0.012`、测量距离缩至 `0.12` 方块，并保持平坦几何法线以呈现低穿透漆黑体色与清晰的环境/灯具菲涅尔反射，同时保留 Minecraft 流体几何、用户配置覆写及水与玻璃既有默认参数。187 项离线 JVM 测试通过（主模块 106，Renderer Core 81），实机浅油/深油/上方白灯/直视与掠视角分项验收待 RTX 5070。 [源码映射](UPSTREAM_MAPPING.md#buildcraft-原油光学外观b固定-c-api-0161-介质调优) · [验收清单](COMPATIBILITY.md#buildcraft-原油实验)

2026-12-04 Angelica 转头时按区块保留已就绪地形的 RTX 颜色，解决相邻区块未就绪导致树冠大片闪白的问题。发布构建、185 项 JVM 测试及 RTX 5070 离屏探针通过。主世界河岸存档副本的两帧树冠对照中，合成新增亮像素从 6,709 和 2,234 降至 35 和 72。 [源码映射](UPSTREAM_MAPPING.md#angelica-部分区块就绪时的地形颜色) · [实机对照](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

2026-12-03 将 GregTech 矿斑从共面地形几何分离到原生贴花，保留不透明岩石底面。Angelica Compact 和 DLSS Performance 下用下界 Soapstone 矿石存档副本复测，远处矿石岩石底面恢复，灰白宿主 Pass 1 叠层待处理。证据在 `.local/physical-edge/ore-distance-before-verified/`、`.local/physical-edge/ore-decal-host-overlay-check/`。JVM 测试、发布构建及 RTX 5070 离屏探针通过。 [源码映射](UPSTREAM_MAPPING.md#gregtech-矿斑静态贴花)

2026-12-03 补齐主世界镂空边缘在宿主未写深度时的 RTX 颜色归属。完整覆盖时沿用 RTX 已命中的表面颜色，两边均未命中时保留宿主天空。184 项 JVM 测试、发布构建与离屏探针通过。RTX 5070 主世界河岸同机位抓帧的树冠新增亮像素从 1,840 个降到 10 个。 [源码映射](UPSTREAM_MAPPING.md#原版天空与-rtx-镂空边缘) · [实机对照](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

2026-12-03 已覆盖的 Angelica 不透明和镂空地形按上游策略直接使用 RTX 颜色。旧版仍保留宿主深度和画面叠层，水与玻璃先完成各自的可见性判断。发布构建、184 项 JVM 测试及 RTX 5070 离屏探针通过。 [源码映射](UPSTREAM_MAPPING.md#已覆盖的-angelica-地形直接输出-rtx-颜色) · [游戏验收](COMPATIBILITY.md#angelica-地形直接输出-rtx-颜色)

2026-12-03 修复倒入 BuildCraft 原油后原油和染色玻璃一起回退的回归。原油剔除反向重复面时同步收紧顶点缓冲区的长度，符合公共网格上传器要求。新增断言用 Forge、Compact 和 Vanilla-like 的编码覆盖实际上传的长度契约。 [兼容记录](COMPATIBILITY.md#buildcraft-原油实验)

2026-12-03 接入 BuildCraft 7.1.65 世界原油。Forge 和 Angelica 共用 Remix 原生体积材质。保留静止和流动几何，去掉宿主反向重复面。验证网格来源、邻区修改及未知图块回退。发布构建、184 项 JVM 测试和 OpenGL 离屏合成回归通过。游戏内原油折射与遮挡待 RTX 5070 验收。 [上游映射](UPSTREAM_MAPPING.md#buildcraft-原油体积b旧版流体适配) · [开启与验收](COMPATIBILITY.md#buildcraft-原油实验)

2026-12-03 修复 BartWorks `BW_ExtraGlass@2` 在 Angelica 下的浅灰面。确认宿主裁掉全透明像素时，原生玻璃仍可凭已覆盖的几何和遮挡状态输出 RTX 颜色。RTX 5070 Compact、DLSS Performance 同机位复验恢复正面及顶面透视。173 项 JVM 测试、发布构建和离屏探针通过。 [实机验收](COMPATIBILITY.md#angelica-透明层仅写深度) · [源码映射](UPSTREAM_MAPPING.md#pass-1-工业玻璃的全透明像素)

2026-12-03 仅深度透明层复用绘制前的颜色快照，每帧省去一份全分辨率颜色复制。173 项 JVM 测试、发布构建和 RTX 5070 离屏探针通过。RTX 5070 补齐 Vanilla-like 原生分辨率回归，并在 Compact 同机位核对工业玻璃。BartWorks 透明强化硼硅玻璃在实验开关两侧均有浅灰面，合成前的 RTX 画面仍可透视。 [实机验收](COMPATIBILITY.md#angelica-透明层仅写深度) · [源码映射](UPSTREAM_MAPPING.md#仅深度透明层复用颜色快照)

2026-12-03 将 Angelica 透明层的颜色归属交由 `renderer-core` 判断。当前层的全部网格、版本和水或玻璃材料都已确认时，Angelica 只写深度，RTX 输出颜色。173 项 JVM 测试、发布构建和 OpenGL 离屏回归通过。RTX 5070 Compact、DLSS Performance 的同机位实测确认水、玻璃、冰及前景遮挡，并在资源重载后恢复。新路径为显式实验，范围与剩余回归见兼容记录。 [实机验收](COMPATIBILITY.md#angelica-透明层仅写深度) · [源码映射](UPSTREAM_MAPPING.md#angelica-透明层的颜色归属)

2026-12-03 复审 Gemini 植被修复 `5559e26` 与 `cf5ae27`。用低分辨率探针复现水面和玻璃误用前景颜色，收紧相邻 RTX 光线取色。草保留 1.7.10 原始正反面，Angelica 已覆盖地形继续由 RTX 输出颜色。173 项 JVM 测试、发布构建和 RTX 5070 OpenGL 探针通过。独立 GTNH 2.9.0 存档用 Angelica 2.2.43 Compact、1280×720，分别以原生和 DLSS Performance（深度 640×360）复测草正反面、水和玻璃、箱子与石墙遮挡、转头和资源重载。两个实机流程均正常结束，近景树叶仍可见少量亮点。Forge 实机及 Angelica Vanilla-like 远景实心树叶切换待回归。 [源码映射](UPSTREAM_MAPPING.md#低分辨率深度下的透明边缘取色)

2026-12-03 公共渲染核心在安装区块网格前检查快照是否仍有效。上传过程中同一位置收到更新快照时，释放旧结果并发布新版。新增回归先在旧逻辑复现，覆盖网格、深度缓存和最终区块接管状态。 [源码映射](UPSTREAM_MAPPING.md#区块网格发布校验)

2026-12-02 Angelica OpenGL 主场景的地形颜色交由 RTX。区块未齐时保留背景，宿主深度仍供透明物和叠层使用。同步 Forge 的 Extra Utilities 面发光材质、Chisel 留边发光和 ProjectRed 的罩面细节与矩形光源。173 项 JVM 测试、发布构建和 RTX 5070 离屏颜色归属回归通过。GTNH 2.9.0 与 Angelica 2.2.43 Compact、DLSS Performance 的固定机位录像显示开启和重载时缺失地形短暂留空后补齐。实机检查了水和玻璃、Chisel 黑边与红色照明、ProjectRed 罩面和亮灭对照。Extra Utilities 的同步本轮未实机对照。 [源码映射](UPSTREAM_MAPPING.md#angelica-主场景的地形颜色与面光) · [灯具行为](LIGHT_SOURCES.md)

2026-12-02 校准原版实心染色玻璃的原生透射距离，修复红蓝玻璃正面偏黑。RTX 5070 Compact 同机位对照可见玻璃后的彩色格子。 [游戏验收](COMPATIBILITY.md#实心染色玻璃透射) · [源码映射](UPSTREAM_MAPPING.md#1710-实心染色玻璃的透射)

2026-12-02 修复 GTNH 2.9.0 测试版的 Angelica 方块云重叠、Forge 天空光修复缺失及半分辨率 RTX 深度造成的贴墙黑条。完成 RTX 3060 游戏对照和离屏回归。 [验收记录](COMPATIBILITY.md#天空和掠射角黑边-dlss) · [源码映射](UPSTREAM_MAPPING.md#天空光与宿主深度边缘回归)

2026-12-02 将原版草方块侧面接到 NVIDIA 原生静态贴花，按图块和共面几何匹配底图，在 RTX 3060 上通过同机位白边复测。 [游戏验收](COMPATIBILITY.md#草方块侧面草边) · [源码映射](UPSTREAM_MAPPING.md#草方块侧面静态贴花)

2026-12-11 在 RTX 5070 上完成 1280×720、早期 Pass 0 的独立石头 mipmap 对照。独立纹理可上传并随资源重载恢复。当前场景的远处红线经原生深度与宿主射线对齐，确认对应 GregTech 红色花岗岩。原 RTX 3060 Laptop 机位的紫纹待复现，隔离由显式开关启用。 [实机记录](COMPATIBILITY.md#远景石头-mipmap-隔离实验)

## 接手清单

实机验收从 `codex/renderer-next` 的 `532058c` 开始。地形核心迁移构建 `1eac06b` 已通过 Gradle 构建和 59 项 JVM 测试，实机证据见[兼容矩阵](COMPATIBILITY.md#地形接入-renderer-core-后的验证)。旧版对照使用 `codex/gtnh-rtx-remix` 的 `27d4b27`。两个版本的模组 JAR 文件名相同，按提交分别保存和安装。

### RTX 5070 实机验收与基准（排在当前架构阶段之后）

- [x] 拉取 `codex/renderer-next`，使用 [README 的构建和安装流程](README.md#构建) 准备 A、B 两个构建。使用 Windows 上的 GTNH 2.9.0 测试实例和存档副本。Windows 原生 Runtime、JNI 和 Java facade 使用 [架构文档中的固定版本](ARCHITECTURE.md#渲染架构与上游版本)。
- [ ] 按 [基准流程](BENCHMARKS.md) 先跑 A 再跑 B。Forge 和 Angelica/Celeritas 分组比较。A 启用 RTX 并使用旧版提交，B 同时开启 `-Drtxremix.gtnh.retainedTerrain=true` 和 `-Drtxremix.gtnh.asyncTerrain=true`。组内固定配置、场景和相机路线，关闭帧生成，并保持 Celeritas 水面、Angelica 箱子和持久箱子实验关闭。跑静止地形、快速移动和工业基地，保存帧时间、CPU/GPU 耗时、显存、截图和 `/rtxremix status`。记录画面覆盖差异，覆盖一致时再比较性能。
- [x] Forge、Celeritas Compact 和 Vanilla-like 都在实机显示 `ray-traced terrain visible` 与 `retained terrain`。验证区块重建、资源重载入口、移动和传送后区块恢复、跨维度、退回标题与重新进档。记录队列和标题时的场景清理状态，截图见兼容矩阵。
- [ ] 连续录像核对资源重载和切换时的宿主画面。压测到过载延迟捕获出现，验证该队列在原地回落和对应区块恢复光追覆盖。当前三轮的过载延迟捕获在采样点均为 0。
- [x] 完成 Forge 持久箱子、Angelica 普通和缓存 TESR、Angelica 缓存 TESR 叠加持久箱子的实机对照。验证单箱、双箱和末影箱的开合和拆除，并在持久路径复测原点、前景遮挡、贴图重载、维度切换及水晶箱陈列物。完成 Celeritas Compact 与 Vanilla-like 的静水、阶梯水、群系与区块边界及透明遮挡实测。截图、日志和玻璃覆盖与岸边的回退情况见 [兼容矩阵](COMPATIBILITY.md#可选箱子与-celeritas-水面)。
- [ ] 分别验证默认 OpenGL 输出和可选的 `-Drtxremix.gtnh.nativePresent=true`。检查缩放、窗口和无边框切换、最小化恢复、RTX 开关和重新进入世界。验证 Vulkan 通路的 DLSS、Ray Reconstruction 和硬件支持的帧生成档位，帧生成结果单独记录。
- [ ] 将运行结果写回 [BENCHMARKS.md](BENCHMARKS.md) 和 [COMPATIBILITY.md](COMPATIBILITY.md)。失败项记录提交、后端、JVM 开关、实际分辨率、复现步骤、日志和截图。可在 B 构建上逐个移除地形实验参数并重启，对照持久与逐帧提交、异步与同步转换。合成和呈现异常再与 A、默认 OpenGL 和相应的单项实验对照。

### 当前实现顺序

- [ ] **原生物理透明。** 先完成普通及染色玻璃、玻璃板与水的同帧渲染，再扩展冰、工业玻璃和流体。验证多层透射、玻璃边框、跨区块连接和宿主回退后，逐步减少已覆盖的原版透明颜色绘制。RTX 5070 游戏实测待完成。
- [x] **完成公共核心初步迁移。** 独立构建、场景和帧调度、区块驻留、共享网格、材质、纹理和相机已接入。后续核心改动服务于场景捕获与主渲染实验。
- [ ] **扩展通用场景捕获。** 已接入 Forge 与 Angelica 的通用 `ModelRenderer` 部件、实体/TESR 的纹理四边形及三角形，以及同帧实验的标准 Alpha 混合。Forge 和 Angelica OpenGL 同帧路径已接入第二轮的可采集部件。Angelica OpenGL 已接入标准材质的缓存 TESR 网格。继续覆盖玩家装备、掉落物、TESR 自定义绘制、机器和第一人称。RTX 5070 游戏实测待完成，需核对材质、模型变换、深度、帧阶段及对象生命周期。
- [ ] **统一 RTX 主场景。** `-Drtxremix.gtnh.primaryScene=true` 在 Forge 和 Angelica/Celeritas OpenGL 汇合同帧地形、实体、TESR 和物理透明，通过一次 RTX 提交为匹配的地形像素输出最终颜色。宿主先提供早期叠层的底图和深度。继续验证整层接管与晚期失败回退，再扩大手持物、掉落物、装备、GregTech/AE2 模型和透明材质的覆盖。按 OpenGL 和 Vulkan 分别检查 GUI、HUD 与特殊效果。
- [ ] **恢复并扩展 GTNH 覆盖。** 核对两个后端的 PBR、动态贴图、天空和昼夜光照、云与云影、雾、植被、曝光设置和水面。补齐 GregTech 机器、多方块结构、AE2 设备和线缆、管道、透明玻璃、模组流体、动态发光、特殊维度和自定义 OpenGL。优先复用几何捕获、材质解析与提交规则。等新路径可覆盖对应对象并通过遮挡对照，再考虑减少原版颜色绘制。
- [ ] **对齐场景数据和画质。** 检查法线和切线、UV、材质、自发光、相机和模型变换、深度、透明度及动态对象的时域数据。用近似原版场景对照 NVIDIA 高版本，记录版本和场景差异，核对间接光照、阴影、反射和折射、水下、植被及 Ray Reconstruction 的时域稳定性。随后完善 GTNH 工业 PBR 材质。
- [ ] **按 profiling 优化并准备发布。** 主要功能迁移后先记录 C，再根据 CPU/GPU 和帧时间剖析优化 D。关注区块准备与上传、动态实例及光源、资源复用和显存、GL/Vulkan 同步与复制、移动或传送卡顿。按相同画质和覆盖复测 A/B/C/D，完成 Forge、Angelica/Celeritas、OpenGL 和 Vulkan 回归，记录实测证据、安装方式和回退方式。每个可独立验证的改动单独提交并推送。

### 下一轮并行开发

- 先在 RTX 5070 验证 Chisel 和云层修复。补跑 Angelica Vanilla-like 的跨区块 CTM、反射和资源重载。在 Compact 与 Vanilla-like 对照 RTX 开关及体积云开关。
- 透明地形继续以同一场景验证玻璃边框、额外覆盖层和水面。用快速更换方块和元数据验收 Gemini 的 Pass 1 网格版本校验，再决定合入范围。BartWorks 和 IC2 已接入，GregTech 工业玻璃继续以 `RenderOverlay` 增删、同面重复和 `meta 6` 格栅为验收对照。 [透明版本实验](https://github.com/Alivn-chao/rtx-remix-gtnh/commit/36f074eb51aa1f84c3ede1232e6b96502236ceba) · [工业玻璃交接](GEMINI_HANDOFF.md)
- 视锥外地形补采单独验收镜面反射、墙外阴影和快速转头。记录两种顶点布局下区块建造是否跟上视角变化，以及对应的帧时间。 [视野外区块实验](https://github.com/Alivn-chao/rtx-remix-gtnh/commit/aabeccfbdb1d493b94e688ee073ee231d14a6ab7)

## 2026-12-11

- 静止场景在相机、网格和 GL 状态一致时复用水与染色玻璃的地形遮罩。RTX 5070 实机四轮对照中，遮罩 CPU 中位数由 68–82 µs 降到约 9 µs。 [基准与适用范围](BENCHMARKS.md#2026-12-11-静止透明地形遮罩)

- 区块覆盖检查与发布共用世界帧内的准备、上传、补采和退役预算。Angelica 在首个不透明层绘制前判断 Pass 0，兼容路径复用合成前后相同的不透明深度快照。 [源码映射与验证](UPSTREAM_MAPPING.md#同帧地形调度与深度快照复用)

- 通过原生 RTX 球形灯接入手持物品、远端玩家、掉落物、着火实体、烈焰人、火球、火焰箭、动力矿车、闪电和爆炸。灯光随当前坐标更新，客户端区块网格沿用原有生命周期。 [动态光源](LIGHT_SOURCES.md#动态光源)

- 独立复核核对了整帧直出的雾效、异步读回与资源清理，以及动态灯的上游复用、提交时机和世界切换清理。Forge-only 与真实多人服务器的动态灯实机验证待完成。

## 2026-12-02

- Angelica 的 Pass 1 实验记录每个透明四边形的来源方块和编码用图块。按 Celeritas 最终的方向分组绑定网格，来源缺失或玻璃图块未通过核对时走宿主路径。离线发布构建、167 项 JVM 测试及 OpenGL 离屏合成通过。 [源码映射](UPSTREAM_MAPPING.md#angelica-透明四边形的方块和贴图来源)
- 将 Angelica 的 Pass 1 网格版本实验接到 Chisel 与云层修复后的分支。现有透射材质复用 NVIDIA 的原生透明扩展，新增的构建状态校验覆盖跨区块玻璃边界和流水角点。离线发布构建、166 项 JVM 测试及 OpenGL 离屏合成通过。Compact 和 Vanilla-like 的实机折射、回退和资源重载待 RTX 5070 验证。 [源码与复用说明](UPSTREAM_MAPPING.md#angelica-2243-celeritas-pass-1-透明网格版本归属实验性)
- Forge 和 Angelica 的原版风格云在 RTX 开启时停止绘制，维度自定义云处理仍可用。离线发布构建和 162 项 JVM 测试通过。RTX 开关、体积云关闭及画面切换留待 RTX 5070 验收。 [源码映射](UPSTREAM_MAPPING.md#rtx-与原版风格云的绘制切换)
- 修复 Angelica 下 Chisel 工厂块 `chisel:factoryblock:4` 开启 RTX 后变成单色的问题。方块底色图集和动画更新采用 NVIDIA 上游的上传格式。在 RTX 5070 的 GTNH 2.9.0 独立实例上，Compact 同机位对照确认单块、拼接和跨区块的网格与边框恢复，水中倒影可见。拆除邻块、`F3+T` 和关闭 RTX 均通过。离线构建及 162 项 JVM 测试通过。 [源码与验证](UPSTREAM_MAPPING.md#angelica-的-chisel-连接纹理)

## 2026-12-01

- 在 GTNH 2.9.0 / Angelica 2.2.43 上采用当前方块图集和 Celeritas 选片 UV。停用旧 RTX 材质档案、地形 LabPBR 旁路、自动表面细节和箱子补充法线。主场景依照已验证的地形覆盖和深度交接颜色，保留物理透明和状态发光路径。Gradle 构建、162 项 JVM 测试和 OpenGL 4.5 离屏探针通过。CTM 直视、反射及游戏内叠层回归待 RTX 5070 验收。 [源码与验证](UPSTREAM_MAPPING.md#angelica-2243-基础材质和地形颜色归属)

- 完成 [Angelica 与 RTX Remix 职责和性能审计](ANGELICA_FUNCTION_AUDIT.md)。核对 Angelica 2.2.43、内嵌 Celeritas 2.5.14-GTNH、NVIDIA `main` 与本地 GTNH 2.9.0 发行 JAR。优先复用 CPU 区块构建和模型模板，将 RTX 驻留范围与光栅可见列表分开，再验证整层颜色接管和回退。显存及帧时间收益待 RTX 5070 对照。

## 2026-11-30

- 将 Upstream First 写入根目录 [AGENTS.md](AGENTS.md)，并接入 Gemini 的项目入口。以 NVIDIA Minecraft 最新 `main`、发行 `v0.1.1`、公开 Runtime 与 Angelica 2.2.43 对照 `renderer-next`，记录 A 至 E 差异、源码方法、退役条件和回归参考。重复光照已在 RTX 5070 电脑的本地分支推进，相关记录以修复同步后的代码为准。 [上游源码映射](UPSTREAM_MAPPING.md)

- 核对 GregTech 5.09.54.265 的加热线圈客户端状态与贴图。基于实际绘制的发光前景识别工作中的线圈，支持 14 种基础发光贴图、28 张 GTNH 自带连接纹理和动画自发光。Forge 与 Angelica 共用自发光材质和近处面光源提交，停机重建区块后退役对应光源。Gradle 构建和 162 项 JVM 测试通过。游戏内开停机和照墙待 RTX 5070 实测。 [灯具清单与验证方法](LIGHT_SOURCES.md)

- 接入 Extra Utilities 的纯色光屏、染色红石灯和 Chisel 纯色方块。光屏读取实际发光等级和染色，红石灯使用方块所在位置的模组调色板，Chisel 按贴图提供较弱的 RTX 彩光，黑色纯色方块维持无光。光源放在外露面外侧。Gradle 构建和 160 项 JVM 测试通过。照墙、天花板与配色重载待 RTX 5070 实测。 [灯具清单与验证方法](LIGHT_SOURCES.md)

- 盘点 GTNH 2.9.0 已安装灯具。ProjectRed 方块灯及多部件灯、Computronics RGB 灯和 Thaumic Horizons 光点按实际颜色提交原生 RTX 光源。其他有发光值的方块按当前图集的亮面和渲染染色估色，保留火把暖色及红石火把红光。Gradle 构建及 158 项 JVM 测试通过，另抽查灵魂提灯、Chisel 提灯、青金石灯和血灯的随包贴图。Forge、Angelica 游戏内照墙和开关回归待 RTX 5070 验证。 [灯具清单与验证方法](LIGHT_SOURCES.md)

## 2026-11-28

- 合入 Angelica 物理透明归属修复。无裁剪的模板测试允许主地形预览及清玻璃合成。CTM 精灵按基础渲染阶段收集，读取注册表时要求取得 Angelica 的读锁，额外的背面和覆盖层保留宿主回退。原版水体背面按水方块归属做介质分离，两侧都找不到预期介质时保留原几何。透明遮罩使用原生四分量颜色掩码查询，只改动实际使用的 0 号颜色缓冲。主分支通过 155 项 JVM 测试和 RTX 5070 离屏合成探针，两种深度策略各 21 个场景，并验证了独立颜色缓冲的写入和混合状态。Gemini 的 Compact 和 Vanilla-like 实机对照涵盖 RTX 重开、染色玻璃、工业玻璃和跨区块重建。集成版额外复跑 Compact，跨区块重建后水与工业玻璃折射正常，仍为 `0/3 translucent sections pending or host-only`。 [验收证据](GEMINI_HANDOFF.md)

- 合入 Forge 同帧水面修复。围绕实际 Pass 1 绘制采集宿主颜色、深度和区块版本。兼容 OpenGL 上下文中隔离 Alpha 测试，恢复透明遮罩输出。过滤 ArchaicFix 强行启用的空显示列表，回收区块时清理已失效的列表内容。允许已确认归属的水和玻璃使用 RTX 天空反射，同时保留前景遮挡与未知透明物的宿主回退。RTX 5070 的 Forge 同机位对照已验证静水、流水、染色玻璃和 RTX 重开。149 项 JVM 测试与 OpenGL 颜色、深度和 Alpha 测试回归通过。 [验收证据](GEMINI_HANDOFF.md)

- 集成构建在 `GTNH RTX Biome QA` 再次用同机位比较 RTX 关闭、首次开启、`loadRenderers()` 重建后关闭并重开。重开后实拍可见波动折射，传送门保持宿主绘制，状态为 432 帧水面合成和 `0/1 translucent sections pending or host-only`。正式 JAR 的 303 个生产类与实测 JAR 一致。

- 修复 `/rtxremix off` 释放箱子深度缓冲时，LWJGL3ify 把内部类的 OpenGL 调用重映射至不存在的 `org.lwjglx.opengl.GL45C`。在发布 JAR 探针中验证类注解。水和染色玻璃按实际绘制的区块版本处理待上传区域，使用宿主回退遮罩保护重叠像素。离屏验证未就绪区块的深度只影响其投影。

## 2026-11-27

- 合入 IC2 强化玻璃 Pass 0 与 BartWorks 硼硅玻璃 Pass 1。审查后保护了早期只修改颜色的宿主叠层，禁止不透明边缘修补借用相邻物理透明颜色，并让无法完整采集的 BartWorks 剔面系列回退宿主。Gradle 发布构建、146 项 JVM 测试及 RTX 5070 的 36 个离屏颜色/深度场景通过。IC2 裂纹及资源包、BartWorks 跨区块折射、GT 格栅和动态覆盖板对照待游戏内验证。 [工业玻璃交接](GEMINI_HANDOFF.md)

- 落实 Gemini 的 Angelica 所有权审查。`primaryScene` 移除早期 RTX 提交，以宿主地形深度和颜色保护兼容叠层，晚期只提交一次完整场景。去除水岸和机器暗部的宿主颜色回混，接受水后方的有效折射深度，并保留含未知透明物的宿主画面。Celeritas 路由 GT 机器和草方块叠层，机器或草方块同批次移除完全重复的面，IC2 强化玻璃保持宿主绘制。RTX 5070 离屏验证覆盖 26 个颜色及深度检查。实机时域稳定性、整层宿主颜色跳过及工业玻璃原生折射仍待验证。 [Gemini 审查](https://github.com/Alivn-chao/rtx-remix-gtnh/blob/fe4944aa031c77941cc820947c2d13dd22e7376b/ANGELICA_RENDER_OWNERSHIP.md) · [离屏用例](tools/fixtures/RenderOwnershipProbe.java)

- 整合 Gemini AE2 Round 3 的生命周期与 Forge 零顶点用例，关闭四项审查问题。Angelica 在绘制前后验证有效方块实体及纹理覆写，旧总线失效或被替换时记为宿主回退。晚期 Mixin 注册使用加载器提供的模组集合。Forge Pass 0 对已知模型的零顶点绘制保留地形覆盖，Pass 1 继续验证原始返回值和顶点计数。Gradle 构建、139 项 JVM 测试和 9 组离屏 OpenGL 合成回归通过。实机 Mixin 加载、AE2 部件切换与混排画面待 RTX 5070 核对。 [审查闭环](AE2_MODEL_CAPTURE.md#63-主分支修复)
- 整合 Gemini AE2 两轮交付。首批 ME 智能线缆和两种 ME 接口可通过 `captureAe2` 接入。Forge 验证每次方块绘制实际写入的顶点，并为确认的空 Pass 1 保留对应区块的透明覆盖。Angelica 在现有主线程延迟绘制中记录总线状态，随网格发布同版本快照。伪装板、未知部件、异常叠层和缺失快照使用宿主回退。Gradle 构建及 137 项 JVM 测试通过。游戏内接入、叠层表现和部件卸载待 RTX 5070 验证。 [实现与验收范围](AE2_MODEL_CAPTURE.md#5-renderer-next-接入)
- 接入 Forge 和 Celeritas 的原版冰，与水及玻璃同帧提交。使用区块采集期邻接介质快照分离共面体积边界。玻璃、冰和水按支持的方块规则回退，薄壁配置下已捕获的玻璃板保持体积模式。整合 Gemini `8829768` 的同 UV 覆盖板以及 `meta 6` 格栅回归。Gradle 构建、128 项 JVM 测试及 9 组离屏 OpenGL 合成回归通过。游戏内折射、跨区块更新和资源重载待 RTX 5070 验证。
- 整合 Gemini Round 2 的三笔提交，保留材质校准、遮挡审查和工业玻璃接入证据。修复清玻璃在前景不透明物体之后时截断终帧合成的问题，同一像素只读取一次透明分类。旧版本与修复版本的离屏对照覆盖墙体与已采集实体、后续宿主叠层、清玻璃和水同帧，以及染色玻璃与水的路径。Gradle 构建、119 项 JVM 测试及 9 组离屏 OpenGL 校验通过。玻璃后的实体和水仍保留深度保护，待 RTX 5070 确认深度语义。薄壁设置隔离、按方块回退及跨介质接缝随采集接入推进。 [Round 2 交接](GEMINI_HANDOFF.md#round-2-增量交付摘要独立拆分便于逐项审查)
- 整合 Gemini 的原生透射描述、16 色及工业玻璃规则、配置测试和扩展验证场景。普通无色玻璃方块与玻璃板在 Forge 和 Celeritas 主场景中使用镂空预览，最终与染色玻璃和水统一提交原生透射。透明层或深度快照不可靠时保留兼容画面。Gradle 构建、118 项 JVM 测试和 AMD 核显上的 7 组离屏 OpenGL 合成校验通过。实际折射、彩色阴影、资源包及游戏内覆盖待 RTX 5070 验证。工业目录、冰、按方块映射和薄壁选项仍待采集接入。 [协作与交接](GEMINI_HANDOFF.md#8-后续并行开发约定)
- 接入 Forge 和 Celeritas 的 16 色染色玻璃板。保留原版连接体积和实际厚度，移除参与 RTX 提交的重叠顶面和底面。Gradle 构建与 101 项 JVM 测试通过。原版 `RenderBlocks` 的 16 种水平连接组合已离线核对，修剪后均保留原投影覆盖。RTX 5070 游戏内光学效果待验证。
- 加入 [透明材质测试室模板](BENCHMARKS.md#透明材质测试室)，包含原版色板、跨区块与多层玻璃、自然光与人工光、金属、水池和工业对照区域。使用 Minecraft 1.7.10 的 NBT 读取器验证两组 16 色样本、水池、区块接缝与模组方块映射。测试存档中实际放置与 RTX 5070 验收待完成。
- 原版 16 色染色玻璃完整方块进入同帧 RTX 场景，复用 Native Translucent 和现有方块图集。Forge 与 Celeritas 分别从其实际透明几何提取玻璃，并与水面共用透明合成。原版透明层保留作回退。Gradle 构建和 98 项 JVM 测试通过，离屏验证覆盖混合玻璃与水的合成、原版写深度及不写深度、未识别透明遮挡和深度不匹配。光学效果和模组面片覆盖待 RTX 5070 游戏实测。
- Angelica 已接收的掉落物和手持装备模板进入通用实体提交，和缓存 TESR 共用模板解码。Forge 和 Angelica 可按需上传 GTNH 的 4096×4096 物品图集。物品图集重新拼接时清理实体引用，保留地形网格。Gradle 构建和 94 项 JVM 测试通过，覆盖图集尺寸和重载顺序。原版物品颜色保留，动画贴图同步和 RTX 5070 游戏内覆盖待验证。
- 标准第一人称 `ModelRenderer` 和 Tessellator 部件可通过 `captureFirstPerson` 加入 RTX 主场景，与地形、实体和水面同帧提交。保留宿主手持物颜色和叠层，Forge 自定义手绘制继续使用原来的入口。Gradle 构建和 92 项 JVM 测试通过，覆盖手持物投影与场景原点换算、实例分类和消失时退役。离屏 OpenGL 验证了前景颜色和深度保护以及关闭该选项时的合成。RTX 5070 游戏实测待完成。
- `primaryScene` 将原主地形与同帧实验合并。地形输出成功后沿用相机继续采集实体、TESR 和透明层，最后提交含水面的当帧场景。覆盖不足时保留宿主地形；原生窗口只显示最终宿主帧。Gradle 构建和 89 项 JVM 测试通过，覆盖初次输出失败、捕获取消、晚期水面及最终窗口呈现。成功接管地形的宿主帧目前有两次 RTX 提交，时域效果留待 RTX 5070 游戏验证。
- 使用方块图集的掉落物、装备和 TESR 复用地形颜色纹理，避免大图集被实体贴图上传限制挡住。没有顶点颜色的常规模型或批次保留宿主染色。Gradle 构建通过，新增回归验证暂停场景时先释放共享图集的实体引用。此类模型继续保留宿主颜色，游戏覆盖待验证。
- Forge 和 Celeritas OpenGL 的同帧混合路径恢复 RTX 水面。使用实际透明地形入口的颜色和深度快照，核心验证区块版本后把水面与两轮实体提交到一个 RTX 帧。宿主透明层只画一次。Gradle 构建和 87 项 JVM 测试通过。RTX 5070 离屏验证覆盖写深度、关闭深度写入两种宿主状态，以及前后玻璃、粒子、后续叠层和未绘制水面。GTNH 内的覆盖及画质验证后置。

## 2026-11-26

- Forge 和 Angelica/Celeritas OpenGL 接入同一个 RTX 主地形路径。使用实际渲染列表和宿主区块版本确认覆盖，成功输出 RTX 颜色与深度后取消整个宿主不透明地形绘制。Gradle 构建及 85 项 JVM 测试通过。RTX 5070 离屏 OpenGL 验证覆盖颜色与深度写入、未命中背景、后续宿主遮挡及不兼容状态回退。GTNH 内的接管计数、地形完整性和透明层实测待完成。
- Angelica 把缓存 TESR 回放的标准材质和模板网格接入 `RendererScene` 的实体提交器，原版绘制继续执行。Gradle 构建和 82 项 JVM 测试通过，回归覆盖模板拓扑、UV 变换、顶点染色及 Alpha、异常长度和宿主模板保留。核对 Angelica 2.2.43 的批次方法及 GTNHLib 模板布局。游戏实测待用非箱子 TESR 核对首次贴图载入、模板复用、重载和光追反射。
- Angelica OpenGL 接入核心调度的第二轮同帧采集。合成读取宿主深度纹理的实际位深，保留 32 位浮点深度变化，并继续支持 Forge 深度渲染缓冲。Gradle 构建和 80 项 JVM 测试通过。RTX 5070 离屏 OpenGL 通过两种渲染缓冲和四种深度纹理的合成验证。游戏实测待确认 Compact 与 Vanilla-like 的实际延后合成和透明场景覆盖。
- 核心帧协调器为普通 Forge 同帧路径调度两轮实体和 TESR 的统一提交，合成保护期间发生变化的宿主颜色和深度。Gradle 构建和 80 项 JVM 测试通过。RTX 5070 离屏 OpenGL 核对两种宿主深度格式、颜色和深度覆盖、错误读缓冲及颜色附件替换。游戏实测待验证透明边界和场景覆盖。
- 将 `TerrainScene` 的原生地形层、场景原点变换、远处实心叶片判断和水面显隐迁入 `ChunkManager`。宿主接收当前实际提交的遮罩用于合成。回归覆盖场景原点变化、逐层提交、隐藏水面、卸载时先移除实例以及完成呈现后销毁网格。Gradle 构建和 77 项 JVM 测试通过。
- 同帧世界实验接入标准 Alpha 混合的纹理实体和 TESR。核心统一生成材质与实例的混合状态，支持顶点和固定功能 Alpha。透明批次继续执行宿主颜色绘制。Gradle 构建和 76 项 JVM 测试通过，实机待验证透明排序、遮挡和反射。
- 通用实体提交器由 `RendererScene` 持有。世界切换清除实例，资源重载还会撤销缓存网格并按网格、材质、宿主纹理的依赖顺序释放。回归验证切换世界后的复用和重载后的安全重建。Gradle 构建和 72 项 JVM 测试通过。
- 通用实体和 TESR 的纹理三角形批次接到同一实体提交器。网格上传器按拓扑生成正确绕序，保留三角形的宿主颜色绘制。Gradle 构建和 71 项 JVM 测试通过，新增用例验证旧版顶点解码和提交给原生后端的三角形索引。
- 将合成深度的帧归属从 `TerrainComposite` 迁入核心帧协调器。只有成功完成不透明合成的帧才能向晚期阶段登记深度。覆盖重用相同帧缓冲时拒绝上帧透明捕获、复制期间场景失效和更换目标。Gradle 构建和 69 项 JVM 测试通过。
- 将区块快照、原生网格退役预算、上传、驻留和重建请求纳入 `RendererScene` 持有的 `ChunkManager`。两个采集后端继续提供宿主数据。回归覆盖重建回调触发资源切换，以及上传中切换图集时丢弃旧结果并保留新捕获。Gradle 构建和 67 项 JVM 测试通过。
- 将实际使用的方块灯、太阳、月亮、方向性天光和天空穹顶统一接到场景的 `RemixLightStore`。加入穹顶灯销毁失败时保持环境图引用、允许重新清理的回归用例。实机验证列入后续矩阵。
- 箱子网格、材质和持久实例迁入核心。保留 Forge 和 Angelica 的采集与深度合成，补齐实例对共享网格的持有关系，并消除箱子和云影的网格 ID 分配重叠。Gradle 编译和打包通过，按本轮安排跳过测试。
- 云影网格与材质迁入核心。每个后台瓦片结果绑定自己的请求，旧结果不会被同位置新建的瓦片接收。清理失败时核心保留未释放网格，材质在网格释放完毕后再清理。
- 图集、PBR、水面和箱子贴图采用统一的纹理资源管理。材质从实际提交给 facade 的说明中取得贴图引用，引用未释放时拒绝销毁贴图。会话关闭时重试未释放的独立纹理。
- 天空穹顶光源接入核心的纹理引用管理。合并大气更新失败和当帧日照变化触发的简化穹顶重建，保留原有大气原地更新及维度回退机制。
- 图集重拼在结束在途帧后立即退役旧地形、方块灯和对应深度资源，同时清除上一代合成状态。宿主完成区块渲染器重建后恢复捕获和光追合成。`/rtxremix off` 也在结束在途帧后释放块图集，重新启用时按当前游戏图集重建。
- 公共渲染代码从 GTNH 模组源集移入独立的 `:renderer-core`，模组 JAR 嵌入该模块。世界切换、暂停、图集重载和关闭由核心统一编排，GTNH 会话通过宿主接口提供捕获、GL 和窗口操作。
- 原生帧提交、晚期读权限、窗口传输和地形网格退役时钟统一由核心帧协调器管理。GTNH 会话提供共享图像导入、帧缓冲复制和窗口呈现操作。
- 不透明帧的目标准备、相机设置、地形和实体发布、场景光照及合成顺序由核心执行。GTNH 会话实现宿主操作，场景失效时停止未执行的阶段。
- 已上传区块段的驻留、版本判断、卸载和替换迁入核心。同坐标的新快照在旧上传结束后继续待处理，资源换代时终止旧批次并回收未发布资产。
- 地形和箱子共用核心四边形网格上传。索引绑定、网格字节统计、深度顶点生成及上传失败回收由核心处理，宿主保留顶点布局转换、材质选择和 GL 缓冲创建。
- 场景原点、Remix 相机和深度投影迁入核心。Forge 与 Angelica 继续提供宿主矩阵，天空捕获与不透明场景捕获分别保存。Gradle 编译和打包通过，RTX 5070 实机验证待完成。
- 开发重心调整为通用场景捕获和 RTX 主渲染。对照 NVIDIA `d5f4a4b` 世界与界面阶段，加入 `-Drtxremix.gtnh.captureEntities=true` 实验，通过普通模型部件捕获生物、玩家及使用标准模型的 TESR。原版颜色路径仍执行，实机验收见兼容矩阵。
- 实体和 TESR 的 `Tessellator` 纹理四边形也通过公共部件路径提交。保留顶点色和法线，跳过显示列表编译、混合以及未完整捕获的批次。两种宿主的实机接入待验证。
- 加入同帧场景输出实验。核心等待首轮实体与 TESR 捕获完成才提交当前场景，窗口或目标变化时作废捕获。JVM 覆盖提交顺序、目标变化与结束清理，RTX 5070 渲染验收待完成。
- 加入 Forge 批次颜色接管实验。候选批次只写原版深度，在同帧确认原生提交及所有受影响像素的覆盖后使用 RTX 颜色，失败时恢复实体阶段的帧缓冲并回放。Gradle 构建及 64 项 JVM 测试通过。离屏 OpenGL 测试通过着色器链接及五个合成输入用例，覆盖深度匹配、后续颜色或深度覆盖、缺少 RTX 深度及无深度变化。RTX 5070 待确认实际接管次数、颜色稳定性及回放行为。
- Forge 颜色接管扩展到每帧最多四批，沿用一个初始回退快照。GPU 记录最终需要 RTX 颜色的像素，并保留各批次的独立样本计数。六个离屏 OpenGL 用例覆盖分离批次、近处覆盖、中间的颜色或深度干预、缺少 RTX 深度以及晚期颜色覆盖。RTX 5070 游戏内验证待完成。

## 2026-11-24

- 在 RTX 5070 和驱动 621.24 上完成 Forge 和 Angelica Compact 的初次 A/B 采样。首次测试找出两个缺失的 `@Lwjgl3Aware` 标记。`4fbe30c` 修复共享四边形索引缓冲初始化。`6f3c083` 修复 Forge 的水面深度重放，同机位河岸截图与日志均确认折射恢复。
- `34f92bc` 修复 Angelica 重载资源后反复重建区块渲染器的问题。Forge、Angelica Compact 与 Vanilla-like 的区块更新、移动后恢复、传送、下界切换、退回标题和重进存档已有实机截图及日志。Windows 账户权限阻止 PresentMon 采集独立 CPU/GPU 帧耗时。
- 校对旧版基准提交、NVIDIA `main`、发行 Java/JNI 与 Runtime 版本。保留 `codex/gtnh-rtx-remix`，新增 `codex/renderer-next`。
- 加入可选的持久地形实例路径，接入 Forge 与 Angelica/Celeritas 共用的实际地形提交。默认使用旧版逐帧路径。
- 初次接手时用 RTX 3060 Laptop GPU 完成构建准备。A/B 对照数据来自后续 RTX 5070 实机测试。
- 将实际帧提交、互操作取图和呈现接入移植的 `RemixFrameState`。隔离取图失败时的丢弃路径，覆盖重复提交与失败呈现的 JVM 回归用例。
- 接入有界的 CPU 区块顶点转换队列，覆盖 Forge、Celeritas Compact 和 Vanilla-like。保留同步路径用于隔离实验影响。
- 持久地形实例移除后，把网格销毁推迟到下一次呈现。加入退役预算、发布背压和场景切换清理。
- 在 Temurin 25.0.5.1 上使用 GTNH 2.9.0 实例的编译依赖完成 Gradle 构建和重混淆，27 个 JVM 用例通过。
- 移植持久实体部件注册表并接入 Forge 箱子，用独立开关验证动态变换和旧版逐帧提交。
- 维度切换时释放太阳灯、清除旧场景合成状态并恢复机器泛光设置。关闭时即使某个所有者的释放失败，也继续清理其他独立资源。
- 为异步地形路径的原始快照限制区块数量和字节数。队列降温后经 Forge/Celeritas 共用重建入口分批重新采集超量区块。
- 静态地形和箱子部件共用会话级的四边形索引模板，保留 RTX 与 GL 深度路径的绕序。
- 资源重载后等 Forge/Celeritas 完成区块渲染器重建才恢复捕获和合成。独立的图集重拼在下一帧补发重建，避免旧 UV 进入新图集。
- 方块颜色、PBR 通道、基础材质和动画状态由单代图集统一管理。图集尚未分配时等待，部分创建失败时回收已经取得的资源。
- 方块灯和机器面板灯接入持久光源注册表。位置原点或方块发光属性改变时重建句柄，复用可持续识别的光源 ID。
- 太阳、月亮和方向性天空补光共用持久光源注册表。保留时间、天气、天空颜色与强度计算，释放光源时仍遵循穹顶纹理依赖顺序。
- 地形、箱子和水面合成验证当前帧的深度来源。帧缓冲尺寸、对象或深度附件变化时跳过晚期合成。
- 水面深度探测的帧缓冲绑定独立恢复。探测失败时保留原版颜色路径，宿主透明绘制自身失败时保留异常并避免重试。
- 接入世界帧协调器，限制不透明提交与晚期合成各执行一次。离屏帧在最后一个读取阶段后释放，原生窗口仍在呈现钩子释放。
- Vulkan 原生输出仅在游戏颜色缓冲复制成功后交换窗口。缺少共享图像或复制失败时关闭待呈现帧。
- 新增可选的 Celeritas 原版水面。在透明绘制前后捕获深度，复用共用水面材质和合成，同时保留玻璃及模组流体的颜色路径。
- 持久实体部件逐个清理。单个实例移除失败时继续处理其他部件，保留失败项供后续清理重试，并让日志保留首个错误和后续错误。
- Angelica 2.2.43 的普通和缓存箱子模型接入共用 RTX 提交和深度合成。默认关闭，可单独启用。已通过本地构建，等待 RTX 5070 验证。
- 后续扩展资产发布与场景覆盖，并继续检查材质、光源、实体的资源所有权。

### 2026-12-13 Distant Horizons

已接入 Forge17 preview8 远景背景、DOUBLE_PASS 过渡与 RTX 地平线雾色。详见 [兼容性](COMPATIBILITY.md#distant-horizons) 和 [实机记录](BENCHMARKS.md#distant-horizons-首轮功能验证)。后续验证自然地形、移动时的区块切换、昼夜与水面。待交叉审查，未合并。

2026-12-13 复现并修复 DH 二次渐变引起的近景水面回退，RTX 5070 原生与 DLSS 实机结果见 [水面对照](BENCHMARKS.md#dh-水面对照)。远水颜色仍需调整。

### Distant Horizons 简化光追

主世界非水下的 DH 可见网格已接入 Remix，远水复用近水波纹与折射，RTX 天空启用时跳过 DH 距离雾。近景最外侧一个区块允许 LOD 补缺。检查详见 BENCHMARKS.md 的远景光追对照。复杂地形性能、斜视接缝、远端黑点及独立交叉审查仍待跟进。

### DH 深度遮挡修正

对照 Complementary + Euphoria、Derivative、iterationRP 及 Photon 之后，按 DH 的实际投影与 GL 裁剪范围比较可见面，避免用更远的光追命中覆盖山坡。预算不足的缓冲等待空间释放，同时继续处理后续小缓冲。自然地形已复现旧版竖条并验证遮挡，参见 BENCHMARKS.md。尚需检查用户山地存档、移动时的边缘稳定性及树林灰带。

### 2026-12-13 · Gemini 7 复核与 Test 第 8 版

以 7281f6f 保留 Gemini 优化。修复 DH 前景穿透、直接输出漏射清深度、局部过渡被全局关闭、固定原点下过期实例残留和天空极点取样。已通过 JVM、离屏和独立河谷存档副本检查。Test 已启用 DH 64 区块，仅修改 rendererMode 并替换 JAR。后续重点复查移动中的水色和天际线，合入前需对本轮修复做独立复核。

### 2026-12-13 · Test 第 9 版

DH 顶面接入 RTX 透射合成，近景水面深度判断兼容三个 D24 刻度的量化误差，玻璃和宿主后绘制规则保持原样。283 项 JVM 测试、离屏 GPU 和独立存档连续截图通过，仍有少量蓝点。Test 已备份第 8 版并验证正式包和配置。

## 2026-12-13 · 提前采集和 DLSS

完成多对象模型、三类单箱及基础机器提前提交。295 项 JVM 测试、reobfJar、RTX 5070 离屏探针和 GTNH 实机对照通过。运行中 LV 打粉机与多实体同屏时，DLSS 由 210.51 增至 217.88 FPS。实际适用范围与退回条件见 COMPATIBILITY.md，测量方式见 BENCHMARKS.md。框架白边单列 TODO，DH 和 Test 安装保持原样。

## 2026-12-16 私人维度天空

普通私人维度启用主世界大气，新增体积云量滑块。GTNH 2.9.0 离线构建与 JVM 测试通过，跨维度太阳大小、云影和帧耗待实测。

夜间 DLSS 镂空采样复用通过 297 项 JVM 测试和 RTX 5070 离屏合成检查。224 组固定采样对照和两套渲染组件的隔离实机夜景测试完成，见 BENCHMARKS.md。

DH 远树轮廓在 70° 主世界副本完成 144 帧同进程对照。297 项 JVM 测试、224 组夜间采样及完整离屏合成通过。旧版在新增低分辨率树冠断言上失败。夜间远树偏暗与余下闪烁待继续排查。

## 2026-12-18 · DLSS 地形轮廓稳定性

297 项 JVM 测试通过，RTX 3060 Laptop 离屏所有权测试和 224 项夜间对照通过。无 DH 固定机位对照见 BENCHMARKS.md。移动镜头、DH 同开、RTX 5070 与完整 2.9.3 整合包待测。

2026-12-19 主世界 DLSS 与 DH 连续帧对照完成。297 项 JVM、完整离屏和 224 组夜景通过。近景强跳变仍高于原生。

### 2026-12-19 夜间树冠与上游整帧输出

隔离主世界对照见 BENCHMARKS.md，移植范围和移除条件见 UPSTREAM_MAPPING.md。默认修正多层叶隙中的照明天空混色。整帧输出供对照。后续优先查主射线背景与照明纹理的曝光差，以及非 DLAA 档位少数大亮度跳变。待 Gemini 审查，尚未验证新 Runtime 或高版本客户端实机表现。

## 2026-12-20 · 重建画面稳定性

已定位午夜树叶和白天远景两条闪烁路径。独立实例逐帧比对原始颜色、主射线、宿主深度、DH 层及合成结果。补充实际钢框架、暖光与彩色材质对照，独立验证 Native Present 退出。按用户后续要求将 b51f609 的无夹具发布包安装到 Test，旧 JAR 已备份，未更换 Runtime。详见 BENCHMARKS.md。

2026-12-20 修复用户在 Test 开启 DLSS 仰视夜间樱花树冠出现大片黑影的回归：将 `TerrainComposite.layeredCutout` 的照明穹顶颜色判定收敛到大气瑞利/夜云青蓝色度锥（`B > G > R`），排除 `G <= R` 的粉紫叶片及近中性灰表面，并补齐 `coveredLodStart` 的帧生命周期复位。299 项 JVM 单测、RTX 5070 离屏探针及隔离实机樱花+橡树双场景 A/B 通过（樱花黑影像素减少 98.8%～99.0%）。

## ce55d85 后的提前采集扩展（代码阶段）

已将六部件假设替换为模型部件列表，增加八部件鸡、剪毛羊、双箱和 GT 仓室的可选路径。未改默认扩展范围。未运行构建或测试，尚未确认实际接管率。后续优先核对大基地中透明层、对象数量和自定义 TESR 导致的整帧回退。

## 2026-12-21　减少 Angelica 重复颜色与覆盖遍历

以 `342ec81` 为基线。使用 Celeritas 可见区段及全局方块实体迭代器，按宿主距离与静态边界筛选。只让需要姿态验证的方块实体占用 128 个预测名额。合并第一遍区段覆盖和光学资产判断，保留原来的提交后校验。无合成查询时恢复整层宿主颜色。箱子要求原版渲染器，猪牛保留模型、材质和批次验证。

2.9.0 和 2.9.3 渲染依赖构建及各 324 项 JVM 测试通过，RTX 5070 离屏所有权检查和 224 项夜间镂空对照通过。实际 2.9.0 对照中，75 台与 190 台机器场景均能触发条件回退，水和玻璃仍保留宿主深度。详细数据和限制见 BENCHMARKS.md。扩展动物、双箱和舱室保持可选。正式 JAR SHA-256 为 `B6E3589316E78F4B89412359E0AA54C252E46ADC7ABE9150DBAAA01C6AF4BD28`，已备份并替换 Test，未改实例配置或底层 Runtime。待独立复核后再考虑合入。

### 2026-12-22 · 帧时间排查

以 Test 实际包对应的 `1badee0a34c07026bfdff2725cc55b8ec44413c2` 为基线。完成位图上传去重和 GPU 回归。首次基准显示大型混合场景由光追负载主导，避免把小额传输节省夸大为整帧收益。

实测桌面 5070 G-buffer Ray Query (RGS)，保留光照通道执行模式和画质参数。
