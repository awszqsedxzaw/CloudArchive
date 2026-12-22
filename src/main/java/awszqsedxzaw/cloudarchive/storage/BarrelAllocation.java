package awszqsedxzaw.cloudarchive.storage;

import java.io.IOException;
import java.util.Arrays;

public final class BarrelAllocation {
    public static final int SLOTS_PER_BARREL = 27;

    private final Role[] roles;

    public BarrelAllocation(int barrelCount) {
        if (barrelCount < 1) {
            throw new IllegalArgumentException("An archive must include its origin barrel");
        }
        roles = new Role[barrelCount];
        Arrays.fill(roles, Role.FREE);
        roles[0] = Role.ORIGIN;
    }

    private BarrelAllocation(Role[] roles) {
        this.roles = roles;
    }

    public int barrelCount() {
        return roles.length;
    }

    public Role role(int barrelId) {
        checkId(barrelId);
        return roles[barrelId];
    }

    public BarrelAllocation withBarrels(int count) {
        if (count < roles.length) {
            throw new IllegalArgumentException("Barrel allocation cannot shrink");
        }
        Role[] expanded = Arrays.copyOf(roles, count);
        Arrays.fill(expanded, roles.length, count, Role.FREE);
        return new BarrelAllocation(expanded);
    }

    public BarrelAllocation assign(int barrelId, Role role, boolean referenced) throws IOException {
        checkId(barrelId);
        if (barrelId == 0 || role == Role.ORIGIN || role == Role.FREE) {
            throw new IOException("The requested barrel role cannot be assigned");
        }
        if (referenced && roles[barrelId] != role) {
            throw new IOException("A referenced barrel cannot change role");
        }
        Role[] updated = roles.clone();
        updated[barrelId] = role;
        return new BarrelAllocation(updated);
    }

    public Slot allocate(Role role, boolean[] occupiedSlots) throws IOException {
        if (role != Role.METADATA && role != Role.DATA) {
            throw new IOException("Only metadata and data barrels contain archive books");
        }
        if (occupiedSlots.length != SLOTS_PER_BARREL) {
            throw new IOException("Expected 27 observed barrel slots");
        }
        for (int barrelId = 1; barrelId < roles.length; barrelId++) {
            if (roles[barrelId] != role) {
                continue;
            }
            for (int slot = 0; slot < SLOTS_PER_BARREL; slot++) {
                if (!occupiedSlots[slot]) {
                    return new Slot(barrelId, slot);
                }
            }
        }
        throw new IOException("No observed free slot is available in a barrel of role " + role);
    }

    public Role[] snapshot() {
        return roles.clone();
    }

    private void checkId(int barrelId) {
        if (barrelId < 0 || barrelId >= roles.length) {
            throw new IndexOutOfBoundsException("Unknown barrel ID " + barrelId);
        }
    }

    public enum Role {
        ORIGIN, METADATA, DATA, FREE
    }

    public record Slot(int barrelId, int slot) {
        public Slot {
            if (barrelId < 0 || slot < 0 || slot >= SLOTS_PER_BARREL) {
                throw new IllegalArgumentException("Invalid physical slot");
            }
        }
    }
}
