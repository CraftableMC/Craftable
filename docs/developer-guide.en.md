# Developer Guide

[简体中文](developer-guide.zh-CN.md) · [Documentation](README.md) · [User guide](user-guide.en.md) · [Development reference index](development/README.md)

This guide helps contributors set up the project, locate responsibilities, and preserve safety boundaries. It links to detailed designs, implementation notes, and acceptance records in the development references.

## 1. Environment and build

- A Java 21 JDK.
- This checkout targets Minecraft 1.21.1 and NeoForge 21.1.235; [gradle.properties](../gradle.properties) is the version source of truth.
- Use the bundled Gradle Wrapper instead of installing Gradle separately. Its version is pinned in the [wrapper configuration](../gradle/wrapper/gradle-wrapper.properties); [build.gradle](../build.gradle) defines the toolchain, dependencies, and source sets.

Build from the repository root:

```text
# Windows PowerShell
.\gradlew.bat build

# Linux / macOS
./gradlew build
```

Artifacts are written to `build/libs/`. Initial dependency and game-asset setup needs network access; use offline mode only with a complete cache. Do not commit generated artifacts, development worlds, or caches into the source tree.

Import the repository as a Gradle project in your IDE and use Java 21.

## 2. Source layout and module responsibilities

| Location | Responsibility | Boundary |
| --- | --- | --- |
| `src/main/java/` | Mod implementation and GameTests discovered through NeoForge | Must not depend on integrationTest; dedicated servers must not load client rendering classes |
| `src/main/resources/` | Mod metadata, languages, and narrowly scoped Mixin configurations | Do not declare the whole production package root as a Mixin package |
| `src/test/` | JUnit unit tests | Pure-model checks do not replace real menu, transaction, or network acceptance |
| `src/integrationTest/` | Real clients, dedicated server connections and cache restarts | A separate source set, excluded from the release JAR |
| `tests/` | Regression entry point, coverage boundaries, and datapack instructions | Maintain test commands and groups here only |

See the [architecture](development/02-architecture.md) for current responsibilities and the [Pre-M5 audit](development/17-production-behavior-audit.md) for examples of tracing a change through the code. Both are in Chinese.

| Responsibility | Entry points | State ownership and threading |
| --- | --- | --- |
| Environment discovery | [EnvironmentScanner](../src/main/java/org/craftablemc/craftable/environment/EnvironmentScanner.java) | The server game thread discovers loaded, usable, authorized sources; live endpoints are never given to clients |
| Recipe knowledge | [CraftingRecipes](../src/main/java/org/craftablemc/craftable/recipe/CraftingRecipes.java) | Each side owns its generation of the static catalog, and only the server persists static relations; asynchronous knowledge I/O receives only immutable snapshots and rejects stale-generation writes |
| Shared planning core | [CraftSearch](../src/main/java/org/craftablemc/craftable/planner/CraftSearch.java), [ResourceLedger](../src/main/java/org/craftablemc/craftable/planner/ResourceLedger.java) | Computes against frozen input and conserves inputs and outputs; the core must not reference client classes |
| Client computation and presentation | [ClientBrowsePlanner](../src/main/java/org/craftablemc/craftable/client/recipebook/ClientBrowsePlanner.java), [ClientRecipeStatusStore](../src/main/java/org/craftablemc/craftable/client/recipebook/ClientRecipeStatusStore.java) | The client thread owns tasks, accumulated allowances, and dynamic results; caches and graph projections are not execution authorization |
| Authoritative review and commit | [CraftingService](../src/main/java/org/craftablemc/craftable/execution/CraftingService.java), [CraftWitnessValidator](../src/main/java/org/craftablemc/craftable/execution/CraftWitnessValidator.java), [CraftingTransaction](../src/main/java/org/craftablemc/craftable/execution/CraftingTransaction.java) | The server game thread revalidates before commit. Instant crafts deliver immediately. Timed jobs take inputs at startup and track progress until delivery |
| Timed processing | [FurnaceJobs](../src/main/java/org/craftablemc/craftable/execution/FurnaceJobs.java), [TimedOrder](../src/main/java/org/craftablemc/craftable/execution/TimedOrder.java), [TimedOrderStore](../src/main/java/org/craftablemc/craftable/execution/TimedOrderStore.java), [ProcessingStations](../src/main/java/org/craftablemc/craftable/execution/ProcessingStations.java), [TimedOrderProgress](../src/main/java/org/craftablemc/craftable/execution/TimedOrderProgress.java) | `FurnaceJobs` starts, advances and settles orders. The other classes validate orders, persist and isolate records, choose stations and sync progress to the owner, respectively. |
| Short-lived sessions and networking | [CraftingSessions](../src/main/java/org/craftablemc/craftable/execution/CraftingSessions.java), [CraftablePayloadHandlers](../src/main/java/org/craftablemc/craftable/network/CraftablePayloadHandlers.java) | Own sequence/token/source bindings and network handoff respectively; world reads and writes return to the server game thread |
| Configuration and UI | [ConfigSettings](../src/main/java/org/craftablemc/craftable/config/ConfigSettings.java), [CraftableSettingsScreen](../src/main/java/org/craftablemc/craftable/client/CraftableSettingsScreen.java) | Registered specs are the only source of truth; ordinary screens own bounded drafts, and remote rules come only from the current authoritative snapshot |

<a id="identity"></a>

### Project identity and compatibility

CraftableMC maintains the project. The Maven group is `org.craftablemc`, and the Java package root is `org.craftablemc.craftable`. The mod ID and resource namespace are still `craftable`, and the metadata name is Craftable. In-game features use Recipe Book in English and 配方书 in Chinese.

The two Mixin configurations are confined to `client.mixin` and `menu.mixin`. When changing packages, check the mod entry class, Mixin declarations, reflection strings, test discovery, and source links together. Check the clean-build JAR and IDE output for stale classes.

Development builds do not retain compatibility layers for old Java packages, configuration formats, or calling signatures. If you depend on an old package name, update your imports and recompile. When structures change, update the callers and current tests together rather than hiding missing rule inputs behind defaults. A Java package change should not also change the mod ID, saved worlds, or recipe IDs.

## 3. Checks to preserve

The current [network protocol](../src/main/java/org/craftablemc/craftable/network/CraftablePayloads.java) is **23**. Use the same build on both ends. Each [progress packet](../src/main/java/org/craftablemc/craftable/network/FurnaceProgressPayload.java) goes only to the owner and replaces their list of up to eight orders. An empty list clears the display. Check the connection and the recipient's current dimension on receipt. Track a manual selection by order ID. Progress packets contain no workstation coordinates and grant no execution authority.

Requests record recipe and input choices separately. A request can specify up to 32 inputs, each identified by production path, recipe, role and slot. Only [fuel selection (in Chinese)](development/19-m5-implementation-plan.md#fuel) is available so far. Respect the choice for that step during search, MAX, partial preparation and server validation. Use residual heat from the same job before adding fuel. Fuel shown as available in a shortage diagram cannot authorize a craft or count toward its cost.

**Show only fuels on hand** filters the display using the current authorized snapshot. Keep **Automatic** and the chosen fuel visible. Show all candidates when stock is unknown. Counts are taken before competing uses in other steps, so they can't prove the whole job is feasible. Toggling this filter leaves the request and **Current environment** unchanged.

- The [Recipe Book](development/22-pre-m6-recipe-book.md) groups results by item type and components. Apply search, favorites and craftability filters before combining variants. Paging through category tabs must preserve the selected category, recipe page and requested recipes.
- Clicks, shortcuts and tooltips refer to the last item drawn. Ignore input after reassigning a button until its new item appears. For iron ingots, check both left-click outcomes. Smelting opens the details, while crafting from a block uses the grid. For crafting-only groups, left-click follows the recipe in view.
- Recipe Book buttons show only the item's own tooltip. The background and [top-right symbol](user-guide.en.md#recipe-colors-and-corner-symbols) show craftability. Keep the status, batch yield and controls in narration. During a refresh, the button may keep its previous color, but narration must drop the old failure reason.
- Clients submit intent and read-only witnesses, never world writes, slot mutations, or authorized output counts. The server rechecks real sources, permissions, recipes, material freshness, and remainders. Capacity checks depend on the delivery mode. Local feasibility cannot replace these checks.
- Distinguish a feasible plan, a proven failure, and an unknown result. A truncated search, an exhausted budget, or a client reporting failure cannot establish a shortage or authorize partial crafting. Until the exact maximum is known, a verified feasible count gives only a lower bound.
- A normal single craft must not automatically consume partial materials after failure. Partial crafting requires explicit intent and the intersection of world rules with stricter personal choices. Complete-witness requests cannot bypass validation by downgrading or omitting fields.
- Local previews require a valid browse lease. If local planning is unavailable, opening the details or explicitly refreshing can request a server review of the current plan. The fallback applies only to that menu, intent and resource version. Discard late replies after local planning recovers. After expiry, wait for a manual refresh. Do not poll for alternatives or MAX.
- A short-lived, single-use review token reserves no materials, workstations or order slots. Someone else can take the last slot after review, so recheck at commit.
- For instant crafts, simulate extraction first and check the net delivery against the space left in the main inventory. Primary outputs must fit. Leftovers must also fit unless the world allows drops and the player permits them. Only overflowing leftovers may drop. Extraction, insertion, and spawning those drops share one transaction.
- Preview and review reserve no workstations. At commit, look for an available station among authorized candidates of the required type. Skip busy, inactive and reserved stations. Bind one station per timed capability per job and recheck dimension, position, capability and block entity identity. Publish all bindings together and restore inputs if startup fails. Report unavailable stations, job limits and startup failures separately.
- With instant processing off, a chain that includes a timed step needs two separate checks before startup. An empty 36-slot main inventory must fit the output and all leftovers together. It must also be able to hold a full refund of the ingredients and fuel on its own. Reject the job if either check fails. The startup transaction takes the inputs and saves the job without reserving inventory space.
- Key timed orders by `TimedOrder.id`. The `owner` field identifies the recipient. Existing saves already contain both fields. Allow repeated owners on load and isolate duplicate IDs and conflicting reservations on unfinished orders. Steps run in sequence within each order. Orders on separate stations can progress together, with independent heat and settlement. Paused orders retain their stations. Completion or a switch to refund releases them.
- Check the limits of 8 orders per player and 64 server-wide when accepting new orders. Unsettled orders count against both limits. Check the steps actually submitted. Instant crafts and partial preparation without timed steps need no slot. The progress packet displays up to 8 orders. Never truncate saved orders or stop settling paid orders to match that limit.
- If a single record is corrupt, the server quarantines it and continues settling verified orders. New timed orders are suspended server-wide. If the list itself cannot be read safely, processing stops and the original data is retained. Back up the save and check the logs before attempting recovery. Deleting orders can lose paid inputs.
- At delivery, recheck the owner's current main inventory. Deliver the output and leftovers together or refund all inputs actually taken in one batch. Neither path allows drops. Keep jobs that don't fit for retry and continue checking the others. After successful delivery, retire the job before notifications and any experience awards. See [ADR-0012 (in Chinese)](development/adr/0012-timed-processing-and-station-reservations.md).
- If a commit fails, remove the drops created by that transaction before restoring its inputs. After delivery, notification or statistics failures must never trigger a refund or a second delivery. Rollback cannot cover arbitrary external effects of third-party hooks.
- Time, state, step, byte, and memory limits are independent. Raising the step limit doesn't increase the computation budget. Pausing, renewing a lease, or cancelling and reopening must not reset accumulated usage. A task can yield at a checkpoint but can't interrupt a vanilla call already in progress.
- Recipe-book displays, detail graphs, and material grouping are projections only. They must not change real requirement paths, exact components, sources, or consumption. Do not automatically enable third-party sources, machines, or portable contents without explicit execution contracts.
- The detail overlay intercepts input to the parent menu. The recipe window or canvas that received a press owns the drag until release. Choosing a recipe updates the preview. A probe updates only its row. Closing the window must preview the selected route again without carrying over a probe, an old authorization, or a queued click.

See [planning and execution semantics](development/03-planner-semantics.md), [client-side planning](development/14-m4-implementation.md#browsing), and [compatibility and configuration](development/04-compatibility-and-config.md) for details in Chinese.

## 4. Configuration, cancellation, and invalidation

The ordinary and professional screens show the same configuration. They share registered definitions, defaults, validation, and persistence. The server manages the world's partial crafting mode and recipe ID whitelist. Personal settings can only tighten world rules. They use the same whitelist and cannot grant implicit permissions.

Done on an ordinary screen validates and saves only changed fields. Cancel discards that draft but does not undo changes already saved through the professional screen.

Before each write to world rules, check that the player is in a local single-player world closed to LAN and that the SERVER configuration is loaded. Check on save, undo, redo, reset, and delayed callbacks, even when the controls are disabled. The professional screen keeps the native behavior for immediate writes and undo.

Until the remote server's rules arrive, treat them as unknown. Never fall back to the local SERVER configuration.

Leases and browse snapshots must come from the same rule capture. Keep static knowledge separate from player resources, permissions, and execution tokens.

At login, the client has yet to receive recipes for this connection. Once they arrive, build the catalog and producer relationships in short slices on the client thread while the world loads. Finish any remaining work within the normal browsing budget. Never wait for packets or query inventories during warmup. The server builds the index at startup and on full reloads. Joining players reuse it. First use still checks the catalog fingerprint, resource version and lease. See the [warmup and first-craft tests (in Chinese)](development/20-m5-acceptance.md#m5-cold-start).

On reload, rule/material/capacity changes, menu changes, disconnection, or world changes, each owner clears its own derived evidence. Menu changes clear derived state. Cancellation discards obsolete queued intent and late replies; it does not retroactively cancel a commit already sent to the server.

See [settings UI maintenance](development/04-compatibility-and-config.md#settings-ui-maintenance), currently in Chinese, for widget identity, delayed slider submission, layout, and save guards.

## 5. Validation and diagnosis

The single recommended entry point for local automated regression and explicit diagnostics is `tests/run.ps1`. Groups, arguments, execution evidence, and local log locations are maintained in the [test instructions](../tests/README.md). See the [coverage boundaries](../tests/coverage.md) for the risks assertions protect and [datapack instructions](../tests/datapacks/README.md) for fixture operations.

CI uses Gradle's standard `build` lifecycle, including standard unit tests. It does not implicitly start real-client, GameTest, or dedicated-server cache suites. A cache hit or successful build does not prove that every suite actually ran. Filtered tests and diagnostics must not report a full-suite pass.

Choose regressions based on what the change affects. For example, changing the chain-step limit requires checking client and server planning, witnesses, display projections, decoding, memory limits and configuration I/O. Timing diagnostics add overhead, so a diagnostic pass does not replace a regular run with diagnostics off. For performance changes, distinguish first-use work from reuse of existing results.

For a change, report the groups actually run, their results, and uncovered scope. Separate real behavior fixes from equivalent refactors and add a counterexample that would fail without the fix. Record build identity, failures, and manual results in the relevant acceptance record, with the scope of each run. The [M5 acceptance record](development/20-m5-acceptance.md) is an example. Local evidence under `run/` and `logs/` is not automatically a repository attachment. Do not upload player worlds or private information without authorization.

## 6. Contributions and documentation maintenance

- Read the relevant design notes and identify which module owns the state you're changing. Keep safety checks that run at different points in time separate. Avoid exposing private entry points or introducing a general-purpose framework just for tests.
- Check how code is invoked before removing it. The framework can call event subscribers, Mixins, and network handlers directly, even when you can't find a regular Java caller.
- Update the current design in place. Keep plans separate from implemented behavior. Record the build tested and any failures in the acceptance notes. Preserve the original context of ADRs and historical records.
- Update both language versions of the public guides together. Keep test commands in the [test guide](../tests/README.md). See the [development index](development/README.md) for other engineering notes.
- Code, assets, and dependencies need applicable permissions and retained notices. This project uses the custom [CraftableMC Community License](../LICENSE) with a [Chinese translation](../LICENSE.zh-CN).

<a id="code-comments"></a>

### Code and test comments

- Keep important comments in Chinese and English together. Explain responsibilities, side effects, thread and state ownership, budgets, cancellation, and failure handling. This applies to key steps inside methods too. Obvious code and ordinary getters don't need line-by-line explanations.
- Explain why a test uses its counterexample, what error makes it fail, and what its inputs, clock, or isolation conditions cannot prove. Simple input/output assertions need not be described twice. Do not rename English methods, failure messages, or stable log markers merely for bilingual presentation.
- For comment-only changes, check that program behavior stays the same.
