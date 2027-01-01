package pwt.litematica.printer.client.config;

import pwt.litematica.printer.common.PrinterConstants;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Runtime configuration state for Phases 4 and 5.
 * All automated interactions and special placements start disabled by default;
 * safety guards (intentional game design & empty shulker filter) start enabled.
 */
public final class PrinterSettings {
    public enum FloatingCandleScanScope {
        RENDER_LAYER,
        ENTIRE_SCHEMATIC
    }

    public enum FillSourceMode {
        HELD_ITEM,
        BLOCK_LIST
    }

    public enum MineFilterMode {
        ALL,
        WHITELIST,
        BLACKLIST
    }

    public enum HudPosition {
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }

    public enum HudDisplayMode {
        OFF,
        RUNNING_ONLY,
        ALWAYS
    }

    private static final PrinterSettings INSTANCE = new PrinterSettings();

    // Core & scanning
    private volatile PrinterMode activeMode = PrinterMode.PRINT;
    private volatile boolean autoDisablePrinter = true;
    private volatile double reachDistance = 4.5;
    private volatile double scanTimeBudgetMs = 2.5;
    private volatile int multiPlaceBatchSize = 32;
    private volatile int placeCooldownTicks = 5;
    private volatile boolean respectRenderLayer = true;
    private volatile boolean optimisticBlockPlacement = false;
    private volatile boolean easyPlaceUseServerProtocol = false;
    private volatile boolean ctrlMiddleClickPlayerHead = true;
    private volatile int toolMinRemainingDurability = 10;
    private volatile boolean idleMergePartialStacks = false;

    // Special placement & safety
    private volatile boolean floatingCandlesEnabled = false;
    private volatile String floatingCandleTempBlockId = "minecraft:slime_block";
    private volatile FloatingCandleScanScope floatingCandleScanScope = FloatingCandleScanScope.ENTIRE_SCHEMATIC;
    private volatile boolean emptyShulkerBoxOnly = true;
    private volatile boolean placeWaterWithBucket = false;
    private volatile boolean placeLavaWithBucket = false;
    private volatile boolean placeWaterWithIce = false;
    private volatile boolean placeWaterWithIceEdgeOnly = false;
    private volatile boolean copySignText = false;
    private volatile boolean printGravityBlockCheck = true;
    private volatile boolean preventIntentionalGameDesign = true;

    // Automated interactions (all default false)
    private volatile boolean cauldronFill = false;
    private volatile boolean autoLightNetherPortal = false;
    private volatile boolean autoIgnite = false;
    private volatile boolean autoStripLogs = false;
    private volatile boolean autoPathShovelTop = false;
    private volatile boolean autoTillFarmland = false;
    private volatile boolean autoCarvePumpkin = false;
    private volatile boolean autoBonemealCrops = false;
    private volatile boolean autoChargeRespawnAnchor = false;
    private volatile boolean autoPotPlants = false;
    private volatile boolean interactRepeater = false;
    private volatile boolean interactComparator = false;
    private volatile boolean interactNoteBlock = false;
    private volatile boolean interactDaylightDetector = false;
    private volatile boolean interactOpenables = false;
    private volatile boolean interactExtinguishCandle = false;
    private volatile boolean interactComposter = false;
    private volatile boolean interactDeadCoralWithLive = false;

    // Fluid mode
    private volatile boolean fluidIncludeFlowing = false;
    private volatile List<String> fluidReplacementBlockIds = List.of("minecraft:sand");

    // Fill mode
    private volatile FillSourceMode fillSourceMode = FillSourceMode.HELD_ITEM;
    private volatile List<String> fillBlockIds = List.of();
    private volatile boolean fillReplaceFluids = true;

    // Mine mode
    private volatile MineFilterMode mineFilterMode = MineFilterMode.ALL;
    private volatile Set<String> mineFilterBlockIds = Set.of();
    private volatile boolean mineAutoToolSwitch = true;
    private volatile boolean mineAllowNonInstant = true;
    private volatile boolean mineUseSelection = true;
    private volatile boolean mineClearKelpMode = false;

    // Bedrock mode
    private volatile int bedrockMaxConcurrentTargets = 4;
    private volatile boolean bedrockUseSelection = true;
    private volatile boolean bedrockAllowHorizontal = true;
    private volatile boolean bedrockAllowDownward = true;
    private volatile boolean bedrockProtectVoidFloor = true;
    private volatile List<String> bedrockTempSupportBlockIds = List.of("minecraft:slime_block");
    private volatile boolean bedrockBreakBlocksEnabled = false;
    private volatile Set<String> bedrockBreakBlockIds = Set.of();

    // HUD
    private volatile HudDisplayMode hudDisplayMode = HudDisplayMode.RUNNING_ONLY;
    private volatile HudPosition hudPosition = HudPosition.TOP_LEFT;
    private volatile int hudOffsetX = 6;
    private volatile int hudOffsetY = 6;
    private volatile boolean hudShowQueueDetails = true;
    private volatile boolean hudShowServerStatus = true;
    private volatile boolean hudDrawBackground = true;

    // Missing Block Record HUD
    private volatile boolean missingBlockRecordEnabled = true;
    private volatile int missingBlockHudMaxLines = 15;
    private volatile double missingBlockHudScale = 1.0;
    private volatile int missingBlockHudOffsetX = 6;
    private volatile int missingBlockHudOffsetY = 6;

    private PrinterSettings() {
    }

    public static PrinterSettings get() {
        return INSTANCE;
    }

    public PrinterMode activeMode() {
        return activeMode;
    }

    public void setActiveMode(PrinterMode activeMode) {
        this.activeMode = activeMode == null ? PrinterMode.NONE : activeMode;
    }

    public boolean autoDisablePrinter() {
        return autoDisablePrinter;
    }

    public void setAutoDisablePrinter(boolean autoDisablePrinter) {
        this.autoDisablePrinter = autoDisablePrinter;
    }

    public double reachDistance() {
        return reachDistance;
    }

    public void setReachDistance(double reachDistance) {
        this.reachDistance = Math.max(1.0, Math.min(8.0, reachDistance));
    }

    public double scanTimeBudgetMs() {
        return scanTimeBudgetMs;
    }

    public void setScanTimeBudgetMs(double scanTimeBudgetMs) {
        this.scanTimeBudgetMs = Math.max(0.5, Math.min(20.0, scanTimeBudgetMs));
    }

    public int multiPlaceBatchSize() {
        return multiPlaceBatchSize;
    }

    public void setMultiPlaceBatchSize(int multiPlaceBatchSize) {
        this.multiPlaceBatchSize = Math.max(1, Math.min(PrinterConstants.MAX_BATCH_SIZE, multiPlaceBatchSize));
    }

    public int placeCooldownTicks() {
        return placeCooldownTicks;
    }

    public void setPlaceCooldownTicks(int placeCooldownTicks) {
        this.placeCooldownTicks = Math.max(0, Math.min(1200, placeCooldownTicks));
    }

    public boolean respectRenderLayer() {
        return respectRenderLayer;
    }

    public void setRespectRenderLayer(boolean respectRenderLayer) {
        this.respectRenderLayer = respectRenderLayer;
    }

    public boolean optimisticBlockPlacement() {
        return optimisticBlockPlacement;
    }

    public void setOptimisticBlockPlacement(boolean optimisticBlockPlacement) {
        this.optimisticBlockPlacement = optimisticBlockPlacement;
    }

    public boolean easyPlaceUseServerProtocol() {
        return easyPlaceUseServerProtocol;
    }

    public void setEasyPlaceUseServerProtocol(boolean easyPlaceUseServerProtocol) {
        this.easyPlaceUseServerProtocol = easyPlaceUseServerProtocol;
    }

    public boolean ctrlMiddleClickPlayerHead() {
        return ctrlMiddleClickPlayerHead;
    }

    public void setCtrlMiddleClickPlayerHead(boolean ctrlMiddleClickPlayerHead) {
        this.ctrlMiddleClickPlayerHead = ctrlMiddleClickPlayerHead;
    }

    public int toolMinRemainingDurability() {
        return toolMinRemainingDurability;
    }

    public void setToolMinRemainingDurability(int toolMinRemainingDurability) {
        this.toolMinRemainingDurability = Math.max(0, toolMinRemainingDurability);
    }

    public boolean idleMergePartialStacks() {
        return idleMergePartialStacks;
    }

    public void setIdleMergePartialStacks(boolean idleMergePartialStacks) {
        this.idleMergePartialStacks = idleMergePartialStacks;
    }

    public boolean floatingCandlesEnabled() {
        return floatingCandlesEnabled;
    }

    public void setFloatingCandlesEnabled(boolean floatingCandlesEnabled) {
        this.floatingCandlesEnabled = floatingCandlesEnabled;
    }

    public String floatingCandleTempBlockId() {
        return floatingCandleTempBlockId;
    }

    public void setFloatingCandleTempBlockId(String floatingCandleTempBlockId) {
        this.floatingCandleTempBlockId = floatingCandleTempBlockId == null || floatingCandleTempBlockId.isEmpty()
                ? "minecraft:slime_block"
                : floatingCandleTempBlockId;
    }

    public FloatingCandleScanScope floatingCandleScanScope() {
        return floatingCandleScanScope;
    }

    public void setFloatingCandleScanScope(FloatingCandleScanScope scope) {
        this.floatingCandleScanScope = scope == null ? FloatingCandleScanScope.ENTIRE_SCHEMATIC : scope;
    }

    public boolean emptyShulkerBoxOnly() {
        return emptyShulkerBoxOnly;
    }

    public void setEmptyShulkerBoxOnly(boolean emptyShulkerBoxOnly) {
        this.emptyShulkerBoxOnly = emptyShulkerBoxOnly;
    }

    public boolean placeWaterWithBucket() {
        return placeWaterWithBucket;
    }

    public void setPlaceWaterWithBucket(boolean placeWaterWithBucket) {
        this.placeWaterWithBucket = placeWaterWithBucket;
    }

    public boolean placeLavaWithBucket() {
        return placeLavaWithBucket;
    }

    public void setPlaceLavaWithBucket(boolean placeLavaWithBucket) {
        this.placeLavaWithBucket = placeLavaWithBucket;
    }

    public boolean placeWaterWithIce() {
        return placeWaterWithIce;
    }

    public void setPlaceWaterWithIce(boolean placeWaterWithIce) {
        this.placeWaterWithIce = placeWaterWithIce;
    }

    public boolean placeWaterWithIceEdgeOnly() {
        return placeWaterWithIceEdgeOnly;
    }

    public void setPlaceWaterWithIceEdgeOnly(boolean placeWaterWithIceEdgeOnly) {
        this.placeWaterWithIceEdgeOnly = placeWaterWithIceEdgeOnly;
    }

    public boolean copySignText() {
        return copySignText;
    }

    public void setCopySignText(boolean copySignText) {
        this.copySignText = copySignText;
    }

    public boolean printGravityBlockCheck() {
        return printGravityBlockCheck;
    }

    public void setPrintGravityBlockCheck(boolean printGravityBlockCheck) {
        this.printGravityBlockCheck = printGravityBlockCheck;
    }

    public boolean preventIntentionalGameDesign() {
        return preventIntentionalGameDesign;
    }

    public void setPreventIntentionalGameDesign(boolean preventIntentionalGameDesign) {
        this.preventIntentionalGameDesign = preventIntentionalGameDesign;
    }

    public boolean cauldronFill() {
        return cauldronFill;
    }

    public void setCauldronFill(boolean cauldronFill) {
        this.cauldronFill = cauldronFill;
    }

    public boolean autoLightNetherPortal() {
        return autoLightNetherPortal;
    }

    public void setAutoLightNetherPortal(boolean autoLightNetherPortal) {
        this.autoLightNetherPortal = autoLightNetherPortal;
    }

    public boolean autoIgnite() {
        return autoIgnite;
    }

    public void setAutoIgnite(boolean autoIgnite) {
        this.autoIgnite = autoIgnite;
    }

    public boolean autoStripLogs() {
        return autoStripLogs;
    }

    public void setAutoStripLogs(boolean autoStripLogs) {
        this.autoStripLogs = autoStripLogs;
    }

    public boolean autoPathShovelTop() {
        return autoPathShovelTop;
    }

    public void setAutoPathShovelTop(boolean autoPathShovelTop) {
        this.autoPathShovelTop = autoPathShovelTop;
    }

    public boolean autoTillFarmland() {
        return autoTillFarmland;
    }

    public void setAutoTillFarmland(boolean autoTillFarmland) {
        this.autoTillFarmland = autoTillFarmland;
    }

    public boolean autoCarvePumpkin() {
        return autoCarvePumpkin;
    }

    public void setAutoCarvePumpkin(boolean autoCarvePumpkin) {
        this.autoCarvePumpkin = autoCarvePumpkin;
    }

    public boolean autoBonemealCrops() {
        return autoBonemealCrops;
    }

    public void setAutoBonemealCrops(boolean autoBonemealCrops) {
        this.autoBonemealCrops = autoBonemealCrops;
    }

    public boolean autoChargeRespawnAnchor() {
        return autoChargeRespawnAnchor;
    }

    public void setAutoChargeRespawnAnchor(boolean autoChargeRespawnAnchor) {
        this.autoChargeRespawnAnchor = autoChargeRespawnAnchor;
    }

    public boolean autoPotPlants() {
        return autoPotPlants;
    }

    public void setAutoPotPlants(boolean autoPotPlants) {
        this.autoPotPlants = autoPotPlants;
    }

    public boolean interactRepeater() {
        return interactRepeater;
    }

    public void setInteractRepeater(boolean interactRepeater) {
        this.interactRepeater = interactRepeater;
    }

    public boolean interactComparator() {
        return interactComparator;
    }

    public void setInteractComparator(boolean interactComparator) {
        this.interactComparator = interactComparator;
    }

    public boolean interactNoteBlock() {
        return interactNoteBlock;
    }

    public void setInteractNoteBlock(boolean interactNoteBlock) {
        this.interactNoteBlock = interactNoteBlock;
    }

    public boolean interactDaylightDetector() {
        return interactDaylightDetector;
    }

    public void setInteractDaylightDetector(boolean interactDaylightDetector) {
        this.interactDaylightDetector = interactDaylightDetector;
    }

    public boolean interactOpenables() {
        return interactOpenables;
    }

    public void setInteractOpenables(boolean interactOpenables) {
        this.interactOpenables = interactOpenables;
    }

    public boolean interactExtinguishCandle() {
        return interactExtinguishCandle;
    }

    public void setInteractExtinguishCandle(boolean interactExtinguishCandle) {
        this.interactExtinguishCandle = interactExtinguishCandle;
    }

    public boolean interactComposter() {
        return interactComposter;
    }

    public void setInteractComposter(boolean interactComposter) {
        this.interactComposter = interactComposter;
    }

    public boolean interactDeadCoralWithLive() {
        return interactDeadCoralWithLive;
    }

    public void setInteractDeadCoralWithLive(boolean interactDeadCoralWithLive) {
        this.interactDeadCoralWithLive = interactDeadCoralWithLive;
    }

    public boolean hasAnyOptionalAutoInteractEnabled() {
        return cauldronFill
                || autoLightNetherPortal
                || autoIgnite
                || autoStripLogs
                || autoPathShovelTop
                || autoTillFarmland
                || autoCarvePumpkin
                || autoBonemealCrops
                || autoChargeRespawnAnchor
                || autoPotPlants
                || interactRepeater
                || interactComparator
                || interactNoteBlock
                || interactDaylightDetector
                || interactOpenables
                || interactExtinguishCandle
                || interactComposter;
    }

    public boolean fluidIncludeFlowing() {
        return fluidIncludeFlowing;
    }

    public void setFluidIncludeFlowing(boolean fluidIncludeFlowing) {
        this.fluidIncludeFlowing = fluidIncludeFlowing;
    }

    public List<String> fluidReplacementBlockIds() {
        return fluidReplacementBlockIds;
    }

    public synchronized void setFluidReplacementBlockIds(List<String> ids) {
        this.fluidReplacementBlockIds = ids == null || ids.isEmpty() ? List.of() : List.copyOf(ids);
    }

    public FillSourceMode fillSourceMode() {
        return fillSourceMode;
    }

    public void setFillSourceMode(FillSourceMode fillSourceMode) {
        this.fillSourceMode = fillSourceMode == null ? FillSourceMode.HELD_ITEM : fillSourceMode;
    }

    public List<String> fillBlockIds() {
        return fillBlockIds;
    }

    public synchronized void setFillBlockIds(List<String> ids) {
        this.fillBlockIds = ids == null || ids.isEmpty() ? List.of() : List.copyOf(ids);
    }

    public boolean fillReplaceFluids() {
        return fillReplaceFluids;
    }

    public void setFillReplaceFluids(boolean fillReplaceFluids) {
        this.fillReplaceFluids = fillReplaceFluids;
    }

    public MineFilterMode mineFilterMode() {
        return mineFilterMode;
    }

    public void setMineFilterMode(MineFilterMode mineFilterMode) {
        this.mineFilterMode = mineFilterMode == null ? MineFilterMode.ALL : mineFilterMode;
    }

    public Set<String> mineFilterBlockIds() {
        return mineFilterBlockIds;
    }

    public synchronized void setMineFilterBlockIds(Set<String> ids) {
        this.mineFilterBlockIds = ids == null || ids.isEmpty()
                ? Set.of()
                : java.util.Collections.unmodifiableSet(new LinkedHashSet<>(ids));
    }

    public boolean mineAutoToolSwitch() {
        return mineAutoToolSwitch;
    }

    public void setMineAutoToolSwitch(boolean mineAutoToolSwitch) {
        this.mineAutoToolSwitch = mineAutoToolSwitch;
    }

    public boolean mineAllowNonInstant() {
        return mineAllowNonInstant;
    }

    public void setMineAllowNonInstant(boolean mineAllowNonInstant) {
        this.mineAllowNonInstant = mineAllowNonInstant;
    }

    public boolean mineUseSelection() {
        return mineUseSelection;
    }

    public void setMineUseSelection(boolean mineUseSelection) {
        this.mineUseSelection = mineUseSelection;
    }

    public boolean mineClearKelpMode() {
        return mineClearKelpMode;
    }

    public void setMineClearKelpMode(boolean mineClearKelpMode) {
        this.mineClearKelpMode = mineClearKelpMode;
    }

    public int bedrockMaxConcurrentTargets() {
        return bedrockMaxConcurrentTargets;
    }

    public void setBedrockMaxConcurrentTargets(int bedrockMaxConcurrentTargets) {
        this.bedrockMaxConcurrentTargets = Math.max(1, Math.min(16, bedrockMaxConcurrentTargets));
    }

    public boolean bedrockUseSelection() {
        return bedrockUseSelection;
    }

    public void setBedrockUseSelection(boolean bedrockUseSelection) {
        this.bedrockUseSelection = bedrockUseSelection;
    }

    public boolean bedrockAllowHorizontal() {
        return bedrockAllowHorizontal;
    }

    public void setBedrockAllowHorizontal(boolean bedrockAllowHorizontal) {
        this.bedrockAllowHorizontal = bedrockAllowHorizontal;
    }

    public boolean bedrockAllowDownward() {
        return bedrockAllowDownward;
    }

    public void setBedrockAllowDownward(boolean bedrockAllowDownward) {
        this.bedrockAllowDownward = bedrockAllowDownward;
    }

    public boolean bedrockProtectVoidFloor() {
        return bedrockProtectVoidFloor;
    }

    public void setBedrockProtectVoidFloor(boolean bedrockProtectVoidFloor) {
        this.bedrockProtectVoidFloor = bedrockProtectVoidFloor;
    }

    public List<String> bedrockTempSupportBlockIds() {
        return bedrockTempSupportBlockIds;
    }

    public synchronized void setBedrockTempSupportBlockIds(List<String> ids) {
        this.bedrockTempSupportBlockIds = ids == null || ids.isEmpty() ? List.of() : List.copyOf(ids);
    }

    public boolean bedrockBreakBlocksEnabled() {
        return bedrockBreakBlocksEnabled;
    }

    public void setBedrockBreakBlocksEnabled(boolean bedrockBreakBlocksEnabled) {
        this.bedrockBreakBlocksEnabled = bedrockBreakBlocksEnabled;
    }

    public Set<String> bedrockBreakBlockIds() {
        return bedrockBreakBlockIds;
    }

    public synchronized void setBedrockBreakBlockIds(Set<String> ids) {
        this.bedrockBreakBlockIds = ids == null || ids.isEmpty()
                ? Set.of()
                : java.util.Collections.unmodifiableSet(new LinkedHashSet<>(ids));
    }

    public HudDisplayMode hudDisplayMode() {
        return hudDisplayMode;
    }

    public void setHudDisplayMode(HudDisplayMode hudDisplayMode) {
        this.hudDisplayMode = hudDisplayMode == null ? HudDisplayMode.RUNNING_ONLY : hudDisplayMode;
    }

    public HudPosition hudPosition() {
        return hudPosition;
    }

    public void setHudPosition(HudPosition hudPosition) {
        this.hudPosition = hudPosition == null ? HudPosition.TOP_LEFT : hudPosition;
    }

    public int hudOffsetX() {
        return hudOffsetX;
    }

    public void setHudOffsetX(int hudOffsetX) {
        this.hudOffsetX = Math.max(0, Math.min(2000, hudOffsetX));
    }

    public int hudOffsetY() {
        return hudOffsetY;
    }

    public void setHudOffsetY(int hudOffsetY) {
        this.hudOffsetY = Math.max(0, Math.min(2000, hudOffsetY));
    }

    public boolean hudShowQueueDetails() {
        return hudShowQueueDetails;
    }

    public void setHudShowQueueDetails(boolean hudShowQueueDetails) {
        this.hudShowQueueDetails = hudShowQueueDetails;
    }

    public boolean hudShowServerStatus() {
        return hudShowServerStatus;
    }

    public void setHudShowServerStatus(boolean hudShowServerStatus) {
        this.hudShowServerStatus = hudShowServerStatus;
    }

    public boolean hudDrawBackground() {
        return hudDrawBackground;
    }

    public void setHudDrawBackground(boolean hudDrawBackground) {
        this.hudDrawBackground = hudDrawBackground;
    }

    public boolean missingBlockRecordEnabled() {
        return missingBlockRecordEnabled;
    }

    public void setMissingBlockRecordEnabled(boolean missingBlockRecordEnabled) {
        this.missingBlockRecordEnabled = missingBlockRecordEnabled;
    }

    public int missingBlockHudMaxLines() {
        return missingBlockHudMaxLines;
    }

    public void setMissingBlockHudMaxLines(int missingBlockHudMaxLines) {
        this.missingBlockHudMaxLines = Math.max(1, Math.min(50, missingBlockHudMaxLines));
    }

    public double missingBlockHudScale() {
        return missingBlockHudScale;
    }

    public void setMissingBlockHudScale(double missingBlockHudScale) {
        this.missingBlockHudScale = Math.max(0.25, Math.min(2.0, missingBlockHudScale));
    }

    public int missingBlockHudOffsetX() {
        return missingBlockHudOffsetX;
    }

    public void setMissingBlockHudOffsetX(int missingBlockHudOffsetX) {
        this.missingBlockHudOffsetX = Math.max(0, Math.min(2000, missingBlockHudOffsetX));
    }

    public int missingBlockHudOffsetY() {
        return missingBlockHudOffsetY;
    }

    public void setMissingBlockHudOffsetY(int missingBlockHudOffsetY) {
        this.missingBlockHudOffsetY = Math.max(0, Math.min(2000, missingBlockHudOffsetY));
    }
}
