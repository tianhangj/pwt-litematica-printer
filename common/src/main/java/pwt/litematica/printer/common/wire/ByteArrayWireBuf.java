package pwt.litematica.printer.common.wire;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Pure-Java {@link WireWriter} / {@link WireReader} implementation for unit testing without Netty or Minecraft.
 */
public final class ByteArrayWireBuf implements WireWriter, WireReader {
    private final ByteArrayOutputStream out;
    private byte[] in;
    private int pos;

    public ByteArrayWireBuf() {
        this.out = new ByteArrayOutputStream();
    }

    public ByteArrayWireBuf(byte[] data) {
        this.out = null;
        this.in = data;
        this.pos = 0;
    }

    public byte[] toByteArray() {
        if (out == null) {
            return in;
        }
        return out.toByteArray();
    }

    public int readableBytes() {
        return in == null ? 0 : in.length - pos;
    }

    @Override
    public void writeBoolean(boolean value) {
        writeByte(value ? 1 : 0);
    }

    @Override
    public void writeByte(int value) {
        out.write(value & 0xFF);
    }

    @Override
    public void writeVarInt(int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    @Override
    public void writeLong(long value) {
        byte[] b = ByteBuffer.allocate(Long.BYTES).putLong(value).array();
        out.writeBytes(b);
    }

    @Override
    public void writeByteArray(byte[] bytes) {
        writeVarInt(bytes.length);
        out.writeBytes(bytes);
    }

    @Override
    public void writeUtf(String value, int maxLength) {
        if (value.length() > maxLength) {
            throw new IllegalArgumentException("String exceeds maxLength " + maxLength + ": " + value.length());
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        int maxUtf8Bytes = maxLength * 3;
        if (utf8.length > maxUtf8Bytes) {
            throw new IllegalArgumentException("Encoded UTF-8 exceeds max bytes " + maxUtf8Bytes);
        }
        writeVarInt(utf8.length);
        out.writeBytes(utf8);
    }

    @Override
    public boolean readBoolean() {
        return readByte() != 0;
    }

    @Override
    public byte readByte() {
        if (in == null || pos >= in.length) {
            throw new IllegalStateException("Unexpected end of wire buffer");
        }
        return in[pos++];
    }

    @Override
    public int readVarInt() {
        int result = 0;
        int shift = 0;
        byte b;
        do {
            b = readByte();
            result |= (b & 0x7F) << shift;
            shift += 7;
            if (shift > 35) {
                throw new IllegalArgumentException("VarInt too wide");
            }
        } while ((b & 0x80) != 0);
        return result;
    }

    @Override
    public long readLong() {
        if (in == null || pos + Long.BYTES > in.length) {
            throw new IllegalStateException("Unexpected end of wire buffer reading long");
        }
        long v = ByteBuffer.wrap(in, pos, Long.BYTES).getLong();
        pos += Long.BYTES;
        return v;
    }

    @Override
    public byte[] readByteArray(int maxLength) {
        int len = readVarInt();
        if (len < 0 || len > maxLength) {
            throw new IllegalArgumentException("Byte array length out of bounds: " + len);
        }
        if (in == null || pos + len > in.length) {
            throw new IllegalStateException("Unexpected end of wire buffer reading byte array");
        }
        byte[] copy = new byte[len];
        System.arraycopy(in, pos, copy, 0, len);
        pos += len;
        return copy;
    }

    @Override
    public String readUtf(int maxLength) {
        int len = readVarInt();
        int maxUtf8Bytes = maxLength * 3;
        if (len < 0 || len > maxUtf8Bytes) {
            throw new IllegalArgumentException("UTF-8 byte length out of bounds: " + len);
        }
        if (in == null || pos + len > in.length) {
            throw new IllegalStateException("Unexpected end of wire buffer reading UTF-8");
        }
        String str = new String(in, pos, len, StandardCharsets.UTF_8);
        pos += len;
        if (str.length() > maxLength) {
            throw new IllegalArgumentException("Decoded string exceeds maxLength " + maxLength + ": " + str.length());
        }
        return str;
    }
}
