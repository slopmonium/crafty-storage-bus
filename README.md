# Crafty Storage Bus

An addon for **Applied Energistics 2** (Minecraft **1.20.1**, **Forge**) that adds the **Crafty Storage Bus**.

It is a normal AE2 Storage Bus with one extra page in its UI: a **craftable list**. Every item or fluid on that list
is treated by autocrafting as if the attached inventory had an *unlimited* supply of it. Use it for inventories that
refill on their own, such as farm outputs, mob drops or cobblestone generators. Autocrafting will happily plan with
whatever amount it needs and then collect the items as they show up.

![Scene](docs/screenshots/01_scene_overview.png)

## Features

- **Acts exactly like an AE2 Storage Bus** for storage: same filter (partition), upgrade slots (capacity, fuzzy,
  inverter, void), priority, access mode, storage filter, "filter on extract", memory card support. The network sees
  **all** items in the attached inventory, as usual.
- **Craftable list** (the *Craftable Items* tab, next to *Priority*): "ghost" slots that work like the filter grid,
  including its size: 18 slots, plus 9 per **capacity card** (up to 63). Click an item onto a slot or drag one in from
  JEI/REI/EMI. Only entries on this list are treated as unlimited. The list is independent of the storage filter.
  As with AE2's filter, entries in rows that are no longer unlocked stop counting, and are cleared while the list is
  open.
- **Upgrade cards** work exactly as on AE2's storage bus. It accepts the same cards in the same numbers: capacity ×5,
  fuzzy, inverter and void ×1, plus anything another addon allows on the storage bus. They have the same effect on
  storage: capacity unlocks filter rows (and craftable rows), fuzzy makes the filter fuzzy, inverter turns the filter
  into a blacklist, and void voids overflow. Fuzzy and inverter apply to the storage filter only, not to the
  craftable list.
- **Fluids work too.** Attach the bus to a tank. To list a fluid, **right-click** a slot with a filled bucket or tank
  (left-click lists the bucket *item*, as in AE2's own filters), or drag the fluid in from JEI/REI/EMI.
- **Add From Attached Inventory** button (wrench icon in the Craftable Items page): adds every item and fluid type
  currently in the attached inventory to the free unlocked slots, keeping existing entries and skipping duplicates. **Clear** empties
  the list.
- Distinct look: AE2's original storage bus sides, a crafting-grid face, and a back plate whose lights match the
  face's yellow and blue.

| Bus UI (new *Craftable Items* tab) | Craftable list, after *Add From Attached Inventory* |
|---|---|
| ![Bus UI](docs/screenshots/03_bus_ui.png) | ![Craftable list](docs/screenshots/06_craftable_list_filled.png) |

## How it works

Both setups below have a chest with **4 Stone** and a pattern *4 Stone → 4 Stone Bricks*. Both players request
**16 Stone Bricks**, which needs 16 Stone:

| Regular Storage Bus | Crafty Storage Bus (Stone on the craftable list) |
|---|---|
| ![Regular](docs/screenshots/07_craft_plan_regular_bus.png) | ![Crafty](docs/screenshots/08_craft_plan_crafty_bus.png) |
| Missing: 12, so the job can't start. | Nothing missing, so the job can start. |

With the Crafty bus, the 4 Stone that really exist are taken right away. The remaining 12 are a *promise*. AE2
shows them the same way it shows items from a Level Emitter with a Crafting Card: "Available: 16" (4 real + 12
promised) and "To Craft: 12" (the promised part). The crafting CPU then waits for them:

![CPU waiting](docs/screenshots/09_cpu_waiting_for_promised_stone.png)

As soon as Stone appears in the chest, the bus pulls it out and hands it straight to the waiting CPU, and the job
finishes:

![Done](docs/screenshots/10_job_done_terminal.png)

Under the hood the bus registers each listed item as an *emitable* item through AE2's `ICraftingProvider` API. That
is the same mechanism the Level Emitter uses in "emit to craft" mode. While a CPU is waiting for a listed item, the
bus moves it from the attached inventory directly into the CPU.

Notes:

- If the attached inventory never gets more of a promised item, the job waits until you cancel it (that's the
  promise).
- Listed items also show up as *craftable* in terminals, like level-emitter items do.
- A bus set to **write-only** access promises nothing, since the network can't take anything out of it. The same
  goes for a bus that is unpowered, has no channel, or isn't attached to an inventory.
- Several Crafty buses can promise the same item; each one delivers what it has.
- Requesting a listed item or fluid *directly* (e.g. "craft 5000 mB Water" in a terminal) makes AE2 promise the whole
  amount. The job then completes once that much has passed through the attached inventory: stock that is already
  there counts once and isn't re-counted.

### Fluids

Same thing with a tank holding 1000 mB of water, a pattern *1000 mB Water → 1 Ice*, and a request for 4 Ice. AE2
shows fluids in buckets: "Available: 4" (1 real + 3 promised), "To Craft: 3", and nothing missing.

| Water on the craftable list (via *Add From Attached Inventory*) | Crafting plan |
|---|---|
| ![Fluid list](docs/screenshots/12_fluid_craftable_list.png) | ![Fluid plan](docs/screenshots/13_fluid_craft_plan.png) |

![Fluid setup](docs/screenshots/11_fluid_setup.png)

(The light-blue block is a dev-only test tank, because vanilla has no fluid tank. In a real game, use any modded
tank.)

## AE2 network profiler (operators)

An in-world tick-time heatmap for AE2 networks, styled after the
[Observable](https://www.curseforge.com/minecraft/mc-mods/observable) mod, plus the network-wide costs Observable
can't see.

**Keys (rebindable under *Options → Controls → Crafty Storage Bus*):**
- **F7**: look at any block or part of an AE2 network and press it to start profiling that network; press again to
  stop. Only operators (permission level 2) can profile.
- **F8**: interact with the profiler windows. You get a mouse cursor, but the game keeps running and isn't darkened,
  so the heatmap stays live behind the windows. Press F8 or Esc to go back to playing.

**In the world:**
- **Boxes:** every ticking block of the network (buses, assemblers, pattern providers, …) gets a see-through box,
  green → yellow → red at 20 μs/t. Cable bus parts get a box on their own side.
- **Labels:** a white "μs/t" label sits over each block, as in Observable, with a dark plate behind it. Labels never
  overlap: where they would, the hotter (then nearer) block keeps its label.
- **Cables:** a thin blue line runs along every cable connection of the network, drawn over everything, so you can see
  the network's layout through walls.
- **Selection:** a block selected in the list gets a pulsing white outline and a guide line from your view to it.

**Windows** (shown on the HUD while playing; usable in F8 mode):
- **AE2 Profiler:**
  - toggles for boxes, labels, cables and "panels in HUD" (turn panels off to see only the world overlay);
  - "Labels ≥ N μs/t", to hide cheap blocks' labels;
  - text size;
  - *Stop profiling* and *Reset layout* buttons.
- **Blocks:** every ticking block with its position and μs/t. It has a filter box, and you can sort by clicking the
  column headers. Click a row to locate that block in the world.
- **Network overhead:** AE2's per-tick work that isn't any block's own tick:
  - *Crafting CPUs*: running jobs;
  - *Crafting planning*;
  - *Item list refresh*: for level emitters and other watchers;
  - *Energy*;
  - *Channels*;
  - *Tick scheduler*;
  - *Open terminals*: syncing their item lists to players;
  - *Other services*.

  It also shows the sum of block ticks and the network's total ms/t, with bars for comparison. Hovering a row explains
  it. *Setup, all networks* shows AE2's server-wide block setup, which isn't counted in the network total.
- **By type:** totals per block type. Click a type to filter the block list by it.

Windows can be dragged by their title, collapsed with ▼, resized from the corner and scrolled with the mouse wheel.
They shrink to their content and are semi-transparent. The layout and settings persist in
`config/craftystoragebus-profiler.json`.

| | |
|---|---|
| ![HUD](docs/screenshots/35_profiler_hud_layout.png) | ![Interactive](docs/screenshots/36_profiler_interactive_tooltip.png) |
| While playing: overhead and per-type totals on the left, status and blocks on the right, heatmap and cable lines in the world | F8: interactive windows over the live game; hovering a row explains it |
| ![Locate](docs/screenshots/37_profiler_filter_and_locate.png) | ![World only](docs/screenshots/38_profiler_cables_world_only.png) |
| Block list filtered to "export"; the selected export bus is outlined, with a guide line pointing to it | Panels off: only the world overlay. The blue line follows every cable |
| ![Cables on buses](docs/screenshots/39_profiler_cables_buses.png) | ![Controller](docs/screenshots/40_profiler_controller.png) |
| Cable lines along the 100-bus lines | A Crafty bus on a Functional Storage controller: the hottest block |

**How it works:**
- **Block timings:** while anyone is profiling, the server switches on AE2's per-block tick timing (the switch behind
  `/ae2 tickmonitor`) and restores the previous setting when the last session ends.
- **Overhead timings:** these come from small Mixin hooks into AE2. They time each network service's tick, crafting
  calculations, terminal syncing and AE2's block-setup queue, and only measure while profiling. All hooks are
  optional: if an AE2 update moves something, that row reads 0 and the game is unaffected.
- **Updates:** values are per server tick, averaged over the last 5 seconds and updated every second.
- **Cable lines:** these are rebuilt and re-sent only when the network's layout changes. The trigger is AE2 repathing
  the network (on any node or connection change), with two fallbacks: a change in the network's node count, and a
  30-second refresh.
- **Client panels:** the sorted and filtered block list, the per-type totals and the display names are computed once
  per update (or when you change the sort or filter), not every frame. World labels use a hottest-first order that
  is also computed once per update.
- **Cost of profiling:** it adds a small stopwatch cost to every AE2 network on the server.

The per-type breakdown it enabled (system benchmark, 60 s under load, μs per tick):

| Node type | Regular bus → controller | Crafty bus → controller | 100 regular buses | 100 Crafty buses |
|---|---|---|---|---|
| The storage bus(es) themselves | 74.6 | 81.9 | 18.8 | 21.5 |
| Export buses (2) | 44.3 | 24.7 | 25.0 | 17.5 |
| Import bus | 20.7 | 7.7 | 13.2 | 7.9 |
| Whole AE2 update | 0.407 ms | 0.308 ms | 0.246 ms | 0.246 ms |

The Crafty bus's own tick costs about 10–15% more than a regular storage bus's (single run). On drawer blocks the
import/export buses get much cheaper, because their inserts and extracts use the slot cache, so the network as a
whole comes out ahead or even.

## Recipe

Shapeless: **ME Storage Bus + Level Emitter + Crafting Card**.

## Install

Put `craftystoragebus-1.0.1.jar` in your `mods` folder next to:

- Minecraft Forge 1.20.1 (47.1.3 or newer)
- Applied Energistics 2 15.4.x for Forge 1.20.1 (and its dependency GuideME)

It is needed on both the server and the client.

## Building

Requires a **JDK 17** (ForgeGradle's tooling insists on it).

```sh
./gradlew build                 # -> build/libs/craftystoragebus-1.0.1.jar
./gradlew runGameTestServer     # headless server running the in-game tests (src/gametest)
./gradlew runClient             # dev client with AE2 loaded
```

### Continuous builds and releases

`.github/workflows/build.yml` builds the jar on every push to `main`, on pull requests, and on manual
runs, and uploads it as a workflow artifact.

To publish a release, push a version tag:

```
git tag v1.0.1
git push origin v1.0.1
```

The workflow builds with the tag's version (`v1.2.3` builds `craftystoragebus-1.2.3.jar`, overriding
`mod_version` in `gradle.properties`) and creates a GitHub Release with the jar attached and
generated release notes. A release drafted on GitHub's "Draft a new release" page with a new `v*` tag works
the same way: the jar is attached to it.

`.github/workflows/gametests.yml` runs the in-game tests (benchmarks skipped), once with the storage mods and once
without them (`-PnoCompatMods`). It is on standby: it only runs when started by hand from the Actions tab
(GameTests → Run workflow). To run it on every push as well, add `push` / `pull_request` triggers to its `on:` block.

### In-game tests

`src/gametest` holds Forge GameTests that build real AE2 networks (energy cell, crafting CPU, pattern provider +
molecular assembler, chest) and check that:

1. the Crafty bus with Stone listed plans 16 Stone Bricks with nothing missing, then completes the job as Stone
   trickles into the chest;
2. a regular storage bus reports the 12 Stone as missing;
3. a Crafty bus with an empty list promises nothing;
4. it still behaves as storage (unlisted items visible, insert/extract go to the chest);
5. *Add From Attached Inventory* adds the right items without duplicates;
6. on a water tank, *Add From Attached Inventory* lists water and the planner then treats it as unlimited;
7. a regular bus on the same tank reports the water as missing;
8. a full fluid job: requesting 5000 mB with 1000 mB in the tank waits until 4000 mB more is poured in, then
   completes with 5000 mB in the tank.

**Conservation tests.** The bus only *promises* items; nothing may come out that wasn't physically put in:

9. the network sees exactly the real chest contents, and extracting 100 stone yields only the 4 that exist;
10. 4 stone + 16 bricks requested, then 6 more stone arrive: exactly 8 bricks get crafted and the job keeps waiting.
    Cancelling returns the 2 leftover stone (10 stone in = 8 bricks + 2 stone out), and the network never shows
    promised stone;
11. cancelling a promise-backed job right away returns exactly the 4 real stone;
12. directly requesting 10 stone with 4 in the chest: the job keeps waiting (the existing 4 count once and are never
    re-counted), then completes with exactly 10 once 6 more arrive;
13. two Crafty buses promising the same item don't double-deliver: 5 stone arriving at each delivers exactly 10.

Promises are fulfilled by *any* real item reaching the network (e.g. an import bus), as with AE2's Level Emitter
crafting. The items are real either way.

### Performance

`BenchmarkGameTests` (optional tests, run with the others) puts 200 storage buses on one network. 10 crafting CPUs
are permanently busy with unrelated jobs, and 20 Crafty buses wait for diamonds on empty chests. An identical network
with regular storage buses is the control. It reports AE2's measured tick time for all bus nodes, prefixed
`[benchmark]` in the log:

| 200 buses | bus tick time per server tick |
|---|---|
| Regular storage buses (control) | 0.056–0.070 ms |
| Crafty, before optimizing | 0.180 ms |
| Crafty, now | 0.039–0.052 ms |

How it stays cheap:
- Only listed keys a CPU is actually waiting on are checked. That set is kept up to date by AE2's request-change
  notifications, so unrelated crafting costs nothing.
- Delivery is tried when a waited-for key changes on the network, with a slow fallback retry every 100 ticks. The bus
  does not poll.
- The promise list is recomputed only when it can change: list edits, settings changes, or storage remount (which
  covers power, channel and attach/detach).
- With nothing to do, the bus leaves its tick rate entirely to the normal storage-bus logic and can sleep.
- With several waited-for keys, the inventory is read once instead of once per key.

### Drawer / storage-controller mods

When a Crafty bus is attached to a **Functional Storage** or **Sophisticated Storage** block (e.g. their storage
controllers), it uses a **slot cache**. It remembers which slot each item was last found in or inserted into, tries
that slot first, and falls back to AE2's full scan if the item has moved, so it is always correct. Items in drawers
and barrels rarely move, so the cache almost always hits.

The cache is used for both:
- **crafting deliveries** (promised items handed to waiting CPUs), and
- **normal storage-bus traffic**: network extracts (terminals, export buses, job starts), network inserts, and the
  "preferred storage" check AE2 runs on every storage for every item entering the network. For this, the bus mounts
  AE2's own storage bus inventory wrapped so item operations use the cache. The bus rules (filter, inverter, access
  mode, filter on extract, void card) are applied exactly as AE2 applies them. A differential test runs the same
  operations against AE2's path and the fast path under all 60 setting combinations and requires identical results and
  contents. The 60 combinations cover access mode, filter on extract, no filter / whitelist / inverter / a
  capacity-card filter row / a fuzzy filter, and the void card.

Neither mod is required. They're detected by block entity namespace, so the mod doesn't reference them at all. On any
other block (and without these mods) the bus behaves exactly like AE2's. All tests also pass with `-PnoCompatMods`,
which leaves the storage mods out of the dev runtime.

Measured on real controllers with 64 storages, with the item near the end of the slot list
(`benchSophisticatedCalls` / `benchFunctionalCalls`, medians per call):

| Operation | Sophisticated (624 slots): AE2 → slot cache | Functional Storage (256 slots): AE2 → slot cache |
|---|---|---|
| Crafting delivery (extract) | 57.2 → 0.39 µs | 23.3 → 0.47 µs |
| Extract, item present | 53.8 → 0.39 µs | 22.9 → 0.51 µs |
| Insert, item already stored | 390 → 2.2 µs | 33.3 → 0.57 µs |
| "Preferred storage" check | 56.3 → 0.45 µs | 22.6 → 0.48 µs |
| Extract, item absent | 57.5 → 54.3 µs (unchanged) | 22.2 → 21.5 µs (unchanged) |
| AE2's change monitor (full scan, every bus tick) | 19.9 µs (unchanged) | 19.2 µs (unchanged) |

What stays slow is AE2's own work that a cache can't shortcut: lookups of items the controller doesn't hold, and the
per-tick change monitoring. Both mods' controllers are slow to scan because each slot lookup searches through the
connected storages.

Not used: Sophisticated Storage's own item-indexed `extractItem(ItemStack, boolean)`. When an item is spread over
several storages and the first can't cover the request, it takes more than asked from the next storage and *loses*
the excess. The regression test `sophisticatedControllerDeliversExactly` (10 + 30 items arrive, 25 needed: exactly 25
leave storage) covers this exact case.

### System benchmark: ME Drive vs. Crafty buses on drawers

`SystemBenchmarkGameTests` builds the same small AE2 system five times, each with a different storage, and keeps it
under constant load (`SystemBench`):

- **Crafting:** 2 crafting CPUs keep re-requesting chests, furnaces, sticks and crafting tables through a pattern
  provider with 4 molecular assemblers. Planks and cobblestone are topped up every second.
- **Import/export:** an import bus and two export buses, each with 4 speed cards, run a closed loop. Export bus 1 pulls
  9 item types into a chest, the test moves them to the import bus' chest every tick, and they come back in. Export
  bus 2 removes the crafted products.
- **Storage:** 100 item types × 1000 items, identical in every variant. The 4 products start at 0, so every product
  leaving the system was really crafted. Crafty buses list raw materials only.

Every variant did the same work: 52 crafting jobs, ~12.5 crafted items/s and ~300 items/s through import/export over
the 60 s measurement.

| Storage | Grid nodes | **AE2 per-tick work under load** (mean / median / p95) | Idle | of which node ticks |
|---|---|---|---|---|
| ME Drive, 10 × 64k cells (10 types each) | 29 | **0.230** / 0.185 / 0.558 ms | 0.137 | 0.056 |
| 100 Crafty buses → 100 drawers | 185 | **0.264** / 0.226 / 0.609 ms | 0.154 | 0.095 |
| 100 regular storage buses → 100 drawers | 185 | 0.290 / 0.236 / 0.684 ms | 0.178 | 0.118 |
| 1 Crafty bus → Functional Storage controller (100 drawers) | 34 | 0.295 / 0.276 / 0.596 ms | 0.148 | 0.133 |
| 1 regular storage bus → the same controller | 34 | 0.455 / 0.378 / 1.093 ms | 0.290 | 0.229 |

Medians of 3 runs. "AE2 per-tick work" is the time spent in the tick event handlers where AE2 runs all its grid
updates: node ticks (buses, assemblers, providers), network storage, crafting CPUs and crafting calculations
(`TickTimer`). Whole server ticks measured ~2.0–2.6 ms in every variant. Run-to-run noise from Minecraft and the test
server (empty-server baselines ranged from 1.8 to 5.1 ms) is larger than the differences between variants.

Takeaways:
- 100 Crafty buses on 100 drawers cost about 0.03 ms per tick more than one ME Drive (~15%), and slightly less than
  100 regular storage buses. Either way it's under 1% of a 50 ms tick.
- One bus on a drawer controller is the most expensive layout, because AE2 rescans the whole controller on every bus
  tick. The Crafty bus's slot cache cuts the AE2 work there by about a third (0.455 → 0.295 ms).

Run it with `./gradlew runGameTestServer -Pbenchmarks=systems` (results are logged as `[benchmark-system]`). It
uses AE2's infinite-channel mode so 100 buses need no controller. The drawer variants need Functional Storage in the
dev runtime and are skipped without it.

| | |
|---|---|
| ![All five systems](docs/screenshots/20_systems_overview.png) | ![Drive system](docs/screenshots/21_system_drive.png) |
| All five systems under load (nearest: regular bus on controller; farthest: the drive system) | The core: CPUs, pattern provider with assemblers, import/export chests, ME Drive |
| ![Crafty drawers](docs/screenshots/22_system_crafty_drawers.png) | ![Buses](docs/screenshots/23_crafty_buses_on_drawers.png) |
| 100 Crafty buses on 100 drawers | Looking down a cable line: a Crafty bus facing each drawer |
| ![Controller](docs/screenshots/24_system_crafty_controller.png) | ![Drive](docs/screenshots/25_drive_with_cells.png) |
| One Crafty bus on a Functional Storage controller linking 100 drawers | The drive: ten 64k cells, 10 types each |
| ![Terminal](docs/screenshots/26_crafty_drawers_terminal.png) | ![Crafting](docs/screenshots/27_crafty_drawers_crafting.png) |
| Terminal of the Crafty-drawers system | Both CPUs busy (chests and furnaces) |

The screenshots come from `./gradlew runScreenshotClient -Pscreenshots=systems`, which builds all five systems in a
world and runs them under the same load.

The screenshots were made by `ScreenshotDirector` (also in `src/gametest`, dev-only) with
`./gradlew runScreenshotClient`, which builds the demo world and captures each step.

### Dev-only files

- `gradle/dev/ae2_accesstransformer.cfg` is a copy of AE2's own access transformer, applied to the *dev* Minecraft
  jar so AE2 can run under ForgeGradle. It is not shipped in the mod jar.
- `src/gametest/**` (tests, screenshot director, and the dev-only test tank block) is not included in the mod jar.

## Technical notes

- Optional integrations live in `extraction/`. `FastExtraction` picks a strategy per attached block entity.
  `SlotHintExtractor` mirrors AE2's own item-handler extraction and insertion semantics. `FastPathStorage` is the
  wrapper mounted for normal storage-bus traffic.

- Package: `net.blumonium.craftystoragebus`. Mod id: `craftystoragebus`.
- `CraftyStorageBusPart` extends AE2's `StorageBusPart`, so storage behaviour is AE2's own code. Because AE2's storage
  bus tick methods are `final`, the part registers a wrapping `IGridTickable` that runs the storage bus tick first and
  then its own delivery logic.
- The two menus are created with AE2's `MenuTypeBuilder`, which registers them under the `ae2` namespace
  (`ae2:craftystoragebus_storage_bus`, `ae2:craftystoragebus_craftable_list`). For the same reason the screen
  layout files live in `assets/ae2/screens/craftystoragebus_*.json`, since AE2 loads screen styles from its own
  namespace.
- Only AE2's public API plus a few stable internals (`StorageBusPart`, `StorageBusMenu`/`Screen`, `CraftingService`)
  are used. Built and tested against AE2 15.4.12.

## License

Code: MIT (see `LICENSE`). The two textures in
`assets/craftystoragebus/textures` (face and back) are original. The models only *reference* AE2's storage bus
models and side texture at runtime; no AE2 art is redistributed.
