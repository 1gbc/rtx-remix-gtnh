# TODO 清单

记录当前 `gemini/composite-mask-perf` 与 `gemini/godforge-rtx` 分支的已完成事项与后续待办计划。详细性能分析见 [`PERFORMANCE_ROADMAP.md`](PERFORMANCE_ROADMAP.md)。

---

## 待办 · 框架白边（2026-12-13）

- 第 11 版基地截图中，深色框架与明亮天空相接的细杆和镂空边缘仍有白边。保留同机位原生与 DLSS、宿主与 RTX 的对照需求。暂缓处理，独立于 DH 和提前采集工作。

## 一、已完成

### 性能优化（第一梯队 + 第二梯队）
- [x] **T1-1**：削减 `TerrainComposite` 与 `RemixSession` 冗余全屏拷贝、FBO 状态查询和未用纹理单元状态保存；`PRIMARY_SCENE` 下默认开启 `angelicaTranslucentDepthOnly=true`。
- [x] **T1-2**：为 `GeometryDepthMask` 各离屏通道补齐视锥剔除与空通道跳过，移除热路径 FBO 完整性校验；无清玻璃时物理透明遮罩降为 64-bit `GL_RG32F`。
- [x] **T1-3**：对 RTX 完整接管的箱子、缓存 TESR 与刚体实体模型启用 Angelica 仅深度着色（`angelicaEntityDepthOnly=true` / `retainedChests=true`），并为 `GeometryDepthMask#renderShapes` 增加包围盒视锥剔除与 VBO 绑定缓存；矩阵上传改用直接 `FloatBuffer` 兼容 Angelica GLSM。
- [x] **T2-1**：新增 `CeleritasTranslucentSortMixin`（Angelica 下无条件加载），跳过已 100% 由 RTX 接管透明层的区块 CPU 排序与索引重传（`skipTranslucentSort=true`）。
- [x] **T2-2**：优化 `BlockLights` 大基地光源筛选缓存与 `CellCounts` 原生哈希表，减少每帧重排与装箱开销。
- [x] **T2-3**：新增实验开关 `-Drtxremix.gtnh.experimentalSkipAngelicaOpaqueDraw=true`（默认关闭）用于摸底跳过 Angelica Pass 0 不透明地形绘制的帧时间上限。
- [x] **T2-4**：优化 `TerrainScene.RawSurface` 零拷贝移交与 `CeleritasTranslucentCapture#captureOpaque` 预扫描快速跳过无目标区块。

### GTNH 大型机器动画 RTX 原型（诸神锻炉 Forge of the Gods）
- [x] **旋转圆环几何接管**：通过 `GodforgeRenderMixin` + `GodforgeScene` 捕获 `RenderForgeOfGods` 的三个旋转 `StructureVBO` 圆环（支持 GTNHLib `VertexOptimizer#optimizeQuads` 生成的 `IndexedVAO` 及 GregTech `ShaderRecipe` 的 `Usage.GENERIC` 通用着色器顶点格式），以共享 PBR 方块图集材质送入 RTX 参与实时光追着色与地面投影。
- [x] **恒星动态球形光源**：同步读取诸神锻炉中心恒星半径与颜色，向 RTX 提交动态有色球灯（`-Drtxremix.gtnh.godforgeStarRadiance`，默认 `18.0`）。
- [x] **光束与恒星光晕延迟叠加 + 重力透镜 Alpha 阈值修复**：将 `renderStarTransparentPass` 与 `RenderBeamSegment` 延后到 `TerrainComposite` 完成 RTX 合成后通过 `GLSMMatrices` 回放，解决深度专用帧缓冲下光束变实心灰白墙遮挡后方圆环的问题；将实体方块图集镂空阈值降至 `DECAL_ALPHA_THRESHOLD`（`26`）以匹配 `fadebypass` 的 `0.1` 阈值，修复 `BlockGodforgeGlass` 镂空。

### 驱动兼容性测试支持
- [x] **放宽 DXVK-Remix 最低 NVIDIA 驱动版本门限**：`RemixSession` 启动前与 `tools/Stage-RemixRuntime.ps1` 自动在实例 `.minecraft/dxvk.conf` 中写入 `dxvk.nvidiaMinDriver = 535.00`（原 DXVK-Remix 运行时内置默认值为 `616.92`），方便未升级到最新测试驱动的机器测试；支持通过 `-Drtxremix.gtnh.minNvidiaDriver=<版本号|0.00|default>` 覆盖，且尊重用户手动修改过的 `dxvk.conf`。

---

## 二、待办（TODO）

### P0 — 近期实机验证与收尾
- [ ] **诸神锻炉延迟光束与远端圆环复测**：
  - 实机确认 `1e4bff2` 后等离子光束恢复半透明且不再遮挡后方旋转环与地形；
  - 在较高视距（如 16+ chunks）与不同机位复核旋转环背面是否仍存在被裁剪或走近才显示的现象，如仍有残留则继续定位裁剪来源（视锥/远平面/TESR 边界）。
- [ ] **旧版 NVIDIA 驱动实机兼容性测试**：
  - 在 550.x–59x.x 等非 616.92 驱动上实测开启 RTX、DLSS、光照/透明合成与切世界稳定性；
  - 核实实际可稳定运行的最低驱动版本，并补充记录到 `COMPATIBILITY.md` 与 `README.md`。
- [ ] **第一/第二梯队性能收益实机基准测试**：
  - 按 `PERFORMANCE_ROADMAP.md` 第三节与 `BENCHMARKS.md` 在大基地、河岸与开阔地形固定机位跑完 A/B 对照（p50/p95/p99 帧时间与显存），记录数据。

### P1 — 扩展更多 GTNH 动态机器动画至 RTX
- [ ] **抽取通用 `StructureVBO` / `IVertexArrayObject` 动态结构捕获层**：将 `GodforgeScene` 的 VBO/IndexedVAO 转码、动态位姿提交与深度遮罩抽成可复用组件。
- [ ] **鸿蒙之眼（Eye of Harmony）RTX 适配**：评估 `EOHTileEntitySR` 的旋转星系/行星网格与星云透明层（同样需要避免半透明层提前污染 `hostTerrainDepthOnly`）。
- [ ] **其他大型 GT/TecTech 特效机器调研**：排查 `RenderingTileEntityBlackhole`、`RenderingTileEntityWormhole`、`RenderingTileEntityNanoForge`、`RenderingTileEntityLaser`、戴森球等，按价值排序逐步接入光追几何或动态光源。

### P2 — 长期架构收敛
- [x] **T3-1 第一阶段**：实现并离屏验证原生分辨率终帧 RTX 深度回填，保留宿主遮挡和低分辨率回退。实验开关 `-Drtxremix.gtnh.seedRemixDepth=true` 默认关闭。
- [x] **T3-1 整帧直出实验**：支持已证实覆盖的 Angelica 原生分辨率纯不透明场景。在 Native Present 下用 `-Drtxremix.gtnh.directRtxOutput=true` 启用，保留同帧混合回退。 [上游映射与验证](UPSTREAM_MAPPING.md#整帧-rtx-颜色与深度直出的第一轮实验)
- [ ] **T3-1 Pass 0 实机验收**：打开 `-Drtxremix.gtnh.angelicaPass0Handoff=true`，在纯不透明超平坦场景验证 RTX 提前写入颜色与深度，检查镂空地形和相机移动。再用未就绪区块、玻璃、水与箱子复核回退。对照同构建关闭此开关的 P50/P95/P99，记录 Celeritas 条件绘制的耗时。 [源码映射](UPSTREAM_MAPPING.md#angelica-pass-0-提前交付颜色和深度)
- [ ] **T3-1 整帧直出**：按绘制阶段确认实体、TESR、第一人称及透明层的场景覆盖和宿主深度依赖，验证后用上游 `TextureOverlay` + `DepthSeeder` 替代相应合成、深度遮罩和 Angelica 宿主深度重绘。
- [ ] **将 `gemini/composite-mask-perf` 与 `gemini/godforge-rtx` 合并整理并回馈主干分支**（待实机验收通过后）。
