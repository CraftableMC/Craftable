# Craftable

> An enhanced recipe book that shows what you can make with the materials around you.

[简体中文](README.zh-CN.md) · [User guide](docs/user-guide.en.md) · [Documentation](docs/README.md)

Craftable enhances Minecraft's own Recipe Book. Craft with materials in your
inventory and nearby accessible containers, prepare intermediate ingredients,
and inspect the whole recipe chain without adding a storage network or a
separate recipe browser.

## What it does

- **Craft from your surroundings.** Use nearby resources and available
  workstations, while respecting container access and world rules.
- **Find recipes by item.** The Recipe Book follows the categories and item
  order of the Creative inventory. Right-click an item to save it, then
  click the gold star on the left to find it in **Favorites**.
- **Follow the recipe chain.** Inspect ingredients, choose supported alternatives,
  and review quantities before confirming a craft.
- **Prepare what is possible, explicitly.** Request partial preparation when the
  full target cannot be made; a failed normal craft never silently consumes
  materials for a partial result.
- **Keep the vanilla interface.** Survival and Adventure inventories gain a real
  3×3 crafting grid near an available crafting table. Placed crafting tables are
  enhanced too.
- **Let the server set the limits.** Personal preferences may tighten world rules,
  never relax them.

## A look inside

![Recipe chain for a diamond pickaxe in the English interface](docs/assets/screenshots/recipe-plan.png)

Review the route from logs to planks and sticks before making the final item.

![Recipe Book showing a craftable recipe with nearby resources](docs/assets/screenshots/inventory-crafting.png)

The Recipe Book can recognize nearby resources even when the main inventory is
empty. The inventory example uses the Chinese interface.

## Requirements and installation

| Component | Target |
| --- | --- |
| Minecraft | Java Edition 1.21.1 |
| Loader | NeoForge; developed and tested with 21.1.235 |
| Java | 21 |

1. Use a matching Minecraft/NeoForge profile and a Craftable JAR built for it.
2. Put the JAR in the profile's `mods` folder. For multiplayer, install the same
   Craftable JAR on the server and every participating client.
3. Back up worlds and configuration before trying development builds, then open
   the Recipe Book in a Survival or Adventure inventory or crafting table.

Building from source? See the [developer guide](docs/developer-guide.en.md).

## Quick start

Hover a recipe in the Recipe Book, then use the default controls:

| Control | Action |
| --- | --- |
| **C** | Craft one complete batch of the selected recipe. |
| **When materials are insufficient, press and release C twice on the same target** | Explicitly request partial preparation; the first press attempts a full craft. |
| **Shift+C** | Inspect the chain, choose recipes and fuel, and set the batch count. Click **Craft** to proceed. |
| **Right-click** | Add the item on display to your favorites or remove it from the list. |

In the recipe chain, **Maximum (MAX)** tells you how many times you can complete
the selected recipe under current conditions. “At least” means that many batches
have been verified. You may be able to craft more.

Left-clicking to fill the grid still uses items you're carrying. Press **C** to
use materials from nearby containers. You can rebind the key in Minecraft's controls.

Open **Options → Accessibility Settings → Recipe Book** for personal settings and
world rules. Look for **Craftable** in the mod list.

## Current limits

Craftable is still in development. A chain can include ordinary crafting,
furnace, blast furnace and smoker recipes, campfire cooking, stonecutting,
netherite upgrades, and brewing one bottle at a time. The
[user guide](docs/user-guide.en.md) covers recipe limits, inventory space,
whitelist settings, and troubleshooting.

You can't use dropped items, entity inventories, or the contents of carried
shulker boxes and bundles yet. Undo and third-party machine support are planned.
Craftable's crafting features are disabled in Creative and Spectator modes.

A preview reserves no materials, stations or order slots. On confirmation, the server checks
materials, space, permissions, workstations and planning limits again. Timed processing also requires an available order slot.

## Guides and license

- [User guide](docs/user-guide.en.md) · [中文用户指南](docs/user-guide.zh-CN.md)
- [Developer guide](docs/developer-guide.en.md) · [中文开发指南](docs/developer-guide.zh-CN.md)
- [Documentation hub](docs/README.md)

Maintained by **CraftableMC**. Licensed under the custom
[CraftableMC Community License 1.0](LICENSE), with a [Chinese translation](LICENSE.zh-CN).
It is source-available, not an OSI open-source license.

Free modpacks, noncommercial forks, monetized videos/streams, and donation-funded
or paid Minecraft servers are permitted within its conditions. Selling the mod,
charging for modified copies, and unauthorized commercial reuse of protected code
are not. Keep notices and identify redistributed modifications as unofficial.
Server fees do not authorize paywalled mod copies; media revenue does not waive
Mojang/Microsoft's rules. Important terms include termination, conditional cure,
and warranty/liability limits subject to mandatory law. Read the full license
before relying on its permissions.
