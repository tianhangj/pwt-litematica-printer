package pwt.litematica.printer.common.wire;

/**
 * Version-agnostic binary writer abstraction used by protocol codecs.
 */
public interface WireWriter {
    void writeBoolean(boolean value);

    void writeByte(int value);

    void writeVarInt(int value);

    void writeLong(long value);

    void writeByteArray(byte[] bytes);

    void writeUtf(String value, int maxLength);
}
