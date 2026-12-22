package awszqsedxzaw.cloudarchive.transfer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

public final class TransferJournal {
    private static final int MAGIC = 0x4341544A;
    private static final int VERSION = 1;
    private static final int MAX_STRING_BYTES = 16 * 1024;
    private final Path directory;

    public TransferJournal(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        Files.createDirectories(this.directory);
        if (Files.isSymbolicLink(this.directory)) {
            throw new IOException("Transfer journal directory cannot be a symbolic link");
        }
    }

    public void save(Task task) throws IOException {
        byte[] body = encode(task);
        byte[] checksum = digest(body);
        Path target = path(task.id());
        Path temporary = directory.resolve(task.id() + ".tmp");
        try (DataOutputStream output = new DataOutputStream(Files.newOutputStream(temporary,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))) {
            output.writeInt(body.length);
            output.write(body);
            output.write(checksum);
        }
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public Task load(UUID id) throws IOException {
        Path file = path(id);
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Transfer journal record is missing or unsafe");
        }
        byte[] encoded = Files.readAllBytes(file);
        if (encoded.length < Integer.BYTES + 32) {
            throw new IOException("Transfer journal record is truncated");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded))) {
            int length = input.readInt();
            if (length < 1 || length != encoded.length - Integer.BYTES - 32) {
                throw new IOException("Transfer journal length is invalid");
            }
            byte[] body = input.readNBytes(length);
            byte[] checksum = input.readNBytes(32);
            if (!MessageDigest.isEqual(checksum, digest(body))) {
                throw new IOException("Transfer journal checksum is invalid");
            }
            return decode(body, id);
        }
    }

    public void delete(UUID id) throws IOException {
        Files.deleteIfExists(path(id));
    }

    private Path path(UUID id) {
        return directory.resolve(id + ".task");
    }

    private static byte[] encode(Task task) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(MAGIC);
            output.writeShort(VERSION);
            output.writeLong(task.id().getMostSignificantBits());
            output.writeLong(task.id().getLeastSignificantBits());
            output.writeLong(task.archiveId().getMostSignificantBits());
            output.writeLong(task.archiveId().getLeastSignificantBits());
            output.writeLong(task.startVersion());
            writeString(output, task.dimension());
            output.writeInt(task.originX());
            output.writeInt(task.originY());
            output.writeInt(task.originZ());
            writeString(output, task.targetPath());
            writeString(output, task.sourcePath());
            output.writeLong(task.sourceSize());
            output.writeLong(task.sourceModifiedMillis());
            writeString(output, task.sourceSha256());
            output.writeInt(task.confirmedItems());
            output.writeLong(task.confirmedBytes());
            output.writeByte(task.state().ordinal());
        }
        return bytes.toByteArray();
    }

    private static Task decode(byte[] body, UUID expectedId) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(body))) {
            if (input.readInt() != MAGIC || input.readUnsignedShort() != VERSION) {
                throw new IOException("Unsupported transfer journal format");
            }
            UUID id = new UUID(input.readLong(), input.readLong());
            UUID archiveId = new UUID(input.readLong(), input.readLong());
            long version = input.readLong();
            String dimension = readString(input);
            int x = input.readInt();
            int y = input.readInt();
            int z = input.readInt();
            String target = readString(input);
            String source = readString(input);
            long size = input.readLong();
            long modified = input.readLong();
            String hash = readString(input);
            int items = input.readInt();
            long bytes = input.readLong();
            int state = input.readUnsignedByte();
            if (!id.equals(expectedId) || version < 0 || size < 0 || items < 0 || bytes < 0
                    || state >= State.values().length || input.available() != 0) {
                throw new IOException("Invalid transfer journal fields");
            }
            return new Task(id, archiveId, version, dimension, x, y, z, target, source,
                    size, modified, hash, items, bytes, State.values()[state]);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid transfer journal values", exception);
        }
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (encoded.length > MAX_STRING_BYTES) {
            throw new IOException("Transfer journal string is too long");
        }
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static String readString(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAX_STRING_BYTES || length > input.available()) {
            throw new IOException("Transfer journal string length is invalid");
        }
        return new String(input.readNBytes(length), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public enum State {
        PREPARING, TRANSFERRING, VERIFYING, READY_TO_COMMIT, COMMIT_UNKNOWN, COMPLETE, CANCEL_PENDING
    }

    public record Task(UUID id, UUID archiveId, long startVersion, String dimension,
                       int originX, int originY, int originZ, String targetPath, String sourcePath,
                       long sourceSize, long sourceModifiedMillis, String sourceSha256,
                       int confirmedItems, long confirmedBytes, State state) {
        public Task {
            if (id == null || archiveId == null || dimension == null || targetPath == null
                    || sourcePath == null || sourceSha256 == null || state == null
                    || startVersion < 0 || sourceSize < 0 || sourceModifiedMillis < 0
                    || confirmedItems < 0 || confirmedBytes < 0) {
                throw new IllegalArgumentException("Invalid transfer task");
            }
        }
    }
}
