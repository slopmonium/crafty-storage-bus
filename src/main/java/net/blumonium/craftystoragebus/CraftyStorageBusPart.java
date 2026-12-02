package net.blumonium.craftystoragebus;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.entity.BlockEntity;

import appeng.api.config.Actionable;
import appeng.api.config.IncludeExclude;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGridNode;
import appeng.api.networking.IStackWatcher;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingWatcherNode;
import appeng.api.networking.storage.IStorageWatcherNode;
import appeng.api.networking.ticking.IGridTickable;
import appeng.api.networking.ticking.TickRateModulation;
import appeng.api.networking.ticking.TickingRequest;
import appeng.api.parts.IPartItem;
import appeng.api.parts.IPartModel;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.IStorageMounts;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageHelper;
import appeng.core.AppEng;
import appeng.core.definitions.AEItems;
import appeng.items.parts.PartModels;
import appeng.me.service.CraftingService;
import appeng.me.storage.NullInventory;
import appeng.parts.PartModel;
import appeng.parts.storagebus.StorageBusPart;
import appeng.util.ConfigInventory;
import appeng.util.SettingsFrom;
import appeng.util.prioritylist.IPartitionList;

import net.blumonium.craftystoragebus.extraction.ExtractorStorage;
import net.blumonium.craftystoragebus.extraction.FastExtraction;
import net.blumonium.craftystoragebus.extraction.FastExtractor;
import net.blumonium.craftystoragebus.extraction.FastPathStorage;

import net.blumonium.craftystoragebus.menu.CraftyStorageBusMenu;

/**
 * A storage bus that behaves exactly like AE2's storage bus for storage (same filter, upgrades, priority, access
 * modes; the network sees everything in the attached inventory), and additionally has a separate
 * <b>craftable list</b>. Every key on that list is promised to the autocrafting system as being available in
 * unlimited amounts from the attached inventory.
 * <p>
 * This uses AE2's "emitable item" mechanism (the one a Level Emitter with a Crafting Card uses):
 * <ol>
 * <li>Each key on the craftable list is announced to the grid as <em>emitable</em> via {@link ICraftingProvider}. The
 * crafting planner never reports it as missing: it first uses what is actually in the network (including what this
 * bus exposes) and plans to "emit" the remainder.</li>
 * <li>When the job starts, what really exists is extracted as usual; the remainder is registered on the crafting CPU
 * as "waiting for".</li>
 * <li>While a CPU waits for one of our keys, this bus pulls it out of the attached inventory as soon as it shows up
 * there (e.g. a farm filling the chest) and hands it directly to the waiting CPU.</li>
 * </ol>
 */
public class CraftyStorageBusPart extends StorageBusPart implements ICraftingProvider, ICraftingWatcherNode {
    private static final Logger LOG = LogUtils.getLogger();

    public static final int CRAFTABLE_SLOTS = 63;

    public static final ResourceLocation MODEL_BASE = CraftyStorageBusMod.id("part/crafty_storage_bus_base");

    // The status-light overlays are shared with AE2's own storage bus.
    @PartModels
    public static final IPartModel MODELS_OFF = new PartModel(MODEL_BASE, AppEng.makeId("part/storage_bus_off"));

    @PartModels
    public static final IPartModel MODELS_ON = new PartModel(MODEL_BASE, AppEng.makeId("part/storage_bus_on"));

    @PartModels
    public static final IPartModel MODELS_HAS_CHANNEL = new PartModel(MODEL_BASE,
            AppEng.makeId("part/storage_bus_has_channel"));

    /**
     * The keys that crafting may treat as unlimited. Independent of the storage filter.
     */
    private final ConfigInventory craftable = ConfigInventory.configTypes(CRAFTABLE_SLOTS,
            this::onCraftableListChanged);

    /**
     * Keys currently announced to the crafting system. Always an immutable set.
     */
    private Set<AEKey> emitable = Set.of();
    /**
     * Set when the promised keys may have changed (list edited, settings, storage remounted). Recomputed on the next
     * tick instead of polling every tick.
     */
    private boolean emitableDirty = true;
    /**
     * The subset of {@link #emitable} a crafting CPU is currently waiting for. Kept up to date by
     * {@link #onRequestChange}, so unrelated crafting on the network costs this bus nothing.
     */
    private final Set<AEKey> pending = new HashSet<>();
    /**
     * Set when it is worth trying to deliver: a key became pending, or the network reported that a pending key's amount
     * changed (e.g. it showed up in the attached inventory). Cleared when an attempt finds nothing.
     */
    private boolean deliveryDirty;
    private int ticksSinceDeliveryAttempt;
    @Nullable
    private IStackWatcher craftingWatcher;
    @Nullable
    private IStackWatcher storageWatcher;
    /**
     * Amounts that were delivered to a CPU as a job's final output and then put back into the attached inventory
     * (the CPU doesn't keep final outputs). Transient bookkeeping, cleared once the key is no longer requested.
     */
    private final Map<AEKey, Long> returnedFinalOutputs = new HashMap<>();
    /**
     * Faster item extraction for known storage mods (see {@link FastExtraction}); resolved lazily, reset on remount.
     */
    @Nullable
    private FastExtractor fastExtractor;
    @Nullable
    private BlockEntity fastExtractorTarget;
    private FastExtraction.Mode fastExtractorMode;
    @Nullable
    private FastPathStorage.Rules busRules;

    public CraftyStorageBusPart(IPartItem<?> partItem) {
        super(partItem);
        getMainNode()
                .addService(ICraftingProvider.class, this)
                .addService(ICraftingWatcherNode.class, this)
                .addService(IStorageWatcherNode.class, new StorageWatcher())
                // Replaces the IGridTickable registered by StorageBusPart (its tick methods are final).
                // The wrapper still runs the storage bus' own tick logic first.
                .addService(IGridTickable.class, new Ticker());
    }

    public ConfigInventory getCraftableConfig() {
        return craftable;
    }

    /**
     * Like the storage bus filter: 18 slots, plus 9 per installed capacity card (up to 63). Entries beyond this are
     * ignored (and cleared once the craftable list is opened, as AE2 does for the filter).
     */
    public int getCraftableSlotsInUse() {
        return Math.min(CRAFTABLE_SLOTS, 18 + getInstalledUpgrades(AEItems.CAPACITY_CARD) * 9);
    }

    @Override
    public MenuType<?> getMenuType() {
        return CraftyStorageBusMenu.TYPE;
    }

    @Override
    public IPartModel getStaticModels() {
        if (this.isActive() && this.isPowered()) {
            return MODELS_HAS_CHANNEL;
        } else if (this.isPowered()) {
            return MODELS_ON;
        } else {
            return MODELS_OFF;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Persistence (world save + memory card)
    // ---------------------------------------------------------------------------------------------------------------

    @Override
    public void readFromNBT(CompoundTag data) {
        super.readFromNBT(data);
        craftable.readFromChildTag(data, "craftable");
    }

    @Override
    public void writeToNBT(CompoundTag data) {
        super.writeToNBT(data);
        craftable.writeToChildTag(data, "craftable");
    }

    @Override
    public void importSettings(SettingsFrom mode, CompoundTag input, @Nullable Player player) {
        super.importSettings(mode, input, player);
        if (input.contains("craftable")) {
            craftable.readFromChildTag(input, "craftable");
        }
    }

    @Override
    public void exportSettings(SettingsFrom mode, CompoundTag output) {
        super.exportSettings(mode, output);
        if (mode == SettingsFrom.MEMORY_CARD) {
            craftable.writeToChildTag(output, "craftable");
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Craftable list -> emitable keys (event driven: recomputed only when something relevant changed)
    // ---------------------------------------------------------------------------------------------------------------

    private void onCraftableListChanged() {
        if (isClientSide()) {
            return;
        }
        if (getHost() != null) {
            getHost().markForSave();
        }
        markEmitableDirty();
    }

    @Override
    protected void onConfigurationChanged() {
        busRules = null; // filter, settings or upgrades changed
        super.onConfigurationChanged();
        // The access mode decides whether we may promise anything at all.
        markEmitableDirty();
    }

    /**
     * Called by the storage service whenever this bus' storage is (re)mounted: on going online/offline (power,
     * channel), attaching to/detaching from an inventory, and priority changes. That covers every change of
     * {@link #computeEmitable()}'s inputs that has no other callback.
     */
    @Override
    public void mountInventories(IStorageMounts mounts) {
        fastExtractor = null;
        fastExtractorTarget = null;
        if (isClientSide()) {
            super.mountInventories(mounts);
        } else {
            // On supported storage mods, mount AE2's storage bus inventory wrapped so normal item traffic also uses
            // the slot cache. Elsewhere it is mounted unchanged.
            super.mountInventories((inventory, priority) -> {
                var fast = getFastExtractor();
                mounts.mount(fast != null
                        ? new FastPathStorage(inventory, fast, this::getBusRules, this::onExternalStorageChanged)
                        : inventory, priority);
            });
        }
        markEmitableDirty();
    }

    /**
     * The bus rules as AE2 configures its MEInventoryHandler in StorageBusPart.updateTarget (cached; rebuilt whenever
     * settings, upgrades or the filter change).
     */
    private FastPathStorage.Rules getBusRules() {
        var rules = busRules;
        if (rules == null) {
            var access = getConfigManager().getSetting(Settings.ACCESS);
            rules = new FastPathStorage.Rules(
                    access.isAllowExtraction(),
                    access.isAllowInsertion(),
                    getConfigManager().getSetting(Settings.FILTER_ON_EXTRACT) == YesNo.YES,
                    createPartitionList(),
                    isUpgradedWith(AEItems.INVERTER_CARD) ? IncludeExclude.BLACKLIST : IncludeExclude.WHITELIST,
                    isUpgradedWith(AEItems.VOID_CARD));
            busRules = rules;
        }
        return rules;
    }

    /**
     * Mirrors StorageBusPart#createFilter() (which is private).
     */
    private IPartitionList createPartitionList() {
        var builder = IPartitionList.builder();
        if (isUpgradedWith(AEItems.FUZZY_CARD)) {
            builder.fuzzyMode(getConfigManager().getSetting(Settings.FUZZY_MODE));
        }
        var config = getConfig();
        var slotsToUse = 18 + getInstalledUpgrades(AEItems.CAPACITY_CARD) * 9;
        for (var x = 0; x < config.size() && x < slotsToUse; x++) {
            builder.add(config.getKey(x));
        }
        return builder.build();
    }

    /**
     * Same as what AE2's external storage wrapper does after it moved items: let the bus rescan soon.
     */
    private void onExternalStorageChanged() {
        getMainNode().ifPresent((grid, node) -> grid.getTickManager().alertDevice(node));
    }

    private void markEmitableDirty() {
        if (isClientSide()) {
            return;
        }
        emitableDirty = true;
        wakeUp();
    }

    private void wakeUp() {
        getMainNode().ifPresent((grid, node) -> grid.getTickManager().alertDevice(node));
    }

    private void refreshEmitable() {
        emitableDirty = false;
        var next = computeEmitable();
        if (!next.equals(emitable)) {
            emitable = next;
            syncCraftingWatcher();
            recomputePending();
            if (getMainNode().isReady()) {
                ICraftingProvider.requestUpdate(getMainNode());
            }
        }
    }

    private Set<AEKey> computeEmitable() {
        if (!getMainNode().isActive()) {
            return Set.of();
        }
        if (!getConfigManager().getSetting(Settings.ACCESS).isAllowExtraction()) {
            return Set.of(); // Write-only bus: the network can't take anything out of it, so promise nothing.
        }
        if (getInternalHandler() instanceof NullInventory) {
            return Set.of(); // Not attached to anything.
        }
        var result = new HashSet<AEKey>();
        int inUse = getCraftableSlotsInUse();
        for (int i = 0; i < inUse; i++) {
            var key = craftable.getKey(i);
            if (key != null) {
                result.add(key);
            }
        }
        return Set.copyOf(result);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // ICraftingProvider: no patterns, only "emitable" (= unlimited as far as the planner is concerned) keys.
    // ---------------------------------------------------------------------------------------------------------------

    @Override
    public List<IPatternDetails> getAvailablePatterns() {
        return List.of();
    }

    @Override
    public boolean pushPattern(IPatternDetails patternDetails, KeyCounter[] inputHolder) {
        return false;
    }

    @Override
    public boolean isBusy() {
        return false;
    }

    @Override
    public Set<AEKey> getEmitableItems() {
        return getMainNode().isActive() ? emitable : Set.of();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // ICraftingWatcherNode: track which of our keys a CPU is waiting for.
    // ---------------------------------------------------------------------------------------------------------------

    @Override
    public void updateWatcher(IStackWatcher newWatcher) {
        this.craftingWatcher = newWatcher;
        syncCraftingWatcher();
        recomputePending();
    }

    @Override
    public void onRequestChange(AEKey what) {
        if (!emitable.contains(what)) {
            return;
        }
        var grid = getMainNode().getGrid();
        boolean requested = grid != null && grid.getCraftingService().isRequesting(what);
        if (requested ? pending.add(what) : pending.remove(what)) {
            if (requested) {
                if (storageWatcher != null) {
                    storageWatcher.add(what);
                }
                deliveryDirty = true;
                wakeUp();
            } else {
                if (storageWatcher != null) {
                    storageWatcher.remove(what);
                }
                returnedFinalOutputs.remove(what);
            }
        }
    }

    @Override
    public void onCraftableChange(AEKey what) {
    }

    private void syncCraftingWatcher() {
        if (craftingWatcher != null) {
            craftingWatcher.reset();
            for (var key : emitable) {
                craftingWatcher.add(key);
            }
        }
    }

    private void recomputePending() {
        pending.clear();
        var grid = getMainNode().getGrid();
        if (grid != null) {
            var craftingService = grid.getCraftingService();
            for (var key : emitable) {
                if (craftingService.isRequesting(key)) {
                    pending.add(key);
                }
            }
        }
        returnedFinalOutputs.keySet().retainAll(pending);
        syncStorageWatcher();
        if (!pending.isEmpty()) {
            deliveryDirty = true;
            wakeUp();
        }
    }

    private void syncStorageWatcher() {
        if (storageWatcher != null) {
            storageWatcher.reset();
            for (var key : pending) {
                storageWatcher.add(key);
            }
        }
    }

    /**
     * IStorageWatcherNode as a separate object: its updateWatcher() clashes with ICraftingWatcherNode's.
     */
    private final class StorageWatcher implements IStorageWatcherNode {
        @Override
        public void updateWatcher(IStackWatcher newWatcher) {
            storageWatcher = newWatcher;
            syncStorageWatcher();
        }

        @Override
        public void onStackChange(AEKey what, long amount) {
            // A key a CPU waits for changed amount on the network (e.g. it appeared in our inventory): try again.
            if (pending.contains(what)) {
                deliveryDirty = true;
                wakeUp();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Delivering promised items to waiting crafting CPUs
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * How often to retry delivery while something is pending even without a change notification (safety net, e.g. for
     * inventories whose changes AE2 can't observe).
     */
    private static final int FALLBACK_RETRY_TICKS = 100;
    /**
     * From this many pending keys on, read the inventory once instead of probing it once per key.
     */
    private static final int SNAPSHOT_THRESHOLD = 4;

    /**
     * @return true if anything was delivered
     */
    private boolean deliverToWaitingCpus() {
        var grid = getMainNode().getGrid();
        if (grid == null || !getMainNode().isActive()
                || !(grid.getCraftingService() instanceof CraftingService cpus)) {
            return false;
        }

        var storage = getInternalHandler();
        var energy = grid.getEnergyService();
        var fast = getFastExtractor();
        // Extraction goes through the fast path when there is one; putting things back always uses AE2's path.
        MEStorage extractFrom = fast != null ? new ExtractorStorage(fast, storage) : storage;
        // A snapshot is itself a full scan, so only use it when there is no fast path.
        KeyCounter snapshot = fast == null && pending.size() >= SNAPSHOT_THRESHOLD ? storage.getAvailableStacks() : null;
        boolean delivered = false;

        // Copy: inserting into a CPU can complete a job, which can call back into onRequestChange.
        for (var key : List.copyOf(pending)) {
            long requested = cpus.getRequestedAmount(key);
            if (requested <= 0) {
                continue;
            }
            if (snapshot != null && snapshot.get(key) <= 0) {
                continue; // not in the inventory, skip probing it
            }

            // Don't hand over again what we already delivered as a job's final output and put back (see below).
            long alreadyCounted = returnedFinalOutputs.getOrDefault(key, 0L);
            long toDeliver = requested;
            if (alreadyCounted > 0) {
                long inInventory = snapshot != null ? snapshot.get(key)
                        : extractFrom.extract(key, Long.MAX_VALUE, Actionable.SIMULATE, source);
                if (inInventory < alreadyCounted) {
                    alreadyCounted = inInventory; // someone took some of it out
                    returnedFinalOutputs.put(key, alreadyCounted);
                }
                toDeliver = Math.min(requested, inInventory - alreadyCounted);
                if (toDeliver <= 0) {
                    continue;
                }
            }

            long extracted = StorageHelper.poweredExtraction(energy, extractFrom, key, toDeliver, source);
            if (extracted <= 0) {
                continue;
            }
            delivered = true;

            // Hand the items directly to the CPUs (this is what the crafting service's interception storage does
            // when items enter the network). Going straight there means nothing can be routed elsewhere.
            long inserted = cpus.insertIntoCpus(key, extracted, Actionable.MODULATE);

            // A remainder happens e.g. when the key is the final output of a job without a requester: the CPU counts
            // it as delivered but doesn't keep it. Put it back so it ends up in network storage.
            long leftover = extracted - inserted;
            if (leftover > 0) {
                long putBack = storage.insert(key, leftover, Actionable.MODULATE, source);
                leftover -= putBack;
                // These were already counted towards the job; remember them so they aren't counted twice.
                // Otherwise directly requesting a listed key would just cycle the same stock and "complete".
                returnedFinalOutputs.merge(key, putBack, Long::sum);
            }
            if (leftover > 0) {
                leftover -= StorageHelper.poweredInsert(energy, grid.getStorageService().getInventory(), key,
                        leftover, source);
            }
            if (leftover > 0) {
                LOG.warn("Crafty Storage Bus at {} voided {}x {}: nowhere to put it back",
                        getBlockEntity().getBlockPos(), leftover, key);
            }
        }
        return delivered;
    }

    /**
     * Our share of the tick. Does nothing at all unless something changed: an idle bus costs about the same as a
     * regular storage bus, and unrelated crafting elsewhere on the network costs nothing.
     */
    @Nullable
    private FastExtractor getFastExtractor() {
        var target = getLevel().getBlockEntity(getBlockEntity().getBlockPos().relative(getSide()));
        var mode = FastExtraction.mode;
        if (target != fastExtractorTarget || mode != fastExtractorMode
                || (fastExtractor != null && !fastExtractor.isValid())) {
            fastExtractorTarget = target;
            fastExtractorMode = mode;
            fastExtractor = FastExtraction.forTarget(target, getSide().getOpposite());
        }
        return fastExtractor;
    }

    private TickRateModulation tickCrafty(int ticksSinceLastCall) {
        if (emitableDirty) {
            refreshEmitable();
        }
        if (pending.isEmpty()) {
            return TickRateModulation.SLEEP; // leave the tick rate to the storage bus
        }

        ticksSinceDeliveryAttempt += ticksSinceLastCall;
        if (deliveryDirty || ticksSinceDeliveryAttempt >= FALLBACK_RETRY_TICKS) {
            deliveryDirty = false;
            ticksSinceDeliveryAttempt = 0;
            if (deliverToWaitingCpus()) {
                deliveryDirty = true; // there may be more; check again right away
                return TickRateModulation.URGENT;
            }
        }
        // Waiting for items: rely on change notifications, plus the slow fallback retry.
        return TickRateModulation.IDLE;
    }

    /**
     * Runs the regular storage bus tick, then our own; ticks at the faster of the two requested rates.
     */
    private final class Ticker implements IGridTickable {
        @Override
        public TickingRequest getTickingRequest(IGridNode node) {
            var base = CraftyStorageBusPart.this.getTickingRequest(node);
            return new TickingRequest(base.minTickRate(), base.maxTickRate(), false, true);
        }

        @Override
        public TickRateModulation tickingRequest(IGridNode node, int ticksSinceLastCall) {
            var base = CraftyStorageBusPart.this.tickingRequest(node, ticksSinceLastCall);
            if (isClientSide()) {
                return base;
            }
            var ours = tickCrafty(ticksSinceLastCall);
            // TickRateModulation is ordered from slowest (SLEEP) to fastest (URGENT).
            return ours.ordinal() > base.ordinal() ? ours : base;
        }
    }
}
