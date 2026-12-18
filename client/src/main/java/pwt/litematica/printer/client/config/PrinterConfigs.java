package pwt.litematica.printer.client.config;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import fi.dy.masa.malilib.config.ConfigUtils;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.config.IConfigHandler;
import fi.dy.masa.malilib.config.IConfigNotifiable;
import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigBooleanHotkeyed;
import fi.dy.masa.malilib.config.options.ConfigDouble;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.config.options.ConfigInteger;
import fi.dy.masa.malilib.config.options.ConfigOptionList;
import fi.dy.masa.malilib.config.options.ConfigString;
import fi.dy.masa.malilib.config.options.ConfigStringList;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.IHotkeyCallback;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import fi.dy.masa.malilib.hotkeys.KeybindSettings;
import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.StringUtils;
import fi.dy.masa.malilib.util.data.json.JsonUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import pwt.litematica.printer.client.gui.BlockItemSelectorScreen;
import pwt.litematica.printer.client.gui.PrinterConfigGui;
import pwt.litematica.printer.client.mode.PrinterModeController;
import pwt.litematica.printer.client.mode.print.FloatingCandlePlanner;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.queue.InFlightRequestRing;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.BedrockBreakBlockRules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * MaLiLib configuration definitions, JSON persistence, callbacks, and hotkey bindings
 * for PWT Litematica Printer.
 */
public final class PrinterConfigs implements IConfigHandler {
    private static final String CONFIG_FILE_NAME = PrinterConstants.MOD_ID + ".json";
    private static final PrinterConfigs INSTANCE = new PrinterConfigs();

    // ==================== Core ====================
    public static final ConfigBooleanHotkeyed CORE_ENABLED = boolHotkey(
            "enabled",
            false,
            "CAPS_LOCK",
            KeybindSettings.PRESS_ALLOWEXTRA,
            "enabled"
    );
    public static final ConfigBoolean AUTO_DISABLE_PRINTER = bool("autoDisablePrinter", true, "auto_disable_printer");
    public static final ConfigOptionList ACTIVE_MODE = optionList("activeMode", PrinterOptionEntries.ModeEntry.PRINT, "active_mode");
    public static final ConfigDouble REACH_DISTANCE = dbl("reachDistance", 4.5, 1.0, 8.0, "reach_distance");
    public static final ConfigDouble SCAN_TIME_BUDGET_MS = dbl("scanTimeBudgetMs", 2.5, 0.5, 20.0, "scan_time_budget_ms");
    public static final ConfigInteger MULTI_PLACE_BATCH_SIZE = integer("multiPlaceBatchSize", 32, 1, PrinterConstants.MAX_BATCH_SIZE, "multi_place_batch_size");
    public static final ConfigInteger PLACE_COOLDOWN_TICKS = integer("placeCooldownTicks", 5, 0, 1200, "place_cooldown_ticks");
    public static final ConfigBoolean RESPECT_RENDER_LAYER = bool("respectRenderLayer", true, "respect_render_layer");
    public static final ConfigBoolean OPTIMISTIC_BLOCK_PLACEMENT = bool(
            "optimisticBlockPlacement",
            false,
            "optimistic_block_placement"
    );
    public static final ConfigBoolean EASY_PLACE_USE_SERVER_PROTOCOL = bool(
            "easyPlaceUseServerProtocol",
            false,
            "easy_place_use_server_protocol"
    );
    public static final ConfigBoolean CTRL_MIDDLE_CLICK_PLAYER_HEAD = bool(
            "ctrlMiddleClickPlayerHead",
            true,
            "ctrl_middle_click_player_head"
    );
    public static final ConfigInteger TOOL_MIN_REMAINING_DURABILITY = integer("toolMinRemainingDurability", 10, 0, 1000, "tool_min_remaining_durability");

    public static final ImmutableList<IConfigBase> CORE_OPTIONS = ImmutableList.of(
            CORE_ENABLED,
            AUTO_DISABLE_PRINTER,
            ACTIVE_MODE,
            REACH_DISTANCE,
            SCAN_TIME_BUDGET_MS,
            MULTI_PLACE_BATCH_SIZE,
            PLACE_COOLDOWN_TICKS,
            RESPECT_RENDER_LAYER,
            OPTIMISTIC_BLOCK_PLACEMENT,
            EASY_PLACE_USE_SERVER_PROTOCOL,
            CTRL_MIDDLE_CLICK_PLAYER_HEAD,
            TOOL_MIN_REMAINING_DURABILITY
    );

    // ==================== Queue & Slots ====================
    public static final ConfigInteger MAX_IN_FLIGHT_REQUESTS = integer(
            "maxInFlightRequests",
            InFlightRequestRing.DEFAULT_CAPACITY,
            InFlightRequestRing.MIN_CAPACITY,
            InFlightRequestRing.MAX_CAPACITY,
            "max_in_flight_requests"
    );
    public static final ConfigInteger PRINTER_HOTBAR_SLOT = integer("printerHotbarSlot", 1, 1, 9, "printer_hotbar_slot");
    public static final ConfigInteger TOOL_HOTBAR_SLOT = integer("toolHotbarSlot", 1, 1, 9, "tool_hotbar_slot");
    public static final ConfigOptionList SCHEDULE_MODE = optionList("scheduleMode", PrinterOptionEntries.ScheduleModeEntry.SWAP, "schedule_mode");
    public static final ConfigBoolean ENABLE_ITEM_SLOT_CACHE = bool("enableItemSlotCache", true, "enable_item_slot_cache");
    public static final ConfigBoolean RETURN_HELD_ITEM_ON_DISABLE = bool("returnHeldItemOnDisable", false, "return_held_item_on_disable");
    public static final ConfigBoolean REFRESH_INVENTORY_ON_DISABLE = bool("refreshInventoryOnDisable", true, "refresh_inventory_on_disable");
    public static final ConfigBoolean IDLE_MERGE_PARTIAL_STACKS = bool("idleMergePartialStacks", false, "idle_merge_partial_stacks");

    public static final ImmutableList<IConfigBase> QUEUE_OPTIONS = ImmutableList.of(
            MAX_IN_FLIGHT_REQUESTS,
            PRINTER_HOTBAR_SLOT,
            TOOL_HOTBAR_SLOT,
            SCHEDULE_MODE,
            ENABLE_ITEM_SLOT_CACHE,
            RETURN_HELD_ITEM_ON_DISABLE,
            REFRESH_INVENTORY_ON_DISABLE,
            IDLE_MERGE_PARTIAL_STACKS
    );

    // ==================== Print & Special Placement ====================
    public static final ConfigBoolean FLOATING_CANDLES_ENABLED = bool("floatingCandlesEnabled", false, "floating_candles_enabled");
    public static final ConfigString FLOATING_CANDLE_TEMP_BLOCK = str("floatingCandleTempBlock", "minecraft:slime_block", "floating_candle_temp_block");
    public static final ConfigOptionList FLOATING_CANDLE_SCAN_SCOPE = optionList("floatingCandleScanScope", PrinterOptionEntries.FloatingCandleScopeEntry.ENTIRE_SCHEMATIC, "floating_candle_scan_scope");
    public static final ConfigBoolean EMPTY_SHULKER_BOX_ONLY = bool("emptyShulkerBoxOnly", true, "empty_shulker_box_only");
    public static final ConfigBoolean PLACE_WATER_WITH_BUCKET = bool("placeWaterWithBucket", false, "place_water_with_bucket");
    public static final ConfigBoolean PLACE_LAVA_WITH_BUCKET = bool("placeLavaWithBucket", false, "place_lava_with_bucket");
    public static final ConfigBoolean PLACE_WATER_WITH_ICE = bool("placeWaterWithIce", false, "place_water_with_ice");
    public static final ConfigBoolean PLACE_WATER_WITH_ICE_EDGE_ONLY = bool("placeWaterWithIceEdgeOnly", false, "place_water_with_ice_edge_only");
    public static final ConfigBoolean COPY_SIGN_TEXT = bool("copySignText", false, "copy_sign_text");
    public static final ConfigBoolean PRINT_GRAVITY_BLOCK_CHECK = bool("printGravityBlockCheck", true, "print_gravity_block_check");
    public static final ConfigBoolean PREVENT_INTENTIONAL_GAME_DESIGN = bool("preventIntentionalGameDesign", true, "prevent_intentional_game_design");

    public static final ImmutableList<IConfigBase> PRINT_SPECIAL_OPTIONS = ImmutableList.of(
            FLOATING_CANDLES_ENABLED,
            FLOATING_CANDLE_TEMP_BLOCK,
            FLOATING_CANDLE_SCAN_SCOPE,
            EMPTY_SHULKER_BOX_ONLY,
            PLACE_WATER_WITH_BUCKET,
            PLACE_LAVA_WITH_BUCKET,
            PLACE_WATER_WITH_ICE,
            PLACE_WATER_WITH_ICE_EDGE_ONLY,
            COPY_SIGN_TEXT,
            PRINT_GRAVITY_BLOCK_CHECK,
            PREVENT_INTENTIONAL_GAME_DESIGN
    );

    // ==================== Automated Interactions (All Default False) ====================
    public static final ConfigBoolean CAULDRON_FILL = bool("cauldronFill", false, "cauldron_fill");
    public static final ConfigBoolean AUTO_LIGHT_NETHER_PORTAL = bool("autoLightNetherPortal", false, "auto_light_nether_portal");
    public static final ConfigBoolean AUTO_IGNITE = bool("autoIgnite", false, "auto_ignite");
    public static final ConfigBoolean AUTO_STRIP_LOGS = bool("autoStripLogs", false, "auto_strip_logs");
    public static final ConfigBoolean AUTO_PATH_SHOVEL_TOP = bool("autoPathShovelTop", false, "auto_path_shovel_top");
    public static final ConfigBoolean AUTO_TILL_FARMLAND = bool("autoTillFarmland", false, "auto_till_farmland");
    public static final ConfigBoolean AUTO_CARVE_PUMPKIN = bool("autoCarvePumpkin", false, "auto_carve_pumpkin");
    public static final ConfigBoolean AUTO_BONEMEAL_CROPS = bool("autoBonemealCrops", false, "auto_bonemeal_crops");
    public static final ConfigBoolean AUTO_CHARGE_RESPAWN_ANCHOR = bool("autoChargeRespawnAnchor", false, "auto_charge_respawn_anchor");
    public static final ConfigBoolean AUTO_POT_PLANTS = bool("autoPotPlants", false, "auto_pot_plants");
    public static final ConfigBoolean INTERACT_REPEATER = bool("interactRepeater", false, "interact_repeater");
    public static final ConfigBoolean INTERACT_COMPARATOR = bool("interactComparator", false, "interact_comparator");
    public static final ConfigBoolean INTERACT_NOTE_BLOCK = bool("interactNoteBlock", false, "interact_note_block");
    public static final ConfigBoolean INTERACT_DAYLIGHT_DETECTOR = bool("interactDaylightDetector", false, "interact_daylight_detector");
    public static final ConfigBoolean INTERACT_OPENABLES = bool("interactOpenables", false, "interact_openables");
    public static final ConfigBoolean INTERACT_EXTINGUISH_CANDLE = bool("interactExtinguishCandle", false, "interact_extinguish_candle");
    public static final ConfigBoolean INTERACT_COMPOSTER = bool("interactComposter", false, "interact_composter");
    public static final ConfigBoolean INTERACT_DEAD_CORAL_WITH_LIVE = bool("interactDeadCoralWithLive", false, "interact_dead_coral_with_live");

    public static final ImmutableList<IConfigBase> AUTO_INTERACT_OPTIONS = ImmutableList.of(
            CAULDRON_FILL,
            AUTO_LIGHT_NETHER_PORTAL,
            AUTO_IGNITE,
            AUTO_STRIP_LOGS,
            AUTO_PATH_SHOVEL_TOP,
            AUTO_TILL_FARMLAND,
            AUTO_CARVE_PUMPKIN,
            AUTO_BONEMEAL_CROPS,
            AUTO_CHARGE_RESPAWN_ANCHOR,
            AUTO_POT_PLANTS,
            INTERACT_REPEATER,
            INTERACT_COMPARATOR,
            INTERACT_NOTE_BLOCK,
            INTERACT_DAYLIGHT_DETECTOR,
            INTERACT_OPENABLES,
            INTERACT_EXTINGUISH_CANDLE,
            INTERACT_COMPOSTER,
            INTERACT_DEAD_CORAL_WITH_LIVE
    );

    // ==================== Mode-Specific ====================
    public static final ConfigBooleanHotkeyed FLUID_INCLUDE_FLOWING = boolHotkey(
            "fluidIncludeFlowing",
            false,
            "",
            "fluid_include_flowing"
    );
    public static final ConfigStringList FLUID_REPLACEMENT_BLOCKS = strList("fluidReplacementBlocks", ImmutableList.of(
            "minecraft:sand"
    ), "fluid_replacement_blocks");
    public static final ConfigOptionList FILL_SOURCE_MODE = optionList("fillSourceMode", PrinterOptionEntries.FillSourceEntry.HELD_ITEM, "fill_source_mode");
    public static final ConfigStringList FILL_BLOCKS = strList("fillBlocks", ImmutableList.of(), "fill_blocks");
    public static final ConfigBoolean FILL_REPLACE_FLUIDS = bool("fillReplaceFluids", true, "fill_replace_fluids");
    public static final ConfigOptionList MINE_FILTER_MODE = optionList("mineFilterMode", PrinterOptionEntries.MineFilterEntry.ALL, "mine_filter_mode");
    public static final ConfigStringList MINE_FILTER_BLOCKS = strList("mineFilterBlocks", ImmutableList.of(), "mine_filter_blocks");
    public static final ConfigBoolean MINE_AUTO_TOOL_SWITCH = bool("mineAutoToolSwitch", true, "mine_auto_tool_switch");
    public static final ConfigBoolean MINE_ALLOW_NON_INSTANT = bool("mineAllowNonInstant", true, "mine_allow_non_instant");
    public static final ConfigBoolean MINE_USE_SELECTION = bool("mineUseSelection", true, "mine_use_selection");
    public static final ConfigBoolean MINE_CLEAR_KELP_MODE = bool("mineClearKelpMode", false, "mine_clear_kelp_mode");
    public static final ConfigInteger BEDROCK_MAX_CONCURRENT_TARGETS = integer("bedrockMaxConcurrentTargets", 4, 1, 16, "bedrock_max_concurrent_targets");
    public static final ConfigBoolean BEDROCK_USE_SELECTION = bool("bedrockUseSelection", true, "bedrock_use_selection");
    public static final ConfigBoolean BEDROCK_ALLOW_HORIZONTAL = bool("bedrockAllowHorizontal", true, "bedrock_allow_horizontal");
    public static final ConfigBoolean BEDROCK_ALLOW_DOWNWARD = bool("bedrockAllowDownward", true, "bedrock_allow_downward");
    public static final ConfigBoolean BEDROCK_PROTECT_VOID_FLOOR = bool("bedrockProtectVoidFloor", true, "bedrock_protect_void_floor");
    public static final ConfigStringList BEDROCK_TEMP_SUPPORT_BLOCKS = strList("bedrockTempSupportBlocks", ImmutableList.of("minecraft:slime_block"), "bedrock_temp_support_blocks");
    public static final ConfigBoolean BEDROCK_BREAK_BLOCKS_ENABLED = bool("bedrockBreakBlocksEnabled", false, "bedrock_break_blocks_enabled");
    public static final ConfigStringList BEDROCK_BREAK_BLOCKS = strList("bedrockBreakBlocks", ImmutableList.of(), "bedrock_break_blocks");

    public static final ImmutableList<IConfigBase> MODE_OPTIONS = ImmutableList.of(
            FLUID_INCLUDE_FLOWING,
            FLUID_REPLACEMENT_BLOCKS,
            FILL_SOURCE_MODE,
            FILL_BLOCKS,
            FILL_REPLACE_FLUIDS,
            MINE_FILTER_MODE,
            MINE_FILTER_BLOCKS,
            MINE_AUTO_TOOL_SWITCH,
            MINE_ALLOW_NON_INSTANT,
            MINE_USE_SELECTION,
            MINE_CLEAR_KELP_MODE,
            BEDROCK_MAX_CONCURRENT_TARGETS,
            BEDROCK_USE_SELECTION,
            BEDROCK_ALLOW_HORIZONTAL,
            BEDROCK_ALLOW_DOWNWARD,
            BEDROCK_PROTECT_VOID_FLOOR,
            BEDROCK_TEMP_SUPPORT_BLOCKS,
            BEDROCK_BREAK_BLOCKS_ENABLED,
            BEDROCK_BREAK_BLOCKS
    );

    // ==================== HUD ====================
    public static final ConfigOptionList HUD_DISPLAY_MODE = optionList(
            "hudDisplayMode",
            PrinterOptionEntries.HudDisplayModeEntry.RUNNING_ONLY,
            "hud_display_mode"
    );
    public static final ConfigOptionList HUD_POSITION = optionList("hudPosition", PrinterOptionEntries.HudPositionEntry.TOP_LEFT, "hud_position");
    public static final ConfigInteger HUD_OFFSET_X = integer("hudOffsetX", 6, 0, 2000, "hud_offset_x");
    public static final ConfigInteger HUD_OFFSET_Y = integer("hudOffsetY", 6, 0, 2000, "hud_offset_y");
    public static final ConfigBoolean HUD_SHOW_QUEUE_DETAILS = bool("hudShowQueueDetails", true, "hud_show_queue_details");
    public static final ConfigBoolean HUD_SHOW_SERVER_STATUS = bool("hudShowServerStatus", true, "hud_show_server_status");
    public static final ConfigBoolean HUD_DRAW_BACKGROUND = bool("hudDrawBackground", true, "hud_draw_background");
    public static final ConfigBoolean MISSING_BLOCK_RECORD_ENABLED = bool("missingBlockRecordEnabled", true, "missing_block_record_enabled");
    public static final ConfigInteger MISSING_BLOCK_HUD_MAX_LINES = integer("missingBlockHudMaxLines", 15, 1, 50, "missing_block_hud_max_lines");
    public static final ConfigDouble MISSING_BLOCK_HUD_SCALE = dbl("missingBlockHudScale", 1.0, 0.25, 2.0, "missing_block_hud_scale");
    public static final ConfigInteger MISSING_BLOCK_HUD_OFFSET_X = integer("missingBlockHudOffsetX", 6, 0, 2000, "missing_block_hud_offset_x");
    public static final ConfigInteger MISSING_BLOCK_HUD_OFFSET_Y = integer("missingBlockHudOffsetY", 6, 0, 2000, "missing_block_hud_offset_y");

    public static final ImmutableList<IConfigBase> HUD_OPTIONS = ImmutableList.of(
            HUD_DISPLAY_MODE,
            HUD_POSITION,
            HUD_OFFSET_X,
            HUD_OFFSET_Y,
            HUD_SHOW_QUEUE_DETAILS,
            HUD_SHOW_SERVER_STATUS,
            HUD_DRAW_BACKGROUND,
            MISSING_BLOCK_RECORD_ENABLED,
            MISSING_BLOCK_HUD_MAX_LINES,
            MISSING_BLOCK_HUD_SCALE,
            MISSING_BLOCK_HUD_OFFSET_X,
            MISSING_BLOCK_HUD_OFFSET_Y
    );

    // ==================== Hotkeys ====================
    public static final ConfigHotkey OPEN_CONFIG_GUI = hotkey("openConfigGui", "Z,Y", "open_config_gui");
    public static final ConfigHotkey CLOSE_ALL_MODES = hotkey("closeAllModes", "", "close_all_modes");
    public static final ConfigHotkey CYCLE_MODE = hotkey("cycleMode", "", "cycle_mode");
    public static final ConfigHotkey CLEAR_MISSING_BLOCKS = hotkey("clearMissingBlocks", "", "clear_missing_blocks");
    public static final ConfigHotkey OPEN_FLOATING_CANDLE_SELECTOR = hotkey("openFloatingCandleSelector", "", "open_floating_candle_selector");
    public static final ConfigHotkey OPEN_FLUID_LIST_SELECTOR = hotkey("openFluidListSelector", "", "open_fluid_list_selector");
    public static final ConfigHotkey OPEN_FILL_LIST_SELECTOR = hotkey("openFillListSelector", "", "open_fill_list_selector");
    public static final ConfigHotkey OPEN_MINE_LIST_SELECTOR = hotkey("openMineListSelector", "", "open_mine_list_selector");
    public static final ConfigHotkey OPEN_BEDROCK_SUPPORT_LIST_SELECTOR = hotkey("openBedrockSupportListSelector", "", "open_bedrock_support_list_selector");
    public static final ConfigHotkey OPEN_BEDROCK_BREAK_LIST_SELECTOR = hotkey("openBedrockBreakListSelector", "", "open_bedrock_break_list_selector");

    private static final ImmutableList<IHotkey> HOTKEY_LIST = ImmutableList.of(
            OPEN_CONFIG_GUI,
            CLOSE_ALL_MODES,
            CYCLE_MODE,
            CLEAR_MISSING_BLOCKS,
            OPEN_FLOATING_CANDLE_SELECTOR,
            OPEN_FLUID_LIST_SELECTOR,
            OPEN_FILL_LIST_SELECTOR,
            OPEN_MINE_LIST_SELECTOR,
            OPEN_BEDROCK_SUPPORT_LIST_SELECTOR,
            OPEN_BEDROCK_BREAK_LIST_SELECTOR
    );

    public static final ImmutableList<IConfigBase> HOTKEY_OPTIONS = ImmutableList.copyOf(HOTKEY_LIST);

    public static final ImmutableList<IHotkey> ALL_HOTKEYS = ImmutableList.of(
            CORE_ENABLED,
            FLUID_INCLUDE_FLOWING,
            OPEN_CONFIG_GUI,
            CLOSE_ALL_MODES,
            CYCLE_MODE,
            CLEAR_MISSING_BLOCKS,
            OPEN_FLOATING_CANDLE_SELECTOR,
            OPEN_FLUID_LIST_SELECTOR,
            OPEN_FILL_LIST_SELECTOR,
            OPEN_MINE_LIST_SELECTOR,
            OPEN_BEDROCK_SUPPORT_LIST_SELECTOR,
            OPEN_BEDROCK_BREAK_LIST_SELECTOR
    );

    private volatile boolean syncingFromController;
    private boolean callbacksAttached;
    private boolean sanitizingBedrockLists;

    private PrinterConfigs() {
    }

    public static PrinterConfigs getInstance() {
        return INSTANCE;
    }

    public static List<IConfigBase> getOptionsForTab(PrinterConfigTab tab) {
        return switch (tab) {
            case CORE -> CORE_OPTIONS;
            case QUEUE_AND_SLOTS -> QUEUE_OPTIONS;
            case PRINT_AND_SPECIAL -> PRINT_SPECIAL_OPTIONS;
            case AUTO_INTERACT -> AUTO_INTERACT_OPTIONS;
            case MODES -> MODE_OPTIONS;
            case HUD -> HUD_OPTIONS;
            case HOTKEYS -> HOTKEY_OPTIONS;
        };
    }

    @Override
    public void load() {
        Path configFile = FileUtils.getConfigDirectory().resolve(CONFIG_FILE_NAME);
        if (Files.isRegularFile(configFile)) {
            JsonElement rootElem = JsonUtils.parseJsonFile(configFile);
            if (rootElem != null && rootElem.isJsonObject()) {
                JsonObject root = rootElem.getAsJsonObject();
                ConfigUtils.readConfigBase(root, "Core", CORE_OPTIONS);
                ConfigUtils.readConfigBase(root, "QueueAndSlots", QUEUE_OPTIONS);
                if (root.has("QueueAndSlots") && root.get("QueueAndSlots").isJsonObject()) {
                    JsonObject queueObj = root.getAsJsonObject("QueueAndSlots");
                    if (!queueObj.has("toolHotbarSlot")) {
                        if (queueObj.has("mineHotbarSlot") && queueObj.get("mineHotbarSlot").isJsonPrimitive()) {
                            TOOL_HOTBAR_SLOT.setValueFromJsonElement(queueObj.get("mineHotbarSlot"));
                        } else if (queueObj.has("bedrockHotbarSlot") && queueObj.get("bedrockHotbarSlot").isJsonPrimitive()) {
                            TOOL_HOTBAR_SLOT.setValueFromJsonElement(queueObj.get("bedrockHotbarSlot"));
                        }
                    }
                }
                ConfigUtils.readConfigBase(root, "PrintAndSpecial", PRINT_SPECIAL_OPTIONS);
                ConfigUtils.readConfigBase(root, "AutoInteract", AUTO_INTERACT_OPTIONS);
                ConfigUtils.readConfigBase(root, "Modes", MODE_OPTIONS);
                if (root.has("Modes") && root.get("Modes").isJsonObject()) {
                    JsonObject modesObj = root.getAsJsonObject("Modes");
                    if (!modesObj.has("bedrockTempSupportBlocks")
                            && modesObj.has("bedrockTempSupportBlock")
                            && modesObj.get("bedrockTempSupportBlock").isJsonPrimitive()) {
                        String legacy = modesObj.get("bedrockTempSupportBlock").getAsString();
                        if (legacy != null && !legacy.isBlank()) {
                            BEDROCK_TEMP_SUPPORT_BLOCKS.setStrings(List.of(legacy.trim()));
                        }
                    }
                }
                ConfigUtils.readConfigBase(root, "Hud", HUD_OPTIONS);
                if (root.has("Hud") && root.get("Hud").isJsonObject()) {
                    JsonObject hudObj = root.getAsJsonObject("Hud");
                    if (!hudObj.has("hudDisplayMode")
                            && hudObj.has("hudEnabled")
                            && hudObj.get("hudEnabled").isJsonPrimitive()
                            && !hudObj.get("hudEnabled").getAsBoolean()) {
                        HUD_DISPLAY_MODE.setOptionListValue(PrinterOptionEntries.HudDisplayModeEntry.OFF);
                    }
                }
                ConfigUtils.readHotkeys(root, "Hotkeys", HOTKEY_LIST);
            }
        }
        // Always start disabled at game launch until player explicitly enables in a verified server.
        syncEnabledFromController(false);
        syncAllToRuntime();
    }

    @Override
    public void save() {
        Path configDir = FileUtils.getConfigDirectory();
        FileUtils.createDirectoriesIfMissing(configDir);
        Path configFile = configDir.resolve(CONFIG_FILE_NAME);
        JsonObject root = new JsonObject();
        ConfigUtils.writeConfigBase(root, "Core", CORE_OPTIONS);
        ConfigUtils.writeConfigBase(root, "QueueAndSlots", QUEUE_OPTIONS);
        ConfigUtils.writeConfigBase(root, "PrintAndSpecial", PRINT_SPECIAL_OPTIONS);
        ConfigUtils.writeConfigBase(root, "AutoInteract", AUTO_INTERACT_OPTIONS);
        ConfigUtils.writeConfigBase(root, "Modes", MODE_OPTIONS);
        ConfigUtils.writeConfigBase(root, "Hud", HUD_OPTIONS);
        ConfigUtils.writeHotkeys(root, "Hotkeys", HOTKEY_LIST);
        JsonUtils.writeJsonToFile(root, configFile);
    }

    public void attachCallbacks() {
        if (callbacksAttached) {
            return;
        }
        callbacksAttached = true;

        PrinterModeController.get().setEnabledStateListener(this::syncEnabledFromController);

        CORE_ENABLED.setValueChangeCallback(cfg -> {
            if (syncingFromController) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            boolean wantEnable = cfg.getBooleanValue();
            boolean actual = PrinterModeController.get().setEnabled(mc, wantEnable);
            if (actual != wantEnable) {
                syncEnabledFromController(actual);
            }
        });

        ACTIVE_MODE.setValueChangeCallback(cfg -> {
            syncAllToRuntime();
            Minecraft mc = Minecraft.getInstance();
            PrinterModeController.get().setMode(mc, ((PrinterOptionEntries.ModeEntry) cfg.getOptionListValue()).toMode());
        });

        FLOATING_CANDLE_TEMP_BLOCK.setValueChangeCallback(cfg -> {
            syncAllToRuntime();
            warnIfInvalidFloatingCandleTempBlock(cfg.getStringValue());
        });

        for (IConfigBase option : CORE_OPTIONS) {
            if (option != CORE_ENABLED && option != ACTIVE_MODE) {
                attachSyncCallback(option, this::syncAllToRuntime);
            }
        }
        for (IConfigBase option : QUEUE_OPTIONS) {
            attachSyncCallback(option, this::syncAllToRuntime);
        }
        for (IConfigBase option : PRINT_SPECIAL_OPTIONS) {
            if (option != FLOATING_CANDLE_TEMP_BLOCK) {
                attachSyncCallback(option, this::syncAllToRuntime);
            }
        }
        for (IConfigBase option : AUTO_INTERACT_OPTIONS) {
            attachSyncCallback(option, this::syncAllToRuntime);
        }
        for (IConfigBase option : MODE_OPTIONS) {
            attachSyncCallback(option, this::syncAllToRuntime);
        }
        for (IConfigBase option : HUD_OPTIONS) {
            attachSyncCallback(option, this::syncAllToRuntime);
        }

        IHotkeyCallback openGuiCallback = (action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(new PrinterConfigGui());
                return true;
            }
            return false;
        };
        OPEN_CONFIG_GUI.getKeybind().setCallback(openGuiCallback);

        CLOSE_ALL_MODES.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                Minecraft mc = Minecraft.getInstance();
                PrinterModeController.get().setEnabled(mc, false);
                ACTIVE_MODE.setOptionListValue(PrinterOptionEntries.ModeEntry.NONE);
                syncAllToRuntime();
                ClientPlatformAdapter.get().showOverlayMessage(
                        mc,
                        Component.literal(StringUtils.translate("pwt_printer.message.closed_all_modes")),
                        false
                );
                return true;
            }
            return false;
        });

        CYCLE_MODE.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                Minecraft mc = Minecraft.getInstance();
                PrinterMode current = ((PrinterOptionEntries.ModeEntry) ACTIVE_MODE.getOptionListValue()).toMode();
                PrinterMode next = nextCycleMode(current);
                ACTIVE_MODE.setOptionListValue(PrinterOptionEntries.ModeEntry.fromMode(next));
                syncAllToRuntime();
                PrinterModeController.get().setMode(mc, next);
                String modeName = PrinterOptionEntries.ModeEntry.fromMode(next).getDisplayName();
                ClientPlatformAdapter.get().showOverlayMessage(
                        mc,
                        Component.literal(StringUtils.translate("pwt_printer.message.mode_switched", modeName)),
                        false
                );
                return true;
            }
            return false;
        });

        OPEN_FLOATING_CANDLE_SELECTOR.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(BlockItemSelectorScreen.forFloatingCandleTempBlock(null));
                return true;
            }
            return false;
        });

        OPEN_FLUID_LIST_SELECTOR.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(BlockItemSelectorScreen.forStringList(
                        null,
                        "pwt_printer.gui.title.selector.fluid",
                        FLUID_REPLACEMENT_BLOCKS
                ));
                return true;
            }
            return false;
        });

        OPEN_FILL_LIST_SELECTOR.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(BlockItemSelectorScreen.forStringList(
                        null,
                        "pwt_printer.gui.title.selector.fill",
                        FILL_BLOCKS
                ));
                return true;
            }
            return false;
        });

        OPEN_MINE_LIST_SELECTOR.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(BlockItemSelectorScreen.forStringList(
                        null,
                        "pwt_printer.gui.title.selector.mine",
                        MINE_FILTER_BLOCKS
                ));
                return true;
            }
            return false;
        });

        OPEN_BEDROCK_SUPPORT_LIST_SELECTOR.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(BlockItemSelectorScreen.forBedrockTempSupportBlocks(null));
                return true;
            }
            return false;
        });

        OPEN_BEDROCK_BREAK_LIST_SELECTOR.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                GuiBase.openGui(BlockItemSelectorScreen.forBedrockBreakBlocks(null));
                return true;
            }
            return false;
        });

        CLEAR_MISSING_BLOCKS.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                Minecraft mc = Minecraft.getInstance();
                boolean hadAny = MissingBlockTracker.get().clear();
                String msgKey = hadAny
                        ? "pwt_printer.message.missing_blocks_cleared"
                        : "pwt_printer.message.missing_blocks_already_empty";
                ClientPlatformAdapter.get().showOverlayMessage(
                        mc,
                        Component.literal(StringUtils.translate(msgKey)),
                        false
                );
                return true;
            }
            return false;
        });
    }

    public void syncAllToRuntime() {
        PrinterSettings settings = PrinterSettings.get();
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();

        // Core
        settings.setAutoDisablePrinter(AUTO_DISABLE_PRINTER.getBooleanValue());
        settings.setActiveMode(((PrinterOptionEntries.ModeEntry) ACTIVE_MODE.getOptionListValue()).toMode());
        settings.setReachDistance(REACH_DISTANCE.getDoubleValue());
        settings.setScanTimeBudgetMs(SCAN_TIME_BUDGET_MS.getDoubleValue());
        settings.setMultiPlaceBatchSize(MULTI_PLACE_BATCH_SIZE.getIntegerValue());
        settings.setPlaceCooldownTicks(PLACE_COOLDOWN_TICKS.getIntegerValue());
        settings.setRespectRenderLayer(RESPECT_RENDER_LAYER.getBooleanValue());
        settings.setOptimisticBlockPlacement(OPTIMISTIC_BLOCK_PLACEMENT.getBooleanValue());
        settings.setEasyPlaceUseServerProtocol(EASY_PLACE_USE_SERVER_PROTOCOL.getBooleanValue());
        settings.setCtrlMiddleClickPlayerHead(CTRL_MIDDLE_CLICK_PLAYER_HEAD.getBooleanValue());
        settings.setToolMinRemainingDurability(TOOL_MIN_REMAINING_DURABILITY.getIntegerValue());

        // Queue & slots
        engine.setMaxInFlightRequests(MAX_IN_FLIGHT_REQUESTS.getIntegerValue());
        engine.setPrinterHotbarSlot(PRINTER_HOTBAR_SLOT.getIntegerValue() - 1);
        engine.setToolHotbarSlot(TOOL_HOTBAR_SLOT.getIntegerValue() - 1);
        engine.setScheduleMode(((PrinterOptionEntries.ScheduleModeEntry) SCHEDULE_MODE.getOptionListValue()).toScheduleMode());
        engine.setCacheEnabled(ENABLE_ITEM_SLOT_CACHE.getBooleanValue());
        engine.setReturnHeldItemOnDisable(RETURN_HELD_ITEM_ON_DISABLE.getBooleanValue());
        engine.setRefreshInventoryOnDisable(REFRESH_INVENTORY_ON_DISABLE.getBooleanValue());
        settings.setIdleMergePartialStacks(IDLE_MERGE_PARTIAL_STACKS.getBooleanValue());

        // Print & special
        settings.setFloatingCandlesEnabled(FLOATING_CANDLES_ENABLED.getBooleanValue());
        settings.setFloatingCandleTempBlockId(FLOATING_CANDLE_TEMP_BLOCK.getStringValue());
        settings.setFloatingCandleScanScope(((PrinterOptionEntries.FloatingCandleScopeEntry) FLOATING_CANDLE_SCAN_SCOPE.getOptionListValue()).toScope());
        settings.setEmptyShulkerBoxOnly(EMPTY_SHULKER_BOX_ONLY.getBooleanValue());
        settings.setPlaceWaterWithBucket(PLACE_WATER_WITH_BUCKET.getBooleanValue());
        settings.setPlaceLavaWithBucket(PLACE_LAVA_WITH_BUCKET.getBooleanValue());
        settings.setPlaceWaterWithIce(PLACE_WATER_WITH_ICE.getBooleanValue());
        settings.setPlaceWaterWithIceEdgeOnly(PLACE_WATER_WITH_ICE_EDGE_ONLY.getBooleanValue());
        settings.setCopySignText(COPY_SIGN_TEXT.getBooleanValue());
        settings.setPrintGravityBlockCheck(PRINT_GRAVITY_BLOCK_CHECK.getBooleanValue());
        settings.setPreventIntentionalGameDesign(PREVENT_INTENTIONAL_GAME_DESIGN.getBooleanValue());

        // Automated interactions
        settings.setCauldronFill(CAULDRON_FILL.getBooleanValue());
        settings.setAutoLightNetherPortal(AUTO_LIGHT_NETHER_PORTAL.getBooleanValue());
        settings.setAutoIgnite(AUTO_IGNITE.getBooleanValue());
        settings.setAutoStripLogs(AUTO_STRIP_LOGS.getBooleanValue());
        settings.setAutoPathShovelTop(AUTO_PATH_SHOVEL_TOP.getBooleanValue());
        settings.setAutoTillFarmland(AUTO_TILL_FARMLAND.getBooleanValue());
        settings.setAutoCarvePumpkin(AUTO_CARVE_PUMPKIN.getBooleanValue());
        settings.setAutoBonemealCrops(AUTO_BONEMEAL_CROPS.getBooleanValue());
        settings.setAutoChargeRespawnAnchor(AUTO_CHARGE_RESPAWN_ANCHOR.getBooleanValue());
        settings.setAutoPotPlants(AUTO_POT_PLANTS.getBooleanValue());
        settings.setInteractRepeater(INTERACT_REPEATER.getBooleanValue());
        settings.setInteractComparator(INTERACT_COMPARATOR.getBooleanValue());
        settings.setInteractNoteBlock(INTERACT_NOTE_BLOCK.getBooleanValue());
        settings.setInteractDaylightDetector(INTERACT_DAYLIGHT_DETECTOR.getBooleanValue());
        settings.setInteractOpenables(INTERACT_OPENABLES.getBooleanValue());
        settings.setInteractExtinguishCandle(INTERACT_EXTINGUISH_CANDLE.getBooleanValue());
        settings.setInteractComposter(INTERACT_COMPOSTER.getBooleanValue());
        settings.setInteractDeadCoralWithLive(INTERACT_DEAD_CORAL_WITH_LIVE.getBooleanValue());

        // Mode-specific
        settings.setFluidIncludeFlowing(FLUID_INCLUDE_FLOWING.getBooleanValue());
        settings.setFluidReplacementBlockIds(FLUID_REPLACEMENT_BLOCKS.getStrings());
        settings.setFillSourceMode(((PrinterOptionEntries.FillSourceEntry) FILL_SOURCE_MODE.getOptionListValue()).toFillSourceMode());
        settings.setFillBlockIds(FILL_BLOCKS.getStrings());
        settings.setFillReplaceFluids(FILL_REPLACE_FLUIDS.getBooleanValue());
        settings.setMineFilterMode(((PrinterOptionEntries.MineFilterEntry) MINE_FILTER_MODE.getOptionListValue()).toMineFilterMode());
        settings.setMineFilterBlockIds(new LinkedHashSet<>(MINE_FILTER_BLOCKS.getStrings()));
        settings.setMineAutoToolSwitch(MINE_AUTO_TOOL_SWITCH.getBooleanValue());
        settings.setMineAllowNonInstant(MINE_ALLOW_NON_INSTANT.getBooleanValue());
        settings.setMineUseSelection(MINE_USE_SELECTION.getBooleanValue());
        settings.setMineClearKelpMode(MINE_CLEAR_KELP_MODE.getBooleanValue());
        settings.setBedrockMaxConcurrentTargets(BEDROCK_MAX_CONCURRENT_TARGETS.getIntegerValue());
        settings.setBedrockUseSelection(BEDROCK_USE_SELECTION.getBooleanValue());
        settings.setBedrockAllowHorizontal(BEDROCK_ALLOW_HORIZONTAL.getBooleanValue());
        settings.setBedrockAllowDownward(BEDROCK_ALLOW_DOWNWARD.getBooleanValue());
        settings.setBedrockProtectVoidFloor(BEDROCK_PROTECT_VOID_FLOOR.getBooleanValue());
        List<String> normalizedSupports = BedrockBreakBlockRules.normalizeBlockIds(BEDROCK_TEMP_SUPPORT_BLOCKS.getStrings());
        List<String> sanitizedBreakBlocks = sanitizeBedrockBreakBlocks(normalizedSupports);
        settings.setBedrockTempSupportBlockIds(normalizedSupports);
        settings.setBedrockBreakBlocksEnabled(BEDROCK_BREAK_BLOCKS_ENABLED.getBooleanValue());
        settings.setBedrockBreakBlockIds(new LinkedHashSet<>(sanitizedBreakBlocks));

        // HUD
        settings.setHudDisplayMode(((PrinterOptionEntries.HudDisplayModeEntry) HUD_DISPLAY_MODE.getOptionListValue()).toHudDisplayMode());
        settings.setHudPosition(((PrinterOptionEntries.HudPositionEntry) HUD_POSITION.getOptionListValue()).toHudPosition());
        settings.setHudOffsetX(HUD_OFFSET_X.getIntegerValue());
        settings.setHudOffsetY(HUD_OFFSET_Y.getIntegerValue());
        settings.setHudShowQueueDetails(HUD_SHOW_QUEUE_DETAILS.getBooleanValue());
        settings.setHudShowServerStatus(HUD_SHOW_SERVER_STATUS.getBooleanValue());
        settings.setHudDrawBackground(HUD_DRAW_BACKGROUND.getBooleanValue());

        boolean missingEnabled = MISSING_BLOCK_RECORD_ENABLED.getBooleanValue();
        settings.setMissingBlockRecordEnabled(missingEnabled);
        settings.setMissingBlockHudMaxLines(MISSING_BLOCK_HUD_MAX_LINES.getIntegerValue());
        settings.setMissingBlockHudScale(MISSING_BLOCK_HUD_SCALE.getDoubleValue());
        settings.setMissingBlockHudOffsetX(MISSING_BLOCK_HUD_OFFSET_X.getIntegerValue());
        settings.setMissingBlockHudOffsetY(MISSING_BLOCK_HUD_OFFSET_Y.getIntegerValue());
        if (!missingEnabled) {
            MissingBlockTracker.get().clear();
        }
    }

    private void syncEnabledFromController(boolean enabled) {
        syncingFromController = true;
        try {
            if (CORE_ENABLED.getBooleanValue() != enabled) {
                CORE_ENABLED.setBooleanValue(enabled);
            }
        } finally {
            syncingFromController = false;
        }
    }

    private static void warnIfInvalidFloatingCandleTempBlock(String blockId) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        Identifier id = Identifier.tryParse(blockId);
        Block block = id != null && BuiltInRegistries.BLOCK.containsKey(id)
                ? BuiltInRegistries.BLOCK.getValue(id)
                : null;
        FloatingCandlePlanner.TempSupportValidation validation = FloatingCandlePlanner.validateTempSupportBlock(block);
        if (!validation.valid()) {
            Component msg = Component.literal(StringUtils.translate(
                    "pwt_printer.message.invalid_candle_temp_block",
                    blockId,
                    validation.reason() == null ? "invalid" : validation.reason()
            ));
            ClientPlatformAdapter.get().showOverlayMessage(mc, msg, false);
            ClientPlatformAdapter.get().sendChatMessage(mc, msg);
        }
    }

    private static PrinterMode nextCycleMode(PrinterMode current) {
        return switch (current) {
            case NONE, BEDROCK -> PrinterMode.PRINT;
            case PRINT -> PrinterMode.FLUID;
            case FLUID -> PrinterMode.FILL;
            case FILL -> PrinterMode.MINE;
            case MINE -> PrinterMode.BEDROCK;
        };
    }

    private List<String> sanitizeBedrockBreakBlocks(List<String> normalizedSupports) {
        List<String> currentBreak = BEDROCK_BREAK_BLOCKS.getStrings();
        List<String> sanitized = BedrockBreakBlockRules.sanitizeBreakBlockIds(currentBreak, normalizedSupports);
        if (!sanitizingBedrockLists && !sanitized.equals(currentBreak)) {
            sanitizingBedrockLists = true;
            try {
                BEDROCK_BREAK_BLOCKS.setStrings(sanitized);
            } finally {
                sanitizingBedrockLists = false;
            }
        }
        return sanitized;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void attachSyncCallback(IConfigBase option, Runnable action) {
        if (option instanceof IConfigNotifiable notifiable) {
            notifiable.setValueChangeCallback(cfg -> action.run());
        }
    }

    private static ConfigBoolean bool(String name, boolean defaultVal, String key) {
        return new ConfigBoolean(
                name,
                defaultVal,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigBooleanHotkeyed boolHotkey(String name, boolean defaultVal, String defaultHotkey, String key) {
        return new ConfigBooleanHotkeyed(
                name,
                defaultVal,
                defaultHotkey,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigBooleanHotkeyed boolHotkey(
            String name,
            boolean defaultVal,
            String defaultHotkey,
            KeybindSettings settings,
            String key
    ) {
        return new ConfigBooleanHotkeyed(
                name,
                defaultVal,
                defaultHotkey,
                settings,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigInteger integer(String name, int defaultVal, int minVal, int maxVal, String key) {
        return new ConfigInteger(
                name,
                defaultVal,
                minVal,
                maxVal,
                false,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigDouble dbl(String name, double defaultVal, double minVal, double maxVal, String key) {
        return new ConfigDouble(
                name,
                defaultVal,
                minVal,
                maxVal,
                false,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigString str(String name, String defaultVal, String key) {
        return new ConfigString(
                name,
                defaultVal,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigStringList strList(String name, ImmutableList<String> defaultVal, String key) {
        return new ConfigStringList(
                name,
                defaultVal,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigOptionList optionList(String name, fi.dy.masa.malilib.config.IConfigOptionListEntry defaultVal, String key) {
        return new ConfigOptionList(
                name,
                defaultVal,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }

    private static ConfigHotkey hotkey(String name, String defaultHotkey, String key) {
        return new ConfigHotkey(
                name,
                defaultHotkey,
                "pwt_printer.config.comment." + key,
                "pwt_printer.config.name." + key
        ).translatedName("pwt_printer.config.name." + key);
    }
}
