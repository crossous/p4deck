// @ts-check
// Shared helpers for renderers: entries in reading order, anchors resolved to hunks, IDE links.
import { resolveAnchor } from "./validate.mjs";
import { firstChange } from "./udiff.mjs";

export const SEVERITY_ORDER = ["blocker", "major", "minor", "question", "nit"];

/** Findings (most severe first), then chapter items, as a flat list of entries. */
export function entries(review, diff) {
  const findings = [...(review.findings ?? [])]
    .sort((a, b) => SEVERITY_ORDER.indexOf(a.severity) - SEVERITY_ORDER.indexOf(b.severity))
    .map((f) => ({ kind: "finding", entry: f, chapter: null, hits: hits(diff, f.anchors) }));
  const items = (review.chapters ?? []).flatMap((c) =>
    (c.items ?? []).map((it) => ({ kind: "item", entry: it, chapter: c, hits: hits(diff, it.anchors) })));
  return { findings, items };
}

/** Anchors resolved to hunks, each hunk once, with the anchor's line range for highlighting. */
export function hits(diff, anchors) {
  const out = [];
  for (const a of anchors ?? []) {
    for (const h of resolveAnchor(diff, a)) {
      if (out.some((o) => o.hunk.id === h.hunk.id)) continue;
      const range = a.line ? { side: a.side === "old" ? "old" : "new", from: a.line, to: a.endLine ?? a.line } : null;
      out.push({ ...h, range });
    }
  }
  return out;
}

export function mechanicalHits(review, diff) {
  return hits(diff, (review.mechanical?.hunks ?? []).map((id) => ({ hunk: id })));
}

/** Where to open a hit: the anchored line, or the hunk's first change. */
export function target(hit) {
  if (hit.range) return { side: hit.range.side, line: hit.range.from };
  return firstChange(hit.hunk);
}

/** A link handled by P4Deck's endpoint on the IDE's built-in web server. */
export function ideLink(diff, hit, port = 63342) {
  const t = target(hit);
  const q = new URLSearchParams({ cl: String(diff.change), path: hit.file.depotPath, line: String(t.line), side: t.side });
  return `http://localhost:${port}/api/p4deck/diff?${q}`;
}
