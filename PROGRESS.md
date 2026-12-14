# 开发进度记录（`PROGRESS.md`）

## Phase 0：多版本工程脚手架与基础环境搭建（已完成）
- Gradle 多模块与多版本预处理：`common`、`common-mc`、`server`（固定 `26.1.2`）、`client`（`26.1.2` / `26.2` / `26.3`）及 `client-wrapper`。
- 条件 Mixin 插件：`ServerMixinPlugin` 与 `ClientMixinPlugin` 仅在检测到 `quickshulker` 时应用对应 Mixin。
- 平台适配层：`ClientPlatformAdapter` / `ClientPlatformAdapterImpl` 隔离 `26.1.2 / 26.2 / 26.3` 的 Screen/HUD 与方块类差异。

## Phase 1：跨版本共享通信协议与服务端无状态骨架（已完成）
- `common` 版本无关线缆模型：`WireBlockState`（仅非默认属性差集）、`WireItemStack`（含容器/药水/耐久/战利品组件标记）、`SlotRef`、`PlaceEntry`。
- 9 类协议数据包：`ProtocolHelloS2C`、`VerifiedPlace`、`VerifiedMultiPlace`、`SwapItem`、`SwapAndPlace`、`SwapAndMultiPlace`、`VerifiedInteract`、`VerifiedInstantBreak`、`RequestInventorySyncC2S`。
- `server` 安全基线：`ServerSecurityGuard`（`fabric-permission-api-v1` + 存活/旁观/容器/范围/边界/出生点保护/`mayInteract`）、`ActionRateLimiter` 与 `ServerWireConverter`。
- `client` 握手守卫与高版本预过滤：`PrinterServerGuard`（无伴生服务端或协议不匹配时锁定）与 `ServerCompatFilter`（基于 `Vanilla2612Catalog` 预过滤 `26.2 / 26.3` 新增方块与物品）。

## Phase 2：服务端核心执行引擎与 QuickShulker 服务端 Mixin（已完成）
- **核心执行器**（`server/src/main/java/pwt/litematica/printer/server/executor/`）：
  - `BlockStateSanitizer`：`Item -> Block` 校验（含 `StandingAndWallBlockItem` 双态、禁用 `*_CAULDRON` 与 `BIG_DRIPLEAF_STEM` 直接放置）、属性白名单、不可伪造属性重置与服务端 `WATERLOGGED` / 门红石信号计算。
  - `MultiItemStackingHelper`：8 类单格多物品叠加（蜡烛、海泡菜、海龟蛋、台阶、花簇、枯叶堆、雪层、发光地衣/藤蔓类）精确增量计算与单调性校验。
  - `VerifiedPlaceExecutor`：单格与最多 64 格顺序批量放置；补全 `WallHangingSignBlock.canPlace`、`WallSkullBlock` 背侧支撑、`BedBlock`、`DoorBlock`、`DoublePlantBlock`、`ScaffoldingBlock`、`PlaceOnWaterBlockItem`、`SolidBucketItem` 校验；床/门/高植物成对原子放置并抑制 `SignItem.openTextEdit` 弹窗。
  - `SlotSwapExecutor`：玩家背包（`0..35, 40`）与潜影盒内部（`0..26`）任意交换，禁止潜影盒套娃，写回时强制保留 `DataComponents.CONTAINER`（含空盒 `ItemContainerContents.EMPTY`），并与已打开的 QuickShulker 界面同步。
  - `VerifiedInteractExecutor` & `VerifiedInstantBreakExecutor`：通用交互分发（内置维度防“刻意的游戏设计”爆炸拦截）与严格秒破校验（`isCreative() || destroyProgress >= 1.0F`），返回最新状态与受影响槽位 `WireItemStack`。
- **QuickShulker `3.0.0-26.1` 服务端 Mixin**：
  - `MixinItemStackInventory` + `PrinterShulkerInventoryBridge` + `QuickShulkerServerCompat`：空组件保护、实时槽位直写与菜单同步，避免关界面覆写刷/吞物品。
  - `MixinQuickShulkerPlayerInventory`：在 `Inventory.hasRemainingSpaceForItem` 判空保护，防止替换打开盒槽位时的 NPE。
  - `MixinServerBundleHelper`：快捷装卸后立即 `broadcastChanges()`。
- **网络接入**：`ServerNetworkHandler` 全量接入上述执行器与 `RequestInventorySyncC2S`。

## Phase 3：客户端状态队列、物品调度与跨版本 QuickShulker 客户端 Mixin（已完成）
- **状态机与循环队列**（`client/src/main/java/pwt/litematica/printer/client/`）：
  - `InventorySnapshot`：稳定虚拟 `slotId` 分配、潜影盒整体迁移与注销、`RETURN_FIRST` 借出源追踪、深拷贝与局部/全量刷新。
  - `PendingAction` & `InFlightRequestRing`：动态容量（`1..128`）循环队列（支持在线扩容与延迟缩容），基于 **Confirmed Baseline + Tail Replay** 消除计数漂移与幽灵物品。
  - `ItemSlotCache`、`ItemPredicates`、`ScheduleMode`：可开关 `itemId -> slotId` 缓存、空潜影盒/水瓶/耐久谓词过滤、`SWAP` 与 `RETURN_FIRST` 双调度策略。
  - `ClientPrinterStateEngine`、`ClientWireConverter`、`ClientResponseDispatcher`、`ClientNetworkHandler`：按 `requestId` 核销队头与失败冷却；外部背包变更双分支处理（Fast Path 局部更新 vs Drain-and-Resync 屏障同步）；关闭打印机排空后发送 `RequestInventorySyncC2S`。
- **客户端 Mixin 与跨版本 QuickShulker 兼容（`26.1.2 / 26.2 / 26.3`）**：
  - `MixinClientPacketListener`、`MixinMultiPlayerGameMode`：监听服务端槽位/背包/全量同步包及本地容器点击。
  - `QuickShulkerClientBridge`、`MixinClientQuickShulkerUtil`、`MixinClientBundleHelper`、`MixinClientMouseDraggedHandler`：仅挂钩三版本稳定公共入口（`ClientUtil.CheckAndSend`、`BundleHelper`、`MouseDraggedHandler.beforeMouseClick` 与 `UseItemCallback`），按双分支策略就地更新或触发排空屏障。

## Phase 4：打印（`Print`）主流程、客户端平台适配与自动化交互（已完成）
- **跨版本适配器与增量扫描**：
  - `common/logic/`：`ScanBox` 区域交集与裁剪、`StrippableBlocksCatalog`（数据驱动安全的 26.1.2 原木去皮/草径表，避免依赖 MC 26.3 移除的 `AxeItem`/`ShovelItem`）、`FloatingCandleColumnPolicy` 自上而下阻塞策略。
  - `ClientPlatformAdapter` / `ClientPlatformAdapterImpl`：封装 `26.1.2 / 26.2 / 26.3` 的 `LayerRange` / `IntBoundingBox`、`Box.containsPos` vs `contains`、`ItemTags` 工具判定、`ComposterBlock.COMPOSTABLES` vs `DataComponents.COMPOSTABLE`、`SignTextSlot` 告示牌同步、`BedRule.explodes()` vs `destroyOnUse()` 与 `IceBlock` 下方融化条件。
  - `DirtyRegionTracker` + `MixinClientPacketListener`（方块/区块更新钩子）+ `TimeBudgetedAreaScanner`：基于时间预算的分片扫描与脏坐标优先刷新。
- **服务端补充兼容与 `Print` 主流水线**：
  - `PrinterConstants`、`VerifiedPlaceExecutor`、`ServerNetworkHandler`、`VerifiedInteractExecutor`：保持 `PROTOCOL_VERSION = 1` 兼容，扩展副手放置标志（`PLACE_FLAG_USE_OFFHAND`）、空手方块交互标志（`INTERACT_FLAG_EMPTY_HAND_BLOCK_USE`）与 `BucketItem.emptyContents` 放水/放岩浆回退路径。
  - `PrinterModeController`、`PrinterSettings`、`PlacementBatchPlanner`、`ClientMultiItemRules`、`PrintModeHandler`：拓扑顺序 `VerifiedMultiPlace` / `SwapAndMultiPlace` 批量合并、8 类单格多物品精确增量、死珊瑚活珊瑚替代、高版本不支持方块跳过、**完全不自动破坏错误/多余方块**。
  - `AutoInteractPlanner`、`ExplosionSafetyGuard`、`WaterAndIcePlanner`、`SignTextSyncPlanner`：全部自动化交互（炼药锅、点地狱门、点火、去皮、铲草径、雕南瓜、催熟、充能重生锚、红石/活板门/音符盒/堆肥桶等）默认关闭，内置防“刻意的游戏设计”维度爆炸守卫，支持水/岩浆桶及放冰非精准瞬破造水。

## Phase 5：特殊放置与其余四大模式（已完成）
- **特殊放置**：
  - `FloatingCandlePlanner`：临时支撑块双条件校验（`destroyTime == 0.0F` 且 `UP/CENTER` 支撑，排除脚手架与重力方块并在不合规时警示跳过）、支持 `RENDER_LAYER` / `ENTIRE_SCHEMATIC` 检测范围、严格自上而下列阻挡与 `放支撑 -> 放蜡烛 -> VerifiedInstantBreak 破支撑` 流水线及残留清理。
  - 空潜影盒放置过滤（`emptyShulkerBoxOnly` 默认开启，校验 `CONTAINER`、`CONTAINER_LOOT`、`BLOCK_ENTITY_DATA`）。
- **其余四大模式**：
  - `FluidModeHandler`（`Fluid`）：选区内流体（含可选流动流体）批量置换填充。
  - `FillModeHandler`（`Fill`）：选区内手持/列表填充，支持流体替换开关与重力方块下方支撑检查。
  - `MineModeHandler` & `SerialVanillaMiner`（`Mine`）：白/黑名单过滤，秒破走 `VerifiedInstantBreak` 并发队列（带工具切换与耐久保护），非秒破走独立单目标串行原版通道。
  - `BedrockModeHandler` & `BedrockBreakTask`（`Bedrock`）：生存模式下主手保持可瞬破活塞镐、副手通过 `PLACE_FLAG_USE_OFFHAND` 放活塞/红石火把/史莱姆块并按 `VerifiedInstantBreak` + `VerifiedPlace` 触发无头活塞破基岩及残留清理。

## Phase 6：配置系统、跨输入 GUI 选择器与跨版本压测收尾（已完成）
- **MaLiLib 配置与热键系统**：
  - `PrinterConfigs`（实现 `IConfigHandler`，持久化至 `config/pwt-litematica-printer.json`）、`PrinterOptionEntries`、`PrinterConfigTab`、`PrinterInputHandler`、`PrinterInitHandler`（注册至 `PwtPrinterClientMod`）。
  - 完整分类：核心、队列与槽位、打印与特殊放置、自动化交互（全部默认关闭）、模式专属、外观 HUD、快捷键（含开关/模式切换/各选择器快捷入口），并与 `PrinterModeController` 双向同步开关状态。
  - `PrinterConfigGui`（继承 `GuiConfigsBase`）：分标签页配置面板，内置伴生服务端连接状态角标与可视化选择器直达按钮。
- **跨版本 HUD 与平台输入适配**：
  - `ClientPlatformAdapter` / `ClientPlatformAdapterImpl` 扩展 `isHudHidden`（隔离 `26.1.2` `mc.options.hideGui` 与 `26.2+` `mc.gui.hud.isHidden()`）及鼠标/键盘输入判定（兼容 `26.1.2 / 26.2` GLFW 与 `26.3` LWJGL SDL）。
  - `PrinterHudRenderer`（实现 `IRenderer`）：支持四角停靠、偏移、背景开关、伴生服务端状态、在途队列深度、快捷栏槽位/调度模式、高版本预过滤跳过计数及浮空蜡烛临时方块非合规警告。
- **纯 Java 拼音/模糊搜索与可视化方块选择器**：
  - `common/search/PinyinSearchMatcher`：零外部依赖（保持 `CC0-1.0`），基于 GB2312 一级字库边界表 + 常见二级/多音字映射 + LRU 缓存，支持英文 ID、中文名、全拼、首字母简拼、多词 AND 与有序子序列模糊搜索。
  - `BlockItemSelectorScreen`：基于方块注册表的图标网格选择器，支持单选（浮空蜡烛临时支撑双条件合规实时校验与警告）与多选（排流体/填充/挖掘名单），以及 `26.1.2` 兼容标红提示。
  - 本地化：`client/src/main/resources/assets/pwt-litematica-printer/lang/en_us.json` 与 `zh_cn.json`。
- **压力与回归测试**：
  - `Phase6SearchAndStressTest`：拼音/简拼/模糊搜索测试，以及 500 轮满负载 64 格 `VerifiedMultiPlace` / `SwapAndMultiPlace` 与 27 格潜影盒编解码压测（验证 C2S 包体远低于 32KB）。
  - `ServerPhase6StressAndRegressionTest`：`ActionRateLimiter` 突发限流与多玩家隔离、高版本未知方块/物品安全降级、64 格批量净化与 `SlotRef` 边界回归测试。

## 验证结果
- 执行 `.\gradlew.bat :common:test :server:test --rerun-tasks --no-daemon`（JDK 25 via `JAVA_HOME`）：`:common:test` 11/11 通过，`:server:test` 11/11 通过（0 失败/0 跳过）。
- 执行 `.\gradlew.bat assemble --no-daemon`：`common`、`server`（`26.1.2`）、`client`（`26.1.2 / 26.2 / 26.3`）、`client-wrapper` 与 `packageRelease` 全部编译打包成功，产物位于 `build/libs/pwt-litematica-printer-server-0.1.0+mc26.1.2.jar` 与 `build/libs/pwt-litematica-printer-client-0.1.0.jar`。
- 后续调整与修复：
  - 将 `server`、`client`、`client-wrapper` 的 `fabricloader` 最低依赖调整为 `>=0.19.3`。
  - 修复 `MixinClientBundleHelper` 与 `MixinServerBundleHelper` 注入 `BundleHelper` `void` 目标方法时缺少末尾 `CallbackInfo` 参数导致的 `InvalidInjectionException`（实机日志报错），并重新完成 `:common:test`、`:server:test` 与全量多版本 `assemble` 验证。
  - UX/热键与 ModMenu 适配更新：
    - `CORE_ENABLED` 默认热键设为 `CAPS_LOCK` 并使用 `KeybindSettings.PRESS_ALLOWEXTRA`（允许按住其他按键时触发），`OPEN_CONFIG_GUI` 保持默认 `P,C`；移除 `PrinterConfigs` 中冗余的 `CoreHotkeys/CoreToggles` 双重读写及 `PrinterInitHandler` 的重复 `load()`。
    - 重构 `PrinterConfigGui` 的选项行微件（`PrinterWidgetConfigOption`），将浮空蜡烛临时方块及排流体/填充/挖掘名单的方块选择器按钮与对应配置项并排渲染，不再占用右上角，并调整全标签页服务端状态角标位置避免与配置切换下拉框重叠。
    - 修复 `BlockItemSelectorScreen` 的悬浮提示：改在 `extractRenderState` 中通过 `GuiGraphicsExtractor.setTooltipForNextFrame` 与 `Screen.getTooltipFromItem` 渲染，使悬浮框与原版物品栏样式一致，且在开启 `F3+H` 高级提示时完整显示注册表 ID 与组件信息。
    - 新增 `PrinterModMenuApiImpl`（兼容 ModMenu `18.0.0-alpha.8` / `20.0.0-beta.3` / `21.0.0`），同时向 `pwt-litematica-printer` 与 `pwt-litematica-printer-wrapper` 提供配置界面入口，并重新通过 `:common:test`、`:server:test` 与多版本 `assemble`。
  - 实机日志崩溃修复（MaLiLib `0.28.9`）：
    - 移除 `PrinterConfigGui.PrinterWidgetConfigOption.addInlineConfigComment` 中较新 MaLiLib 才引入的 `IConfigBase.getCommentComponent()` / `IConfigInfoProvider.getHoverComponent(...)` 调用，统一使用各版本通用的 `getHoverInfo` / `getComment()` `String` 接口，消除切换到「打印与特殊放置」/「模式专属」标签页时的 `NoSuchMethodError`。
  - 悬浮 HUD 显示模式设置：
    - 将原布尔开关 `hudEnabled` 替换为三态显示模式 `hudDisplayMode`（`Off` / `Only While Running` / `Always`，中文「关 / 只在运行中显示 / 始终显示」，默认「只在运行中显示」），并兼容迁移旧版 `hudEnabled: false` 配置。
  - 缺失方块记录功能（`MissingBlockTracker` + `MissingBlockHudRenderer`）：
    - 新增 `common/logic/MissingItemTrackerCore`（按物品类型去重记录缺失，记录捕获时的基线数量并在数量增加时自动清除，内置方块 AABB 交互距离判定）及 `MissingItemTrackerCoreTest`（7/7 单元测试通过）。
    - 在 `ClientPrinterStateEngine`、`FloatingCandlePlanner`、`WaterAndIcePlanner`、`FluidModeHandler`、`FillModeHandler`、`BedrockModeHandler` 中接入放置距离内缺料/不足记录；在 `ClientNetworkHandler` 每 tick 与背包快照/容器同步/潜影盒操作后实时对账消除（支持容器转移、拾取、合成及含目标物品的潜影盒入包）。
    - 新增右下角 Litematica 材料列表风格 HUD（`MissingBlockHudRenderer`：物品图标 + 本地化名称、不显示数量、列表为空时不渲染、与右下角状态 HUD 自动堆叠）。
    - 新增配置项 `missingBlockRecordEnabled`（默认开启，关闭时立即清空列表和显示）、最大行数/缩放/偏移，以及快捷键 `clearMissingBlocks`（默认不绑定），更新 `zh_cn.json` 与 `en_us.json` 本地化。
    - 验证结果：`:common:test` 18/18 通过、`:server:test` 11/11 通过，全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功。
  - 版本号升级至 `1.0.0`（遵循 `AGENTS.md`）：
    - 将 `gradle.properties` 中的 `mod_version` 更新为 `1.0.0`（`MAJOR=1, MINOR=0, PATCH=0`）。
    - 在根 `build.gradle.kts` 中解析校验 `MAJOR.MINOR.PATCH`，并将 `packageRelease` 调整为 `Sync` 任务清理旧版本产物；`server/build.gradle.kts` 改为使用 `MAJOR.MINOR+mc26.1.2`（`1.0+mc26.1.2`）。
    - 将 `PrinterConstants.PROTOCOL_VERSION` 更新为 `0`（对应 `MINOR`），更新 `ProtocolHelloS2C` 与 `WireProtocolInfo` 校验以允许 `protocolVersion >= 0`，并在 `common/build.gradle.kts` 与 `:common:test` 中校验 `PROTOCOL_VERSION` 与 `mod_version` 的 `MINOR` 一致。
    - 验证结果：`:common:test` 18/18 通过（0 失败/0 跳过）、`:server:test` 11/11 通过（0 失败/0 跳过），`assemble` 打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.0+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.0.0.jar`（内含 `26.1.2`、`26.2`、`26.3` 客户端及 `common` JAR）。
  - 开源协议切换至 `LGPL-3.0`：
    - 将 [LICENSE](LICENSE) 替换为 FSF 官方 `LGPL-3.0` 全文（UTF-8），更新 `gradle.properties`（`mod_license=LGPL-3.0`）、`README.md` 与 `PinyinSearchMatcher` 注释说明。
    - 验证结果：`:common:test` 18/18 与 `:server:test` 11/11 全部通过，`assemble` 重新打包成功，服务端与客户端（含内嵌子 JAR）的 `fabric.mod.json` 与 `LICENSE_*` 均已更新为 `LGPL-3.0`。
  - 协议文档同步与拼音搜索迁移至 `Towdium/PinIn`：
    - 经用户确认后将 `AGENTS.md` 第 11 与第 32 行的许可描述更新为 `LGPL-3.0`。
    - 在 `gradle.properties`、`common/build.gradle.kts`、`server/build.gradle.kts` 与 `client/build.client.gradle.kts` 中接入 `com.github.Towdium:PinIn:1.6.0`（MIT 协议）；复用 Minecraft 自带 `fastutil`，客户端发布包通过 `client-wrapper` 统一内嵌单份 `PinIn-1.6.0.jar`，服务端发布包不包含 `PinIn`。
    - 重写 `common/search/PinyinSearchMatcher` 基于 `PinIn`（启用 `accelerate(true)` 并加锁保证线程安全），移除手写 GB2312/多音字映射表，同时保留注册表 ID、中英文子串、多词 AND 与有序子序列模糊搜索，并在 `Phase6SearchAndStressTest` 中补充中拼混搜、生僻字及大小写用例。
    - 验证结果：`:common:test` 18/18 与 `:server:test` 11/11 全部通过（0 失败/0 跳过），`assemble` 打包成功，`pwt-litematica-printer-client-1.0.0.jar` 顶层 `META-INF/jars/` 已正确提升并包含 `PinIn-1.6.0.jar`。
  - 免打开界面告示牌改字协议（`1.1.0` / `PROTOCOL_VERSION = 1`）：
    - 在 `common` 新增 `SignUpdateStatus`、`VerifiedSignUpdateC2S` 与 `VerifiedSignUpdateS2C`（并在 `PrinterConstants` 新增 `SIGN_LINE_COUNT = 4`、`SIGN_MAX_LINE_LENGTH = 384` 及对应频道常量），在 `common-mc` 的 `PrinterPayloads` 注册编解码与负载。
    - 按 `AGENTS.md` 规范将 `gradle.properties` 的 `mod_version` 升至 `1.1.0`（`MINOR + 1`），`PrinterConstants.PROTOCOL_VERSION` 同步升至 `1`。
    - 在 `server` 新增 `VerifiedSignUpdateExecutor` 并接入 `ServerNetworkHandler`：执行权限/交互距离/世界边界/区域保护/限流校验、`mayBuild()` 校验、防涂蜡（`isWaxed`）/防他人占用（`LOCKED_BY_OTHER`）/防覆写非纯文本告示牌校验、`ChatFormatting.stripFormatting` 清洗与异步 `TextFilter` 过滤，随后在服务端线程通过 `SignBlockEntity.updateText` 直接写入并广播方块实体更新，无需玩家打开编辑界面。
    - 将客户端 `SignTextSyncPlanner` 改为通过 `VerifiedSignUpdateC2S` 发送正反面更新请求，按 `VerifiedSignUpdateS2C` 回执动态退避，移除无用的原版 `ClientPlatformAdapter#sendSignUpdatePacket` 路径并更新中英文本地化说明。
    - 补充 `PrinterConstantsTest`、`WireProtocolCodecTest` 与 `ServerPhase4And5RulesTest` 单元测试。
    - 验证结果：`:common:test` 18/18 通过（0 失败/0 跳过）、`:server:test` 12/12 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.1+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.1.0.jar`。
  - 关机时手持物品归位与 `RETURN_FIRST` 模式修复（`1.1.1` / `PROTOCOL_VERSION = 1`）：
    - 在 `common/logic/SlotReturnTracker` 新增纯 Java 槽位归属追踪与无环回退目标解析（支持玩家背包与潜影盒内部槽位借用追踪、桶/药水瓶兼容延续、已占用非位移槽位安全退让空位防乒乓、禁用潜影盒套娃）。
    - 在 `InventorySnapshot` 中集成 `SlotReturnTracker`，统一在交换、权威同步、消耗耗尽与变形、潜影盒注销时维护位移源映射。
    - 修复 `ClientPrinterStateEngine` 中 `RETURN_FIRST` 多处缺陷：识别服务端 `broadcastChanges()` 发回的合法在途槽位回声避免触发 `DRAINING_FOR_RESYNC` 清空潜影盒与借用记录；修正原格已被原手持物品占据时的误转空位问题；在归位交换入队后重算 `itemSlotCache.findBestSlot` 消除陈旧 `source`；修复 `maxInFlightRequests == 1` 时的死锁与 `scheduleOffhandPlace`/`scheduleInteract` 队列容量检查。
    - 新增客户端配置项 `returnHeldItemOnDisable`（`PrinterConfigs.RETURN_HELD_ITEM_ON_DISABLE`，「队列与槽位」标签页，默认 `false`，「关机时将手持物品归位」），关闭打印机排空在途队列后循环归位 `printerHotbarSlot`（及破基岩模式副手）借出物品并支持 `RATE_LIMITED` 重试退避，随后再执行可选的 `RequestInventorySyncC2S`；同步更新 `zh_cn.json` 与 `en_us.json`。
    - 补充 `SlotReturnTrackerTest`（9/9 单元测试通过），按 `AGENTS.md` 规范将 `gradle.properties` 的 `mod_version` 升至 `1.1.1`（仅客户端 PATCH 变更，协议版本保持 `1`）。
    - 验证结果：`:common:test` 27/27 通过（0 失败/0 跳过）、`:server:test` 12/12 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.1+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.1.1.jar`。
  - `RETURN_FIRST` 混盒与确认屏障加固（`1.1.2` / `PROTOCOL_VERSION = 1`）：
    - 在 `common/logic/SlotReturnTracker` 新增 `resolveReturnTarget(..., pullHomeWhenEmpty)` 与 `resolvePreBorrowStashTarget(...)`：仅在关机归位时主动将原手持物品拉回空手，并在从潜影盒借用新材料前将手持的非目标/未追踪残留物品优先放回同类纯潜影盒空位（否则主背包空位 `9..35`），防止异色物品被直接塞入目标潜影盒。
    - 在 `InventorySnapshot` 新增 `findEmptySlotInMatchingShulker(...)`、`resolveActiveReturnTargetForOuterSlot(...)`、`resolvePreBorrowStashTargetForOuterSlot(...)` 与 `reconcileAllFromPlayerInventory(...)`（在 `DRAINING_FOR_RESYNC` / `WAITING_EXTERNAL_END` / `onServerContainerContent` 同步后保留未变或兼容物品的位移源与潜影盒映射）。
    - 在 `ClientPrinterStateEngine` 中新增服务端每刻动作预算追踪（对齐 `ProtocolHelloS2C.maxActionsPerTick()`，避免批量请求触发 `RATE_LIMITED` 导致归位失败后直接错换），为 `RETURN_FIRST` 加上严格的在途确认屏障（在目标槽位仍有未确认请求时不抢跑归位或切换下一材料，且归位包发出后等待服务端确认再发新交换），并修正 `matchesExpectedInFlightOuterSlot` 中 `collectTouchedShulkerDetails` 的快照步进重放。
    - 在 `PlacementBatchPlanner` 中优先调度当前手持槽位同材料组，并将单批尺寸裁剪至当前刻剩余动作预算内。
    - 扩充 `SlotReturnTrackerTest`（13/13 通过），将 `gradle.properties` 的 `mod_version` 升至 `1.1.2`（仅客户端 PATCH 变更，协议版本保持 `1`）。
    - 验证结果：`:common:test` 31/31 通过（0 失败/0 跳过）、`:server:test` 12/12 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.1+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.1.2.jar`。
  - 自动化交互、默认配置与插蜡烛蛋糕修复（`1.1.3` / `PROTOCOL_VERSION = 1`）：
    - 新增自动锄地功能（`PrinterConfigs.AUTO_TILL_FARMLAND`，默认关闭，列于「自动化交互」）：在 `StrippableBlocksCatalog` 补充 5 种可锄耕地泥土类方块表（`grass_block`、`dirt`、`dirt_path`、`coarse_dirt`、`rooted_dirt`，避免依赖 `HoeItem`），在 `ClientPlatformAdapter` 扩展 `isTillableToFarmland` 与 `isHoe`（`ItemTags.HOES`），在 `AutoInteractPlanner.tryTillFarmland` 通过 `VerifiedInteract` 将其转化为 `farmland`（同步更新 `zh_cn.json` 与 `en_us.json`）。
    - 默认配置调整：`FLUID_REPLACEMENT_BLOCKS`（`PrinterSettings` 与 `PrinterConfigs`）默认列表改为仅 `["minecraft:sand"]`；`OPEN_CONFIG_GUI` 默认快捷键改为 `Z,Y`；`FLOATING_CANDLE_SCAN_SCOPE` 默认范围改为 `ENTIRE_SCHEMATIC`（整个投影）。
    - 修复 17 色插上蜡烛的蛋糕（`CandleCakeBlock`）放置：新增纯 Java 映射 `common/logic/CandleCakeCatalog`；在 `PrintModeHandler` 当投影为 `CandleCakeBlock` 时先放置 `minecraft:cake`（无需开关、默认开启），随后由 `AutoInteractPlanner.tryPlaceCandleOnCake` 在 `minecraft:cake[bites=0]`（且非潜行禁用方块交互时）通过 `VerifiedInteract` 自动消耗对应蜡烛插上（缺失蜡烛时接入 `MissingBlockTracker`）；同时将 `AutoInteractPlanner` 的点火与熄灭蜡烛判定由 `CandleBlock` 放宽至 `AbstractCandleBlock`，统一支持蛋糕上的蜡烛点亮与熄灭。
    - 补充 `Phase4And5LogicTest`（`StrippableBlocksCatalog.isTillableToFarmland` 与 `CandleCakeCatalog`）与 `ServerPhase4And5RulesTest`（17 色 `CandleCakeBlock` 注册表与 `Blocks.CAKE` 放置净化）单元测试，并将 `gradle.properties` 的 `mod_version` 升至 `1.1.3`（仅客户端 PATCH 变更，协议版本保持 `1`）。
    - 验证结果：`:common:test` 32/32 通过（0 失败/0 跳过）、`:server:test` 13/13 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.1+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.1.3.jar`。
  - 投影轻松放置服务端协议接管（`1.1.4` / `PROTOCOL_VERSION = 1`）：
    - 在 `common/logic/EasyPlacePendingTracker` 新增纯 Java 轻松放置独立追踪器（使用严格负数 `requestId` `-1, -2, ...` 与自动打印机的正数 `requestId` 空间完全隔离，支持单格在途/冷却窗口、同槽消耗扣减、交换互斥及超时清理），并补充 `EasyPlacePendingTrackerTest`（4/4 通过，含负 `requestId` VarInt 编解码往返校验）。
    - 新增客户端「核心」配置项 `easyPlaceUseServerProtocol`（`PrinterConfigs.EASY_PLACE_USE_SERVER_PROTOCOL`，默认 `false`，中英文本地化「投影轻松放置也使用服务端打印机协议 / Easy Place Uses Server Printer Protocol」）；仅在已开启且连接兼容伴生服务端时接管，独立于自动打印机总开关生效。
    - 新增 `EasyPlaceServerProtocolHandler`、`MixinLitematicaWorldUtils`（挂钩 `WorldUtils#doEasyPlaceAction`）与 `MixinLitematicaEasyPlaceUtils`（挂钩 `EasyPlaceUtils#handleEasyPlace`），接入 `ClientResponseDispatcher` 与 `ClientNetworkHandler`：
      - 自动打印机运行中时通过 `ClientPrinterStateEngine#schedulePlace` 统一调度避免背包快照冲突；自动打印机空闲时直发 `VerifiedPlaceC2S` / `SwapAndPlaceC2S`（依次检索创造 Ctrl+中键 NBT、主手、副手、其他快捷栏、主背包、潜影盒与创造兜底拾取，支持多格结构主格重定向、8 类单格叠加、蜡烛蛋糕转蛋糕、注水/熔岩/细雪炼药锅转空锅、高版本不支持方块/物品预过滤与本地放置音效/告示牌文本同步）。
      - 在 `ClientPlatformAdapter` / `ClientPlatformAdapterImpl` 新增 `swingHand` 隔离 MC `26.1.2 / 26.2` 与 `26.3`（`SwingAnimation.DEFAULT`）的挥手签名差异。
    - 将 `gradle.properties` 的 `mod_version` 升至 `1.1.4`（仅客户端 PATCH 变更，协议版本保持 `1`）。
    - 验证结果：`:common:test` 36/36 通过（0 失败/0 跳过）、`:server:test` 13/13 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.1+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.1.4.jar`。
  - 自动关闭打印机功能（`1.1.5` / `PROTOCOL_VERSION = 1`）：
    - 在 `PrinterConfigs`（「核心」标签页）与 `PrinterSettings` 新增 `autoDisablePrinter`（`AUTO_DISABLE_PRINTER`，默认 `true`），并补充 `zh_cn.json` 与 `en_us.json` 中英文本地化（「自动关闭打印机 / Auto Disable Printer」）。
    - 在 `MixinClientPacketListener` 挂钩 `handleLogin` 与 `handleRespawn`（`@At("TAIL")`，位于主线程执行阶段），分别调用 `PrinterModeController#onEnterWorld` 与 `PrinterModeController#onRespawn`：开启时在进入世界、复活或切换维度后自动关闭打印机并重置状态机与临时追踪器，同步将 `CORE_ENABLED` 置为 `false`；关闭该选项后在复活或切换维度时通过 `ClientPrinterStateEngine#onRespawnKeepActive` 重建背包快照并刷新模式处理器以保持启用。
    - 将 `gradle.properties` 的 `mod_version` 升至 `1.1.5`（仅客户端 PATCH 变更，协议版本保持 `1`）。
    - 验证结果：`:common:test` 36/36 通过（0 失败/0 跳过）、`:server:test` 13/13 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.1+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.1.5.jar`。
  - 获取玩家头颅协议、命令与客户端 Ctrl+中键取头功能（`1.2.0` / `PROTOCOL_VERSION = 2`）：
    - 在 `common` 新增 `PlayerHeadMode`（`PLAYER_NAME` / `TEXTURE`）、`PlayerHeadStatus`、`GivePlayerHeadC2S`、`GivePlayerHeadS2C` 与纯 Java 校验/参数解析工具 `PlayerHeadValidation`，在 `common-mc` 的 `PrinterPayloads` 注册对应 C2S/S2C 负载；按 `AGENTS.md` 规范将 `gradle.properties` 的 `mod_version` 升至 `1.2.0`（`MINOR + 1`），`PrinterConstants.PROTOCOL_VERSION` 同步升至 `2`。
    - 在 `server` 新增 `ServerSecurityGuard#checkPlayerAliveAndBudget`（对所有存活且非旁观者玩家开放，保留限流校验）、`GivePlayerHeadExecutor`（构造玩家名或 Base64 材质 `DataComponents.PROFILE` 头颅，采用原版 `/give` 方式插入背包/满背包原地防延迟掉落）与 `/pwthead` 命令（`PlayerHeadCommand`：支持 `/pwthead name <playerName> [1..64]` 与 `/pwthead texture <base64> [1..64]`），并在 `ServerNetworkHandler` 接入命令与 `GivePlayerHeadC2S` 接收器。
    - 在 `client` 新增「核心」配置项 `ctrlMiddleClickPlayerHead`（`PrinterConfigs.CTRL_MIDDLE_CLICK_PLAYER_HEAD`，默认 `true`，中英文本地化「Ctrl+中键获取玩家头颅 / Ctrl+Middle-Click Player Head」）、`PlayerHeadPickHandler`、`MixinMinecraft`（拦截 `pickBlockOrEntity`）与 `MixinLitematicaWorldUtils`（拦截 `doSchematicWorldPickBlock`）：连接兼容伴生服务端时，Ctrl+中键玩家实体、世界玩家头颅或投影玩家头颅均通过协议请求获取对应头颅。
    - 补充 `WireProtocolCodecTest`、`PrinterConstantsTest` 与 `ServerPhase4And5RulesTest` 单元测试。
    - 验证结果：`:common:test` 37/37 通过（0 失败/0 跳过）、`:server:test` 14/14 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.2+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.2.0.jar`。
  - 修复投影内玩家头颅 Ctrl+中键取头拦截（`1.2.1` / `PROTOCOL_VERSION = 2`）：
    - 定位原因：Litematica 默认将 `Hotkeys.PICK_BLOCK_FIRST` 绑定至 `BUTTON_3`，MaLiLib 的 `MixinMouse.malilib_hookOnMouseClick` 在原版 `MouseHandler.onButton` 更新 `mc.options.keyPickItem.isDown()` 之前调用 `WorldUtils.doSchematicWorldPickBlock(true, mc)`，导致 `MixinLitematicaWorldUtils` 之前的 `mc.options.keyPickItem.isDown()` 守卫恒为 `false` 而跳过拦截。
    - 在 `MixinLitematicaWorldUtils.pwt$onDoSchematicWorldPickBlock` 中移除 `mc.options.keyPickItem.isDown()` 条件，保留 `closest` 守卫以兼容 `PICK_BLOCK_FIRST` 并避开右键触发的 `PICK_BLOCK_LAST`。
    - 在 `PlayerHeadPickHandler.extractFromLevel` 补充 `skull.components().get(DataComponents.PROFILE)` 回退读取，并将 `gradle.properties` 的 `mod_version` 升至 `1.2.1`（仅客户端 PATCH 变更，协议版本保持 `2`）。
    - 验证结果：`:common:test` 37/37 通过（0 失败/0 跳过）、`:server:test` 14/14 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.2+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.2.1.jar`。
  - 盆栽（`FlowerPotBlock`）两步放置与自动插花支持（`1.2.2` / `PROTOCOL_VERSION = 2`）：
    - 在 `PrinterConfigs`（「自动化交互」标签页）与 `PrinterSettings` 新增 `autoPotPlants`（`AUTO_POT_PLANTS`，默认 `false`），并在 `zh_cn.json` / `en_us.json` 补充中英文本地化（名称「自动插花 / Auto Pot Plants」，描述「自动将植物放入花盆 / Automatically places plants into flower pots.」）。
    - 在 `PrintModeHandler` 与 `EasyPlaceServerProtocolHandler` 对所有非空 `FlowerPotBlock`（`potBlock.getPotted() != Blocks.AIR`，涵盖花朵、树苗、红树胎生苗、蕨、蘑菇、诡异/绯红菌类与菌索、枯萎的灌木、仙人掌、竹子、杜鹃花丛、眼眸花等全部可盆栽植物）先放置空花盆 `minecraft:flower_pot`（同时保留高版本服务端兼容跳过检查）。
    - 在 `AutoInteractPlanner.tryPotPlant` 中实现「自动插花」交互：当世界方块为空花盆 `minecraft:flower_pot`、投影为非空 `FlowerPotBlock` 且玩家未潜行时，通过 `FlowerPotBlock#getPotted().asItem()` 校验 `BlockItem` 与服务端兼容性，并在 `autoPotPlants` 开启时通过 `VerifiedInteract` 自动将对应植物放入花盆（缺料时接入 `MissingBlockTracker`）。
    - 在 `ServerPhase4And5RulesTest` 新增 `verifiesAllPottedFlowerPotBlocksAndFlowerPotSanitization` 单元测试，并将 `gradle.properties` 的 `mod_version` 升至 `1.2.2`（仅客户端 PATCH 变更，协议版本保持 `2`）。
    - 验证结果：`:common:test` 37/37 通过（0 失败/0 跳过）、`:server:test` 15/15 通过（0 失败/0 跳过），全版本 `assemble`（`26.1.2 / 26.2 / 26.3` + `server` + `client-wrapper`）编译打包成功，`build/libs/` 产物为 `pwt-litematica-printer-server-1.2+mc26.1.2.jar` 与 `pwt-litematica-printer-client-1.2.2.jar`。
