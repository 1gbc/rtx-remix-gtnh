# 渲染架构与上游版本

> [本地七轮优化记录](LOCAL_2555BBC3.md)  ·  区段队列、几何缓存、发光层及缩放时的资源归属。

## 2026-12-20 天体顶点、阴云归属、降水合成与 DH 夜空修复

`SkyCelestials` 通过 `HardcodedVertex.writeTo` 写入完整的 64 字节结构体并在提交前校验实际写入字节数（修复手写 36 字节步长导致月旁红蓝三角畸变）。`OvercastDome` 通过 `RendererScene.textures()` 加载 DDS 并与保留天空灯共享引用计数，场景先清灯光再调用 `resetSkyLightState` 释放阴云纹理（修复首次降雨触发 `Texture is outside this scene`）。

原生天空下，当存在待画降水时，`TerrainComposite.weatherHostColor()` 将合成完成的最终帧缓冲颜色复制到 `rasterColor` 并标记 `HostColorIsComposite`，使 `rain_refraction.fsh` 在开阔天空、DH 远山/远水与经过大气透视的远景像素上均取样最终合成颜色（无降水时零额外复制；宿主天空回退路径保持原检查点语义）。`DirectFrameProof` 与 `TerrainComposite` 的帧缓冲颜色变化检测统一只比较可见 `.rgb` 通道，避免 DH Pass 1 透明复制清零天空 alpha 导致整帧直出校验被拒及原生夜空回退到宿主天空。

本分支已将底层 Runtime 对齐至 NVIDIA `2555bbc3`（C API `0.19.0`），并按上游 1.21.1（`bf4d8711`）完整统一天空、光照与场景配置层：`UpstreamSkyLights` 发布独立的 `SUN`/`MOON` 双平行光与 1:1 太阳/大气散射光比（`30.0` 日光、`0.06` 月光）；`SkyCelestials` 与 `OvercastDome` 通过 `InstanceCategoryBit.SKY` 与 `LightInfoDomeEXT.setOpacity` 在 RTX 场景中直接提交 3D 太阳、8 相月亮、1,500 颗星空与雨天 HDR 阴天穹顶；`TerrainComposite` 在主世界开阔天空直接输出原生 RTX 天空（保留 DH 远景、水体/玻璃、实体、手部与自定义维度兼容）；`UpstreamProfileDriver` 通过 C API `0.19.0` 原生配置层驱动 `dawn/day/dusk/night`、`rain/thunder`、`settling`、`cave` 与群系参数。详见[上游对照](UPSTREAM_MAPPING.md#上游-1211-全量天空光照时段配置层与-2555bbc3-对齐2026-12-20)。

大气天空照明遵循 NVIDIA 上游 `SkyRenderer` 分离设计：`SkyAtmosphere` 与 `RemixDomeLight` 始终以自然 `1.0` 曝光上传环境穹顶，不再把额外补光乘进穹顶贴图导致 DLSS 重建在方块与天空边缘产生白边；上半球大气均值由现有异步 PBO 同步读回，并在黄昏/夜间驱动高空朝下矩形环境光 `SKY_AMBIENT`（`Y = 325.0`、`8000×8000`、按 `256` 格原点对齐，昼间倍率为 `0.0` 以保持水面与玻璃自然反射，夜间默认 `2.5×` 并受 `SKY_FILL` 缩放，无天空维度立即移除）。详见[上游对照](UPSTREAM_MAPPING.md#上游-10-天空穹顶与高空矩形环境光2026-12-20)。

夜空与照明穹顶有不同曝光。降分辨率追踪的地形在最终合成前可能已混入穹顶颜色。TerrainComposite.resolveCutout 在夜间直出和混合地形路径共用相同的深度、颜色判断。它不新增几何提交、深度写入、帧缓冲复制或 CPU 回读。详见[上游对照](UPSTREAM_MAPPING.md#夜间镂空边缘与-gtnh-293)。

模型回退采用与地形相同的 GL_QUERY_WAIT_INVERTED。Angelica 排队时保留宿主命令，drawLayer 执行时按已验证的不透明层对象与当帧归属决定是否使用条件绘制。实体模型不再次写入 RTX 采集队列。基础机器实验复用区段网格，详见 [批次回退](UPSTREAM_MAPPING.md#基础机器和批次回退)。

开启 pass0Entities 时，已有同对象和纹理对照结果的猪与单箱子可在原生 Pass 0 通过 WorldEntityCapture 和 ChestScene 提交当前姿态。全部部件发布后，模型跳过仍取决于当前帧 GPU 写入与目标验证。

提前采集探针按相机距离、视锥、Angelica 实体可见性和方块实体渲染列表预测是否会收到宿主回调。保留被剔除对象的反向核对，检查预测不可见但仍出现的绘制。只读纹理编号，避免诊断触发纹理分配。

[Pass 0 实体提前采集对照](UPSTREAM_MAPPING.md#pass-0-实体提前采集对照)只读当前帧对象与宿主模型缓存。诊断结果不会更改提交、颜色归属或同帧回退。

Angelica 机器动画所需的底色和已验证的地形覆盖独立判断。完全覆盖时区段表只限制额外出现在宿主天空中的射线。部分覆盖时按区段验证，远墙可在验证邻域后再判定边界归属。[远墙与区段覆盖](UPSTREAM_MAPPING.md#远墙与区段覆盖)

Angelica 低分辨率深度遇到方块实体特效时，合成器持续使用逐区段覆盖表并保留宿主底色。远景边缘允许沿同一平面向内验证颜色。[适用范围](UPSTREAM_MAPPING.md#低分辨率深度与机器背景)

Angelica 的地形快照区分未确认、已覆盖且只有深度、已覆盖且保留颜色三种情况。后两种共享地形着色规则，只有深度模式允许实体省略颜色。[动画叠层回退](UPSTREAM_MAPPING.md#动画叠层与背景闪烁)

可见夜空先于 Angelica 地形绘制。提前直出等待普通合成首次确认地形像素。此后，直出和混合合成根据本帧目标及颜色附件判断能否保留夜空，避免用照明环境贴图覆盖叶缝。[绘制顺序和回退](UPSTREAM_MAPPING.md#夜间叶缝与天空)

水下相机介质、局部地形覆盖和整帧直出各自判断。已合成的部分地形可以继续使用 RTX 水下效果。Angelica 仍提供宿主遮挡深度，符合条件的纯不透明直出帧使用 GPU 条件回退。[实现边界](UPSTREAM_MAPPING.md#水下叠层与-angelica-绘制)

Native Present 在 SDL 主线程同步调用，客户端在返回后复用呈现参数。会话复用呈现回调，可选记录最近 256 次窗口提交的三段 CPU 时间。[实现边界](UPSTREAM_MAPPING.md#native-present-分段计时)

主地形合成保存宿主颜色供混合与天气使用。独立箱子与水面以深度及形状判断覆盖，未命中时保留帧缓冲原色。[调用边界](UPSTREAM_MAPPING.md#独立水面与箱子合成)

开发遵循 [Upstream First 规范](AGENTS.md)。完整提交、源码方法、兼容边界和当前差异等级见 [上游源码映射](UPSTREAM_MAPPING.md)。

`:renderer-core` 是独立编译的 Gradle 模块。场景、资源存储、帧状态、地形快照和持久实例使用 `renderer-core/src` 中的实现，与现有 Java facade 一起生成 Java 17 字节码。GTNH 模组通过模块依赖调用这些实现，构建时将其装入同一个模组 JAR。Forge、Angelica、LWJGL3ify 和游戏钩子由宿主提供。需要直接内存的四边形索引缓冲使用宿主传入的分配与释放函数。

| 组件 | 固定来源 |
| --- | --- |
| GTNH 旧架构 | `27d4b279ccf17868ea27ece0591436015b7ea02e` |
| NVIDIA 公共渲染核心参考 | NVIDIA `main`，`a37b3b48602fe990e2672dd3168aa8fe82f9c3b0` |
| GTNH Java facade 与 JNI 桥（本分支 `2555bbc3` 配对） | NVIDIA `bf4d8711020e01953bed13fa0eb13122ae79190e`（原 `v0.1.1` `7d2ba9f18415a6b518b9824a3b8faa79da0d96ac` 配对仍由 `Stage-RemixRuntime.ps1` 保留以支持回滚）。`remixbridge.dll` 由 `tools/Build-RemixBridge.ps1` 按固定上游 `bf4d871` 源码在本地可复现编译（来源清单标为 `locally_built_from_upstream_source`）。 |
| GTNH Windows x64 Runtime（本分支 `2555bbc3` 配对） | 官方 Packman 包 `minecraft-rtx2-2555bbc3-win64-release`（含新增静态依赖 `usdg.dll`），C API `0.19.0`。`TextureFormat` 枚举已对齐 Vulkan `VkFormat`；`TranslucentRuntimeCapabilities.PINNED_0_19_0` 维持 `roughTransmission = false`。 |

保持 Java facade、`remixbridge.dll`、`usdg.dll` 和 `d3d9.dll` 的成套配对。`RemixSession.open` 在触发任何原生库加载前通过 `RuntimeCompatibility` 校验目录内 `d3d9.dll`（AMD64 PE 且 `.rsrc` `ProductName` 含 `2555bbc3`）、`usdg.dll`（AMD64 PE）与 `remixbridge.dll`（导出 `0.19.0` JNI 入口）；`RemixAPI.resolveBridgeFile` 严格限定仅从 SDK 目录加载同目录 `remixbridge.dll`，禁止静默回退 `PATH`/`java.library.path`，防止跨 ABI 混载导致函数表错位崩溃。当前 `0.19.0` 桥已暴露 `SetWorldOrigin`、`UpdateTextureFromMemory`、`GetConfigVariable` 与原生程序化 `generateWaterNormals` 入口。

## 上游对应关系

| 上游模块 | 边界与 GTNH 接入方式 |
| --- | --- |
| `RendererFrameCoordinator`、`RemixFrameState` | 前者定义帧阶段顺序，后者保证一次只存在一个已提交待呈现的原生帧。GTNH 的不透明地形、实体和半透明合成分布在不同 Forge 钩子中，采用同样的提交状态约束，呈现仍由窗口适配层驱动。 |
| `RendererScene`、`RemixMeshStore`、`RemixMaterialStore`、`RemixLightStore` | 场景拥有地形、实体和云影的网格与材质，以及持久实例、方块灯和天空光源的原生资源。网格持有材质引用，材质和穹顶灯持有纹理引用。 |
| `SectionCapture`、`BlockMeshBuilder`、`ChunkManager` | 场景持有 `ChunkManager`，它统一驱动快照准备、上传、驻留、卸载和请求重建。Forge Tessellator 与 Celeritas 提供捕获和顶点转换。GTNH 适配层提供图集、机器叠层、群系着色及深度遮罩。 |
| `SectionBuildConcurrency`、`LocalChunkBatchPacing`、`RenderRegionStoragePool` | 对应构建并发上限、现代区块批次节流和区域内存复用。GTNH 可复用限流与缓冲区所有权设计，区块进入和离开以 Forge/Celeritas 的事件为准。 |
| `RemixEntitySubmitter`、`EntityTopology`、`RetainedEntityPartRegistry`、`RetainedLightRegistry` | 拓扑与持久资源映射可复用。1.7.10 模型与 TESR 状态在游戏渲染线程读取，转换后的独立 CPU 数据可以异步处理。上游区块灯按帧绘制以支持剔除，持久实体状态与灯资源需要分别管理。 |
| `GlInterop` | 官方实现位于现代 Minecraft 目标的宿主层。GTNH 已有 Win32 外部内存、时间线信号量、SDL 主线程 Vulkan Present 与缩放适配，迁移第一步继续使用该宿主实现。 |

## 持久地形实例

`-Drtxremix.gtnh.retainedTerrain=true` 对 Forge 和 Angelica/Celeritas 共用的地形提交路径生效。每个已上传的区块段按不透明、树叶、水面层持有实例。常规帧保留实例，坐标原点偏移或树叶裁切状态改变时更新。关闭水面可见性时移除水面实例，重新可见时重建。卸载、替换和世界清理先移除实例，再释放网格与 GL 深度遮罩。

逐帧与持久提交共用 `RemixMeshStore`。Forge 和 Celeritas 的顶点布局、群系着色、图集纹理、动画和 GL 深度遮罩由 GTNH 适配层提供。GL 和 JNI 调用都在当前渲染线程执行。默认仍为逐帧提交。独立实体资产与纹理存储后续再接入场景。

持久模式下，常规卸载和替换立即移除实例，网格在下一次成功呈现后才可销毁。常规帧最多销毁 16 个网格，待销毁的顶点与索引估算达到 128 MiB 时暂停新网格发布。世界切换和图集重拼都先结束在途帧，再由核心移除实例并清理网格。世界切换保留材质和纹理供下一世界复用。重拼释放旧图集的材质再释放纹理，关闭会话时也按此顺序释放水面资源。 [NVIDIA 场景生命周期](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/a37b3b48602fe990e2672dd3168aa8fe82f9c3b0/renderer-core/src/com/nvidia/rtxremix/core/RendererScene.java)

## NVIDIA 完整场景通路

本阶段核对 NVIDIA `main` 的 `d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8`。它和 `v0.1.1` 的 C API 头文件及 Packman Windows Runtime 版本一致，分别为 `0.16.1` 和 `minecraft-rtx2-a00da12a-win64-release`。`main` 的 facade 和 JNI 已增加水面法线生成、进程环境和崩溃目录等入口。本阶段使用同一套 `v0.1.1` 发行 facade、JNI 和 Runtime。 [上游 main 快照](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/commit/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8) [发行配对](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/releases/tag/v0.1.1)

- **地形与层。** 官方拦截区块建造、更新和卸载，通过块模型与流体的四边形采集建立地形场景。在可运行 RTX 场景中，世界 Mixin 跳过原版地形层、云和部分其他宿主绘制。实体采集的材质层保留不透明、镂空及透明类型，提交器依据实际贴图、表面类型和用途决定遮罩、混合和实例类别。 [世界 Mixin](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java) [实体提交器](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b/renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java)
- **实体、TESR 与第一人称。** 官方在原版渲染器本来求值模型的时机向其提供采集用的顶点消费者，将材质层、拓扑和姿态分别交给提交器。普通实体也处理部分视锥外的模型，以支持画面外投影和反射。第一人称用独立的世界变换及视模型类别提交，保留原版后续叠层。稳定实例和部件变换为 Runtime 提供跨帧连续性。 [实体采集模块](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/tree/d5f4a4b/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity) [游戏渲染 Mixin](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/GameRendererMixin.java)
- **输出及回退。** 官方在手部阶段之后和 HUD 之前提交世界帧，把 RTX 输出合入游戏目标；天气等专门的宿主效果可在 RTX 输出上绘制。需要宿主 UI 的原生呈现路径将最终帧缓冲经 GL/Vulkan 互操作送回交换链。世界阶段的捕获入口会依据 RTX 状态保留原版调用。 [帧末提交](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/MinecraftClientRuntime.java) [OpenGL 互操作](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/MinecraftOpenGlGraphicsIntegration.java)

GTNH 的 `EntityRendererMixin` 与 `RenderGlobalMixin` 当前在不透明地形阶段触发提交，实体与透明层随后绘制。`RemixSession` 合成时仍会调用 `TerrainComposite` 对齐原版深度，`GeometryDepthMask` 为机器、树叶、箱子和水面补充几何深度，`GlInterop` 导入 RTX 色深图像并服务窗口输出。配套的主渲染实验需要让当帧几何先进入 RTX，再用已验证的覆盖来选择 RTX 色深。保留原版宿主绘制用于不完整捕获、特殊效果和失败回退。

### GTNH 通用模型捕获实验

`-Drtxremix.gtnh.captureEntities=true` 在世界渲染期间为普通实体与 TESR 保存对象身份，在 Forge 的 `ModelRenderer` 显示列表调用处或 Angelica 的 `ModelPartBatcher.partDraw` 读取当前模型矩阵、纹理和深度/alpha 状态。标准 `ModelBox` 网格保存位置、法线、UV 和颜色。`RemixEntitySubmitter` 按材质与几何共享网格，按对象和部件槽保留实例，重新定位到提交帧的场景原点，并在对象卸载或部件消失时退役实例。

场景持有通用实体提交器。世界切换先结束在途帧，再移除旧实例并保留可复用的网格。资源重载释放实例和网格，作废网格缓存，然后释放材质并通知宿主回收来源纹理。宿主负责模型读取、纹理上传和专用箱子采集。

同一个实验也从 `Tessellator.draw` 复制普通实体和 TESR 直接提交的纹理四边形及独立三角形。位置、法线、UV 和顶点 RGBA 进入同一个部件提交路径。缺少有效法线时从对应面计算，显示列表编译时跳过该入口，避免模型回放与编译重复提交。逐帧实验采集写深度的不透明和 `GREATER` 镂空表面。三角形保留原版颜色绘制，Forge 批次颜色接管目前只适用于符合条件的不透明和镂空四边形。

同帧实验还能采集使用 `SRC_ALPHA / ONE_MINUS_SRC_ALPHA` 的纹理模型及 TESR 批次。公共实体表面同时描述材质和实例的 Alpha 状态。纹理透明度乘以顶点 Alpha，未提供顶点颜色时使用宿主的当前颜色。加法、预乘 Alpha、模板测试和不受支持的深度比较由宿主绘制。透明批次保留宿主颜色绘制和原有的深度写入行为。`/rtxremix status` 记录已进入原生场景的混合部件数。 [NVIDIA 实体材质提交器](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/entity/RemixEntitySubmitter.java)

Angelica OpenGL 的缓存 TESR 在提交 `TemplateBuffer` 时提供世界中的方块实体、局部网格、模型矩阵和命名贴图。适配器保留每个顶点的法线、UV 和颜色，按宿主批次的染色与纹理矩阵导入四边形或三角形，并将不透明、镂空及同帧模式支持的标准 Alpha 混合表面交给同一实体提交器。命名贴图在发布时解析，允许宿主先在批次刷新时载入贴图。资源重载清除模板快照及相关光追资源。宿主继续绘制全部批次，特殊着色器、加法光效、深度预写和需要等深比较的叠层由宿主处理。`/rtxremix status` 的 `cached TESR parts` 只计入已发布的模板部件。

使用方块图集的掉落物、装备模型和 TESR 复用地形已上传的原生颜色图集。实体与地形材质各自保留所需的透明和采样状态。此类批次不受实体独立贴图的尺寸和上传预算限制。关闭 RTX 或重载资源时先释放引用图集的实体网格和材质，再释放图集。宿主模型和批次未提供顶点色时，采集固定功能的当前颜色，包括不透明着色。实体图集专用动画帧追踪仍待接入。

`captureEntities` 在现有不透明提交时序里使用上一帧捕获的模型姿态。透明混合、直接 OpenGL 绘制、三角形批次、绕过这些入口的缓存 TESR、第一人称、动态贴图及叠层仍待接入。固定的 Java/JNI 网格结构可提交位置、法线、UV、颜色和 UV 边界，材质提供切线纹理入口，稳定实例传递连续变换。骨骼、顶点运动数据及透明混合需要后续按 Runtime 能力验证。

首批 AE2 智能线缆与 ME 接口通过区块几何进入场景。Forge 使用单次方块绘制的 Tessellator 范围核对叠层，并检查 Pass 1 空绘制。Angelica 实验使用主线程延迟绘制，在生成总线顶点的同时记录部件状态，将快照随该份构建结果交给上传入口。版本不匹配时保留宿主镂空层。 [AE2 审计和实现](AE2_MODEL_CAPTURE.md#5-renderer-next-接入)

Angelica 的 `ModelPartBatcher.queueTemplate` 成功接收物品图标和方块网格时，适配层可直接读取原始模板、贴图名、实体身份和当前矩阵。缓存 TESR 与此入口共用模板解码、材质支持和实例提交。GTNHLib 正在构建模板的 Tessellator 调用由最终入队时的捕获覆盖。着色器、附魔光效等特殊层保留宿主绘制。Forge 普通批次与 Angelica 缓存模板引用同一个原生物品图集，按需复制当前图集并保持 UV，容纳 GTNH 2.9.0 的 4096×4096 图集。物品图集重新拼接时释放实体网格、材质与旧图集，地形继续使用自己的图集。物品贴图动画仍待同步。 [NVIDIA RemixCapturingConsumer](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/RemixCapturingConsumer.java)

### RTX 主场景

`-Drtxremix.gtnh.primaryScene=true` 统一启用地形接管、同帧实体采集及水面合成。`primaryTerrain` 和 `sameFrameScene` 继续作为该模式的兼容入口。Forge 使用即将执行的 display list，核对每个区块段的构建版本，并要求它来自标准 Tessellator 捕获。Angelica/Celeritas OpenGL 核对可见渲染列表里实际有网格的 solid 与 cutout-mipped 阶段。核心要求当前宿主版本、完整捕获和所有必要原生网格都就绪。缺少或过期的区块、Forge 高级遮挡查询模式、Iris 光影包、SDL_GPU 或不兼容帧缓冲保留宿主地形路径。这个边界对应 NVIDIA 按地形层取消宿主绘制的入口。 [NVIDIA WorldRendererMixin](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/mixin/WorldRendererMixin.java)

覆盖检查通过后，核心在宿主地形入口记录相机和目标。宿主仍绘制一次地形，向早期叠层提供原始颜色和全分辨率深度，也为 RTX 未命中或输出失败提供完整回退。地形阶段结束时记录该目标的颜色和深度。晚期合成以此保护首轮实体的颜色叠层，并将匹配的地形像素直接写为 RTX 颜色。`/rtxremix status` 的 `RTX primary terrain frames` 记录保有地形快照并完成 RTX 合成的帧。关闭宿主整层颜色前，需要验证失败时的回退以及依赖底图的叠层。

### 完整场景提交与宿主回退

同一宿主帧继续采集两轮实体、TESR 和透明层，默认在 `RenderWorldLastEvent` 前提交完整场景。普通 Forge 和未启用 Iris 光影包的 Angelica OpenGL 在首轮实体之后保存宿主颜色和深度，逐像素保护透明地形、第二轮实体及其他宿主绘制造成的变化。Forge 的深度渲染缓冲和 Angelica 的深度纹理使用同一套合成，快照按附件实际精度选择 24 位或 32 位浮点深度。Angelica SDL_GPU、单独启用的批次颜色实验及无法保存快照的帧缓冲沿用首轮后提交。目标变化或错过提交钩子时取消待提交捕获。HUD、手持物和特殊后续绘制仍走宿主入口，Vulkan 窗口只呈现完成宿主合成的图像。

主场景的 `captureFirstPerson` 实验将最终提交延后到标准手臂和手持物绘制之后、屏幕叠层之前。宿主在清除世界深度之前保存颜色和深度，合成时用保存的世界深度，并用手持物的深度和颜色变化保护前景。手持物路径暂用远处实心叶片合成的采样槽位，该帧保留原有地形底图。Forge 接管手绘制、相机处于非标准模式或帧缓冲无法保存时，继续执行宿主绘制和对应的世界提交。标准 `ModelRenderer` 和 Tessellator 部件共用 `RemixEntitySubmitter`，按手持物和世界投影的比例校正模型，使用与世界相同的场景原点和 `VIEW_MODEL` 原生相机类别。 [NVIDIA RemixFirstPersonPass](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/entity/RemixFirstPersonPass.java)

该实验保留 `Tessellator` 的模组顶点接口，箱子沿用当帧宿主深度进行合成。`/rtxremix status` 中的 `late raster composites` 统计完成延后合成的帧。

同帧 RTX 水面使用正常的宿主透明绘制，并在地形透明层入口保存同一帧缓冲的前后颜色和深度。核心按实际绘制的区块网格版本选择水和玻璃，也把未就绪或不能验证覆盖的区块交还宿主。其包围盒深度与已知宿主透明面的深度一起保护重叠像素。相机贴近未就绪区块时，近裁剪面可能切开包围盒，该帧保留宿主透明层。Forge 用原版水体几何确认位置，Celeritas 还比对透明绘制后写入的深度，索引重排沿用同一几何版本。`/rtxremix status` 显示等待或由宿主处理的透明区块占比。主场景在 Celeritas OpenGL 请求水面采集，可以用 `disableWater` 关闭。

每个宿主世界帧至多提交一次 RTX 场景，以当前地形、两轮实体和已覆盖的物理透明材质组成完整帧。水与玻璃的折射深度可以来自其后方的有效命中。已确认的像素使用 RTX 颜色，水岸及机器阴影不再回混宿主色。未知宿主透明物与物理透明重叠时保留宿主合成，因为 RTX 画面缺少未知材质的光学贡献。`deferred water composites` 统计执行了水面合成的帧。原生呈现、时域去噪及帧生成待游戏内核对。未启用主场景时继续使用原有混合路径。

### 物理透明材质

`TranslucentSurface` 统一描述水和玻璃的折射率、透射颜色、测量距离、可选薄壁厚度以及漫反射表层，通过 `MaterialInfoTranslucentEXT` 送入固定版本的 JNI。基材的法线仍由 `MaterialInfo` 绑定。固定 C API `0.16.1` 的透明扩展没有单独的粗糙度参数。实体的普通 Alpha Blend 继续由实例混合状态表示。染色玻璃使用方块图集作为透射贴图，所有染色通过各自的 UV 采样，支持资源包替换；与图集材质和地形网格共用原生引用管理。首批完整方块用 1.50 的折射率和 0.35 方块的透射测量距离。 [NVIDIA 方块透明材质实现](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/texture/BlockTextureManager.java#L605) [固定版本 C API](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/rtxremix-java/native/include/remix_c.h#L303)

主场景加上 `-Drtxremix.gtnh.physicalGlass=true` 后，Forge 按 `RenderBlocks` 实际发出的原版玻璃、玻璃板和冰几何分类。Celeritas 在透明层同时核对四个顶点的图集坐标、几何内侧的方块以及染色元数据，玻璃板单独接受正面和窄边贴图。若发现某个玻璃块有无法识别的面，该块已识别的面也随原版透明层保留。原版冰绑定 `vanilla:ice`，默认 IOR 为 1.31，使用现有透明几何组和玻璃合成支路。致密冰与 Chisel 的 CTM 冰继续走各自的原版入口。

Angelica 的 Pass 1 可通过 `-Drtxremix.gtnh.celeritasTranslucentProvenance=true` 验证宿主网格版本。快照随构建结果传递，并在解释 UV 之前核对候选方块及其一格范围内的方块和元数据。区块边缘另一侧的变化、流水角点附近变化或缺少可信快照时，涉及的旧几何走宿主回退。 [源码与实测范围](UPSTREAM_MAPPING.md#angelica-2243-celeritas-pass-1-透明网格版本归属实验性)

BuildCraft 原油实验把 Forge 流体绘制发出的静止、流动和侧面几何接到同一体积材质通路。Forge 按方块的 Tessellator 范围验证图块。Angelica 用绑定到网格版本的逐面来源和邻格状态验证几何。提交前只保留朝外的边界，继续用宿主网格的流动坡度和 UV。原油和水之间使用独立介质标识。 [上游映射](UPSTREAM_MAPPING.md#buildcraft-原油体积b旧版流体适配)

提交区块顶点时保存该区块及一格邻接边界的介质标识。后续异步转换和上传使用这份数据，对相邻不同介质发出的共面体积边界各向内收 1/4096 方块。水面、冰和原版玻璃参与此处理，无色玻璃的镂空预览保留原坐标。区块发布和退役由核心管理，后续重建读取新的介质数据。

染色玻璃板沿用原版连接后的三维模型，按 1/8 方块的实际厚度作为透明体积提交。原版在直线与部分分岔连接中会重复发出顶面和底面的中心部分。RTX 网格去除完全重叠的中心盖面，并在四向连接时修剪一条横梁的中段，插值保留 UV。侧面、窄边、薄板进出面和原版透明绘制继续保留。不同颜色玻璃板直接相连时的介质边界待实机对照。

无色玻璃和玻璃板从原版镂空层分类。首轮地形保留镂空边框和原本的透空深度，最后一次提交切换到原生透射体积。沿用 NVIDIA 的漫反射表层方式，通过图集 Alpha 保留边框和纹路，透射颜色用单独的光学参数。最终合成检查透明面前的宿主遮挡、首轮深度和后续绘制变化，避免用光追画面覆盖未捕获的前景或后续叠层。区块版本或首轮目标校验失败时沿用镂空网格。

冰、玻璃与水合成使用同一张前景深度与材质分类遮罩，按原版透明绘制前后的颜色、深度及区块版本选用 RTX 的结果。水面保持已有水面合成处理，冰与玻璃直接取 Runtime 输出。未知透明面、后续叠层及深度对不上时保留该像素的宿主画面。这一阶段原版透明层仍绘制一次作为回退。透明层内的复杂遮挡、相邻边界、彩色阴影和真实透射待 RTX 5070 验证。工业材料尚待接入。

`GeometryDepthMask` 的水、染色玻璃和无色玻璃共用同一张 64 位 `GL_RG32F` 深度与分类遮罩，按遮罩对象及有序的区块深度网格身份在静止帧复用；`TerrainComposite` 合成清玻璃时直接实时读取纹理单元 17 上的 `terrainPreviewDepth`，无需把地形深度重复烘焙进 128 位 `GL_RGBA32F` 纹理。带颜色的已覆盖地形预览（`COVERED_WITH_COLOR`）在未开启 vanilla DH 宿主雾化时同样允许已接管的透明层与不透明实体/箱子仅写深度，跳过宿主透明着色与绘制后全屏颜色拷贝。 [遮罩验证](UPSTREAM_MAPPING.md#静止透明地形遮罩复用)

几何分类和 `TerrainAtlas` 共用 `config/rtxremixgtnh-translucent.properties` 中的原版材质规则。玻璃、冰和水可用 `host_raster` 退出物理采集，染色材质和水可按元数据回退。无色玻璃或玻璃板退出采集时，其可见区块保留整层宿主首轮绘制。玻璃板仍使用有两面的体积网格，启用薄壁设置时保留现有体积拓扑及其余光学参数。改写到其他材质 ID 的规则、工业采集及薄壁单面拓扑留待后续接入。 [双方接口与审查记录](GEMINI_HANDOFF.md#8-后续并行开发约定)

`-Drtxremix.gtnh.tessellatorRtxColor=true` 启用同帧提交，并在 Forge 兼容帧缓冲上尝试接管每帧最多四个合格 `Tessellator` 批次。批次仍执行原版深度及 alpha 测试，关闭原版颜色写入。批次共用一套临时快照和 GPU 像素记录。若中间没有其他颜色或深度写入，靠近相机的批次可以覆盖早先批次已标记的像素。合成前核对每个批次的原生发布与深度写入样本，再对照最终宿主颜色、宿主深度及同帧 RTX 深度。通过后，已确认的像素使用 RTX 颜色；失败则恢复实体阶段开始前的颜色与深度，再以原版方式重绘一次实体阶段。额外快照、同步覆盖检查、重绘副作用及 Angelica 批处理仍待实机验证。

## 原生帧生命周期

移植的 `RemixFrameState` 在 JNI 提交后立即记住待呈现帧，单独记录 GL 共享图像是否已取得。宿主为实体、水面和窗口呈现保留共享图像。正常结束时 GL 发出完成信号，宿主在对应线程调用 Present。取图失败后的清理尝试跳过交换链呈现，并使用零等待值。提交或呈现报告错误时，停止在当前会话重试该操作，以免重复执行已被原生端接受的调用。

`RendererFrameCoordinator` 统一持有原生帧状态，串联 1.7.10 的外层世界渲染、不透明地形、实体和透明钩子。不透明阶段最多执行一次，只有已取得共享图像且已完成不透明合成的帧才开放晚期读取，每个阶段最多读取一次。最后一个读取阶段结束后释放离屏帧，缺失钩子由外层世界结束兜底。原生窗口模式持有已提交帧直到窗口呈现。窗口、维度或图集变化时先撤销晚期读取权限，再处理在途帧。原生呈现成功后由核心推进地形网格退役时钟。[NVIDIA 帧协调器](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/a37b3b48602fe990e2672dd3168aa8fe82f9c3b0/renderer-core/src/com/nvidia/rtxremix/core/RendererFrameCoordinator.java)

不透明阶段由核心依次准备宿主目标、结束旧帧、设置原生相机、发布地形与实体、准备场景光照、提交并合成。宿主接口读取 Minecraft 状态、生成发布数据并绘制至目标帧缓冲。若期间发生窗口或资源变更使当前帧失效，核心停止后续阶段；空场景由核心判断是否需要提交退役帧。

`SceneCamera` 从宿主提供的视图矩阵、投影矩阵和插值坐标计算 Remix 相机、场景原点与深度投影。地形、机器、树叶、水面和箱子共用不透明阶段捕获的相机，箱子深度按采集时的原点换算。天空单独捕获，地平线雾沿用最近一次捕获。Forge 读取 OpenGL 矩阵，Angelica 读取 GLSM 矩阵栈。

原生窗口先复制已包含界面的游戏帧缓冲。复制成功才提交可见的 Vulkan 交换。共享图像缺失或复制失败时，只结束待呈现帧并完成互操作释放。若释放也失败，日志保留复制异常及后续释放异常。

`RendererScene` 负责世界切换、暂停、重载和关闭的顺序。宿主钩子先结束在途帧，再按核心要求作废捕获、释放 GL 遮罩和恢复 Minecraft 状态。核心在网格销毁后释放对应材质，最后释放纹理。关闭场景后才销毁宿主互操作资源及 Runtime。独立资源的清理会在前一项失败后继续，日志保留首个错误和后续错误。

## CPU 区块准备

Forge 与 Celeritas 的适配层在核心确认快照有容量后复制游戏顶点。启用 `-Drtxremix.gtnh.asyncTerrain=true` 时，渲染线程以当前图集拆分 Celeritas 植被，再由核心按相机距离将任务交给单个 worker。worker 只调用顶点和法线转换。生物群系读取、材质解析、静态灯采集、GL 遮罩与 JNI 发布留在渲染线程。

`TerrainSectionStore` 按区块段坐标保存已发布资产，并用宿主对象身份和构建版本筛掉旧结果。替换前检查宿主是否已卸载该区块段或场景资源是否已换代。旧资产退役失败时回收本次未发布的资产。Core 清除地形时先结束原生网格生命周期，再由区块段记录释放宿主深度几何。正在上传的旧快照不会移除同坐标后续收到的新快照。外层世界绘制重置区块预算，覆盖检查和场景发布共享该帧剩余名额。[NVIDIA 地形发布协调器](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/a37b3b48602fe990e2672dd3168aa8fe82f9c3b0/renderer-core/src/com/nvidia/rtxremix/minecraft/terrain/ColumnPublicationOrchestrator.java)

`ChunkManager` 为每个区块段持有不透明、树叶和水面的原生网格，负责按场景原点摆放实例、切换远处实心树叶以及隐藏关闭的水面。核心向宿主提供当帧实际提交的各层深度遮罩和图集使用状态。核心按宿主本帧提交的区块版本验证透明覆盖，并在区块替换、退役及重载中释放水面和宿主透明遮罩。GTNH 适配层提供材质选择、群系着色、动画图集、光源采集和 OpenGL 遮罩。

解码队列最多占用 8 个区块段及 32 MiB 的预估转换输出。原始快照队列在 768 个区块段或 96 MiB 达到上限。单个超大区块段可以独占队列。区块重建、卸载、图集重载和世界清理都会作废对应任务。结果只随原捕获记录发布，过期任务完成后直接丢弃。等待提交期间继续沿用旧网格或 Minecraft 画面。

原始快照触及上限时，只保留区块段身份和版本。待队列降至半容量且原生网格可发布时，每帧最多请求 4 个区块重建。两个后端共用 1.7.10 的 `RenderGlobal.markBlocksForUpdate`，Angelica 2.2.43 将该调用转到 Celeritas 区域调度。这个适配采用上游 `BlockDataQueue` 和 `ChunkManager` 的超量后重新采集原则。GTNH 的原始缓冲在渲染线程接收，采集时不等待本帧的队列消费。

方块图集重拼会作废之前的快照和准备任务，并暂停地形捕获与光追合成。结束在途帧后，本次重载释放旧地形网格及其图集、地形深度几何和方块灯，并清除旧覆盖状态。正常资源刷新会调用 `RenderGlobal.loadRenderers`，该调用完成后确认对应图集版本。只有图集重拼而缺少游戏侧重建时，Mod 会在下一帧世界渲染前补发一次。Forge 重建渲染器，Angelica 2.2.43 的同一调用会关闭旧 Celeritas 区块调度器并创建新调度器。连续重拼共用一次重建，重建期间发生的新重拼保留待处理状态。

每代图集由 `TerrainAtlas` 持有基础颜色、LabPBR 通道、动画状态和核心返回的材质引用。基础颜色及不透明、镂空材质就绪后才能发布该代图集。GL 图像尚未分配时保留排队区块和原版渲染。创建中途失败会回收已取得的资源。

地形图集和植被散射、水面、箱子及天空穹顶的纹理由场景级 `RemixTextureStore` 登记。材质创建时按 facade 描述解析颜色、法线和各扩展通道，记录每张纹理的引用。图集动画继续更新当前图集句柄。最后一个材质或穹顶光源引用释放后才能销毁纹理。原生纹理释放失败时保留记录，会话关闭时可重试。

## 光源资源

`RendererScene` 按地形和天空作用域持有 `RemixLightStore`。注册表将方块灯、机器面板灯、太阳、月亮和方向性天光映射到稳定 ID，原生创建、逐帧提交与释放统一经存储。强度、朝向或原点变化时，用同一 `hash` 重建分析光源。GTNH 适配器提供选灯规则和光源描述，场景在图集重载时清理地形灯，在换世界或关闭时同时清理两个作用域。 [NVIDIA 光源存储](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft/blob/d5f4a4b7b68fa1412ae96215895c7f989ff8f0c8/renderer-core/src/com/nvidia/rtxremix/minecraft/asset/RemixLightStore.java)

天空穹顶由核心场景管理。存储从 `LightInfoDomeEXT` 取得环境图引用，先销毁光源再释放纹理。销毁失败时会保留句柄与纹理引用。大气天空原地更新现有环境图，维度简化天空使用替换策略。

`EntityLights` 在每次原生世界提交前更新独立的灯光注册表。每盏灯用实体 ID 和发光槽匹配已有句柄，移动时以当前场景原点和插值位置更新。掉落物移除、换手或熄灭后，该槽从注册表退役。切换世界或重载资源时由场景生命周期释放原生灯。Angelica 的动态光源区块重建抑制继续用于 RTX 场景。

## 合成深度

不透明地形、箱子和水面共用核心帧协调器的深度记录。不透明合成成功后，核心才向需要深度的晚期阶段登记对应目标。记录绑定当前帧、帧缓冲、尺寸和深度附件。Forge 重放和 Celeritas 透明层前后复制各自持有当次捕获标识，即使下一帧使用相同目标，旧捕获也无法提交。宿主执行帧缓冲检查、深度复制、几何遮罩和合成绘制。多重采样目标沿用原版画面。 [OpenGL 4.6 规范](https://registry.khronos.org/OpenGL/specs/gl/glspec46.core.pdf)

Forge 透明阶段先在独立深度帧缓冲重放原版透明绘制，再执行原版颜色绘制。准备或恢复深度状态失败时只保留颜色绘制。原版绘制自身抛出的异常会保留并向上传递。

Angelica 2.2.43 的 Celeritas 透明阶段会写入主帧缓冲的深度，也会发送模组事件。启用 `-Drtxremix.gtnh.celeritasWater=true` 时，透明阶段前后各复制一次深度，只调用宿主透明绘制一次。采集适配器从 Compact 或 Vanilla-like 的透明四边形中筛选水面，要求每个顶点的 UV 都匹配同一张原版水贴图，并确认该面朝内相邻的方块是原版静水或流水。有效表面进入共用的水面材质与合成机制，并沿用 Forge 的群系配置。其他透明表面保持宿主颜色。缺少匹配深度或透明缓冲超出单表面的现有 4 MiB 上限时，仍显示宿主水面。

## 持久实体部件

`RetainedEntityPartRegistry` 在渲染线程按对象标识和稳定部件槽位保存实例。Forge 箱子适配器以箱体、盖和锁扣作为槽位，继续共享已有材质与网格缓存。启用 `-Drtxremix.gtnh.retainedChests=true` 后，实例只在部件首次出现、变换变化或网格替换时调用 JNI。每帧移除未捕获的部件，世界切换和资源重载清理注册表。持续使用上一帧 TESR 捕获结果，并在提交时将位移换算到当前相机原点。默认保留原有逐帧提交。

多个箱子的同一个模型部件可以共享核心网格，各自保留独立的变换和实例句柄。地形、箱子和云影共用进程级网格 ID 分配。世界切换移除箱子实例，保留网格与材质供下一个世界复用。资源重载和会话关闭依次释放实例、网格、材质、箱子贴图。核心会阻止释放仍被实例引用的网格和仍被网格引用的材质。

Angelica 2.2.43 的箱子捕获由 `-Drtxremix.gtnh.angelicaChests=true` 启用。TESR 调度方法在执行期间提供方块实体身份，适配器从 `ModelChest.renderAll` 或 Angelica 的 `VanillaModelMeshes.renderChest` 取得模型和姿态。缓存路径按资源名查找宿主载入的贴图，普通路径读取宿主当前绑定。相机基矩阵和当前模型矩阵都读取 Angelica 的 GLSM 矩阵栈。两路共用箱子部件、材质、深度遮罩和上一帧提交机制，宿主仍执行原有绘制。绕过这两个模型入口的 TESR 继续走宿主路径。

静态地形、箱子和通用实体共用核心的 `MeshUploader`。四边形借用会话级 `QuadIndexBuffer`，独立三角形按其实际顶点顺序生成 RTX 绕序。宿主写入转换后的顶点并提供材质。核心检查完整面、计算网格字节数并创建原生网格。核心按各路径的绕序生成深度顶点，宿主创建 GL 缓冲。深度上传失败时核心回收本次尚未发布的原生网格。

## 云影资源

云影 worker 生成瓦片的顶点和索引。渲染线程只接受仍匹配当前瓦片请求的结果，每帧最多发布一个新网格。瓦片移出范围后释放网格，天气变化时先创建替换网格，再释放旧网格。云影网格共用场景材质，世界切换或关闭云影时作废待处理请求并释放网格，关闭会话时再释放材质。失败的网格释放由场景保留，后续清理可以重试。

### Distant Horizons

DH 负责远景几何、光照与雾。只有主世界不透明阶段实际执行 DH 应用着色器后，RemixSession 才在 Angelica 首次地形评估时记录当前目标。TerrainComposite 在光线未命中时保留同帧同附件背景。晚合成仅从已有的不透明颜色快照读取渐变带，保持近景深度和后续绘制的遮挡顺序。帧开始时清除记录。详见 [上游映射](UPSTREAM_MAPPING.md#distant-horizons-远景合成)。

### DH 远景光追

DistantMeshSource 在 DH 上传时快照，DistantScene 按本帧可见缓冲复用网格。区块边界移动时仅重新裁剪可能相交的网格。每帧处理预算为约 16000 个输入面，按整缓冲计，驻留上限 240000 个面。连续 12 帧未见后延迟回收。实体地形使用顶点色，远水沿用合并后的大面，复用 TerrainScene 的水材质及世界坐标波纹。TerrainComposite 仅在宿主未占用且颜色未被后绘制修改的远处接收额外光追命中。近景继续使用已有判定。

### DH 深度

主视图复制远景颜色时借用同帧 DH 深度纹理及其投影系数。合成器在纹理单元 19 读取真实可见面，比较光追深度，完成后恢复绑定。两者偏差超过 0.65 格或距离的 0.8% 中较大者时保留宿主颜色。未改写宿主深度，帧结束丢弃借用引用。

### 分层远景合成

地平线光栅层在绘制近景之前生成。DistantLighting 根据材质与摄像机相对位置调整覆盖率，天空和太阳来自当帧 RTX 环境。TerrainComposite 在单元 19、20 借用 DH 的深度和颜色，先核对近景及覆盖物，再比较 DH 与光追命中的观察空间距离。匹配时使用 RTX，其他有效不透明像素使用 DH 自己的颜色和简化屏幕空间阴影。水面沿用独立透明阶段和折射材质。所有借用的纹理绑定在绘制后恢复，帧结束丢弃引用。

DH 地形程序绑定期间使用单元 21 读取 SkyAtmosphere 的光照纹理。远水根据反射方向采样天空，按像素在水面的覆盖范围衰减法线扰动。光照纹理尚未生成时使用地平线颜色。GlDhTerrainShaderProgram 的 bind 和 unbind 均调用父类，重复绑定只保存首次的纹理和采样器状态。RTX 接管渐变时跳过 preview8 片元内原有的球形裁剪，避免两次抖动。

对宿主已验证的水面，使用区块方形边界的水平距离，在有效半径的 68% 至 97% 逐渐混合 DH 图层。限制相对距离和高度差以容纳约 1/9 格的水面偏移。仅改变颜色，不改宿主深度。DH 纹理不携带材质编号，同高度处仍可能混入岸边颜色。

### 陆地交界的光照连续性

DistantScene 在宿主区块方形外保留 64 格的陆地网格，保留跨过边缘的整面，水面独立提交。相机跨区块时同时检查内外边界。TerrainComposite 在有效视距 68% 至 100% 内仅对深度接近的不透明地形混合，外侧 52 格逐步降低光追亮度差的权重。外侧留出相机相对区块中心的移动余量。分层时跳过仅验证宿主的整帧直出优化。

### DH 局部接缝与实例可见性（2026-12-13）

DistantScene 以当前区块中心和圆形裁剪半径计算边界。新网格从裁剪后的水平面记录 8×8 陆地和水面占用，每帧只从已提交的网格汇总半径外 8 格的 64 个方向。TerrainComposite 插值相邻方向，缺少对应材质时才向同深度 DH 图层过渡。远处的光追命中独立检查视深。当前帧未采集的持久实例立即隐藏，允许之后复用缓存。默认上限 200 万面，每帧以 6.4 万源面为上传目标，整块上传可能超出该目标。默认 DH 光追远平面 2048 格。

### DH 水面（2026-12-13）

网格构建时为实际提交的水面顶面缓存三角形。可见列表控制 GeometryDepthMask 的远景绘制。直接和混合合成都先验证水面，再走不透明地形的深度匹配。纹理单元 21 随合成恢复，视距、面数预算和陆地逻辑保持不变。

### 多对象提前接管（2026-12-13）

EarlyEntityProbe 按对象身份记录当前姿态，按纹理共享 Angelica 层验证。普通渲染建立所有者集合，后续帧的提交数量、目标附件和 GPU 覆盖共同决定能否跳过不透明宿主绘制。宿主仍构建回退命令，GPU 条件失败时同帧执行。实体与箱子走独立的提交器，GT 基础机器走静态区段网格和动态纹理更新。

## 私人维度天空

Personal Space 的普通天空与主世界共用 SkyAtmosphere、太阳圆盘和倾角。时间仍由维度提供。体积云和云影共用同一帧天气参数，云量变化立即刷新云图。

TerrainComposite 的夜间镂空修正只在片段内保留九个 2×2 深度块。边缘检测与前景筛选共享这些值，探测更远天空时仍按需读深度，无跨帧状态。

DH 降分辨率合成在远水判定后检查全分辨率轮廓。树冠边界由 DH 层稳定着色，连续面保留 RTX 匹配，天空侧保留宿主背景。此路径不保存历史帧。

## 2026-12-18 · DLSS 地形轮廓稳定性

RemixSession 根据 upscalerType 控制 TerrainComposite 的轮廓判定。显示分辨率的光栅深度决定边缘覆盖，重建颜色提供光照。夜间参考色也从显示网格选取。未引入历史缓存或 CPU 回读。

DLSS 下 DH 地形优先保留显示位置的重建颜色。相邻主射线只验证覆盖。非重建路径仍按 lodSilhouette 选择 DH 层。

### 2026-12-19 夜间多层剪裁

TerrainComposite.displayEdge 仅对 DLSS（含 DLAA）夜景中的深度突变放宽阈值至 1.06。layeredCutout 沿八方向取距 1、2、4 的显示网格样本，用未命中的亮样本和有宿主覆盖的暗样本估算混合比例。候选色偏离两者连线时降低权重。整帧实验在 GPU 覆盖证明和手持物检查之后输出原始 RTX RGB，保留宿主深度，绕过可见天空、DH 过渡和空气透视合成。

## 2026-12-20 · 时域重建的显示覆盖

DLSS、DLAA 与 TAA-U 由 GraphicsSettings.reconstructedColor 在启动和切换时统一识别。宿主画面、手持物、后绘内容、形状及区段验证仍优先。已验证的宿主表面即使深度连续，也可能是多层树叶。夜间将当前主射线的天空未命中按 8×8 汇总到 R8 纹理，四次 gather 覆盖附近 4×4 个单元。用显示网格上的冷色亮样本与暗色表面判断混色，保护暖光、高亮和绿叶。无跨帧历史或 CPU 读回。纹理随深度尺寸重建，复用合成状态保存，随会话释放。

DH 在实际深度钩子可用且 Remix 正在处理地表时停止偏移顶点，保留 DH 的颜色历史和用户设置。所有可见缓冲均成功提交时，裁剪半径外再留 8 格余量，使用 DH 不透明覆盖或实际水面遮罩确定可见性。缺失、超预算及重试帧沿用深度匹配。

## Pass 0 可选对象扩展

EarlyEntityProbe 按模型的实际部件列表计算发布总数。池化数组只提供容量，观察和提交均使用当前模型的长度。普通帧逐件匹配姿态、几何和材质后，提前帧仍需同一对象、纹理层及 GPU 证明。双箱由负坐标侧作为唯一提交者，配对双方必须在本帧列表内且相互指向。换搭档后重新学习。GT 仓室只复用已通过地形覆盖检查的区段，没有新增 TESR 绘制。

## Angelica 地形与方块实体分派（2026-12-21）

初次检查由 ChunkManager.opaqueStatus 同时返回宿主区段覆盖及光学材质状态。RemixSession 在每次不透明地形开始时重置光学标志，独立检查透明绘制列表，提交后仍重新读取区段归属。Forge 继续通过 coversOpaque 使用普通覆盖语义。

Angelica 的 solid 和 cutout_mipped 共享一次提前提交机会。CeleritasTerrainDrawMixin 传入当前渲染器的 blockEntityIterator，EarlyEntityProbe 在同帧将候选归为已裁剪、仅地形、待验证模型或未知。BlockEntityCandidates 只保留待核对的模型，帧开始和失效时清空。距离取调度器的插值坐标及每个对象的上限。对静态对象，区段和缓存包围盒必须同时不可见才能靠视野排除。Viewport 使用六个 double 的最小和最大坐标重载。全局对象也在检查范围内。

完整覆盖且无潜在混合绘制时，可取消因方块实体预留的地形颜色和局部覆盖表。混合场景仍绘制宿主深度并保留后续透明合成。完全通过提前提交的场景继续用 GL_QUERY_WAIT_INVERTED 为本帧宿主地形和匹配的模型批次提供 GPU 回退。提前提交消耗了捕获但未建立查询时直接执行完整宿主绘制。客户端没有增加同步查询或跨帧可见性缓存。

### 2026-12-22 · 宿主覆盖表

`TerrainComposite` 记录自身 GL 缓冲区最后收到的列位图。摄像机、眼点和网格原点仍独立逐帧绑定，区块可见性与资源就绪判定仍在当前帧完成。

启动后通过现有 Runtime API 请求 G-buffer Ray Query 执行阶段，不改采样、DLSS、反弹或材质。
