# TrippleDragon 0.7.0

Paper 1.21.4 / Java 21 plugin for TrippleMine.

## Build

GitHub Actions workflow: `.github/workflows/build.yml`.
The workflow builds `build/libs/TrippleDragon-0.7.0.jar` and uploads it as the `TrippleDragon-0.7.0` artifact.

## Dependencies

- Paper 1.21.4
- Java 21
- PlayerPoints (required for point exchanges; optional at startup)
- PlaceholderAPI (optional, for placeholders)

## Commands

- `/td` or `/td status` — status
- `/td start`, `/td stop` — main dragon event (admin)
- `/td top` — event damage top
- `/td eggs-top` — egg-owner ranking
- `/td egg time|exchange|cashout`
- `/td egg give <player>` — admin egg issue
- `/td disc give <player>` — admin custom disc issue
- `/td head exchange` — exchange custom music-dragon head
- `/td requests`
- `/td request accept <id>` / `/td request reject <id>`
- `/td endreset now` — admin-triggered End reset
- `/td reload` — reload config and recipes

## Egg storage

Special eggs are registered only in normal chests in configured `egg.allowed-world`. Storage timer is persistent and restarts when the egg is removed and stored again. Cashout requests are manual; the plugin never transfers real money.

## Music disc

The custom disc has a configurable crafting recipe. Right-click a jukebox with it; the plugin consumes it and summons a separate dragon after `music-disc.summon-delay-seconds`. The dragon has configurable health and damage multipliers and drops a tagged dragon head. Exchange the tagged head with `/td head exchange`.

## End regeneration safety

Disabled by default. Configure `end-reset.enabled`, `days`, and `time` before enabling. The plugin evacuates players, generates a fresh End in a temporary world, unloads both worlds, keeps the old End folder as a timestamped backup, and swaps the new world into place. It attempts rollback if the swap fails. Backups are intentionally retained and should be included in the server's regular backup policy. Test on a staging server first.

## PlaceholderAPI

- `%trippledragon_egg_count%`
- `%trippledragon_egg_top_name%`, `%trippledragon_egg_top_world%`, `%trippledragon_egg_top_x%`, `%trippledragon_egg_top_y%`, `%trippledragon_egg_top_z%`, `%trippledragon_egg_top_location%` (oldest registered egg)
- `%trippledragon_egg_rank_1_name%`, `%trippledragon_egg_rank_1_count%`, `%trippledragon_egg_rank_1_location%` (and rank 2, 3, etc.)

Egg ranking counts eggs currently registered in chests per owner. The location for each owner is their most recently stored egg.
