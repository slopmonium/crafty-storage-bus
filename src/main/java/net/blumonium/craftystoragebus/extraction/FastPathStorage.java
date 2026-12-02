package net.blumonium.craftystoragebus.extraction;

import java.util.function.Supplier;

import net.minecraft.network.chat.Component;

import appeng.api.config.Actionable;
import appeng.api.config.IncludeExclude;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.util.prioritylist.IPartitionList;

/**
 * What a Crafty Storage Bus mounts into the network when it is attached to a supported storage mod: AE2's own storage
 * bus inventory, with item extraction, insertion and the "preferred storage" check routed through the slot cache.
 * <p>
 * The bus rules are applied exactly as AE2's MEInventoryHandler applies them (verified by a differential test against
 * AE2's path). Everything else (fluids, listing contents, descriptions) goes straight to AE2's handler.
 */
public final class FastPathStorage implements MEStorage {
    /**
     * Snapshot of the storage bus settings, mirroring the values AE2 configures on its MEInventoryHandler.
     */
    public record Rules(boolean allowExtraction, boolean allowInsertion, boolean filterOnExtraction,
            IPartitionList partitionList, IncludeExclude partitionMode, boolean voidOverflow) {
        boolean passesFilter(AEKey what) {
            return partitionList.matchesFilter(what, partitionMode);
        }
    }

    private final MEStorage handler;
    private final FastExtractor fast;
    private final Supplier<Rules> rules;
    private final Runnable onExternalChange;

    public FastPathStorage(MEStorage handler, FastExtractor fast, Supplier<Rules> rules, Runnable onExternalChange) {
        this.handler = handler;
        this.fast = fast;
        this.rules = rules;
        this.onExternalChange = onExternalChange;
    }

    @Override
    public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
        if (!(what instanceof AEItemKey item) || !fast.isValid()) {
            return handler.extract(what, amount, mode, source);
        }
        var r = rules.get();
        // Same as MEInventoryHandler.extract: rules only apply when "filter on extract" is enabled.
        if (r.filterOnExtraction() && !(r.allowExtraction() && r.passesFilter(what))) {
            return 0;
        }
        long extracted = fast.extract(item, amount, mode == Actionable.SIMULATE);
        if (extracted > 0 && mode == Actionable.MODULATE) {
            onExternalChange.run(); // as AE2's wrapper does: let the bus rescan soon
        }
        return extracted;
    }

    @Override
    public long insert(AEKey what, long amount, Actionable mode, IActionSource source) {
        if (!(what instanceof AEItemKey item) || !fast.isValid()) {
            return handler.insert(what, amount, mode, source);
        }
        var r = rules.get();
        // Same as MEInventoryHandler.insert.
        if (!r.allowInsertion() || !r.passesFilter(what)) {
            return 0;
        }
        long inserted = fast.insert(item, amount, mode == Actionable.SIMULATE);
        if (inserted > 0 && mode == Actionable.MODULATE) {
            onExternalChange.run();
        }
        return r.voidOverflow() ? amount : inserted;
    }

    @Override
    public boolean isPreferredStorageFor(AEKey what, IActionSource source) {
        if (!(what instanceof AEItemKey item) || !fast.isValid()) {
            return handler.isPreferredStorageFor(what, source);
        }
        // Same as MEInventoryHandler.isPreferredStorageFor: listed in a whitelist, or already holds some of it
        // (checked without applying the bus rules, like AE2 does). Otherwise AE2's wrapper reports false.
        var r = rules.get();
        if (r.partitionMode() == IncludeExclude.WHITELIST && r.partitionList().isListed(what)) {
            return true;
        }
        return fast.extract(item, 1, true) > 0;
    }

    @Override
    public void getAvailableStacks(KeyCounter out) {
        handler.getAvailableStacks(out);
    }

    @Override
    public Component getDescription() {
        return handler.getDescription();
    }
}
