package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.VanillaRegistryCatalog.CatalogEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 unit tests for {@link HostCoreRuntime}, {@link ItemDef88}, and
 * {@link ProxyItemFactory} covering N2 cumulative {@code baseDefIndex}, 1.7.10
 * {@code gl_loader == 0} font missing diagnostics and stale-glyph clearing, N8 depth snapshot FBO
 * and shader frame boundary helpers, {@link VanillaRegistryCatalog} publishing and deduplication,
 * and {@code portBusBridge()} / {@code shaderGbufferBridge()} getters.
 */
public final class HostCoreRuntimeTest {
    private static int passed;

    private HostCoreRuntimeTest() {}

    /** Runs all HostCoreRuntime unit tests and exits cleanly on success. */
    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-hc-rt-test-");
        try {
            testN2CumulativeBaseDefIndex(tmp);
            testFontsMissingGate17AndStaleClear(tmp);
            testPublishVanillaCatalogDedupAndReload(tmp);
            testPortBusBridgeGetterAndRefresh(tmp);
            testServerTickUpdatesWallTimeAndRespectsStepMode(tmp);
            testIssues20And21S2cPollVanillaEffectsAndWarnOnce(tmp);
            testTrackV4TerrainHelpersAndFogEncoding(tmp);
            testOnWorldSaveSyncsWorldDirConfig(tmp);
            System.out.println("[HostCoreRuntimeTest] PASS (" + passed + " checks)");
        } finally {
            deleteRecursive(tmp);
        }
    }

    // -------------------------------------------------------------------------
    // 1. N2 cumulative baseDefIndex across multiple MCNT sections
    // -------------------------------------------------------------------------

    private static void testN2CumulativeBaseDefIndex(Path tmp) throws Exception {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            byte[] sec1 = buildMcnt(new String[] { "alpha:a", "alpha:b" });
            byte[] sec2 = buildMcnt(new String[] { "beta:c", "beta:d", "beta:e" });

            ItemDef88[] d1 = ItemDef88.decodeTableFromMcnt(sec1);
            checkEq(2, d1.length, "sec1 count");
            checkEq(0, d1[0].defId, "sec1[0] defId 0");
            checkEq(1, d1[1].defId, "sec1[1] defId 1");

            ItemDef88[] d2 = ItemDef88.decodeTableFromMcnt(sec2, d1.length);
            checkEq(3, d2.length, "sec2 count");
            checkEq(2, d2[0].defId, "sec2[0] defId 2");
            checkEq(3, d2[1].defId, "sec2[1] defId 3");
            checkEq(4, d2[2].defId, "sec2[2] defId 4");
            checkEq("beta:c", d2[0].id, "sec2[0] id");

            expectIllegalArg(new Runnable() {
                @Override public void run() { ItemDef88.decodeTableFromMcnt(new byte[320], -1); }
            }, "negative baseDefIndex rejected");
            expectIllegalArg(new Runnable() {
                @Override public void run() { ItemDef88.decodeTableFromMcnt(buildMcnt(new String[] { "x:y", "x:z" }), Integer.MAX_VALUE); }
            }, "overflow baseDefIndex rejected");

            // ProxyItemFactory registerItemDef / registerItemDefs overloads.
            ProxyItemFactory.clearItemDefs();
            ItemDef88[] d2Zero = ItemDef88.decodeTableFromMcnt(sec2);
            ProxyItemFactory.registerItemDef(d1[0]);
            ProxyItemFactory.registerItemDef(d1[1], 0);
            ProxyItemFactory.registerItemDef(d2Zero[0], 2);
            checkEq("alpha:a", ProxyItemFactory.getItemDef(0).id, "index 0 preserved");
            checkEq("alpha:b", ProxyItemFactory.getItemDef(1).id, "index 1 preserved");
            checkEq("beta:c", ProxyItemFactory.getItemDef(2).id, "index 2 offset without overwriting 0");
            checkEq(2, ProxyItemFactory.getItemDef(2).defId, "rebased defId stored");

            ProxyItemFactory.clearItemDefs();
            int next1 = ProxyItemFactory.registerItemDefs(d1, 0);
            checkEq(2, next1, "registerItemDefs returns 2");
            int next2 = ProxyItemFactory.registerItemDefs(d2Zero, next1);
            checkEq(5, next2, "registerItemDefs returns 5");
            for (int i = 0; i < 5; i++) {
                ItemDef88 got = ProxyItemFactory.getItemDef(i);
                check(got != null, "ProxyItemFactory has defId " + i);
                checkEq(i, got.defId, "ProxyItemFactory defId matches " + i);
            }
            expectIllegalArg(new Runnable() {
                @Override public void run() { ProxyItemFactory.registerItemDef(ItemDef88.decodeTableFromMcnt(buildMcnt(new String[] { "a:b" }))[0], -1); }
            }, "ProxyItemFactory negative baseDefIndex rejected");
            expectIllegalArg(new Runnable() {
                @Override public void run() {
                    ItemDef88 standalone = new ItemDef88(-1, "a:b", 1L, 0, 0, 1, 0, 0, 0, 0, 0, 0,
                        0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0);
                    ProxyItemFactory.registerItemDef(standalone, 1);
                }
            }, "ProxyItemFactory negative defId with positive baseDefIndex rejected");

            // HostCoreRuntime.loadContentDefsFromMountedClots reads 2+ unmerged .clot files with cumulative offsets.
            Path clot1 = tmp.resolve("alpha.clot");
            Path clot2 = tmp.resolve("beta.clot");
            Files.write(clot1, buildClotWithMcnt(sec1));
            Files.write(clot2, buildClotWithMcnt(sec2));
            MockBackend backend = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("n2-game"), HostAbi.MC_1_21_1, true, false, false);
            try {
                ProxyItemFactory.clearItemDefs();
                checkEq(2, rt.mountClots(Arrays.asList(clot1, clot2)), "mounted 2 clots");
                check(rt.ensureContentLoaded(), "ensureContentLoaded true");
                ItemDef88[] all = rt.itemDefs();
                checkEq(5, all.length, "all 5 items loaded across 2 unmerged clots");
                String[] want = { "alpha:a", "alpha:b", "beta:c", "beta:d", "beta:e" };
                for (int i = 0; i < want.length; i++) {
                    checkEq(i, all[i].defId, "all[" + i + "].defId");
                    checkEq(want[i], all[i].id, "all[" + i + "].id");
                    checkEq(want[i], ProxyItemFactory.getItemDef(i).id, "proxy[" + i + "].id");
                }

                // Direct loadContentDefs(sec, baseDefIndex) and loadItemDefs(defs, baseDefIndex).
                int b1 = rt.loadContentDefs(sec1, 0);
                checkEq(2, b1, "loadContentDefs sec1 returns 2");
                int b2 = rt.loadContentDefs(sec2, b1);
                checkEq(5, b2, "loadContentDefs sec2 returns 5");
                checkEq(5, rt.itemDefs().length, "5 defs after sequential loadContentDefs");

                int b3 = rt.loadItemDefs(d2Zero, 0);
                checkEq(3, b3, "loadItemDefs base 0 returns 3");
                int b4 = rt.loadItemDefs(d1, b3);
                checkEq(5, b4, "loadItemDefs base 3 returns 5");
                checkEq(3, rt.itemDefs()[3].defId, "appended d1[0] shifted to 3");
                checkEq("alpha:a", ProxyItemFactory.getItemDef(3).id, "proxy[3] is alpha:a");
            } finally {
                rt.shutdown();
            }
        } finally {
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    // -------------------------------------------------------------------------
    // 2. Fonts: 1.7.10 gl_loader == 0 MC_FONT_MISSING + reload stale clear
    // -------------------------------------------------------------------------

    private static void testFontsMissingGate17AndStaleClear(Path tmp) throws Exception {
        // Case A: init(0L) without client -> no MC_FONT_MISSING; then setClientInstance -> logs MC_FONT_MISSING.
        MockBackend b1 = new MockBackend();
        HostCoreRuntime rt17 = new HostCoreRuntime(b1, tmp.resolve("f17-a"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17.init(0L);
            checkEq(0, countDiag(rt17.diagnostics(), "MC_FONT_MISSING"), "no MC_FONT_MISSING before client on gl_loader=0");
            rt17.setClientInstance(new Object());
            check(countDiag(rt17.diagnostics(), "MC_FONT_MISSING") >= 1,
                "1.7.10 logs MC_FONT_MISSING when clientInstance != null even with gl_loader=0");
        } finally {
            rt17.shutdown();
        }

        // Case B: setClientInstance BEFORE init(0L) -> logs MC_FONT_MISSING on init(0L).
        MockBackend b2 = new MockBackend();
        HostCoreRuntime rt17Pre = new HostCoreRuntime(b2, tmp.resolve("f17-b"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17Pre.setClientInstance(new Object());
            rt17Pre.init(0L);
            check(countDiag(rt17Pre.diagnostics(), "MC_FONT_MISSING") >= 1,
                "setClientInstance before init(0L) logs MC_FONT_MISSING");
        } finally {
            rt17Pre.shutdown();
        }

        // Case B2: onFrameBegin(mc) on 1.7.10 with gl_loader=0 logs MC_FONT_MISSING at ERROR;
        // 1.21.1 with gl_loader=0 and clientInstance != null logs MC_FONT_MISSING at WARN (0 ERROR).
        MockBackend bFrame = new MockBackend();
        HostCoreRuntime rt17Frame = new HostCoreRuntime(bFrame, tmp.resolve("f17-frame"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17Frame.init(0L);
            rt17Frame.onFrameBegin(new Object());
            check(hasDiag(rt17Frame.diagnostics(), HostDiagRing.Severity.ERROR, "MC_FONT_MISSING"),
                "1.7.10 onFrameBegin(mc) logs MC_FONT_MISSING at ERROR with gl_loader=0");
        } finally {
            rt17Frame.shutdown();
        }
        MockBackend b21 = new MockBackend();
        HostCoreRuntime rt21 = new HostCoreRuntime(b21, tmp.resolve("f21-nogl"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt21.init(0L);
            rt21.setClientInstance(new Object());
            check(hasDiag(rt21.diagnostics(), HostDiagRing.Severity.WARN, "MC_FONT_MISSING"),
                "1.21.1 gl_loader=0 logs MC_FONT_MISSING at WARN when clientInstance != null");
            check(!hasDiag(rt21.diagnostics(), HostDiagRing.Severity.ERROR, "MC_FONT_MISSING"),
                "1.21.1 gl_loader=0 does not emit ERROR severity for MC_FONT_MISSING");
        } finally {
            rt21.shutdown();
        }

        // Case C: dedicated server never logs MC_FONT_MISSING.
        MockBackend bSrv = new MockBackend();
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, tmp.resolve("f17-srv"), HostAbi.MC_1_7_10, true, false, true);
        try {
            rtSrv.init(0L);
            rtSrv.setClientInstance(new Object());
            checkEq(0, countDiag(rtSrv.diagnostics(), "MC_FONT_MISSING"), "dedicated server skips MC_FONT_MISSING");
        } finally {
            rtSrv.shutdown();
        }

        // Case D: previously loaded font disappears on reload -> log MC_FONT_MISSING + clear stale hash/config.
        String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
        byte[] mvmap = buildMvmap(
            HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", base + "FakeFontId" },
                { "net/minecraft/server/packs/resources/Resource", base + "FakeFontResource" },
                { "net/minecraft/server/packs/resources/ResourceManager", base + "FakeFontResourceManager" }
            },
            new String[0][],
            new String[0][]
        );
        MockBackend b3 = new MockBackend();
        HostCoreRuntime rtReload = new HostCoreRuntime(b3, tmp.resolve("f-reload"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rtReload.loadMappings(mvmap);
            rtReload.init(0L);
            FakeFontResourceManager rm = new FakeFontResourceManager();
            byte[] ascii = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x11, 0x22 };
            byte[] nonlatin = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x33, 0x44 };
            byte[] defJson = "{\"providers\":[]}".getBytes(StandardCharsets.UTF_8);
            rm.entries.put("minecraft:textures/font/ascii.png", ascii);
            rm.entries.put("minecraft:textures/font/nonlatin_european.png", nonlatin);
            rm.entries.put("minecraft:font/default.json", defJson);
            FakeMcClient mc = new FakeMcClient(rm);
            rtReload.setClientInstance(mc);
            checkEq("89504e471122", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "initial ascii uploaded");
            checkEq("89504e473344", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "initial nonlatin uploaded");
            check(b3.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX) != null, "initial default.json uploaded");

            // Drop all 3 assets and trigger reload.
            int missingBefore = countDiag(rtReload.diagnostics(), "MC_FONT_MISSING");
            rm.entries.clear();
            rtReload.onResourceReloadComplete();
            check(countDiag(rtReload.diagnostics(), "MC_FONT_MISSING") > missingBefore,
                "reload with missing previously loaded fonts logs MC_FONT_MISSING");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "stale ascii config cleared");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "stale nonlatin config cleared");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX), "stale default.json config cleared");

            // Second reload with fonts still absent does not rewrite empty configs again.
            int writesBefore = b3.setConfigCalls.get();
            rtReload.onResourceReloadComplete();
            checkEq(writesBefore, b3.setConfigCalls.get(), "repeat reload while already cleared performs 0 setConfig writes");

            // Restoring the exact same ascii.png bytes re-uploads because the stale hash was cleared.
            rm.entries.put("minecraft:textures/font/ascii.png", ascii);
            rtReload.onResourceReloadComplete();
            checkEq("89504e471122", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX),
                "identical ascii.png re-uploaded after stale hash clear");
        } finally {
            rtReload.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 4. publishVanillaCatalog hex push + dedup + onResourceReloadComplete
    // -------------------------------------------------------------------------

    private static void testPublishVanillaCatalogDedupAndReload(Path tmp) throws Exception {
        FakeVcatReg<FakeVcatItem> items = new FakeVcatReg<FakeVcatItem>("item");
        items.add("minecraft", "stone", new FakeVcatItem(64, "Stone"));
        items.add("minecraft", "diamond", new FakeVcatItem(64, "Diamond"));
        FakeVcatReg<FakeVcatFluid> fluids = new FakeVcatReg<FakeVcatFluid>("fluid");
        fluids.add("minecraft", "water", new FakeVcatFluid("Water"));
        FakeVcatBuiltIn.ITEMS = items;
        FakeVcatBuiltIn.FLUIDS = fluids;

        String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
        byte[] mvmap = buildMvmap(
            HostAbi.MC_1_21_1,
            new String[][] {
                { "net/minecraft/core/registries/BuiltInRegistries", base + "FakeVcatBuiltIn" },
                { "net/minecraft/core/Registry", base + "FakeVcatReg" },
                { "net/minecraft/resources/ResourceLocation", base + "FakeVcatLoc" },
                { "net/minecraft/resources/ResourceKey", base + "FakeVcatKey" },
                { "net/minecraft/network/chat/Component", base + "FakeVcatComp" },
                { "net/minecraft/world/item/Item", base + "FakeVcatItem" },
                { "net/minecraft/world/item/ItemStack", base + "FakeVcatStack" },
                { "net/minecraft/world/level/material/Fluid", base + "FakeVcatFluid" }
            },
            new String[][] {
                { "net/minecraft/core/registries/BuiltInRegistries", "ITEM", "ITEMS", "L" + base + "FakeVcatReg;" },
                { "net/minecraft/core/registries/BuiltInRegistries", "FLUID", "FLUIDS", "L" + base + "FakeVcatReg;" }
            },
            new String[][] {
                { "net/minecraft/resources/ResourceLocation", "getNamespace", "()Ljava/lang/String;", "ns", "()Ljava/lang/String;" },
                { "net/minecraft/resources/ResourceLocation", "getPath", "()Ljava/lang/String;", "path", "()Ljava/lang/String;" },
                { "net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "loc", "()L" + base + "FakeVcatLoc;" },
                { "net/minecraft/core/Registry", "key", "()Lnet/minecraft/resources/ResourceKey;", "regKey", "()L" + base + "FakeVcatKey;" },
                { "net/minecraft/core/Registry", "keySet", "()Ljava/util/Set;", "keys", "()Ljava/util/Set;" },
                { "net/minecraft/core/Registry", "get", "(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;", "getVal", "(L" + base + "FakeVcatLoc;)Ljava/lang/Object;" },
                { "net/minecraft/network/chat/Component", "getString", "()Ljava/lang/String;", "str", "()Ljava/lang/String;" },
                { "net/minecraft/world/item/Item", "getDefaultMaxStackSize", "()I", "maxStack", "()I" },
                { "net/minecraft/world/item/Item", "getDefaultInstance", "()Lnet/minecraft/world/item/ItemStack;", "defStack", "()L" + base + "FakeVcatStack;" },
                { "net/minecraft/world/item/Item", "getDescription", "()Lnet/minecraft/network/chat/Component;", "desc", "()L" + base + "FakeVcatComp;" },
                { "net/minecraft/world/level/material/Fluid", "getDescription", "()Lnet/minecraft/network/chat/Component;", "desc", "()L" + base + "FakeVcatComp;" },
                { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "item", "()L" + base + "FakeVcatItem;" },
                { "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "maxStack", "()I" },
                { "net/minecraft/world/item/ItemStack", "getMaxDamage", "()I", "maxDmg", "()I" }
            }
        );
        SymbolTable syms = SymbolTable.parse(mvmap);
        ClassLoader cl = HostCoreRuntimeTest.class.getClassLoader();

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("vcat-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            // Unbound backend -> returns 0 without writing.
            backend.bound = false;
            checkEq(0, rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl), "unbound backend returns 0");
            checkEq(0, backend.setConfigCalls.get(), "unbound backend does not write");

            // Bound -> publishes 3 entries as lowercase hex under ui.vanilla_catalog_vcat_hex.
            backend.bound = true;
            int n1 = rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl);
            checkEq(3, n1, "first publish returns 3");
            int writesAfterFirst = backend.setConfigCalls.get();
            checkEq(1, writesAfterFirst, "exactly 1 setConfig write");
            String hex = backend.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            check(hex != null && hex.equals(hex.toLowerCase(Locale.ROOT)), "VCAT hex is lowercase");
            List<CatalogEntry> decoded = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(hex));
            checkEq(3, decoded.size(), "decoded 3 entries from published hex");

            // Repeat unchanged -> deduplicated (0 writes).
            int n2 = rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl);
            checkEq(0, n2, "repeat publish deduplicated to 0");
            checkEq(writesAfterFirst, backend.setConfigCalls.get(), "no extra setConfig write on dedup");

            // Add 4th entry -> re-publishes via onResourceReloadComplete when initialized + client registered.
            rt.loadMappings(mvmap);
            rt.init(0L);
            rt.setClientInstance(new Object());
            items.add("minecraft", "iron_ingot", new FakeVcatItem(64, "Iron Ingot"));
            rt.onResourceReloadComplete();
            String hex2 = backend.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            List<CatalogEntry> decoded2 = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(hex2));
            checkEq(4, decoded2.size(), "onResourceReloadComplete published updated 4-entry VCAT");
        } finally {
            FakeVcatBuiltIn.ITEMS = null;
            FakeVcatBuiltIn.FLUIDS = null;
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 5. portBusBridge() getter caching and rebinding on mappings update
    // -------------------------------------------------------------------------

    private static void testPortBusBridgeGetterAndRefresh(Path tmp) throws Exception {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("pb-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            VanillaPortBusBridge b1 = rt.portBusBridge();
            check(b1 != null, "portBusBridge returns non-null");
            check(b1 == rt.portBusBridge(), "portBusBridge cached across calls");
            check(b1.componentBridge() == rt.componentBridge(), "portBusBridge shares runtime ComponentInternBridge");

            rt.loadMappings(buildMvmap(HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]));
            VanillaPortBusBridge b2 = rt.portBusBridge();
            check(b2 != null && b2 != b1, "portBusBridge rebinds after loadMappings");
        } finally {
            rt.shutdown();
        }
    }

    public static final class FakeFontId {
        public final String full;
        private FakeFontId(String full) { this.full = full; }
        public static FakeFontId fromNamespaceAndPath(String ns, String path) { return new FakeFontId(ns + ":" + path); }
    }

    public static final class FakeFontResource {
        private final byte[] data;
        public FakeFontResource(byte[] data) { this.data = data; }
        public InputStream open() { return new ByteArrayInputStream(data); }
    }

    public static final class FakeFontResourceManager {
        public final Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        public Optional<FakeFontResource> getResource(FakeFontId id) {
            byte[] d = id == null ? null : entries.get(id.full);
            return d == null ? Optional.<FakeFontResource>empty() : Optional.of(new FakeFontResource(d));
        }
    }

    public static final class FakeMcClient {
        private final FakeFontResourceManager rm;
        public FakeMcClient(FakeFontResourceManager rm) { this.rm = rm; }
        public FakeFontResourceManager getResourceManager() { return rm; }
    }

    public static final class FakeVcatLoc {
        private final String ns, path;
        public FakeVcatLoc(String ns, String path) { this.ns = ns; this.path = path; }
        public String ns() { return ns; }
        public String path() { return path; }
    }

    public static final class FakeVcatKey {
        private final FakeVcatLoc loc;
        public FakeVcatKey(String path) { this.loc = new FakeVcatLoc("minecraft", path); }
        public FakeVcatLoc loc() { return loc; }
    }

    public static final class FakeVcatComp {
        private final String text;
        public FakeVcatComp(String text) { this.text = text; }
        public String str() { return text; }
    }

    public static final class FakeVcatStack {
        private final FakeVcatItem item;
        public FakeVcatStack(FakeVcatItem item) { this.item = item; }
        public FakeVcatItem item() { return item; }
        public int maxStack() { return item.maxStack; }
        public int maxDmg() { return 0; }
    }

    public static final class FakeVcatItem {
        final int maxStack;
        final String name;
        public FakeVcatItem(int maxStack, String name) { this.maxStack = maxStack; this.name = name; }
        public int maxStack() { return maxStack; }
        public FakeVcatStack defStack() { return new FakeVcatStack(this); }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatFluid {
        final String name;
        public FakeVcatFluid(String name) { this.name = name; }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatReg<T> implements Iterable<T> {
        private final FakeVcatKey key;
        private final LinkedHashMap<FakeVcatLoc, T> map = new LinkedHashMap<FakeVcatLoc, T>();
        public FakeVcatReg(String path) { this.key = new FakeVcatKey(path); }
        public void add(String ns, String path, T val) { map.put(new FakeVcatLoc(ns, path), val); }
        public FakeVcatKey regKey() { return key; }
        public Set<FakeVcatLoc> keys() { return map.keySet(); }
        public Object getVal(FakeVcatLoc loc) { return map.get(loc); }
        @Override public Iterator<T> iterator() { return map.values().iterator(); }
    }

    public static final class FakeVcatBuiltIn {
        public static FakeVcatReg<FakeVcatItem> ITEMS;
        public static FakeVcatReg<FakeVcatFluid> FLUIDS;
    }

    private static byte[] buildMcnt(String[] ids) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = poolOff + poolBytes.length;
        int total = itemOff + ids.length * ItemDef88.STRIDE;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, itemOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, ItemDef88.STRIDE);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            ItemDef88 def = new ItemDef88(
                i, ids[i], Xxh64.hash(ids[i]), offs[i], lens[i],
                64, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_PLAIN,
                0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
            );
            def.encodeRecord(raw, itemOff + i * ItemDef88.STRIDE);
        }
        return raw;
    }

    private static byte[] buildClotWithMcnt(byte[] mcnt) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(mcnt);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, mcnt.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void pad64(ByteArrayOutputStream out) {
        int rem = out.size() & 63;
        if (rem != 0) {
            byte[] zeros = new byte[64 - rem];
            out.write(zeros, 0, zeros.length);
        }
    }

    private static final class Rec {
        final long hash;
        final byte[] key, name, desc;
        final int flags;
        Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
            this.hash = hash; this.key = key; this.name = name; this.desc = desc; this.flags = flags;
        }
    }

    // -------------------------------------------------------------------------
    // 9. V11: MinecraftAdapter17 actions, dirty-section gate, hideGUI, re-entrancy
    // -------------------------------------------------------------------------

    private static byte[] buildMvmap17(String[][] classes, String[][] fields, String[][] methods) throws IOException {
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8),
                f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8),
                m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override public int compare(Rec a, Rec b) { return Long.compareUnsigned(a.hash, b.hash); }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] ko = new int[recs.size()];
        int[] no = new int[recs.size()];
        int[] doff = new int[recs.size()];
        for (int i = 0; i < recs.size(); i++) {
            Rec r = recs.get(i);
            ko[i] = pool.size(); pool.write(r.key);
            no[i] = pool.size(); pool.write(r.name);
            doff[i] = pool.size(); pool.write(r.desc);
        }
        byte[] pb = pool.toByteArray();
        int body = SymbolTable.HEADER_BYTES + recs.size() * SymbolTable.ENTRY_BYTES + pb.length;
        byte[] out = new byte[body + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 }, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, HostAbi.MC_1_7_10);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        Xxh64.putLe32(out, 24, pb.length);
        for (int i = 0; i < recs.size(); i++) {
            Rec r = recs.get(i);
            int o = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            for (int j = 0; j < 8; j++) out[o + j] = (byte) (r.hash >>> (j * 8));
            Xxh64.putLe32(out, o + 8, ko[i]);
            Xxh64.putLe32(out, o + 12, r.key.length);
            Xxh64.putLe32(out, o + 16, no[i]);
            Xxh64.putLe32(out, o + 20, r.name.length);
            Xxh64.putLe32(out, o + 24, r.desc.length == 0 ? 0 : doff[i]);
            Xxh64.putLe32(out, o + 28, r.desc.length);
            Xxh64.putLe32(out, o + 32, r.flags);
        }
        System.arraycopy(pb, 0, out, SymbolTable.HEADER_BYTES + recs.size() * SymbolTable.ENTRY_BYTES, pb.length);
        byte[] sum = Blake3.hash(Arrays.copyOf(out, body));
        System.arraycopy(sum, 0, out, body, SymbolTable.CHECKSUM_BYTES);
        return out;
    }

    public static final class V11Gs17 { public boolean hideGUI; public int guiScale = 1; }
    public static final class V11Prov17 { public int dimensionId = 0; }
    public static final class V11World17 {
        public final V11Prov17 provider = new V11Prov17();
        public final boolean isRemote = false;
        public final List<Object> spawned = new ArrayList<Object>();
        public boolean spawnEntityInWorld(Object e) { spawned.add(e); return true; }
    }
    public static final class V11Chunk17 {
        public final V11World17 worldObj;
        public final int xPosition;
        public final int zPosition;
        public final Object[] storageArrays = new Object[16];
        public int storageReads;
        public V11Chunk17(V11World17 w, int cx, int cz) { this.worldObj = w; this.xPosition = cx; this.zPosition = cz; }
        public Object[] getBlockStorageArray() { storageReads++; return storageArrays; }
    }
    public static final class V11Net17 {
        public double x, y, z; public float yaw, pitch; public int calls;
        public void setPlayerLocation(double x, double y, double z, float yaw, float pitch) {
            this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; this.calls++;
        }
    }
    public static final class V11Player17 {
        public final V11World17 worldObj;
        public final V11Net17 playerNetServerHandler = new V11Net17();
        public V11Player17(V11World17 w) { this.worldObj = w; }
        public int getEntityId() { return 7; }
    }
    public static final class V11Cfg17 { public final List<Object> playerEntityList = new ArrayList<Object>(); }
    public static final class V11Srv17 {
        public final V11Cfg17 cfg = new V11Cfg17();
        public V11World17 ow;
        public V11Cfg17 getConfigurationManager() { return cfg; }
        public V11World17 worldServerForDimension(int d) { return d == 0 ? ow : null; }
    }
    public static final class V11Item17 {}
    public static final class V11Stack17 {
        public int stackSize; public int damage; public final V11Item17 item;
        public V11Stack17(V11Item17 item, int count, int dmg) { this.item = item; this.stackSize = count; this.damage = dmg; }
        public V11Stack17(V11Item17 item, int count) { this(item, count, 0); }
        public int getMaxStackSize() { return 64; }
    }
    public static final class V11EntityItem17 {
        public final V11Stack17 stack; public int delayBeforeCanPickup;
        public double motionX, motionY, motionZ;
        public V11EntityItem17(V11World17 w, double x, double y, double z, V11Stack17 s) { this.stack = s; }
    }
    public static final class V11Screen17 {
        public int width = 640, height = 360, eventButton; public long lastMouseEvent;
        public int clicks; public int lastX, lastY, lastBtn;
        public boolean sawDispatchingFlag;
        public void mouseClicked(int x, int y, int btn) {
            clicks++; lastX = x; lastY = y; lastBtn = btn;
            sawDispatchingFlag = HostWorldActions.isCurrentThreadDispatchingSyntheticMouse();
        }
    }
    public static final class V11Mc17 {
        public final V11Gs17 gameSettings = new V11Gs17();
        public V11Screen17 currentScreen;
        public int displayWidth = 640, displayHeight = 360;
    }

    private static byte[] buildMvmap(int mcCode, String[][] classes, String[][] fields, String[][] methods) throws IOException {
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8),
                f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD | SymbolTable.FLAG_STATIC));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8),
                m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) return c;
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) return d;
                }
                return Integer.compare(a.key.length, b.key.length);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = recs.size();
        byte[] out = new byte[SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES];
        System.arraycopy(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 }, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size(); pool.write(r.key);
            int no = pool.size(); pool.write(r.name);
            int dOff = pool.size(); pool.write(r.desc);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            HostCoreRuntime.putLe64(out, off, r.hash);
            Xxh64.putLe32(out, off + 8, ko);
            Xxh64.putLe32(out, off + 12, r.key.length);
            Xxh64.putLe32(out, off + 16, no);
            Xxh64.putLe32(out, off + 20, r.name.length);
            Xxh64.putLe32(out, off + 24, dOff);
            Xxh64.putLe32(out, off + 28, r.desc.length);
            Xxh64.putLe32(out, off + 32, r.flags);
        }
        byte[] poolBytes = pool.toByteArray();
        Xxh64.putLe32(out, 24, poolBytes.length);
        byte[] full = new byte[out.length + poolBytes.length + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(out, 0, full, 0, out.length);
        System.arraycopy(poolBytes, 0, full, out.length, poolBytes.length);
        System.arraycopy(Blake3.hash(full, 0, out.length + poolBytes.length), 0, full,
            out.length + poolBytes.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    private static final class HeapRegion implements OffHeapRegion {
        private volatile long addr;
        private final byte[] data;
        private final ByteBuffer buf;
        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.data = new byte[size];
            this.buf = ByteBuffer.wrap(this.data).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return data.length; }
        @Override public synchronized byte getByte(long o) { return buf.get((int) o); }
        @Override public synchronized short getShort(long o) { return buf.getShort((int) o); }
        @Override public synchronized int getInt(long o) { return buf.getInt((int) o); }
        @Override public synchronized long getLong(long o) { return buf.getLong((int) o); }
        @Override public synchronized float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public synchronized double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public synchronized void putByte(long o, byte v) { buf.put((int) o, v); }
        @Override public synchronized void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public synchronized void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public synchronized void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public synchronized void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public synchronized void getBytes(long o, byte[] dst, int dOff, int len) { System.arraycopy(data, (int) o, dst, dOff, len); }
        @Override public synchronized void putBytes(long o, byte[] src, int sOff, int len) { System.arraycopy(src, sOff, data, (int) o, len); }
        @Override public synchronized long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void fillZero(long o, long len) { Arrays.fill(data, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x20000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> configs = Collections.synchronizedMap(new LinkedHashMap<String, String>());
        final List<String> configOrder = new CopyOnWriteArrayList<String>();
        final List<Long> dispatchedHooks = new CopyOnWriteArrayList<Long>();
        final AtomicInteger setConfigCalls = new AtomicInteger();
        final AtomicInteger lastTrapCalls = new AtomicInteger();
        final AtomicInteger pollControlCalls = new AtomicInteger();
        volatile int nextDispatchRc;
        volatile int nextTrapCode;
        volatile long hooksMask;
        volatile boolean bound = true;
        volatile byte[] shaderStateResponse;
        final AtomicInteger shaderStateQueries = new AtomicInteger();
        volatile byte[] shaderStageFbosResponse;
        final AtomicInteger shaderStageFbosQueries = new AtomicInteger();
        volatile byte[] shaderPackMetaResponse;
        final AtomicInteger shaderPackMetaQueries = new AtomicInteger();
        volatile byte[] shaderBlockEntityLutResponse;
        volatile long shaderBlockEntityLutOverrideProbe = Long.MIN_VALUE;
        final AtomicInteger shaderBlockEntityLutProbeQueries = new AtomicInteger();
        final AtomicInteger shaderBlockEntityLutCopyQueries = new AtomicInteger();
        volatile RuntimeException dispatchThrow;
        volatile byte[] clotSectionResponse;
        volatile String rejectConfigKey;
        volatile int rejectConfigRc = -2;
        volatile Runnable onDispatch;

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { bound = true; return true; }
        @Override public boolean isBound() { return bound; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) nextAddr += (align - rem);
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public synchronized int init(long frameAddr, long glLoaderAddr) {
            HeapRegion f = regions.get(Long.valueOf(frameAddr));
            if (f != null && hooksMask != 0L) {
                f.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            }
            return 0;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            dispatchedHooks.add(Long.valueOf(hookBit));
            Runnable cb = onDispatch;
            if (cb != null) {
                cb.run();
            }
            RuntimeException ex = dispatchThrow;
            if (ex != null) {
                throw ex;
            }
            return nextDispatchRc;
        }
        @Override public int pollControl(long frameAddr) { pollControlCalls.incrementAndGet(); return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls.incrementAndGet();
            configOrder.add(key);
            String rk = rejectConfigKey;
            if (rk != null && rk.equals(key)) {
                return rejectConfigRc;
            }
            configs.put(key, val);
            return 0;
        }
        @Override public synchronized long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= 8L) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            if (kind == HostAbi.QUERY_CLOT_SECTION && arg == HostCoreRuntime.SECT_RECIPE_GRAPH) {
                byte[] resp = clotSectionResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_STATE) {
                shaderStateQueries.incrementAndGet();
                byte[] resp = shaderStateResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_STAGE_FBOS) {
                shaderStageFbosQueries.incrementAndGet();
                byte[] resp = shaderStageFbosResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_PACK_META) {
                shaderPackMetaQueries.incrementAndGet();
                byte[] resp = shaderPackMetaResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT) {
                long overrideProbe = shaderBlockEntityLutOverrideProbe;
                if (outAddr == 0L && outCap == 0L) {
                    shaderBlockEntityLutProbeQueries.incrementAndGet();
                    if (overrideProbe != Long.MIN_VALUE) {
                        return overrideProbe;
                    }
                    byte[] resp = shaderBlockEntityLutResponse;
                    return resp == null ? 0L : resp.length;
                }
                shaderBlockEntityLutCopyQueries.incrementAndGet();
                byte[] resp = shaderBlockEntityLutResponse;
                if (resp == null) {
                    return 0L;
                }
                if (outCap < resp.length) {
                    return resp.length;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() {
            lastTrapCalls.incrementAndGet();
            return nextTrapCode;
        }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static boolean hasDiag(HostDiagRing ring, HostDiagRing.Severity sev, String code) {
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (e.severity() == sev && code.equals(e.code())) {
                return true;
            }
        }
        return false;
    }

    private static int countDiag(HostDiagRing ring, String code) {
        int count = 0;
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (code.equals(e.code())) {
                count++;
            }
        }
        return count;
    }

    private static void expectIllegalArg(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL: " + msg + " (expected IllegalArgumentException)");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(float expected, float actual, String msg) {
        if (Float.compare(expected, actual) != 0) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(String expected, String actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected='" + expected + "' actual='" + actual + "'");
        }
        passed++;
    }

    // -------------------------------------------------------------------------
    // 10. V13: VesselRuntime lifecycle, HOOK_WORLD_GBUFFER, font include, JEI & PacketArena
    // -------------------------------------------------------------------------

    private static int countHook(MockBackend b, long hookBit) {
        int n = 0;
        for (int i = 0; i < b.dispatchedHooks.size(); i++) {
            if (b.dispatchedHooks.get(i).longValue() == hookBit) {
                n++;
            }
        }
        return n;
    }

    private static void testServerTickUpdatesWallTimeAndRespectsStepMode(Path tmp) throws Exception {
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("srv-wall-time"), HostAbi.MC_1_21_1, true, false, true);
        try {
            rt.init(0L);
            checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS), "HF_WALL_TIME_NS starts at 0 before first server tick");
            long tBefore = System.nanoTime();
            int spins = 0;
            while (System.nanoTime() == tBefore && spins < 10_000_000) {
                spins++;
                Thread.yield();
            }
            rt.onServerTick();
            long t1 = rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS);
            check(t1 > 0L, "dedicated server onServerTick populates HF_WALL_TIME_NS");
            long tMid = System.nanoTime();
            spins = 0;
            while (System.nanoTime() == tMid && spins < 10_000_000) {
                spins++;
                Thread.yield();
            }
            rt.onServerTick();
            long t2 = rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS);
            check(t2 > t1, "dedicated server onServerTick advances HF_WALL_TIME_NS across ticks");

            rt.hostFrame().putInt(HostAbi.HF_CLOCK_MODE, HostAbi.CLOCK_MODE_STEP);
            rt.hostFrame().putLong(HostAbi.HF_WALL_TIME_NS, 42_000_000L);
            rt.onServerTick();
            checkEq(42_000_000L, rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS),
                "onServerTick preserves HF_WALL_TIME_NS in CLOCK_MODE_STEP");
        } finally {
            rt.shutdown();
        }
    }

    private static byte[] buildSignedMrcpSingleShaped(int recipeId, long plankHash, long stickHash) {
        int recOff = 128;
        int outOff = 192;
        int patOff = 256;
        int total = 384;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 1);
        bb.putInt(12, 1);
        bb.putLong(16, total);
        bb.putInt(24, 0);
        bb.putInt(28, 1);
        bb.putInt(32, recOff);
        bb.putInt(36, 0);
        bb.putInt(40, outOff);
        bb.putInt(44, patOff);
        bb.putInt(48, 1);
        bb.putInt(recOff, recipeId);
        buf[recOff + 14] = 0; // shaped
        bb.putShort(recOff + 38, (short) 1);
        bb.putInt(recOff + 40, 0);
        bb.putInt(recOff + 44, 0);
        bb.putLong(outOff, stickHash);
        bb.putLong(outOff + 8, 4L);
        buf[patOff] = 1;
        buf[patOff + 1] = 2;
        bb.putLong(patOff + 8, plankHash);
        bb.putLong(patOff + 16, plankHash);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(buf, 0, 96);
        h.update(buf, 128, total - 128);
        System.arraycopy(h.digest(), 0, buf, 96, Blake3.DIGEST_LEN);
        return buf;
    }

    private static byte[] buildCompactMrcpSingleShapeless(long idHash, long itemHash) {
        // 64 hdr + 56 rec + 8 slot + 16 atom + 16 out + 0 shaped + 4 okOff + 4 ikOff = 168 bytes
        int total = 168;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 1); // rn
        bb.putInt(12, 1); // sln
        bb.putInt(16, 1); // an
        bb.putInt(20, 1); // on
        bb.putInt(24, 0); // shn
        bb.putInt(56, 64); // recipesOff
        bb.putInt(60, total); // payloadOff
        int ro = 64;
        bb.putLong(ro, idHash);
        bb.putLong(ro + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(ro + 16, 0); // inOff
        bb.putInt(ro + 20, 0); // outOff
        bb.putInt(ro + 24, 0xFFFFFFFF); // shapedIdx
        buf[ro + 48] = 1; // shapeless
        buf[ro + 49] = 1; // inLen
        buf[ro + 50] = 1; // outLen
        int so = ro + 56;
        bb.putInt(so, 0); // atomOff
        bb.putShort(so + 4, (short) 1); // atomLen
        buf[so + 6] = 0; // slotIdx
        int ao = so + 8;
        bb.putLong(ao, itemHash);
        buf[ao + 8] = 0; // item atom
        bb.putInt(ao + 12, 2); // count
        int oo = ao + 16;
        bb.putLong(oo, itemHash);
        bb.putInt(oo + 8, 1);
        buf[oo + 14] = 0;
        return buf;
    }

    private static byte[] buildClotWithSection(int sectionId, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(payload);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, sectionId + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + sectionId * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, payload.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static byte[] buildCompactMrcpInvalidSecondRecipe(long firstIdHash, long itemHash) {
        // 64 hdr + 2*56 rec + 8 slot + 16 atom + 16 out + 0 shaped + 4 okOff + 4 ikOff = 224 bytes
        int total = 224;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 2); // rn = 2
        bb.putInt(12, 1); // sln = 1
        bb.putInt(16, 1); // an = 1
        bb.putInt(20, 1); // on = 1
        bb.putInt(24, 0); // shn = 0
        bb.putInt(56, 64); // recipesOff
        bb.putInt(60, total); // payloadOff
        int r0 = 64;
        bb.putLong(r0, firstIdHash);
        bb.putLong(r0 + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(r0 + 16, 0);
        bb.putInt(r0 + 20, 0);
        bb.putInt(r0 + 24, 0xFFFFFFFF);
        buf[r0 + 48] = 1;
        buf[r0 + 49] = 1;
        buf[r0 + 50] = 1;
        int r1 = 64 + 56;
        bb.putLong(r1, Xxh64.hash("bad:second"));
        bb.putLong(r1 + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(r1 + 16, 99); // OOB inOff triggers IllegalArgumentException on 2nd recipe
        bb.putInt(r1 + 20, 0);
        bb.putInt(r1 + 24, 0xFFFFFFFF);
        buf[r1 + 48] = 1;
        buf[r1 + 49] = 1;
        buf[r1 + 50] = 1;
        int so = 64 + 112;
        bb.putInt(so, 0);
        bb.putShort(so + 4, (short) 1);
        buf[so + 6] = 0;
        int ao = so + 8;
        bb.putLong(ao, itemHash);
        buf[ao + 8] = 0;
        bb.putInt(ao + 12, 3);
        int oo = ao + 16;
        bb.putLong(oo, itemHash);
        bb.putInt(oo + 8, 1);
        return buf;
    }

    private static byte[] encodeStageFbos(int[] fbos) {
        byte[] raw = new byte[HostAbi.SHADER_STAGE_FBOS_BYTES];
        for (int i = 0; i < HostAbi.SHADER_STAGE_FBOS_COUNT; i++) {
            Xxh64.putLe32(raw, i * 4, (fbos != null && i < fbos.length) ? fbos[i] : 0);
        }
        return raw;
    }

    private static byte[] buildMcntWithEffects(String[] ids, long[] hashes) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ProxyEntityFactory.MCNT_HEADER_AND_DIR_BYTES;
        int effOff = poolOff + poolBytes.length;
        int total = effOff + ids.length * ProxyEntityFactory.STRIDE_EFFECT;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ProxyEntityFactory.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ProxyEntityFactory.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ProxyEntityFactory.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ProxyEntityFactory.MCNT_HEADER_BYTES
            + ProxyEntityFactory.TBL_EFFECT * ProxyEntityFactory.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, effOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, ProxyEntityFactory.STRIDE_EFFECT);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            int at = effOff + i * ProxyEntityFactory.STRIDE_EFFECT;
            HostCoreRuntime.putLe64(raw, at, hashes[i]);
            Xxh64.putLe32(raw, at + 8, offs[i]);
            Xxh64.putLe32(raw, at + 12, lens[i]);
            Xxh64.putLe32(raw, at + 16, 0xFF3366FF);
            raw[at + 20] = 0;
            raw[at + 21] = 0;
            Xxh64.putLe32(raw, at + 24, 20);
        }
        return raw;
    }

    private static byte[] buildMcntWithKeybinds(String[][] entries, boolean zeroStrideWhenEmpty) {
        int count = entries != null ? entries.length : 0;
        int tblOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int tblLen = count * HostKeybindBridge.STRIDE_KEYBIND;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] idOff = new int[count];
        int[] idLen = new int[count];
        int[] catOff = new int[count];
        int[] catLen = new int[count];
        for (int i = 0; i < count; i++) {
            byte[] ib = entries[i][0].getBytes(StandardCharsets.UTF_8);
            byte[] cb = entries[i][1].getBytes(StandardCharsets.UTF_8);
            idOff[i] = pool.size();
            idLen[i] = ib.length;
            pool.write(ib, 0, ib.length);
            catOff[i] = pool.size();
            catLen[i] = cb.length;
            pool.write(cb, 0, cb.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = tblOff + tblLen;
        int total = poolOff + poolBytes.length;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + HostKeybindBridge.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, count == 0 && zeroStrideWhenEmpty ? 0 : tblOff);
        Xxh64.putLe32(raw, dirBase + 4, count);
        Xxh64.putLe32(raw, dirBase + 8, count == 0 && zeroStrideWhenEmpty ? 0 : HostKeybindBridge.STRIDE_KEYBIND);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < count; i++) {
            int at = tblOff + i * HostKeybindBridge.STRIDE_KEYBIND;
            HostCoreRuntime.putLe64(raw, at, Xxh64.hash(entries[i][0]));
            Xxh64.putLe32(raw, at + 8, idOff[i]);
            Xxh64.putLe32(raw, at + 12, idLen[i]);
            Xxh64.putLe32(raw, at + 16, catOff[i]);
            Xxh64.putLe32(raw, at + 20, catLen[i]);
            int key = Integer.parseInt(entries[i][2]);
            raw[at + 24] = (byte) (key & 0xFF);
            raw[at + 25] = (byte) ((key >>> 8) & 0xFF);
        }
        return raw;
    }
    private static byte[] encodeStorageTransferPayload(
        int dim, int x, int y, int z, int face, int modeFlags, int metaId, long delta, String itemId
    ) {
        byte[] idBytes = itemId.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES + idBytes.length];
        Xxh64.putLe32(out, 0, dim);
        Xxh64.putLe32(out, 4, x);
        Xxh64.putLe32(out, 8, y);
        Xxh64.putLe32(out, 12, z);
        out[16] = (byte) face;
        out[17] = (byte) modeFlags;
        out[18] = (byte) (idBytes.length & 0xFF);
        out[19] = (byte) ((idBytes.length >>> 8) & 0xFF);
        Xxh64.putLe32(out, 20, metaId);
        Xxh64.putLe32(out, 24, (int) delta);
        Xxh64.putLe32(out, 28, (int) (delta >>> 32));
        System.arraycopy(idBytes, 0, out, VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES, idBytes.length);
        return out;
    }

    public static final class FakeLevelRenderer21 {
        public int rebuilds;
        public boolean shouldThrow;

        public void f() {
            if (shouldThrow) {
                throw new IllegalStateException("boom");
            }
            rebuilds++;
        }
    }

    public static final class FakeMc21 {
        public Object r;
        public final FakeLevelRenderer21 f = new FakeLevelRenderer21();
    }

    public static final class FakeRenderGlobal17 {
        public int rebuilds;

        public void a() {
            rebuilds++;
        }
    }

    public static final class FakeMc17 {
        public Object f;
        public final FakeRenderGlobal17 g = new FakeRenderGlobal17();
    }

    private static void testTrackV4TerrainHelpersAndFogEncoding(Path tmp) throws Exception {
        checkEq(0x1F3L, HostAbi.HF_TERRAIN_REQ_PASS_MASK, "HF_TERRAIN_REQ_PASS_MASK == 0x1F3");
        checkEq(0xCE0L, HostAbi.HF_UBO + HostCoreRuntime.UBO_EXTRA_TERRAIN_FOG_COLOR, "fog color at 0xCE0");
        checkEq(0xCF0L, HostAbi.HF_UBO + HostCoreRuntime.UBO_EXTRA_TERRAIN_FOG_RANGE, "fog range at 0xCF0");
        MockBackend b = new MockBackend();
        b.hooksMask = 0L;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v4-rt"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(1L);
            check(!rt.isVesselTerrainDrawActive(), "isVesselTerrainDrawActive false when bit 41 clear");
            check(!rt.isTerrainIngestActive(), "isTerrainIngestActive false when hooks and caps clear");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
            rt.syncHooksMask();
            check(rt.isTerrainIngestActive(), "isTerrainIngestActive true when CAP_WORLD_READ set");
            check(!rt.isVesselTerrainDrawActive(), "isVesselTerrainDrawActive stays false with only CAP_WORLD_READ");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, 0);
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_VESSEL_TERRAIN_DRAW);
            rt.syncHooksMask();
            check(rt.isVesselTerrainDrawActive(), "isVesselTerrainDrawActive true when bit 41 set");

            OffHeapRegion hf = rt.hostFrame();
            hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw fails open when draw mask is 0");
            hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(!HostCoreRuntime.didTerrainPassDraw(hf, 0, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw fails open without OUT_CANCEL_EVENT");
            check(HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw true on matching bit + OUT_CANCEL_EVENT");
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT),
                "didTerrainPassDraw false when requested layer bit is absent");
            check(HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT,
                HostAbi.TERRAIN_PASS_BIT_SOLID | HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED | HostAbi.TERRAIN_PASS_BIT_CUTOUT),
                "didTerrainPassDraw true for 26.1.2 OPAQUE group when Solid drew");
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, 0),
                "didTerrainPassDraw false for passBit 0");
            check(!HostCoreRuntime.didTerrainPassDraw(null, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw false for null frame");

            HostCoreRuntime.writeTerrainFogParams(hf, -0.5f, 0.25f, 1.8f, 0.9f, 16.0f, 192.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, true);
            checkEq(0.0f, hf.getFloat(0xCE0L), "fog r clamped to 0");
            checkEq(0.25f, hf.getFloat(0xCE4L), "fog g written");
            checkEq(1.0f, hf.getFloat(0xCE8L), "fog b clamped to 1");
            checkEq(0.9f, hf.getFloat(0xCECL), "fog a written");
            checkEq(16.0f, hf.getFloat(0xCF0L), "fog start written");
            checkEq(192.0f, hf.getFloat(0xCF4L), "fog end written");
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, hf.getInt(0xCF8L), "fog shape cylindrical");
            checkEq(1, hf.getInt(0xCFCL), "fog valid = 1");

            HostCoreRuntime.writeTerrainFogParams(hf, 0.1f, 0.2f, 0.3f, 1.0f, -8.0f, 64.0f, 99, true);
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL, hf.getInt(0xCF8L), "unknown fog shape normalizes spherical");
            checkEq(1, hf.getInt(0xCFCL), "fog valid = 1 for spherical");

            HostCoreRuntime.writeTerrainFogParams(hf, Float.NaN, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, true);
            checkEq(0, hf.getInt(0xCFCL), "NaN fog clears valid = 0");
            checkEq(0.0f, hf.getFloat(0xCE4L), "NaN fog clears color");
            HostCoreRuntime.writeTerrainFogParams(hf, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, false);
            checkEq(0, hf.getInt(0xCFCL), "valid=false clears valid = 0");
            HostCoreRuntime.writeTerrainFogParams(null, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f, 0, true);
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssues20And21S2cPollVanillaEffectsAndWarnOnce(Path tmp) throws Exception {
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_NET_S2C;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("i2021-sp"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(0L);
            OffHeapRegion arena = rt.packetArena();
            check(arena != null, "i20: packetArena allocated");
            checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "i20: no dispatch when S2C ring empty");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "i20: client tick idle on empty S2C ring");

            // Push packet 1 directly to PACKET_S2C_OFF without setting pendingS2cNotify.
            long ch = Xxh64.hash("demo:sp_raw");
            long base0 = HostAbi.PACKET_S2C_OFF + HostAbi.RING_DATA_OFF;
            arena.putLong(base0, ch);
            arena.putInt(base0 + 8L, 0);
            arena.putInt(base0 + 12L, 3);
            arena.putBytes(base0 + HostAbi.PACKET_HEADER_BYTES, new byte[] { 1, 2, 3 }, 0, 3);
            long step = HostAbi.PACKET_HEADER_BYTES + 8L;
            arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, step);

            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "i20: raw S2C write triggers HOOK_NET_S2C on client tick");
            rt.onFrameBegin();
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "i20: unread S2C packet does not spin HOOK_NET_S2C");

            // Push packet 2 directly to PACKET_S2C_OFF; fires again on next frame.
            long base1 = base0 + step;
            arena.putLong(base1, ch);
            arena.putInt(base1 + 8L, 0);
            arena.putInt(base1 + 12L, 2);
            arena.putBytes(base1 + HostAbi.PACKET_HEADER_BYTES, new byte[] { 4, 5 }, 0, 2);
            arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, step * 2L);
            rt.onFrameBegin();
            checkEq(2, countHook(b, HostAbi.HOOK_NET_S2C), "i20: second raw S2C write triggers HOOK_NET_S2C again");

            check(rt.popNetS2c("demo:sp_raw") != null, "i20: pop packet 1");
            check(rt.popNetS2c("demo:sp_raw") != null, "i20: pop packet 2");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(2, countHook(b, HostAbi.HOOK_NET_S2C), "i20: drained S2C ring does not fire");

            // Unhandled server and client opcodes warn once per opcode (suppressed == 0, not repeated).
            rt.setServerCommandListener(null);
            rt.setClientCommandListener(null);
            byte[] chat = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, new byte[] { 'h', 'i' }, 0, 2);
            byte[] exec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, new byte[] { 'o', 'k' }, 0, 2);
            rt.rings().serverCmd.tryPush(chat, 0, chat.length);
            rt.rings().serverCmd.tryPush(chat, 0, chat.length);
            rt.rings().serverCmd.tryPush(exec, 0, exec.length);
            rt.drainServerCommands();
            rt.rings().clientCmd.tryPush(chat, 0, chat.length);
            rt.rings().clientCmd.tryPush(chat, 0, chat.length);
            rt.drainClientCommands();

            int srvChatWarn = 0;
            int srvExecWarn = 0;
            int cliChatWarn = 0;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CMD_SERVER_UNHANDLED".equals(e.code())) {
                    check(e.severity() == HostDiagRing.Severity.WARN, "i21: CMD_SERVER_UNHANDLED severity WARN");
                    checkEq(0L, e.suppressed(), "i21: CMD_SERVER_UNHANDLED logged once per opcode without repeat");
                    if (e.message().contains("opcode=" + HostAbi.CMD_CHAT)) {
                        srvChatWarn++;
                    } else if (e.message().contains("opcode=" + HostAbi.CMD_EXEC)) {
                        srvExecWarn++;
                    }
                } else if ("CMD_CLIENT_UNHANDLED".equals(e.code())) {
                    check(e.severity() == HostDiagRing.Severity.WARN, "i21: CMD_CLIENT_UNHANDLED severity WARN");
                    checkEq(0L, e.suppressed(), "i21: CMD_CLIENT_UNHANDLED logged once per opcode without repeat");
                    if (e.message().contains("opcode=" + HostAbi.CMD_CHAT)) {
                        cliChatWarn++;
                    }
                }
            }
            checkEq(1, srvChatWarn, "i21: server CMD_CHAT unhandled warned once");
            checkEq(1, srvExecWarn, "i21: server CMD_EXEC unhandled warned once");
            checkEq(1, cliChatWarn, "i21: client CMD_CHAT unhandled warned once");
        } finally {
            rt.shutdown();
        }
    }

    private static void testOnWorldSaveSyncsWorldDirConfig(Path tmp) throws Exception {
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_WORLD_SAVE;
        final List<String> worldDirAtSave = new ArrayList<String>();
        b.onDispatch = new Runnable() {
            @Override
            public void run() {
                worldDirAtSave.add(b.configs.get("world_dir"));
            }
        };
        Path dirA = tmp.resolve("save-world-a").toAbsolutePath();
        Path dirB = tmp.resolve("save-world-b").toAbsolutePath();
        Path dirC = tmp.resolve("save-world-c").toAbsolutePath();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("save-game"), HostAbi.MC_26_1_2, true, false, false);
        try {
            check(rt.init(0L), "save sync: init succeeds");
            int callsBefore = b.setConfigCalls.get();

            // Unset worldDir: syncs dirA before dispatching HOOK_WORLD_SAVE.
            rt.onWorldSave(dirA);
            checkEq(dirA.toString(), String.valueOf(rt.worldDir()), "save sync: worldDir updated to dirA");
            checkEq(dirA.toString(), b.configs.get("world_dir"), "save sync: config set to dirA");
            checkEq(1, worldDirAtSave.size(), "save sync: HOOK_WORLD_SAVE dispatched for dirA");
            checkEq(dirA.toString(), worldDirAtSave.get(0), "save sync: dirA visible before HOOK_WORLD_SAVE");
            int callsAfterA = b.setConfigCalls.get();
            checkEq(callsBefore + 1, callsAfterA, "save sync: exactly 1 setConfig call for dirA");

            // Same worldDir or null target: no duplicate world_dir setConfig write.
            rt.onWorldSave(dirA);
            rt.onWorldSave((Path) null);
            checkEq(callsAfterA, b.setConfigCalls.get(), "save sync: repeat/null onWorldSave skips redundant setConfig");
            checkEq(3, worldDirAtSave.size(), "save sync: HOOK_WORLD_SAVE still dispatched for repeat/null");

            // Changed worldDir: syncs dirB before dispatching HOOK_WORLD_SAVE.
            rt.onWorldSave(dirB);
            checkEq(dirB.toString(), String.valueOf(rt.worldDir()), "save sync: worldDir updated to dirB");
            checkEq(dirB.toString(), b.configs.get("world_dir"), "save sync: config set to dirB");
            checkEq(4, worldDirAtSave.size(), "save sync: HOOK_WORLD_SAVE dispatched for dirB");
            checkEq(dirB.toString(), worldDirAtSave.get(3), "save sync: dirB visible before HOOK_WORLD_SAVE");
            int callsAfterB = b.setConfigCalls.get();
            checkEq(callsAfterA + 1, callsAfterB, "save sync: exactly 1 setConfig call for dirB");

            // Unbound backend: updates worldDir without calling setConfig.
            b.bound = false;
            rt.onWorldSave(dirC);
            checkEq(dirC.toString(), String.valueOf(rt.worldDir()), "save sync: unbound backend still updates worldDir");
            checkEq(callsAfterB, b.setConfigCalls.get(), "save sync: unbound backend skips setConfig");
            b.bound = true;
        } finally {
            rt.shutdown();
        }
    }

    private static void deleteRecursive(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}