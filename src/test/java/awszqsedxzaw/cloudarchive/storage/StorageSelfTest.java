package awszqsedxzaw.cloudarchive.storage;

import awszqsedxzaw.cloudarchive.transfer.TransferJournal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class StorageSelfTest {
    private StorageSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        verifyAddressing();
        verifyBookAndBlocks();
        verifyTreeOperations();
        verifyCommitRecovery();
        verifyJournal();
        verifyPagedIndex();
        verifyOnlineArchive();
        System.out.println("CloudArchive storage self-tests passed");
    }

    private static void verifyPagedIndex() throws Exception {
        java.util.Map<PagedIndex.Ref, byte[]> pages = new java.util.HashMap<>();
        PagedIndex.Pages backend = new PagedIndex.Pages() {
            private int slot;

            @Override
            public byte[] read(PagedIndex.Ref ref) throws IOException {
                byte[] bytes = pages.get(ref);
                if (bytes == null) {
                    throw new IOException("Missing index page");
                }
                return bytes.clone();
            }

            @Override
            public PagedIndex.Ref write(byte[] bytes) {
                int index = slot++;
                BarrelAllocation.Slot address = new BarrelAllocation.Slot(1 + index / 27, index % 27);
                PagedIndex.Ref ref = new PagedIndex.Ref(address, bytes.length, ContentBlockCodec.sha256(bytes));
                pages.put(ref, bytes.clone());
                return ref;
            }
        };
        PagedIndex index = new PagedIndex(backend, null);
        for (int i = 0; i < 2_000; i++) {
            index.put(String.format(java.util.Locale.ROOT, "N/%04d", i),
                    ("value-" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        for (int i = 0; i < 2_000; i += 31) {
            require(new String(index.get(String.format(java.util.Locale.ROOT, "N/%04d", i)),
                    java.nio.charset.StandardCharsets.UTF_8).equals("value-" + i), "Paged index lookup");
        }
        int[] scanned = {0};
        PagedIndex mounted = new PagedIndex(backend, index.root());
        mounted.scan("N/19", (key, value) -> scanned[0]++);
        require(scanned[0] == 100, "Paged index prefix scan");
        int[] all = {0};
        mounted.scanAll((key, value) -> all[0]++);
        require(all[0] == 2_000, "Paged index full scan");
    }

    private static void verifyOnlineArchive() throws Exception {
        Path directory = Files.createTempDirectory("cloudarchive-online-test");
        try {
            MemoryBookStore store = new MemoryBookStore(16);
            OnlineArchive archive = new OnlineArchive(store, directory.resolve("tasks"));
            store.failAfter(0);
            try {
                archive.initialize(16);
                throw new AssertionError("Injected initialization disconnect did not interrupt");
            } catch (IOException expected) {
                // Initialization is a recoverable publication task too.
            }
            UUID initialization = archive.pendingTasks().get(0);
            archive.resume(initialization);
            archive.mount();
            Path first = directory.resolve("first.bin");
            byte[] firstBytes = new byte[220_000];
            new java.util.Random(71).nextBytes(firstBytes);
            Files.write(first, firstBytes);
            OnlineArchive.UploadPlan plan = archive.planUpload(first, "", false);
            archive.upload(plan, null);
            require(archive.list("").size() == 1, "Online upload did not publish a file");
            archive.verify("first.bin");
            Path downloaded = directory.resolve("downloaded.bin");
            archive.download("first.bin", downloaded);
            require(Files.mismatch(first, downloaded) == -1, "Online download bytes differ");

            Path interrupted = directory.resolve("interrupted.bin");
            byte[] interruptedBytes = new byte[180_000];
            new java.util.Random(72).nextBytes(interruptedBytes);
            Files.write(interrupted, interruptedBytes);
            OnlineArchive.UploadPlan interruptedPlan = archive.planUpload(interrupted, "", false);
            store.failAfter(1);
            try {
                archive.upload(interruptedPlan, null);
                throw new AssertionError("Injected server disconnect did not interrupt the upload");
            } catch (IOException expected) {
                // The persisted publication journal must allow recovery.
            }
            UUID pending = archive.pendingTasks().get(0);
            OnlineArchive resumed = new OnlineArchive(store, directory.resolve("tasks"));
            resumed.resume(pending);
            require(resumed.exists("interrupted.bin"), "Interrupted upload did not resume");
            archive.mount();

            Path source = Files.createDirectory(directory.resolve("source"));
            Files.createDirectories(source.resolve("docs"));
            Files.write(source.resolve("docs/a.txt"), "new".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            OnlineArchive.UploadPlan merge = archive.planUpload(source, "", false);
            archive.upload(merge, null);
            require(archive.exists("docs/a.txt"), "Directory upload did not create nested files");
            Path mirror = Files.createDirectory(directory.resolve("mirror"));
            Files.write(mirror.resolve("only.txt"), new byte[] {9});
            OnlineArchive.UploadPlan mirrorPlan = archive.planUpload(mirror, "", true);
            archive.upload(mirrorPlan, mirrorPlan.confirmation());
            require(archive.list("").size() == 1, "Mirror did not remove remote-only entries");
            OnlineArchive remounted = new OnlineArchive(store, directory.resolve("tasks"));
            remounted.mount();
            remounted.verify("only.txt");
            remounted.delete("only.txt");
            require(!remounted.exists("only.txt"), "Committed deletion did not persist");
            archive.reclaim();
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void verifyBookAndBlocks() throws Exception {
        byte[] payload = new byte[ContentBlockCodec.RAW_BLOCK_BYTES];
        new java.util.Random(21).nextBytes(payload);
        ContentBlockCodec.EncodedBlock encoded = ContentBlockCodec.encode(payload);
        require(java.util.Arrays.equals(payload, ContentBlockCodec.decode(encoded)), "Content block round trip");
        byte[] damaged = encoded.stored();
        damaged[0] ^= 1;
        expectFailure(() -> ContentBlockCodec.decode(new ContentBlockCodec.EncodedBlock(
                encoded.codec(), encoded.rawLength(), damaged, encoded.rawSha256(), encoded.storedSha256())));
    }

    private static void verifyAddressing() {
        require(BarrelAddressing.position(0).equals(new BarrelAddressing.Position(0, 0, 0)), "Origin address");
        require(BarrelAddressing.position(511).equals(new BarrelAddressing.Position(7, 7, 7)), "Group edge address");
        require(BarrelAddressing.position(512).equals(new BarrelAddressing.Position(8, 0, 0)), "Next group address");
        for (long id = 0; id < 4096; id++) {
            require(BarrelAddressing.barrelId(BarrelAddressing.position(id)) == id, "Address round trip");
        }
    }

    private static void verifyTreeOperations() throws Exception {
        ArchiveTree remote = ArchiveTree.empty(UUID.randomUUID()).createDirectory("docs")
                .putFile("docs/remote.txt", java.util.List.of(), 0, "e3b0c44298fc1c149afbf4c8996fb924"
                        + "27ae41e4649b934ca495991b7852b855");
        ArchiveTree source = ArchiveTree.empty(UUID.randomUUID()).createDirectory("docs")
                .putFile("docs/local.txt", java.util.List.of(), 0, "e3b0c44298fc1c149afbf4c8996fb924"
                        + "27ae41e4649b934ca495991b7852b855");
        ArchiveTree merged = remote.mergeFrom(source, "", false);
        require(merged.children(merged.resolve("docs").id()).size() == 2, "Merge must retain remote-only files");
        ArchiveTree mirrored = remote.mergeFrom(source, "", true);
        require(mirrored.children(mirrored.resolve("docs").id()).size() == 1, "Mirror must remove remote-only files");
        ArchiveTree renamed = merged.rename("docs/local.txt", "renamed.txt").move(
                "docs/renamed.txt", "moved.txt");
        require(renamed.resolve("moved.txt") != null, "Rename and move failed");
        ArchiveTree deleted = renamed.delete("docs");
        expectFailure(() -> deleted.resolve("docs"));
    }

    private static void verifyCommitRecovery() throws Exception {
        MemoryBackend backend = new MemoryBackend();
        CommitCoordinator coordinator = new CommitCoordinator(backend);
        byte[] initial = {1, 2, 3};
        backend.index = initial;
        backend.descriptors[0] = new CommitCoordinator.RootDescriptor(
                backend.archiveId, 0, 0, initial.length, hash(initial));
        backend.commit = new CommitCoordinator.CommitRecord(0, 0, hash(initial));
        byte[] next = {4, 5, 6, 7};
        CommitCoordinator.RootDescriptor descriptor = coordinator.publish(0, next);
        require(descriptor.version() == 1, "Version was not advanced");
        require(coordinator.mount().equals(descriptor), "Committed root did not mount");
        expectFailure(() -> coordinator.publish(0, new byte[] {9}));
    }

    private static void verifyJournal() throws Exception {
        Path directory = Files.createTempDirectory("cloudarchive-journal-test");
        try {
            UUID id = UUID.randomUUID();
            TransferJournal.Task task = new TransferJournal.Task(id, UUID.randomUUID(), 4, "minecraft:overworld",
                    10, 64, -8, "docs/file.bin", "C:/source/file.bin", 1234, 500, "0".repeat(64),
                    2, 8192, TransferJournal.State.TRANSFERRING);
            TransferJournal journal = new TransferJournal(directory);
            journal.save(task);
            require(journal.load(id).equals(task), "Transfer task did not round-trip");
            Files.write(directory.resolve(id + ".task"), new byte[] {0, 1});
            expectFailure(() -> journal.load(id));
        } finally {
            try (var files = Files.list(directory)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
            Files.delete(directory);
        }
    }

    private static String hash(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void expectFailure(Checked action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected operation to fail");
        } catch (IOException expected) {
            // Expected failure path.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface Checked {
        void run() throws Exception;
    }

    private static final class MemoryBackend implements CommitCoordinator.Backend {
        private final UUID archiveId = UUID.randomUUID();
        private final CommitCoordinator.RootDescriptor[] descriptors = new CommitCoordinator.RootDescriptor[2];
        private CommitCoordinator.CommitRecord commit;
        private byte[] index;

        @Override
        public CommitCoordinator.CommitRecord readCommitRecord() {
            return commit;
        }

        @Override
        public CommitCoordinator.RootDescriptor readDescriptor(int index) {
            return descriptors[index];
        }

        @Override
        public byte[] readIndex(CommitCoordinator.RootDescriptor descriptor) {
            return index.clone();
        }

        @Override
        public void writeIndex(CommitCoordinator.RootDescriptor descriptor, byte[] bytes) {
            index = bytes.clone();
        }

        @Override
        public void writeDescriptor(CommitCoordinator.RootDescriptor descriptor) {
            descriptors[descriptor.descriptorIndex()] = descriptor;
        }

        @Override
        public void writeCommitRecord(CommitCoordinator.CommitRecord record) {
            commit = record;
        }
    }

    private static final class MemoryBookStore implements BookStore {
        private final java.util.List<byte[]>[] barrels;
        private int remainingWrites = Integer.MAX_VALUE;

        @SuppressWarnings("unchecked")
        MemoryBookStore(int count) {
            barrels = new java.util.List[count];
            for (int i = 0; i < count; i++) {
                barrels[i] = new java.util.ArrayList<>(java.util.Collections.nCopies(27, null));
            }
        }

        @Override
        public byte[] read(BarrelAllocation.Slot slot) {
            return barrels[slot.barrelId()].get(slot.slot());
        }

        @Override
        public void compareAndSet(BarrelAllocation.Slot slot, byte[] expected, byte[] replacement)
                throws IOException {
            if (remainingWrites == 0) {
                remainingWrites = Integer.MAX_VALUE;
                throw new IOException("Injected server disconnect");
            }
            remainingWrites--;
            byte[] actual = read(slot);
            if (!java.util.Arrays.equals(actual, expected)) {
                throw new IOException("Observed slot differs");
            }
            barrels[slot.barrelId()].set(slot.slot(), replacement == null ? null : replacement.clone());
        }

        @Override
        public java.util.List<byte[]> inspect(int barrelId) {
            return barrels[barrelId].stream().map(value -> value == null ? null : value.clone()).toList();
        }

        void failAfter(int successfulWrites) {
            remainingWrites = successfulWrites;
        }
    }
}
