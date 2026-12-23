# MCNT creative tab links

This draft specifies authored creative-tab icons and append-only entries. The Minecraft 1.21.1 client host reads these links to register named tabs and append to standard vanilla category tabs. Search uses the vanilla tab generators. Operator and special tabs are not append targets. Other host versions can read the unchanged base tables but do not apply these links. Do not mount MCNT v2 packs with older v1-only hosts, which may reject the base tables.

## Authored references

Use `ContentPackBuilder.set_creative_tab_icon` for a tab icon and `ContentPackBuilder.add_creative_tab_entry` for an item listing. Tab and item references are full `namespace:path` identifiers. The tab definition must be in the same input as its icon link; the icon item can come from another pack or vanilla. The referenced tab and item of an entry can come from any mounted pack or vanilla. Fusion preserves these references without resolving them against a registry.

`source_mod` records the declaring Mod ID. `order` is the declaration order within one Mod and tab. These are data attributes, not a permission grant. Entries in this version describe a single default stack with ordinary tab and Search visibility. Other stack components, placement anchors, explicit visibility, and removal/move rules are outside the wire contract below.

The 1.21.1 host falls back to the first resolved entry when a custom tab has no usable icon. It skips tabs with no resolved entries and diagnoses empty tabs explicitly.

`ITEM_HIDE_FROM_CREATIVE` in `ItemDef.flags` omits registered items from automatic creative listings and Search. It does not prevent the item from serving as a tab icon or an explicitly authored entry.

## Background assets (Minecraft 1.21.1)

A custom tab `namespace:path` can supply `assets/namespace/textures/gui/container/creative_inventory/tab_path.png`. For a nested ID such as `namespace:machines/power`, the file is `tab_machines/power.png` under the creative inventory directory. Without that asset, the vanilla background is unchanged. Use a 256×256 texture with the panel in the upper-left 195×136 pixels. Minecraft draws the slots, scrollbar thumb and page controls in their native positions; this does not provide a custom layout or a replacement creative screen. The asset needs no new MCNT field.

## Wire format

The `.clot` format, section number, `MCNT` magic, and 16 base-table strides do not change. Blobs without links use MCNT v1. Blobs with links use MCNT v2. MCNT v2 requires header flag bit 4 and an 8-byte-aligned offset in `TBL_CREATIVE_TAB` directory entry byte `+12` (`0x10C`). The offset points to the trailing `MCTL` block, covered by the normal MCNT digest.

| Block part | Encoding, little-endian |
|---|---|
| Header (16 bytes) | `u32` magic `0x4C54434D` (`MCTL`), `u32` section version `1`, `u32` icon count, `u32` entry count |
| Icon row (16 bytes) | Tab pool offset and length, item pool offset and length, all `u32` |
| Entry row (28 bytes) | Tab, item, and source Mod pool offset and length pairs, then `u32` order |

Pool offsets are relative to the MCNT string pool. Namespace tokens allow lowercase ASCII letters, digits, `_`, `-`, and `.`. Resource paths additionally allow `/`. All components are nonempty. Icon rows sort by tab ID and there is at most one row per tab. Entry rows sort by tab ID, source Mod ID, order, then item ID. Only exact duplicate entry rows collapse; two Mods can contribute the same item independently. The host will decide how to display independently contributed copies.

## Fusion and compatibility

The existing keep-first rule for duplicate tab definitions also controls icon ownership. A duplicate definition cannot override the winning tab icon, even if the winner has none. Independent entries still merge. For canonical inputs with disjoint definition IDs the same declarations produce the same link order regardless of pack input order.
A fused v2 blob may retain unrelated v1 base tab rows with noncanonical IDs. The host ignores those rows for registration without weakening the canonical-ID checks on MCTL references. The normal digest flag is mandatory for MCNT v2.

Older CLI versions that read MCNT v1 only should reject MCNT v2 rather than merge it without the links. That CLI behavior does not imply that older runtimes reject the whole `.clot`; use matching CLI, runtime, and host once the host reads these rules. Existing v1 fields remain unchanged and must not be reinterpreted as full creative links.
