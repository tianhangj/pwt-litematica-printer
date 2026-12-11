package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Handshake payload sent by the 26.1.2 companion server when a player joins.
 */
public record ProtocolHelloS2C(
        int protocolVersion,
        String serverMcVersion,
        int serverDataVersion,
        int maxBatchSize,
        int maxActionsPerTick,
        int capabilities
) {
    private static final int MAX_VERSION_LEN = 32;

    public ProtocolHelloS2C {
        Objects.requireNonNull(serverMcVersion, "serverMcVersion");
        if (serverMcVersion.isEmpty() || serverMcVersion.length() > MAX_VERSION_LEN) {
            throw new IllegalArgumentException("Invalid serverMcVersion length");
        }
        if (protocolVersion < 0) {
            throw new IllegalArgumentException("protocolVersion must be non-negative");
        }
        if (maxBatchSize <= 0 || maxActionsPerTick <= 0) {
            throw new IllegalArgumentException("Protocol limits must be positive");
        }
    }

    public void encode(WireWriter out) {
        out.writeVarInt(protocolVersion);
        out.writeUtf(serverMcVersion, MAX_VERSION_LEN);
        out.writeVarInt(serverDataVersion);
        out.writeVarInt(maxBatchSize);
        out.writeVarInt(maxActionsPerTick);
        out.writeVarInt(capabilities);
    }

    public static ProtocolHelloS2C decode(WireReader in) {
        int protocolVersion = in.readVarInt();
        String serverMcVersion = in.readUtf(MAX_VERSION_LEN);
        int serverDataVersion = in.readVarInt();
        int maxBatchSize = in.readVarInt();
        int maxActionsPerTick = in.readVarInt();
        int capabilities = in.readVarInt();
        return new ProtocolHelloS2C(
                protocolVersion,
                serverMcVersion,
                serverDataVersion,
                maxBatchSize,
                maxActionsPerTick,
                capabilities
        );
    }
}
