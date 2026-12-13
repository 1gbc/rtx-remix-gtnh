# Gemini 持续优化进度 (`GEMINI_PROGRESS.md`)

## 2026-12-13 · DH 性能与渲染回归专项 Round 1（`codex/gemini-dh-performance`）

- **基线提交**：`e305de1`（基于第 9 版 `87b55a46d6c6647de65a0dfd4531e573e026ff88` 与第 7 版 `7281f6f`）
- **独立仓库 / 分支**：`D:/workmainGemini/rtx-remix-gtnh-dh-performance`（`codex/gemini-dh-performance`）
- **本轮完成提交（A → B → C → D，4 个可独立回退小提交）**：
  1. **Task A · `52082cd`** — *Stage DH tile rebuilds atomically and avoid rebuilding empty interior clips*
  2. **Task B · `14beee6`** — *Cache static distant water depth masks and align reduced-depth ray center*
  3. **Task C · `9f44e94`** — *Eliminate DH flight Piece allocations, sort only rebuild queue, and reuse scratch buffers*
  4. **Task D · `cd4eacf`** — *Eliminate redundant per-entity FBO checks, GL state round-trips, and TerrainScene upload scans*
  5. **Crash Hotfix** — `BlockLights.sectionLighting` 为仅含 microblock 发光件的区块提供可变 `ArrayList`（修复第 7 版 `7281f6f` 引入、并在第 9 版 `87b55a4` 复现的 `UnsupportedOperationException` → `GlInterop` 销毁 → `SDL3/USER32` 悬空钩子 `0xc0000005` 崩溃，新增 `BlockLightsTest.microblockOnlySectionProvidesMutableLampsListForFaceEmitters`，总计 **291/291** JVM 单测 + 离屏探针全通过）
- **验证命令与结果**：
  - `powershell -ExecutionPolicy Bypass -File ./.local/Run-DhChecks.ps1` → **`EXIT=0`**
  - **JVM 单元测试**：**290/290 全部通过**（`root=200`, `:renderer-core=90`，0 fail / 0 err；较 283 基线新增 7 项确定性 DH 回归与飞行基准测试）
  - **离屏 OpenGL 4.5 探针**（RTX 5070 / NVIDIA 621.24，Core + Compatibility Profile）：**全项 PASS**，含新增 `PASS distant water mask reuse, farPlane/camera/identity/resize/state/reload invalidation`
  - **成品 `reobfJar` SHA-256**：`CC971855959414DC5F7E26072431656FCFE91425B87626F6AA2558CD10A70FDA`
  - **实机验证状态**：未启动游戏、未改 Test/配置/存档；全部 RTX 5070 实机对照（固定河谷 64 区块、高速飞行、跨区块、负坐标与 DLSS Quality 河道蓝点复测）交由 Codex 在独立副本执行。

### 分项证据（正确性 / CPU / GPU / 内存 / 回退条件）

- **Task A（`52082cd` — 跨区块切换网格与水面一致性）**
  - **基线复现缺陷（3 项确定性测试在旧实现上 FAIL）**：
    1. 预算耗尽前抢先 `release(tile)`：`crossingChunkBoundaryWhenBudgetExhaustedHidesStaleTileWithoutEagerlyRetiringIt` 实测多退役 1 个未获重建预算的瓦片并提前释放 GL 水面遮罩 VBO（`expected 1, actual 2`）。
    2. 内圈已裁剪为空的 DH 瓦片每次跨区块重复建网并消耗 `UPLOAD_BUDGET_PER_FRAME`：`interiorEmptyClippedTileDoesNotRebuildOrBurnBudgetOnChunkCrossing` 实测饿死同帧可见外圈瓦片。
    3. 水面遮罩创建失败位于 `uploader.upload` 之后：`waterMaskFailureDoesNotLeakMeshOrDisableLandAndUploadFailureCleansUpForRetry` 实测导致新网格泄漏、`resident` 膨胀并永久置 `failed=true` 关闭全图 DH 陆地。
  - **修复与效果**：
    - `DistantScene.draw` 预检预算，预算不足时立即 `mesh.hide()` 隐藏过期实例（同帧清晰回退 DH、禁止旧水面穿岸），不抢先 `retire()`；回退至原区块可零建网复用。
    - `sameClip` 新增 `interior(...)` 与 `emptySource` 判定，内圈空瓦片跨区块不再触发重排与建网；`maxQuads` 判定计入 `resident - tile.quads` 允许瓦片自替换，超上限时显式释放旧驻留。
    - `build(...)` 改为候选资源原子预备：先建水面遮罩（失败仅降级该瓦片远水、不关陆地、不泄漏网格），再上传网格（失败显式释放候选遮罩），全部就绪后再替换旧资源并更新 `resident` / `rim`。
  - **回退条件**：单提交 `git revert 52082cd`；保留默认 200 万面、6.4 万源面预算与 2048 格远平面不变。

- **Task B（`14beee6` — 远水遮罩复用与降分辨率射线对齐）**
  - **根因与实测**：
    1. `GeometryDepthMask.renderDistantWater` 每帧分配 `new Matrix4f` 并全屏清屏重画所有远水 VBO，即便静止视角也不复用。
    2. `TerrainComposite.distantWaterHit` 的降分辨率射线中心 `(floor(uv * size) + 0.5) / size` 未对 Y 翻转的 `remixDepth` 做 `remixUv` 往返，在 `uv.y * size.y` 恰为整数的扫描线（如 DLSS Quality 2/3 缩放每第 3 行）偏移 1 个降分辨率射线纹素；且混合路径在确认命中远水前即提前采样 `readRemixColor(tracedUv)`。
  - **修复与效果**：
    - `GeometryDepthMask.renderDistantWater` 接入 `TranslucentMask` 缓存并扩展 `farPlane` 字段 + 复用 `distantWaterProjection`：同时校验目标尺寸、`renderX/Y/Z`、`rasterProjection`、`farPlane`、`standardTranslucentDepthState()` 与有序 `DepthGeometry` 对象身份；`RemixSession.resetTerrainState()` 显式调用 `invalidateCache()`。离屏 Core/Compatibility 探针验证 6 类失效场景全通过。
    - `TerrainComposite` 将 `distantWaterHit` 拆为 `distantWaterFront` + `shadeDistantWater`，修正 `center = remixUv((floor(remixUv(uv) * size) + 0.5) / size)` 并延迟 `readRemixColor(tracedUv)` 至确认远水命中后。
  - **回退条件**：`-Drtxremix.gtnh.reuseTranslucentMasks=false` 可即时关闭远水遮罩复用；代码可单独 `git revert 14beee6`。

- **Task C（`9f44e94` — 飞行卡顿与建网分配）**
  - **80 帧高速往返飞行基准实测**（`DistantSceneTest.highSpeedFlightBackAndForthAndResetReleasesAllHandlesAndTracksCost`，120 个 64×64 DH 瓦片、每瓦片 200 陆地 + 40 水面，80 帧东西往返，同为 1,105 次建网与 1,008 次水面遮罩）：
    - **JVM 线程总堆分配**：**`96,525 KiB` → `1,708 KiB`（−98.2%，56.5× 减少）**
    - **水面位置离堆缓冲分配次数**：**`1,008` → `10`（80 帧测量区间仅 1 次，且 `reset()` 后 `posFrees == posAllocs` 零泄漏）**
    - **CPU 墙钟耗时**：**`300,322 µs`（3.75 ms/帧）→ `249,632 µs`（3.12 ms/帧，−16.9%）**
  - **修复要点**：原始 `int[]` 扁平 `PieceList` 替代每帧十余万次 `Piece` 记录分配；单遍分离就绪瓦片与 `rebuildQueue` 并仅排序待建瓦片（缓存 `distSq` + `(x, z, y)` 稳定次序，近处优先且小水面不饿死）；顶点直写并单遍内联计算水面 UV；复用 `waterPositionScratch` 并在 `reset()` 释放全部暂存区与数组。
  - **回退条件**：单提交 `git revert 9f44e94`。

- **Task D（`cd4eacf` — 重复渲染与冗余 GL 查询 / 区块上传扫描）**
  - **定位与修复**：
    1. `RemixSession.wantsAngelicaEntityDepthOnly()` 原先在每个生物肢体/箱子/TESR 模板上无条件调用 `currentCompositeTarget(...)`（每部件 5 次同步 GL 查询含 `glCheckNamedFramebufferStatus`），现先以 `composite.hasDepthOnlyTerrainPreview()` 零成本短路，在 `COVERED_WITH_COLOR` / `UNVERIFIED` 场景将每部件 5 次 GL 查询降为 **0 次**。
    2. `TerrainComposite.draw(...)` 保存纹理单元绑定改用 OpenGL 4.5 DSA `glGetIntegeri(...)`，每帧省去 16–22 次 `glActiveTexture(...)`。
    3. `TerrainComposite.setSectionColorCoverage(...)` 由每帧 `glNamedBufferData` 重分配改为定长 `glNamedBufferSubData` 原位更新；缓存 `GL_MAX_CLIP_DISTANCES` 常量；`leaves != 0 && keepTerrainDepth` 改用 `copyHostDepth(...)` 消除 FBO 拷贝并顺带修复 `needReadFbo == false` 时的潜在 `GL_READ_FRAMEBUFFER` 失配。
    4. `TerrainScene.upload(...)` 改为单遍 `DrawGroup` 位掩码预扫描 + 复用 `scratchAtlasCells` + 移除 4 处 `surfaces.stream()` 管线，普通纯实心区块上传由 7 次遍历减至 1 次扫描 + 1 次 `uploadLayer(OPAQUE)`。
  - **回退条件**：单提交 `git revert cd4eacf`。

- **剩余风险与下一轮候选（Round 2）**：
  1. 本轮尚未在 RTX 5070 实机跑 DH 64 区块河谷静止/飞行帧时间 P50/P95/P99 与河道蓝点连续帧复测（交 Codex 在独立副本执行）。
  2. 下一轮可继续：
     - **D-2**：实机或带诊断开关统计 Angelica Pass 0/1 与实体深度遮罩实际绘制/回退次数，核查 `drawAngelicaOpaqueTerrain` 在 DH + DLSS 下 `retainedTerrainColorForDirectOutput` 是否可进一步减少非必要宿主色写入（需严格保底色与方块实体兼容）。
     - **D-3**：审计 `DistantScene.Rim.include`（每帧可见瓦片 × 64 扇区循环）与 `TerrainFaceLayers` / `TerrainDecals` 区块上传 CPU 热点。
     - **D-4**：审计 `WorldCamera` / `WorldEntityCapture.currentSurface()` 在大量 TESR/实体帧中的重复 GLSM 状态查询与每部件临时 `EntitySurface`/`Surface` 对象分配。

---

# 历史专题记录：Gemini 透明材质专项开发进度 (`GEMINI_PROGRESS.md`)

- **开发基准提交**：`3ecc39590e8fed3ccb0d26d5b463d4c918b209a7` (`codex/renderer-next`)
- **独立 Worktree**：`G:\work\rtx-remix-gtnh-translucent`
- **独立开发分支**：`gemini/translucent-materials`
- **协作状态**：未修改、未重置、未切换 Codex 主工作区 (`G:\work\rtx-remix-gtnh`，检查时 Codex 正处于 `ChunkManager.java` 与 `TerrainSectionMeshes.java` 的未提交开发中)。

## 2026-11-27

### 1. 仓库状态核查与独立工作区建立
- 完整阅读 `GOAL.md`、`ARCHITECTURE.md`、`PROGRESS.md`、`COMPATIBILITY.md`、`BENCHMARKS.md` 与 `README.md`，确认 Codex 已在 `ab0157d` / `ac92d24` / `3ecc395` 落地 `TranslucentSurface`、16 色原版染色玻璃方块与玻璃板体积采集及初始测试室，避免重复实现。
- 基于最新已提交的 `codex/renderer-next` (`3ecc395`) 创建独立 Git Worktree `G:\work\rtx-remix-gtnh-translucent` 与分支 `gemini/translucent-materials`。
- 验证本地 JDK 25 (`G:\work\rtx-remix-gtnh\.local\temurin25`) + GTNH 2.9.0 实例依赖可离线完成完整 Gradle 编译与测试。

### 2. NVIDIA 原生透明材质能力实测调研
- 直接核对上游 `G:\work\rtx-remix-minecraft-upstream` 的 `remix_c.h`、`remixbridge.cpp`、`BlockTextureManager.java`、`BlockQuadEmitter.java`、`TerrainRenderLayer.java` 及本项目 `rtxremix-java`。
- 确认固定版本 C API `0.16.1` (`v0.1.1` / `minecraft-rtx2-a00da12a-win64-release`) 的 `MaterialInfoTranslucentEXT` 完整支持：IOR、透射色、测量距离、透射贴图、薄壁模式 (`thinWallThickness`) 与漫反射覆盖层 (`useDiffuseLayer`)，**不支持粗糙透射 (`roughness`)**。
- 明确 NVIDIA 官方对普通无色玻璃 (`L_GLASS`) 采用 `useDiffuseLayer = true` + `transmittanceTexture = 0`（防止原版 `glass.png` 透明区灰白 RGB 将清玻璃染暗），区别于染色玻璃的 `transmittanceTexture = atlasAlbedo` + `useDiffuseLayer = false`。

### 3. GTNH 2.9.0 工业玻璃与透明方块字节码核实
- 使用 `javap` 直接核查本机 GTNH 2.9.0 (`C:\Users\1\AppData\Roaming\PrismLauncher\instances\290\.minecraft\mods`) 实际 Mod JAR：
  - `gregtech-5.09.54.265.jar`：`gregtech:gt.blockglass1` (`meta 0..10`，确认 **`meta 6` 是 `Spinmatron_Chamber_Grate` 格栅而非玻璃**，**`meta 10` 才是 `ReinforcedGlass`**)、`gregtech:gt.blocktintedglass` (`meta 0..15`)、`bartworks:BW_TieredGlass` (`meta 0..10` HV..UXV)、`bartworks:BW_ExtraGlass` (`meta 0..5`)、`gtnhlanth:casing.shielded_accelerator_glass`、`tectech:tile.quantumGlass` & `spatiallyTranscendentGravitationalLens`（自定义 `RenderDoubleSidedGlass`）。
  - `industrialcraft-2-2.2.828-experimental.jar`：`IC2:blockAlloyGlass`（确认 `Pass 0` 标准立方体）。
  - `appliedenergistics2-rv3-beta-1095-GTNH.jar`、`ae2fc-1.5.116-gtnh.jar`、`EnderIO-2.10.51.jar`、`Railcraft-9.17.36.jar`、`chisel-2.17.34-GTNH.jar`、`OpenBlocks-1.12.22-GTNH.jar`、`IronChest-6.1.13.jar`、`TConstruct-1.14.123-GTNH.jar`、`buildcraft-7.1.65.jar`。

### 4. 代码实现、自动化测试与提交
- **`61616be`**：在 `:renderer-core` 新增 `MaterialClass`、`TranslucentFallbackPolicy`、`TranslucentRuntimeCapabilities`、`TranslucentMaterialProfile`、`TranslucentMediaBoundary` 及 3 组 JUnit 5 测试（物理 Beer-Lambert 吸收、精确菲涅尔与全内反射临界角、sRGB↔Linear 颜色空间、跨区块玻璃↔水/冰介质分离、C API `0.16.1` 能力验证）。
- **`7f954e3`**：在 GTNH 模块新增 `TranslucentMaterialRegistry`（覆盖全部 6 类原版透明材质 + 已核实 GTNH 2.9.0 工业玻璃/储罐/水晶箱/CTM 规则）、`TranslucentMaterialConfig`（`config/rtxremixgtnh-translucent.properties` 独立 `key=value` 解析，支持 `#RRGGBB` 自动转线性与资源包优先）、`TranslucentGeometryValidator` 及 2 组 JUnit 5 测试（覆盖 Forge、Celeritas Compact、Celeritas Vanilla-like 全部 16 种玻璃板水平连接拓扑面积守恒与混合介质分离）。
- **`831b55f`**：新增 `tools/New-TranslucentValidationSuite.py` 与自验证通过的 `tools/fixtures/rtx-translucent-validation-suite.schematic` (64×10×42，涵盖原版清玻璃/16色染色方块与玻璃板/冰/水/多层同异色/跨区块接缝/金属镜面/日光天窗与萤石人工光/GTNH 工业玻璃全对照与格栅负向对照)。
- **测试结果**：`gradlew.bat test :renderer-core:test` **全部通过（116/116：root 43 + renderer-core 73）**，无失败、无跳过。

### 5. 交叉代码审查与交付文档
- 完成 `codex/renderer-next` (`3ecc395`) 深入交叉审查，记录 10 项具体到文件行号、触发条件、风险、修复建议与复现方法的发现，写入 `GEMINI_REVIEW.md`。
- 完成技术文档 `TRANSLUCENT_MATERIALS.md` 与交接文档 `GEMINI_HANDOFF.md`（提交 `2ebf1b9`；Round 1 全部 4 个提交已由 Codex 按原作者整合至 `codex/renderer-next` 的 `5a39ff9`）。

---

## Round 2 协同开发（基于 `5a39ff9` 审查 + 首批工业玻璃核验）

- **审查基准提交**：`5a39ff9478aa19140c8d8f12b618fc2170570ded` (`codex/renderer-next`，只读审查，未重写本分支历史、未触碰主渲染文件与 Codex 工作区)

### 1. 首批工业玻璃字节码 + PNG RGBA 像素实证与规则校准 (`ee1007e`)
- 对 GTNH 2.9.0 本地 JAR 反汇编 `BlockGlass1`、`BlockCasingsAbstract`、`BlockTintedIndustrialGlass`、`GTRendererCasing`、`BWBlocksGlass`、`BWBlocksGlass2`、`BWBlocks`、`BlockTexGlass`、`BlockMetaData`、`BlockBase` 及 `angelica-2.2.43.jar` (`BlockRenderLayer`、`AngelicaChunkBuilderMeshingTask`)，并逐张解析所有原始 PNG 的 RGBA 分布：
  - **`IC2:blockAlloyGlass`**：确认 Pass 0 / `renderType=0` / `isOpaqueCube=false`，Angelica 下稳定落入 `CUTOUT_MIPPED`；PNG 为纯二值窗格 (`a0=59%`, `amid=0%`, `a255=41%`)，须 `useDiffuseLayer=true, sampleAtlasTransmittance=false`，仅剔除同方块。
  - **`bartworks:BW_TieredGlass` (`0..10`) & `BW_ExtraGlass` (`0..5`)**：确认 Pass 1 / `renderType=0`（无 ISBRH）；发现 `BWBlocksGlass.shouldSideBeRendered` 使用 `neighbor instanceof BWBlocksGlass` 跨全部 `0..10` 档位剔除共享面，因此在 `ee1007e` 中将所有 BartWorks 硼硅玻璃 profile 统一为 `IOR=1.47` 防止跨档剔除产生开口 IOR 接缝；确认 `BW_ExtraGlass@1..5` (`*Transparent.png`) 为 `a0=77%, amid=0%`（含 `UniversiumTransparent` 纯黑 `a0` RGB），须保持 `useDiffuseLayer=true, sampleAtlasTransmittance=false`。
  - **`gregtech:gt.blockglass1` (`meta 10` 及 `0..9`)**：发现 `BlockCasingsAbstract.getRenderType()` 返回自定义 ISBRH **`GTRendererCasing.mRenderID`**（非 `0`），但反汇编确认其 `renderWorldBlock` 不调用原始 `GL11`、仅用 `Tessellator` 输出 6 面四边形加可选 `RenderOverlay`；确认 **`meta 10` (`REINFORCED_GLASS.png`)** 为纯二值窗格 (`a0=50% (0,0,0,0), amid=0%, a255=50%`) 须 `useDiffuseLayer=true, sampleAtlasTransmittance=false`，而 **`meta 0` (`GLASS_PH_RESISTANT.png`)** 为半透明窗格 (`a0=0%, amid=75%`)，已在 `ee1007e` 中由 `diffuseLayer` 校准为 `sampleAtlasTransmittance=true`；继续明确将 `meta 6` (`SPINMATRON_GRATE.png`) 标记为 `CUTOUT` 宿主回退。
- 在 `TranslucentMaterialRegistryTest` 新增 `enforcesVerifiedFirstBatchIndustrialOpticalAndPassContracts` 覆盖上述契约与单方块 `host_raster` 回退校验。
- **测试结果**：`gradlew.bat test :renderer-core:test` **117/117 全部通过（root 44 + renderer-core 73）**。

### 2. 拆分交付：`5a39ff9` 清玻璃/水遮挡审查 (`44833e6`) vs 工业 Pass 0 覆盖条件
- **`GEMINI_REVIEW.md` (`44833e6`)**：独立交付 `5a39ff9` 的 5 项可复现风险（重点包含 `[5a39ff9-CG-01]` 严重缺陷：前景不透明墙体或实体遮挡后方清玻璃时 `TerrainComposite.java:288` 直接 `discard` 截断终帧 RTX 合成），并逐项核对 Round 1 `[R-01]`~`[R-06]` 在 `5a39ff9` 中的修复状态。
- **`TRANSLUCENT_MATERIALS.md`**：独立交付 §3.1 首批工业玻璃字节码与 PNG 实测表、§3.2 工业 Pass 0 覆盖条件（含 Forge `remixGtnh$usesStandardAlbedo` 去方向阴影/AO 条件、Angelica `CUTOUT_MIPPED` 路由实证与 `CLEAR_VOLUME` 多材质绑定）及 §3.3 Pass 1 工业玻璃接入差异（BartWorks 无 ISBRH 直通 vs GregTech `GTRendererCasing` + `RenderOverlay` 保护）与显式回退清单。

### 3. GregTech `gt.blockglass1@10` 覆盖板 UV 识别可靠性与 `meta 6` 格栅回退验证
- 全链路反汇编 `GTRendererCasing`、`RenderOverlay`、`SBRWorldContext`、`GTCopiedBlockTextureRender`、`GTRenderedTexture`、`GTMultiTextureRender`、`IIconContainer.canRenderInPass`、`GTCustomAlphaBlockIconContainer`、`AngelicaChunkBuilderMeshingTask` 及 GTNH 2.9.0 全 Mod JAR 内所有 `RenderOverlay` 调用方（含 `vendingmachine.OverlayHelper`）。
- 证实：**仅凭 UV 不完全可靠**——异贴图 Pass-1 覆盖板与 Angelica CTM 可被 UV 拦截，但同贴图/染色/发光叠加的 `RenderOverlay` 经 `SBRWorldContext` 两次 `Math.nextDown`/`Math.nextUp`（仅 `double` ULP 偏移）在 `float` 与 Celeritas `COMPACT` 下量化为完全同面的重复四边形且 UV 仍在 `REINFORCED_GLASS` 内，会绕过纯 UV 检查。
- 在 `TranslucentGeometryValidator` 新增 `inspectOverlaySafety(...)`（UV + 区块格 6-bit 轴向面唯一性 + 染色检查），在 `TranslucentGeometryPipelineTest` 新增 4 组覆盖 `FORGE` / `VANILLA_LIKE` / `COMPACT` 的自动化测试，分别验证：无覆盖板 `meta 10` 正常采集、异贴图覆盖板整块 UV 回退、同贴图覆盖板绕过纯 UV 但被重复面守卫捕获、以及 `meta 6` 格栅与 `meta 10` 同区块相邻时 100% 保持宿主回退且不触发跨介质误内收。
- 在 `TRANSLUCENT_MATERIALS.md` §3.4 与 `GEMINI_HANDOFF.md` 补充完整证据与双保险接入建议（`RenderOverlay.get` 主闸门 + 6-bit 轴向面唯一性副闸门）。
