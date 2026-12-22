package awszqsedxzaw.cloudarchive.storage;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** A copy-on-write B+ tree. Each page occupies one immutable metadata book. */
public final class PagedIndex {
    private static final int FANOUT = 4;
    private static final int MAX_DEPTH = 96;
    private final Pages pages;
    private final Map<Ref, Node> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Ref, Node> entry) {
            return size() > 64;
        }
    };
    private Ref root;
    private final List<Ref> retired = new ArrayList<>();

    public PagedIndex(Pages pages, Ref root) {
        this.pages = pages;
        this.root = root;
    }

    public Ref root() {
        return root;
    }

    public byte[] get(String key) throws IOException {
        Ref current = root;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            Node node = read(current);
            int at = node.index(key);
            if (node.leaf) {
                return at < node.keys.size() && node.keys.get(at).equals(key)
                        ? copy(node.values.get(at)) : null;
            }
            if (at < node.keys.size() && key.compareTo(node.keys.get(at)) >= 0) {
                at++;
            }
            current = node.children.get(at);
        }
        if (current != null) {
            throw new IOException("Index depth exceeds its bound");
        }
        return null;
    }

    public void put(String key, byte[] value) throws IOException {
        if (key.isEmpty() || key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2048
                || value != null && value.length > 1200) {
            throw new IOException("Index key or inline value exceeds its bound");
        }
        if (value == null && get(key) == null) {
            return;
        }
        Split updated = insert(root, key, value, 0);
        if (updated.right == null) {
            root = updated.left;
        } else {
            root = save(new Node(false, List.of(updated.separator), List.of(),
                    List.of(updated.left, updated.right)));
        }
        for (Ref ref : retired) {
            pages.discard(ref);
            cache.remove(ref);
        }
        retired.clear();
    }

    public void scan(String prefix, Visitor visitor) throws IOException {
        visit(root, prefix, visitor, 0);
    }

    public void scanAll(Visitor visitor) throws IOException {
        visitAll(root, visitor, 0);
    }

    private void visitAll(Ref ref, Visitor visitor, int depth) throws IOException {
        if (ref == null) {
            return;
        }
        if (depth >= MAX_DEPTH) {
            throw new IOException("Index scan depth exceeds its bound");
        }
        Node node = read(ref);
        if (node.leaf) {
            for (int i = 0; i < node.keys.size(); i++) {
                if (node.values.get(i) != null) {
                    visitor.accept(node.keys.get(i), node.values.get(i).clone());
                }
            }
        } else {
            for (Ref child : node.children) {
                visitAll(child, visitor, depth + 1);
            }
        }
    }

    public void references(RefVisitor visitor) throws IOException {
        references(root, visitor, 0);
    }

    private void references(Ref ref, RefVisitor visitor, int depth) throws IOException {
        if (ref == null) {
            return;
        }
        if (depth >= MAX_DEPTH) {
            throw new IOException("Index reference depth exceeds its bound");
        }
        visitor.accept(ref);
        Node node = read(ref);
        for (Ref child : node.children) {
            references(child, visitor, depth + 1);
        }
    }

    private void visit(Ref ref, String prefix, Visitor visitor, int depth) throws IOException {
        if (ref == null) {
            return;
        }
        if (depth >= MAX_DEPTH) {
            throw new IOException("Index scan depth exceeds its bound");
        }
        Node node = read(ref);
        if (!node.leaf) {
            String end = prefix.isEmpty() ? null : prefix.substring(0, prefix.length() - 1)
                    + (char) (prefix.charAt(prefix.length() - 1) + 1);
            for (int i = 0; i < node.children.size(); i++) {
                String lower = i == 0 ? null : node.keys.get(i - 1);
                String upper = i == node.keys.size() ? null : node.keys.get(i);
                if ((upper == null || upper.compareTo(prefix) > 0)
                        && (end == null || lower == null || lower.compareTo(end) < 0)) {
                    visit(node.children.get(i), prefix, visitor, depth + 1);
                }
            }
            return;
        }
        for (int i = 0; i < node.keys.size(); i++) {
            String key = node.keys.get(i);
            if (key.startsWith(prefix) && node.values.get(i) != null) {
                visitor.accept(key, node.values.get(i).clone());
            }
        }
    }

    private Split insert(Ref ref, String key, byte[] value, int depth) throws IOException {
        if (depth >= MAX_DEPTH) {
            throw new IOException("Index update depth exceeds its bound");
        }
        Node node = ref == null ? new Node(true, List.of(), List.of(), List.of()) : read(ref).mutableCopy();
        if (ref != null) {
            retired.add(ref);
        }
        int at = node.index(key);
        if (node.leaf) {
            if (at < node.keys.size() && node.keys.get(at).equals(key)) {
                node.values.set(at, copy(value));
            } else {
                node.keys.add(at, key);
                node.values.add(at, copy(value));
            }
        } else {
            if (at < node.keys.size() && key.compareTo(node.keys.get(at)) >= 0) {
                at++;
            }
            Split child = insert(node.children.get(at), key, value, depth + 1);
            node.children.set(at, child.left);
            if (child.right != null) {
                node.keys.add(at, child.separator);
                node.children.add(at + 1, child.right);
            }
        }
        if (node.keys.size() <= FANOUT) {
            return new Split(save(node), null, null);
        }
        int middle = node.keys.size() / 2;
        String separator = node.keys.get(middle);
        Node left = new Node(node.leaf, node.keys.subList(0, middle),
                node.leaf ? node.values.subList(0, middle) : List.of(),
                node.leaf ? List.of() : node.children.subList(0, middle + 1));
        Node right = new Node(node.leaf, node.keys.subList(node.leaf ? middle : middle + 1, node.keys.size()),
                node.leaf ? node.values.subList(middle, node.values.size()) : List.of(),
                node.leaf ? List.of() : node.children.subList(middle + 1, node.children.size()));
        return new Split(save(left), separator, save(right));
    }

    private Node read(Ref ref) throws IOException {
        Node node = cache.get(ref);
        if (node != null) {
            return node;
        }
        byte[] bytes = pages.read(ref);
        if (bytes.length != ref.length || !ContentBlockCodec.sha256(bytes).equals(ref.sha256)) {
            throw new IOException("Index page checksum or length differs");
        }
        node = BinaryFormat.decode(bytes, 10, input -> {
            boolean leaf = input.readBoolean();
            int count = input.readUnsignedByte();
            if (count < 1 || count > FANOUT + 1) {
                throw new IOException("Invalid index page entry count");
            }
            List<String> keys = new ArrayList<>();
            List<byte[]> values = new ArrayList<>();
            List<Ref> children = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String key = BinaryFormat.string(input);
                if (key.isEmpty() || i > 0 && key.compareTo(keys.get(i - 1)) <= 0) {
                    throw new IOException("Index keys are not ordered");
                }
                keys.add(key);
                if (leaf) {
                    int length = input.readInt();
                    if (length < -1 || length > 1200 || length > input.available()) {
                        throw new IOException("Invalid inline index value length");
                    }
                    values.add(length == -1 ? null : input.readNBytes(length));
                }
            }
            if (!leaf) {
                for (int i = 0; i <= count; i++) {
                    children.add(Ref.read(input));
                }
            }
            return new Node(leaf, keys, values, children);
        });
        cache.put(ref, node);
        return node;
    }

    private Ref save(Node node) throws IOException {
        byte[] bytes = BinaryFormat.encode(10, output -> {
            output.writeBoolean(node.leaf);
            output.writeByte(node.keys.size());
            for (int i = 0; i < node.keys.size(); i++) {
                BinaryFormat.string(output, node.keys.get(i));
                if (node.leaf) {
                    byte[] value = node.values.get(i);
                    output.writeInt(value == null ? -1 : value.length);
                    if (value != null) {
                        output.write(value);
                    }
                }
            }
            for (Ref child : node.children) {
                child.write(output);
            }
        });
        Ref ref = pages.write(bytes);
        cache.put(ref, node.mutableCopy());
        return ref;
    }

    private static byte[] copy(byte[] value) {
        return value == null ? null : value.clone();
    }

    public record Ref(BarrelAllocation.Slot slot, int length, String sha256) {
        public Ref {
            if (slot == null || slot.barrelId() == 0 || length < 1 || length > BinaryFormat.MAX_RECORD
                    || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid metadata reference");
            }
        }

        public void write(DataOutputStream output) throws IOException {
            output.writeInt(slot.barrelId());
            output.writeByte(slot.slot());
            output.writeInt(length);
            output.write(java.util.HexFormat.of().parseHex(sha256));
        }

        public static Ref read(DataInputStream input) throws IOException {
            return new Ref(new BarrelAllocation.Slot(input.readInt(), input.readUnsignedByte()),
                    input.readInt(), java.util.HexFormat.of().formatHex(input.readNBytes(32)));
        }
    }

    public interface Pages {
        byte[] read(Ref ref) throws IOException;
        Ref write(byte[] bytes) throws IOException;
        default void discard(Ref ref) throws IOException {
        }
    }

    @FunctionalInterface
    public interface Visitor {
        void accept(String key, byte[] value) throws IOException;
    }

    @FunctionalInterface
    public interface RefVisitor {
        void accept(Ref ref) throws IOException;
    }

    private record Split(Ref left, String separator, Ref right) {
    }

    private static final class Node {
        private final boolean leaf;
        private final List<String> keys;
        private final List<byte[]> values;
        private final List<Ref> children;

        Node(boolean leaf, List<String> keys, List<byte[]> values, List<Ref> children) {
            this.leaf = leaf;
            this.keys = new ArrayList<>(keys);
            this.values = new ArrayList<>(values);
            this.children = new ArrayList<>(children);
        }

        int index(String key) {
            int at = java.util.Collections.binarySearch(keys, key);
            return at < 0 ? -at - 1 : at;
        }

        Node mutableCopy() {
            return new Node(leaf, keys, values, children);
        }
    }
}
