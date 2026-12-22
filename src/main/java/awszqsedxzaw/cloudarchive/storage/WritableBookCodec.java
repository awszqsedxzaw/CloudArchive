package awszqsedxzaw.cloudarchive.storage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;

public final class WritableBookCodec {
    private static final int MAX_PAGE_UTF8_BYTES = 32764;

    private WritableBookCodec() {
    }

    public static ItemStack encode(byte[] payload) {
        String encoded = Base64.getEncoder().encodeToString(payload);
        List<String> pages = splitUtf8(encoded, MAX_PAGE_UTF8_BYTES);
        ItemStack stack = new ItemStack(Items.WRITABLE_BOOK);
        NbtCompound nbt = stack.getOrCreateNbt();
        NbtList pageList = new NbtList();
        for (String page : pages) {
            pageList.add(NbtString.of(page));
        }
        nbt.put("pages", pageList);
        return stack;
    }

    public static byte[] decode(ItemStack stack, int maxDecodedBytes) throws IOException {
        if (!stack.isOf(Items.WRITABLE_BOOK)) {
            throw new IOException("Expected a writable book");
        }
        NbtCompound nbt = stack.getNbt();
        if (nbt == null || !nbt.contains("pages", NbtList.LIST_TYPE)) {
            throw new IOException("Writable book has no native pages field");
        }
        NbtList pages = nbt.getList("pages", NbtString.STRING_TYPE);
        if (pages.isEmpty()) {
            throw new IOException("Writable book contains no pages");
        }
        long encodedLength = 0;
        List<String> strings = new ArrayList<>(pages.size());
        for (int i = 0; i < pages.size(); i++) {
            String page = pages.getString(i);
            if (page.getBytes(StandardCharsets.UTF_8).length > MAX_PAGE_UTF8_BYTES) {
                throw new IOException("Writable book page exceeds the selected client-side limit");
            }
            encodedLength += page.length();
            if (encodedLength > ((long) maxDecodedBytes + 2) / 3 * 4 + 4) {
                throw new IOException("Writable book payload exceeds the configured limit");
            }
            strings.add(page);
        }
        ByteArrayOutputStream joined = new ByteArrayOutputStream((int) encodedLength);
        for (String page : strings) {
            joined.writeBytes(page.getBytes(StandardCharsets.US_ASCII));
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(joined.toByteArray());
            if (decoded.length > maxDecodedBytes) {
                throw new IOException("Writable book payload exceeds the configured limit");
            }
            return decoded;
        } catch (IllegalArgumentException exception) {
            throw new IOException("Writable book pages are not valid Base64", exception);
        }
    }

    private static List<String> splitUtf8(String value, int maxBytes) {
        List<String> pages = new ArrayList<>();
        int start = 0;
        int bytes = 0;
        for (int offset = 0; offset < value.length(); offset++) {
            int chars = Character.charCount(value.codePointAt(offset));
            int codePoint = value.codePointAt(offset);
            int encodedBytes = codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4;
            if (bytes + encodedBytes > maxBytes) {
                pages.add(value.substring(start, offset));
                start = offset;
                bytes = 0;
            }
            bytes += encodedBytes;
            offset += chars - 1;
        }
        if (start < value.length()) {
            pages.add(value.substring(start));
        }
        if (pages.isEmpty()) {
            pages.add("");
        }
        return pages;
    }
}
