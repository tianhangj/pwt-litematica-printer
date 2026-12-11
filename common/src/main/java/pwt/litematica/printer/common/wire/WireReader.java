package pwt.litematica.printer.common.wire;

/**
 * Version-agnostic binary reader abstraction used by protocol codecs.
 */
public interface WireReader {
    boolean readBoolean();

    byte readByte();

    int readVarInt();

    long readLong();

    byte[] readByteArray(int maxLength);

    String readUtf(int maxLength);
}
