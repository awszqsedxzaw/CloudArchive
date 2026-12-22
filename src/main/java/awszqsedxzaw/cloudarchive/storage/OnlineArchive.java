package awszqsedxzaw.cloudarchive.storage;

import awszqsedxzaw.cloudarchive.storage.BarrelAllocation.Role;
import awszqsedxzaw.cloudarchive.storage.BarrelAllocation.Slot;
import awszqsedxzaw.cloudarchive.storage.PagedIndex.Ref;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Single-writer archive service. Call from a worker thread with exclusive access
 * to its BookStore. Every publication reads back staged books before committing.
 */
public final class OnlineArchive {
    public static final int BOOK_BYTES = 64 * 1024;
    public static final int USED_SLOTS = 27;
    private static final int MAX_BARRELS = 100_000;
    private static final UUID ROOT_ID = new UUID(0, 0);
    private final BookStore store;
    private final Path tasks;
    private Header header;
    private Commit commit;
    private byte[] commitBytes;
    private Ref root;
    private PagedIndex catalog;

    public OnlineArchive(BookStore store, Path tasks) throws IOException {
        this.store = store;
        this.tasks = tasks.toAbsolutePath().normalize();
        safeAncestors(this.tasks);
        Files.createDirectories(this.tasks);
    }

    public UUID archiveId() {
        return header.id;
    }

    public long version() {
        return commit.version;
    }

    public void initialize(int barrelCount) throws IOException {
        if (barrelCount < 3 || barrelCount > MAX_BARRELS) {
            throw new IOException("Initialization needs 3 to " + MAX_BARRELS + " explicitly selected barrels");
        }
        for (int barrel = 0; barrel < barrelCount; barrel++) {
            List<byte[]> slots = store.inspect(barrel);
            if (slots.size() != 27 || slots.stream().anyMatch(item -> item != null)) {
                throw new IOException("Initialization requires completely empty existing barrels");
            }
        }
        header = new Header(UUID.randomUUID(), BOOK_BYTES, USED_SLOTS);
        root = null;
        commit = new Commit(0, 1, "0".repeat(64));
        commitBytes = null;
        Transaction transaction = new Transaction(UUID.randomUUID(), barrelCount);
        transaction.roles.put(1, Role.METADATA);
        transaction.roles.put(2, Role.DATA);
        transaction.index.put(nodeKey(ROOT_ID), encodeNode(new Node(ROOT_ID, ROOT_ID, "", true, 0, "")));
        transaction.publish(true);
        mount();
    }

    public void mount() throws IOException {
        header = decodeHeader(required(store.read(new Slot(0, 0))));
        commitBytes = required(store.read(new Slot(0, 3)));
        commit = decodeCommit(commitBytes);
        Descriptor descriptor = decodeDescriptor(required(store.read(new Slot(0, commit.descriptor))));
        if (!descriptor.archiveId.equals(header.id) || descriptor.version != commit.version
                || !ContentBlockCodec.sha256(encodeDescriptor(descriptor)).equals(commit.hash)) {
            throw new IOException("Commit record does not select a valid archive root");
        }
        root = descriptor.root;
        catalog = new PagedIndex(readOnlyPages(), root);
        Node directory = node(ROOT_ID);
        if (!directory.directory || !directory.id.equals(ROOT_ID)) {
            throw new IOException("Archive root directory is invalid");
        }
    }

    public List<Node> list(String path) throws IOException {
        Node directory = resolve(path);
        if (!directory.directory) {
            return List.of(directory);
        }
        List<Node> result = new ArrayList<>();
        catalog.scan(childPrefix(directory.id), (key, value) -> result.add(node(decodeId(value))));
        return List.copyOf(result);
    }

    public boolean exists(String path) throws IOException {
        return optionalResolve(node(ROOT_ID), normalize(path)) != null;
    }

    public void mkdir(String path) throws IOException {
        Transaction transaction = begin();
        Parent target = parent(path);
        if (child(target.directory.id, target.name) != null) {
            throw new IOException("Directory destination already exists");
        }
        transaction.addNode(new Node(UUID.randomUUID(), target.directory.id, target.name, true, 0, ""));
        transaction.publish(false);
        mount();
    }

    public void rename(String path, String name) throws IOException {
        ArchiveTree.validateName(name);
        Node source = resolve(path);
        Node parent = node(source.parent);
        moveNode(source, parent, name);
    }

    public void move(String sourcePath, String destinationPath) throws IOException {
        Parent target = parent(destinationPath);
        moveNode(resolve(sourcePath), target.directory, target.name);
    }

    private void moveNode(Node source, Node parent, String name) throws IOException {
        if (source.id.equals(ROOT_ID)) {
            throw new IOException("The archive root cannot be moved or renamed");
        }
        Node existing = child(parent.id, name);
        if (existing != null && !existing.id.equals(source.id)) {
            throw new IOException("Move destination already exists");
        }
        Node ancestor = parent;
        for (int depth = 0; !ancestor.id.equals(ROOT_ID); depth++) {
            if (depth >= 256 || ancestor.id.equals(source.id)) {
                throw new IOException("Directory move creates a cycle or exceeds the depth limit");
            }
            ancestor = node(ancestor.parent);
        }
        Transaction transaction = begin();
        transaction.index.put(childKey(source.parent, source.name), null);
        transaction.addNode(new Node(source.id, parent.id, name, source.directory, source.size, source.sha256));
        transaction.publish(false);
        mount();
    }

    public void delete(String path) throws IOException {
        Node target = resolve(path);
        if (target.id.equals(ROOT_ID)) {
            throw new IOException("The archive root cannot be deleted");
        }
        Transaction transaction = begin();
        transaction.removeTree(target, 0);
        transaction.publish(false);
        mount();
    }

    public void includeBarrels(int totalBarrels) throws IOException {
        Transaction transaction = begin();
        if (totalBarrels <= transaction.barrelCount || totalBarrels > MAX_BARRELS) {
            throw new IOException("New barrel count must grow the explicitly selected archive region");
        }
        for (int barrel = transaction.barrelCount; barrel < totalBarrels; barrel++) {
            List<byte[]> slots = store.inspect(barrel);
            if (slots.size() != 27 || slots.stream().anyMatch(item -> item != null)) {
                throw new IOException("Additional barrels must already exist and be completely empty");
            }
            transaction.roles.put(barrel, Role.FREE);
        }
        transaction.barrelCount = totalBarrels;
        transaction.publish(false);
        mount();
    }

    public UploadPlan planUpload(Path source, String destination, boolean mirror) throws IOException {
        Node target = resolve(destination);
        if (!target.directory) {
            throw new IOException("Upload destination must be a directory");
        }
        Snapshot snapshot = snapshot(source);
        if (mirror && !snapshot.directory) {
            throw new IOException("Mirror synchronization requires a directory source");
        }
        int[] counts = new int[3];
        Set<String> incoming = new HashSet<>(snapshot.entries.keySet());
        for (Source entry : snapshot.entries.values()) {
            Node existing = optionalResolve(target, entry.relative);
            if (existing != null && existing.directory != entry.directory) {
                throw new IOException("File and directory type conflict at " + entry.relative);
            }
            counts[existing == null ? 0 : 1]++;
        }
        if (mirror) {
            walk(target, "", (path, entry) -> {
                if (!incoming.contains(path)) {
                    counts[2]++;
                }
            }, 0);
        }
        String token = ContentBlockCodec.sha256((header.id + "\n" + version() + "\n" + target.id
                + "\n" + mirror + "\n" + snapshot.fingerprint).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new UploadPlan(snapshot.root, destination, mirror, version(), snapshot.fingerprint,
                token, counts[0], counts[1], counts[2]);
    }

    public UUID upload(UploadPlan plan, String confirmation) throws IOException {
        UploadPlan current = planUpload(plan.source, plan.destination, plan.mirror);
        if (!current.equals(plan) || plan.mirror && !plan.confirmation.equals(confirmation)) {
            throw new IOException("Upload plan or source changed, or mirror confirmation is missing");
        }
        Snapshot snapshot = snapshot(plan.source);
        Transaction transaction = begin();
        transaction.saveSourcePlan(plan, snapshot);
        Map<String, UUID> directories = new HashMap<>();
        Node target = resolve(plan.destination);
        directories.put("", target.id);
        Set<String> names = new HashSet<>();
        for (Source source : snapshot.entries.values()) {
            names.add(source.relative);
            String parentPath = parentPath(source.relative);
            UUID parentId = directories.get(parentPath);
            if (parentId == null) {
                throw new IOException("Source parent directory was not enumerated");
            }
            Node existing = optionalResolve(target, source.relative);
            UUID id = existing == null ? UUID.randomUUID() : existing.id;
            if (source.directory) {
                transaction.addNode(new Node(id, parentId, fileName(source.relative), true, 0, ""));
                directories.put(source.relative, id);
            } else {
                transaction.stageFile(source, id, parentId, fileName(source.relative));
            }
        }
        if (plan.mirror) {
            List<Node> remove = new ArrayList<>();
            walk(target, "", (path, entry) -> {
                if (!names.contains(path)) {
                    remove.add(entry);
                }
            }, 0);
            for (Node entry : remove) {
                transaction.index.put(nodeKey(entry.id), null);
                transaction.index.put(childKey(entry.parent, entry.name), null);
                transaction.removeFileRefs(entry.id);
            }
        }
        if (!snapshot(plan.source).fingerprint.equals(snapshot.fingerprint)) {
            throw new IOException("Source listing or attributes changed while staging");
        }
        transaction.publish(false);
        mount();
        return transaction.id;
    }

    public void download(String path, Path destination) throws IOException {
        Node selected = resolve(path);
        Path output = destination.toAbsolutePath().normalize();
        safeAncestors(output);
        if (selected.directory) {
            if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Directory download requires a new output path");
            }
            Path temporary = output.resolveSibling(output.getFileName() + ".cloudarchive-" + selected.id);
            Files.createDirectories(temporary);
            walk(selected, "", (relative, entry) -> {
                Path local = temporary.resolve(relative).normalize();
                if (!local.startsWith(temporary)) {
                    throw new IOException("Archive entry escapes its download directory");
                }
                if (entry.directory) {
                    Files.createDirectories(local);
                } else {
                    downloadFile(entry, local);
                }
            }, 0);
            Files.move(temporary, output);
        } else {
            downloadFile(selected, output);
        }
    }

    private void downloadFile(Node file, Path destination) throws IOException {
        safeAncestors(destination);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Download output already exists");
        }
        Files.createDirectories(destination.toAbsolutePath().getParent());
        Path temporary = destination.resolveSibling(destination.getFileName() + ".cloudarchive-" + file.id + ".part");
        Path progress = temporary.resolveSibling(temporary.getFileName() + ".resume");
        String identity = header.id + "/" + file.id + "/" + file.size + "/" + file.sha256;
        if (Files.exists(progress, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.readString(progress).equals(identity)) {
                throw new IOException("Download resume identity differs");
            }
        } else {
            if (Files.exists(temporary, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Unrecognized download temporary file");
            }
            Files.writeString(progress, identity, StandardOpenOption.CREATE_NEW);
        }
        safeAncestors(temporary);
        try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.CREATE,
                StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            MessageDigest digest = newDigest();
            long[] written = {0};
            catalog.scan(filePrefix(file.id), (key, value) -> {
                String blockKey = decodeText(value);
                Block block = readBlock(catalog, blockKey);
                byte[] raw = readRawBlock(block);
                long offset = written[0];
                if (output.size() >= offset + raw.length) {
                    java.nio.ByteBuffer previous = java.nio.ByteBuffer.allocate(raw.length);
                    output.position(offset);
                    while (previous.hasRemaining() && output.read(previous) != -1) {
                        // Compare resumed bytes with the verified remote block.
                    }
                    if (!Arrays.equals(previous.array(), raw)) {
                        throw new IOException("Previously downloaded bytes failed verification");
                    }
                } else {
                    output.truncate(offset).position(offset);
                    java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(raw);
                    while (bytes.hasRemaining()) {
                        output.write(bytes);
                    }
                    output.force(false);
                }
                digest.update(raw);
                written[0] = Math.addExact(offset, raw.length);
            });
            if (written[0] != file.size || !HexFormat.of().formatHex(digest.digest()).equals(file.sha256)) {
                throw new IOException("Downloaded file length or SHA-256 differs");
            }
            output.truncate(file.size);
            output.force(true);
        }
        Files.move(temporary, destination);
        Files.delete(progress);
    }

    public void verify(String path) throws IOException {
        Node selected = resolve(path);
        EntryVisitor verify = (ignored, file) -> {
            if (file.directory) {
                return;
            }
            MessageDigest digest = newDigest();
            long[] count = {0};
            catalog.scan(filePrefix(file.id), (key, value) -> {
                byte[] raw = readRawBlock(readBlock(catalog, decodeText(value)));
                digest.update(raw);
                count[0] = Math.addExact(count[0], raw.length);
            });
            if (count[0] != file.size || !HexFormat.of().formatHex(digest.digest()).equals(file.sha256)) {
                throw new IOException("File verification failed at " + file.name);
            }
        };
        if (selected.directory) {
            walk(selected, "", verify, 0);
        } else {
            verify.accept(path, selected);
        }
    }

    public List<UUID> pendingTasks() throws IOException {
        try (var directories = Files.list(tasks)) {
            return directories.filter(Files::isDirectory)
                    .filter(path -> Files.exists(path.resolve("publication")))
                    .map(path -> UUID.fromString(path.getFileName().toString())).toList();
        }
    }

    public void resume(UUID taskId) throws IOException {
        Path directory = taskDirectory(taskId);
        Publication publication = readPublication(directory);
        if (header != null && !publication.archiveId.equals(header.id)) {
            throw new IOException("Task belongs to another storage archive");
        }
        byte[] observed = store.read(new Slot(0, 3));
        byte[] desiredCommit = encodeCommit(publication.commit);
        if (Arrays.equals(observed, desiredCommit)) {
            mount();
            finishTask(directory);
            return;
        }
        if (!Arrays.equals(observed, publication.previousCommit)) {
            throw new IOException("Task base commit changed, stopping resume and reclamation");
        }
        if (store.read(new Slot(0, 0)) == null) {
            store.compareAndSet(new Slot(0, 0), null,
                    encodeHeader(new Header(publication.archiveId, BOOK_BYTES, USED_SLOTS)));
        }
        recheckSource(directory);
        for (Path file : stagedBooks(directory)) {
            Slot slot = parseSlot(file);
            byte[] desired = Files.readAllBytes(file);
            byte[] actual = store.read(slot);
            if (!Arrays.equals(actual, desired)) {
                if (actual != null) {
                    throw new IOException("Pending target slot contains unexpected contents");
                }
                store.compareAndSet(slot, null, desired);
            }
            requireBytes(desired, store.read(slot));
        }
        recheckSource(directory);
        if (!Arrays.equals(store.read(new Slot(0, 3)), publication.previousCommit)) {
            throw new IOException("Archive changed while resuming");
        }
        byte[] descriptor = encodeDescriptor(publication.descriptor);
        Slot rootSlot = new Slot(0, publication.commit.descriptor);
        byte[] priorDescriptor = store.read(rootSlot);
        if (!Arrays.equals(priorDescriptor, descriptor)) {
            store.compareAndSet(rootSlot, publication.previousDescriptor, descriptor);
        }
        requireBytes(descriptor, store.read(rootSlot));
        store.compareAndSet(new Slot(0, 3), publication.previousCommit, desiredCommit);
        requireBytes(desiredCommit, store.read(new Slot(0, 3)));
        mount();
        finishTask(directory);
    }

    public void cancel(UUID taskId) throws IOException {
        mount();
        Path directory = taskDirectory(taskId);
        Publication publication = readPublication(directory);
        if (!publication.archiveId.equals(header.id)) {
            throw new IOException("Task belongs to another archive");
        }
        byte[] observed = required(store.read(new Slot(0, 3)));
        if (Arrays.equals(observed, encodeCommit(publication.commit))) {
            finishTask(directory);
            return;
        }
        if (!Arrays.equals(observed, publication.previousCommit)) {
            throw new IOException("Cannot determine task commit state");
        }
        Set<Slot> live = liveBooks(catalog);
        for (Path file : stagedBooks(directory)) {
            Slot slot = parseSlot(file);
            if (!live.contains(slot)) {
                byte[] expected = Files.readAllBytes(file);
                byte[] actual = store.read(slot);
                if (actual != null) {
                    requireBytes(expected, actual);
                    store.compareAndSet(slot, expected, null);
                }
            }
        }
        finishTask(directory);
    }

    public int reclaim() throws IOException {
        mount();
        if (!pendingTasks().isEmpty()) {
            throw new IOException("Resume or cancel pending tasks before reclaiming");
        }
        Path ownership = tasks.resolve("owned-" + header.id);
        Files.createDirectories(ownership);
        Set<Slot> live = liveBooks(catalog);
        int reclaimed = 0;
        try (var files = Files.list(ownership)) {
            for (Path file : files.toList()) {
                Slot slot = parseSlot(file);
                if (live.contains(slot)) {
                    continue;
                }
                byte[] expectedHash = Files.readAllBytes(file);
                byte[] actual = store.read(slot);
                if (actual != null) {
                    if (!ContentBlockCodec.sha256(actual).equals(new String(expectedHash,
                            java.nio.charset.StandardCharsets.US_ASCII))) {
                        throw new IOException("Unreferenced slot was modified externally, stopping reclamation");
                    }
                    store.compareAndSet(slot, actual, null);
                }
                Files.delete(file);
                reclaimed++;
            }
        }
        return reclaimed;
    }

    private Transaction begin() throws IOException {
        requireBytes(commitBytes, store.read(new Slot(0, 3)));
        if (!pendingTasks().isEmpty()) {
            throw new IOException("A pending upload must be resumed or cancelled first");
        }
        return new Transaction(UUID.randomUUID(), 0);
    }

    private PagedIndex.Pages readOnlyPages() {
        return new PagedIndex.Pages() {
            @Override
            public byte[] read(Ref reference) throws IOException {
                return required(store.read(reference.slot()));
            }

            @Override
            public Ref write(byte[] bytes) throws IOException {
                throw new IOException("Read-only metadata view");
            }
        };
    }

    private Set<Slot> liveBooks(PagedIndex index) throws IOException {
        Set<Slot> live = new HashSet<>();
        index.references(ref -> live.add(ref.slot()));
        Set<String> blocks = new HashSet<>();
        index.scan("U/", (key, value) -> blocks.add(decodeText(value)));
        for (String blockKey : blocks) {
            Block block = readBlock(index, blockKey);
            for (Range range : block.ranges) {
                live.add(range.slot);
            }
        }
        return live;
    }

    private byte[] readRawBlock(Block block) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (Range range : block.ranges) {
            byte[] book = required(store.read(range.slot));
            if (range.offset < 0 || range.length < 1 || range.offset > book.length - range.length) {
                throw new IOException("Data range lies outside its book");
            }
            bytes.write(book, range.offset, range.length);
        }
        return ContentBlockCodec.decode(new ContentBlockCodec.EncodedBlock(block.codec, block.rawLength,
                bytes.toByteArray(), block.rawHash, block.storedHash));
    }

    private Node resolve(String path) throws IOException {
        Node result = optionalResolve(node(ROOT_ID), normalize(path));
        if (result == null) {
            throw new IOException("Archive path does not exist");
        }
        return result;
    }

    private Node optionalResolve(Node start, String path) throws IOException {
        Node current = start;
        if (path.isEmpty()) {
            return current;
        }
        for (String part : normalize(path).split("/")) {
            if (!current.directory) {
                throw new IOException("An archive path component is a file");
            }
            current = child(current.id, part);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private Parent parent(String path) throws IOException {
        String normalized = normalize(path);
        if (normalized.isEmpty()) {
            throw new IOException("This operation cannot target the archive root");
        }
        Node parent = resolve(parentPath(normalized));
        if (!parent.directory) {
            throw new IOException("Parent path is not a directory");
        }
        return new Parent(parent, fileName(normalized));
    }

    private Node child(UUID parent, String name) throws IOException {
        byte[] id = catalog.get(childKey(parent, name));
        return id == null ? null : node(decodeId(id));
    }

    private Node node(UUID id) throws IOException {
        Node node = decodeNode(required(catalog.get(nodeKey(id))));
        if (!node.id.equals(id)) {
            throw new IOException("Node identity differs from its metadata key");
        }
        return node;
    }

    private void walk(Node directory, String prefix, EntryVisitor visitor, int depth) throws IOException {
        if (depth >= 128) {
            throw new IOException("Archive directory depth exceeds its bound");
        }
        List<Node> children = new ArrayList<>();
        catalog.scan(childPrefix(directory.id), (key, value) -> children.add(node(decodeId(value))));
        for (Node entry : children) {
            String relative = prefix.isEmpty() ? entry.name : prefix + "/" + entry.name;
            visitor.accept(relative, entry);
            if (entry.directory) {
                walk(entry, relative, visitor, depth + 1);
            }
        }
    }

    private final class Transaction implements PagedIndex.Pages {
        private final UUID id;
        private final Path directory;
        private final Map<Integer, Role> roles = new TreeMap<>();
        private final Set<Slot> reserved = new HashSet<>();
        private final Map<Slot, Boolean> empty = new HashMap<>();
        private final PagedIndex index;
        private final ByteArrayOutputStream dataBook = new ByteArrayOutputStream(BOOK_BYTES);
        private Slot dataSlot;
        private int barrelCount;
        private long diskBytes;
        private final Set<Slot> stagedMetadata = new HashSet<>();

        Transaction(UUID id, int initialBarrels) throws IOException {
            this.id = id;
            directory = taskDirectory(id);
            Files.createDirectory(directory);
            index = new PagedIndex(this, root);
            if (initialBarrels != 0) {
                barrelCount = initialBarrels;
                for (int barrel = 1; barrel < barrelCount; barrel++) {
                    roles.put(barrel, Role.FREE);
                }
            } else {
                byte[] count = required(index.get("C/barrels"));
                barrelCount = BinaryFormat.decode(count, 21, DataInputStream::readInt);
                if (barrelCount < 3 || barrelCount > MAX_BARRELS) {
                    throw new IOException("Barrel allocation count is invalid");
                }
                index.scanAll((key, value) -> {
                    if (!key.startsWith("A/")) {
                        return;
                    }
                    int barrel = Integer.parseInt(key.substring(2));
                    Role role = Role.values()[value[0]];
                    if (barrel < 1 || barrel >= barrelCount || role == Role.ORIGIN) {
                        throw new IOException("Barrel role entry is invalid");
                    }
                    roles.put(barrel, role);
                });
                if (roles.size() != barrelCount - 1) {
                    throw new IOException("Barrel allocation table is incomplete");
                }
                reserved.addAll(liveBooks(catalog));
            }
        }

        @Override
        public byte[] read(Ref reference) throws IOException {
            Path staged = directory.resolve(slotName(reference.slot()));
            return Files.exists(staged) ? Files.readAllBytes(staged) : required(store.read(reference.slot()));
        }

        @Override
        public Ref write(byte[] bytes) throws IOException {
            if (bytes.length > header.bookBytes) {
                throw new IOException("Metadata page exceeds the selected book capacity");
            }
            Slot slot = allocate(Role.METADATA);
            stage(slot, bytes);
            stagedMetadata.add(slot);
            return new Ref(slot, bytes.length, ContentBlockCodec.sha256(bytes));
        }

        @Override
        public void discard(Ref ref) throws IOException {
            if (stagedMetadata.remove(ref.slot())) {
                Path file = directory.resolve(slotName(ref.slot()));
                diskBytes -= Files.size(file);
                Files.delete(file);
                reserved.remove(ref.slot());
            }
        }

        private Slot allocate(Role role) throws IOException {
            for (int pass = 0; pass < 2; pass++) {
                for (int barrel = 1; barrel < barrelCount; barrel++) {
                    Role actual = roles.get(barrel);
                    if (actual != role && (pass == 0 || actual != Role.FREE)) {
                        continue;
                    }
                    if (!empty.containsKey(new Slot(barrel, 0))) {
                        List<byte[]> observed = store.inspect(barrel);
                        for (int slot = 0; slot < 27; slot++) {
                            empty.put(new Slot(barrel, slot), observed.get(slot) == null);
                        }
                    }
                    for (int slot = 0; slot < header.usedSlots; slot++) {
                        Slot candidate = new Slot(barrel, slot);
                        if (!reserved.contains(candidate) && Boolean.TRUE.equals(empty.get(candidate))) {
                            reserved.add(candidate);
                            roles.put(barrel, role);
                            return candidate;
                        }
                    }
                }
            }
            throw new IOException("Insufficient empty " + role + " book slots, add and include existing barrels");
        }

        private void stage(Slot slot, byte[] bytes) throws IOException {
            long budget = Long.getLong("cloudarchive.stagingBudgetBytes", 4L * 1024 * 1024 * 1024);
            diskBytes = Math.addExact(diskBytes, bytes.length);
            if (diskBytes > budget) {
                throw new IOException("Transfer staging disk budget exceeded");
            }
            atomicWrite(directory.resolve(slotName(slot)), bytes);
        }

        private void addNode(Node node) throws IOException {
            index.put(nodeKey(node.id), encodeNode(node));
            if (!node.id.equals(ROOT_ID)) {
                index.put(childKey(node.parent, node.name), encodeId(node.id));
            }
        }

        private void stageFile(Source source, UUID id, UUID parentId, String name) throws IOException {
            source.check();
            removeFileRefs(id);
            MessageDigest hash = newDigest();
            long offset = 0;
            try (InputStream input = Files.newInputStream(source.path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] raw;
                while ((raw = input.readNBytes(ContentBlockCodec.RAW_BLOCK_BYTES)).length != 0) {
                    hash.update(raw);
                    String key = "B/" + ContentBlockCodec.sha256(raw) + "/" + raw.length;
                    byte[] existing = index.get(key);
                    if (existing != null) {
                        Block old = readBlock(index, key);
                        boolean staged = old.ranges.stream().allMatch(range ->
                                directory.resolve(slotName(range.slot)).toFile().isFile()
                                        || range.slot.equals(dataSlot));
                        if (!staged) {
                            // A matching metadata record is followed by a verified data read.
                            byte[] verified = readRawBlock(old);
                            if (!Arrays.equals(verified, raw)) {
                                throw new IOException("Deduplication candidate differs from source content");
                            }
                        }
                    }
                    if (existing == null) {
                        ContentBlockCodec.EncodedBlock block = ContentBlockCodec.encode(raw);
                        byte[] stored = block.stored();
                        List<Range> ranges = new ArrayList<>();
                        for (int consumed = 0; consumed < stored.length;) {
                            if (dataSlot == null) {
                                dataSlot = allocate(Role.DATA);
                            }
                            int count = Math.min(header.bookBytes - dataBook.size(), stored.length - consumed);
                            ranges.add(new Range(dataSlot, dataBook.size(), count));
                            dataBook.write(stored, consumed, count);
                            consumed += count;
                            if (dataBook.size() == header.bookBytes) {
                                flushData();
                            }
                        }
                        saveBlock(key, new Block(block.codec(), block.rawLength(), block.rawSha256(),
                                block.storedSha256(), List.copyOf(ranges)));
                    }
                    index.put(filePrefix(id) + String.format(Locale.ROOT, "%020d", offset), text(key));
                    offset = Math.addExact(offset, raw.length);
                    if (offset > source.size) {
                        throw new IOException("Source file grew while staging");
                    }
                }
            }
            source.check();
            if (offset != source.size) {
                throw new IOException("Source length changed while staging");
            }
            addNode(new Node(id, parentId, name, false, offset, HexFormat.of().formatHex(hash.digest())));
        }

        private void saveBlock(String key, Block block) throws IOException {
            index.put(key, BinaryFormat.encode(30, output -> {
                output.writeByte(block.codec.ordinal());
                output.writeInt(block.rawLength);
                BinaryFormat.string(output, block.rawHash);
                BinaryFormat.string(output, block.storedHash);
                output.writeInt(block.ranges.size());
            }));
            for (int i = 0; i < block.ranges.size(); i++) {
                Range range = block.ranges.get(i);
                index.put(key + "/R/" + String.format(Locale.ROOT, "%04d", i), BinaryFormat.encode(31, output -> {
                    output.writeInt(range.slot.barrelId());
                    output.writeByte(range.slot.slot());
                    output.writeInt(range.offset);
                    output.writeInt(range.length);
                }));
            }
        }

        private void flushData() throws IOException {
            if (dataSlot != null) {
                stage(dataSlot, dataBook.toByteArray());
                dataBook.reset();
                dataSlot = null;
            }
        }

        private void removeFileRefs(UUID id) throws IOException {
            List<String> remove = new ArrayList<>();
            index.scan(filePrefix(id), (key, value) -> remove.add(key));
            for (String key : remove) {
                index.put(key, null);
            }
        }

        private void removeTree(Node node, int depth) throws IOException {
            if (depth > 128) {
                throw new IOException("Directory removal exceeds the depth limit");
            }
            if (node.directory) {
                List<UUID> children = new ArrayList<>();
                index.scan(childPrefix(node.id), (key, value) -> children.add(decodeId(value)));
                for (UUID child : children) {
                    removeTree(decodeNode(required(index.get(nodeKey(child)))), depth + 1);
                }
            } else {
                removeFileRefs(node.id);
            }
            index.put(nodeKey(node.id), null);
            index.put(childKey(node.parent, node.name), null);
        }

        private void saveSourcePlan(UploadPlan plan, Snapshot snapshot) throws IOException {
            atomicWrite(directory.resolve("source"), BinaryFormat.encode(50, output -> {
                BinaryFormat.string(output, plan.source.toString());
                BinaryFormat.string(output, snapshot.fingerprint);
            }));
        }

        private void publish(boolean initialize) throws IOException {
            flushData();
            pruneBlocks();
            index.put("C/barrels", BinaryFormat.encode(21, output -> output.writeInt(barrelCount)));
            Map<Integer, Role> persisted = new HashMap<>();
            while (!persisted.equals(roles)) {
                Map<Integer, Role> snapshot = new TreeMap<>(roles);
                for (var entry : snapshot.entrySet()) {
                    if (persisted.get(entry.getKey()) != entry.getValue()) {
                        index.put("A/" + entry.getKey(), new byte[] {(byte) entry.getValue().ordinal()});
                    }
                }
                persisted = snapshot;
            }
            Set<Slot> live = liveBooks(index);
            for (Path file : stagedBooks(directory)) {
                if (!live.contains(parseSlot(file))) {
                    Files.delete(file);
                }
            }
            int descriptorSlot = commit.descriptor == 1 ? 2 : 1;
            Descriptor descriptor = new Descriptor(header.id, commit.version + 1, index.root());
            byte[] rootBytes = encodeDescriptor(descriptor);
            Commit next = new Commit(descriptor.version, descriptorSlot, ContentBlockCodec.sha256(rootBytes));
            byte[] previousDescriptor = store.read(new Slot(0, descriptorSlot));
            Publication publication = new Publication(header.id, descriptor, next, commitBytes, previousDescriptor);
            atomicWrite(directory.resolve("publication"), encodePublication(publication));
            if (initialize) {
                store.compareAndSet(new Slot(0, 0), null, encodeHeader(header));
            }
            for (Path file : stagedBooks(directory)) {
                Slot slot = parseSlot(file);
                byte[] desired = Files.readAllBytes(file);
                store.compareAndSet(slot, null, desired);
                requireBytes(desired, store.read(slot));
            }
            recheckSource(directory);
            if (initialize) {
                if (store.read(new Slot(0, 3)) != null) {
                    throw new IOException("Origin commit slot changed during initialization");
                }
            } else {
                requireBytes(commitBytes, store.read(new Slot(0, 3)));
            }
            store.compareAndSet(new Slot(0, descriptorSlot), previousDescriptor, rootBytes);
            requireBytes(rootBytes, store.read(new Slot(0, descriptorSlot)));
            byte[] nextBytes = encodeCommit(next);
            store.compareAndSet(new Slot(0, 3), commitBytes, nextBytes);
            requireBytes(nextBytes, store.read(new Slot(0, 3)));
            finishTask(directory);
        }

        private void pruneBlocks() throws IOException {
            Set<String> used = new HashSet<>();
            index.scan("U/", (key, value) -> used.add(decodeText(value)));
            List<String> remove = new ArrayList<>();
            index.scan("B/", (key, value) -> {
                int range = key.indexOf("/R/");
                String blockKey = range < 0 ? key : key.substring(0, range);
                if (!used.contains(blockKey)) {
                    remove.add(key);
                }
            });
            for (String key : remove) {
                index.put(key, null);
            }
        }
    }

    private static Block readBlock(PagedIndex index, String key) throws IOException {
        BlockHeader header = BinaryFormat.decode(required(index.get(key)), 30, input -> {
            int codec = input.readUnsignedByte();
            int length = input.readInt();
            String raw = BinaryFormat.string(input);
            String stored = BinaryFormat.string(input);
            int count = input.readInt();
            if (codec > 1 || length < 1 || length > ContentBlockCodec.RAW_BLOCK_BYTES || count < 1 || count > 128) {
                throw new IOException("Invalid content block header");
            }
            return new BlockHeader(ContentBlockCodec.Codec.values()[codec], length, raw, stored, count);
        });
        List<Range> ranges = new ArrayList<>();
        for (int i = 0; i < header.count; i++) {
            ranges.add(BinaryFormat.decode(required(index.get(key + "/R/" + String.format(Locale.ROOT, "%04d", i))),
                    31, input -> new Range(new Slot(input.readInt(), input.readUnsignedByte()),
                            input.readInt(), input.readInt())));
        }
        return new Block(header.codec, header.rawLength, header.rawHash, header.storedHash, ranges);
    }

    private Snapshot snapshot(Path input) throws IOException {
        Path root = input.toAbsolutePath().normalize();
        safeAncestors(root);
        BasicFileAttributes attributes = attributes(root);
        Map<String, Source> entries = new TreeMap<>();
        if (attributes.isDirectory()) {
            try (var paths = Files.walk(root)) {
                var iterator = paths.iterator();
                while (iterator.hasNext()) {
                    Path path = iterator.next();
                    if (path.equals(root)) {
                        continue;
                    }
                    String relative = root.relativize(path).toString().replace('\\', '/');
                    normalize(relative);
                    entries.put(relative, source(path, relative));
                    if (entries.size() > 100_000 || path.getNameCount() - root.getNameCount() > 128) {
                        throw new IOException("Source task exceeds the enumeration bound");
                    }
                }
            }
        } else {
            entries.put(root.getFileName().toString(), source(root, root.getFileName().toString()));
        }
        Set<String> folded = new HashSet<>();
        MessageDigest digest = newDigest();
        digest.update((root + "\0" + attributes.isDirectory() + "\0" + attributes.lastModifiedTime()
                + "\0" + attributes.fileKey()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (Source entry : entries.values()) {
            if (!folded.add(entry.relative.toLowerCase(Locale.ROOT))) {
                throw new IOException("Source contains case-conflicting paths");
            }
            digest.update((entry.relative + "\0" + entry.directory + "\0" + entry.size + "\0"
                    + entry.modified + "\0" + entry.fileKey + "\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return new Snapshot(root, attributes.isDirectory(), entries, HexFormat.of().formatHex(digest.digest()));
    }

    private static Source source(Path path, String relative) throws IOException {
        BasicFileAttributes attributes = attributes(path);
        return new Source(path, relative, attributes.isDirectory(), attributes.isDirectory() ? 0 : attributes.size(),
                attributes.lastModifiedTime().toMillis(), String.valueOf(attributes.fileKey()));
    }

    private void recheckSource(Path directory) throws IOException {
        Path source = directory.resolve("source");
        if (Files.exists(source)) {
            String[] identity = BinaryFormat.decode(Files.readAllBytes(source), 50,
                    input -> new String[] {BinaryFormat.string(input), BinaryFormat.string(input)});
            if (!snapshot(Path.of(identity[0])).fingerprint.equals(identity[1])) {
                throw new IOException("Source identity, listing or attributes changed, regenerate the upload plan");
            }
        }
    }

    private Path taskDirectory(UUID id) throws IOException {
        Path directory = tasks.resolve(id.toString());
        safeAncestors(directory);
        return directory;
    }

    private void finishTask(Path directory) throws IOException {
        Path ownership = tasks.resolve("owned-" + header.id);
        Files.createDirectories(ownership);
        for (Path file : stagedBooks(directory)) {
            atomicWrite(ownership.resolve(file.getFileName()), ContentBlockCodec.sha256(Files.readAllBytes(file))
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Unexpected file in transfer task directory");
                }
                Files.delete(file);
            }
        }
        Files.delete(directory);
    }

    private static List<Path> stagedBooks(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.filter(path -> path.getFileName().toString().startsWith("book-"))
                    .sorted(Comparator.comparing(Path::toString)).toList();
        }
    }

    private static String slotName(Slot slot) {
        return "book-" + slot.barrelId() + "-" + slot.slot();
    }

    private static Slot parseSlot(Path file) throws IOException {
        try {
            String[] parts = file.getFileName().toString().split("-");
            if (parts.length != 3 || !parts[0].equals("book")) {
                throw new IOException("Invalid staged book filename");
            }
            return new Slot(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid staged book address", exception);
        }
    }

    private Publication readPublication(Path directory) throws IOException {
        return BinaryFormat.decode(Files.readAllBytes(directory.resolve("publication")), 42, input -> {
            UUID id = BinaryFormat.uuid(input);
            Descriptor descriptor = decodeDescriptor(readBytes(input));
            Commit commit = decodeCommit(readBytes(input));
            return new Publication(id, descriptor, commit, readNullableBytes(input), readNullableBytes(input));
        });
    }

    private static byte[] encodePublication(Publication value) throws IOException {
        return BinaryFormat.encode(42, output -> {
            BinaryFormat.uuid(output, value.archiveId);
            writeBytes(output, encodeDescriptor(value.descriptor));
            writeBytes(output, encodeCommit(value.commit));
            writeNullableBytes(output, value.previousCommit);
            writeNullableBytes(output, value.previousDescriptor);
        });
    }

    private static byte[] encodeHeader(Header value) throws IOException {
        return BinaryFormat.encode(1, output -> {
            BinaryFormat.uuid(output, value.id);
            output.writeInt(value.bookBytes);
            output.writeInt(value.usedSlots);
            output.writeInt(ContentBlockCodec.RAW_BLOCK_BYTES);
            output.writeInt(8);
        });
    }

    private static Header decodeHeader(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 1, input -> {
            UUID id = BinaryFormat.uuid(input);
            int capacity = input.readInt();
            int slots = input.readInt();
            if (capacity != BOOK_BYTES || slots != USED_SLOTS
                    || input.readInt() != ContentBlockCodec.RAW_BLOCK_BYTES || input.readInt() != 8) {
                throw new IOException("Unsupported archive layout or encoding parameters");
            }
            return new Header(id, capacity, slots);
        });
    }

    private static byte[] encodeDescriptor(Descriptor value) throws IOException {
        return BinaryFormat.encode(2, output -> {
            BinaryFormat.uuid(output, value.archiveId);
            output.writeLong(value.version);
            value.root.write(output);
        });
    }

    private static Descriptor decodeDescriptor(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 2,
                input -> new Descriptor(BinaryFormat.uuid(input), input.readLong(), Ref.read(input)));
    }

    private static byte[] encodeCommit(Commit value) throws IOException {
        return BinaryFormat.encode(3, output -> {
            output.writeLong(value.version);
            output.writeByte(value.descriptor);
            BinaryFormat.string(output, value.hash);
        });
    }

    private static Commit decodeCommit(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 3, input -> {
            Commit commit = new Commit(input.readLong(), input.readUnsignedByte(), BinaryFormat.string(input));
            if (commit.version < 1 || commit.descriptor < 1 || commit.descriptor > 2
                    || !commit.hash.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid archive commit record");
            }
            return commit;
        });
    }

    private static byte[] encodeNode(Node node) throws IOException {
        return BinaryFormat.encode(20, output -> {
            BinaryFormat.uuid(output, node.id);
            BinaryFormat.uuid(output, node.parent);
            BinaryFormat.string(output, node.name);
            output.writeBoolean(node.directory);
            output.writeLong(node.size);
            BinaryFormat.string(output, node.sha256);
        });
    }

    private static Node decodeNode(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 20, input -> {
            Node node = new Node(BinaryFormat.uuid(input), BinaryFormat.uuid(input), BinaryFormat.string(input),
                    input.readBoolean(), input.readLong(), BinaryFormat.string(input));
            if (!node.id.equals(ROOT_ID)) {
                ArchiveTree.validateName(node.name);
            }
            if (node.size < 0 || node.directory && (node.size != 0 || !node.sha256.isEmpty())
                    || !node.directory && !node.sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid file node metadata");
            }
            return node;
        });
    }

    private static String normalize(String path) throws IOException {
        if (path == null || path.startsWith("/") || path.startsWith("\\") || path.indexOf(':') >= 0) {
            throw new IOException("Archive paths must be relative");
        }
        String normalized = path.replace('\\', '/');
        if (normalized.isEmpty()) {
            return "";
        }
        String[] parts = normalized.split("/", -1);
        for (String part : parts) {
            ArchiveTree.validateName(part);
        }
        if (parts.length > 128) {
            throw new IOException("Archive path exceeds its depth limit");
        }
        return normalized;
    }

    private static String parentPath(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String childPrefix(UUID id) {
        return "D/" + id + "/";
    }

    private static String childKey(UUID id, String name) {
        return childPrefix(id) + name.toLowerCase(Locale.ROOT);
    }

    private static String nodeKey(UUID id) {
        return "N/" + id;
    }

    private static String filePrefix(UUID id) {
        return "U/" + id + "/";
    }

    private static byte[] encodeId(UUID id) throws IOException {
        return BinaryFormat.encode(22, output -> BinaryFormat.uuid(output, id));
    }

    private static UUID decodeId(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 22, BinaryFormat::uuid);
    }

    private static byte[] text(String text) throws IOException {
        return BinaryFormat.encode(23, output -> BinaryFormat.string(output, text));
    }

    private static String decodeText(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 23, BinaryFormat::string);
    }

    private static byte[] required(byte[] bytes) throws IOException {
        if (bytes == null) {
            throw new IOException("Required archive book or metadata entry is missing");
        }
        return bytes;
    }

    private static void requireBytes(byte[] expected, byte[] actual) throws IOException {
        if (!Arrays.equals(expected, actual)) {
            throw new IOException("Observed server state differs from the expected bytes");
        }
    }

    public static void atomicWrite(Path path, byte[] bytes) throws IOException {
        safeAncestors(path);
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        safeAncestors(temporary);
        try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                output.write(buffer);
            }
            output.force(true);
        }
        try {
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static byte[] readBytes(DataInputStream input) throws IOException {
        int length = BinaryFormat.count(input, BinaryFormat.MAX_RECORD);
        return input.readNBytes(length);
    }

    private static byte[] readNullableBytes(DataInputStream input) throws IOException {
        return input.readBoolean() ? readBytes(input) : null;
    }

    private static void writeBytes(DataOutputStream output, byte[] bytes) throws IOException {
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static void writeNullableBytes(DataOutputStream output, byte[] bytes) throws IOException {
        output.writeBoolean(bytes != null);
        if (bytes != null) {
            writeBytes(output, bytes);
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther()
                || !attributes.isDirectory() && !attributes.isRegularFile()) {
            throw new IOException("Links and special files are unsupported");
        }
        return attributes;
    }

    private static void safeAncestors(Path path) throws IOException {
        for (Path current = path.toAbsolutePath().normalize(); current != null; current = current.getParent()) {
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic link in local archive path");
            }
        }
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record Node(UUID id, UUID parent, String name, boolean directory, long size, String sha256) {
    }

    public record UploadPlan(Path source, String destination, boolean mirror, long version,
                             String sourceFingerprint, String confirmation, int added, int replaced, int deleted) {
    }

    private record Header(UUID id, int bookBytes, int usedSlots) {
    }

    private record Commit(long version, int descriptor, String hash) {
    }

    private record Descriptor(UUID archiveId, long version, Ref root) {
    }

    private record Publication(UUID archiveId, Descriptor descriptor, Commit commit,
                               byte[] previousCommit, byte[] previousDescriptor) {
    }

    private record Parent(Node directory, String name) {
    }

    private record Range(Slot slot, int offset, int length) {
    }

    private record Block(ContentBlockCodec.Codec codec, int rawLength, String rawHash,
                         String storedHash, List<Range> ranges) {
    }

    private record BlockHeader(ContentBlockCodec.Codec codec, int rawLength, String rawHash,
                               String storedHash, int count) {
    }

    private record Snapshot(Path root, boolean directory, Map<String, Source> entries, String fingerprint) {
    }

    private record Source(Path path, String relative, boolean directory, long size, long modified, String fileKey) {
        void check() throws IOException {
            safeAncestors(path);
            if (!equals(source(path, relative))) {
                throw new IOException("Source identity or attributes changed");
            }
        }
    }

    @FunctionalInterface
    private interface EntryVisitor {
        void accept(String relative, Node entry) throws IOException;
    }
}
