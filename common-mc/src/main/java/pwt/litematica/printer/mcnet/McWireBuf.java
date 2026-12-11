package pwt.litematica.printer.mcnet;

import net.minecraft.network.FriendlyByteBuf;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

/**
 * {@link FriendlyByteBuf} adapter implementing pure-Java {@link WireWriter} and {@link WireReader}.
 * Uses only primitive and UTF-8 codecs (never numeric registry IDs).
 */
public final class McWireBuf implements WireWriter, WireReader {
    private final FriendlyByteBuf buf;

    public McWireBuf(FriendlyByteBuf buf) {
        this.buf = buf;
    }

    @Override
    public void writeBoolean(boolean value) {
        buf.writeBoolean(value);
    }

    @Override
    public void writeByte(int value) {
        buf.writeByte(value);
    }

    @Override
    public void writeVarInt(int value) {
        buf.writeVarInt(value);
    }

    @Override
    public void writeLong(long value) {
        buf.writeLong(value);
    }

    @Override
    public void writeByteArray(byte[] bytes) {
        buf.writeByteArray(bytes);
    }

    @Override
    public void writeUtf(String value, int maxLength) {
        buf.writeUtf(value, maxLength);
    }

    @Override
    public boolean readBoolean() {
        return buf.readBoolean();
    }

    @Override
    public byte readByte() {
        return buf.readByte();
    }

    @Override
    public int readVarInt() {
        return buf.readVarInt();
    }

    @Override
    public long readLong() {
        return buf.readLong();
    }

    @Override
    public byte[] readByteArray(int maxLength) {
        return buf.readByteArray(maxLength);
    }

    @Override
    public String readUtf(int maxLength) {
        return buf.readUtf(maxLength);
    }
}
