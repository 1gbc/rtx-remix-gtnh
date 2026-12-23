# GTNH 2.9.3 本地分支的七轮渲染修改

本分支配对 Minecraft 1.7.10、RTX Remix Runtime 2555bbc3 和 C API 0.19.0。保留作者的版本号 0.1.0-alpha.1，通过提交号和 JAR 哈希区分构建。这里记录本地改动，供后续复核。主线的 RTX 5070 验收项仍以 GOAL.md 为准。

## 本机最终选择

完整七轮实测后，另以 `e74782f321978195633298116d0e25920e85739e` 构建 E9，JAR SHA-256 为 `24FB40AA3F4CFB17E3081D97D01F990531AEFBBBBDC115432F7B79D9B1CADE3F`。本机采用 E9，前面的 ccf6ba5 记录用于完整候选对照。

- 恢复 559f74b 的 TerrainComposite、GeometryDepthMask、GlInterop 和对应的 RenderOwnershipProbe。三组合计 14 个发布类与作者包逐字节一致。AtlasMaterials 恢复原金属度纹理绑定。放弃本次加上的局部限亮、深度容差、日光快速分支、静止回退蒙版复用与呈现合并。作者已有的 DLSS 轮廓、夜间漏色及 DH 修正仍在。
- 保留区段调度、图集索引与动画、透明面片去重、薄玻璃内部端面、灯光归并和排序、实体拓扑与缓存、缩放状态失效及离屏重试。RemixSession 沿用作者呈现顺序，扩展可选的帧统计。未降低灯光、反弹或分辨率设置。
- 356 项单测通过。实际 GTNH 隔离进程加载 JAR、0.19.0、2555bbc3、34 个 SDK 模块并确认 RTX 像素，正常退出。生产目录安装的是相同 JAR。已核对原生模块和 17 项资源配置。测试探针、自动化控制和测试计时参数均留在生产实例之外。

| 机位 | 平均 FPS | 变化 | P50 ms | P95 ms | P99 ms | GPU 占用 | 显存峰值 MiB |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 初始玻璃 · 540 帧 | 30.783 → 34.965 | +13.6% | 32.610 → 28.762 | 38.266 → 33.428 | 39.800 → 35.002 | 98.6% → 98.7% | 8925 → 8015 |
| 缩放后远景 · 420 帧 | 26.923 → 26.887 | -0.1% | 37.268 → 37.451 | 40.703 → 39.920 | 42.657 → 41.240 | 85.5% → 86.2% | 10959 → 10285 |
| 缩放后玻璃 · 540 帧 | 19.970 → 19.909 | -0.3% | 49.912 → 49.985 | 53.976 → 52.801 | 56.301 → 54.168 | 88.5% → 89.1% | 11059 → 10211 |

初始玻璃基线和优化版均从 2493×1417 启动。缩放后两组以同分辨率输出和 1446×822 内部深度对照。原版与优化版的启动尺寸、窗口变化过程、GPU 后台负载和驻留区段数量存在差异。三组 P99 均缩短，缩放后的平均 FPS 差异小于 0.4%。中间尺寸的过渡样本仍有约 250 ms 的长帧。未据此断言全部场景的帧率和画质提高。

单帧检查未充分复现远处楼体的动态闪烁。GTNH 2.9.3 的 MCPF 薄玻璃兼容告警和 DLSS-NR 查询告警仍在。此本地选择未经过主线上游审查，未发布。

## Upstream Reference

| 项目 | 本地核对的提交 | 用途 |
| --- | --- | --- |
| Alivn-chao/rtx-remix-gtnh | `559f74bc4c85e1e8314cccd8bb74d6597c3e572a` | codex/frame-pacing 拉取时的分支头，与 `0211d103a5e915686788657490def5ec3ca62a93` 仅差 GOAL.md |
| 前两轮独立修改 | `ac4c81ffcec29092dd53e2bb31ce36df273f8499` | 部分区段调度、图集、面片和灯光逻辑按新版重新适配 |
| NVIDIAGameWorks/rtx-remix-minecraft | `bf4d8711020e01953bed13fa0eb13122ae79190e` | 配套接口、JNI、运行时版本、渲染职责 |
| NVIDIAGameWorks/rtx-remix-minecraft | `9ead8c2b959d5f12287f2120dc237d29a19b179f` | 比较可复用的公共渲染逻辑 |
| NVIDIAGameWorks/dxvk-remix | `a437ee8c763e95442150ef28d39077a7bd6b866a` | 公开源码参照。实际运行库版本以 Packman 哈希、加载模块和 DXVK 日志为准 |
| GTNewHorizons/Angelica | `2b46b4f602dfd7c6b5dd67f42acd853adfa1d9c6` | 参考实现另与本机 2.2.53 JAR 的签名核对 |
| GTNewHorizons/GT5-Unofficial | `bb00f3f1023e20d3cce84cf09abb442d22a3a5a5` | 多层机器外壳和发光贴面 |
| GTNewHorizons/Applied-Energistics-2-Unofficial | `b61ed2ce5254b4608d365ebf62dfbd54ad13f760` | 线缆与状态显示 |

## Reference Files

- 配套 NVIDIA 的 `rtxremix-java/src/com/nvidia/rtxremix/RemixAPI.java`、`RemixBridge.java` 和 `rtxremix-java/native/remixbridge.cpp` 约束资源格式、句柄、导出接口和生命周期。本次沿用原生产桥。
- 同一仓库 `renderer-core/src/com/nvidia/rtxremix/minecraft/` 下的 `terrain/ChunkManager.java` 的 draw、`terrain/TerrainLightReconciler.java` 的 reconcile、drain 和 retire、`texture/AtlasAnimationForwarder.java` 的 addPatch 和 flush、`entity/RemixEntitySubmitter.java` 的 submitEntity 和 buildIndices 分别对应驻留、灯光更新、图集动画及三角带绕序。
- NVIDIA 的 `versions/1.21.1/minecraft/main/java/com/nvidia/rtxremix/minecraft/gl/GlInterop.java` 的 importVulkanSemaphore 和 validateSemaphoreHandles 用于核对信号量所有权。GTNH 的 GL 状态和窗口由 LWJGL3ify 及 Angelica 共同管理。
- 各工程 `src/main/java/` 下的 `com/prupe/mcpatcher/ctm/GlassPaneRenderer.java` 的 setupPaneEdges、`gregtech/common/render/GTRenderedTexture.java` 的 renderXPos 等六个面、`appeng/parts/networking/PartCableSmart.java` 的 renderStatic 和 powerRender 是保留有意叠层的依据。Et Futurum Requiem 2.6.68-GTNH 的 MixinRenderBlocks.loadReflectionData 调用旧版反射签名，Angelica 2.2.53 提供的实例方法需要 IBlockAccess。

## Porting Strategy

下列变更表对应完整候选。最终交付所保留的部分见文首。

| 轮次与提交 | 分类 | 做法 |
| --- | --- | --- |
| 1 · `225502f` | B、C | SectionCapture 在共享帧预算内一次挑选最近的四个任务，同距保留原有次序。异步完成检查只走在途任务。AtlasCellUsage 只在消费时合并稀疏和密集掩码 |
| 2 · `2e36dda` | C、E | AtlasSpriteIndex 按占用行缩小查询范围。复用贴花查找。面片去重在哈希命中后比较完整数据。机器灯按现有覆盖距离预筛，保留拉长面跨越边界的情况 |
| 3 · `bd1402e` | E | 可选的 `-Drtxremix.gtnh.frameStats=true` 记录上传积压、透明接管和回退原因，默认关闭。tools/Summarize-FrameSamples.py 按实际记录区间对齐 GPU 采样 |
| 4 · `72b7299`、`3e82bf4` | C、D、E | TerrainComposite 处理远景仅改 alpha 的情况，区分深度量化误差和真实前景。物理透明层去重受材质及染色分组约束。仅清理上下同色相接的窄柱内部端面。灯光同一标识的冲突按固定规则处理 |
| 5 · `b0f0002` | B、E | 按 NVIDIA 三角带绕序适配 Tessellator，另支持扇形和四边形带。实体模板缓存复核原始数据、标志和颜色。复用已验证的深度部件，失败清理当帧捕获 |
| 6 · `2212574` | A、B、E | GL 和 Native Present 共享复制及 alpha 标志所需状态，恢复独立的裁剪状态。部分导入失败释放信号量，尺寸改变后重新确认帧归属，失败的窗口变更延后重试 |
| 7 · `dc853f6`、`ccf6ba5` | B、C、D | 已证实同一平面时跳过日光边缘搜索。普通灯与强调灯分开，先比较压缩后的距离，再精确细分同值组。仅省略全零金属度平面。静止时单独复用双面透明回退深度 |

## Required Differences

Forge 1.7.10 的宿主仍画未覆盖几何、部分透明材质和 HUD。只有当前帧已经证实归属的像素可使用快速路径。非同一透明绘制阶段仅 alpha 变化时允许保留对应的 RTX 颜色，玻璃及水面绘制阶段保留 RGBA 检查，保护暗水反射。轮廓修正仅处理深度和周边颜色共同支持的异常亮边，避免整体压暗反光。待上游能为这些像素提供逐样本覆盖证据，再撤掉局部判定。

同色玻璃板使用带一格邻接信息的只读区段快照。不同染色、缺邻区、无法确认或仅含端面的批次保留。此处只影响 RTX 网格，Et Futurum 与 Angelica 的宿主反射错误仍需在相应模组中解决。若宿主消除重复端面即可撤掉该适配。

相机位置、投影、尺寸、深度状态、面片对象次序、扩张模式和剔除方式共同约束复用。存在待解析区段时重新绘制双面回退深度。水体、双面回退和分类表面不共享缓存结果。保留已有 `rtxremix.gtnh.reuseTranslucentMasks` 开关，未给生产实例追加任何采样参数。

保留图集非零金属度数据、动画哈希、灯光数量上限、间接反弹设置和几何驻留规则。未更改 JNI、C API、驱动、材质包或硬件对应的采样选项。未强制开启实验性第一人称、全场景接管或帧生成。

## Tests

以下为完整候选的测量记录。

- Java 25 环境以 2.9.3 实例的 Angelica 及 GTNHLib 补足 compileOnly 依赖。Gradle Wrapper 的 test 和 reobfJar 通过。主工程 257 项、renderer-core 99 项，零失败、零跳过。代码提交为 `ccf6ba51f0c6fd4b1571852c8ebacbac234e220a`，配套 JAR 的 SHA-256 为 `0E4503417876C59E52E5E4F8291217E3C3EEC2818EC66D6113C6A645728AB721`。
- CPU 比较中，768 盏灯预算下的 131,387 条选择记录二进制一致。4,096 个普通候选灯的排序中位数从 782.9 降至 393.8 微秒，512 个候选灯则从 23.5 增至 24.9 微秒。
- JDK 21 的 OpenGL 4.5 离屏检查通过，覆盖深度、透明、暗水、天空轮廓、状态恢复及缓存失效。相同输入下交错运行的合成阶段，窗口为 2493×1417，光追深度为 1446×822，玻璃占画面 1/5 时的中位数从 523.3 降至 488.4 微秒，玻璃占 3/4 时从 514.0 增至 522.2 微秒。该检查是合成阶段的模拟负载，不能推导完整游戏帧率。
- Windows 10、7800X3D、RTX 4070 Ti、驱动 581.42，复制的 GTNH 2.9.3 真实游戏进程，Native Present、DLSS 自动、RR 配置开启、FG 关闭、16 区块视距、0 至 2 次间接反弹、768 个方块灯。对照和完整候选均从各自隔离的 remix-sdk 加载相同的一组 34 个 SDK 模块，外加系统 d3d9。两者都打印 0.19.0 与 2555bbc3、确认实际光追像素且正常退出。两边同时存在 DLSS-NR 查询 0xbad00010 和 Et Futurum 旧 CTM 签名不匹配提示。

| 机位与输出 | 作者版 → 完整候选 FPS | P50 ms | P95 ms | P99 ms |
| --- | --- | --- | --- | --- |
| 启动玻璃 1920×1057 | 36.844 → 37.058 | 27.890 → 27.534 | 33.508 → 32.924 | 36.143 → 34.468 |
| 缩放后远景 2493×1417 | 26.923 → 23.821 | 37.268 → 42.348 | 40.703 → 46.470 | 42.657 → 48.176 |
| 缩放后玻璃 2493×1417 | 19.970 → 19.376 | 49.912 → 51.572 | 53.976 → 57.745 | 56.301 → 60.432 |

每组 420 或 540 帧。两进程在同一台机器依次启动，缩放时经过的中间窗口尺寸、GPU 背景负载、焦点及区段数存在差异。完整候选的高分辨率回退有明确记录，尚不能归因到某一处代码。初次读数小幅改善不足以判定整体提速。

未做长时压力、反复换维、每种 GT/AE2 机器、完整 GL 游戏后端、帧生成和 RTX 5070 验收。本机正常配置中的光追混合显示与离屏测试分开记录。原截图中的闪点和白边未在同一相机运动下复现。此为独立本地交付，未做 Gemini 交叉审查、合入主线或发布。

## 2.9.3 视距 16 的区段流送补充

- **Upstream Reference / Reference Files** 沿用上表与原生桥。基于本地 `be81de60ad345d814f0512b0bfa40781eb83ae76`。另核对配对版 NVIDIA renderer-core 的 terrain/capture/DirectQuadWriter.writeFluidQuad、HardcodedVertex.packHalf2x16 及 Angelica 2.2.53 的 RenderSectionManager.updateChunks、submitRebuildTasks、RenderRegionManager.delete。
- **Porting Strategy / Required Differences** B、C、E。Angelica 异步交付逐区段网格，原光追色与宿主预览之间有可见的交接边界。保留现有纹理边界格式，限定无动画、全不透明、等色等朝向的静态整面拼接。着色器按世界位置记录交接，在宿主有颜色时混合，独立处理天空轮廓的异常亮点。合并深度绘制并在等待 Vulkan 之前提交宿主遮罩。只有已核对版本默认在视距至少 12、队列清空后预备附近不可见网格。保留原显式开关。
- **Tests** 365 项 JVM 测试、GL 归属探针、reobfJar 通过。首个隔离构建暴露 LWJGL3ify 会单独转换内部类，已给 Page 补上标记。安装包 SHA-256 为 `F69D3DBEAC779470E424E4E96F820C0052E59EBFAE55A9A871A0C59066D50706`。RTX 4070 Ti、2560×1440、视距 16、DLSS 自动、RR 开、FG 关，保存副本同机位静止 160 帧 62.28 FPS，首次扫视 210 帧 44.67 FPS，移动 180 帧 54.86 FPS。扫视最长 263.8 ms，未达 100 FPS。短测不覆盖连续远景闪烁。保留 Et Futurum 薄玻璃与 Angelica 的反射接口告警。独立本地构建，未交叉审查或合入主线。

## 静态合并面的图集边界

- **Upstream Reference / Reference Files** NVIDIA rtx-remix-minecraft `bf4d8711020e01953bed13fa0eb13122ae79190e` 的 `BlockMeshBuilder`、`DirectQuadWriter`、`HardcodedVertex` 和 `remix_c.h`。C API 0.19.0 只在表面显式声明 `TEXCOORD_BOUNDS` 时读取顶点中的图集边界。
- **Porting Strategy / Required Differences** B。GTNH 的同一网格允许普通面与重复面共存。仅在实际合并时标记表面，按材质拆分时保留标记，通过 MeshUploader 原样传入桥接层。普通四边形保留双零边界，其他上传者默认无标记。
- **Tests** 旧实现将三组表面的标记全部传为零，修复后按普通、合并、普通顺序传出 0、1、0。366 项 JVM 测试及 reobfJar 通过。隔离副本使用 2555bbc3、2560×1440、视距 16，确认道路、建筑饰带和人行道恢复原有纹理，合并保持启用。未改 Runtime 或资源包。

## 玻璃、动画与首次转向

- **Upstream Reference / Reference Files** 沿用上表的 NVIDIA rtx-remix-minecraft `bf4d8711020e01953bed13fa0eb13122ae79190e`。核对 renderer-core 下的 texture/BlockTextureManager.buildSprites、entity/EntityTextureSource.loadTexture、light/RetainedLightRegistry.touch 和 draw，以及 1.21.1 的 MinecraftEntityTextureSource.loadTexture。另查 GalaxySpace 1.1.144.4-GTNH 的 ClientProxy、RenderRocket，Galacticraft 3.4.41-GTNH 的 AsteroidsModuleClient、RenderTier3Rocket.renderSpaceship 和 MC 1.7.10 的 TextureManager.loadTexture、SimpleTexture.loadTexture、TextureUtil.uploadTexture。
- **Porting Strategy / Required Differences** B/C。按实际用到的方块和元数据收集连接纹理，每次捕获复核基础图标，重建图集时随 TerrainOptics 清空。相邻面的邻居校验只在单次捕获内复用。相同区段快照序列可复用动画格子的并集，静态平铺坐标不参与动画上传。光源筛选复用分区索引，保留距离排序、配额和原生灯生命周期。
- **GTNH 特有适配** E。首次转向时，两个模组在宿主绘制阶段同步解码火箭 PNG，早于 Remix 读取实体材质。只为已加载的对应实体逐张后台解码，注册仍在渲染线程，带元数据的纹理和后续重载沿用游戏原流程。升级模组后需核对注册类与资源路径。
- **Tests** 374 项 JVM 测试和 reobfJar 通过。RTX 4070 Ti 在上节同一副本和画质下对照 `9d8d3d8`，两次均启用 JFR。静止 55.5 → 64.1、首次转向 39.9 → 46.9、移动并转向 49.1 → 52.2、街景 50.5 → 47.2 FPS。转向最长帧 281.7 → 50.1 ms。仅为短测，街景有回退，未达稳定 100 FPS。道路和饰带无串图，日志仍有 Et Futurum 调用 Angelica 薄玻璃接口的兼容警告。本轮未做 RTX 5070、额外离屏测试或交叉审查。
