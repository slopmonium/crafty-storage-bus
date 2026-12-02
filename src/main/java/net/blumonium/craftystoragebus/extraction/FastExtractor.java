package net.blumonium.craftystoragebus.extraction;

import appeng.api.stacks.AEItemKey;

/**
 * A faster way to move a specific item in or out of the attached inventory than AE2's generic "try every slot from 0"
 * path. Used for crafting deliveries and, through {@link FastPathStorage}, for normal storage bus traffic.
 */
public interface FastExtractor {
    /**
     * @return how much was (or, when simulating, would be) extracted; at most {@code amount}
     */
    long extract(AEItemKey what, long amount, boolean simulate);

    /**
     * @return how much was (or, when simulating, would be) inserted; at most {@code amount}
     */
    long insert(AEItemKey what, long amount, boolean simulate);

    /**
     * @return whether this extractor still refers to a live inventory
     */
    boolean isValid();
}
