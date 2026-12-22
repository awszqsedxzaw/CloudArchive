package awszqsedxzaw.cloudarchive.storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;

public final class BinaryFormat {
    public static final int VERSION = 1;
    public static final int MAX_RECORD = 60 * 1024;

    private BinaryFormat() {
    }

    public static byte[] encode(int type, Writer writer) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(0x43414F4E);
            output.writeShort(VERSION);
            output.writeShort(type);
            writer.write(output);
        }
        byte[] body = bytes.toByteArray();
        if (body.length + 32 > MAX_RECORD) {
            throw new IOException("Metadata record is too large");
        }
        bytes.writeBytes(HexFormat.of().parseHex(ContentBlockCodec.sha256(body)));
        return bytes.toByteArray();
    }

    public static <T> T decode(byte[] bytes, int type, Reader<T> reader) throws IOException {
        if (bytes == null || bytes.length < 40 || bytes.length > MAX_RECORD) {
            throw new IOException("Invalid metadata record length");
        }
        byte[] body = java.util.Arrays.copyOf(bytes, bytes.length - 32);
        byte[] checksum = java.util.Arrays.copyOfRange(bytes, bytes.length - 32, bytes.length);
        if (!java.security.MessageDigest.isEqual(checksum,
                HexFormat.of().parseHex(ContentBlockCodec.sha256(body)))) {
            throw new IOException("Metadata record checksum differs");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(body))) {
            if (input.readInt() != 0x43414F4E || input.readUnsignedShort() != VERSION
                    || input.readUnsignedShort() != type) {
                throw new IOException("Unsupported archive record");
            }
            T result = reader.read(input);
            if (input.available() != 0) {
                throw new IOException("Trailing archive record bytes");
            }
            return result;
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new IOException("Malformed archive metadata", exception);
        }
    }

    public static void string(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 4096) {
            throw new IOException("Metadata string exceeds its limit");
        }
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    public static String string(DataInputStream input) throws IOException {
        int count = count(input, 4096);
        byte[] bytes = input.readNBytes(count);
        if (bytes.length != count) {
            throw new IOException("Truncated metadata string");
        }
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }

    public static int count(DataInputStream input, int maximum) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > maximum || count > input.available()) {
            throw new IOException("Metadata count exceeds its bound");
        }
        return count;
    }

    public static void uuid(DataOutputStream output, UUID uuid) throws IOException {
        output.writeLong(uuid.getMostSignificantBits());
        output.writeLong(uuid.getLeastSignificantBits());
    }

    public static UUID uuid(DataInputStream input) throws IOException {
        return new UUID(input.readLong(), input.readLong());
    }

    @FunctionalInterface
    public interface Writer {
        void write(DataOutputStream output) throws IOException;
    }

    @FunctionalInterface
    public interface Reader<T> {
        T read(DataInputStream input) throws IOException;
    }
}
