package awszqsedxzaw.cloudarchive.storage;

import java.io.IOException;
import java.util.List;

/** Implementations return observed server state and never predict successful writes. */
public interface BookStore extends AutoCloseable {
    byte[] read(BarrelAllocation.Slot slot) throws IOException;

    void compareAndSet(BarrelAllocation.Slot slot, byte[] expected, byte[] replacement) throws IOException;

    List<byte[]> inspect(int barrelId) throws IOException;

    @Override
    default void close() throws IOException {
    }
}
