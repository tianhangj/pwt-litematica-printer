package pwt.litematica.printer.common.wire;

import java.util.Objects;

/**
 * Version-agnostic handshake metadata advertised by the 26.1.2 companion server.
 */
public record WireProtocolInfo(
        int protocolVersion,
        String serverMcVersion,
        int serverDataVersion,
        int maxBatchSize
) {
    public WireProtocolInfo {
        Objects.requireNonNull(serverMcVersion, "serverMcVersion");
        if (protocolVersion < 0) {
            throw new IllegalArgumentException("protocolVersion must be non-negative");
        }
        if (maxBatchSize <= 0) {
            throw new IllegalArgumentException("maxBatchSize must be positive");
        }
    }
}
