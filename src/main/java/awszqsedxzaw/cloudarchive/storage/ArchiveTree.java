package awszqsedxzaw.cloudarchive.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ArchiveTree {
    private final UUID archiveId;
    private final long version;
    private final Map<UUID, Entry> entries;

    public ArchiveTree(UUID archiveId, long version, Map<UUID, Entry> entries) throws IOException {
        this.archiveId = archiveId;
        this.version = version;
        this.entries = Map.copyOf(entries);
        validate();
    }

    public static ArchiveTree empty(UUID archiveId) {
        try {
            UUID root = new UUID(0, 0);
            return new ArchiveTree(archiveId, 0, Map.of(root, Entry.directory(root, null, "")));
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public UUID archiveId() {
        return archiveId;
    }

    public long version() {
        return version;
    }

    public Map<UUID, Entry> entries() {
        return entries;
    }

    public List<Entry> children(UUID directoryId) throws IOException {
        requireDirectory(directoryId);
        return entries.values().stream()
                .filter(entry -> directoryId.equals(entry.parentId()))
                .sorted(Comparator.comparing(entry -> entry.name().toLowerCase(Locale.ROOT)))
                .toList();
    }

    public Entry resolve(String path) throws IOException {
        UUID current = rootId();
        if (path.isEmpty() || path.equals("/")) {
            return entries.get(current);
        }
        if (path.startsWith("/") || path.indexOf(':') >= 0) {
            throw new IOException("Archive paths must be relative");
        }
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            validateName(part);
            current = child(current, part).id();
        }
        return entries.get(current);
    }

    public ArchiveTree createDirectory(String path) throws IOException {
        return mutateWithParent(path, (next, parent, name) -> {
            if (findChild(next, parent.id(), name) != null) {
                throw new IOException("An entry already exists at the directory destination");
            }
            UUID id = UUID.randomUUID();
            next.put(id, Entry.directory(id, parent.id(), name));
        });
    }

    public ArchiveTree putFile(String path, List<BlockReference> blocks, long size, String sha256)
            throws IOException {
        if (size < 0 || sha256 == null || sha256.length() != 64) {
            throw new IOException("Invalid file size or SHA-256");
        }
        long sum = 0;
        for (BlockReference block : blocks) {
            if (block.offset() < 0 || block.length() < 1) {
                throw new IOException("Invalid file block reference");
            }
            sum = Math.addExact(sum, block.length());
        }
        if (sum != size) {
            throw new IOException("File block references do not match its length");
        }
        return mutateWithParent(path, (next, parent, name) -> {
            Entry existing = findChild(parent.id(), name);
            if (existing != null && existing.directory()) {
                throw new IOException("A directory already exists at the file destination");
            }
            UUID id = existing == null ? UUID.randomUUID() : existing.id();
            if (existing != null) {
                next.remove(existing.id());
            }
            next.put(id, Entry.file(id, parent.id(), name, size, sha256, blocks));
        });
    }

    public ArchiveTree delete(String path) throws IOException {
        Entry entry = resolve(path);
        if (entry.parentId() == null) {
            throw new IOException("The archive root cannot be deleted");
        }
        Map<UUID, Entry> next = new HashMap<>(entries);
        ArrayDeque<UUID> remove = new ArrayDeque<>();
        remove.add(entry.id());
        while (!remove.isEmpty()) {
            UUID id = remove.removeFirst();
            next.values().stream().filter(candidate -> id.equals(candidate.parentId()))
                    .map(Entry::id).forEach(remove::addLast);
            next.remove(id);
        }
        return changed(next);
    }

    public ArchiveTree move(String source, String destination) throws IOException {
        Entry entry = resolve(source);
        if (entry.parentId() == null) {
            throw new IOException("The archive root cannot be moved");
        }
        ParentName target = parentAndName(destination);
        Entry parent = requireDirectory(target.parentPath());
        if (entry.directory() && isDescendant(parent.id(), entry.id())) {
            throw new IOException("A directory cannot be moved into itself");
        }
        Entry conflict = findChild(parent.id(), target.name());
        if (conflict != null) {
            throw new IOException("Move destination already exists");
        }
        Map<UUID, Entry> next = new HashMap<>(entries);
        next.put(entry.id(), entry.withLocation(parent.id(), target.name()));
        return changed(next);
    }

    public ArchiveTree rename(String path, String name) throws IOException {
        Entry entry = resolve(path);
        if (entry.parentId() == null) {
            throw new IOException("The archive root cannot be renamed");
        }
        validateName(name);
        Entry conflict = findChild(entry.parentId(), name);
        if (conflict != null && !conflict.id().equals(entry.id())) {
            throw new IOException("Rename destination already exists");
        }
        Map<UUID, Entry> next = new HashMap<>(entries);
        next.put(entry.id(), entry.withLocation(entry.parentId(), name));
        return changed(next);
    }

    public ArchiveTree mergeFrom(ArchiveTree source, String destinationPath, boolean mirror) throws IOException {
        Entry destination = resolve(destinationPath);
        if (!destination.directory()) {
            throw new IOException("Upload destination is not a directory");
        }
        Map<UUID, Entry> next = new HashMap<>(entries);
        mergeDirectory(source, source.rootId(), destination.id(), next, mirror);
        return changed(next);
    }

    private void mergeDirectory(ArchiveTree source, UUID sourceParent, UUID targetParent,
                                Map<UUID, Entry> target, boolean mirror) throws IOException {
        List<Entry> incoming = source.children(sourceParent);
        Set<String> incomingNames = new HashSet<>();
        for (Entry item : incoming) {
            incomingNames.add(key(item.name()));
            Entry existing = findChild(target, targetParent, item.name());
            if (existing != null && existing.directory() != item.directory()) {
                throw new IOException("File and directory conflict at " + item.name());
            }
            UUID targetId = existing == null ? UUID.randomUUID() : existing.id();
            if (existing != null && !item.directory()) {
                removeSubtree(target, existing.id());
            }
            Entry copied = item.copyAs(targetId, targetParent);
            target.put(targetId, copied);
            if (item.directory()) {
                mergeDirectory(source, item.id(), targetId, target, mirror);
            }
        }
        if (mirror) {
            List<Entry> remoteOnly = target.values().stream()
                    .filter(item -> targetParent.equals(item.parentId()))
                    .filter(item -> !incomingNames.contains(key(item.name())))
                    .toList();
            for (Entry entry : remoteOnly) {
                removeSubtree(target, entry.id());
            }
        }
    }

    private ArchiveTree mutateWithParent(String path, Mutation mutation) throws IOException {
        ParentName target = parentAndName(path);
        Entry parent = requireDirectory(target.parentPath());
        Map<UUID, Entry> next = new HashMap<>(entries);
        mutation.apply(next, parent, target.name());
        return changed(next);
    }

    private ArchiveTree changed(Map<UUID, Entry> updated) throws IOException {
        return new ArchiveTree(archiveId, Math.addExact(version, 1), updated);
    }

    private Entry requireDirectory(String path) throws IOException {
        return requireDirectory(resolve(path).id());
    }

    private Entry requireDirectory(UUID id) throws IOException {
        Entry entry = entries.get(id);
        if (entry == null || !entry.directory()) {
            throw new IOException("Parent directory does not exist");
        }
        return entry;
    }

    private Entry child(UUID parent, String name) throws IOException {
        Entry entry = findChild(parent, name);
        if (entry == null) {
            throw new IOException("Archive path does not exist: " + name);
        }
        return entry;
    }

    private Entry findChild(UUID parent, String name) {
        return findChild(entries, parent, name);
    }

    private static Entry findChild(Map<UUID, Entry> entries, UUID parent, String name) {
        String normalized = key(name);
        return entries.values().stream().filter(entry -> parent.equals(entry.parentId()))
                .filter(entry -> key(entry.name()).equals(normalized)).findFirst().orElse(null);
    }

    private UUID rootId() throws IOException {
        return entries.values().stream().filter(entry -> entry.parentId() == null)
                .map(Entry::id).findFirst().orElseThrow(() -> new IOException("Archive root is missing"));
    }

    private boolean isDescendant(UUID candidate, UUID ancestor) {
        UUID current = candidate;
        while (current != null) {
            if (current.equals(ancestor)) {
                return true;
            }
            Entry entry = entries.get(current);
            current = entry == null ? null : entry.parentId();
        }
        return false;
    }

    private ParentName parentAndName(String path) throws IOException {
        Path normalized = Path.of(path.replace('\\', '/')).normalize();
        if (normalized.isAbsolute() || normalized.getNameCount() == 0
                || normalized.startsWith("..")) {
            throw new IOException("Archive path is invalid");
        }
        String name = normalized.getFileName().toString();
        validateName(name);
        Path parent = normalized.getParent();
        return new ParentName(parent == null ? "" : parent.toString().replace('\\', '/'), name);
    }

    private void validate() throws IOException {
        if (archiveId == null || version < 0 || entries.isEmpty()) {
            throw new IOException("Archive tree header is invalid");
        }
        int roots = 0;
        Set<String> siblings = new HashSet<>();
        for (Entry entry : entries.values()) {
            if (entry.id() == null || entry.name() == null) {
                throw new IOException("Archive entry is incomplete");
            }
            if (entry.parentId() == null) {
                roots++;
                if (!entry.directory() || !entry.name().isEmpty()) {
                    throw new IOException("Archive root is invalid");
                }
            } else {
                validateName(entry.name());
                Entry parent = entries.get(entry.parentId());
                if (parent == null || !parent.directory()) {
                    throw new IOException("Archive entry parent is missing or is a file");
                }
                if (!siblings.add(entry.parentId() + "/" + key(entry.name()))) {
                    throw new IOException("Archive contains case-conflicting sibling names");
                }
            }
            if (!entry.id().equals(entries.entrySet().stream()
                    .filter(item -> item.getValue() == entry).findFirst().orElseThrow().getKey())) {
                throw new IOException("Archive entry ID does not match its index key");
            }
        }
        if (roots != 1) {
            throw new IOException("Archive must have exactly one root");
        }
        for (Entry entry : entries.values()) {
            Set<UUID> seen = new HashSet<>();
            Entry current = entry;
            while (current != null) {
                if (!seen.add(current.id())) {
                    throw new IOException("Archive directory graph contains a cycle");
                }
                current = current.parentId() == null ? null : entries.get(current.parentId());
            }
        }
    }

    public static void validateName(String name) throws IOException {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                || name.endsWith(".") || name.endsWith(" ") || name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1024) {
            throw new IOException("Invalid archive entry name");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0) {
                throw new IOException("Invalid archive entry name");
            }
        }
    }

    private static String key(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private static void removeSubtree(Map<UUID, Entry> entries, UUID root) {
        List<UUID> descendants = new ArrayList<>();
        descendants.add(root);
        for (int index = 0; index < descendants.size(); index++) {
            UUID parent = descendants.get(index);
            entries.values().stream().filter(entry -> parent.equals(entry.parentId()))
                    .map(Entry::id).forEach(descendants::add);
        }
        descendants.forEach(entries::remove);
    }

    private record ParentName(String parentPath, String name) {
    }

    @FunctionalInterface
    private interface Mutation {
        void apply(Map<UUID, Entry> next, Entry parent, String name) throws IOException;
    }

    public record BlockReference(UUID blockId, long offset, long length) {
        public BlockReference {
            if (blockId == null || offset < 0 || length < 1) {
                throw new IllegalArgumentException("Invalid block reference");
            }
        }
    }

    public record Entry(UUID id, UUID parentId, String name, boolean directory, long size,
                        String sha256, List<BlockReference> blocks) {
        public Entry {
            blocks = List.copyOf(blocks);
        }

        static Entry directory(UUID id, UUID parent, String name) {
            return new Entry(id, parent, name, true, 0, "", List.of());
        }

        static Entry file(UUID id, UUID parent, String name, long size, String sha256,
                          List<BlockReference> blocks) {
            return new Entry(id, parent, name, false, size, sha256, blocks);
        }

        Entry withLocation(UUID parent, String nextName) {
            return new Entry(id, parent, nextName, directory, size, sha256, blocks);
        }

        Entry copyAs(UUID nextId, UUID parent) {
            return new Entry(nextId, parent, name, directory, size, sha256, blocks);
        }
    }
}
