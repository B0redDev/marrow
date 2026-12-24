import { REGISTRY_RUNTIME, RELEASE_HIGHLIGHTS } from "../generated/registry";
import { CATALOG_MC_VERSION } from "./catalogSeed";

export interface ReleaseHighlight {
  readonly title: string;
  readonly body: string;
}

export interface RuntimeRelease {
  readonly tag: string;
  readonly version: string;
  readonly channel: "stable" | "beta" | "nightly" | string;
  readonly mc: string;
  readonly host: string;
  readonly blood: string;
  readonly jdk: number;
  readonly marrowAbi: number;
  readonly sdkSchemaHash: string;
  readonly released: string;
  readonly url: string;
  readonly changelogHref: string;
  readonly highlights: readonly ReleaseHighlight[];
}

export interface ReleaseAssets {
  readonly win: string;
  readonly mac: string;
  readonly linux: string;
  readonly agentJar: string;
  readonly bridgeJar: string;
  readonly sdkTgz: string;
  readonly sdkZip: string;
  readonly releaseJson: string;
  readonly sums: string;
}

export interface McSupportRow {
  readonly mc: string;
  readonly track: "Latest" | "LTS" | "Archived";
  readonly tone: "ok" | "warn" | "muted";
  readonly marrow: string;
  readonly java: string;
  readonly note: string;
  readonly href?: string;
  readonly linkLabel?: string;
}

const ARCHIVE_BRANCH_URL = "https://github.com/MarrowMC/marrow/tree/archive/legacy-multi-version";
export const VERSIONING_SPEC_URL = "https://github.com/MarrowMC/marrow/blob/main/site/docs/specs/VERSIONING.md";
export const RELEASES_PAGE_URL = "https://github.com/MarrowMC/marrow/releases";

function parseSemverKey(v: string): [number, number, number, number, string] {
  const clean = v.replace(/^v/, "");
  const [core, pre = ""] = clean.split("-", 2);
  const parts = core.split(".").map((n) => Number.parseInt(n, 10) || 0);
  // Stable releases sort ahead of prereleases with the same major.minor.patch.
  return [parts[0] ?? 0, parts[1] ?? 0, parts[2] ?? 0, pre ? 0 : 1, pre];
}

function compareSemverDesc(a: string, b: string): number {
  const ka = parseSemverKey(a);
  const kb = parseSemverKey(b);
  for (let i = 0; i < 4; i++) {
    if (ka[i] !== kb[i]) return (kb[i] as number) - (ka[i] as number);
  }
  return kb[4].localeCompare(ka[4], "en", { numeric: true });
}

const rawRuntime = REGISTRY_RUNTIME as unknown as {
  mc?: string;
  lwjgl?: string;
  jdk?: number;
  blood?: string;
  marrow_abi?: number;
  sdk_schema_hash?: string;
  latest?: { stable?: string | null };
  tracks?: { latest?: string | null; lts?: string | null };
  releases?: readonly Record<string, unknown>[];
};

const rawHighlights = RELEASE_HIGHLIGHTS as unknown as Record<
  string,
  { date?: string; anchor?: string; highlights?: readonly ReleaseHighlight[] } | undefined
>;

export const RUNTIME_MC = rawRuntime.tracks?.latest || rawRuntime.mc || CATALOG_MC_VERSION;
export const RUNTIME_LTS_MC = rawRuntime.tracks?.lts || null;
export const RUNTIME_JDK = typeof rawRuntime.jdk === "number" ? rawRuntime.jdk : 25;
export const RUNTIME_LWJGL = rawRuntime.lwjgl || "3.4.3-mojang";
export const RUNTIME_BLOOD = rawRuntime.blood || "0.0.19";

export const RELEASE_LIST: readonly RuntimeRelease[] = (rawRuntime.releases ?? [])
  .filter((r) => typeof r?.tag === "string" && typeof r?.version === "string")
  .map((r) => {
    const tag = String(r.tag);
    const version = String(r.version);
    const released = typeof r.released === "string" ? r.released : "";
    const hl = rawHighlights[tag];
    const fallbackAnchor = released
      ? `${released}-${tag}`.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "")
      : "";
    const anchor = hl?.anchor || fallbackAnchor;
    return {
      tag,
      version,
      channel: typeof r.channel === "string" ? r.channel : version.includes("-") ? "beta" : "stable",
      mc: typeof r.mc === "string" ? r.mc : RUNTIME_MC,
      host: typeof r.host === "string" ? r.host : `${RUNTIME_MC}+1`,
      blood: typeof r.blood === "string" ? r.blood : RUNTIME_BLOOD,
      jdk: typeof r.jdk === "number" ? r.jdk : RUNTIME_JDK,
      marrowAbi: typeof r.marrow_abi === "number" ? r.marrow_abi : (rawRuntime.marrow_abi ?? 3),
      sdkSchemaHash: typeof r.sdk_schema_hash === "string" ? r.sdk_schema_hash : (rawRuntime.sdk_schema_hash ?? ""),
      released,
      url: typeof r.url === "string" ? r.url : `${RELEASES_PAGE_URL}/tag/${encodeURIComponent(tag)}`,
      changelogHref: anchor ? `/docs/changelog/#${anchor}` : "/docs/changelog/",
      highlights: hl?.highlights ?? [],
    };
  })
  .sort((a, b) => compareSemverDesc(a.version, b.version));

const pinnedStable = rawRuntime.latest?.stable;
export const LATEST_STABLE: RuntimeRelease | null =
  (pinnedStable ? RELEASE_LIST.find((r) => r.version === pinnedStable || r.tag === pinnedStable) : undefined) ??
  RELEASE_LIST.find((r) => r.channel === "stable") ??
  RELEASE_LIST[0] ??
  null;

export function releaseAssets(tag: string): ReleaseAssets {
  const base = `${RELEASES_PAGE_URL}/download/${encodeURIComponent(tag)}`;
  return {
    win: `${base}/marrow-${tag}-windows-x86_64.zip`,
    mac: `${base}/marrow-${tag}-macos-arm64.tar.gz`,
    linux: `${base}/marrow-${tag}-linux-x86_64.tar.gz`,
    agentJar: `${base}/marrow-agent-core.jar`,
    bridgeJar: `${base}/marrow-bridge-core.jar`,
    sdkTgz: `${base}/marrow-sdk-${tag}.tar.gz`,
    sdkZip: `${base}/marrow-sdk-${tag}.zip`,
    releaseJson: `${base}/release.json`,
    sums: `${base}/SHA256SUMS`,
  };
}

export const MC_SUPPORT_ROWS: readonly McSupportRow[] = [
  {
    mc: RUNTIME_MC,
    track: "Latest",
    tone: "ok",
    marrow: LATEST_STABLE ? `${LATEST_STABLE.tag} (0.3.x)` : "0.3.x",
    java: `JDK ${RUNTIME_JDK}`,
    note: `Active, all new features. LWJGL ${RUNTIME_LWJGL}.`,
  },
  ...(RUNTIME_LTS_MC
    ? [
        {
          mc: RUNTIME_LTS_MC,
          track: "LTS" as const,
          tone: "warn" as const,
          marrow: "LTS branch",
          java: `JDK ${RUNTIME_JDK}`,
          note: "Crash, dupe, and security fixes only.",
        },
      ]
    : []),
  {
    mc: "26.1.2",
    track: "Archived",
    tone: "muted",
    marrow: "Pre-v3",
    java: "JDK 25",
    note: "Frozen on",
    href: ARCHIVE_BRANCH_URL,
    linkLabel: "archive/legacy-multi-version",
  },
  {
    mc: "1.21.1",
    track: "Archived",
    tone: "muted",
    marrow: "Pre-v3",
    java: "JDK 21",
    note: "Frozen on",
    href: ARCHIVE_BRANCH_URL,
    linkLabel: "archive/legacy-multi-version",
  },
  {
    mc: "1.7.10",
    track: "Archived",
    tone: "muted",
    marrow: "Pre-v3",
    java: "Java 8",
    note: "Frozen on",
    href: ARCHIVE_BRANCH_URL,
    linkLabel: "archive/legacy-multi-version",
  },
];
