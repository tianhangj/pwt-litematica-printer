package pwt.litematica.printer.client.config;

import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.StringUtils;
import pwt.litematica.printer.client.scheduler.ScheduleMode;

import java.util.Locale;

/**
 * MaLiLib {@link IConfigOptionListEntry} enum adapters for PWT Printer options.
 */
public final class PrinterOptionEntries {
    private PrinterOptionEntries() {
    }

    private static <E extends Enum<E>> E cycleEnum(E current, E[] values, boolean forward) {
        int idx = current.ordinal() + (forward ? 1 : -1);
        if (idx < 0) {
            idx = values.length - 1;
        } else if (idx >= values.length) {
            idx = 0;
        }
        return values[idx];
    }

    public enum ModeEntry implements IConfigOptionListEntry {
        NONE(PrinterMode.NONE, "none"),
        PRINT(PrinterMode.PRINT, "print"),
        FLUID(PrinterMode.FLUID, "fluid"),
        FILL(PrinterMode.FILL, "fill"),
        MINE(PrinterMode.MINE, "mine"),
        BEDROCK(PrinterMode.BEDROCK, "bedrock");

        private final PrinterMode mode;
        private final String id;

        ModeEntry(PrinterMode mode, String id) {
            this.mode = mode;
            this.id = id;
        }

        public PrinterMode toMode() {
            return mode;
        }

        public static ModeEntry fromMode(PrinterMode mode) {
            if (mode == null) {
                return NONE;
            }
            for (ModeEntry entry : values()) {
                if (entry.mode == mode) {
                    return entry;
                }
            }
            return PRINT;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.mode." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static ModeEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (ModeEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return PRINT;
        }
    }

    public enum ScheduleModeEntry implements IConfigOptionListEntry {
        SWAP(ScheduleMode.SWAP, "swap"),
        RETURN_FIRST(ScheduleMode.RETURN_FIRST, "return_first");

        private final ScheduleMode mode;
        private final String id;

        ScheduleModeEntry(ScheduleMode mode, String id) {
            this.mode = mode;
            this.id = id;
        }

        public ScheduleMode toScheduleMode() {
            return mode;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.schedule_mode." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static ScheduleModeEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (ScheduleModeEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return SWAP;
        }
    }

    public enum FloatingCandleScopeEntry implements IConfigOptionListEntry {
        RENDER_LAYER(PrinterSettings.FloatingCandleScanScope.RENDER_LAYER, "render_layer"),
        ENTIRE_SCHEMATIC(PrinterSettings.FloatingCandleScanScope.ENTIRE_SCHEMATIC, "entire_schematic");

        private final PrinterSettings.FloatingCandleScanScope scope;
        private final String id;

        FloatingCandleScopeEntry(PrinterSettings.FloatingCandleScanScope scope, String id) {
            this.scope = scope;
            this.id = id;
        }

        public PrinterSettings.FloatingCandleScanScope toScope() {
            return scope;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.candle_scope." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static FloatingCandleScopeEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (FloatingCandleScopeEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return ENTIRE_SCHEMATIC;
        }
    }

    public enum FillSourceEntry implements IConfigOptionListEntry {
        HELD_ITEM(PrinterSettings.FillSourceMode.HELD_ITEM, "held_item"),
        BLOCK_LIST(PrinterSettings.FillSourceMode.BLOCK_LIST, "block_list");

        private final PrinterSettings.FillSourceMode mode;
        private final String id;

        FillSourceEntry(PrinterSettings.FillSourceMode mode, String id) {
            this.mode = mode;
            this.id = id;
        }

        public PrinterSettings.FillSourceMode toFillSourceMode() {
            return mode;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.fill_source." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static FillSourceEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (FillSourceEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return HELD_ITEM;
        }
    }

    public enum MineFilterEntry implements IConfigOptionListEntry {
        ALL(PrinterSettings.MineFilterMode.ALL, "all"),
        WHITELIST(PrinterSettings.MineFilterMode.WHITELIST, "whitelist"),
        BLACKLIST(PrinterSettings.MineFilterMode.BLACKLIST, "blacklist");

        private final PrinterSettings.MineFilterMode mode;
        private final String id;

        MineFilterEntry(PrinterSettings.MineFilterMode mode, String id) {
            this.mode = mode;
            this.id = id;
        }

        public PrinterSettings.MineFilterMode toMineFilterMode() {
            return mode;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.mine_filter." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static MineFilterEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (MineFilterEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return ALL;
        }
    }

    public enum HudPositionEntry implements IConfigOptionListEntry {
        TOP_LEFT(PrinterSettings.HudPosition.TOP_LEFT, "top_left"),
        TOP_RIGHT(PrinterSettings.HudPosition.TOP_RIGHT, "top_right"),
        BOTTOM_LEFT(PrinterSettings.HudPosition.BOTTOM_LEFT, "bottom_left"),
        BOTTOM_RIGHT(PrinterSettings.HudPosition.BOTTOM_RIGHT, "bottom_right");

        private final PrinterSettings.HudPosition position;
        private final String id;

        HudPositionEntry(PrinterSettings.HudPosition position, String id) {
            this.position = position;
            this.id = id;
        }

        public PrinterSettings.HudPosition toHudPosition() {
            return position;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.hud_position." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static HudPositionEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (HudPositionEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return TOP_LEFT;
        }
    }

    public enum HudDisplayModeEntry implements IConfigOptionListEntry {
        OFF(PrinterSettings.HudDisplayMode.OFF, "off"),
        RUNNING_ONLY(PrinterSettings.HudDisplayMode.RUNNING_ONLY, "running_only"),
        ALWAYS(PrinterSettings.HudDisplayMode.ALWAYS, "always");

        private final PrinterSettings.HudDisplayMode displayMode;
        private final String id;

        HudDisplayModeEntry(PrinterSettings.HudDisplayMode displayMode, String id) {
            this.displayMode = displayMode;
            this.id = id;
        }

        public PrinterSettings.HudDisplayMode toHudDisplayMode() {
            return displayMode;
        }

        @Override
        public String getStringValue() {
            return id;
        }

        @Override
        public String getDisplayName() {
            return StringUtils.translate("pwt_printer.option.hud_display_mode." + id);
        }

        @Override
        public IConfigOptionListEntry cycle(boolean forward) {
            return cycleEnum(this, values(), forward);
        }

        @Override
        public IConfigOptionListEntry fromString(String value) {
            return fromStringStatic(value);
        }

        public static HudDisplayModeEntry fromStringStatic(String value) {
            if (value != null) {
                String lower = value.toLowerCase(Locale.ROOT);
                for (HudDisplayModeEntry entry : values()) {
                    if (entry.id.equals(lower) || entry.name().equalsIgnoreCase(lower)) {
                        return entry;
                    }
                }
            }
            return RUNNING_ONLY;
        }
    }
}
