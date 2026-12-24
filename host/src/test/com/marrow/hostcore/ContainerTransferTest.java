package com.marrow.hostcore;

import com.marrow.hostcore.ContainerTransfer.Move;
import com.marrow.hostcore.ContainerTransfer.Result;
import com.marrow.hostcore.ContainerTransfer.SlotView;
import com.marrow.hostcore.ContainerTransfer.Status;
import java.util.List;

/** Unit tests for {@link ContainerTransfer} atomicity and mass conservation. */
public final class ContainerTransferTest {
    private static int checks;

    private ContainerTransferTest() {}

    private static final class ArraySlots implements SlotView {
        final long[] keys;
        final int[] counts;
        final int maxStack;
        int lockedInsert = -1;

        ArraySlots(long[] keys, int[] counts, int maxStack) {
            this.keys = keys;
            this.counts = counts;
            this.maxStack = maxStack;
        }

        @Override public int slotCount() { return keys.length; }
        @Override public long itemKey(int slot) { return keys[slot]; }
        @Override public int count(int slot) { return counts[slot]; }
        @Override public int maxStack(int slot, long itemKey) { return maxStack; }
        @Override public boolean canExtract(int slot) { return true; }
        @Override public boolean canInsert(int slot, long itemKey) { return slot != lockedInsert; }
        @Override public void set(int slot, long itemKey, int count) {
            keys[slot] = itemKey;
            counts[slot] = count;
        }
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        ArraySlots s = new ArraySlots(new long[] { 10L, 20L, 0L, 10L }, new int[] { 5, 3, 0, 2 }, 64);

        // Empty batch.
        check(ContainerTransfer.execute(s, List.of(), false).status() == Status.EMPTY, "empty batch");

        // Dry run does not mutate.
        Result dry = ContainerTransfer.execute(s, List.of(new Move(0, 2, 2), new Move(0, 3, 3)), true);
        check(dry.ok() && dry.totalMoved() == 5, "dry run succeeds");
        check(s.counts[0] == 5 && s.counts[2] == 0 && s.counts[3] == 2, "dry run leaves slots unchanged");

        // Failing second move rolls back (never mutates first move).
        Result fail = ContainerTransfer.execute(s, List.of(new Move(0, 2, 2), new Move(1, 3, 1)), false);
        check(fail.status() == Status.DESTINATION_BLOCKED && fail.failedIndex() == 1, "mismatch blocked at index 1");
        check(s.counts[0] == 5 && s.counts[2] == 0 && s.counts[3] == 2, "atomic rollback preserves slot 0/2/3");

        // Commit applies all moves and clears emptied slot key.
        Result ok = ContainerTransfer.execute(s, List.of(new Move(0, 2, 2), new Move(0, 3, 3)), false);
        check(ok.ok() && ok.totalMoved() == 5, "commit succeeds");
        check(s.keys[0] == 0L && s.counts[0] == 0, "emptied slot cleared");
        check(s.keys[2] == 10L && s.counts[2] == 2, "slot 2 received 2");
        check(s.keys[3] == 10L && s.counts[3] == 5, "slot 3 merged to 5");

        // Out of range, same slot, insufficient, locked insert.
        check(ContainerTransfer.execute(s, List.of(new Move(1, 9, 1)), false).status() == Status.OUT_OF_RANGE, "oob");
        check(ContainerTransfer.execute(s, List.of(new Move(1, 1, 1)), false).status() == Status.SAME_SLOT, "same slot");
        check(ContainerTransfer.execute(s, List.of(new Move(1, 0, 99)), false).status() == Status.INSUFFICIENT_SOURCE, "insufficient");
        s.lockedInsert = 0;
        check(ContainerTransfer.execute(s, List.of(new Move(1, 0, 1)), false).status() == Status.DESTINATION_BLOCKED, "locked insert");

        System.out.println("[ContainerTransferTest] PASS (" + checks + " checks)");
    }
}
