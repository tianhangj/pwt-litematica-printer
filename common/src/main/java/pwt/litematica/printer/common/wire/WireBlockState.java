package pwt.litematica.printer.common.wire;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Version-agnostic block state representation using namespaced block ID plus only non-default properties.
 */
public record WireBlockState(String blockId, Map<String, String> nonDefaultProperties) {
    public static final int MAX_ID_LENGTH = 128;
    public static final int MAX_PROPERTY_COUNT = 32;
    public static final int MAX_PROPERTY_TOKEN_LENGTH = 64;

    public WireBlockState {
        Objects.requireNonNull(blockId, "blockId");
        if (blockId.isEmpty() || blockId.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid blockId length: " + blockId.length());
        }
        Objects.requireNonNull(nonDefaultProperties, "nonDefaultProperties");
        if (nonDefaultProperties.size() > MAX_PROPERTY_COUNT) {
            throw new IllegalArgumentException("Too many block properties: " + nonDefaultProperties.size());
        }
        if (nonDefaultProperties.isEmpty()) {
            nonDefaultProperties = Map.of();
        } else {
            TreeMap<String, String> sorted = new TreeMap<>();
            for (Map.Entry<String, String> entry : nonDefaultProperties.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "property key");
                String value = Objects.requireNonNull(entry.getValue(), "property value");
                if (key.isEmpty() || key.length() > MAX_PROPERTY_TOKEN_LENGTH
                        || value.isEmpty() || value.length() > MAX_PROPERTY_TOKEN_LENGTH) {
                    throw new IllegalArgumentException("Invalid property entry: " + key + "=" + value);
                }
                sorted.put(key, value);
            }
            nonDefaultProperties = Collections.unmodifiableMap(sorted);
        }
    }

    public static WireBlockState of(String blockId) {
        return new WireBlockState(blockId, Map.of());
    }

    public void encode(WireWriter out) {
        out.writeUtf(blockId, MAX_ID_LENGTH);
        out.writeVarInt(nonDefaultProperties.size());
        for (Map.Entry<String, String> entry : nonDefaultProperties.entrySet()) {
            out.writeUtf(entry.getKey(), MAX_PROPERTY_TOKEN_LENGTH);
            out.writeUtf(entry.getValue(), MAX_PROPERTY_TOKEN_LENGTH);
        }
    }

    public static WireBlockState decode(WireReader in) {
        String blockId = in.readUtf(MAX_ID_LENGTH);
        int count = in.readVarInt();
        if (count < 0 || count > MAX_PROPERTY_COUNT) {
            throw new IllegalArgumentException("Invalid property count: " + count);
        }
        if (count == 0) {
            return WireBlockState.of(blockId);
        }
        TreeMap<String, String> props = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            String key = in.readUtf(MAX_PROPERTY_TOKEN_LENGTH);
            String value = in.readUtf(MAX_PROPERTY_TOKEN_LENGTH);
            props.put(key, value);
        }
        return new WireBlockState(blockId, props);
    }
}
