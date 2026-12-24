---
title: Coming from Architectury
description: Collapse common/, fabric/, and neoforge/ 3-subproject Gradle splits and @ExpectPlatform stubs into one Blood package targeting Minecraft 26.4.1.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Architectury exists to bridge Fabric and NeoForge when you want one codebase. Because Marrow is a single standalone loader targeting unmodified vanilla Minecraft `26.4.1` (plus one `lts` track for fixes starting at `27.1`), the entire multiloader split goes away: one folder, one manifest, one build command, and zero `@ExpectPlatform` stubs.

## At a glance

| In Architectury | In Marrow | Key difference |
|---|---|---|
| common/ + fabric/ + neoforge/ | One Blood package folder | No subproject Gradle split or duplicate manifests. |
| @ExpectPlatform | Direct SDK v3 call (`marrow.*`) | Call `Core`, `Ui`, `WorldRead`, `WorldWrite`, `Data`, or `Gpu` directly; no stub class. |
| DeferredRegister wrapper | `content.ContentPackBuilder` | One builder; no per-loader bootstrap or `register()` shim. |
| Platform.isFabric() / isNeoForge() | Not needed | Marrow is the only loader; there are no sibling loader branches. |
| Platform.getEnvironment() | `side: .Client` / `.Server` / `.Both` | Declared statically in `marrow.blood`. |
| Per-MC-version git branches | `sdk:` + `marrow.Core.mc_code()` | Mods compile against `namespace marrow`, not `net.minecraft.*`; host adapters absorb MC drops. |

## 1. Folder layout: 3 subprojects to 1 package {#folder-layout}

Compare a minimal Architectury repository with the exact same mod in Marrow:

:::files
- `In Architectury (3 Gradle subprojects)`
  - `settings.gradle` Includes common, fabric, and neoforge
  - `build.gradle` Root Loom / Architectury plugin wiring
  - `gradle.properties` Pinned mappings, loader, and API versions
  - `common/` Shared code + @ExpectPlatform stubs
    - `src/main/java/.../EmberMod.java`
  - `fabric/` Fabric entrypoint + fabric.mod.json + build.gradle
    - `src/main/java/.../EmberFabric.java`
    - `src/main/resources/fabric.mod.json`
  - `neoforge/` NeoForge entrypoint + neoforge.mods.toml + build.gradle
    - `src/main/java/.../EmberNeoForge.java`
    - `src/main/resources/META-INF/neoforge.mods.toml`
:::

:::files
- `In Marrow (1 Blood package)`
  - `marrow.blood` One manifest targeting Minecraft 26.4.1
  - `package.blood` Blood package name and dependencies
  - `lib.blood` All mod logic and content definitions
  - `tests.blood` Deterministic in-memory SimHost tests
  - `assets/ember/` Textures, models, blockstates, lang JSON
:::

## 2. @ExpectPlatform to direct calls {#expect-platform}

Instead of throwing `AssertionError` in a `common/` stub and duplicating the method in `fabric/` and `neoforge/`, call `marrow.Core`, `marrow.WorldRead`, or `marrow.WorldWrite` directly. The per-MC host adapter handles version differences under the hood.

:::compare
```java label=Architectury title="Java (3 files)"
// common/.../EmberExpectPlatform.java
public class EmberExpectPlatform {
    @ExpectPlatform
    public static String readThemeConfig() {
        throw new AssertionError();
    }
}
// Plus EmberExpectPlatformImpl in fabric/ and EmberExpectPlatformImpl in neoforge/.
```

```blood label=Marrow title="Blood (1 file)"
namespace ember

/// Reads the mod theme directly with no per-loader wrapper.
pub fn read_theme_config() -> str needs { marrow.Core } {
    marrow.Core.cfg_get_str("ember.theme", "light")
}
```
:::

## 3. DeferredRegister wrapper to ContentPackBuilder {#deferred-register}

Architectury wraps Fabric and NeoForge registries in `DeferredRegister.create(...)` and `RegistrySupplier<T>`. Marrow replaces both with one `content.ContentPackBuilder` call that compiles into `.clot` slot 10.

:::compare
```java label=Architectury
public static final DeferredRegister<Block> BLOCKS =
    DeferredRegister.create("ember", Registries.BLOCK);

public static final RegistrySupplier<Block> BRICKS = BLOCKS.register(
    "ember_bricks",
    () -> new Block(BlockBehaviour.Properties.of().strength(2.0f))
);

public static void init() {
    BLOCKS.register();
}
```

```blood label=Marrow
namespace ember

/// Registers ember:ember_bricks into the fused MCNT content table.
pub fn register_bricks(mut pack: content.ContentPackBuilder) {
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 2.0f32
        blast_res: 6.0f32
        light_level: 0u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: 0u16
        model_id: 3u32
        loot_table_id: 3u32
        map_color: 0xFF7A2E22u32
    }
    content.ContentPackBuilder.add_block(mut pack, "ember", "ember_bricks", def)
}
```
:::

## 4. Platform.isFabric() and version checks {#platform-checks}

Delete every `Platform.isFabric()` and `Platform.isNeoForge()` check. For client vs. server separation, use `side` in `marrow.blood` (`.Client`, `.Server`, or `.Both`). In the rare case you need to branch on the running Minecraft drop (for example between `latest` and `lts`), compare `marrow.Core.mc_code()` against `wire.MC_*` constants (such as `wire.MC_26_4_1`, `260401`).

:::compare
```java label=Architectury
if (Platform.isFabric()) {
    // Fabric-specific hook
} else if (Platform.isNeoForge()) {
    // NeoForge-specific hook
}
```

```blood label=Marrow
namespace ember

/// Returns true when running on Minecraft 26.4.1 or newer.
pub fn is_mc_26_4_1_or_newer() -> bool needs { marrow.Core } {
    marrow.Core.mc_code() >= wire.MC_26_4_1
}

test "is_mc_26_4_1_or_newer checks Core.mc_code" {
    let sim = marrow.sim_new()
    let _: u32 = std.sync.Shared.with_mutex<marrow.SimState, u32>(
        sim,
        |mut st: marrow.SimState| -> u32 {
            st.mc_version = wire.MC_26_4_1
            st.mc_version
        },
    )
    provide { marrow.SimHost(sim) } {
        assert is_mc_26_4_1_or_newer()
    }
    marrow.sim_close(move sim)
}
```
:::

## 5. One manifest and SDK range {#one-manifest}

Declare your Marrow SDK SemVer range (`sdk:`) and target Minecraft version (`mc:`) in `marrow.blood`. `marrow-agent-core.jar` runs on JDK 25 FFM and enforces `MMET` v1 compatibility when mounting each fused `.clot`.

```blood title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Hud]
    hooks: [.Init, .Hud2d]
    deps: []
}
```

```sh title=Terminal
marrow test ember
# Pass a single mod or parent mods folder (defaults to --release, auto-harvests MCNT)
marrow fuse --compile ./mods -o pack.clot --mc 26.4.1
```
