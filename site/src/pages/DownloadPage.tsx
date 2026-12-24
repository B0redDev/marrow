import { Fragment, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { LogoMark } from "../components/LogoMark";
import { PxArrowRight, PxChevronRight, PxDownload } from "../components/PixelIcons";
import { CopyButton } from "../components/Primitives";
import {
  LATEST_STABLE,
  MC_SUPPORT_ROWS,
  RELEASE_LIST,
  RELEASES_PAGE_URL,
  RUNTIME_JDK,
  RUNTIME_LTS_MC,
  RUNTIME_MC,
  VERSIONING_SPEC_URL,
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

const OS_OPTIONS: readonly { id: OsId; label: string; arch: string; shell: string }[] = [
  { id: "win", label: "Windows", arch: "Windows x64", shell: "PowerShell" },
  { id: "mac", label: "macOS", arch: "macOS arm64", shell: "Terminal" },
  { id: "linux", label: "Linux", arch: "Linux x64", shell: "Terminal" },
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

/** Renders inline `code` spans inside plain-text changelog highlights without raw HTML. */
function renderInlineCode(text: string): ReactNode {
  const parts = text.split(/(`[^`]+`)/g);
  return parts.map((part, i) => {
    if (part.length >= 2 && part.startsWith("`") && part.endsWith("`")) {
      return <code key={i}>{part.slice(1, -1)}</code>;
    }
    return <Fragment key={i}>{part}</Fragment>;
  });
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

  const osDownloads: readonly { id: OsId; label: string; href: string }[] = [
    { id: "win", label: "Windows x64", href: assets.win },
    { id: "mac", label: "macOS arm64", href: assets.mac },
    { id: "linux", label: "Linux x64", href: assets.linux },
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
        <span className="dl-rel-cell">{rel.mc}</span>
        <span className="dl-rel-cell dl-col-jdk">{rel.jdk}</span>
        <span className="dl-rel-cell dl-col-blood">{rel.blood}</span>
        <span className="dl-rel-cell dl-col-abi">v{rel.marrowAbi}</span>
        <span className="dl-rel-date">{rel.released || "Unscheduled"}</span>
        <span className="dl-rel-chev" aria-hidden="true">
          <PxChevronRight size={10} />
        </span>
      </button>

      {open && (
        <div id={panelId} className="dl-rel-body">
          <div className="dl-rel-downloads">
            <div className="dl-os-btns">
              {osDownloads.map((d) => {
                const primary = isLatest && d.id === os;
                return (
                  <a
                    key={d.id}
                    href={d.href}
                    className={primary ? "mc-btn mc-btn-sm mc-btn-primary" : "mc-btn mc-btn-sm"}
                    rel="noopener noreferrer"
                  >
                    <PxDownload size={12} />
                    <span>{d.label}</span>
                  </a>
                );
              })}
            </div>
            <div className="dl-extra-files" aria-label={`Additional ${rel.tag} files`}>
              <a href={assets.agentJar} rel="noopener noreferrer">marrow-agent-core.jar</a>
              <a href={assets.bridgeJar} rel="noopener noreferrer">marrow-bridge-core.jar</a>
              <a href={assets.sdkTgz} rel="noopener noreferrer">SDK (.tar.gz)</a>
              <a href={assets.sdkZip} rel="noopener noreferrer">SDK (.zip)</a>
              <a href={assets.releaseJson} rel="noopener noreferrer">release.json</a>
              <a href={assets.sums} rel="noopener noreferrer">SHA256SUMS</a>
            </div>
          </div>

          <div className="dl-pin-row">
            <span className="dl-pin-label">Pin</span>
            <code className="dl-pin-cmd">{pin}</code>
            <CopyButton text={pin} ariaLabel={`Copy pinned install command for ${rel.tag}`} iconOnly />
          </div>

          {rel.highlights.length > 0 && (
            <div className="dl-hl-block">
              <h3 className="dl-sub-label">Highlights</h3>
              <ul className="dl-highlights">
                {rel.highlights.map((h) => (
                  <li key={h.title}>
                    <strong>{h.title}:</strong> {renderInlineCode(h.body)}
                  </li>
                ))}
              </ul>
            </div>
          )}

          <div className="dl-rel-foot">
            <div className="dl-rel-meta">
              <span>Host {rel.host}</span>
              <span>JDK {rel.jdk}</span>
              <span>Blood {rel.blood}</span>
              <span>ABI v{rel.marrowAbi}</span>
              {rel.sdkSchemaHash && (
                <span className="dl-mono-meta" title="SDK schema hash">
                  SDK {rel.sdkSchemaHash}
                </span>
              )}
            </div>
            <div className="dl-rel-links">
              <Link href={rel.changelogHref} className="dl-more-link">
                <span>Release notes</span>
                <PxArrowRight size={10} />
              </Link>
              <a href={rel.url} target="_blank" rel="noopener noreferrer" className="dl-quiet-link">
                GitHub
              </a>
            </div>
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
  const osRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const agentRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  const mc = LATEST_STABLE?.mc ?? RUNTIME_MC;
  const activeOs = OS_OPTIONS.find((o) => o.id === os) ?? OS_OPTIONS[0];
  const cmd = useMemo(() => quickCmd(tab, os, agentSub, mc), [tab, os, agentSub, mc]);
  const cmdHtml = useMemo(() => {
    if (tab === "agent" && agentSub === "prompt") return null;
    if (tab === "agent" && agentSub === "mcp") return highlightCode(cmd, "json");
    return highlightCode(cmd, "shell");
  }, [tab, agentSub, cmd]);

  const codeLabel =
    tab === "agent"
      ? agentSub === "mcp"
        ? "mcp.json"
        : "Paste into your coding agent"
      : activeOs.shell;

  const qsLead =
    tab === "play"
      ? "Install the latest stable release and attach it to a vanilla PrismLauncher instance."
      : tab === "build"
        ? "Install the CLI and SDK, scaffold a mod, test in memory, and fuse a .clot pack."
        : agentSub === "mcp"
          ? "Connect a coding agent over stdio MCP to inspect UI trees, drive input, and take screenshots."
          : "Hand this prompt to your coding agent to install Marrow and load the SDK v3 guide.";

  const onTabKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, QUICK_TABS.length);
    if (next === null) return;
    e.preventDefault();
    setTab(QUICK_TABS[next].id);
    tabRefs.current[next]?.focus();
  };

  const onOsKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, OS_OPTIONS.length);
    if (next === null) return;
    e.preventDefault();
    setOs(OS_OPTIONS[next].id);
    osRefs.current[next]?.focus();
  };

  const onAgentKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, AGENT_OPTIONS.length);
    if (next === null) return;
    e.preventDefault();
    setAgentSub(AGENT_OPTIONS[next].id);
    agentRefs.current[next]?.focus();
  };

  return (
    <div className="cat-shell">
      <div className="wrap cat-page dl-page">
        <div className="cat-head">
          <div>
            <h1 className="cat-title">Download</h1>
            <p className="cat-sub">
              {LATEST_STABLE
                ? `Latest stable ${LATEST_STABLE.tag} · Minecraft ${LATEST_STABLE.mc} · JDK ${LATEST_STABLE.jdk}`
                : `Minecraft ${RUNTIME_MC} · JDK ${RUNTIME_JDK}`}
            </p>
          </div>
          <Link href="/docs/changelog/" className="mc-btn mc-btn-sm">
            Changelog
          </Link>
        </div>

        {/* 1. Launcher (placeholder until standalone Blood launcher ships) */}
        <section className="mc-panel dl-launcher" aria-labelledby={`${uid}-launcher-h`}>
          <div className="mc-well dl-launcher-slot" aria-hidden="true">
            <LogoMark size={32} />
          </div>
          <div className="dl-launcher-copy">
            <h2 id={`${uid}-launcher-h`} className="dl-launcher-title">
              Marrow Launcher
            </h2>
            <p className="dl-launcher-desc">
              One-click installs for mods, packs, and shaders with pinned versions per instance. Use the CLI with
              PrismLauncher until it ships.
            </p>
            <div className="dl-launcher-meta">
              <span>Windows</span>
              <span className="dl-sep" aria-hidden="true" />
              <span>macOS</span>
              <span className="dl-sep" aria-hidden="true" />
              <span>Linux</span>
              <span className="dl-sep" aria-hidden="true" />
              <span>Built in Blood</span>
            </div>
          </div>
          <div className="dl-launcher-cta">
            <button type="button" className="mc-btn" disabled>
              Coming soon
            </button>
          </div>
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
            <div className="dl-qs-bar">
              <p className="dl-qs-lead">{qsLead}</p>
              {tab === "agent" ? (
                <div className="dl-seg" role="tablist" aria-label="Agent format">
                  {AGENT_OPTIONS.map((opt, idx) => {
                    const selected = agentSub === opt.id;
                    return (
                      <button
                        key={opt.id}
                        ref={(el) => {
                          agentRefs.current[idx] = el;
                        }}
                        type="button"
                        role="tab"
                        className="dl-seg-btn"
                        tabIndex={selected ? 0 : -1}
                        aria-selected={selected}
                        data-active={selected || undefined}
                        onClick={() => setAgentSub(opt.id)}
                        onKeyDown={(e) => onAgentKey(e, idx)}
                      >
                        {opt.label}
                      </button>
                    );
                  })}
                </div>
              ) : (
                <div className="dl-seg" role="tablist" aria-label="Operating system">
                  {OS_OPTIONS.map((opt, idx) => {
                    const selected = os === opt.id;
                    return (
                      <button
                        key={opt.id}
                        ref={(el) => {
                          osRefs.current[idx] = el;
                        }}
                        type="button"
                        role="tab"
                        className="dl-seg-btn"
                        tabIndex={selected ? 0 : -1}
                        aria-selected={selected}
                        data-active={selected || undefined}
                        onClick={() => setOs(opt.id)}
                        onKeyDown={(e) => onOsKey(e, idx)}
                      >
                        {opt.label}
                      </button>
                    );
                  })}
                </div>
              )}
            </div>

            <div className="mc-well dl-code">
              <div className="dl-code-bar">
                <span className="dl-code-label">{codeLabel}</span>
                <CopyButton text={cmd} ariaLabel={`Copy ${codeLabel}`} />
              </div>
              <pre className={cmdHtml === null ? "dl-code-pre is-wrap" : "dl-code-pre"}>
                {cmdHtml === null ? <code>{cmd}</code> : <code dangerouslySetInnerHTML={{ __html: cmdHtml }} />}
              </pre>
            </div>

            <div className="dl-qs-foot">
              {tab === "play" && (
                <>
                  <span className="dl-qs-note">
                    SHA-256 verified. Needs JDK {RUNTIME_JDK} and PrismLauncher. Installs into{" "}
                    <code>runtimes/&lt;version&gt;/</code> so older instances never break.
                  </span>
                  <Link href="/docs/quickstart/" className="dl-more-link">
                    <span>Quickstart</span>
                    <PxArrowRight size={10} />
                  </Link>
                </>
              )}
              {tab === "build" && (
                <>
                  <span className="dl-qs-note">
                    Needs JDK {RUNTIME_JDK}, Blood, and git. Set <code>MARROW_CHANNEL=nightly</code> to build{" "}
                    <code>main</code> from source.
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
                    <span>Context files:</span>
                    <a href="/llms.txt">llms.txt</a>
                    <span className="dl-sep" aria-hidden="true" />
                    <a href="/docs/llms-full.txt">llms-full.txt</a>
                    <span className="dl-sep" aria-hidden="true" />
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

        {/* 3. Releases & release notes */}
        <section className="dl-sec" id="versions" aria-labelledby={`${uid}-rel-h`}>
          <div className="dl-sec-head">
            <div className="dl-sec-title-row">
              <h2 id={`${uid}-rel-h`} className="dl-sec-title">
                Releases
              </h2>
              <Link href="/docs/changelog/" className="dl-more-link">
                <span>Full changelog</span>
                <PxArrowRight size={10} />
              </Link>
            </div>
            <p className="dl-sec-sub">
              Direct archives hold the CLI and native runtime. The installer above also fetches the host JARs and SDK.
            </p>
          </div>

          <div className="mc-panel dl-table-panel">
            <div className="mc-well dl-rel-well">
              {RELEASE_LIST.length === 0 ? (
                <div className="dl-empty">
                  <span>No published releases listed yet.</span>
                  <a href={RELEASES_PAGE_URL} target="_blank" rel="noopener noreferrer" className="dl-more-link">
                    <span>View on GitHub</span>
                    <PxArrowRight size={10} />
                  </a>
                </div>
              ) : (
                <>
                  <div className="dl-rel-cols" aria-hidden="true">
                    <span>Version</span>
                    <span>Minecraft</span>
                    <span className="dl-col-jdk">JDK</span>
                    <span className="dl-col-blood">Blood</span>
                    <span className="dl-col-abi">ABI</span>
                    <span className="dl-rel-date">Released</span>
                    <span />
                  </div>
                  {RELEASE_LIST.map((rel) => (
                    <ReleaseRow
                      key={rel.tag}
                      rel={rel}
                      isLatest={LATEST_STABLE?.tag === rel.tag}
                      open={openTag === rel.tag}
                      onToggle={() => setOpenTag((cur) => (cur === rel.tag ? null : rel.tag))}
                      os={os}
                    />
                  ))}
                </>
              )}
            </div>
          </div>
        </section>

        {/* 4. Minecraft compatibility matrix */}
        <section className="dl-sec" id="compatibility" aria-labelledby={`${uid}-mc-h`}>
          <div className="dl-sec-head">
            <div className="dl-sec-title-row">
              <h2 id={`${uid}-mc-h`} className="dl-sec-title">
                Minecraft support
              </h2>
              <a href={VERSIONING_SPEC_URL} target="_blank" rel="noopener noreferrer" className="dl-more-link">
                <span>Versioning policy</span>
                <PxArrowRight size={10} />
              </a>
            </div>
            <p className="dl-sec-sub">
              {RUNTIME_LTS_MC
                ? "Marrow tracks the latest stable drop plus one LTS drop for fixes. Instances stay pinned until you update."
                : "Marrow tracks the latest stable drop plus one LTS drop for fixes (first LTS starts at 27.1). Instances stay pinned until you update."}
            </p>
          </div>

          <div className="mc-panel dl-table-panel">
            <div className="mc-well dl-compat-well">
              <table className="dl-table">
                <thead>
                  <tr>
                    <th scope="col">Minecraft</th>
                    <th scope="col">Track</th>
                    <th scope="col">Marrow</th>
                    <th scope="col">Java</th>
                    <th scope="col">Status</th>
                  </tr>
                </thead>
                <tbody>
                  {MC_SUPPORT_ROWS.map((row) => (
                    <tr key={row.mc} data-archived={row.track === "Archived" || undefined}>
                      <td className="dl-td-mc">{row.mc}</td>
                      <td>
                        <span className="dl-track">
                          <span
                            className="mc-dot"
                            data-tone={row.tone === "ok" ? undefined : row.tone}
                            aria-hidden="true"
                          />
                          <span>{row.track}</span>
                        </span>
                      </td>
                      <td className="dl-td-num">{row.marrow}</td>
                      <td className="dl-td-num">{row.java}</td>
                      <td className="dl-td-note">
                        {row.note}
                        {row.href && row.linkLabel && (
                          <>
                            {" "}
                            <a href={row.href} target="_blank" rel="noopener noreferrer">
                              {row.linkLabel}
                            </a>
                          </>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}
