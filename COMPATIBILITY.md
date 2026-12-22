# 兼容性记录

> [本地七轮优化记录](LOCAL_2555BBC3.md)  ·  GTNH 2.9.3、Win10、Angelica 2.2.53 与 2555bbc3 的兼容性。

### 2026-12-20 天体、阴云、DH 雨滴与 DH 夜空修复验证

- 目标环境：GTNH 2.9.0、Angelica 2.2.43、LWJGL3ify 3.0.42 与 Runtime `2555bbc3`（C API `0.19.0`）；旧版 Runtime 不能只换此 JAR。
- 自定义天空处理器、无天空及非地表维度继续由宿主绘制（Personal Space 白名单仍经处理器检查）；`-Drtxremix.gtnh.nativeRtxSky=false` 可恢复旧背景路径。
- 自定义 `localtonemap.shadows` 优先于雨天与雷暴层；独立档位验证需使用自定义预设（`rtx.graphicsPreset=4`）并核对实际主深度分辨率。
- DH 开启与关闭均已通过自定义预设 Native / DLSS Quality / DLSS Perf 夜空月亮、小雨/大雨/雷暴、降雪、洞穴与水下全套实机复核，DH Pass 1 清零天空 alpha 不再触发夜空回退，DH 远山雨天折射不再出现黑白竖条纹。

### 上游 1.21.1 全量天空、光照、配置层与 2555bbc3 实机验证（2026-12-20）

RTX 5070（驱动 621.24）、GTNH 2.9.0、Angelica 2.2.43、Runtime `2555bbc3`（C API `0.19.0`）、1280×720 Native Present。

- **初始化与运行时**：启动日志确认加载 C API `0.19.0`（`d3d9.dll` + `usdg.dll` + `remixbridge.dll`）、3D 太阳/8 相月亮/星空网格、10 个官方 `minecraft-logic/confs` 动态配置层及体积云天空穹顶。
- **昼间与水面/玻璃/白云**：修复 `sky_atmosphere.comp` Pass 3 穹顶 Alpha（强制 `1.0`）后，原生 RTX 天空白云透亮自然，方块/铁栏杆/树叶与天空交界无白边，河道水面与清/染色玻璃保持自然天光倒影且亮度与基线匹配（`fullY 120.1 vs 121.3`、`waterY 112.8 vs 114.4`、`stoneY 97.9 vs 98.4`、`cherryY 93.9 vs 94.3`）。
- **夜间 16 模式（Native / TAA-U / DLSS Auto..Perf + RR + FG2x）**：`night.conf` 自动生效（柔化夜间泛光与曝光上限），树冠蓝边全模式 `0`，月光云层与树冠过渡平滑自然。
- **维度切换与重载**：主世界 -> 下界（`dim=-1`）-> 返回主世界、资源重载、窗口缩放、退回主菜单与重进存档 11/11 步全部通过；支持 `-Drtxremix.gtnh.nativeRtxSky=false` 一键切回 OpenGL 背景天空。详数见 [基准对照](BENCHMARKS.md#2026-12-20-上游-1211-全量天空光照与-2555bbc3-实机对照)。

### 上游 1.0 天空穹顶与 DLSS 方块-天空边缘（2026-12-20）

RTX 5070（驱动 621.24）、GTNH 2.9.0、Angelica 2.2.43、Runtime `a00da12a`（C API `0.16.1`）、1280×720 Native Present。将 `skyDome` 曝光由旧版 `14.9×`（昼）/ `3.36×`（夜）恢复为高版本自然 `1.0`，并将夜间补光迁移至高空矩形环境光 `SKY_AMBIENT`（昼 `0.0`、夜默认 `2.5×` 随 `SKY_FILL` 缩放）；同步保留 Codex 昼间镂空双面修复（`removeIdenticalQuads`）。

- **昼间方块/铁栏杆/树叶对蓝天轮廓**：DLSS Quality+RR 下轮廓异常亮边像素（`dY > 50`）减少 `78%`（`2,712 -> 605`），DLSS Performance+RR 减少 `75%`（`2,830 -> 715`），原石柱与天空交界白边完全消除。
- **昼间水面、清/染色玻璃与向阳石台**：严格保持高版本 `DEFAULT_DAY_AMBIENT_BOOST = 0.0f`，避免矩形光在水面形成镜面反白，整图与水体/石台/樱花亮度与改前 1:1 匹配。
- **夜间 16 模式矩阵（樱花/橡树树冠）**：DLSS Quality/Perf+RR 树冠蓝边归零（`12/13 -> 0`），死黑像素下降 `33%`，月光地面亮度一致。
- **维度与重载**：下界（`dim=-1`）确认移除 `SKY_AMBIENT`，返回主世界与资源重载后恢复。详数见 [基准对照](BENCHMARKS.md#2026-12-20-上游-10-天空穹顶与高空矩形环境光)。

## RTX Remix Runtime 2555bbc3 / C API 0.19.0 兼容性与回滚验证

2026-12-19，RTX 5070（驱动 `621.24`）、GTNH 2.9.0 隔离副本、Angelica `2.2.43`、LWJGL3ify `3.0.42`、Distant Horizons `preview8-rple-biomes`、1280×720、8 区块 + DH 64。验证目标配对：上游 `bf4d8711020e01953bed13fa0eb13122ae79190e` + 官方 Packman `minecraft-rtx2-2555bbc3-win64-release`（含新增 `usdg.dll`）+ 本地按固定上游源码编译的 `0.19.0` `remixbridge.dll`。

- **加载与防混载边界**：
  - `RemixSession.open` 加载原生库前由 `RuntimeCompatibility` 核验 `d3d9.dll`（AMD64 PE 且 `.rsrc` `ProductName` 含 `2555bbc3`）、`usdg.dll`（AMD64 PE）及 `remixbridge.dll`（导出 `0.19.0` 专属 JNI 符号），并在日志输出两份 DLL 的 SHA-256。
  - `RemixAPI.resolveBridgeFile` 严格限制只从 SDK 目录加载同目录 `remixbridge.dll`，移除缺失时静默回退 `System.loadLibrary("remixbridge")` 的路径，避免从 `PATH` 误载旧 `0.16.1` 桥。
  - `Stage-RemixRuntime.ps1` 离线验证 6 项用例全部通过：坏包哈希拒绝、缺桥拒绝、混入旧 `0.16.1` 桥拒绝、ARM64 (`0xAA64`) 架构拒绝、保留自定义材质包/配置/禁用模组的原子升级，以及精确哈希校验回滚。
- **C API `0.19.0` 能力与运行时配置实查**：
  - `remixapi_MaterialInfoTranslucentEXT` 在 `0.19.0` 新增 UV 变换参数，仍**不包含**独立透明粗糙度/粗糙透射字段，因此 `TranslucentRuntimeCapabilities.PINNED_0_19_0.roughTransmission()` 保持 `false`。
  - 独立冒烟查询 `2555bbc3` 默认值（无 `rtx.conf`）：`rtx.graphicsPreset=0`、`rtx.upscalerType=1`、`rtx.qualityDLSS=4`、`rtx.enableRayReconstruction=True`、`rtx.rayreconstruction.preset=0`、`rtx.dlfg.enable=True`、`rtx.dlfg.maxInterpolatedFrames=2`、`rtx.gpuResidentScene=False`、`rtx.sparseRendering.enableSparseRendering=False`、`rtx.localtonemap.shadows=2`、`rtx.autoExposure.evMinValue=-2`。
  - RR 预设 `0`、`4 (D)`、`5 (E)`、`6 (F)` 均被接受并解析为对应生效值；15 档画质 + FG 2× 的实际输入/输出分辨率与 `a00da12a` 完全一致（Native/DLAA `1280×720`、TAA-U `960×540`、DLSS Auto/Quality `853×480`、Balanced `742×418`、Performance `640×360`）。
- **隔离实机已通过的功能回归（`B_functional`，11 项全过，零静默回退）**：
  - 真实主世界进档、非空主深度、夜空与 HUD、手持火把动态光源、折射水面、原版无色玻璃与蓝色染色玻璃、铁栏杆工业框架、单箱、猪实体、DH 远景加载（14,653 quads，120 water）；
  - `/rtxremix off` → `/rtxremix on` 切换恢复；
  - 昼夜切换与云影；
  - `F3+T` 资源重载（图集/材质/水面/天空重建）；
  - 窗口尺寸缩放 `1280×720 → 960×540 → 1280×720`；
  - 维度切换（主世界 `0` → 下界 `-1` → 主世界 `0`）；
  - 退回主菜单后重新进入世界；
  - 独立原生 GPU 纹理读回（覆盖 8 种 `VkFormat` 内存纹理、`13×7` 非方形、`rowPitch=96` 局部更新、RGBA/BGRA 通道一致性与原生 `generateWaterNormals`）。
- **真实回滚复验（B → A）**：
  - 执行 `Stage-RemixRuntime.ps1 -RollbackFrom` 将隔离实例从 `2555bbc3` 还原至 `a00da12a` + `da7ebb2`，复核 `d3d9.dll`、`remixbridge.dll`、模组 JAR 哈希完全还原且 `usdg.dll` 清理干净；随后冷启动进入主世界（`A_rollback_smoke`）正常输出 818 帧 RTX 主地形（0 次宿主回退）并完成 `A_perf2` 性能轮次。
- **本次未覆盖 / 待测范围**：
  - 纯 Forge（无 Angelica）环境、Angelica Vanilla-like 顶点格式、GTNH 2.9.3 完整整合包、大型工业基地/多方块机器长时运行（数小时显存趋势）、水下慢速跨水线/流水折射、以及原生 `SetWorldOrigin`/`generateWaterNormals` 接入主渲染路径后的专项验证。

### 原生实体直出实验

`-Drtxremix.gtnh.pass0Entities=true` 依赖 directRtxOutput、Angelica 和 Pass 0。只允许单只无特殊状态的普通成年猪、原版单箱子或两者组合。会保留渲染器事件和非模型效果。其他实体、纹理冷启动、透明地形、非原生深度等继续保留原路径。实验不会自动启用。

猪使用独立纹理层，避免对共享实体图集施加条件绘制。没有学习到唯一匹配的不透明批次时保留混合渲染。另加 `-Drtxremix.gtnh.pass0BasicMachines=true` 允许空闲的 GT 5.09.54.265 基础配方机复用已覆盖的地形。当前实测对象限 LV 打粉机。活动机器、自定义 IMTERenderer、其他类型方块实体及动态多方块均未开放。这些开关不解除透明地形、视角、天气或分辨率限制。

### 实体提前采集诊断

默认关闭。Angelica 主场景开启 directRtxOutput 和 angelicaPass0Handoff 时，用 `-Drtxremix.gtnh.probeEarlyEntities=true` 对照首只符合条件的普通成年猪和首个已确认相邻关系的原版单箱子。每 120 个有候选且进入发布的帧输出累计值。分数为匹配数除以预测可见数。可见候选依次区分 missing（无采集回调）、geometry（重复、网格或姿态不符）、cold（提前读取时无纹理编号）、material（纹理编号或猪的透明状态不符）。culled 单独记录预测不可见对象，unexpected 表示仍观察到绘制。unlisted 记录未进入 Angelica 区段渲染列表的箱子，unlistedDraws 记录其中仍有绘制的次数。dispatched 和 unresolved 分别记录箱子的分派和按名称查找纹理失败次数。只验证首个候选，不据此关闭宿主绘制。

### 夜间远墙与完整覆盖

2026-12-12，RTX 5070，GTNH 2.9.0，Angelica 2.2.43。独立超平坦世界午夜，石墙位于 Z=64，前方有树叶、染色玻璃和箱子。1280×720 帧缓冲取左上角起算的 x [436,690)、y [281,377)，共 24,384 个墙面像素。用 (R+2G+B)/4 统计，原生深度与 DLSS 自动档下的峰值分别为 22 和 39。DLSS 主深度为 853×480，墙顶 254 个像素中 253 个对应天空射线，最终亮度均未超过 39。稳定时可见区段就绪 85，待处理 0。测试设置 RR 和 3 倍帧生成，未统计插帧输出。该场景未复现用户基地整片白点。正式包另调整了完整覆盖时的玻璃边缘判断和普通日志的坐标输出，已重跑离屏及 JVM 测试。测试实例 JAR 和四份配置已核对恢复。

2026-12-12 Test 实例 16d6f83，DLSS 质量档、RR、3 倍帧生成。同机位观察到两侧蓝色光带底色变化和中央平台边界跳动。新策略在有可见或全局方块实体的降分辨率直出场景会增加宿主颜色写入和区段表开销。实机成效待验证。

2026-12-12 RTX 5070 离屏测试。保留宿主颜色时，动画叠层仍由宿主绘制，已确认地形按 RTX 着色。未写入像素和未确认区段保留宿主回退。实机观察到旧版机器蓝色光带遮挡背景，尚未验证新版在同一场景的表现。

## 夜空与叶缝

2026-12-12，RTX 5070、GTNH 2.9.0、Angelica 2.2.43，1280×720，开启 directRtxOutput。超平坦世界时间 18000，固定视角，89 个区段已上传。原生分辨率提前直出时，按 RTX 深度等于 1 筛选像素。左上角为原点，区间右端不含。旧版叶缝区 x [730,1000) y [212,329) 的 6,514 个像素和全宽地平线带 y [350,370) 的 19,351 个像素均与照明贴图输出一致。修复后两个区域全部与地形前的同帧夜空 RGB 一致，仍有 1,396 次提前直出候选。实机复现偏亮蓝灰色，纯白输入由离屏测试覆盖。

加染色玻璃切换到混合合成后，原生与 DLSS Quality + RR 的开阔天空区 x [470,600) y [285,320) 各 4,550 个像素均保留夜空亮度。DLSS 主深度为 853×480，叶缘仍有重建差异，不能据此认定叶缘逐像素一致。测试实例的 JAR 和四份设置已按哈希确认恢复。

2026-12-12 GTNH 2.9.0、Angelica 2.2.43、LWJGL3ify 3.0.42、RTX 5070 Native Present 720p。开启 presentTiming 后，不透明直出、染色玻璃混合、恢复直出三阶段均读到 256 帧统计，API P50 分别为 3333、3985、3673 µs。与本地 duplicate-render-qa 同机位历史截图逐 8 像素采样，每张 14,400 点，RGB 通道平均绝对误差分别为 0.98、0.22、0.99（0–255）。截图取自游戏帧缓冲，未测显示器实际出帧间隔。测试实例原 JAR 与四个配置已按哈希核对恢复。[计时说明](BENCHMARKS.md#2026-12-12-native-present-分段计时)

2026-12-12 RTX 5070 离屏验证独立水面和箱子在 D24、D32F 下的遮挡与颜色快照。Angelica 实机通过不透明、染色玻璃混合及恢复测试。Forge-only 独立水面与箱子同场景整帧收益待测。[数据](BENCHMARKS.md#2026-12-12-独立箱子和水面合成)

旧版项目 README 记录了 GTNH 2.9.0、LWJGL3ify 3.0.42、Angelica 2.2.43 及 Windows x64 的验证范围。新分支的初测记录见下文。

## 动态光源

在原生 RTX 场景的暗处更换火把、提灯、萤石、熔岩桶、白色及黑色光屏，观察周边方块。第一、第三人称都应跟随玩家移动。确认其他玩家的手持光、掉落物、火焰箭、矿车停止供能、爆炸结束及雷击间歇均会及时更新或移除灯。用 `/rtxremix status` 的 `dynamic lights`、驻留和排队区块数检查状态。Angelica 下移动发光物品时，宿主动态光源应保持禁用。

## 远景石头 mipmap 隔离实验

RTX 5070（驱动 621.24）、GTNH 2.9.0、Angelica 2.2.43 Compact，使用默认材质、同一个超平坦石地存档、固定机位和日照，关闭 DLSS 和帧生成。Native Present 的颜色和主深度均为 1280×720。共享图集和独立石头纹理两组各抓取一张原生 RTX 颜色和同帧终图，抓帧时两组的早期 Pass 0 GPU 查询均通过。两组都稳定为 89 个驻留区块段，排队为 0。资源重载开启隔离后，确认 87 个提交表面、88,992 个顶点使用独立 16×16 石头纹理，近墙纹理和遮挡完整。

在四张图同一段天际线（像素行 354–422）中，`min(R, B) - G ≥ 7` 的像素都为 0。墙右侧一条红线在四张图中都占 55 个高红色像素（`R-G ≥ 25` 且 `R-B ≥ 20`），边界同为 `(882,364)–(933,366)`。红线在 RTX 原图里已经存在，独立纹理对这一条线无可见影响。重新进入同一存档并对这 55 个像素作世界射线测试，全部命中 GregTech 红色花岗岩（`gregtech:gt.blockgranites`，元数据 8）。其宿主命中深度和原生 RTX 主深度的平均绝对差为 0.019 格。RTX 3060 Laptop 原场景里的紫纹仍待用原存档和机位复现。

石头隔离目前默认关闭。以 `-Drtxremix.gtnh.isolateStoneMipmaps=true` 可在同一场景对照。动态图、带生效 PBR 的石头、跨精灵 UV 和缺少原始 mip 0 的图集继续由共享图集处理。初次 1440p 混合合成只验证了上传和重载，当时远景主要是草地。对照截图和日志保存在本地 `build/stone-mip-qa/pass0-720p/`，深度复测见 `build/stone-mip-qa/game.log`。

## 未来玻璃与匠魂染色玻璃

匠魂 `TConstruct:GlassPaneClearStained` 和 Chisel 染色玻璃完整方块已接入物理玻璃路径。本轮材质和连接边的游戏效果待验证。下段实机结果对应先前的未来玻璃和匠魂玻璃完整方块。

GTNH 2.9.0 / Angelica 2.2.43 Compact / RTX 5070 的独立存档对照中，左侧淡蓝未来玻璃的深色纹路和中间淡灰匠魂玻璃的外框均在 RTX 开启后保留。匠魂 2×2 拼接横跨 `X=15|16`，后方黑白墙及金块仍透出轮廓，资源重载后材质和边框恢复。日志记录了 GalaxySpace 元数据 12 和匠魂元数据 8 的原生 RTX 材质。截图与日志在 `.local/angelica-terrain-lighting/frosted-glass-refined-compact/`。其他颜色的绑定经过单测，纯 Forge 路径尚未实机对照。

## Angelica 地形直接输出 RTX 颜色

2026-12-12 启用 `-Drtxremix.gtnh.directRtxOutput=true` 时默认尝试 Pass 0 提前接管，可用 `-Drtxremix.gtnh.angelicaPass0Handoff=false` 关闭。直出总开关默认关闭。GTNH 2.9.0、Angelica 2.2.43、RTX 5070 Native Present 原生 720p，关闭升频和帧生成。测试夹具未显式开启 Pass 0，移除额外实体及方块实体后，在石墙前左右转向 ±32°。600 个移动帧全部成为候选，600 次 GL_ANY_SAMPLES_PASSED 均通过，宿主不透明绘制被 GPU 条件跳过。加入染色玻璃后恢复晚期混合，移除后恢复早期直出。全程另跳过 23 次空透明绘制。逐帧同步读取查询仅用于测试，不据此报告 FPS。见本地 build/angelica-turn。

RTX 5070 的静止染色玻璃对照在开启和关闭遮罩复用时均保留玻璃边缘、后方石墙和地面阴影。离屏验证清玻璃继续读取当前的宿主深度，窗口尺寸、网格身份或相机变化会重新绘制遮罩。 [对照设置和实测](BENCHMARKS.md#2026-12-11-静止透明地形遮罩)

2026-12-11 在 GTNH 2.9.0、Angelica 2.2.43、RTX 5070 上验证了同帧去重后的早期 Pass 0。Native Present 的颜色和主深度均为 1280×720，关闭升频和帧生成。同一石墙机位中，纯不透明场景和移除玻璃后的场景均通过 GPU 直出校验。加入染色玻璃时早期候选在稳定观察区间停止增加，晚期合成和折射继续输出，两个透明区块段均有 RTX 覆盖。三阶段的截图和日志位于本地 `build/duplicate-render-qa/`。

2026-12-11 在 GTNH 2.9.0、Angelica 2.2.43、RTX 3060 Laptop 驱动 621.47 上，用独立单机超平坦石墙场景验证 `bbdcedc` 的早期 Pass 0。关闭升频和帧生成，使用 Vulkan Native Present，RTX 颜色、主深度和最终截图均为 1280×720。仅在测试存档内清理整合包生成的方块实体后，相机朝向为 0°、+24° 和 −24° 时的早期候选计数分别为 12、24、36。测试模组在三个截图帧读取既有 `GL_ANY_SAMPLES_PASSED`，三个结果均通过。近处石墙边缘、前后遮挡和地面阴影在三张截图中可辨，远处平地出现细紫色条纹，来源待查。混合场景回退、帧时间与 RTX 5070 验收待完成。证据保存在本机 `GTNH-290-RTX-Test/captures/pass0-native-20261211/pass0-04/`。

2026-12-11 直出实验开启、DLSS Quality 生效时，用户在河岸与山坡观察到夜间蓝白亮边和白天树冠亮点。两次游戏日志中早期 Pass 0 和终帧直出候选均为 0。修订版 `bbdcedc` 恢复低分辨率下已覆盖地形的 RTX 颜色与宿主深度路径。

用户在 GTNH 2.9.0 河岸复测 `bbdcedc`，昼夜截图中先前大面积树冠和坡面亮边已消退。清晨沿坡面斜看时，零星方块交界仍有细亮线。两次状态均为 DLSS Quality、Vulkan Present，RTX 颜色 1037×581、主深度 691×387，早期 Pass 0、终帧直出候选和直出回退计数均为 0。此次确认的是低分辨率混合路径的植被回归，原生 Pass 0 仍待实机验收。

细亮线待用同一清晨机位捕获 RTX 输出、主深度、宿主地形深度和最终画面，再以原生分辨率复查。RTX 原图已有亮线时追踪几何覆盖、光照和重建。亮线只出现在最终画面时追踪低分辨率深度与宿主地形轮廓的合成。当前截图只包含最终画面，尚无法定位来源。

2026-12-04 在同一主世界河岸存档副本和机位运行转头序列，RTX 5070、Angelica 2.2.43 Compact、2560×1361、DLSS Performance。新构建共记录 9 帧部分区块就绪，其中第 02 和 04 帧的同一树冠抽样区域内，合成新增亮像素分别由 6,709 降至 35、由 2,234 降至 72。指标比较每帧 RTX 原图和最终画面，包含少量剩余亮点。它反映本次轨迹的变化，其他机位和存档仍需验证。原图、日志与 CSV 在 `.local/physical-edge/river-rtx-per-section-color/`，旧构建抓帧在 `.local/physical-edge/river-foliage-sweep-qa/`。

同日，用户在 `GTNH RTX Remix Test` 中复测了这版树叶白闪修复，反馈未再遇到问题。

在 GTNH 2.9.0、Angelica 2.2.43 Compact、RTX 5070、OpenGL 和 DLSS Performance 下，使用独立 QA 存档运行树叶、草正反面、水、清玻璃、染色玻璃和前景箱子场景。同帧抓取近景树叶最终画面与 RTX 原图，在过往同机位验收记录中只在合成后出现的亮像素为 246 个，本轮为 0 个。天空、积雪、水面与前景遮挡在截图中保留，资源重载流程结束。

使用保留区块、异步转换和关闭云影的设置复测。在更贴近侧视的树叶与草机位中，分别检查了 76,725 和 99,038 个有宿主地形深度的像素，均未出现合成新增的亮像素。水和玻璃机位保持折射和遮挡，透明区块为 `0/5` 待处理或仅宿主。实机日志及同帧图在 `.local/physical-edge/direct-terrain-grazing-retained/`。

测试构建以含 BuildCraft 原油修复的 `1df09a8` 为基线。离屏探针同时验证未知透明、宿主叠层及未输出帧。户外自然场景的贴边转动仍需用实际存档复验。

主世界河岸副本在 `(84.500, 63.540, 75.450)`、2560×1361、DLSS Performance、Angelica Compact 及关闭云影的固定机位对照中，四片树冠只在合成后出现的亮像素从 1,840 个降到 10 个。修复前这些像素全部来自宿主背景，其中 1,784 个对应 RTX 地形命中。修复后余下 10 个均属于两边都未命中的像素。另取 61,100 个两边均未命中的开阔天空像素，最终颜色逐个与宿主天空一致。证据在 `.local/physical-edge/river-84-75-rtx-on/`、`.local/physical-edge/river-84-75-rtx-sky-edge/`。这是两次同机位抓帧的读数，随采样帧变化。

另用同一发布 JAR 完成 Angelica Compact 和 DLSS Performance 的草叶、积雪、水、清玻璃、染色玻璃、前景箱子及资源重载回归。水与玻璃截图保留透射和遮挡，透明区块为 `0/5` 待处理或仅宿主。证据在 `.local/physical-edge/rtx-sky-edge-water-glass/`。

主世界河岸转头仍可能闪白。第一次扫过约 24° 时，截图 02 的抽样区域有 6,334 个显著亮于同帧 RTX 原图的像素，6,331 个匹配宿主背景，只有 48 个点没有宿主地形深度。同一阶段的提交计数显示新增了 3 帧，其中 0 帧走地形完全覆盖路径。第二次相同角度的抓帧记录到完全覆盖，同一抽样区域为 7 个显著变亮像素。待将当前整帧覆盖门槛收敛为已就绪区块的颜色归属。证据在 `.local/physical-edge/river-foliage-sweep-qa/`、`.local/physical-edge/river-foliage-sweep-ownership/`。

### Angelica Pass 0 混合场景回退验收

沿用 GTNH 2.9.0 的独立石墙存档和已能触发早期 Pass 0 的构建。固定第一人称机位和时间，使用 1280×720 原生分辨率与 Vulkan Native Present，关闭升频及帧生成。保持 `primaryScene`、`directRtxOutput`、`angelicaPass0Handoff`、`physicalGlass` 和折射水开启。使用原版材质，箱子采集保持主场景默认设置。第 1 项测试工具会持续清理方块实体，箱子用例需要停用该清理。

每种对象单独测试。先在干燥基线连续读两次 `/rtxremix status`，确认 `early pass-0 candidates` 持续增长。放入对象后等待区块重建和 RTX 发布队列稳定，在同一机位连续读取两次状态，并保存截图。预期早期候选增量为零，`late raster composites` 继续增长。保留水、玻璃或箱子的前景遮挡与表面效果，两次状态只判断路径和提交进展。

| 用例 | 绘制与计数预期 | 画面验收 |
| --- | --- | --- |
| 石边围住的小片原版静水，相机在水面外 | Celeritas 的 Pass 1 绘制列表含有效区块。回到终帧合成后，覆盖完整时 `deferred water composites` 增长。 | 看见池底或水后方的参照块，水岸边界完整，前景石墙仍遮住水。 |
| 原版染色玻璃 | Celeritas 的 Pass 1 列表含透明区块。物理玻璃捕获及终帧合成成功时 `stained glass/ice composites` 增长。 | 背景标记经玻璃可见，前景石墙遮住玻璃，玻璃边框保持连续。 |
| 原版无色玻璃方块 | 默认 CUTOUT_MIPPED 下用可见区块中驻留的清玻璃网格触发回退，`clear glass composites` 在终帧合成时增长。`translucent pass no transparent sections` 可以与该结果同时出现。 | 玻璃仍可见，且背景与前后遮挡随视角一致。 |
| 原版单箱，位于石墙旁，箱体一侧被遮挡 | 客户端已加载箱子的方块实体触发回退，视锥外但仍加载的箱子也有此效果。主场景成功捕获箱子时，状态可显示 `chest model parts submitted` 或 `ray-traced chest visible`。部件数是当帧状态。 | 箱体完整，前景遮挡正确。箱盖开合时，箱盖与墙之间的遮挡随模型变化。 |

移除对象后清理本次测试产生的掉落物，确认已加载列表中没有额外实体或方块实体，待对应区块版本发布后再次读取两次状态。早期候选应恢复增长。`host-only direct output fallbacks` 统计特定的输出及合成失败，场景对象使早期直出被拒绝时，该计数可以保持原值。原生模式下保留宿主地形颜色也可能显示 `captured with host color (primary terrain not ready)`，此文案表示预览未处于仅深度模式，仍需结合终帧合成计数和截图判断。混合场景实机结果待补录。[回退源码映射](UPSTREAM_MAPPING.md#pass-0-混合场景的回退顺序)

## 高版本水面与水下介质

原版静水与流水继续走 RTX 主场景。配套 `textures/water_normals_flipbook.dds` 可由发行版 staging 脚本安装。普通水的折射率为 1.33，透射色为 `(0.60, 0.90, 0.89)`，透射测量距离为 1 格。近水面波纹按 10 格重复。缺少配套贴图时使用程序生成法线，冷水和沼泽水维持各自透射参数。

水下使用独立的 RTX 相机介质和体积配置。打开主场景和折射水后，在同机位对照岸面、缓慢入水、全浸没、水下看向天空以及缓慢出水。静水和流水都需观察浅滩与坡面边缘，核对 `/rtxremix status` 的 `RTX underwater medium` 是否按相机水线切换，检查水下能见度、实体遮挡、液面折射与宿主纹理叠层。关闭折射水、资源重载或换世界后复验状态是否复位。BuildCraft 油和其他使用相同 Minecraft 材质的流体仍按各自规则处理。已验证静水全浸没转向和出水后的状态复位，缓慢跨水线、流水、重载和维度切换仍待专项实测。[转向对照](BENCHMARKS.md#水下转向与区块更新)

## BuildCraft 原油实验

GTNH 2.9.0、BuildCraft 7.1.65 的世界原油（Forge 流体名 `oil`）可通过以下参数启用。Angelica 2.2.43 自动随该实验打开透明面来源校验。

```text
-Drtxremix.gtnh.primaryScene=true -Drtxremix.gtnh.physicalGlass=true -Drtxremix.gtnh.modFluids=true
```

默认 IOR 为 1.55（重质原油范围，法向菲涅尔反射率 $F_0 \approx 4.65\%$，较原版水 2.01% 高约 2.31 倍），常量透射 RGB 为 `0.02 / 0.016 / 0.012`，透射测量距离为 `0.12` 方块，使用平坦几何法线（`sampleAtlasNormal=false`、`normalTexture=0`）并关闭漫反射覆层与图集透射采样。可在 `config/rtxremixgtnh-translucent.properties` 中覆盖 `profile.gtnh:buildcraft_oil.ior`、`profile.gtnh:buildcraft_oil.transmittanceColor`、`profile.gtnh:buildcraft_oil.measurementDistance` 与 `profile.gtnh:buildcraft_oil.sampleAtlasNormal`，或以 `fluid.oil=host_raster` 使用原有绘制。水（`WaterMaterial` / `WaterWaveNormals`）与玻璃的默认参数不变。其他流体提供者、储罐、未知 UV 和过期网格走宿主兼容路径。原油与原版水直接接触时，若相接的原版水处于 RTX 启用状态（Angelica 下需启用透明来源校验，`-Drtxremix.gtnh.modFluids=true` 自动开启），由 `WaterOilContactFaces` 补齐 1.7.10 `BlockLiquid#shouldSideBeRendered` 按 `Material.water` 剔除的水侧朝外面，使油与水形成彼此分离（水平 `0.002` 格、垂直 `0.001244` 格）的闭合 RTX 介质体积；若水被禁用、配置为 `host_raster`、来源校验关闭或网格过期，则继续安全回退宿主兼容路径。

- **固定 C API 0.16.1 可调项与局限**：`remixapi_MaterialInfoTranslucentEXT` 仅支持 `refractiveIndex`、`transmittanceColor`、`transmittanceMeasurementDistance`、`transmittanceTexture`、`thinWallThickness_{hasvalue,value}`、`useDiffuseLayer` 与 `MaterialInfo.normalTexture` / `filterMode`，**没有独立的透明粗糙度或镜面粗糙度字段**（`TranslucentRuntimeCapabilities.PINNED_0_16_1.roughTransmission() == false`）。`dxvk-remix` 透明反射/透射叶均为狄拉克镜面（等效粗糙度 0），因此油面光泽清晰度由平坦几何法线（相对水面的 `WaterWaveNormals` 高频波纹法线）与真实菲涅尔反射率共同决定；同时厚体积透明材质在直接光阴影射线（NEE）上不做吸收，故依赖单程强 Beer-Lambert 衰减（$\sigma \approx 32.6 / 34.5 / 36.9\ \text{block}^{-1}$）在浅油与深油中共同压低底面透出。
- **离线验证**：196 项 JVM 测试通过（主模块 115，Renderer Core 81）。涵盖原油默认光学参数、浅/深油 Beer-Lambert 衰减、法向与掠视角菲涅尔曲线、配置覆写，以及 `WaterOilContactTest` 的 7 组油水直接接触回归（静止/流动水平四向、油在水上与水在油上、隔玻璃对照、水平/垂直跨区块接缝、全包围 0 宿主面水体，以及禁水/关闭 provenance/过期构建/邻格变更/未知图块回退）。
- **RTX 5070 实机对照清单（光学外观与油水接触分项验收）**：固定机位对比 Forge 与 Angelica Compact / Vanilla-like，同机位切换 RTX 开关并与旧默认值（IOR `1.46` / `0.22,0.16,0.10` / `0.65`）对照：
  1. **浅油层（低穿透）**：1 格深静油池（液面约 0.875 格）与流动浅坡（0.125–0.5 格），池底铺设浅色亮面方块（如石英/砂岩）及水下白色光源；核对 1 格油池无明显底面或水下光源透出、仅最薄流动边缘保留极暗炭黑过渡，无旧版琥珀/茶色透底。
  2. **深油层（低穿透）**：≥2 格深油池；核对整体呈均匀漆黑体积，无池底透出或深度断层。
  3. **上方白色光源 / 反射物直视（高光泽，约 0–20°）**：油池正上方放置白色灯具与亮色结构；核对漆黑油面上可见清晰、轮廓锐利的白色灯具镜面反射，亮度明显高于同机位水面且不被波纹打碎。
  4. **掠视角观察（高光泽，约 75–85°）**：低角度掠视油面望向天空、灯具与周围墙体；核对斜视角反光强度显著高于直视、环境和灯具轮廓清晰连贯，且无 DLSS / 历史失效导致的闪烁。
  5. **配置覆写与无回归**：修改 `config/rtxremixgtnh-translucent.properties` 中 `profile.gtnh:buildcraft_oil.*` 后 `F3+T` 重载确认生效，并复核同场景原版水波纹与玻璃折射未受影响。
  6. **油水直接接触（RTX 体积边界）**：同机位检查静油+静水水平接缝、流动油+流动水斜坡、油在水上、水在油上、隔玻璃对照与跨区块边界接缝；核对两者均保持 RTX 折射/反射且无共面闪烁、无开口黑洞或介质反转，禁用原版水（`-Drtxremix.gtnh.disableWater=true` 或 `rule.minecraft:water=host_raster`）时相接油体回退宿主。

原油首次实机试倒入染色玻璃池时，日志记录 `Mesh writer returned inconsistent vertex data`。剔除反向液面后返回的顶点数已缩减，缓冲区仍保留原长度，公共上传器拒绝整组体积网格。已修正长度并添加回归断言，修正后的折射和遮挡待同场景复验。

## GregTech 输入/输出总线前面板贴花

GTNH 2.9.0、GregTech `5.09.54.265` 的普通物品输入总线（`MTEHatchInputBus`）正面按序叠加机壳底图、`OVERLAY_PIPE_IN`（中心 6×6 为合法不透明深炭黑 RGB `34..81` / `A=255`，外圈 1 px 边框 `A=128`，其余 `A=0`）、可选染色环 `OVERLAY_PIPE_COLORS[color+1]`（未染色为 `INVISIBLE_ICON` 零绘制；染色时 1 px 边框 `A=128`）与 `ITEM_IN_SIGN`（24 像素橙色箭头 `A=255`，中心 8×8 为 `A=0`）；输出总线（`MTEHatchOutputBus`）使用对应的 `OVERLAY_PIPE_OUT` 与 `ITEM_OUT_SIGN`。Angelica 2.2.43 将不透明机壳降级到 `SOLID` 而把叠层留在 `CUTOUT`，导致原实现中二者在 `Tlas::Opaque` 共面竞争、黑色开口在 RTX 下消失而外围橙色箭头残留。现按上游静态贴花通道将匹配到不透明底面的 GregTech 管道口/色环/仓室标识按原始顺序提交至 `Layer.DECAL`（`DECAL_STATIC`），保持矿斑、草边、加热线圈与 `_glow` 机器指示灯既有行为不变。

用户对比图的两块分别是 LV 输入总线（`mID=71`）和高级 ME 输入总线（`mID=2711`）。跟进修正将 `MACHINE` 纳入已有的贴花匹配，并接入 ME 面板的闲置及工作图块。适用的离线回归覆盖真实机器分类后的数据。游戏内需在原机位核对 LV 的黑色方口和 ME 的完整深色面板。

- **Forge 与 Angelica 验证范围**：
  - **Angelica（Compact 与 Vanilla-like，含开启/关闭 `useRenderPassOptimization`）**：机壳底图保留在 `SOLID`（关闭优化时保留在 `CUTOUT`），`OVERLAY_PIPE_IN` / `OVERLAY_PIPE_OUT`、可选 `OVERLAY_PIPE_COLOR_*` 与 `ITEM_IN_SIGN` / `ITEM_OUT_SIGN` 按序进入 `Layer.DECAL` 并写入各自图块 UV 边界。
  - **Forge**：`WorldRendererMixin` 继续将 `gregtech:gt.blockmachines` 路由至 `Layer.MACHINE`（由 `TerrainFaceLayers.separate` 沿法向偏移 `+1/2048` 格并保留 `visibleMachines` 深度几何），不受 `TerrainDecals` 影响；若其他方块在 `FORGE` 格式的 `SOLID`/`CUTOUT` 批出现同类叠层亦同样支持。
- **离线验证**：198 项 JVM 测试通过（主模块 117，Renderer Core 81），`TerrainFaceLayersTest` 覆盖真实 RGBA 像素分类（深炭黑与纯黑不透明开口、半透明边框、有色标识、真正透明像素、全透明占位、矿斑/线圈/`_glow`/其他机器隔离）及三格式输入总线、染色输入总线、输出总线、`-0.0f` 区块边界和 Forge `Layer.MACHINE` 隔离。
- **RTX 5070 实机验收项**：在 Angelica（Compact 与 Vanilla-like）及纯 Forge 下并排放置普通未染色输入总线、染色输入总线（如红色喷漆）与普通输出总线，固定正面机位切换 RTX 开关对照：
  1. 开启 RTX 后，普通输入总线与输出总线正面同时清晰显示中心深黑方形开口、1 px 倒角边框与外围橙色箭头标识，与关闭 RTX 时几何一致且无共面闪烁。
  2. 染色输入总线在深黑开口外缘显示对应颜色边框，且不被箭头或机壳吞掉；反射或斜视角下黑色开口与箭头均不缺失。
  3. 邻近的 GregTech 矿石矿斑、草方块侧面、运行中加热线圈及带 `_glow` 指示灯的机器保持原有显示与矩形光源，无回归。

## GregTech 单方块机器面板

在同一测试档分别观察独立放置和贴着输入总线的 UV 电路组装机（`mID=1187`）。切换 RTX，对照机壳正面、侧面、顶部及开停机指示灯。此轮 JVM 验证覆盖不同网格批次的机壳和面板叠层。游戏内同场景验收待完成。

## 染色玻璃与白色光屏

GTNH 2.9.0、Angelica 2.2.43、RTX 3060 Laptop、Runtime `a00da12a`、RTX 颜色 1280×720、主深度 853×480。同机位对照 Extra Utilities 白色纯色光屏（`ExtraUtilities:greenscreen@0`）和原版染色玻璃块，每色分别紧贴光屏及隔一格空气。新版截图时，2 个透明区块段均已由 RTX 接管。

旧版紧贴的红窗中央平均 RGB 约为 `23/19/19`，新版为 `206/58/60`。紧贴的蓝窗从 `97/105/109` 变为 `99/117/211`。隔一格的红蓝玻璃也能看到对应染色。取样为各窗相同像素位置的 9×9 区域，反映最终画面亮度和颜色。另需验证太阳光穿过玻璃后，地面直射和彩色反弹光在墙面的独立表现。薄板、Forge 和资源重载由后续游戏内对照覆盖。

## Angelica 透明层仅写深度

GTNH 2.9.0、Angelica 2.2.43 Compact、RTX 5070、OpenGL、RTX 颜色 1280×720、DLSS Performance 深度 640×360。关闭 Iris 光影与帧生成，使用独立 QA 存档副本。共同启动项为 `primaryScene`、`physicalGlass`、`retainedTerrain`、`asyncTerrain` 和 `celeritasTranslucentProvenance`。新路径启用 `-Drtxremix.gtnh.angelicaTranslucentDepthOnly=true`。

- 同机位对照水、染色玻璃、玻璃板、清玻璃、冰及前景箱子和石墙。透明材质和遮挡在两组截图均可见，启用后水和玻璃机位有 3,434 帧进入仅深度透明合成，透明区块为 `0/5` 待处理或仅宿主。
- 快速转头和资源重载后恢复仅深度透明合成。资源重载后的检查点为 132 帧，透明区块为 `0/5`。近景树叶仍有少量既存亮点。
- 同一机位在池边添加原版传送门后，紫色门面和粒子仍可见，水和玻璃保持 RTX 输出。含传送门的透明层报告 `translucent layer incomplete`，保留宿主颜色写入。
- 基线 `7bfd792` 加测 Vanilla-like 与原生 1280×720，水、玻璃及箱子遮挡的同机位截图通过。水和玻璃检查点有 1,095 帧进入仅深度透明合成，资源重载后有 71 帧，两个检查点均为 `0/5` 透明区块待处理或仅宿主。
- 此实验默认关闭。对照、截图和日志位于 `.local/physical-edge/owned-translucency-provenance/`、`.local/physical-edge/owned-translucency-final/`、`.local/physical-edge/owned-translucency-mixed/` 和 `.local/physical-edge/owned-translucency-vanilla-native/`。 [源码映射](UPSTREAM_MAPPING.md#angelica-透明层的颜色归属)

在 Compact、DLSS Performance 下，同机位加入 IC2 强化玻璃及 BartWorks `BW_TieredGlass@0`、`@10` 和 `BW_ExtraGlass@2`，对照只改变仅深度实验开关。复用颜色快照的构建在工业玻璃检查点有 910 帧进入仅深度合成，重载后有 56 帧，水和玻璃仍可透视且箱子保持遮挡。开关两侧均出现 `BW_ExtraGlass@2` 的顶面及正面露出宿主浅灰色的缺陷，合成前的 RTX 输出可透视。两个视图在该玻璃区域的平均每通道绝对差为 0.35/255。证据位于 `.local/physical-edge/one-translucency-color-industrial/` 和 `.local/physical-edge/one-translucency-color-industrial-control/`。

允许原生玻璃在宿主裁掉全透明像素时仍输出颜色后，`BW_ExtraGlass@2` 顶面及正面能看到玻璃后的草地。三个代表像素的最终颜色都与同帧 RTX 原始输出逐通道一致。实机对照覆盖仅深度实验开启和关闭，水和其他玻璃、箱子及石墙前景仍可辨认。证据位于 `.local/physical-edge/clear-industrial-texels-final/` 和 `.local/physical-edge/clear-industrial-texels-hybrid/`，逐像素深度见日志中的 `QA_GLASS_PIXEL`。 [源码映射](UPSTREAM_MAPPING.md#pass-1-工业玻璃的全透明像素)

禁用 Angelica 后以同一发布构建运行 Forge、OpenGL、DLSS Performance。固定机位有 RTX 水面、染色玻璃/冰及箱子遮挡，`0/4` 透明区块待处理或仅宿主。清玻璃显示原版边框，本机位未触发 Forge 的清玻璃物理透射。证据位于 `.local/physical-edge/clear-industrial-texels-forge/`。

## 实心染色玻璃透射

GTNH 2.9.0、Angelica 2.2.43 Compact、OpenGL、RTX 5070、1280×720、DLSS Auto。使用独立 `RTX_QA_ef5870d` 存档副本及同一机位，开启 `primaryScene`、`physicalGlass` 和构建期透明面采集。基线 `ef5870d` 的红蓝实心染色玻璃正面接近黑色。只调整实心玻璃的吸收距离后，其后的棋盘格可见，水、薄玻璃板、清玻璃和相邻量子玻璃及传送门仍使用各自的绘制路径。 [基线实机截图](https://github.com/Alivn-chao/rtx-remix-gtnh/blob/1624e3b3ff8bb8051c19bd22b48cbc6811994f78/docs/qa/ef5870d-rtx5070/REPORT.md#33-项目-1-失败项详情与复现)

使用无材质配置覆盖的发布 JAR，复测首次启用、跨区块换色、收放水、`F3+T` 及关闭 RTX。玻璃后方棋盘格在换色和重载后仍可辨认，水面反射和清玻璃边框保持可见。截图与日志位于 `.local/stained-glass-qa/fix-compact/`。本轮游戏验证覆盖 Compact。

## 草方块侧面草边

GTNH 2.9.0、Angelica 2.2.43、OpenGL、RTX 3060 Laptop／驱动 621.47。同一草台阶和挖空场景在 1280×720、Low、DLSS Auto 下复测。旧版的同机位 10 张中有 8 张出现白边，使用原生静态贴花后 10 张均未出现该白边，仍可见草边的生物群系染色。水与玻璃仍有同帧 RTX 提交。纯 Forge、RTX 5070、资源包改写草边和远处树林待复测。

## 天空和掠射角黑边 DLSS

GTNH 2.9.0、Angelica 2.2.43 VBO 云、OpenGL、RTX 3060 Laptop / 驱动 621.47，`primaryScene=true`，Low、DLSS Auto。RTX 色为 1280×720，初级深度为 640×360。保持相同相机、日间时刻和存档装置，对照 `265de8d` 与修复构建。

- 旧版开启 RTX 时两套云叠加。修复后抬头同机位只见体积云，关闭重现方块云，启动日志无旧 `RenderGlobalMixin` 云注入失败。
- 复用 Forge 已验收的天空光修复后，日出从游戏时间 23273 到 23608 采样 18 帧。天空亮度朝日出方向变化，白色地面的两个检查区域在连续采样中没有大幅明暗跳变。
- 黑曜石墙在离墙 0.30 格、视线与墙面约 4.5° 的固定机位复现条纹。同一区域中，旧版 10 帧均出现黑条，修复后 10 帧均未出现内侧黑条。墙轮廓的单像素锯齿和其他角度继续独立评估。离屏用例覆盖同平面光线和不相符的光线深度。
- 172 项 JVM 测试与发布 JAR 的 OpenGL 离屏回归通过。此组游戏数据只覆盖当前 Angelica 组合，纯 Forge、RTX 5070 和 Native Present 待复测。

## GTNH 2.9.2、2.9.3 与 Angelica 2.2.46

GTNH [2.9.2 的版本表](https://github.com/GTNewHorizons/GT-New-Horizons-Modpack/blob/9372f3afde6c7140ee27715c3e388587e8f7d6a4/README.md#modlist---newhorizons) 列出 Angelica `2.2.46`、lwjgl3ify `3.1.0`、GTNHLib `0.11.58`。Angelica 继续内嵌 Celeritas `2.5.14-GTNH`。[2.9.3 的清单](https://github.com/GTNewHorizons/GT-New-Horizons-Modpack/blob/3d40134d616edcde87d4d42d434e2b7d0617fdeb/README.md#modlist---newhorizons) 沿用这三项和 UniMixins 0.3.1。RemixClient.isCompatiblePack 已接受这组版本，指定 gtnhGameDir 时可直接使用两代发行 JAR 编译。

在 2.9.0 隔离实例临时替换上述三项及 lwjgl3ify 的 forgePatches，日志确认 AngelicaWeatherBatchMixin 注入 WeatherRenderer$WeatherBatch 并完成夜间地形实测。未验证完整 2.9.3 整合包或实际降水。

用 `javap --multi-release 21` 比较两代发行 JAR，核对了 40 个所选 Angelica/Celeritas/Iris/CTM 声明、lwjgl3ify 的 `DisplayEvents#addPreSwapchainInvalidatingChangeListener` 及 GTNHLib 的 3 个 `TessellatorManager` 声明，均一致。新版 `CeleritasWorldRenderer#drawChunkLayer` 的字节码仍调用本项目拦截的 `AngelicaRenderSectionManager#renderLayer` 描述符。完整整合包的 GLSM 状态、Native Present 和画面仍待游戏内验证。2.9.2 先以 OpenGL、无活动 Iris 光影包为兼容验收环境。还要重验更新后的 Chisel、GT5 和 AE2，特别是连接材质、ISBRH 与缓存模型。若实例另装 LiquidLogged，Angelica 2.2.46 会在区块建造中额外输出含液方块的流体。现有透明分类从世界方块及 UV 推断归属，需要独立覆盖验证。 [Angelica 2.2.46](https://github.com/GTNewHorizons/Angelica/tree/996fb54cb05e256ea6039f4e2c8457a221a179b7) · [LiquidLogged 区块建造改动](https://github.com/GTNewHorizons/Angelica/commit/d1e7838cf9fa578c9944c64d48677cf310cdac93)

连接纹理验收应使用可观察到拼接差异的方块。优先检查相邻与隔开的 Chisel 方块、透明/镂空 CTM 玻璃、工作中的 GT 线圈，覆盖区块边界、资源包重载、移除相邻块和 RTX 开关。对已接管表面同时比较直视和镜像中的选片、边框及材质。保留无法归类的覆盖层、特殊 Alpha Blend 和未知材质的宿主路径。连接纹理目前只完成静态版本与接口审查。

## Angelica 2.2.43 连接纹理和颜色归属

基线为 GTNH 2.9.0、Angelica 2.2.43 和 Celeritas 2.5.14-GTNH。用 OpenGL 和 `-Drtxremix.gtnh.primaryScene=true` 验收，分别测试 Compact 与 Vanilla-like。先用相邻与隔开的 Chisel 不透明方块检查选片，继而检查镜面反射、跨区块边界、添加或拆除相邻方块及资源包重载。用玻璃边框、未知透明叠层、水面、实体和手持物检查前后遮挡。切换 RTX 或在区块重建未完成时确认宿主画面可用。真实连接纹理及画面仍待 RTX 5070 验收。

已用发布 JAR 的实际 OpenGL 合成着色器验证地形覆盖不足时保留宿主颜色、部分深度置信度仍输出纯 RTX 颜色、同深度叠层不被覆盖，以及 RTX 深度缺失时的回退。现有透明回归在两种合成模式和两种宿主深度策略下均通过。

### Angelica 2.2.43 透明网格版本校验

待 RTX 5070 记录 Compact 和 Vanilla-like 的开关对照。在同一存档用 `-Drtxremix.gtnh.primaryScene=true` 和 `-Drtxremix.gtnh.physicalGlass=true` 验证基线，再加 `-Drtxremix.gtnh.celeritasTranslucentProvenance=true`。跨区块放置染色玻璃、玻璃板、冰、水及一个宿主透明方块。更换区块接缝另一侧的玻璃颜色，放水及收回相邻水源，观察更新前的宿主回退和更新完成后的反射、折射及接缝。再验证资源重载，并在 AE2 采集开关同时启用时确认两组 Mixin 正常加载。

逐面校验时分别开启和关闭 Angelica 的透明排序。用有额外覆盖图块的连接玻璃对照普通染色玻璃，再转头或跨区块移动，检查排序和重建期间的水面、两组玻璃和原有覆盖层能否稳定出现。记录开启实验后缺少可信数据的区块是否正确回退。

### 渲染所有权离屏回归

用 Java 17 或以上版本，在仓库根目录对 `build` 生成的发布 JAR 执行。脚本使用 Prism 缓存的 LWJGL 3.3.1，在隐藏的 OpenGL 4.5 窗口运行实际合成着色器。用例输入使用预置的颜色和深度纹理，游戏内原生追踪、DLSS 和 Vulkan 呈现另行验收。

```powershell
$lwjgl = "$env:APPDATA/PrismLauncher/libraries/org/lwjgl"
$modules = 'lwjgl','lwjgl-glfw','lwjgl-opengl','lwjgl-natives-windows','lwjgl-glfw-natives-windows','lwjgl-opengl-natives-windows'
$jars = $modules | ForEach-Object { "$lwjgl/$_/3.3.1/$_-3.3.1.jar" }
$joml = "$env:APPDATA/PrismLauncher/libraries/org/joml/joml/1.10.5/joml-1.10.5.jar"
$bridge = 'F:/prism/codex-rtx-remix-gtnh/.minecraft/mods/lwjgl3ify-3.0.42.jar'
$log4j = Get-ChildItem "$env:USERPROFILE/.gradle/caches/modules-2/files-2.1/org.apache.logging.log4j/log4j-*/2.0-beta9-fixed/*/log4j-*-2.0-beta9-fixed.jar"
$classpath = (@('build/libs/rtxremixgtnh-0.1.0-alpha.1.jar', 'build/rfg/recompiled_minecraft-1.7.10.jar', $joml, $bridge) + $jars + $log4j.FullName) -join ';'
$classes = 'build/ownership-probe'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
javac --release 17 -cp $classpath -d $classes tools/fixtures/RenderOwnershipProbe.java
if ($LASTEXITCODE -eq 0) {
    java -cp "$classes;$classpath" com.nvidia.rtxremix.gtnh.client.RenderOwnershipProbe
}
```

### 游戏内测试矩阵

| 路径 | 旧版已知范围 | 新架构需要验证 |
| --- | --- | --- |
| Forge | 不透明和镂空区块、树叶、RTX 水面、GT/AE2 机器与部分箱子 | 区块重建、跨区原点偏移、叶片远近切换、水面进入和退出、机器深度 |
| RTX 主场景 | 混合合成 | `-Drtxremix.gtnh.primaryScene=true`。在 Forge 和 Angelica/Celeritas OpenGL 的 Compact 与 Vanilla-like 布局中，核对同一场景的 `RTX primary terrain frames`、`late raster composites` 和 `deferred water composites`。对照区块加载、资源重载、第二轮 TESR、水面、玻璃、其他流体和叠层。分别运行 OpenGL 和 RTX Vulkan Native Present，检查手持物、HUD、画面节奏及帧生成。游戏实测待完成。 |
| 染色玻璃完整方块 | 原版透明层 | 在 `primaryScene` 加上 `-Drtxremix.gtnh.physicalGlass=true`，查看 `/rtxremix status` 中的 `stained glass/ice composites`。用 16 色、多层及区块边界接缝，检查波纹水面前后玻璃、实体遮挡、金属倒影、白地板上的彩色光、资源包及原版透明回退。逐组复测 Forge、Celeritas Compact 和 Vanilla-like。计数表示已执行带玻璃或冰的合成，折射和阴影必须在 RTX 5070 上观察确认。 |
| 16 色染色玻璃板 | 原版连接模型 | 同一实验开关。在 Forge、Celeritas Compact 和 Vanilla-like 中分别观察单片、两向直线、转角、三向、四向及上下叠放。检查俯视顶盖、平视两侧的透射和边缘贴图，以及不同颜色相连、连接纹理回退、与水交叠及相邻方块更新。RTX 5070 游戏验证待完成。 |
| 无色玻璃和玻璃板 | 原版镂空边框 | 同一实验开关。确认 `clear glass composites` 增长后检查透明区域、边框贴图、天空、窗后的不支持实体、窗前的粒子、玻璃与水互换顺序，以及窗口尺寸变化时的回退。分别测 Forge 和两种 Celeritas 顶点布局。计数记录提交过合成，最终画面待 RTX 5070 游戏验证。 |
| 原版冰及介质接缝 | 原版透明层 | 同一实验开关。用 Forge、Celeritas Compact 和 Vanilla-like 检查冰与水或玻璃跨区块相邻、挖掉邻块再重建，以及按方块的 `rule.minecraft:ice=host_raster` 回退。测试资源重载后的恢复及致密冰、CTM 冰的原版绘制。光学效果待 RTX 5070 验证。 |
| 第一人称同帧提交 | 手臂、手持物和叠层由游戏渲染 | 在主场景上添加 `-Drtxremix.gtnh.captureFirstPerson=true`。对照空手、方块、工具、弓和 Forge 自定义手持物，核对 `first-person parts`、挥手、换物、切换第三人称、倒影、水面遮挡和水下叠层。检查调用 Forge 自定义手绘制事件的回退。原版手臂和手持物颜色保留，RTX 5070 游戏实测待完成。 |
| Forge 持久箱子 | 现有 Forge 箱子的盖、锁扣和箱体 | 可单独启用 `-Drtxremix.gtnh.retainedChests=true` 检查开关盖、替换、卸载、坐标原点偏移和资源包重载 |
| 通用模型捕获实验 | 箱子走已有专用捕获，其他实体及 TESR 用宿主画面 | `-Drtxremix.gtnh.captureEntities=true`。RTX 5070 待验证。Forge 与 Angelica 分别检查移动的原版生物、第三人称玩家、使用标准模型的 TESR 和直接绘制纹理四边形的 TESR。结合 `world entity parts submitted`、阴影、反射、卸载、资源重载和维度切换结果判定。对照移除开关后的同一画面，确认镂空边缘、半透明实体及自定义绘制回退正确。 |
| Forge 批次颜色接管 | 同帧实验仍绘制原版颜色 | `-Drtxremix.gtnh.tessellatorRtxColor=true`。需要常规 RGBA8/D24 无模板帧缓冲和 OpenGL 兼容模式。RTX 5070 待验证。检查多个兼容纹理四边形以及近处批次遮挡远处批次时 `Tessellator color handoffs` 是否增长。加入中间的非候选颜色或深度绘制，再检查 `raster replays` 和画面回退。记录窗口变化、资源重载和 Vulkan 呈现结果。 |
| Angelica 箱子实验 | 箱子由 Angelica 绘制 | `-Drtxremix.gtnh.angelicaChests=true`。分别设定 `config/angelica-modules.cfg` 中的 `enableTESRChestCache` 为 `true` 和 `false`，重启后检查普通箱、双箱、末影箱的开盖、受光、前景遮挡、资源包重载和维度切换。再用 `-Drtxremix.gtnh.retainedChests=true` 验证持久实例，并确认水晶箱及陈列物品仍由宿主正确渲染。 |
| Angelica 通用缓存 TESR | 模板由 Angelica 绘制 | 在无 Iris 光影包的 Angelica OpenGL 上开启 `primaryScene`，用启用了网格缓存的告示牌或头颅等非箱子 TESR 检查 `cached TESR parts`、贴图初次载入、视角移动、换贴图资源和区块卸载。核对普通、镂空及 Alpha 混合部件在遮挡与反射中的表现，并保留特殊叠层的宿主画面。游戏实测待完成。 |
| AE2 智能线缆和 ME 接口 | 常规宿主地形与 TESR | 开启 `primaryScene` 和 `captureAe2`。在 Forge 及 Angelica 两种顶点格式测试孤立线缆、连接频道灯、面板接口、堵料染色、伪装板和动态部件。测试增删伪装板与跨区块连接时的旧网格退役，并观察同一区块的冰和水是否继续合成。RTX 5070 游戏验证待完成。 |
| 使用方块图集的实体 | 掉落物和其他实体各自读取已绑定的贴图 | 在大方块图集场景下检查掉落方块、使用方块贴图的玩家装备及模组 TESR。对照固定染色、Alpha 边缘、RTX 反射、资源重载、关开 RTX 和世界切换。现有宿主颜色保留，游戏实测待完成。 |
| 掉落物与手持装备 | 掉落物和装备由游戏渲染 | 开启 `primaryScene`，比较 Forge 和 Angelica OpenGL 中的普通图标物品、堆叠掉落方块、染色装备、第三人称手持物与附魔叠层。在 Angelica 观察 `/rtxremix status` 的 `instanced template parts`，确认冷缓存和复用时都能提交。用 GTNH 的 4096×4096 物品图集检查 UV、拾取后部件退役和 `F3+T`。附魔光效和原版颜色保留，物品图集动画同步与 RTX 5070 游戏实测待完成。 |
| Angelica/Celeritas | Compact 与 Vanilla-like 网格。不透明与镂空地形进入 RTX，透明层由游戏渲染。 | 两种顶点布局、区块段卸载与复用、Iris 暂停与恢复 |
| Celeritas 原版水面实验 | Angelica 的透明层由游戏渲染 | `-Drtxremix.gtnh.celeritasWater=true`，检查静水、流水、群系、区块边界、贴图重载、玻璃和模组流体遮挡，两种顶点布局分别测试 |
| 原版和模组特殊输入 | 一般实体、手持物、玻璃、模组流体及粒子由游戏渲染 | 遮挡与合成正确，现有覆盖与 A 一致 |
| 世界和窗口 | GL 合成和可选 Vulkan Native Present | 区块卸载、维度切换、退回标题、最小化与恢复、窗口/全屏切换、退出和再次启用。检查共享图像重建期间的呈现 |
| 方块图集重拼 | 图集材质和区块数据重新生成 | 两个后端分别在 `F3+T` 或更换资源包后检查旧纹理坐标消失、原版画面回退及光追重新覆盖已加载区块 |
| 光源生命周期 | 方块灯、机器面板灯和各项天空光照 | 火把位置与亮度、机器面板灯、跨坐标原点、同一天气内的时间推进、日夜交接及无天空维度 |
| 深度合成 | 地形遮挡、箱子和水面匹配 | 尺寸或深度附件变化后恢复；玻璃及实体遮挡水面；多重采样或其他帧缓冲走原版路径 |

使用测试存档副本。发现回归时保留 `/rtxremix status`、日志、配置、相机位置及 A/B 截图。实验开关可单独切换。移除 `-Drtxremix.gtnh.retainedTerrain=true` 并重启可恢复逐帧地形提交。移除 `-Drtxremix.gtnh.asyncTerrain=true` 并重启可恢复在游戏渲染线程解码区块顶点。移除 `-Drtxremix.gtnh.retainedChests=true` 并重启可恢复逐帧提交箱子部件。

## RTX 5070 初测结果

| 路径 | 实机结果 | 证据 |
| --- | --- | --- |
| Forge OpenGL | `6f3c083` 通过地形、河面折射和机器灯检查 | 三场景报告 `retained terrain` 和 `ray-traced terrain visible`，机器测试室报告 4 个面板灯。固定河岸截图恢复折射，日志确认 RTX 水面写入了游戏画面 |
| Angelica Compact OpenGL | `4fbe30c` 通过地形和机器灯启动检查 | 同一三个场景均报告光追地形，机器测试室报告 4 个面板灯。水面实验关时 A/B 均保留宿主水面。移动后仍需记录原位置队列回落 |

环境、场景及原始数据位置见 [实机初测](BENCHMARKS.md#2026-11-24-实机初测)。

### 区块和世界切换回归

回归在独立存档副本上运行。先修改河边可见方块并检查区块重建，再调用与 F3+T 相同的 `refreshResources()` 入口。随后飞行 420 格，在终点原地采样，传送至机器测试室，进入下界固定房间，退回标题并重进同一存档。首次用普通地狱门落点时角色被传回原维度，改用固定落点后验证了跨维度场景清理。

| 路径 | 构建 | 资源重载与区块更新 | 移动结束 → 原地停留 20 秒 | 世界切换 |
| --- | --- | --- | --- | --- |
| Forge | `6f3c083` | 新放置红色羊毛参与光追，资源重载后材质与折射水面恢复 | 196 → 878 个已上传区块段，待上传/异步队列归零 | 下界可见光追，标题页 0 区块段和 0 灯光，回主世界确认光追恢复 |
| Angelica Compact | `34f92bc` | 修复后恢复可见光追，羊毛仍在原位 | 132 个待上传和 4 个异步区块段均归零，已上传 1662 → 1825 个 | 下界可见光追，标题页 0 区块段和 0 灯光，回主世界确认光追恢复 |
| Angelica Vanilla-like | `34f92bc` | 区块重建和资源重载后恢复可见光追 | 313 个待上传和 4 个异步区块段均归零，已上传 1504 → 1814 个 | 下界可见光追，标题页 0 区块段和 0 灯光，回主世界确认光追恢复 |

`6f3c083` 在 Compact 的资源重载阶段一直等待区块重建，伴随 Angelica 工作线程反复重建。`34f92bc` 在主动调用宿主重建成功返回后确认本次图集更新，Compact 复测继续完成全部步骤。Forge 与 Angelica 的截图、运行日志和设置快照分别保存于 `.local/renderer-next-qa/matrix-20261124-200211/L-forge` 和 `.local/renderer-next-qa/matrix-20261124-201059`。

本轮使用阶段截图验证画面和恢复情况。资源重载和切换期间的连续画面仍待录像核对。

最终 `34f92bc` JAR 又在 Forge 固定河岸上通过启动与折射检查，日志和截图位于 `.local/renderer-next-qa/matrix-20261124-201936/B-forge`。最终三种布局的世界切换回归各保存 10 张截图，日志中没有 RTX 模组的 WARN 或 ERROR。

### 地形接入 renderer-core 后的验证

2026-11-25 在 RTX 5070、独立 GTNH 2.9.0 实例和复制存档上验证。资源所有权迁移中间包（SHA-256 以 `10E17C0A3B9B` 开头）通过 Forge 和 Angelica Compact 的完整区块及世界切换回归。包含快照调度迁移的 `1eac06b` 最终包（`649FA2859DA2`）通过 59 项 JVM 测试及 Angelica Vanilla-like 的同一套实机回归。

Vanilla-like 在块更新、图集重载、飞行、传送、下界及返回主世界后均恢复可见光追。飞行结束时有 119 个待上传区块段、4 个异步准备任务和 8 个待退役网格，原地停留 20 秒后三项均为 0。标题页的区块段、方块灯和待退役网格均为 0。启用 Celeritas 水面后，重载和重进存档均再次确认折射进入游戏帧缓冲。三组完整回归各保存 10 张截图，运行日志、构建散列和配置见 `.local/renderer-next-qa/matrix-20261125-005627`。

最终包也在固定河岸复测 Forge 逐帧提交、Forge 持久提交和 Angelica Compact 持久提交。三组均确认光追地形及游戏帧缓冲中的折射水面，持久提交组同时启用异步区块准备。六组验证均完成，无 RTX 模组 WARN 或 ERROR，也没有新增崩溃报告。固定河岸证据见 `.local/renderer-next-qa/matrix-20261125-010814`。

### 可选箱子与 Celeritas 水面

使用 `34f92bc` 的同一个 JAR，在 RTX 5070 上通过独立 GTNH 2.9.0 实例验证。每组单独启用对应的实验开关。

- **Angelica 普通与缓存 TESR。** 使用 `-Drtxremix.gtnh.angelicaChests=true`，分别把 `enableTESRChestCache` 设为 `false` 和 `true`。单箱、双箱和末影箱分别采集到 3 个部件，合成查询确认光追箱子像素。开合时盖子从 0 到 1 再回到 0。拆掉单箱后，对应部件从下一张采样中消失。资源重载后继续捕获剩余的双箱和末影箱。走出原区域时清空原区域箱子部件，回到原区域时原点由 0 变为 1024，双箱和末影箱恢复采集。原始截图和日志见 `.local/renderer-next-qa/matrix-20261124-202724/X-ordinary` 和 `X-cache`。
- **Forge 持久箱子。** 使用 `-Drtxremix.gtnh.retainedChests=true`。最终测试日志确认 Forge 后端生效，单箱、双箱和末影箱可开合，前景方块遮住后方箱子的重叠部分，拆除后的单箱部件未再出现。资源重载后仍能捕获剩余箱子，在原点 2048 处只捕获新区域的箱子，切到下界只捕获下界箱子，返回后恢复主世界箱子。截图可见水晶箱里的钻石。有效证据在 `.local/renderer-next-qa/matrix-20261124-204720/X-forge`。较早矩阵的 `X-forge` 仍加载了 Angelica，已排除该轮记录。
- **Angelica 缓存 TESR 与持久箱子叠加。** 同时启用 `angelicaChests` 和 `retainedChests`。在独立复测中，初始单箱、双箱和末影箱均进入光追，开合正常。单箱拆除后只提交仍在原地的双箱和末影箱。传送到原点 2048 和进入下界时只提交各自场景中的箱子，返回后恢复主世界箱子。水晶箱由宿主绘制，靠近时其中的钻石可见。10 张截图和运行日志位于 `.local/renderer-next-qa/matrix-20261124-204720/X-retained`。
- **Celeritas 水面。** 使用 `-Drtxremix.gtnh.celeritasWater=true`，在同机位用面板对应的折射开关先关后开。静水池横跨沼泽、针叶林和区块边界，旁边有阶梯流水和模组油池，前方用红色染色玻璃遮住部分静水。Compact 与 Vanilla-like 均确认裸露水面折射及阶梯流水可见，玻璃和油池保持可见。玻璃后方及少量岸边像素保留宿主水色。刷新资源后两种布局再次确认水面折射，Compact 的阶梯水状态在刷新后发生了变化。原始三阶段证据见 `.local/renderer-next-qa/matrix-20261124-204222/W-compact` 和 `W-vanilla`。

## Distant Horizons

Angelica 2.2.43 与 Forge17 preview8-rple-biomes 的实验性兼容。启用 DH 的 DEFAULT 渲染器，建议保留 DOUBLE_PASS，让晚合成能在不透明阶段取得渐变。仅在透明阶段渐变或关闭渐变时，不额外推断过渡距离。可用 `-Drtxremix.gtnh.distantHorizons=false` 关闭桥接。其他 DH 版本的内部着色器名称和 uniform 顺序可能不同。

272 项 CPU 测试通过。RTX 5070 OpenGL 4.5 RenderOwnershipProbe 检查白天直出未命中、附件替换、渐变起点前、中点、终点后、深度保持及下一帧失效。未覆盖远景水面、真实山地移动、各天气色差及长时间性能。

使用 RTX 云层时建议在 DH 中设置 `enableCloudRendering = false` 并重载世界，避免叠加方块云。桥接不会自动修改 DH 配置。实测近景 8 区块、DH 32 区块时，地平线偏蓝已改善，超平坦地面仍可辨认远近明暗带。详见 [实机记录](BENCHMARKS.md#distant-horizons-首轮功能验证)。

DH preview8 水面回归已在超平坦水世界复测，原生与 DLSS 均恢复近景反射。成功捕获透明绘制时由 RTX 执行水面渐变，跳过 DH 第二次全屏渐变。远水仍偏蓝，尚未验证用户原存档的沼泽及睡莲。

### DH 远景光追范围

Forge17 preview8-rple-biomes 主世界非水下视角默认启用简化地形和水面网格。用 -Drtxremix.gtnh.distantRtx=false 关闭原生远景提交。未就绪、超预算和其他透明材质保留 DH 绘制。RTX 天空生效时跳过 DH 的距离雾，保留天空本身的大气效果。上述行为取代前文仅混合远景和改写雾色的说明。尚未验证其他 DH 版本和复杂存档。

简化网格还需 GlDhMetaRenderer 提供同帧深度和有效投影。未知投影时仅保留 DH 远景路径。未接管其他光影包的渲染器，不要求同时开启 Iris 光影包和 RTX。此适配不改变原有距离雾开关。

### Complementary + Euphoria 的过渡方式

在 Test 的 Angelica 默认区块追踪下，8 区块配置对应 112 格有效视距。约 45–67 格的渐变只影响 DH 光栅图层，近景由深度遮挡。实际光追网格继续在近景边界外提交。测试版本为 Forge17 preview8-rple-biomes。无需同时开启其他光影包。空气雾仍由 RTX 图形设置控制，设置为 0 时不额外叠雾。非默认区块跟踪、其他 DH 版本和第三方渲染器尚未验证。

陆地简化网格优先覆盖接缝外 64 格，范围外继续使用 DH 材质和简化光照。极密集地形在交界带内仍可能超过 24 万面。水面网格不受新增距离限制。

### GTNH 2.9.0 与 DH preview8（2026-12-13）

Angelica 2.2.43 下验证了 DH 64 区块的河谷场景。支持低分辨率深度的连续斜坡匹配，原生直接输出漏射时保护宿主深度。只有深度的预绘制没有可恢复的宿主颜色。水平面占用是近似值，不能保证河面无色差或天际线无亮点。快速转身、长距离移动与跨维度仍需单独复测。

### DH 远水遮罩（2026-12-13）

DistantScene 必须标注 Lwjgl3Aware，否则 GTNH 会把 MemoryUtil 重写到不存在的 lwjglx 包。首轮实机日志证实该问题，补上声明后重新验证。独立遮罩适用于已上传的 DH 顶面。未提交、超预算、无可见水面的区域仍有回退。额外的遮罩绘制和缓存有开销，尚未单独测量。

## Angelica Pass 0 多对象范围（2026-12-13）

默认启用 pass0Entities、pass0BasicMachines、pass0ReducedDepth。分别使用 JVM 参数 -Drtxremix.gtnh.pass0Entities=false、-Drtxremix.gtnh.pass0BasicMachines=false、-Drtxremix.gtnh.pass0ReducedDepth=false 关闭。关闭实体提前提交后仍有原有的普通采集路径。

适用范围为第一人称、区段已完整覆盖且无透明绘制的场景。当前适配成年无鞍猪、成年牛、独立普通箱、陷阱箱、末影箱和由地形覆盖且没有 IMTERenderer 的 GT MTEBasicMachine 派生类。幼体、乘骑、受伤、隐身、特殊效果、双箱、额外 TESR 和其他未验证对象保留宿主路径。场景检查使用已加载列表，视野外对象也可能阻止提前输出。实体和方块实体列表各限 128 个候选。未接管任意自定义 GL 绘制。

DLSS 要求输出颜色与目标同尺寸，主深度各轴至少为输出的一半，允许等比舍入。低分辨率提前接管仅对已提前提交对象的无 DH 场景生效，空场景保留现有完整宿主深度的后期直出。GPU 验证检查完整写入和深度有效性，无法还原子像素几何；近处运动轮廓和细杆遮挡仍需在实际基地复查。

## Personal Space 1.0.41

仅接管原版天空模式，保留自定义天空和维度禁云设置。RTX 体积云独立于原版云开关，默认云量 55%，45% 对应原云量，0% 关闭。

夜间镂空采样复用沿用 OpenGL 4.5，使用常量偏移 ±2 的 textureGatherOffset。原生深度、白天与水面不启用这段处理。

DH 轮廓稳定处理仅在独立 DH 颜色与深度生效且 RTX 深度分辨率较低时启用。原生深度和没有 DH 的场景维持原有行为。

## 2026-12-18 · DLSS 地形轮廓稳定性

适用于普通不透明地形 DLSS / DLAA 合成。early Pass 0、水、延迟透明和特殊形状沿用原路径。Forge 无 Angelica 时白天远树仍有闪烁。2.9.3 依赖构建通过，实机仅测 2.9.0 无 DH。

DLSS 地形轮廓处理兼容同帧实体形状附件和延后水面，保留形状、水、玻璃和后绘覆盖检查。

### 2026-12-19 上游颜色输出实验

仅供对照的 JVM 参数 `-Drtxremix.gtnh.experimentalUpstreamColor=true` 默认关闭。仅在满足整帧条件的后期地形绘制中生效。可能失去星月、雾和 DH 过渡。删除参数并重启即可恢复。GTNH 依赖的发行版 Runtime 为 a00da12a，上游 main 的 packman/remix-sdk.packman.xml 指向 2555bbc3，内存纹理格式接口有变动。本实验保留 GTNH 的 JNI 和 Runtime。

## 2026-12-20 · 树冠和远景修复

沿用 v0.1.1 配对的 a00da12a，无需替换 DLL 或新增启动参数。实机为独立 GTNH 2.9.0、Angelica 2.2.43、LWJGL3ify 3.0.42、DH preview8、RTX 5070。DH 着色器特征不匹配时不修改投影。冷色暗材质紧邻天空仍可能被误判。原生呈现退出改为先释放 GL 资源，窗口销毁后再关闭 Runtime，运行时的设备对象未完全释放提示仍可见。未验证完整 2.9.3、用户存档或其他显卡。

2026-12-20 用户在 Test 开启 DLSS 仰看夜间樱花树冠时发现大片粉紫叶片被压成黑影。定位为 `layeredCutout` 将 `B >= R > G` 的粉紫受光叶片及近中性灰表面误判为照明穹顶混色。收紧为大气瑞利/夜云青蓝色度锥（`B > G > R`）并同步清理 `coveredLodStart` 生命周期后，隔离实例实测 Biomes O' Plenty `pinkcherry` 与 `jacaranda` 受光树冠黑影像素减少约 98.9%，同时保留午夜双层橡树树冠去蓝边与低闪烁表现。

## 可选的 Pass 0 实体与仓室扩展（未验证）

`-Drtxremix.gtnh.pass0ExtendedOwners=true` 默认关闭，依赖 Angelica 与 pass0Entities。增加成年鸡、剪毛成年羊、普通双箱和陷阱双箱。带羊毛、幼体、自定义鸡羊或双箱渲染器、双箱配对不完整时保留原路径。牵绳和身上带箭的动物在基础路径也回退。启用 pass0BasicMachines 时，扩展允许无 IMTERenderer 的 GT MTEHatch 派生类复用地形。128 个候选限制、透明层和 DH 原有条件不变。

## 机器房与混合地形（2026-12-21）

沿用默认的 angelicaPass0Handoff、pass0Entities 和 pass0BasicMachines。用 `-Drtxremix.gtnh.angelicaPass0Handoff=false` 可整体退回后期路径。pass0ExtendedOwners 仍默认关闭。开启后已在隔离 2.9.0 中检查四向普通双箱、输入输出仓和总线、鸡、剪毛羊和羊毛恢复。陷阱双箱、跨区段拆装、额外资源包和其他模组提供的渲染器仍需专测。

128 的方块实体限制约束的是需提前验证的模型。GT 普通机器经世界归属、精确分派器和 IMTERenderer 检验后不占该额度。仍在分派范围内的未知渲染器和 SectionBuiltBlockEntity 保留宿主绘制。动态和无限边界不使用静态视锥排除。无效对象、候选溢出和不完整配对均保守回退。普通实体仍使用原有的全世界检查及数量上限。

降低内部分辨率时，透明地形继续保留宿主深度。原有 DH 低分辨率提前提交限制、水下及自定义天空条件继续生效。2.9.3 的 Angelica 2.2.46、LWJGL3ify 3.1.0、GTNHLib 0.11.58 通过编译和单测，未启动完整 2.9.3 整合包。

## 2026-12-22 · 大型基地帧率优化开关与兼容性（`gemini/base-fps-optimization`）

- **方块面光合并与上限**：默认启用同平面面光源合并（`-Drtxremix.gtnh.mergeBlockLights=false` 可退回逐格面光），小尺寸灯笼与微方块面光保持独立不合并；默认方块光源上限由 `768` 调整为 `384`（`LAMP_FACE` 上限 `128`），并可在 `/rtx` → 光照页通过「方块光源上限」在 `128/256/384/512/768` 间实时调节（若启动参数显式指定 `-Drtxremix.gtnh.maxBlockLights=...` 则在玩家未于菜单修改前优先沿用该参数）。
- **间接光反弹下限与 DLSS 档位**：取消自定义预设下 `rtx.pathMinBounces=3` 的硬编码，默认回落至 `1`（允许 Russian Roulette 提前终止，可通过 `-Drtxremix.gtnh.minIndirectBounces=<n>` 覆写）；`/rtx` → 画质页开放 `1`/`2` 反弹上限及 DLSS `超级性能` 档位。
- **`COVERED_WITH_COLOR` 只写深度与 `GL_RG32F` 清玻璃复用**：基地因存在 TESR 保留地形颜色时，仍可开启透明层与已捕获实体/箱子只写深度；当 vanilla DH 宿主渐变生效（`distantTerrain && !separateDistantLayers()`）时自动保持透明层宿主颜色以确保远水雾化一致。`-Drtxremix.gtnh.angelicaTranslucentDepthOnly=false`、`-Drtxremix.gtnh.angelicaEntityDepthOnly=false`、`-Drtxremix.gtnh.reuseTranslucentMasks=false` 均可逐项回退。
- **验证状态**：329/329 JVM 单测、RTX 5070 OpenGL 4.5 离屏 `RenderOwnershipProbe`（含 `GL_RG32F` 清玻璃掩码复用与 `COVERED_WITH_COLOR` 只写深度透明合成）及 `NightCutoutProbe`（224/224）全项通过；用户实际大型 GTNH 基地帧率与观感待实机复核。

### 2026-12-22 · Angelica 覆盖表

内容相同的 128×128 R32UI 表复用现有缓冲。任一就绪位或待上传位变化都触发更新，包括静止视角。保持 Forge、DH、透明回退、DLSS、光照和 Runtime 配置。

桌面 RTX 5070 自动路径默认请求 Ray Query (RGS)。`-Drtxremix.gtnh.rayQueryRayGen=false` 恢复 Runtime 选择。其他 GPU 默认不变。
