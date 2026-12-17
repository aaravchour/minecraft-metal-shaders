# Full port of Metal Shaders to Minecraft 1.20.1: roadmap

Goal: everything the 26.x mod does, on 1.20.1. The 26.x mod is about 74k lines of Java, 80k of MSL and 20k of
Objective-C. Most of the Java talks to 26.x game classes that don't exist in 1.20.1; the MSL and the native modules don't.

## Strategy

- **Native: shared, not copied.** `build-native.sh` links the 26.x `metal/src/main/native` sources (backend + every shading
  module) into `libmm1201.dylib`. `mm.m` is a thin layer over that backend's `Ctx`/`Enc`, so a 26.x module (`mc_shade_*`,
  `mc_shadow_*`, `mc_clouds_*`, ...) runs on the same command buffer and encoders as the game's own draws.
- **MSL: shared.** The shade library (`metal/src/main/resources/mcopt/shade/`) is loaded as is.
- **Java: a shared core, then the rest.** `core/` (repo root) holds the Java that never touches Minecraft: `ShadeOption`,
  `ShadeLang` and the translation tables, `Live`, `ShadowCascade`, `ShadeSky`, `Look2`, the clouds' `CloudConfig` and
  `CloudWeather` (the day's weather), `AuroraNights`, the light shafts' `VlConfig`. Both mods compile it into their jars and
  plug in through `ShadeHost` (language, preset and tier, whether shading is on, blocky clouds, saving the settings;
  `META-INF/services`). `./gradlew :core:build` compiles it alone, so a game reference fails the build. The renderer halves
  stay per version: the passes' MSL and shader warm-up live in each version's `ShadeClouds`/`ShadeVl`. Still copied from
  26.x by `sharedJava`: only `CloudParams`, which packs the renderer's own frame and look-buffer layout.
- **Java: the game-independent half is reused, the game-facing half rewritten.** `ShadeFrame`/`ShadeLook` packing,
  `Live` settings, `ShadeMsl` assembly, cloud/fog/water parameters don't touch Minecraft. Hooks into the 26.x renderer
  (`LevelRenderer`, `GameRenderer`, the pipeline redirect, the draw tap) get 1.20.1 equivalents on top of `MetalGL`.
- **Seams in MetalGL** replace the 26.x backend's: an HDR world target (format 4, RGBA16F) the world pass draws into;
  pipeline variants whose MSL is patched before compiling (terrain `rendertype_solid/cutout/translucent`, entities, ...);
  a draw tap that sees each draw's vertex buffer (shadow casters).

## Milestones

| # | What | State |
|---|---|---|
| 1 | Vanilla renderer on Metal (GlStateManager -> MetalGL -> Metal) | done |
| 2 | 1.20.1 on the 26.x native library (`mm.m` over `mcmetal.m`) | done, tested in a world |
| 3 | HDR world target, ShadeFrame/ShadeLook from the 1.20.1 camera and level, sky LUT, terrain shaded by `shadeLit2`, fog, exposure + tone map | done on the M1 path (`shadeLit`, RGBA8 target), not `shadeLit2`/HDR |
| 4 | Sun/moon shadows: the chunk draws MetalGL already sees replayed into `mc_shadow_*`'s cascades | done |
| 5 | Water (waves, SSR, caustics), volumetric clouds, god rays | done (water without SSR) |
| 6 | Entities and hand shading, TAA/TAAU, dynamic and coloured lights, weather, foliage | entities shaded; the rest not yet |
| 7 | Nether and End (incl. the black hole), aurora, settings screen with all pages and translations | done: Nether, End (with the black hole), aurora, a settings screen (the pages 1.20.1 has) |
| 8 | Path-traced GI, far terrain (LOD) and Distant Horizons: only if 1.20.1's chunk data can feed them | |

Each milestone ends with a game run on `./gradlew runClient`, screenshots, and the 26.x checks
(`tools/shade/validate.sh`) still passing, since the MSL is shared.
