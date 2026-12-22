package awszqsedxzaw.cloudarchive.storage;

import java.util.Objects;

public final class BarrelAddressing {
    public static final int EDGE = 8;
    public static final int BARRELS_PER_GROUP = EDGE * EDGE * EDGE;

    private BarrelAddressing() {
    }

    public static Position position(long barrelId) {
        if (barrelId < 0) {
            throw new IllegalArgumentException("Barrel ID must be non-negative");
        }
        long group = barrelId / BARRELS_PER_GROUP;
        long local = barrelId % BARRELS_PER_GROUP;
        long x = Math.addExact(Math.multiplyExact(group, EDGE), local % EDGE);
        long y = local / (EDGE * EDGE);
        long z = local / EDGE % EDGE;
        if (x > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Barrel position exceeds Minecraft block coordinates");
        }
        return new Position((int) x, (int) y, (int) z);
    }

    public static long barrelId(Position position) {
        Objects.requireNonNull(position, "position");
        if (position.x() < 0 || position.y() < 0 || position.y() >= EDGE
                || position.z() < 0 || position.z() >= EDGE) {
            throw new IllegalArgumentException("Position is outside the archive layout");
        }
        long group = position.x() / EDGE;
        long localX = position.x() % EDGE;
        return Math.addExact(Math.multiplyExact(group, BARRELS_PER_GROUP),
                (long) position.y() * EDGE * EDGE + (long) position.z() * EDGE + localX);
    }

    public record Position(int x, int y, int z) {
    }
}
