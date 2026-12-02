package net.blumonium.craftystoragebus.extraction;

import net.minecraft.network.chat.Component;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;

/**
 * Lets AE2's powered-extraction helper (which charges network energy) use a {@link FastExtractor} for items, while
 * everything else goes through the bus' normal storage.
 */
public final class ExtractorStorage implements MEStorage {
    private final FastExtractor extractor;
    private final MEStorage delegate;

    public ExtractorStorage(FastExtractor extractor, MEStorage delegate) {
        this.extractor = extractor;
        this.delegate = delegate;
    }

    @Override
    public long extract(AEKey what, long amount, Actionable mode, IActionSource source) {
        if (what instanceof AEItemKey item) {
            return extractor.extract(item, amount, mode == Actionable.SIMULATE);
        }
        return delegate.extract(what, amount, mode, source);
    }

    @Override
    public long insert(AEKey what, long amount, Actionable mode, IActionSource source) {
        return delegate.insert(what, amount, mode, source);
    }

    @Override
    public void getAvailableStacks(KeyCounter out) {
        delegate.getAvailableStacks(out);
    }

    @Override
    public Component getDescription() {
        return delegate.getDescription();
    }
}
