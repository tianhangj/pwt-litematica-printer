package pwt.litematica.printer.common;

/**
 * Shared protocol and mod-wide constants independent of any Minecraft version registry IDs.
 */
public final class PrinterConstants {
    public static final String MOD_ID = "pwt-litematica-printer";
    public static final String SERVER_MOD_ID = "pwt-litematica-printer-server";
    public static final String CHANNEL_NAMESPACE = "pwt_litematica_printer";

    /**
     * Handshake protocol version, tracking the MINOR component of MAJOR.MINOR.PATCH (see AGENTS.md).
     */
    public static final int PROTOCOL_VERSION = 10;
    /**
     * Instant-break {@code destroyProgress} threshold synchronized with vanilla
     * {@code ServerPlayerGameMode#handleBlockBreakAction} ({@code STOP_DESTROY_BLOCK}).
     */
    public static final float INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD = 0.7F;
    public static final String TARGET_SERVER_MC_VERSION = "26.1.2";
    public static final int TARGET_SERVER_DATA_VERSION = 4790;
    public static final int MAX_BATCH_SIZE = 64;
    public static final int MAX_ATOMIC_SEQUENCE_SIZE = 4;
    public static final int DEFAULT_MAX_ACTIONS_PER_TICK = 128;
    public static final int SIGN_LINE_COUNT = 4;
    public static final int SIGN_MAX_LINE_LENGTH = 384;
    public static final int PLAYER_HEAD_MAX_NAME_LENGTH = 16;
    public static final int PLAYER_HEAD_MAX_TEXTURE_LENGTH = 1024;
    public static final int PLAYER_HEAD_MAX_COMMAND_COUNT = 64;
    public static final int CREATIVE_PICK_MAX_COUNT = 64;
    public static final int IDLE_MERGE_STACK_THRESHOLD = 32;

    public static final int CAPABILITY_QUICKSHULKER_SYNC = 1 << 0;

    public static final byte PLACE_FLAG_USE_OFFHAND = 1 << 0;
    public static final byte INTERACT_FLAG_ALLOW_UNSAFE_EXPLOSIONS = 1 << 0;
    public static final byte INTERACT_FLAG_EMPTY_HAND_BLOCK_USE = 1 << 1;
    public static final byte BREAK_FLAG_SWITCH_SELECTED_SLOT = 1 << 0;

    public static final int SHULKER_SLOT_COUNT = 27;
    public static final int PLAYER_MAIN_INV_SIZE = 36;
    public static final int OFFHAND_SLOT = 40;
    public static final int HOTBAR_SLOT_COUNT = 9;

    public static final String CHANNEL_PROTOCOL_HELLO_S2C = "protocol_hello_s2c";
    public static final String CHANNEL_VERIFIED_PLACE_C2S = "verified_place_c2s";
    public static final String CHANNEL_VERIFIED_PLACE_S2C = "verified_place_s2c";
    public static final String CHANNEL_VERIFIED_MULTI_PLACE_C2S = "verified_multi_place_c2s";
    public static final String CHANNEL_VERIFIED_MULTI_PLACE_S2C = "verified_multi_place_s2c";
    public static final String CHANNEL_SWAP_ITEM_C2S = "swap_item_c2s";
    public static final String CHANNEL_SWAP_ITEM_S2C = "swap_item_s2c";
    public static final String CHANNEL_SWAP_AND_PLACE_C2S = "swap_and_place_c2s";
    public static final String CHANNEL_SWAP_AND_PLACE_S2C = "swap_and_place_s2c";
    public static final String CHANNEL_SWAP_AND_MULTI_PLACE_C2S = "swap_and_multi_place_c2s";
    public static final String CHANNEL_SWAP_AND_MULTI_PLACE_S2C = "swap_and_multi_place_s2c";
    public static final String CHANNEL_VERIFIED_INTERACT_C2S = "verified_interact_c2s";
    public static final String CHANNEL_VERIFIED_INTERACT_S2C = "verified_interact_s2c";
    public static final String CHANNEL_VERIFIED_INSTANT_BREAK_C2S = "verified_instant_break_c2s";
    public static final String CHANNEL_VERIFIED_INSTANT_BREAK_S2C = "verified_instant_break_s2c";
    public static final String CHANNEL_VERIFIED_MULTI_INSTANT_BREAK_C2S = "verified_multi_instant_break_c2s";
    public static final String CHANNEL_VERIFIED_MULTI_INSTANT_BREAK_S2C = "verified_multi_instant_break_s2c";
    public static final String CHANNEL_REQUEST_INVENTORY_SYNC_C2S = "request_inventory_sync_c2s";
    public static final String CHANNEL_VERIFIED_SIGN_UPDATE_C2S = "verified_sign_update_c2s";
    public static final String CHANNEL_VERIFIED_SIGN_UPDATE_S2C = "verified_sign_update_s2c";
    public static final String CHANNEL_GIVE_PLAYER_HEAD_C2S = "give_player_head_c2s";
    public static final String CHANNEL_GIVE_PLAYER_HEAD_S2C = "give_player_head_s2c";
    public static final String CHANNEL_CREATIVE_PICK_ITEM_C2S = "creative_pick_item_c2s";
    public static final String CHANNEL_CREATIVE_PICK_ITEM_S2C = "creative_pick_item_s2c";
    public static final String CHANNEL_MERGE_ITEM_C2S = "merge_item_c2s";
    public static final String CHANNEL_MERGE_ITEM_S2C = "merge_item_s2c";
    public static final String CHANNEL_ATOMIC_ACTION_SEQUENCE_C2S = "atomic_action_sequence_c2s";
    public static final String CHANNEL_ATOMIC_ACTION_SEQUENCE_S2C = "atomic_action_sequence_s2c";

    private PrinterConstants() {
    }
}
