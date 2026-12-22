package awszqsedxzaw.cloudarchive.storage;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

public final class CommitCoordinator {
    private final Backend backend;

    public CommitCoordinator(Backend backend) {
        this.backend = backend;
    }

    public RootDescriptor publish(long expectedVersion, byte[] indexRoot) throws IOException {
        if (indexRoot.length == 0) {
            throw new IOException("An archive index root cannot be empty");
        }
        CommitRecord current = backend.readCommitRecord();
        if (current.version() != expectedVersion) {
            throw new IOException("Archive version changed before the transaction began");
        }
        RootDescriptor active = backend.readDescriptor(current.activeDescriptor());
        int inactive = 1 - current.activeDescriptor();
        long nextVersion = Math.addExact(current.version(), 1);
        RootDescriptor candidate = new RootDescriptor(
                active.archiveId(), nextVersion, inactive, indexRoot.length, sha256(indexRoot));

        backend.writeIndex(candidate, indexRoot);
        requireEqual(indexRoot, backend.readIndex(candidate), "Index root read-back failed");
        backend.writeDescriptor(candidate);
        if (!candidate.equals(backend.readDescriptor(inactive))) {
            throw new IOException("Root descriptor read-back failed");
        }
        CommitRecord next = new CommitRecord(nextVersion, inactive, candidate.hash());
        backend.writeCommitRecord(next);
        if (!next.equals(backend.readCommitRecord())) {
            throw new IOException("Commit record read-back failed");
        }
        return candidate;
    }

    public RootDescriptor mount() throws IOException {
        CommitRecord record = backend.readCommitRecord();
        RootDescriptor descriptor = backend.readDescriptor(record.activeDescriptor());
        if (descriptor.version() != record.version() || !descriptor.hash().equals(record.rootHash())) {
            throw new IOException("Committed root descriptor does not match the commit record");
        }
        byte[] index = backend.readIndex(descriptor);
        if (index.length != descriptor.length() || !sha256(index).equals(descriptor.hash())) {
            throw new IOException("Committed index root failed integrity verification");
        }
        return descriptor;
    }

    public static void requireEqual(byte[] expected, byte[] actual, String message) throws IOException {
        if (!MessageDigest.isEqual(expected, actual)) {
            throw new IOException(message);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public interface Backend {
        CommitRecord readCommitRecord() throws IOException;
        RootDescriptor readDescriptor(int index) throws IOException;
        byte[] readIndex(RootDescriptor descriptor) throws IOException;
        void writeIndex(RootDescriptor descriptor, byte[] bytes) throws IOException;
        void writeDescriptor(RootDescriptor descriptor) throws IOException;
        void writeCommitRecord(CommitRecord record) throws IOException;
    }

    public record RootDescriptor(UUID archiveId, long version, int descriptorIndex, long length, String hash) {
        public RootDescriptor {
            if (archiveId == null || version < 0 || descriptorIndex < 0 || descriptorIndex > 1
                    || length < 1 || hash == null || hash.length() != 64) {
                throw new IllegalArgumentException("Invalid root descriptor");
            }
        }
    }

    public record CommitRecord(long version, int activeDescriptor, String rootHash) {
        public CommitRecord {
            if (version < 0 || activeDescriptor < 0 || activeDescriptor > 1
                    || rootHash == null || rootHash.length() != 64) {
                throw new IllegalArgumentException("Invalid commit record");
            }
        }
    }
}
