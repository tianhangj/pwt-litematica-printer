# 服务端投影打印机 — 架构与技术设计文档（`tech.md`）

> 目标版本：**服务端固定 Minecraft 26.1.2**，**客户端跨版本支持 Minecraft 26.1.2 / 26.2 / 26.3**（通过 ViaVersion / 代理连接 26.1.2 服务端；Java 25 / Mojang 官方未混淆映射 / `net.fabricmc.fabric-loom`）  
> 核心依赖矩阵（客户端按版本出包，服务端固定单版本）：
> - **Server (`26.1.2` 固定)**：Fabric Loader `>= 0.19.1`、Fabric API `0.144.3+26.1`、QuickShulker `3.0.0-26.1`（可选，服务端 Mixin 兼容）
> - **Client `26.1.2`**：Fabric Loader `>= 0.19.1`、Fabric API `0.144.3+26.1`、MaLiLib `0.28.x`、Litematica `0.27.10`、QuickShulker `3.0.0-26.1`（可选）
> - **Client `26.2`**：Fabric Loader `>= 0.19.3`、Fabric API `0.152.2+26.2`、MaLiLib `0.29.6`、Litematica `0.28.8`、QuickShulker `3.0.2/3.1.0-26.2`（可选）
> - **Client `26.3`**：Fabric Loader `>= 0.19.5`、Fabric API `0.161.0+26.3`、MaLiLib `0.30.2`、Litematica `0.29.1`、QuickShulker `3.1.0/3.1.1-26.3`（可选）
> 工程定位：**完全从零重构**，强依赖配套服务端模组；无服务端或协议版本不匹配时客户端直接禁用全部自动化功能并给出明确提示。

---

## 1. 总体架构与模块划分

### 1.1 工程组织方式（单版本服务端 + 多版本客户端）
为兼顾**独立服务端固定 `26.1.2` 部署**（无需安装 MaLiLib/Litematica）、**跨版本客户端独立构建（`26.1.2` / `26.2` / `26.3`）**以及**`26.1.2` 单机集成服务端无缝运行**，采用以下模块与构建结构：

1. **`common`（版本无关协议与公共模型，不直接耦合 MC 版本差异数字 ID）**
   - 协议频道 ID、协议版本号常量、`CustomPacketPayload` 定义与版本无关的二进制 `StreamCodec<RegistryFriendlyByteBuf, ...>`。
   - 跨版本线缆模型：`WireBlockState`、`WireItemStack`、`SlotRef`、`PlaceEntry`、`ActionStatus`。
   - 通用放置属性白名单、多物品增量规则表与跨版本能力协商数据。
2. **`server`（固定 `26.1.2` 无状态服务端执行引擎，仅依赖 MC `26.1.2` + Fabric API + 可选 QuickShulker `3.0.0-26.1` Mixin）**
   - 构建目标固定为 **`26.1.2` 单份 Jar**，无需多版本预处理。
   - 负责将客户端传来的 `WireBlockState` / `WireItemStack` / `Identifier` 解析为 `26.1.2` 原生 `BlockState` / `Item`（高版本客户端发来 `26.1.2` 不存在的方块或物品时安全返回 `UNKNOWN_BLOCK` / `UNKNOWN_ITEM`）。
   - 执行 `VerifiedPlace`、`VerifiedMultiPlace`、`SwapItem`、`SwapAndPlace`、`SwapAndMultiPlace`、`VerifiedInteract`、`VerifiedInstantBreak`、`RequestInventorySyncC2S`。
   - 执行严格的原版放置/交互/秒破校验、物品原子扣除、权限节点检查与每 tick 速率限流。
   - QuickShulker `3.0.0-26.1` 服务端并发兼容 Mixin（条件加载，未装 QuickShulker 时退化为纯原版 `DataComponents.CONTAINER` 读写）。
3. **`client`（多版本客户端调度、投影扫描与渲染，支持 `26.1.2` / `26.2` / `26.3`）**
   - 采用多版本预处理构建（如 `Fallen-Breath/preprocessor` 或 `Stonecutter`）配合极薄的 **`ClientPlatformAdapter`** 隔离 `26.1.2 / 26.2 / 26.3` 之间 MC / MaLiLib / Litematica / 输入系统 API 差异。
   - 服务端可用性守卫（未检测到匹配服务端即锁定并提示；收到 `ProtocolHelloS2C` 的 `serverMcVersion` / `serverDataVersion` 后在扫描阶段预过滤 `26.1.2` 不支持的方块/物品）。
   - 虚拟槽位 `slotId` 映射、动态循环队列（Confirmed Baseline + Tail Replay 状态机）、`item_id -> slots` 缓存、调度模式与背包刷新。
   - 五大模式（`Print` / `Fluid` / `Bedrock` / `Mine` / `Fill`）、默认关闭的自动化交互、特殊放置（浮空蜡烛、空潜影盒、多物品叠加、防“刻意的游戏设计”）、配置与 GUI 选择器。
   - 跨版本稳定的 QuickShulker 客户端并发协调 Mixin（条件加载）。

### 1.2 服务端无状态原则与“零原版回退”策略
- **服务端无状态**：服务端不保留玩家打印任务、选区、投影队列或 Servux 式的 `registeredPlayers` / `invalidPlayers` 会话黑名单。每个 C2S 请求自带全部上下文（`requestId`、目标槽位、坐标、目标物品与状态），服务端校验当前世界与玩家背包后立即执行并返回 S2C 确认包。
- **单人模式统一链路**：单人模式下集成服务端同样运行 `server` 模块（客户端通过本地连接或同一套净荷收发流程通信），确保单人与多人行为 100% 一致，不维护两套逻辑。
- **无服务端禁用规则**：登录进入世界时，服务端通过 `ServerPlayConnectionEvents.JOIN` 发送 `ProtocolHelloS2C(protocolVersion, maxBatchSize, serverCapabilities)`；客户端在 `serverProtocolVersion != CLIENT_PROTOCOL_VERSION` 或未收到包时：
  - 将所有模式总开关与功能入口置为不可执行状态；
  - 尝试开启热键或面板时在 HUD / ActionBar / Chat 提示“未检测到兼容的服务端伴生模组，功能已禁用”；
  - 不使用原版 `ServerboundUseItemOnPacket` 伪装或 Servux `hitVec` 协议作为回退。

---

## 2. 服务端网络协议设计

### 2.1 传输编码原则（跨版本 ViaVersion 安全）
ViaVersion / 代理层**仅翻译原版数据包，不会翻译自定义模组的 `CustomPacketPayload`**，且 `26.1.2 / 26.2 / 26.3` 之间方块、物品、方块状态及 `DataComponentType` 的原生数字 ID 均可能偏移。因此自定义协议必须遵循：
- **放弃 Servux 方案**：不使用 `hitVec` 位域劫持（`MixinBlockItem_EasyPlace` 存在绕过 `StandingAndWallBlockItem`、先校验默认态再改朝向等结构性缺陷），不使用 NBT + GZIP 压缩或 `PacketSplitter`。
- **禁止传输原生数字注册表 ID 与原生 `ItemStack` 编解码**：
  - 严禁在自定义通道中使用 `Block.BLOCK_STATE_REGISTRY.getId`、`BuiltInRegistries.*.getId` 变长整数或 MC 原生 `ItemStack.OPTIONAL_STREAM_CODEC`（否则跨版本收发会解出错误方块/物品或直接引发 Netty 解码断连）。
  - 所有方块、物品、状态属性及物品槽位快照统一使用 **命名空间字符串 `Identifier` + 结构化线缆模型（`WireBlockState`、`WireItemStack`）**。
- **纯二进制 `StreamCodec`**：在 `ModInitializer.onInitialize()` 中一次性注册所有 `PayloadTypeRegistry.serverboundPlay()` 与 `clientboundPlay()`；每个数据包严格限制批量大小（最多 64 条），单包远小于 C2S 32KB 限制。
- **统一响应契约**：每一个操作请求包都携带客户端单调递增的 `int requestId`；每一个响应包都原样回传 `requestId`、操作结果状态码/掩码，以及**本次操作结束后所有受影响槽位的权威 `WireItemStack`**。

### 2.2 核心数据结构

#### `SlotRef`（统一槽位寻址）
```text
SlotRef:
  - Kind kind: PLAYER_INV | SHULKER_IN_PLAYER
  - int outerSlot   // 0..35 主背包+快捷栏, 40 副手 (与 net.minecraft.world.entity.player.Inventory 一致)
  - int innerSlot   // 仅 SHULKER_IN_PLAYER 有效: 0..26
```
> **注意索引口径统一**：服务端全部采用 `Inventory` 槽位索引（`0..8` 快捷栏，`9..35` 主背包，`40` 副手），不要与 `InventoryMenu` 菜单槽位索引（`36..44`、`45`）混用。

#### `WireBlockState` 与 `PlaceEntry`（跨版本方块状态）
```text
WireBlockState:
  - String blockId                                 // 如 "minecraft:oak_stairs"
  - Map<String, String> nonDefaultProperties       // 仅编码与 defaultBlockState() 不同的属性键值

PlaceEntry:
  - BlockPos pos
  - WireBlockState targetState
```
> **设计要点**：
> - 仅传非默认属性差集，大多数方块（石头/原木/普通容器等）属性列表为空或仅 1~2 项，体积与稳定度兼具。
> - 若在 `VerifiedPlace` 中保留 `itemId` + `blockId` + `targetState`，服务端解码后需校验 `targetState.blockId.equals(blockId)`，不一致即拒绝；对于高版本客户端发来的 `26.1.2` 不存在方块或属性名，服务端安全返回 `UNKNOWN_BLOCK` / `INVALID_STATE` 而不抛异常。

#### `WireItemStack`（跨版本权威物品快照）
```text
WireItemStack:
  - boolean empty
  - String itemId                    // empty=false 时有效，如 "minecraft:shulker_box"
  - int count
  - int damage                       // 耐久损伤值（非损伤物品为 0）
  - @Nullable String potionId        // 如 "minecraft:water"（药水类过滤用）
  - boolean hasLootOrBeData          // 是否存在 CONTAINER_LOOT 或非空 BLOCK_ENTITY_DATA（空潜影盒校验用）
  - @Nullable WireItemStack[27] containerItems   // 仅潜影盒槽位或含容器物品需要同步盒内状态时携带
```
> **设计要点**：`WireItemStack` 不依赖任何版本的 `DataComponentType` 数字 ID，覆盖打印机全部消费/耐久/水瓶/空潜影盒判定与盒内追踪需求；客户端用于视觉渲染的复杂 NBT/附魔外观继续依赖 ViaVersion 翻译后的原版背包同步包。

### 2.3 数据包清单（9 类）

| 方向 | 包名 | 核心请求字段 | 核心响应字段 |
|---|---|---|---|
| S2C | `ProtocolHelloS2C` | — | `int protocolVersion`, `String serverMcVersion` (`"26.1.2"`), `int serverDataVersion` (`4790`), `int maxBatchSize`, `int maxActionsPerTick` |
| C2S / S2C | `VerifiedPlace` | `int requestId`, `byte hotbarSlot`, `BlockPos pos`, `String itemId`, `String blockId`, `WireBlockState targetState`, `byte flags` | `int requestId`, `PlaceStatus status`, `WireItemStack afterHotbarStack` |
| C2S / S2C | `VerifiedMultiPlace` | `int requestId`, `byte hotbarSlot`, `String itemId`, `List<PlaceEntry> entries` (`1..64`) | `int requestId`, `long successMask`, `byte[] perEntryFailReasons` (全成功时为空数组), `WireItemStack afterHotbarStack` |
| C2S / S2C | `SwapItem` | `int requestId`, `SlotRef slotA`, `SlotRef slotB` | `int requestId`, `SwapStatus status`, `WireItemStack afterA`, `WireItemStack afterB` |
| C2S / S2C | `MergeItem` | `int requestId`, `SlotRef slotA`, `SlotRef slotB` | `int requestId`, `MergeStatus status`, `WireItemStack afterA`, `WireItemStack afterB` |
| C2S / S2C | `SwapAndPlace` | `int requestId`, `SlotRef sourceSlot`, `byte hotbarSlot`, `BlockPos pos`, `String itemId`, `WireBlockState targetState`, `byte flags` | `int requestId`, `SwapStatus swapStatus`, `PlaceStatus placeStatus`, `WireItemStack afterSource`, `WireItemStack afterHotbar` |
| C2S / S2C | `SwapAndMultiPlace` | `int requestId`, `SlotRef sourceSlot`, `byte hotbarSlot`, `String itemId`, `List<PlaceEntry> entries` (`1..64`) | `int requestId`, `SwapStatus swapStatus`, `long successMask`, `WireItemStack afterSource`, `WireItemStack afterHotbar` |
| C2S / S2C | `VerifiedInteract` | `int requestId`, `InteractionHand hand`, `byte hotbarSlot`, `BlockPos pos`, `Direction face`, `String expectedItemId`, `WireBlockState expectedBefore`, `byte interactFlags` | `int requestId`, `InteractStatus status`, `@Nullable WireBlockState actualAfter` (前置拒绝时省略), `WireItemStack afterHandStack` |
| C2S / S2C | `VerifiedInstantBreak` | `int requestId`, `byte hotbarSlot`, `BlockPos pos`, `Direction face`, `WireBlockState expectedState`, `byte flags` | `int requestId`, `BreakStatus status`, `@Nullable WireBlockState actualAfter` (前置拒绝时省略), `WireItemStack afterHotbarStack` |
| C2S / S2C | `VerifiedMultiInstantBreak` | `int requestId`, `byte hotbarSlot`, `Direction face`, `WireBlockState expectedState`, `byte flags`, `List<WireBlockPos> positions` (`1..64`) | `int requestId`, `long successMask`, `byte[] perEntryFailReasons` (全成功时为空数组), `WireItemStack afterHotbarStack` |
| C2S | `RequestInventorySyncC2S` | `int requestId` | —（服务端直接调用 `player.inventoryMenu.broadcastFullState()`，经原版/ViaVersion 下发全量背包） |

> **关键设计说明**：
> - `VerifiedMultiPlace` 与 `SwapAndMultiPlace` 共用单一 `hotbarSlot` 与 `itemId`（贴合客户端“单快捷栏槽位”设计），但每个 `PlaceEntry` 允许携带不同的 `WireBlockState`（例如同一批楼梯/半砖/蜡烛的不同朝向或数量），并且**严格按列表顺序执行**，使同批前面的临时方块或支撑方块可立即支撑同批后续坐标。
> - `VerifiedInteract` 返回的 `afterHandStack` 自动覆盖如**水桶 → 空桶**、**岩浆桶 → 空桶**、**细雪桶 → 空桶**、**水瓶 → 玻璃瓶**、**工具耐久消耗/损坏**等一切物品形态变更。
> - `ProtocolHelloS2C` 携带 `serverMcVersion` 与 `serverDataVersion`，使 `26.2 / 26.3` 客户端在本地即可识别服务端处于 `26.1.2`，对服务端尚未引入的新方块/物品提前跳过或预警，避免无意义请求。

---

## 3. 服务端核心校验与原版对齐细节（MC 26.1.2）

### 3.1 通用前置安全校验
每个 C2S 业务包在主线程 `server.execute(...)` 内必须通过：
1. **权限与模式检查**：玩家存活、非旁观者、`fabric-permission-api-v1`（可选节点及 OP 兜底，默认允许生存/创造玩家）。
2. **容器并发检查**：校验 `player.containerMenu == player.inventoryMenu`（QuickShulker 开启状态由第 4 节 Mixin 特殊处理；若打开了其他原版箱子/熔炉，拒绝执行并返回失败 + 当前槽位快照）。
3. **速率预算**：按玩家维护 per-tick 操作计数上限（例如参考 `PrinterServerMod` 上限，将每次放置/交互/破坏计入 tick 预算）。
4. **空间与领地校验**：
   - `player.isWithinBlockInteractionRange(pos, 1.0)`
   - `level.isInWorldBounds(pos)`（世界边界 `getWorldBorder().isWithinBounds(pos)` + `minY..maxY`）
   - `!server.isUnderSpawnProtection(level, pos, player)`
   - `level.mayInteract(player, pos)`（兼容 Spawn/领地/区块保护模组）

### 3.2 `VerifiedPlace` 严格判定矩阵
不直接复用 `BlockItem.place()`（否则会触发 `SignItem.openTextEdit` 弹窗、忽略自定义多数量扣除、受 `StandingAndWallBlockItem` 视线逻辑干扰），由服务端验证核心统一执行：

1. **物品 → 方块匹配校验（解决 `StandingAndWallBlockItem` 与特殊别名）**
   - 校验手持槽位（`hotbarSlot` 或允许的副手）物品与请求 `item` 一致（`stack.is(item)` 且数量 `>= 1`）。
   - 验证 `item` 是否合法对应 `targetState.getBlock()`：
     - 普通方块：`Item.BY_BLOCK.get(targetBlock) == item`；
     - **排除仅替代映射但不允许直接放置的方块**（在 Minecraft 26.1.2 `net.minecraft.world.item.Items` 中：`Blocks.WATER_CAULDRON` / `LAVA_CAULDRON` / `POWDER_SNOW_CAULDRON` 映射为 `Items.CAULDRON`，`Blocks.BIG_DRIPLEAF_STEM` 映射为 `Items.BIG_DRIPLEAF`；这些禁止作为直接放置目标）。
     - **站立/墙体双态物品**：`StandingAndWallBlockItem`（火把、红石火把、灵魂火把、铜火把、告示牌、悬挂告示牌、旗帜、珊瑚扇、头颅）在 `Item.BY_BLOCK` 中同时注册了 `getBlock()` 与 `wallBlock`，二者均应校验通过。
     - **特殊非 BlockItem / 子类规则**：
       - `PlaceOnWaterBlockItem`（睡莲、青蛙卵）：需检查目标格下方为水源流体且自身可替换；
       - `ScaffoldingBlockItem`：脚手架需检查支撑距离 `< 7` 或下方实体支撑；
       - `SolidBucketItem`（粉雪桶）：放置后槽位变为 `Items.BUCKET`（而非单纯 `shrink(1)`）。

2. **属性白名单与反作弊状态修正**
   - 仅允许客户端指定**放置阶段本就可以由视角/点击位置决定的属性**（如 `FACING`、`HORIZONTAL_FACING`、`FACING_HOPPER`、`AXIS`、`HORIZONTAL_AXIS`、`ATTACH_FACE`、`BELL_ATTACHMENT`、`HALF`、`DOUBLE_BLOCK_HALF`、`BED_PART`、`SLAB_TYPE`、`STAIRS_SHAPE`、`CHEST_TYPE`、`DOOR_HINGE`、`ROTATION_16`、`ORIENTATION`、`VERTICAL_DIRECTION`、`HANGING`、`OPEN`[若含门/活板门/栅栏门，需注意是否允许直接放置为开，建议按安全白名单配置]、`DELAY`/`MODE_COMPARATOR`/`NOTE`、`RAIL_SHAPE`/`RAIL_SHAPE_STRAIGHT`、多数量属性 `CANDLES`/`PICKLES`/`EGGS`/`FLOWER_AMOUNT`/`SEGMENT_AMOUNT`/`LAYERS`/Multiface 朝向等）。
   - **不可伪造属性强制服务端计算或重置**：
     - `WATERLOGGED`：仅当目标位置当前就是水源（`level.getFluidState(pos).isSourceOfType(Fluids.WATER)`）且目标 `targetState` 为 `SimpleWaterloggedBlock`（非 `SlabType.DOUBLE`）时才允许为 `true`，否则强制 `false`；
     - `POWERED` / `TRIGGERED` / `EXTENDED` / `LIT`（蜡烛/篝火）/ `HATCH` / `AGE`（除 0 之外）/ `MOISTURE` / `BITES`：禁止在单次放置中由客户端直接注入（门在放置后会按周围红石信号重算 `POWERED`/`OPEN`，篝火/蜡烛需后续通过 `VerifiedInteract` 点燃）。
     - 创造模式是否允许放松 NBT/组件限制可作为单独服务端配置，默认生存模式下不凭空赋予组件数据。

3. **严格原版生存放置与碰撞校验（补全 MC `26.1.2` 例外）**
   - **位置可替换或可增量**：
     - 目标格当前为空/可替换方块（满足原版 `BlockPlaceContext` 替换规则），或者当前格已是同种支持单格多物品叠加的方块。
   - **`canSurvive` 及其已知失效方块补丁**：
     - 首先检查 `targetState.canSurvive(level, pos)`；
     - **`WallHangingSignBlock` 特例**：`WallHangingSignBlock` 继承 `SignBlock.canSurvive()` 恒返回 `true`，必须额外校验 `((WallHangingSignBlock) block).canPlace(targetState, level, pos)`（检查左右任意一侧相邻方块的 `FULL` 支撑面或同轴向 `WALL_HANGING_SIGNS`）；
     - **`WallSkullBlock` 特例**：`canSurvive()` 默认恒返回 `true`，需按原版 `WallSkullBlock.getStateForPlacement` 校验附着背侧方块 `!level.getBlockState(pos.relative(facing.getOpposite())).canBeReplaced(...)`；
     - **`GrindstoneBlock` 特例**：`canSurvive()` 恒返回 `true`，允许自由放置；
     - **`BedBlock` 特例**：要求传入 `BedPart.FOOT`，`canSurvive()` 恒返回 `true`，必须校验 `headPos = pos.relative(facing)` 在世界边界内且 `headPos` 可被替换；
     - **`DoorBlock` / `DoublePlantBlock` 特例**：要求传入 `DoubleBlockHalf.LOWER`，校验 `pos.above().getY() <= maxY` 且 `pos.above()` 可被替换（`SmallDripleafBlock` 额外遵循其 `canSurvive` 水/标签条件）。
   - **实体碰撞体阻塞校验**：
     - 对所有有碰撞或标准 `BlockItem` 校验 `level.isUnobstructed(targetState, pos, CollisionContext.placementContext(player))`（对于 `StandingAndWallBlockItem`，原版采用 `CollisionContext.empty()`）。

4. **多格方块与单格多物品的原子执行与消耗**
   - **多格方块（床、门、双格高植物）**：
     - 只接受固定一半坐标（床：`FOOT`，门：`LOWER`，高草丛/蕨/双格花：`LOWER`）；
     - 放置时用 `Block.UPDATE_ALL` 写入主半格并同步放置另一半（床头 `HEAD`、门上半 `UPPER`、植物上半 `UPPER` 含水继承 `DoublePlantBlock.copyWaterloggedFrom`），消耗 `1` 个物品。
     - 门放置后按 `DoorBlock.neighborChanged` 语义同步计算周围红石信号；床使用与 `BedItem` 一致的更新标志防止半途脱落。
   - **单格多物品叠加（8 类）**：
     - 计算当前位置已有数量 `existing`（若原方块不是同种 `Block` 则为 `0`）与目标数量 `target`：
       - `CandleBlock`：`CANDLES` (`1..4`)
       - `SeaPickleBlock`：`PICKLES` (`1..4`)
       - `TurtleEggBlock`：`EGGS` (`1..4`)
       - `SlabBlock`：`SLAB_TYPE == DOUBLE ? 2 : 1`（注意：若当前已是 `BOTTOM`/`TOP` 同方块半砖，升级为 `DOUBLE` 时增量 `delta = 1`；若从空位直接放双层台阶，`delta = 2`！同时注意不可覆盖已有同态或将双层改回单层）
       - `FlowerBedBlock`（粉红花簇/野花）：`FLOWER_AMOUNT` (`1..4`)
       - `LeafLitterBlock`（枯叶堆）：`SEGMENT_AMOUNT` (`1..4`)
       - `SnowLayerBlock`：`LAYERS` (`1..8`)
       - `MultifaceBlock`（发光地衣 `GLOW_LICHEN`、幽匿脉络 `SCULK_VEIN`、树脂块 `RESIN_CLUMP`）与 `VineBlock`：统计 `targetState` 中为 `true` 的面数与 `currentState` 中已有为 `true` 的面数，仅允许单调增加（`currentFaces ⊆ targetFaces`），`delta = targetFacesCount - currentFacesCount`。
     - 若 `delta <= 0`（除非只是修改朝向且原版允许，一般叠加不允许倒扣）或玩家槽位内物品数量 `< delta`（非创造模式），整次放置直接失败，**不部分扣减**。
   - **后置收尾**：
     - 更新方块实体默认组件（如箱子/潜影盒等若有允许的组件，注意空潜影盒校验），**禁止调用 `SignItem.openTextEdit`**；
     - 触发放置音效、`GameEvent.BLOCK_PLACE`、`CriteriaTriggers.PLACED_BLOCK`；
     - 若是铁轨且客户端期望特定 `RAIL_SHAPE`，可由服务端配置项控制是否使用抑制 `onPlace` 重算的标志或遵循原版邻接连轨规则（默认建议遵循原版邻接防刷轨，或在专用配置下允许保持形状）。

### 3.3 `VerifiedInteract` 与 `VerifiedInstantBreak` 执行细节
- **`VerifiedInteract`**：
  - 校验 `hand`（主手或破基岩/特殊情况允许的副手）及对应槽位物品匹配 `expectedItem`；
  - 校验目标位置方块等于 `expectedBefore`（或同类型且可交互）；
  - 安全保护：若检测到“刻意的游戏设计”危险交互（如 `RespawnAnchorBlock` 在 `!EnvironmentAttributes.RESPAWN_ANCHOR_WORKS` 维度且 `CHARGE >= 4` 或非萤石、或 `BedBlock` 在 `BED_RULE.explodes()` 维度），默认拦截并返回失败码 `UNSAFE_EXPLOSION_BLOCKED`；
  - 调用方块/物品交互（`useItemOn` / 专用验证路径：如 `CauldronInteractions`、`FlintAndSteelItem`/`FireChargeItem`、`AxeItem`、`ShovelItem`、`PumpkinBlock`、`BoneMealItem`、`RespawnAnchorBlock.charge`、`NoteBlock`、`RepeaterBlock`、`ComparatorBlock`、`DoorBlock`/`TrapDoorBlock`/`FenceGateBlock`/`LeverBlock` 等），在玩家主手/副手临时切换到指定 `hotbarSlot`（执行完立刻恢复原 `selectedSlot`）后触发；
  - 读取交互后方块状态 `actualAfter` 与交互后槽位最新 `ItemStack`（自动反映水桶变空桶、药水变玻璃瓶、工具减 1 耐久或损坏）一并回传；前置拒绝路径（权限、限流、越界、距离、未知/非法状态）直接返回 `actualAfter = null`，不触发 `level.getBlockState(pos)` 或区块加载。
- **`VerifiedInstantBreak` / `VerifiedMultiInstantBreak`**：
  - 校验 `hotbarSlot` 物品与 `pos` 处当前方块（`expectedState` 匹配，防止时延错挖后面方块）；前置拒绝路径不访问世界也不切换选中槽位，返回 `actualAfter = null`；
  - **严格秒破校验**：`player.isCreative() || state.getDestroyProgress(player, level, pos) >= 0.7F`（同步原版 `ServerPlayerGameMode#handleBlockBreakAction` 中 `STOP_DESTROY_BLOCK` 的 `0.7F` 阈值，并检查 `state.getDestroySpeed(level, pos) >= 0`）；非秒破方块直接拒绝（返回 `NOT_INSTANT_BREAKABLE`）；
  - 切换至 `hotbarSlot` 后调用 `player.gameMode.destroyBlock(pos)`，单格回传 `actualAfter` 与扣减耐久后的 `ItemStack`，批量（`VerifiedMultiInstantBreak`，最多 64 格共享 `hotbarSlot`/`face`/`expectedState`/`flags`）逐格核验并回传 `successMask` 与失败原因数组（全成功时为空数组）；若 `flags` 包含 `BREAK_FLAG_SWITCH_SELECTED_SLOT`（如 `Mine` 模式），则持久化保留玩家当前选中槽位至 `hotbarSlot` 并同步 `ClientboundSetHeldSlotPacket`，否则执行后恢复原 `selectedSlot`。

---

## 4. QuickShulker 双端 Mixin 并发与兼容设计

服务端固定为 `QuickShulker 3.0.0-26.1`（使用条件 Mixin 插件，仅当 `FabricLoader.getInstance().isModLoaded("quickshulker")` 时应用）；客户端需同时兼容 `3.0.0-26.1`、`3.0.2/3.1.0-26.2` 与 `3.1.0/3.1.1-26.3`。

### 4.1 识别到的核心风险点（`3.0.0-26.1` 及跨版本对比）
1. `net.kyrptonaught.shulkerutils.ItemStackInventory` 构造时拷贝 `DataComponents.CONTAINER` 到内存 `SimpleContainer.items` 并持有 `itemStack` 引用，在 `setChanged()` 和 `stopOpen()` 时直接全量写回 `itemStack.set(DataComponents.CONTAINER, ...)`。如果打印机服务端改了该盒内容，关界面时 `stopOpen()` 会用旧缓存**覆盖写回（刷物品/吞物品）**。
2. `net.kyrptonaught.quickshulker.api.Util` 的 `forceCloseScreenIfNotPresent` 只对比 `isSameItem` + `count == 1`，不检查 `CONTAINER` 变化，且不监视副手槽位 `40`；若正在打开的潜影盒被移走且换入普通可堆叠物品，`net.kyrptonaught.quickshulker.mixin.PlayerInventoryMixin` 直接解引用 `QuickOpenableRegistry.getQuickie(stack.getItem()).ignoreSingleStackCheck` 会抛 **NPE**。
3. `ItemStackInventory.getStacks` 第 25 行 `Objects.requireNonNull(usedStack.getComponents().get(DataComponents.CONTAINER))` 不允许该组件为 `null`。
4. **跨版本客户端易变点**：对比 `QuickShulker` `26.1 → 26.2 → 26.3` 源码，`ModKeyCallback` 在 `3.1.0` 拆分了内部私有方法且 `26.2+` 改为 `mc.gui.screen()`；`ScreenMixin` 与 `MouseDraggedHandler` 在 `26.3` 改为 LWJGL SDL（`SDL_BUTTON_RIGHT` / `InputConstants.Type.KEYBOARD`）及新的 `QS$onMouseClick` 签名。而核心入口 `ClientUtil.CheckAndSend`、`BundleHelper` 与 `MouseDraggedHandler.beforeMouseClick` 的逻辑入口保持稳定。

### 4.2 服务端 Mixin 设计（固定针对 `3.0.0-26.1`）
- **`MixinItemStackInventory`（目标 `net.kyrptonaught.shulkerutils.ItemStackInventory`）**
  - 实现桥接接口 `PrinterShulkerInventoryBridge`：
    - 暴露 `printer$getBackedStack()`、`printer$setBackedStack(ItemStack)`、`printer$reloadFromStack()`（从当前 `itemStack` 的 `DataComponents.CONTAINER` 重新填充 `SimpleContainer.items` 并触发同步）以及 `printer$setSlotDirect(int slot, ItemStack stack)`（同步修改缓存 + `setChanged()`）。
    - Wrap `getStacks`：若 `DataComponents.CONTAINER` 意外为 `null`，回退为 `ItemContainerContents.EMPTY` 防止 NPE。
  - 当服务端 `SwapItem` / `SwapAndPlace` / `SwapAndMultiPlace` 访问某个潜影盒（`outerSlot`）时：
    - 若 `player.containerMenu instanceof ShulkerBoxMenu shulkerMenu` 且 `((ItemInventoryContainer) shulkerMenu).hasItem()` 且 `getUsedSlotInPlayerInv() == outerSlot`：
      - **操作盒内格子**：直接通过关联的 `ItemStackInventory` 读写目标 `innerSlot`，并执行 `shulkerMenu.broadcastChanges()`，确保玩家开着的 GUI 实时刷新且关界面不会覆盖回滚！
      - **移动/替换该潜影盒本身**：先显式调用 `shulkerMenu.removed(player)` / `player.closeContainer()` 令其安全落盘关闭，再交换 `outerSlot` 的盒子。
- **`MixinQuickShulkerPlayerInventory`（目标 `net.kyrptonaught.quickshulker.mixin.PlayerInventoryMixin`）**
  - 在 `QS$hasRemainingSpaceForItem` 中对 `QuickOpenableRegistry.getQuickie(stack.getItem())` 做空指针防御，若返回 `null` 则安全放行，避免被移走潜影盒瞬间的 NPE。
- **`MixinServerBundleHelper`（目标 `net.kyrptonaught.quickshulker.util.BundleHelper`）**
  - 在 `bundleItemIntoStack` / `unbundleStackIntoSlot` / `transferItemsToShulker` 成功修改潜影盒后，保持 `player.inventoryMenu.broadcastChanges()` 与服务端背包数据及时同步。

### 4.3 客户端 Mixin 设计（跨 `3.0.0-26.1 / 3.0.2-26.2 / 3.1.x-26.3` 稳定入口）
为避免绑定易随 MC `26.2/26.3`（`gui.screen()`、SDL 输入）变化的 `ModKeyCallback` 私有方法或 `ScreenMixin`/`QS$onMouseClick` 签名，客户端 Mixin **仅挂钩三版本保持稳定的公共逻辑入口**：
- **`MixinClientQuickShulkerUtil`（目标 `net.kyrptonaught.quickshulker.client.ClientUtil#CheckAndSend(ItemStack, int)`）**：
  - 统一拦截来自快捷栏热键、背包按键、背包右键的所有开盒触发。若打印机正在运行且有在途请求，**立即暂停新包入队、等待队列排空后再放行开盒，并在关闭后触发全量背包同步与快照重建**。
- **`MixinClientBundleHelper`（目标 `net.kyrptonaught.quickshulker.util.BundleHelper` 的 `bundleItemIntoStack`、`unbundleStackIntoSlot`、`transferItemsToShulker`）**：
  - 捕获所有快捷装入/取出/盒间转移操作（仅客户端侧）：若未涉队列中在途 `slotId` 则局部更新 `ConfirmedSnapshot` 与缓存；否则先暂停并等待队列排空后再同步重建快照。
- **`MixinClientMouseDraggedHandler`（目标 `net.kyrptonaught.quickshulker.util.MouseDraggedHandler#beforeMouseClick`）**：
  - 在拖拽快捷存取起点拦截冲突：若正在运行且存在在途队列操作，先触发排空屏障或在排空后再允许拖拽。
- **`UseItemCallback` 协调**：防止自动放置潜影盒/交互误触 QuickShulker 手持右键开盒逻辑。

---

## 5. 客户端核心调度与状态引擎

### 5.1 虚拟槽位 `slotId` 与循环队列（Confirmed Baseline + Tail Replay）
- **槽位 Token（`slotId`）**：
  - 为每个物理位置分配唯一稳定 `int slotId`：
    - 玩家背包 `0..35` + 副手 `40`；
    - 背包内每个潜影盒展开其内部 `0..26` 格（绑定到该潜影盒所在逻辑实体，若潜影盒在背包内换位，其内部 27 个 `slotId` 随盒子整体迁移而非重新生成；若空潜影盒被放置到世界或被移出背包，注销对应 `slotId`）。
- **固定上限、可动态调整的循环队列（`InFlightRequestRing`）**：
  - 配置项 `maxInFlightRequests`（如 `1..128`，默认 `16`或`32`）。
  - 修改配置容量时：
    - 扩容：在安全节点直接分配新环形数组并按 FIFO 迁移现有元素；
    - 缩容：若当前在途数 `<= newCap`，立即压缩迁移；若当前在途数 `> newCap`，暂停新包入队直至在途数降到 `<= newCap` 后缩容。
- **双快照状态推导（消除计数漂移）**：
  - **`ConfirmedSnapshot`**：只保存已被服务端确认（或经过验证的本地外部变动）的真实 `slotId -> WireItemStack`（同步维护本地渲染用 `ItemStack`）。
  - **`OptimisticSnapshot`**：每次队头回包到达或新请求入队时，从 `ConfirmedSnapshot` 开始按顺序**重放（Replay）**队列中剩余所有在途请求的预期影响：
    - `SwapItem(slotA, slotB)`：互换 `slotA` 与 `slotB` 绑定的物品栈（含潜影盒及其内部归属）；
    - `VerifiedPlace(hotbar, delta)`：从 `hotbar` 绑定的 `slotId` 扣除预期 `delta`；
    - `VerifiedMultiPlace(hotbar, entries)`：按每条目标预计消耗累加扣减 `hotbar` 对应 `slotId`；
    - `SwapAndPlace` / `SwapAndMultiPlace`：先执行 `Swap` 映射，再扣减预期消耗；
    - `VerifiedInteract` / `VerifiedInstantBreak`：按预期交互消耗（如消耗 1 骨粉/萤石/火焰弹，或打火石/工具减 1 耐久，或水桶变空桶/水瓶变玻璃瓶）。
  - **队头到达对账**：
    - 当 `requestId == head.requestId` 的 S2C 回包到达时，弹出队头，并用服务端回包中的**权威 `WireItemStack`**（解码还原后）直接写入 `ConfirmedSnapshot` 对应 `slotId`，然后重算 `OptimisticSnapshot` 并同步客户端渲染层（`LocalPlayer.getInventory()` 显示用副本）与 `item_id -> slots` 缓存。
    - **失败处理**：若某条放置/交互返回失败或部分掩码失败（`0` 位），对应坐标打入短冷却或失败标记，但受影响槽位的 `ConfirmedSnapshot` 已由权威 `ItemStack` 自动纠正，重放剩余队列后绝对不会出现负数或幻影物品。

### 5.2 外部背包变更的双分支处理（玩家操作 / 掉落物拾取 / 自动进食）
监听 S2C `ClientboundContainerSetContentPacket`、`ClientboundContainerSetSlotPacket`、`ClientboundSetPlayerInventoryPacket` 及本地容器点击/丢弃/QuickShulker 操作：
1. **分支 A — 仅更新快照（Fast Path）**：
   - 条件：当前循环队列为空，**或**变更槽位未被任何在途请求引用（且不是全量覆盖包 `ContainerSetContent`），且玩家未处于打开非自身背包的容器 GUI 中。
   - 动作：直接把最新 `ItemStack` 更新进 `ConfirmedSnapshot`（若换入新潜影盒则展开其 27 格新 `slotId`），重新执行 Tail Replay 并局部刷新 `item_id -> slots` 缓存。
2. **分支 B — 暂停 → 排空 → 同步 → 重建快照（Barrier Sync Path）**：
   - 条件：玩家打开了外部容器/QuickShulker、手动拖拽影响了队列中的槽位、`AutoEater` 进食、或收到与在途请求冲突的槽位更新/全量内容包。
   - 动作：
     1. 切换调度器到 `DRAINING_FOR_RESYNC` 状态（停止发送新请求）；
     2. 等待循环队列中的所有在途包收到服务端确认（附带超时兜底）；
     3. 等待外部行为结束（如容器界面关闭 / 进食结束）；
     4. 若必要，发送一次背包刷新请求确保客户端与服务端完全一致；
     5. 清空旧映射，以当前真实背包全量重建 `ConfirmedSnapshot`、`slotId` 绑定及 `item_id -> slots` 缓存后恢复工作。

### 5.3 单快捷栏槽位、`item_id -> slots` 缓存与物品调度模式
- **双专用快捷栏槽位**：配置 `printerHotbarSlot`（打印快捷栏槽位，`0..8`）与 `toolHotbarSlot`（工具快捷栏槽位，`0..8`）。所有 `Print` / `Fluid` / `Fill` 中的方块放置与非工具交互统一调度至 `printerHotbarSlot`；`Mine` 模式、`Bedrock` 模式（秒破镐及白名单破坏）、放冰破水的破冰及自动交互中的工具（镐、斧、锹、锄、剪刀、打火石）统一调度至 `toolHotbarSlot`，不再像旧版轮换 Litematica 的 `PICK_BLOCKABLE_SLOTS`。**破基岩模式**例外允许同时使用副手（放活塞/红石火把/史莱姆块）与主手（秒破镐子）。当当前模式使用的物品/工具槽位中存在潜影盒（排除创造模式下打印机自行 `CreativePickItem` 取出的空潜影盒）时，打印机不自动关闭，而是暂停调度并通过 MaLiLib `MessageRenderer` 在屏幕中下方持续警告提醒，直至该槽位不再为潜影盒或用户手动关闭打印机。
- **`item_id -> slots` 缓存（可开关）**：
  - 维护 `Map<Item, List<Integer>>`（值类型为 `slotId` 列表），基于 `OptimisticSnapshot` 在重建/重放结束时更新；**每次开启打印机时均强制清空一次槽位缓存与快照状态**（含在途排空快速重开路径下的 `fullRebuildAfterResync` 全量重建），并在关闭完成/重置时清空快照，确保绝不继承上次运行残留。
  - 对于带有组件要求的查询（**空潜影盒**、**水瓶**、**非丝绸之路/最低耐久工具**），先由 `item_id -> slots` O(1) 定位同 `Item` 候选 `slotId`，再按组件谓词过滤：
    - 空潜影盒谓词：`DataComponents.CONTAINER` 为空（`ItemContainerContents.EMPTY` 或 `nonEmptyItems` 为空），且无 `DataComponents.CONTAINER_LOOT`，且 `DataComponents.BLOCK_ENTITY_DATA` 中不含非空物品/战利品表。
- **两种调度模式**：
  1. **`SWAP`（交换）**：若目标在 `OptimisticSnapshot` 已经在 `printerHotbarSlot`，直接发 `VerifiedPlace` / `VerifiedMultiPlace`；若在其他背包格或潜影盒内，直接发 `SwapAndPlace` / `SwapAndMultiPlace`。
  2. **`RETURN_FIRST`（放回）**：记录每个 `slotId` 的原始所属容器与格位（`originRef`）。当 `printerHotbarSlot`（或破基岩副手，**不处理独立的 `toolHotbarSlot`**）当前持有的是**从潜影盒借出**的物品且现在需要换取另一种物品时，先向队列压入 `SwapItem(printerHotbarSlot, originRef)`（若原格被占则搜索同一潜影盒空位/可合并格），再压入对新目标的 `SwapAndPlace` / `SwapAndMultiPlace`；若当前物品原本就在主背包中，直接交换，不浪费多余 `SwapItem` 包；关机归位同样仅处理打印槽位（及破基岩副手），不处理工具槽位。

### 5.4 关闭打印机后刷新背包（可开关，跨版本 ViaVersion 安全）
- **为何跨版本下弃用 TweakerMore 原版错误拖动包**：在 ViaVersion 代理下，客户端发送带异常 `stateId = -1` / `slotNum = -1` 的 `ServerboundContainerClickPacket` 存在被代理层拦截、丢弃或自动重写 `stateId` 的风险，无法稳定保证触发服务端 `broadcastFullState()`。
- **采用自定义 `RequestInventorySyncC2S`（首选，并保留配置开关 `refreshInventoryOnDisable`）**：
  1. 关闭打印机总开关时，先排空循环队列中已发出的在途包（避免关停后回包覆盖刷新结果）；
  2. 若配置开启 `refreshInventoryOnDisable` 且 `player.containerMenu == player.inventoryMenu`，发送 1 字节的 **`RequestInventorySyncC2S`**：
     - 服务端收到后直接调用 `player.inventoryMenu.broadcastFullState()`；
     - 下发原版全量 `ClientboundContainerSetContentPacket` 经 ViaVersion 正常翻译回 `26.1.2 / 26.2 / 26.3` 客户端，100% 稳定对齐真实背包状态。
  - *(注：由于项目强依赖配套服务端，无需再保留向原版服务器发送无效 `ServerboundContainerClickPacket` 的兼容路径。)*

---

## 6. 业务模式、自动化交互与特殊放置设计

### 6.1 五大模式架构
所有模式共享扫描引擎（按 `SCAN_TIME_BUDGET_MS` 分片遍历、区块脏坐标增量唤醒 `DirtyRegionTracker`）与客户端循环队列：
1. **打印模式（`Print`）**：
   - 基于投影与当前世界比对生成操作，**彻底移除“自动破坏错误方块”和“自动破坏多余方块”逻辑**。
   - **客户端附着与存活预校验**：放置前通过 `ClientPlacementSupportCheck` 校验上下与侧面附着/支撑条件（对齐服务端 `canSurvive`、`WallHangingSignBlock.canPlace`、`WallSkullBlock` 背侧支撑、`VineBlock` 全请求面、`MultifaceBlock`、`PlaceOnWaterBlockItem`、`ScaffoldingBlock` 支撑距离、`Seagrass`/`Kelp` 水源以及床/门/双格高植物第二格空间），避免向服务端发送必败放置包；`Fill` 与 `Fluid` 模式亦复用该预校验。
   - **失败放置冷却**：`ClientPrinterStateEngine` 与 `EasyPlacePendingTracker` 基于可配置项 `placeCooldownTicks`（单位 tick，默认 `5`，`0` 为不冷却）控制失败坐标的重试间隔。
   - **批量合并优化**：对于同一种普通可批量放置的方块，可按配置打包最多 64 个坐标一次发送 `VerifiedMultiPlace` / `SwapAndMultiPlace`（对需要严格先后依赖的如双格方块、脚手架、附着链按拓扑顺序放入同一个 MultiPlace 列表，使前者放置后立即支撑后者）。
   - **无物品植物形态与两步替代放置**：自动将 `BIG_DRIPLEAF_STEM`、`BAMBOO_SAPLING`、`KELP_PLANT`、`WEEPING_VINES_PLANT`、`TWISTING_VINES_PLANT`、`CAVE_VINES_PLANT` 映射为对应主放置方块；当开启对应自动化交互时，按需先放置替代底座方块再进行交互转化。
2. **排流体模式（`Fluid`）**：
   - 扫描流体源（可选是否包含流动流体），选取置换方块批打包 `VerifiedMultiPlace` / `SwapAndMultiPlace`。
3. **破基岩模式（`Bedrock`）**：
   - 允许副手放置活塞/红石火把/粘液块、主手使用秒破镐子，全部放置和破坏动作走 `VerifiedPlace` 与 `VerifiedInstantBreak`，结合服务端确认彻底摆脱旧版幽灵方块/发包抢跑问题。
4. **挖掘模式（`Mine`）**：
   - **唯一使用非秒破功能的模式**。
   - 双通道分离：
     - **秒破目标**（`destroyProgress >= 0.7F` 或创造模式，与原版 `ServerPlayerGameMode#handleBlockBreakAction` 判定阈值同步）：走 `VerifiedInstantBreak`（支持独立配置 `mineHotbarSlot`（默认 1，可与 `printerHotbarSlot` 相同）、工具调度与耐久保护，并在发送破坏包前自动将玩家选中快捷栏切换至 `mineHotbarSlot` 并携带 `BREAK_FLAG_SWITCH_SELECTED_SLOT`，可并发入循环队列）。
     - **非秒破目标**：使用独立的串行原版挖掘通道（`ServerboundPlayerActionPacket` `START/ABORT/STOP_DESTROY_BLOCK`，严格单目标串行并等待服务端方块更新确认，避免触发服务端 `Mismatch in destroy block pos`）。
     - **清海带模式（`mineClearKelpMode`，默认关闭）**：开启后在运行时覆盖挖掘过滤模式与方块名单为仅海带白名单（`minecraft:kelp` 与 `minecraft:kelp_plant`），并仅破坏海带根部（下方方块不是海带的海带方块），同时立即中止已在进行中的非海带串行挖掘。
5. **填充模式（`Fill`）**：
   - 选区内符合可替换规则的坐标，支持列表模式/手持模式，打包 `VerifiedMultiPlace` / `SwapAndMultiPlace` 批量填充。

### 6.2 自动化交互（全部设开关，全部默认关闭）
所有交互统一走 `VerifiedInteract`，并在触发前执行**“防刻意的游戏设计”守卫**（默认开启：检测到非安全维度下会爆炸的床或 `CHARGE == 4`/非萤石交互的重生锚时拦截）：

| 交互开关（默认 `false`） | 触发条件与目标 | 所需物品与执行机制 |
|---|---|---|
| `cauldronFill`（炼药锅填充） | `CAULDRON` / `WATER_CAULDRON` / `LAVA_CAULDRON` / `POWDER_SNOW_CAULDRON` 与目标等级不符 | 满级用 `WATER_BUCKET`/`LAVA_BUCKET`/`POWDER_SNOW_BUCKET`；水 `1..3` 级用 `POTION(WATER)`；降级用 `GLASS_BOTTLE` |
| `autoLightNetherPortal`（自动点地狱门） | 投影为 `NETHER_PORTAL` 且 `PortalShape.findEmptyPortalShape` 成立 | `FLINT_AND_STEEL` / `FIRE_CHARGE`（需可燃/框内触发） |
| `autoIgnite`（点火） | 投影为 `FIRE` / `SOUL_FIRE` 或未点燃但目标 `LIT=true` 的蜡烛/篝火 | `FLINT_AND_STEEL` / `FIRE_CHARGE` |
| `autoStripLogs`（去皮） | 现有方块为可去皮原木/木头/菌柄/竹块，投影为对应去皮方块；生存模式缺少去皮方块且持有原木与斧时先放置对应原木 | `AXE` 工具（带耐久保护） |
| `autoPathShovelTop`（铲顶草径） | 现有方块为草方块/泥土/灰化土/砂土/菌丝/缠根泥土，投影为 `DIRT_PATH`；空位处先放置 `DIRT` | `SHOVEL` 工具（带耐久保护，且要求上方为空气） |
| `autoTillFarmland`（自动锄地） | 现有方块为草方块/泥土/草径/砂土/缠根泥土，投影为 `FARMLAND`；空位处先放置 `DIRT` | `HOE` 工具（带耐久保护，且要求上方为空气） |
| `autoCarvePumpkin`（去籽南瓜） | 现有方块为 `PUMPKIN`，投影为 `CARVED_PUMPKIN`；生存模式缺少雕刻南瓜且持有普通南瓜与剪刀时先放置 `PUMPKIN` | `SHEARS`（带耐久保护，服务端按点击面或玩家朝向计算 `FACING`） |
| `autoBonemealCrops`（催熟作物） | 投影要求 `AGE` 高于当前态的 `CropBlock` / `BeetrootBlock` / `BonemealableBlock`，或从 `SHORT_GRASS`/`FERN`/`SEAGRASS` 催熟为高形态（`TALL_GRASS`/`LARGE_FERN`/`TALL_SEAGRASS`） | `BONE_MEAL` |
| `autoChargeRespawnAnchor`（充能重生锚） | 现有与投影均为 `RESPAWN_ANCHOR`，且当前 `CHARGE < 目标 CHARGE` | `GLOWSTONE`（仅 `CHARGE < 4` 允许充能，受防爆炸守卫保护） |
| **已有通用交互（均设独立开关且默认关闭）** | 红石中继器延迟、比较器模式、音符盒调音、阳光探测器反转、活板门/门/栅栏门/拉杆开关、蜡烛熄灭、堆肥桶填充、死珊瑚用活珊瑚替代放置等 | 通过 `VerifiedInteract` / 替代物品 `VerifiedPlace` 执行 |

### 6.3 特殊放置模式（与自动化交互并列，均可独立开关）
1. **浮空蜡烛模式（`floatingCandles`）**
   - **临时方块配置与双条件校验**：
     - 用户可自由修改 `floatingCandleTempBlock`（默认推荐 `minecraft:slime_block`）；
     - 运行时每次激活/配置变更时校验：
       1. `block.defaultBlockState().getDestroySpeed(...) == 0.0F`（无需工具或通用秒破）
       2. `Block.canSupportCenter(level, testPos, Direction.UP)` 理念下该方块顶部具备中心支撑能力（注意：`HONEY_BLOCK`、`SCAFFOLDING`、火把、花朵等在 `26.1.2` 中**无法**支撑蜡烛）。
     - 若配置了不满足条件的方块：**允许保存修改，但在运行尝试放置时输出聊天/HUD 警告并跳过或拒绝不合法的临时放置**（防止误用高硬度方块或脚手架卡死）。
   - **检测范围切换（`RENDER_LAYER` vs `ENTIRE_SCHEMATIC`）与精准支撑位依赖扫描**：
     - 仅扫描与玩家触及范围相关的最小支撑依赖窗口（`FloatingCandleColumnPolicy.computeReachSupportBoxes`：`X/Z ± 1` 以覆盖床头横向跨格、`Y ∈ [reachBox.minY, reachBox.maxY + 2]` 以覆盖直接支撑位与双格高门/植物上格；`RENDER_LAYER` 时先按渲染层裁剪，`ENTIRE_SCHEMATIC` 时保留跨层保护），避免高大投影全列扫描掉帧，也不再误阻塞远下方无关地板/墙体；
     - 基于支撑位依赖进行阻塞：连续垂直浮空蜡烛链严格自上而下，同列非相邻浮空蜡烛可并发放置；同时保护双格方块（床、门、双层植物）第二格与流体/放冰不抢占未完成浮空蜡烛支撑位，并将下方暂时被不可替换错误方块堵住的蜡烛纳入独立观察列表，拆障后下一 tick 立即激活。
   - **批量流水线、原子回退与会话级残留清理**：
     - 互不冲突的同色候选按组批量调度：生存 `SWAP` 与创造模式优先通过 `VerifiedMultiPlace / SwapAndMultiPlace`（放临时支撑不触发乐观预测）+ `VerifiedMultiPlace / SwapAndMultiPlace`（放蜡烛）+ `VerifiedMultiInstantBreak`（批量秒破支撑）同 tick 流水线完成整批；`RETURN_FIRST` 模式改用 2-RTT 批量流水线（阶段 1 批量放支撑，阶段 2 批量放蜡烛并同 tick 批量秒破支撑）；
     - 单根候选或低队列容量下自动回退至 `AtomicActionSequenceC2S`（创造模式非临时方块持物时支持同 tick `CreativePick` + 4 步原子序列）；
     - 全部状态判定统一读取 `confirmedLevelView` 防止乐观预测导致提前拆支撑，开关打印机保留同世界 `activeTempSupports` 并通过 `VerifiedMultiInstantBreak` 批量清理（创造模式自动避开无法破坏方块的武器槽），避免临时方块少量复用时误报缺料。
2. **其他特殊放置（来自 `TODO.md`）**
   - **空潜影盒约束**：放置任何 `ShulkerBoxBlock` 时强制过滤非空盒子（组件谓词校验 `CONTAINER`、`CONTAINER_LOOT`、`BLOCK_ENTITY_DATA`）。
   - **枯叶堆（`LeafLitterBlock`）与单格多物品**：与 `FlowerBedBlock`（粉红花簇/野花）、`CandleBlock`、`SeaPickleBlock`、`TurtleEggBlock`、`SlabBlock`、`SnowLayerBlock`、`MultifaceBlock`/`VineBlock` 一同支持单发多数量扣除。
   - **水/熔岩（桶）与放冰破水**：可在 `Print` 中独立开关控制用桶放水/熔岩源或用“放冰 + `VerifiedInstantBreak`（非精准采集）”生成含水/水源方块；放冰破水另提供“仅限水体边缘”（`placeWaterWithIceEdgeOnly`，默认关闭）开关，开启后仅当投影中水平四周不全是水（非含水方块的水源）时才对水源（`level=0`）执行放冰破水。
   - **物品/方块名单 GUI 选择**：基于 MC 注册表与模糊/拼音搜索（可复用 `pinyin4j`）提供可视化网格选框屏，替代纯文本编辑列表。

---

## 7. 跨版本客户端适配层（`26.1.2 / 26.2 / 26.3`）

通过 `ClientPlatformAdapter` 抽象接口 + 预处理指令（`//#if MC >= 260200`、`//#if MC >= 260300`）封装以下实测版本差异，确保核心业务与队列逻辑共享同一套代码：

### 7.1 `26.1.2 → 26.2` API 变化
- **Screen 与 HUD 访问迁入 `Minecraft.gui` / `Gui.hud`**：
  - `26.1.2`：`mc.screen` / `mc.setScreen(...)`、`mc.gui.getChat()` / `mc.gui.setOverlayMessage(...)`。
  - `26.2+`：`mc.gui.screen()` / `mc.gui.setScreen(...)`、`mc.gui.hud.getChat()` / `mc.gui.hud.setOverlayMessage(...)`。
- **MaLiLib & Litematica 迁移**：
  - `LayerRange`、`IntBoundingBox` 包名迁至 `fi.dy.masa.malilib.util.position.*`；`LayerRange#getLayerMin/Max()` 更名为 `getLayerRangeMin/Max()`。
  - Litematica `Box#containsPos(pos)` 更名为 `Box#contains(pos)`。
- **渲染管线**：HUD / 高亮渲染回调与 `GuiGraphicsExtractor` 钩子签名需在适配层分别对接。

### 7.2 `26.2 → 26.3` API 变化
- **方块类重命名**：
  - `DirtPathBlock` → `PathBlock`（影响铲顶草径目标识别）
  - `RedStoneWireBlock` → `RedstoneWireBlock`
- **去皮/堆肥数据驱动化**：
  - `26.3` 移除了 `AxeItemAccessor.getStrippables()` 的静态映射依赖，客户端在 `26.3` 下通过数据驱动变换或 `stripped_` 注册表配对识别可去皮原木（发送给服务端时统一用 `Identifier` 字符串如 `minecraft:stripped_oak_log`，与 `26.1.2` 服务端无缝互通）。
- **告示牌文本同步 API 变更**：
  - `26.1.2 / 26.2`：`LocalPlayer#openTextEdit(SignBlockEntity, boolean front)`、`ServerboundSignUpdatePacket(pos, front, line1..4)`。
  - `26.3`：`LocalPlayer#openTextEdit(SignBlockEntity, SignTextSlot)`、`ServerboundSignUpdatePacket(pos, List<String>, SignTextSlot)`。
- **输入系统由 GLFW 切换至 LWJGL SDL**：
  - `26.3` 将容器/界面鼠标按钮与键盘映射迁移至 `org.lwjgl.sdl.SDLMouse`（如 `SDL_BUTTON_RIGHT`）及 `InputConstants.Type.KEYBOARD`（`26.1.2/26.2` 为 `KEYSYM`）。**自研物品/方块名单 GUI 选择器**的点击/按键事件处理需统一通过平台输入适配器抽象。
- **高版本新增方块预过滤**：
  - 客户端收到 `ProtocolHelloS2C(serverMcVersion="26.1.2", serverDataVersion=4790)` 后，对于 `26.2 / 26.3` 投影中包含 `26.1.2` 尚未存在的方块或物品，在扫描与 HUD 缺料提示阶段即标记为“服务端版本不支持”并跳过，避免反复入队失败。
