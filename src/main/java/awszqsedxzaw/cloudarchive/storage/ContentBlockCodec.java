package awszqsedxzaw.cloudarchive.storage;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdException;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

public final class ContentBlockCodec {
    public static final int RAW_BLOCK_BYTES = 1024 * 1024;
    private static final int ZSTD_LEVEL = 3;

    private ContentBlockCodec() {
    }

    public static EncodedBlock encode(byte[] raw) throws IOException {
        if (raw.length < 1 || raw.length > RAW_BLOCK_BYTES) {
            throw new IOException("Raw content block is outside the supported size");
        }
        try {
            byte[] compressed = Zstd.compress(raw, ZSTD_LEVEL);
            boolean useCompressed = compressed.length < raw.length;
            byte[] stored = useCompressed ? compressed : raw.clone();
            return new EncodedBlock(useCompressed ? Codec.ZSTANDARD : Codec.RAW, raw.length,
                    stored, sha256(raw), sha256(stored));
        } catch (ZstdException exception) {
            throw new IOException("Zstandard block compression failed", exception);
        }
    }

    public static byte[] decode(EncodedBlock block) throws IOException {
        if (block.rawLength() < 1 || block.rawLength() > RAW_BLOCK_BYTES
                || !sha256(block.stored()).equals(block.storedSha256())) {
            throw new IOException("Stored content block is invalid or damaged");
        }
        try {
            byte[] raw = switch (block.codec()) {
                case RAW -> {
                    if (block.stored().length != block.rawLength()) {
                        throw new IOException("RAW content block length differs");
                    }
                    yield block.stored().clone();
                }
                case ZSTANDARD -> Zstd.decompress(block.stored(), block.rawLength());
            };
            if (raw.length != block.rawLength() || !sha256(raw).equals(block.rawSha256())) {
                throw new IOException("Decoded content block failed integrity verification");
            }
            return raw;
        } catch (ZstdException exception) {
            throw new IOException("Invalid Zstandard content block", exception);
        }
    }

    public static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public enum Codec {
        RAW, ZSTANDARD
    }

    public record EncodedBlock(Codec codec, int rawLength, byte[] stored,
                               String rawSha256, String storedSha256) {
        public EncodedBlock {
            if (codec == null || stored == null || rawSha256 == null || storedSha256 == null) {
                throw new IllegalArgumentException("Incomplete content block");
            }
            stored = stored.clone();
        }

        @Override
        public byte[] stored() {
            return stored.clone();
        }
    }
}
