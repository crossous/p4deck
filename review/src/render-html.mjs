// @ts-check
// Renders a review as one self-contained HTML file (no external requests).
import { escapeHtml as e, markdownToHtml } from "./markdown.mjs";
import { readFileSync } from "node:fs";
import { entries, hits, ideLink, mechanicalHits, target } from "./model.mjs";
import { numberLines } from "./udiff.mjs";
import { VIEWS, demoData, figuresByPlace, sanitizeSvg, sceneData } from "./figures.mjs";

const VIEWER = readFileSync(new URL("./assets/figure-runtime.js", import.meta.url), "utf8");
const VIEW_LABEL = { demo: "Demo", scene: "3D", html: "Interactive", svg: "Diagram", mermaid: "Mermaid source" };
/** JSON that is safe inside a <script> element. */
const scriptJson = (value) => JSON.stringify(value).replace(/</g, "\\u003c");

const DARK = "--bg:#0d1117;--fg:#e6edf3;--muted:#8d96a0;--line:#30363d;--panel:#161b22;--add:#12261e;--del:#25171c;--addn:#1f4429;--deln:#4c1e24;--mark:#3d3416;--accent:#4493f8";
const CSS = `:root{--bg:#fff;--fg:#1f2328;--muted:#656d76;--line:#d0d7de;--panel:#f6f8fa;--add:#e6ffec;--del:#ffebe9;--addn:#ccffd8;--deln:#ffd7d5;--mark:#fff8c5;--accent:#0969da}
@media (prefers-color-scheme:dark){:root:not(.light){${DARK}}}
:root.dark{${DARK}}
*{box-sizing:border-box}a{color:var(--accent)}body{margin:0;font:14px/1.5 -apple-system,"Segoe UI",system-ui,sans-serif;background:var(--bg);color:var(--fg)}
header{padding:16px 24px;border-bottom:1px solid var(--line)}header h1{margin:0 0 4px;font-size:20px}
.meta{color:var(--muted)}.layout{display:grid;grid-template-columns:280px 1fr}
nav{position:sticky;top:0;height:100vh;overflow:auto;padding:12px;border-right:1px solid var(--line);background:var(--panel)}
.nav-group{display:block;margin:12px 0 4px;font-weight:600;color:var(--fg);text-decoration:none}
.nav-item{display:block;padding:2px 6px;color:var(--muted);text-decoration:none;border-radius:4px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.nav-item:hover{background:var(--line);color:var(--fg)}main{padding:0 24px 48px;min-width:0}
h2{margin:28px 0 8px;padding-bottom:4px;border-bottom:1px solid var(--line);font-size:17px}
.card{border:1px solid var(--line);border-radius:8px;padding:12px 16px;margin:12px 0}.card h3{margin:0 0 6px;font-size:15px}
.tag{display:inline-block;font-size:11px;font-weight:600;padding:1px 7px;border-radius:10px;margin-right:6px;vertical-align:1px;border:1px solid var(--line);color:var(--muted)}
.sev-blocker,.imp-critical{background:#cf222e;color:#fff;border-color:#cf222e}.sev-major,.imp-important{background:#bc4c00;color:#fff;border-color:#bc4c00}
.sev-minor{background:#9a6700;color:#fff;border-color:#9a6700}.sev-question{background:#8250df;color:#fff;border-color:#8250df}.warn{color:#bc4c00}
.dot{display:inline-block;width:8px;height:8px;border-radius:4px;margin-right:6px;background:var(--muted)}.dot.sev-blocker{background:#cf222e}.dot.sev-major{background:#bc4c00}.dot.sev-minor{background:#9a6700}.dot.sev-question{background:#8250df}
.intent{color:var(--muted)}.body p{margin:4px 0}code{font:12px ui-monospace,Consolas,monospace;background:var(--panel);padding:1px 4px;border-radius:4px}
pre{tab-size:4;background:var(--panel);padding:8px;border-radius:6px;overflow:auto}
.hunk{border:1px solid var(--line);border-radius:6px;margin:10px 0;overflow:hidden}.hunk.done{opacity:.55}
.hunk-head{display:flex;gap:10px;align-items:center;padding:4px 8px;background:var(--panel);border-bottom:1px solid var(--line);font-size:12px}
.hunk-head .path{font-family:ui-monospace,Consolas,monospace}.hunk-head .range{color:var(--muted);font-family:ui-monospace,Consolas,monospace}
.open{margin-left:auto;color:var(--accent);text-decoration:none}.path{color:var(--muted)}
table{border-collapse:collapse;width:100%;font:12px/1.45 ui-monospace,Consolas,monospace}td{padding:0 6px;white-space:pre-wrap;overflow-wrap:anywhere;vertical-align:top;tab-size:4}
td.n{width:1%;white-space:nowrap;color:var(--muted);text-align:right;user-select:none}td.s{width:1%;white-space:nowrap;user-select:none}
tr.add td{background:var(--add)}tr.add td.n{background:var(--addn)}tr.del td{background:var(--del)}tr.del td.n{background:var(--deln)}tr.mark td.c{box-shadow:inset 3px 0 0 #d4a72c;background:var(--mark)}
#progress{font-weight:600}
.fig{margin:14px 0;border:1px solid var(--line);border-radius:8px;overflow:hidden}
.fig figcaption{display:flex;align-items:center;gap:6px;padding:6px 10px;background:var(--panel);border-bottom:1px solid var(--line)}
.fig-tabs{margin-left:auto;display:flex;gap:4px}.fig-tabs button,.scene-ui button{font:12px system-ui,sans-serif;padding:2px 9px;border:1px solid var(--line);border-radius:12px;background:var(--bg);color:var(--muted);cursor:pointer}
.fig-tabs button.on,.scene-ui button.on{background:var(--accent);border-color:var(--accent);color:#fff}
.fig-caption{padding:6px 12px;color:var(--muted)}.fig>.si-anchors{padding:0 12px 8px 30px;margin:0}
.fig-svg{padding:10px;overflow:auto;text-align:center}.fig-svg svg{max-width:100%;height:auto}
.fig-frame{display:block;width:100%;border:0;background:var(--bg)}.fig-mermaid{margin:0;border-radius:0}
.scene{position:relative;overflow:hidden;background:radial-gradient(ellipse at 50% 30%,var(--panel),var(--bg))}
.scene canvas{display:block;width:100%;height:100%;cursor:grab;touch-action:none}
.scene-labels{position:absolute;inset:0;pointer-events:none}
.scene-label{position:absolute;left:0;top:0;white-space:nowrap;pointer-events:auto;cursor:pointer;user-select:none}
.scene-label.node{font:600 12px system-ui,sans-serif;padding:1px 7px;border-radius:10px;background:color-mix(in srgb,var(--bg) 82%,transparent);border:1px solid var(--line);color:var(--fg)}
.scene-label.edge{font:11px system-ui,sans-serif;color:var(--muted);padding:0 4px;border-radius:4px;background:color-mix(in srgb,var(--bg) 70%,transparent)}
.scene-label.layer{font:600 11px system-ui,sans-serif;color:var(--muted);text-transform:uppercase;letter-spacing:.06em;pointer-events:none}
.scene-label.selected{border-color:var(--accent);color:var(--accent);background:var(--bg)}
.scene-ui{position:absolute;top:8px;right:8px;display:flex;gap:4px}
.scene-help{position:absolute;left:8px;bottom:6px;font:11px system-ui,sans-serif;color:var(--muted);pointer-events:none}
.scene-info{position:absolute;top:40px;right:8px;width:min(360px,45%);max-height:calc(100% - 60px);overflow:auto;display:none;padding:8px 12px;border:1px solid var(--line);border-radius:8px;background:var(--bg);box-shadow:0 4px 18px rgba(0,0,0,.18);font-size:13px}
.scene-info.open{display:block}.si-title{font-weight:600;margin-bottom:4px}.si-note p{margin:4px 0}.si-anchors{margin:6px 0 0;padding-left:18px;font-size:12px}
.scene-fallback{padding:12px}
.demo-errors{position:absolute;left:8px;top:8px;right:120px;max-height:70%;overflow:auto;margin:0;padding:8px;font:11px ui-monospace,monospace;white-space:pre-wrap;color:#fecaca;background:rgba(127,29,29,.88);border-radius:6px}
.demo-params{display:flex;flex-wrap:wrap;gap:6px 18px;padding:8px 12px;border-top:1px solid var(--line);font-size:12px}.demo-params:empty{display:none}
.demo-param{display:flex;align-items:center;gap:6px}.demo-param input[type=range]{width:150px}.demo-param output{min-width:3em;color:var(--muted);font-variant-numeric:tabular-nums}
`;
/** Switches the views of a figure. */
const TABS_JS = `document.addEventListener("click",function(ev){var b=ev.target.closest&&ev.target.closest(".fig-tabs button");if(!b)return;var fig=b.closest(".fig");
    fig.querySelectorAll(".fig-tabs button").forEach(function(x){x.classList.toggle("on",x===b)});
    fig.querySelectorAll(".fig-pane").forEach(function(p){p.hidden=p.dataset.view!==b.dataset.view});});`;

const LABEL = {
  blocker: "Blocker", major: "Major", minor: "Minor", nit: "Nit", question: "Question",
  critical: "Critical", important: "Important", supporting: "Supporting", context: "Context",
  verified: "Verified", "from-code": "From code", inference: "Inference",
};

/**
 * Renders figures. [entryHref] turns an entry's element id ("f-…", "i-…") into a link.
 * @param {any} review
 * @param {any} diff
 * @param {{ port: number, links: boolean, entryHref: (id: string) => string }} options
 */
function figureKit(review, diff, { port, links, entryHref }) {
  const { findings, items } = entries(review, diff);
  // Which entries explain a hunk, so a figure node can link to them.
  /** @type {Map<string, { href: string, title: string }[]>} */
  const explainedBy = new Map();
  for (const x of [...findings, ...items]) {
    const href = entryHref(`${x.kind === "finding" ? "f" : "i"}-${x.entry.id}`);
    for (const h of x.hits) if (h.hunk) explainedBy.set(h.hunk.id, [...(explainedBy.get(h.hunk.id) ?? []), { href, title: x.entry.title }]);
  }
  const anchorLinks = (anchors) => {
    const rows = hits(diff, anchors).map((hit) => {
      const t = hit.hunk ? target(hit) : null;
      const place = `${hit.file.depotPath.split("/").pop()}${t ? ":" + t.line + (t.side === "old" ? " (old)" : "") : ""}`;
      const open = links && hit.hunk ? ` <a href="${e(ideLink(diff, hit, port))}" title="${e(hit.file.depotPath)}">Open in IDE</a>` : "";
      const refs = hit.hunk ? (explainedBy.get(hit.hunk.id) ?? []).map((r) => `<a href="${e(r.href)}">${e(r.title)}</a>`).join(" · ") : "";
      return `<li><code>${e(place)}</code>${open}${refs ? " — " + refs : ""}</li>`;
    });
    return rows.length ? `<ul class="si-anchors">${rows.join("")}</ul>` : "";
  };

  const places = figuresByPlace(review);
  /** @type {{ id: string, data: any }[]} */
  const scenes = [];
  /** @type {{ id: string, data: any }[]} */
  const demos = [];
  const figureView = (fig, view) => {
    const height = fig.height ?? 460;
    if (view === "demo") {
      demos.push({ id: fig.id, data: demoData(fig.demo) });
      return `<div class="demo" data-demo="${e(fig.id)}"><div class="scene demo-view" style="height:${height}px"><canvas></canvas><div class="scene-labels"></div>
<div class="scene-ui"><button data-act="reset" title="Reset the camera">Reset</button><button data-act="play" class="on" title="Pause or run time and animated parameters">Play</button></div>
<pre class="demo-errors" hidden></pre><div class="scene-help">drag: orbit · right-drag: pan · wheel: zoom</div></div><div class="demo-params"></div></div>`;
    }
    if (view === "scene") {
      scenes.push({ id: fig.id, data: sceneData(fig.scene, anchorLinks) });
      return `<div class="scene" data-scene="${e(fig.id)}" style="height:${height}px"><canvas></canvas><div class="scene-labels"></div>
<div class="scene-ui"><button data-act="reset" title="Reset the camera">Reset</button><button data-act="flow" class="on" title="Animate the edges">Flow</button><button data-act="spin" title="Rotate slowly">Rotate</button></div>
<div class="scene-info"></div><div class="scene-help">drag: orbit · right-drag: pan · wheel: zoom · click: details · double-click: focus</div></div>`;
    }
    if (view === "html") return `<iframe class="fig-frame" sandbox="allow-scripts" referrerpolicy="no-referrer" style="height:${height}px" srcdoc="${e(fig.html)}"></iframe>`;
    if (view === "svg") return `<div class="fig-svg">${sanitizeSvg(fig.svg)}</div>`;
    return `<pre class="fig-mermaid"><code>${e(fig.mermaid)}</code></pre>`;
  };
  const figure = (fig) => {
    const views = VIEWS.filter((v) => (v === "scene" || v === "demo" ? fig[v] && typeof fig[v] === "object" : typeof fig[v] === "string"));
    if (!views.length) return "";
    const tabs = views.length > 1
      ? `<span class="fig-tabs">${views.map((v, i) => `<button data-view="${v}"${i ? "" : ' class="on"'}>${VIEW_LABEL[v]}</button>`).join("")}</span>` : "";
    const panes = views.map((v, i) => `<div class="fig-pane" data-view="${v}"${i ? " hidden" : ""}>${figureView(fig, v)}</div>`).join("");
    return `<figure class="fig" id="fig-${e(fig.id)}">
  <figcaption><span class="tag ev">${e(LABEL[fig.evidence] ?? fig.evidence)}</span><strong>${e(fig.title)}</strong>${tabs}</figcaption>
  ${panes}${fig.caption ? `<div class="fig-caption">${markdownToHtml(fig.caption)}</div>` : ""}${fig.anchors?.length ? anchorLinks(fig.anchors) : ""}
</figure>`;
  };
  const figuresAt = (id) => (places.get(id) ?? []).map(figure).join("\n");

  /** The data scripts and the runtime the figures rendered so far need; call after rendering them. */
  const scripts = () => `${scenes.map((s) => `<script type="application/json" id="scene-data-${e(s.id)}">${scriptJson(s.data)}</script>`).join("\n")}
${demos.map((d) => `<script type="application/json" id="demo-data-${e(d.id)}">${scriptJson(d.data)}</script>`).join("\n")}
${scenes.length || demos.length ? `<script>${VIEWER}</script>` : ""}`;
  return { places, figuresAt, scripts };
}

/**
 * One small page per place that has figures, for the IDE's review panel: "" is the overview,
 * other keys are chapter, item and finding ids. Entry links use http://p4deck.local/entry/<id>,
 * which the IDE turns into a selection; IDE links go to its own diff endpoint.
 * @param {any} review
 * @param {any} diff
 * @param {{ port?: number }} [options]
 * @returns {Record<string, string>}
 */
export function renderFigurePages(review, diff, options = {}) {
  /** @type {Record<string, string>} */
  const pages = {};
  for (const place of figuresByPlace(review).keys()) {
    const kit = figureKit(review, diff, { port: options.port ?? 63342, links: true, entryHref: (id) => `http://p4deck.local/entry/${id}` });
    const figs = kit.figuresAt(place);
    pages[place] = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<style>
${CSS}body{padding:8px 10px}.fig{margin:0 0 12px}
</style></head><body>
${figs}
<script>${TABS_JS}</script>${kit.scripts()}
</body></html>
`;
  }
  return pages;
}

/** File name of a figure page: the place id made safe, "overview" for the overview. */
export const figurePageName = (place) => `${place ? "at-" + place.replace(/[^A-Za-z0-9_-]/g, "_") : "overview"}.html`;

/**
 * @param {any} review
 * @param {any} diff
 * @param {{ port?: number, links?: boolean }} [options]
 */
export function renderHtml(review, diff, options = {}) {
  const port = options.port ?? 63342;
  const links = options.links ?? true;
  const { findings, items } = entries(review, diff);
  const mech = mechanicalHits(review, diff);
  const allHunks = new Set(diff.files.flatMap((f) => f.hunks.map((h) => h.id)));

  const kit = figureKit(review, diff, { port, links, entryHref: (id) => `#${id}` });
  const { places, figuresAt } = kit;

  const hunkView = (hit) => {
    const rows = numberLines(hit.hunk).map((r) => {
      const marked = hit.range && ((hit.range.side === "new" && r.new !== null && r.new >= hit.range.from && r.new <= hit.range.to) ||
        (hit.range.side === "old" && r.old !== null && r.old >= hit.range.from && r.old <= hit.range.to));
      const cls = (r.kind === "+" ? "add" : r.kind === "-" ? "del" : "ctx") + (marked ? " mark" : "");
      return `<tr class="${cls}"><td class="n">${r.old ?? ""}</td><td class="n">${r.new ?? ""}</td><td class="s">${e(r.kind === " " ? "" : r.kind)}</td><td class="c">${e(r.text)}</td></tr>`;
    }).join("");
    const link = links ? `<a class="open" href="${e(ideLink(diff, hit, port))}" title="Open this place in the IDE (P4Deck)">Open in IDE</a>` : "";
    return `<div class="hunk" data-hunk="${hit.hunk.id}">
  <div class="hunk-head"><label><input type="checkbox" class="read" data-hunk="${hit.hunk.id}"> read</label>
  <span class="path">${e(hit.file.depotPath)}</span><span class="range">@@ -${hit.hunk.oldStart},${hit.hunk.oldLines} +${hit.hunk.newStart},${hit.hunk.newLines}</span>${hit.hunk.truncated ? '<span class="tag warn">truncated</span>' : ""}${link}</div>
  <table>${rows}</table></div>`;
  };

  const card = (x, anchorId) => {
    const it = x.entry;
    const badge = x.kind === "finding" ? `<span class="tag sev-${e(it.severity)}">${e(LABEL[it.severity] ?? it.severity)}</span>` : `<span class="tag imp-${e(it.importance)}">${e(LABEL[it.importance] ?? it.importance)}</span>`;
    const files = x.hits.filter((h) => h.file.binary || !h.file.hunks.length).map((h) => `<div class="path">${e(h.file.depotPath)} (${e(h.file.action)}, binary)</div>`);
    return `<section class="card" id="${e(anchorId)}">
  <h3>${badge}<span class="tag ev">${e(LABEL[it.evidence] ?? it.evidence)}</span>${e(it.title)}</h3>
  <div class="body">${markdownToHtml(it.body)}</div>
  ${figuresAt(it.id)}${files.join("")}${x.hits.filter((h) => h.hunk).map(hunkView).join("\n")}
</section>`;
  };

  const nav = [];
  const main = [];
  const allFigures = review.figures ?? [];
  if (allFigures.length) {
    nav.push(`<div class="nav-group">Figures (${allFigures.length})</div>`);
    for (const fig of allFigures) nav.push(`<a href="#fig-${e(fig.id)}" class="nav-item">◆ ${e(fig.title)}</a>`);
  }
  if (places.get("")?.length) main.push(`<h2 id="overview">Overview</h2>${figuresAt("")}`);
  if (findings.length) {
    nav.push(`<div class="nav-group">Findings (${findings.length})</div>`);
    main.push(`<h2 id="findings">Findings</h2>`);
    findings.forEach((f, i) => {
      const id = `f-${f.entry.id}`;
      nav.push(`<a href="#${e(id)}" class="nav-item"><span class="dot sev-${e(f.entry.severity)}"></span>${e(f.entry.title)}</a>`);
      main.push(card(f, id));
    });
  }
  for (const c of review.chapters ?? []) {
    nav.push(`<a class="nav-group" href="#c-${e(c.id)}">${e(c.title)}</a>`);
    main.push(`<h2 id="c-${e(c.id)}">${e(c.title)}</h2>${c.intent ? `<div class="intent">${markdownToHtml(c.intent)}</div>` : ""}${figuresAt(c.id)}`);
    for (const x of items.filter((x) => x.chapter === c)) {
      const id = `i-${x.entry.id}`;
      nav.push(`<a href="#${e(id)}" class="nav-item">${e(x.entry.title)}</a>`);
      main.push(card(x, id));
    }
  }
  if (mech.length) {
    nav.push(`<a class="nav-group" href="#mechanical">Mechanical changes (${mech.length})</a>`);
    main.push(`<h2 id="mechanical">Mechanical changes</h2>${review.mechanical?.note ? `<div class="intent">${markdownToHtml(review.mechanical.note)}</div>` : ""}<details><summary>${mech.length} hunks</summary>${mech.map(hunkView).join("\n")}</details>`);
  }

  const risk = ["low", "medium", "high"].includes(review.risk) ? review.risk : "medium";
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Change ${e(diff.change)}: ${e(review.title)}</title>
<style>
${CSS}</style></head><body>
<header><h1>Change ${e(diff.change)}: ${e(review.title)}</h1>
<div class="meta">${e(diff.kind)} · ${e(diff.user)}${diff.client ? " · " + e(diff.client) : ""} · risk <span class="tag ${risk === "high" ? "sev-blocker" : risk === "medium" ? "sev-minor" : ""}">${e(risk)}</span> · <span id="progress"></span> hunks read</div>
<div class="summary">${markdownToHtml(review.summary)}</div></header>
<div class="layout"><nav>${nav.join("\n")}</nav><main>${main.join("\n")}</main></div>
<script>
(function(){
  var key=function(h){return "p4review:${e(diff.change)}:"+h};
  var all=${JSON.stringify([...allHunks])};
  function refresh(){var n=0;all.forEach(function(h){if(localStorage.getItem(key(h)))n++});document.getElementById("progress").textContent=n+"/"+all.length;
    document.querySelectorAll(".hunk").forEach(function(d){d.classList.toggle("done",!!localStorage.getItem(key(d.dataset.hunk)))});
    document.querySelectorAll("input.read").forEach(function(c){c.checked=!!localStorage.getItem(key(c.dataset.hunk))});}
  document.addEventListener("change",function(ev){var t=ev.target;if(!t.classList||!t.classList.contains("read"))return;
    if(t.checked)localStorage.setItem(key(t.dataset.hunk),"1");else localStorage.removeItem(key(t.dataset.hunk));refresh();});
  refresh();
  ${TABS_JS}
})();
</script>${kit.scripts()}
</body></html>
`;
}
