package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.VirtualPackV2;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.AbstractPackMetadataResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackMetadataResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.IoSupplier;

/**
 * Direct-compiled Minecraft {@code 26.4.1} {@link PackResources} and {@link RepositorySource}
 * exposing {@link VirtualPackV2} (mounted {@code .clot} assets, models, lang, tags, and recipes)
 * with zero reflection.
 */
public final class MarrowPackResources extends AbstractPackMetadataResources implements PackResources {
    public static final String PACK_ID = "marrow:virtual";

    private final VirtualPackV2 vpack;

    public MarrowPackResources(PackLocationInfo location, VirtualPackV2 vpack) {
        super(Objects.requireNonNull(location, "location"));
        this.vpack = Objects.requireNonNull(vpack, "vpack");
    }

    @Override
    public IoSupplier<InputStream> getRootResource(String... names) {
        if (names != null && names.length == 1 && PACK_META.equals(names[0])) {
            byte[] meta = VirtualPackV2.synthesizePackMcmeta(HostAbi.MC_26_4_1);
            return () -> new ByteArrayInputStream(meta);
        }
        byte[] data = vpack.getRootResource(names);
        if (data == null) {
            return null;
        }
        final byte[] bytes = data;
        return () -> new ByteArrayInputStream(bytes);
    }

    @Override
    public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
        if (type == null || id == null) {
            return null;
        }
        byte[] data = vpack.getResource(type == PackType.SERVER_DATA, id.getNamespace(), id.getPath());
        if (data == null) {
            return null;
        }
        return () -> new ByteArrayInputStream(data);
    }

    @Override
    public void listResources(PackType type, String namespace, String prefix, ResourceOutput out) {
        if (type == null || namespace == null || prefix == null || out == null) {
            return;
        }
        boolean serverData = type == PackType.SERVER_DATA;
        for (String path : vpack.listPaths(serverData, namespace, prefix)) {
            Identifier id = Identifier.tryBuild(namespace, path);
            if (id == null) {
                continue;
            }
            byte[] data = vpack.getResource(serverData, namespace, path);
            if (data != null) {
                out.accept(id, () -> new ByteArrayInputStream(data));
            }
        }
    }

    @Override
    public Set<String> getNamespaces(PackType type) {
        if (type == null) {
            return Set.of();
        }
        return vpack.getNamespaces(type == PackType.SERVER_DATA);
    }

    @Override
    public void close() {
        // Backed by HostCoreRuntime's retained VirtualPackV2.
    }

    /** Creates a required, top-positioned {@link RepositorySource} for {@code type}. */
    public static RepositorySource repositorySource(VirtualPackV2 vpack, PackType type) {
        Objects.requireNonNull(vpack, "vpack");
        Objects.requireNonNull(type, "type");
        return consumer -> {
            Optional<KnownPack> known = type == PackType.SERVER_DATA
                ? Optional.of(new KnownPack(McntDefs.KNOWN_PACK_NAMESPACE, McntDefs.KNOWN_PACK_ID, McntDefs.KNOWN_PACK_VERSION))
                : Optional.empty();
            PackLocationInfo loc = new PackLocationInfo(
                PACK_ID,
                Component.literal("Marrow Virtual Pack"),
                PackSource.BUILT_IN,
                known
            );
            Pack.ResourcesSupplier supplier = new Pack.ResourcesSupplier() {
                @Override
                public PackMetadataResources openMetadata(PackLocationInfo info) {
                    return new MarrowPackResources(info, vpack);
                }

                @Override
                public Stream<PackResources> openResources(PackLocationInfo info, Pack.Metadata meta) {
                    return Stream.of(new MarrowPackResources(info, vpack));
                }
            };
            PackSelectionConfig cfg = new PackSelectionConfig(true, Pack.Position.TOP, false);
            Pack pack = Pack.readMetaAndCreate(loc, supplier, type, cfg);
            if (pack != null) {
                consumer.accept(pack);
            }
        };
    }

    /** Appends Marrow's {@link RepositorySource} to a {@code PackRepository} constructor array. */
    public static Object[] wrapSources(Object[] sources, VirtualPackV2 vpack) {
        if (!(sources instanceof RepositorySource[] typed)) {
            return sources;
        }
        boolean isServer = false;
        for (RepositorySource s : typed) {
            if (s instanceof ServerPacksSource) {
                isServer = true;
                break;
            }
        }
        RepositorySource[] out = Arrays.copyOf(typed, typed.length + 1);
        out[typed.length] = repositorySource(vpack, isServer ? PackType.SERVER_DATA : PackType.CLIENT_RESOURCES);
        return out;
    }
}
