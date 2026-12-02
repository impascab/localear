# Preset distribution inputs

- `official-archive.json`: lock for the full Cream of the Crop collection archive (9,606 presets, 74 textures).
- `starter-presets.json`: the 20 texture-free starters the F-Droid builds ship (`-PprojectmDistribution=fdroid`).
- `top100.txt`: the curated set the GitHub touchscreen build ships: 100 expert-picked presets plus the same 20 starters (120 in total).

## Curated touchscreen bundle (`top100.txt`)

`./gradlew :app:assembleRelease -PandroidTouchscreen=true` runs `tools/preset_distribution.py curated`. It copies only the listed presets, plus any textures they reference (currently none). It also filters `presets.idx`, the mood bundle (`preset-genres/`) and `preset-attributes/` to those presets, so the counts and manifests match the 120 presets. It writes no `official-pack.json`, and the GitHub `OfficialCollection` does nothing, so the app stays offline and never downloads the rest. Source assets under `core/src/main/assets` are not changed. Pass `-PprojectmPresetSet=full` to bundle the full collection again. TV and F-Droid builds behave as before.

### How the 100 were chosen (2026-11-26)

The external lists were used for **names only**. None of their files are redistributed, and every bundled preset comes from this repository's own collection (see `docs/THIRD_PARTY.md` for its licence).

| Source | Licence of the source | Names | Matched to our collection |
|---|---|---|---|
| Ryan Geiss, `favorite_presets_2013_12.zip` from geisswerks.com/milkdrop (MilkDrop's author) | author's download; file names only | 1,355 | 486 names → 479 presets |
| ISOCELES curated list, as packaged in npm `butterchurn-presets-baron@1.5.1` | MIT (package) | 762 | 737 names → 737 presets |
| Butterchurn packs in npm `butterchurn-presets@2.4.7` (base, minimal, nonMinimal, extra, extra2, md1) | MIT | 392 distinct | 174 names → 174 presets |

Names were matched in three steps, and a name counted only when it matched exactly one preset:

1. Exact match, ignoring case and the `.milk`/`.json` extension.
2. Match on lowercase letters and digits only, so punctuation, `_`, brackets and author separators don't matter.
3. A loose match that also drops `nz+`, `remix`/`rmx`/`mix`/`edit` and `and`/`n`/`+`/`&` separators.

Most unmatched Geiss names (869) refer to presets that Cream of the Crop doesn't contain.

Scoring: +2 if the preset is in Geiss's favourites, +1 if it is in ISOCELES, +0.5 if it is in any Butterchurn pack.

Exclusions use the app's own static data:

- **Expensive presets:** any preset with a nonzero `presets.idx` memory weight (1,807 presets, 18.8%). The 15% cut-off falls among the 1,283 presets tied at 1 MB, so the whole tie was excluded.
- **Inactive presets:** presets marked not group-eligible or without activity in `preset-genres/presets.jsonl`, or left unmeasured in `preset-attributes/attributes.tsv` (382 presets).
- **Starters:** they are added separately.

1,058 candidates remained. The final 100 were filled greedily from the highest score down. Within a score tier, ties went to the preset that best balances moods (lowest sum of current counts for its moods), then the lower memory weight, then the name.

Mood caps, from `attributes.tsv` (energy falls back to `preset-genres`):

- at most 40 per energy level or brightness level;
- at most 25 per colour option or style option.

Result:

| Group | Counts |
|---|---|
| Energy | chill 39, normal 40, intense 22 (one preset is both normal and intense) |
| Brightness | dark 17, balanced 7, bright 13 |
| Colour | vivid 25, warm 14, cool 10, monochrome 8, pastel 1 |
| Style | kaleidoscope 25, particles 25, liquid 19, geometric 9, tunnel 3, fractal 2 |

Every one of the 100 is a Geiss favourite (minimum score 2). This is a curated selection, not measured popularity. The presets were not rendered or qualified on devices for this list.

### Measured on a TV (2026-12-02)

Each of the 120 was then pinned with `debug.projectmtv.preset`, run at a fixed 720p with the same synthetic test audio and the 30 fps cap on a TCL 65M8L Pro (Mali-G52, Google TV 14), and read from `VisualizerRenderer: STATS` three times. 28 could not hold 30 fps (from 8 to 28 fps): 22 of the picks and 6 of the 20 starters. They were replaced by the next presets in the same ranking that did hold 30 fps: of the next 60 candidates, 40 passed, and the first 28 of those were taken. The list now has 78 original picks, 28 replacements and 14 starters.
