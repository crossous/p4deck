// @ts-check
// Renders a review as Markdown for documents and review comments.
import { entries, ideLink, mechanicalHits, target } from "./model.mjs";
import { figuresByPlace } from "./figures.mjs";

const MAX_DIFF_LINES = 40;

/**
 * @param {any} review
 * @param {any} diff
 * @param {{ links?: boolean, port?: number, diffs?: boolean }} [options]
 *   links: add IDE links (they only work on this machine); diffs: embed hunks (default true)
 */
export function renderMarkdown(review, diff, options = {}) {
  const withDiffs = options.diffs ?? true;
  const { findings, items } = entries(review, diff);
  const out = [];
  out.push(`# Change ${diff.change}: ${review.title}`, "");
  out.push(`Risk: **${review.risk}** · ${diff.kind} · ${diff.user}`, "");
  out.push(review.summary.trim(), "");

  // Figures: Mermaid where there is one (rendered by GitHub, many wikis and docs); otherwise a pointer
  // to the HTML version, which shows the demo, 3D, interactive and SVG views.
  const places = figuresByPlace(review);
  const figures = (at) => (places.get(at) ?? []).flatMap((fig) => {
    const lines = [];
    if (typeof fig.mermaid === "string") lines.push(`**Figure: ${fig.title}**`, "", "```mermaid", fig.mermaid.trim(), "```", "");
    else lines.push(`*Figure: ${fig.title} (see the HTML version of this review)*`, "");
    if (fig.caption) lines.push(fig.caption.trim(), "");
    return lines;
  });
  out.push(...figures(""));

  const where = (hit) => {
    const t = target(hit);
    const loc = `\`${hit.file.depotPath}:${t.line}\`${t.side === "old" ? " (old)" : ""}`;
    return options.links ? `${loc} [open](${ideLink(diff, hit, options.port)})` : loc;
  };
  const block = (hit) => {
    if (!withDiffs || !hit.hunk) return [];
    const lines = hit.hunk.lines.slice(0, MAX_DIFF_LINES);
    const more = hit.hunk.lines.length - lines.length;
    return [
      "```diff",
      `@@ -${hit.hunk.oldStart},${hit.hunk.oldLines} +${hit.hunk.newStart},${hit.hunk.newLines} @@ ${hit.file.depotPath.split("/").pop()}`,
      ...lines,
      ...(more > 0 ? [`… ${more} more lines`] : []),
      "```",
    ];
  };

  if (findings.length) {
    out.push("## Findings", "");
    for (const f of findings) {
      const it = f.entry;
      out.push(`### [${it.severity}] ${it.title}`, "");
      out.push(`${f.hits.map(where).join(", ")} · evidence: ${it.evidence}`, "");
      if (it.body) out.push(it.body.trim(), "");
      out.push(...figures(it.id));
      for (const h of f.hits) out.push(...block(h), "");
    }
  }

  for (const c of review.chapters ?? []) {
    out.push(`## ${c.title}`, "");
    if (c.intent) out.push(c.intent.trim(), "");
    out.push(...figures(c.id));
    for (const x of items.filter((x) => x.chapter === c)) {
      const it = x.entry;
      out.push(`### ${it.title}`, "");
      out.push(`${it.importance} · evidence: ${it.evidence} · ${x.hits.map(where).join(", ")}`, "");
      if (it.body) out.push(it.body.trim(), "");
      out.push(...figures(it.id));
      for (const h of x.hits) out.push(...block(h), "");
    }
  }

  const mech = mechanicalHits(review, diff);
  if (mech.length) {
    out.push("## Mechanical changes", "");
    if (review.mechanical?.note) out.push(review.mechanical.note.trim(), "");
    const byFile = new Map();
    for (const h of mech) byFile.set(h.file.depotPath, (byFile.get(h.file.depotPath) ?? 0) + 1);
    for (const [path, n] of byFile) out.push(`- \`${path}\` (${n} hunk${n === 1 ? "" : "s"})`);
    out.push("");
  }
  return out.join("\n").replace(/\n{3,}/g, "\n\n");
}

/** A plain-text view of the diff with hunk ids, for agents writing a review. */
export function renderDiffText(diff, options = {}) {
  const out = [`change ${diff.change} (${diff.kind}) by ${diff.user}${diff.client ? "@" + diff.client : ""}`, "", diff.description, ""];
  for (const f of diff.files) {
    if (options.file && f.depotPath !== options.file) continue;
    out.push(`=== ${f.depotPath} (${f.action}${f.baseRev ? `, base #${f.baseRev}` : ""}${f.binary ? ", binary" : ""})${f.note ? " " + f.note : ""}`);
    for (const h of f.hunks) {
      out.push(`--- ${h.id} @@ -${h.oldStart},${h.oldLines} +${h.newStart},${h.newLines} @@${h.truncated ? " (truncated)" : ""}`);
      out.push(...h.lines);
    }
    out.push("");
  }
  return out.join("\n");
}
