import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { LogoMark } from "../components/LogoMark";
import { PxArrowRight, PxChevronRight, PxDownload } from "../components/PixelIcons";
import { CopyButton } from "../components/Primitives";
import {
  LATEST_STABLE,
  MC_SUPPORT_ROWS,
  RELEASE_LIST,
  RELEASES_PAGE_URL,
  RUNTIME_JDK,
  RUNTIME_MC,
  VERSIONING_SPEC_URL,
  formatReleaseDate,
  releaseAssets,
  type RuntimeRelease,
} from "../data/releaseData";
import type { OsId } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { Link } from "../lib/router";

type QuickTab = "play" | "build" | "agent";
type AgentSub = "prompt" | "mcp";

const QUICK_TABS: readonly { id: QuickTab; label: string }[] = [
  { id: "play", label: "Play" },
  { id: "build", label: "Build" },
  { id: "agent", label: "Agent" },
];

const OS_OPTIONS: readonly { id: OsId; label: string }[] = [
  { id: "win", label: "Windows" },
  { id: "mac", label: "macOS" },
  { id: "linux", label: "Linux" },
];

const AGENT_OPTIONS: readonly { id: AgentSub; label: string }[] = [
  { id: "prompt", label: "Prompt" },
  { id: "mcp", label: "MCP" },
];

function bootstrapCmd(os: OsId): string {
  return os === "win"
    ? "irm https://marrowmc.com/install.ps1 | iex"
    : "curl -fsSL https://marrowmc.com/install.sh | sh";
}

function pinnedCmd(os: OsId, tag: string): string {
  return os === "win"
    ? `$env:MARROW_VERSION="${tag}"; irm https://marrowmc.com/install.ps1 | iex`
    : `curl -fsSL https://marrowmc.com/install.sh | MARROW_VERSION=${tag} sh`;
}

function quickCmd(tab: QuickTab, os: OsId, agentSub: AgentSub, mc: string): string {
  if (tab === "play") {
    return `${bootstrapCmd(os)}\nmarrow install --prism <instance-dir> --mc ${mc}`;
  }
  if (tab === "build") {
    return `${bootstrapCmd(os)}\nmarrow new my-mod\nmarrow test my-mod\nmarrow fuse --compile my-mod -o pack.clot --mc ${mc}`;
  }
  if (agentSub === "mcp") {
    return [
      "{",
      '  "mcpServers": {',
      '    "marrow": {',
      '      "command": "marrow",',
      '      "args": ["mcp", "--game-dir", "/path/to/minecraft"]',
      "    }",
      "  }",
      "}",
    ].join("\n");
  }
  return `Read https://marrowmc.com/llms.txt, install the latest stable Marrow release, and run \`marrow doctor\` and \`marrow skill\`. Target Minecraft ${mc} (JDK ${RUNTIME_JDK}) and SDK v3.`;
}

function moveIdx(key: string, idx: number, len: number): number | null {
  if (key === "ArrowRight") return (idx + 1) % len;
  if (key === "ArrowLeft") return (idx - 1 + len) % len;
  if (key === "Home") return 0;
  if (key === "End") return len - 1;
  return null;
}

function ReleaseRow({
  rel,
  isLatest,
  open,
  onToggle,
  os,
}: {
  rel: RuntimeRelease;
  isLatest: boolean;
  open: boolean;
  onToggle: () => void;
  os: OsId;
}) {
  const panelId = `release-${rel.tag.replace(/[^a-zA-Z0-9_-]/g, "-")}`;
  const assets = useMemo(() => releaseAssets(rel.tag), [rel.tag]);
  const pin = pinnedCmd(os, rel.tag);
  const isStable = rel.channel === "stable";
  const sdkHref = os === "win" ? assets.sdkZip : assets.sdkTgz;

  const osDownloads: readonly { id: OsId; label: string; title: string; href: string }[] = [
    { id: "win", label: "Windows", title: `Download ${rel.tag} for Windows x64 (.zip)`, href: assets.win },
    { id: "mac", label: "macOS", title: `Download ${rel.tag} for macOS arm64 (.tar.gz)`, href: assets.mac },
    { id: "linux", label: "Linux", title: `Download ${rel.tag} for Linux x64 (.tar.gz)`, href: assets.linux },
  ];

  return (
    <div className="dl-rel-item" data-open={open || undefined}>
      <button
        type="button"
        className="dl-rel-row"
        aria-expanded={open}
        aria-controls={panelId}
        onClick={onToggle}
      >
        <span className="dl-rel-ver">
          <span className="mc-dot" data-tone={isStable ? undefined : "warn"} aria-hidden="true" />
          <span className="dl-rel-tag">{rel.tag}</span>
          {isLatest ? (
            <span className="dl-badge" data-tone="ok">Latest</span>
          ) : !isStable ? (
            <span className="dl-badge" data-tone="warn">{rel.channel}</span>
          ) : null}
        </span>
        <span className="dl-rel-mc">MC {rel.mc}</span>
        <span className="dl-rel-date">{formatReleaseDate(rel.released)}</span>
        <span className="dl-rel-chev" aria-hidden="true">
          <PxChevronRight size={10} />
        </span>
      </button>

      {open && (
        <div id={panelId} className="dl-rel-body">
          <div className="dl-rel-actions">
            <div className="dl-os-btns">
              {osDownloads.map((d) => {
                const primary = isLatest && d.id === os;
                return (
                  <a
                    key={d.id}
                    href={d.href}
                    title={d.title}
                    className={primary ? "mc-btn mc-btn-sm mc-btn-primary" : "mc-btn mc-btn-sm"}
                    rel="noopener noreferrer"
                  >
                    <PxDownload size={12} />
                    <span>{d.label}</span>
                  </a>
                );
              })}
            </div>
            <Link href={rel.changelogHref} className="dl-more-link">
              <span>Release notes</span>
              <PxArrowRight size={10} />
            </Link>
          </div>

          <div className="dl-pin-row">
            <code className="dl-pin-cmd">{pin}</code>
            <CopyButton text={pin} ariaLabel={`Copy pinned install command for ${rel.tag}`} iconOnly />
          </div>

          <div className="dl-rel-foot">
            <div className="dl-extra-files" aria-label={`More ${rel.tag} files`}>
              <a href={assets.agentJar} rel="noopener noreferrer">Agent JAR</a>
              <a href={assets.bridgeJar} rel="noopener noreferrer">Bridge JAR</a>
              <a href={sdkHref} rel="noopener noreferrer">SDK</a>
              <a href={assets.sums} rel="noopener noreferrer">SHA256SUMS</a>
              <a href={rel.url} target="_blank" rel="noopener noreferrer">GitHub</a>
            </div>
            <span className="dl-rel-meta">
              JDK {rel.jdk} · Blood {rel.blood} · ABI v{rel.marrowAbi}
            </span>
          </div>
        </div>
      )}
    </div>
  );
}

export function DownloadPage() {
  const uid = useId();
  const [tab, setTab] = useState<QuickTab>("play");
  const [os, setOs] = useState<OsId>("win");
  const [agentSub, setAgentSub] = useState<AgentSub>("prompt");
  const [openTag, setOpenTag] = useState<string | null>(LATEST_STABLE?.tag ?? null);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const subRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  const mc = LATEST_STABLE?.mc ?? RUNTIME_MC;
  const cmd = useMemo(() => quickCmd(tab, os, agentSub, mc), [tab, os, agentSub, mc]);
  const cmdHtml = useMemo(() => {
    if (tab === "agent" && agentSub === "prompt") return null;
    if (tab === "agent" && agentSub === "mcp") return highlightCode(cmd, "json");
    return highlightCode(cmd, "shell");
  }, [tab, agentSub, cmd]);

  const onTabKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, QUICK_TABS.length);
    if (next === null) return;
    e.preventDefault();
    setTab(QUICK_TABS[next].id);
    tabRefs.current[next]?.focus();
  };

  const subItems = tab === "agent" ? AGENT_OPTIONS : OS_OPTIONS;
  const onSubKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, subItems.length);
    if (next === null) return;
    e.preventDefault();
    if (tab === "agent") setAgentSub(AGENT_OPTIONS[next].id);
    else setOs(OS_OPTIONS[next].id);
    subRefs.current[next]?.focus();
  };

  return (
    <div className="cat-shell">
      <div className="cat-page dl-page">
        <header className="cat-head dl-head">
          <div>
            <h1 className="cat-title">Download</h1>
            <p className="cat-sub">
              {LATEST_STABLE
                ? `${LATEST_STABLE.tag} · Minecraft ${LATEST_STABLE.mc}`
                : `Minecraft ${RUNTIME_MC}`}
            </p>
          </div>
          <Link href="/changelog/" className="mc-btn mc-btn-sm">
            Changelog
          </Link>
        </header>

        {/* 1. Launcher (coming soon) */}
        <section className="mc-panel dl-launcher" aria-labelledby={`${uid}-launcher-h`}>
          <div className="mc-well dl-launcher-slot" aria-hidden="true">
            <LogoMark size={26} />
          </div>
          <div className="dl-launcher-copy">
            <h2 id={`${uid}-launcher-h`} className="dl-launcher-title">
              Marrow Launcher
            </h2>
            <p className="dl-launcher-desc">Desktop app for mods, packs, and shaders.</p>
          </div>
          <button type="button" className="mc-btn mc-btn-sm dl-launcher-btn" disabled>
            Coming soon
          </button>
        </section>

        {/* 2. CLI & Agent quickstart */}
        <section className="dl-sec" id="quickstart" aria-label="CLI and agent quickstart">
          <div className="mc-tabs" role="tablist" aria-label="Setup mode">
            {QUICK_TABS.map((t, idx) => {
              const selected = tab === t.id;
              return (
                <button
                  key={t.id}
                  ref={(el) => {
                    tabRefs.current[idx] = el;
                  }}
                  id={`${uid}-tab-${t.id}`}
                  type="button"
                  role="tab"
                  className="mc-tab"
                  tabIndex={selected ? 0 : -1}
                  aria-selected={selected}
                  aria-controls={`${uid}-qs-panel`}
                  data-active={selected || undefined}
                  onClick={() => setTab(t.id)}
                  onKeyDown={(e) => onTabKey(e, idx)}
                >
                  {t.label}
                </button>
              );
            })}
          </div>

          <div
            id={`${uid}-qs-panel`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-${tab}`}
            className="mc-panel dl-qs-panel"
          >
            <div className="mc-well dl-code">
              <div className="dl-code-bar">
                <div
                  className="dl-inline-tabs"
                  role="tablist"
                  aria-label={tab === "agent" ? "Agent format" : "Operating system"}
                >
                  {subItems.map((opt, idx) => {
                    const selected = tab === "agent" ? agentSub === opt.id : os === opt.id;
                    return (
                      <button
                        key={opt.id}
                        ref={(el) => {
                          subRefs.current[idx] = el;
                        }}
                        type="button"
                        role="tab"
                        className="dl-inline-tab"
                        tabIndex={selected ? 0 : -1}
                        aria-selected={selected}
                        data-active={selected || undefined}
                        onClick={() => {
                          if (tab === "agent") setAgentSub(opt.id as AgentSub);
                          else setOs(opt.id as OsId);
                        }}
                        onKeyDown={(e) => onSubKey(e, idx)}
                      >
                        {opt.label}
                      </button>
                    );
                  })}
                </div>
                <CopyButton text={cmd} ariaLabel="Copy snippet" />
              </div>
              <pre className={cmdHtml === null ? "dl-code-pre is-wrap" : "dl-code-pre"}>
                {cmdHtml === null ? <code>{cmd}</code> : <code dangerouslySetInnerHTML={{ __html: cmdHtml }} />}
              </pre>
            </div>

            <div className="dl-qs-foot">
              {tab === "play" && (
                <>
                  <span className="dl-qs-note">Requires JDK {RUNTIME_JDK} and PrismLauncher.</span>
                  <Link href="/docs/quickstart/" className="dl-more-link">
                    <span>Quickstart</span>
                    <PxArrowRight size={10} />
                  </Link>
                </>
              )}
              {tab === "build" && (
                <>
                  <span className="dl-qs-note">
                    Requires JDK {RUNTIME_JDK}, Blood, and git. Nightly: <code>MARROW_CHANNEL=nightly</code>.
                  </span>
                  <Link href="/docs/first-mod/" className="dl-more-link">
                    <span>First mod</span>
                    <PxArrowRight size={10} />
                  </Link>
                </>
              )}
              {tab === "agent" && (
                <>
                  <span className="dl-qs-note dl-qs-inline-links">
                    <a href="/llms.txt">llms.txt</a>
                    <a href="/docs/llms-full.txt">llms-full.txt</a>
                    <a href="/registry/v1/runtime.json">runtime.json</a>
                  </span>
                  <Link href="/docs/agents/" className="dl-more-link">
                    <span>Agent guide</span>
                    <PxArrowRight size={10} />
                  </Link>
                </>
              )}
            </div>
          </div>
        </section>

        {/* 3. Versions */}
        <section className="dl-sec" id="versions" aria-labelledby={`${uid}-rel-h`}>
          <div className="dl-sec-title-row">
            <h2 id={`${uid}-rel-h`} className="dl-sec-title">
              Versions
            </h2>
            <Link href="/changelog/" className="dl-more-link">
              <span>All release notes</span>
              <PxArrowRight size={10} />
            </Link>
          </div>

          <div className="mc-panel dl-table-panel">
            <div className="mc-well">
              {RELEASE_LIST.length === 0 ? (
                <div className="dl-empty">
                  <span>No published releases yet.</span>
                  <a href={RELEASES_PAGE_URL} target="_blank" rel="noopener noreferrer" className="dl-more-link">
                    <span>GitHub</span>
                    <PxArrowRight size={10} />
                  </a>
                </div>
              ) : (
                RELEASE_LIST.map((rel) => (
                  <ReleaseRow
                    key={rel.tag}
                    rel={rel}
                    isLatest={LATEST_STABLE?.tag === rel.tag}
                    open={openTag === rel.tag}
                    onToggle={() => setOpenTag((cur) => (cur === rel.tag ? null : rel.tag))}
                    os={os}
                  />
                ))
              )}
            </div>
          </div>
        </section>

        {/* 4. Minecraft support */}
        <section className="dl-sec" id="compatibility" aria-labelledby={`${uid}-mc-h`}>
          <div className="dl-sec-title-row">
            <h2 id={`${uid}-mc-h`} className="dl-sec-title">
              Minecraft support
            </h2>
            <a href={VERSIONING_SPEC_URL} target="_blank" rel="noopener noreferrer" className="dl-more-link">
              <span>Versioning</span>
              <PxArrowRight size={10} />
            </a>
          </div>

          <div className="mc-panel dl-table-panel">
            <div className="mc-well">
              {MC_SUPPORT_ROWS.map((row) => (
                <div
                  key={row.mc}
                  className="dl-mc-row"
                  data-archived={row.track === "Archived" || undefined}
                >
                  <span className="dl-mc-ver">{row.mc}</span>
                  <span className="dl-track">
                    <span
                      className="mc-dot"
                      data-tone={row.tone === "ok" ? undefined : row.tone}
                      aria-hidden="true"
                    />
                    <span>{row.track}</span>
                  </span>
                  <span className="dl-mc-meta">{row.meta}</span>
                  <span className="dl-mc-end">
                    {row.href ? (
                      <a href={row.href} target="_blank" rel="noopener noreferrer" className="dl-more-link">
                        <span>{row.endLabel}</span>
                        <PxArrowRight size={10} />
                      </a>
                    ) : (
                      row.endLabel
                    )}
                  </span>
                </div>
              ))}
            </div>
          </div>
          <p className="dl-footnote">
            Tracks the latest Minecraft drop plus one LTS for fixes. Instances stay pinned until you update.
          </p>
        </section>
      </div>
    </div>
  );
}
