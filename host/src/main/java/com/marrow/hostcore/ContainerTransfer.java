package com.marrow.hostcore;

import java.util.List;
import java.util.Objects;

/**
 * Mod-agnostic, mass-conserving server-side container slot transfer contract.
 *
 * <p>Replaces the JEI-specific host bridge with a single atomic dry-run/commit primitive that any
 * recipe viewer, crafting terminal, or automation mod can invoke over {@link #CHANNEL}.
 */
public final class ContainerTransfer {

    /** Canonical custom-payload channel for generic container slot transfers. */
    public static final String CHANNEL = "marrow:container_transfer";

    private ContainerTransfer() {}

    /** One requested slot move from a source slot index into a destination slot index. */
    public record Move(int srcSlot, int dstSlot, int count) {
        public Move {
            if (srcSlot < 0 || dstSlot < 0) {
                throw new IllegalArgumentException("Negative slot index: src=" + srcSlot + " dst=" + dstSlot);
            }
            if (count <= 0) {
                throw new IllegalArgumentException("Move count must be positive: " + count);
            }
        }
    }

    /** Outcome of a dry-run or committed transfer batch. */
    public enum Status {
        OK,
        EMPTY,
        OUT_OF_RANGE,
        INSUFFICIENT_SOURCE,
        DESTINATION_BLOCKED,
        SAME_SLOT
    }

    /** Result of {@link #execute(SlotView, List, boolean)}. */
    public record Result(Status status, int failedIndex, int totalMoved) {
        public boolean ok() {
            return status == Status.OK;
        }
    }

    /** Minimal typed view over a server-side container menu's slots. */
    public interface SlotView {
        int slotCount();
        long itemKey(int slot);
        int count(int slot);
        int maxStack(int slot, long itemKey);
        boolean canExtract(int slot);
        boolean canInsert(int slot, long itemKey);
        void set(int slot, long itemKey, int count);
    }

    /**
     * Validates and optionally commits {@code moves} atomically against {@code view}.
     *
     * <p>All moves are simulated on a snapshot first. If any move fails, {@code view} is never
     * mutated and the failing move index is returned.
     */
    public static Result execute(SlotView view, List<Move> moves, boolean simulate) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(moves, "moves");
        if (moves.isEmpty()) {
            return new Result(Status.EMPTY, -1, 0);
        }
        int n = view.slotCount();
        long[] keys = new long[n];
        int[] counts = new int[n];
        for (int i = 0; i < n; i++) {
            keys[i] = view.itemKey(i);
            counts[i] = view.count(i);
        }
        int moved = 0;
        for (int i = 0; i < moves.size(); i++) {
            Move m = moves.get(i);
            if (m.srcSlot() >= n || m.dstSlot() >= n) {
                return new Result(Status.OUT_OF_RANGE, i, 0);
            }
            if (m.srcSlot() == m.dstSlot()) {
                return new Result(Status.SAME_SLOT, i, 0);
            }
            long srcKey = keys[m.srcSlot()];
            if (srcKey == 0L || counts[m.srcSlot()] < m.count() || !view.canExtract(m.srcSlot())) {
                return new Result(Status.INSUFFICIENT_SOURCE, i, 0);
            }
            if (!view.canInsert(m.dstSlot(), srcKey)) {
                return new Result(Status.DESTINATION_BLOCKED, i, 0);
            }
            long dstKey = keys[m.dstSlot()];
            int dstCount = counts[m.dstSlot()];
            if (dstCount > 0 && dstKey != srcKey) {
                return new Result(Status.DESTINATION_BLOCKED, i, 0);
            }
            int cap = view.maxStack(m.dstSlot(), srcKey);
            if (m.count() > cap - dstCount) {
                return new Result(Status.DESTINATION_BLOCKED, i, 0);
            }
            counts[m.srcSlot()] -= m.count();
            if (counts[m.srcSlot()] == 0) {
                keys[m.srcSlot()] = 0L;
            }
            keys[m.dstSlot()] = srcKey;
            counts[m.dstSlot()] = dstCount + m.count();
            moved += m.count();
        }
        if (!simulate) {
            for (int i = 0; i < n; i++) {
                if (keys[i] != view.itemKey(i) || counts[i] != view.count(i)) {
                    view.set(i, keys[i], counts[i]);
                }
            }
        }
        return new Result(Status.OK, -1, moved);
    }
}
