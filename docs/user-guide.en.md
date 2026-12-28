# User Guide — Craftable (Recipe Book)

[简体中文](user-guide.zh-CN.md) · [Documentation](README.md) · [Mod overview](../README.md)

Craftable uses the materials available in your current work environment to prepare intermediate items recursively and complete crafting and processing steps. It builds on the vanilla Recipe Book without adding a storage network, new blocks, or a technology tree. The in-game feature is called **Recipe Book**. The name in the mod list is **Craftable**.

## Installation and compatibility

The current build is for **Minecraft 1.21.1 with NeoForge** and requires Java 21.

Put the matching JAR in your game instance's `mods` folder and restart. For multiplayer, the server and clients need the same build. Remember to back up worlds and configuration before upgrading. If you'd like to build it yourself, have a look at the [Developer Guide](developer-guide.en.md).

## Getting started and controls

Put some ingredients in your main inventory or a nearby usable container, then open the Recipe Book in your inventory or at a crafting table.
Your inventory starts with 2×2 crafting. For 3×3, just place a usable crafting table nearby.

Hover over the recipe you want to make:

| Action | Result |
| --- | --- |
| Press C | Try one complete batch. For example, if a recipe makes four planks at once, you get all four. |
| Double-press C on the same recipe when materials are missing | Request partial preparation. The first press still tries a full craft, and you need to release the key between presses. One failed press or holding the key won't automatically use up some of the materials. |
| Shift+C | Open the crafting details to inspect the item chain, choose recipes, the final material and fuel, adjust the batch count or check MAX. Click **Craft** to request crafting. |
| Right-click | Add the item on display to your favorites or remove it from the list. |
| Left-click | If you've learned the crafting recipe and it fits the current grid, fill it with carried materials or show a ghost pattern. Other recipes open the detail view. Press C to use materials from nearby containers. |

The default crafting key is C, and you can change it in vanilla Controls. Shift follows the rebound key. The crafting key won't steal chat or search input.

### Finding recipes and saving favorites

Click the compass at the top left for **All recipes**, or the gold star for **Favorites**. The Creative inventory tabs run along the top and bottom of the book, up to five per row. If the window is too short, the tabs move to the left as well. (It has to be pretty short, though. I doubt you'll ever need this.)

If the tabs don't all fit on one page, two arrows appear at the bottom left of the book. Click them or scroll over the tabs to flip through the category pages.

You can use the keyboard too. Click outside the search box first. Press **Alt + Left / Right** to switch categories, or **Alt + Page Up / Page Down** to flip through the category pages without changing your selection.

Search by item name or ID. Try `@minecraft` for vanilla items or `#planks` to find planks by tag. Search only looks in the current category, so remember to go back to **All recipes** if you can't find something. Items without a Creative inventory category go under **Other**.

The book still cycles through different materials on the same button. For example, oak and birch boats share a button by default. With the craftable filter on, only the boats you can make will appear. To give each boat its own button, turn off **Group recipes** in your personal settings.

Hold **Ctrl** to pause the rotation. To favorite just the oak boat, right-click while it's showing. The little gold star in the top-left corner follows the oak boat. Right-click the oak boat again to remove it from your favorites.

Different recipes for the same item still share one button. For example, planks give you four sticks per batch and bamboo gives you just one. Press **Shift+C** to choose the recipe yourself.

### Item chain

Read the chain from left to right. For iron leggings, the furnace takes iron ore and fuel, then supplies ingots to the crafting table. Icons on the lines show which station each step needs. Recipes that fit in the 2×2 inventory grid have no station icon.

The top left lists available workstations. Hover over an icon to highlight all visible steps that use that type of station. Folded branches stay folded. If the row fills up, use the side arrows or scroll over the icons to move one station at a time.

Item boxes show quantities. Hover over an item to see how much each branch uses, or over a station or the final product to see the inputs for that step. Hold **Alt** to show all visible amounts. If a number does not fit on a line, check the item tooltip.

Hold **Ctrl** and scroll to zoom around the pointer. Press **Ctrl+0** to restore the original scale and position. Drag to pan, scroll to move vertically, or hold **Shift** and scroll to move horizontally.

For example, a block of gold yields 9 ingots. The ingot box shows 9 and the line to the golden chestplate shows 8. Without a block, 9 is only the expected yield. Once the recipe can run, the extra ingot appears under **Left over**.

The materials and leftovers listed at the bottom only cover what you can actually make this time. If the list gets cut short, hover over it and scroll to see the rest.

Right-click an item or station to fold away the ingredients, then right-click the item to expand them again. On the keyboard, use Up and Down to move between items and stations and see the same quantities. Press Space to fold or expand, and Enter to choose a recipe.

### Choosing a recipe

Craftable removes the vanilla right-click recipe popup. In the item chain, left-click the final product, an intermediate item or a station on a line to choose a recipe for that step. The chain updates as you choose. You can select a recipe even if materials are missing. Steps marked “Possible recipe” do not count towards actual consumption. Click another item to edit its recipe.

The chain shows quantities for the step you are editing. Hover over another item or station to see its quantities temporarily. Drag the title bar or any corner to move the window. Outside the window, you can still scroll or drag the canvas.

Click a workstation tab to show its recipes. Gray tabs are still selectable. If the tabs do not fit, scroll over the tab bar or click the arrows at either end.

To turn recipe pages, scroll over the recipes, click the arrows next to the page number, or press Page Up / Page Down. Each item lists up to 16 recipes, with a note if any were left out.

Turn on **Current environment** at the top right to hide workstations confirmed to be missing and their recipes. A busy furnace, missing fuel, or a pending check won't hide a recipe. Filtering leaves your choice alone and resets when you close the detail view.

A short line on the left marks your selection. A green output slot means you can finish the whole chain, yellow means you can prepare some ingredients, and red means you can't make it right now. The slot keeps the Recipe Book's default background if the result is still unknown or if you already have enough to skip this step. Hover over the output to see why.

Click the circular arrow next to the filter to restore automatic selection. On the final product, this keeps the selected recipe and batch count and lets Craftable choose the intermediate steps again. Click an empty spot on the canvas or press Esc to close the window and keep your choices. Click **Craft** to use materials, or press Esc again to leave the detail view.

Also, when the interface gets too narrow, vanilla's Recipe Book overlaps part of the inventory instead of sitting beside it. Craftable keeps that layout as it is.

### Recipe colors and corner symbols

Recipes use colors to show their state, with more detail in the tooltip. Here's the rough idea—these are descriptions of how the colors look, not exact color-chart names:

| Color | State | What it means |
| --- | --- | --- |
| Green | Craftable | The recipe currently shown can be crafted completely. |
| Red | Not craftable | The current target can't be crafted completely. Check the tooltip for the reason. |
| Pale yellow background | Partially craftable | Some materials are missing, but you can prepare some of the intermediate ingredients first. |
| Pale pinkish red | Another material in this button is craftable | Take fences, for example: the material currently shown isn't craftable, but another one in the same button is. You can wait for it to cycle around or choose it in details. |
| White / vanilla background | No conclusion | Craftability hasn't been worked out yet, or there's no usable result for now. |

The symbol in the top-right corner refers to the current target:

| Symbol | Meaning |
| --- | --- |
| `+` | You can craft one complete batch. |
| `~` | You can prepare some of the intermediate ingredients first. |
| `!` | Craftable has confirmed you can't make this item right now. Check the tooltip for the reason. |
| `?` | There's no definite answer yet. The calculation may have reached its limit. |
| `…` | Craftable is checking or refreshing the result. |

You can still try crafting while a result is refreshing. The page may keep the last known color for a while; the server checks the materials, space, and rules again when you actually craft. Computing or unknown doesn't mean you're missing materials.

Craftable starts sorting recipes as they arrive while you join a world. When you open your inventory, the server still needs to check nearby materials and workstations. Large recipe sets, slow syncs and reloads can take a little longer. If the details haven't listed costs or shortages yet, don't assume you have everything.

When several ingredient routes make the same item, Craftable can pick a workable route. For different output materials, such as boat or fence wood types, it makes the one currently shown or the one you chose. After changing a recipe or final material, take another look at the chain and quantities.

Items on your cursor and in the current 2×2/3×3 crafting grid count as materials too, so there's no need to put them back in your inventory first. Vanilla leaves out items on the cursor and in the 2×2 grid. I took that to be a bug and counted them here.

One other small detail. The output slot in a vanilla crafting table or furnace is larger than a regular slot, but the hover highlight is still the size of a regular slot. I consider that a minor display bug, so the recipe selection window highlights the entire inside of the output slot. The vanilla workstations themselves are unchanged.

Vanilla Spectator has a slightly surprising quirk: the Recipe Book may still be visible, even though you can't use it. Craftable follows vanilla here; its crafting ability isn't enabled in Creative or Spectator.

## Furnace processing

When a chain needs smelting or cooking, have the right furnace nearby, with its slots empty, and some fuel available. For example, you can start an iron pickaxe with raw iron when you're short on ingots.

You can also search for “Iron Ingot” in the inventory Recipe Book. Different ways to make the same item share a button. Left-click a furnace recipe to see its details, or press C to process it. The 2×2 inventory screen works with a nearby furnace. The top left of the details page shows the workstations available to you.

The time under the arrow is for one step. Smelting one raw iron takes 10 seconds in a furnace or just 5 in a blast furnace. With instant processing on, you'll see **Instant**. Hover over it to see how long you'd usually have to wait.

The fuels cycling through the slot are examples. Click the slot to specify a fuel, for example to burn only coal and keep your planks. Choosing fuel for another recipe also selects that recipe. Press Esc to cancel the change and return to the list.

You can also click a gray flame in the chain. If you already see a fuel item, hover over it or its line and click the little flame that appears. With keyboard focus on the furnace, press F. Clicking the item itself still shows how to make it.

**Show only fuels on hand** hides fuels with no stock. In the fuel list, press Tab to focus the switch and Space to toggle it. This filter and **Current environment** are independent and both are off by default.

Even one piece of fuel is enough to show up, so check how much you need. **Automatic** and your pick stay on the list even if someone takes the last piece of coal. You can still see how much you're short or switch back to automatic. While stock is syncing, the list shows all options with a question mark for unknown amounts.

Your choice applies to every batch of this step. If you run out of coal, Craftable won't switch to planks. Pick **Automatic** in the fuel list to clear the restriction and keep the recipe. The list estimates the cost from a cold start. Leftover heat can cover later steps that use the same type of furnace in this order, so check the summary for the actual cost.

For example, if you have coal but no cobblestone, the gold frame shows the coal is available. The furnace cannot start, so the coal does not count towards consumption yet. A gray flame marks an undecided fuel. The number of flames does not measure the shortage. For a specific fuel, check the gray item and the shortage shown. Brewing stands use blaze powder. Campfires need no additional fuel.

Lit, empty campfires and soul campfires can cook food using just the raw ingredients. With instant processing off, relight an extinguished campfire to resume cooking.

Wet sponges dry normally by default. To collect water as well, select **Dry sponge and collect water** from the sponge node in details. Use an empty bucket and fuel, or let one lava bucket supply the heat and collect the water.

### Timed processing and tracking your orders

The world's **Instant processing** setting is on by default. With it off, the server takes the ingredients and fuel when it accepts the order. Processing keeps going after you close your inventory or crafting table.

With two free furnaces nearby, two orders can run at once. Each order uses one station of each required type and runs its steps in sequence. Orders do not share leftover heat. If a furnace is already in use, Craftable looks for another free furnace regardless of who placed the order.

If you travel far enough for the furnace's chunk to stop ticking, that order pauses. You can start another order at a different furnace elsewhere. When the first furnace starts ticking again, the old order picks up where it left off. Using a furnace by hand also pauses its order until it's free again.

The progress bar only shows your own orders. Hover over the crafting arrow or progress bar to see what you're making, which station you're using, how long is left or why processing paused. With several orders, you'll see a running one first and a counter like **1/3**. Put down anything you're carrying on the cursor and scroll over the bar or counter to switch orders. The tooltip also tells you how many other orders are waiting for collection or a refund.

When an order finishes, its output and leftovers have to fit in your main inventory together. Otherwise the whole order stays “Ready to collect”. Craftable tries again automatically once you make room. You can still receive any other orders that fit. Even if you've allowed leftovers to drop, they stay with the order.

If the workstation breaks before processing finishes, you get the ingredients and fuel back in your main inventory. The whole refund waits until it fits, too. If it breaks after processing finishes, you still get the output and leftovers. If either the full delivery or the full refund would be too big even for an empty inventory, the order won't start. Try fewer batches.

Each player can have **8 orders** at a time, with **64 orders** across the server. A paused order keeps its workstation. Orders waiting for collection or a refund release their stations but still count towards the limits.

If you need a new order and there is no room, **Craft** turns gray. The details tell you whether your own orders are full or the server has reached its limit. Once a slot opens and the page updates, you can try again. A preview leaves the slot open for someone else to take.

You can still craft or process items instantly. For example, if you are missing the iron ingots for a pickaxe, you can prepare the sticks without waiting.

## Stonecutting, smithing and brewing

Place the relevant workstation nearby and search the Recipe Book for stonecutting results, netherite gear or potions. Stonecutting and vanilla netherite upgrades take no time on their own. If the chain also needs time at a furnace, you get everything together when the order finishes. Use the vanilla smithing table to apply trims or upgrade damaged, enchanted or renamed gear.

Brewing needs an idle stand. Craftable plans one bottle per step, with one reagent each time. One blaze powder pays for up to 20 steps in the same plan. Brewing follows the instant processing setting.

## Which materials can I use?

- Main inventory, the current 2×2/3×3 crafting grid, and the cursor stack.
- Nearby vanilla block containers that are loaded, in range, openable, and yours to use. The default range is 8 blocks horizontally and 4 vertically; world rules can change it.
- Placed, usable shulker boxes.
- Your own ender inventory, when world rules allow it and there's a placed, usable ender chest nearby.

Obstructions, locks, and ungenerated loot restrictions still apply.
Seeing one container through several views won't count its materials several times.
Items with non-default components, such as custom names or stored contents, are protected by default and won't be used up automatically by recursive crafting.

## What can't I use yet?

Some things are still in development. Others, like result slots and equipment, aren't ordinary ingredient sources in the first place:

- Items in the result slot, equipment slots, or offhand.
- Contents of carried shulker boxes, bundles, and similar item containers.
- Ender inventory access from an ender chest *item* in your inventory or nearby. For now, it needs to be placed as a block.
- Dropped items and entity inventories.
- Villager trading, entity interactions such as shearing or milking, and world interactions. For example, some mods turn one item into another when you put it in water. That sort of special processing can't plug in directly yet either.

## Quantity, space, and partial preparation

Simply put, the **root recipe** is the recipe for the thing you want at the end of the chain.

Quantity means how many times to run that recipe, which isn't always the number of items you get.
The default limit is 64 root executions per request, adjustable to 1–64 in world rules.
The whole chain, including intermediate steps, has a separate limit of 128 executions by default, adjustable to 1–256.

The **Timed processing limit** counts all furnace, campfire and brewing steps in a chain. It defaults to 64 and can be set to 1–64. Smelting 8 ingots for an iron chestplate counts as 8 processing steps. With instant processing off, the whole chain still takes just one order slot.

**Maximum (MAX)** tells you how many times you can complete the selected recipe. “At least” means you can make that many and possibly more. Raising the step limit doesn't give Craftable more time, memory, or room to send data, so it may still be unable to find the exact maximum for a complicated recipe.

For instant crafting, Craftable counts the space freed up by the ingredients you use. The output has to fit in your main inventory, and by default the leftovers do too. Only the leftovers that don't fit can drop on the ground, and only if both the world rules and your settings allow it.

Partial preparation makes the fewest complete batches needed and allowed for the current target. It won't turn every last log into sticks while it's at it.
For example, a diamond pickaxe needs two sticks and you've only got one log. When allowed, preparation makes four planks, uses two of them to make four sticks, and leaves the rest of the planks alone. Space limits still apply.

### The four partial-crafting modes

World and personal settings offer the same four choices. They don't stop normal complete crafting:

| Mode | What it does to an explicit partial-preparation request |
| --- | --- |
| Disabled | Don't run a partial plan. |
| Confirm all | Let you view the partial plan, then ask you to confirm before making it. |
| Whitelist | Skip extra confirmation only when every actual step is on the world's whitelist. Anything outside the list needs confirmation. |
| No confirm | Skip extra confirmation for supported partial steps that pass validation. Other restrictions still apply. |

The world defaults to **Whitelist**.
The personal default, **No confirm**, just means “don't add another restriction.” It can't override the server's prohibition or confirmation requirement.
The stricter choice wins in this order: Disabled → Confirm all → Whitelist → No confirm.
Personal Whitelist mode uses the world's list too; there's no second personal list.

The whitelist stores full **recipe IDs**, not output item IDs, because one item can have more than one recipe. Sticks, for example, can be made from planks or bamboo.
The default list has 32 plank, stick, and selected storage-conversion recipes. In Advanced Configuration you edit the IDs directly: listed recipes skip extra confirmation; unlisted ones need it.
An empty list means all partial preparation needs confirmation. Switching modes doesn't delete the list.

The list holds up to 128 IDs, each up to 128 characters. Valid but unknown or unsupported IDs can stay there without taking effect yet.
If a data pack replaces a listed recipe with the same ID, that ID still decides whether confirmation is needed, but the real ingredients and yield follow the data pack. For example, if plank-to-stick yield changes from four to two, Craftable counts one batch as two planks making two sticks, not four.

Neither the whitelist nor No confirm bypasses unlocks, workstations, protected items, access permissions, space, or calculation limits.

## Settings

Find **Recipe Book** in the scrollable **Options → Accessibility Settings** list to open **Recipe Book Settings**.
The main page has seven personal settings. Along with **Recipe book aid**, **Group recipes** and **Unlocked only**, you can adjust failure messages, partial crafting, leftover drops and the double-press interval.

### World rules and the whitelist

- In singleplayer, you can **Edit World Rules** once the world configuration has loaded, as long as you haven't opened to LAN.
- On a remote server or after opening LAN, the world-rule page is read-only—even for remote operators. Personal preferences are still editable, but can only tighten world rules.
- Without a world or loaded configuration, the ordinary world editor is unavailable. If you change worlds or open LAN while editing, the old page can't keep saving; go back and reopen it.
- **Read Rules Again** on the read-only page updates the rules read by that page. It isn't a refresh button for crafting previews.

Only Whitelist mode lets you edit **Partial Craft Whitelist**. The ordinary list can search item names, item IDs, or recipe IDs, then toggle **Allow direct prep** / **Require confirmation**. If there are too many results, narrow the search a little. Loading or temporary catalog trouble won't throw away your saved IDs.

For exact ID additions/removals or IDs that aren't recognized yet, use Craftable's configuration button in NeoForge **Mods**, or **Advanced**. Both screens edit the same settings and world list.

### Saving and cancelling settings

Yes, a section about Save and Cancel sounds a bit much. But Advanced Configuration makes it a little trickier, so let's go through it.

Ordinary editable pages change a draft first:

- **Done** saves; **Cancel** or Escape discards that page's draft.
- **Defaults** only resets the draft. You still need to click Done to save it.
- Done in the whitelist child page only goes back to the world-rule draft. Click Done on the parent as well; cancelling the parent drops the list edits too.
- Changes saved in Advanced take effect independently, so cancelling an ordinary page won't undo them. When you come back from Advanced, fields you've edited keep their draft values; fields you haven't touched pick up Advanced's new values.

After changing configuration, wait for the crafting result to refresh and take another look at the plan.

If that sounds a little complicated, remember this: to keep ordinary-page edits, click Done on each page as you go back.

## One more thing

By default, the Recipe Book also shows recipes you haven't unlocked yet. To hide them, turn on **Unlocked only** in your personal settings. Brewing recipes don't need to be unlocked, so you'll still see them. This setting only changes what you see. It won't unlock any recipes.

To restrict crafting of locked recipes, use the world's recipe-unlock rule, `doLimitedCrafting`. Crafting follows that rule.

## Limitations and troubleshooting

| Symptom | Check first |
| --- | --- |
| Visible materials can't be used | Check that the container is in range and accessible, the items are unprotected and the right workstation is available. |
| Still computing, or MAX only says “at least” | Try a smaller quantity first. Raising steps doesn't add calculation time. If it's simply stuck at the calculation limit, that's not your fault; I ([@lewe189](https://github.com/lewe189)) just haven't come up with a better way to calculate it yet. |
| A listed recipe still needs confirmation | Check the exact recipe ID, every actual step in the chain, and whether your personal mode is stricter. |
| World rules can't be edited | Check whether you've opened LAN, joined a remote server, haven't entered a world, or the configuration is still loading. |
| Settings don't seem to have saved | Check whether you clicked Done on the parent page. Advanced saves and ordinary-page Cancel are handled separately. |
| Something was craftable, but is now rejected or needs another look | Materials, space, rules, or permissions may have changed. Take another look at the current plan. |
| “Refresh to review this crafting plan again.” | Click Refresh at the bottom right of the chain. If browsing stops syncing, the server can review this plan separately. Once that review expires, refresh and confirm the new plan to start. |
| Can't join a server | Check game and loader versions, and make sure both sides have the same JAR. |

If you are following the [M5 playtest checklist (in Chinese)](development/20-m5-acceptance.md#scenarios), include the case ID, such as A03.

When reporting a problem, please include game and loader versions, JAR identity or hash, singleplayer/remote/LAN context, the target recipe and material, quantity, ingredient locations/counts, main-inventory space, what you did, and the relevant settings. Screenshots or timestamped logs help too. Leave out other players' private inventories and sensitive information.

See [Testing](../tests/README.md) for test groups and evidence boundaries, and the [development index](development/README.md) for designs and acceptance records. Before redistributing a modpack or modified version, remember to read the [license](../LICENSE) and its [Chinese translation](../LICENSE.zh-CN).
