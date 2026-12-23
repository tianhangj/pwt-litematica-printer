package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.wire.WireProtocolInfo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PrinterConstantsTest {
    @Test
    void constantsAndProtocolInfoMatchExpectedDefaults() {
        WireProtocolInfo info = new WireProtocolInfo(
                PrinterConstants.PROTOCOL_VERSION,
                PrinterConstants.TARGET_SERVER_MC_VERSION,
                PrinterConstants.TARGET_SERVER_DATA_VERSION,
                PrinterConstants.MAX_BATCH_SIZE
        );

        assertEquals(10, info.protocolVersion());
        assertEquals("verified_multi_instant_break_c2s", PrinterConstants.CHANNEL_VERIFIED_MULTI_INSTANT_BREAK_C2S);
        assertEquals("verified_multi_instant_break_s2c", PrinterConstants.CHANNEL_VERIFIED_MULTI_INSTANT_BREAK_S2C);
        assertEquals(4, PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE);
        assertEquals("atomic_action_sequence_c2s", PrinterConstants.CHANNEL_ATOMIC_ACTION_SEQUENCE_C2S);
        assertEquals("atomic_action_sequence_s2c", PrinterConstants.CHANNEL_ATOMIC_ACTION_SEQUENCE_S2C);
        assertEquals(0.7F, PrinterConstants.INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD);
        assertEquals(32, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD);
        assertEquals("merge_item_c2s", PrinterConstants.CHANNEL_MERGE_ITEM_C2S);
        assertEquals("merge_item_s2c", PrinterConstants.CHANNEL_MERGE_ITEM_S2C);
        assertNotEquals(0, PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT);
        assertEquals("26.1.2", info.serverMcVersion());
        assertEquals(4790, info.serverDataVersion());
        assertEquals(64, info.maxBatchSize());
        assertEquals(1, new WireProtocolInfo(1, "26.1.2", 4790, 64).protocolVersion());
        assertEquals(0, new WireProtocolInfo(0, "26.1.2", 4790, 64).protocolVersion());

        String configuredMinor = System.getProperty("pwt.mod_version_minor");
        if (configuredMinor != null) {
            assertEquals(Integer.parseInt(configuredMinor), PrinterConstants.PROTOCOL_VERSION);
        }
    }

    @Test
    void rejectsInvalidProtocolInfo() {
        assertThrows(IllegalArgumentException.class,
                () -> new WireProtocolInfo(-1, "26.1.2", 4790, 64));
        assertThrows(IllegalArgumentException.class,
                () -> new WireProtocolInfo(PrinterConstants.PROTOCOL_VERSION, "26.1.2", 4790, 0));
    }
}
