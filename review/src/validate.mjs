// @ts-check
// Checks a review against its diff: structure, references and coverage.
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { DIFF_SCHEMA } from "./collect.mjs";
import { hunkCovers } from "./udiff.mjs";
import { validateFigures } from "./figures.mjs";

export const REVIEW_SCHEMA = "p4deck.review/v1";
export const RISK = ["low", "medium", "high"];
export const IMPORTANCE = ["critical", "important", "supporting", "context"];
export const EVIDENCE = ["verified", "from-code", "inference"];
export const SEVERITY = ["blocker", "major", "minor", "nit", "question"];

/** Loads a review and the diff it points to (relative to the review file). */
export function loadReview(reviewPath) {
  const review = JSON.parse(readFileSync(reviewPath, "utf8"));
  const diffPath = resolve(dirname(resolve(reviewPath)), review.diff ?? "diff.json");
  const diff = JSON.parse(readFileSync(diffPath, "utf8"));
  return { review, diff, diffPath };
}

/**
 * Hunks an anchor points at.
 * @returns {{ file: any, hunk: any }[]}
 */
export function resolveAnchor(diff, anchor) {
  if (anchor?.hunk) {
    for (const file of diff.files) {
      const hunk = file.hunks.find((h) => h.id === anchor.hunk);
      if (hunk) return [{ file, hunk }];
    }
    return [];
  }
  const file = diff.files.find((f) => f.depotPath === anchor?.file);
  if (!file) return [];
  if (!anchor.line) return file.hunks.map((hunk) => ({ file, hunk }));
  const side = anchor.side === "old" ? "old" : "new";
  const end = anchor.endLine ?? anchor.line;
  return file.hunks
    .filter((h) => {
      for (let l = anchor.line; l <= end; l++) if (hunkCovers(h, side, l)) return true;
      return false;
    })
    .map((hunk) => ({ file, hunk }));
}

/**
 * @param {any} review
 * @param {any} diff
 * @param {{ current?: any }} [options]  current: a freshly collected diff, to report stale references
 * @returns {{ errors: string[], warnings: string[], stats: { hunks: number, covered: number } }}
 */
export function validate(review, diff, options = {}) {
  const errors = [];
  const warnings = [];
  const err = (where, msg) => errors.push(`${where}: ${msg}`);

  if (diff?.schema !== DIFF_SCHEMA) err("diff", `schema must be "${DIFF_SCHEMA}"`);
  if (review?.schema !== REVIEW_SCHEMA) err("review", `schema must be "${REVIEW_SCHEMA}"`);
  if (String(review?.change) !== String(diff?.change)) err("review.change", `is ${review?.change}, the diff is of change ${diff?.change}`);
  for (const key of ["title", "summary"]) {
    if (typeof review?.[key] !== "string" || !review[key].trim()) err(`review.${key}`, "is required");
  }
  if (!RISK.includes(review?.risk)) err("review.risk", `must be one of ${RISK.join(", ")}`);

  const ids = new Map();
  const seen = (id, where) => {
    if (typeof id !== "string" || !id.trim()) return err(where, "needs an id");
    if (ids.has(id)) err(where, `id "${id}" is already used by ${ids.get(id)}`);
    else ids.set(id, where);
  };

  /** @type {Set<string>} */
  const covered = new Set();
  /** Checks anchors and returns how many resolve; [cover] marks their hunks as explained. */
  const checkAnchors = (anchors, where, required, cover = true) => {
    let resolved = 0;
    if (!Array.isArray(anchors) || (required && !anchors.length)) {
      if (required || anchors !== undefined) err(where + ".anchors", required ? "needs at least one anchor" : "must be an array");
      return 0;
    }
    anchors.forEach((a, i) => {
      const at = `${where}.anchors[${i}]`;
      if (!a || (typeof a.hunk !== "string" && typeof a.file !== "string")) return err(at, 'needs "hunk" or "file"');
      if (a.side && a.side !== "old" && a.side !== "new") err(at, 'side must be "old" or "new"');
      if (a.line !== undefined && (!Number.isInteger(a.line) || a.line < 1)) return err(at, "line must be a positive integer");
      if (a.endLine !== undefined && (!Number.isInteger(a.endLine) || a.endLine < (a.line ?? 1))) return err(at, "endLine must be >= line");
      const hits = resolveAnchor(diff, a);
      if (!hits.length) {
        if (a.hunk) err(at, `hunk ${a.hunk} is not in the diff`);
        else if (!diff.files.some((f) => f.depotPath === a.file)) err(at, `${a.file} is not part of change ${diff.change}`);
        else if (a.line) err(at, `${a.file}:${a.line} (${a.side ?? "new"} side) is outside every changed hunk of that file`);
        else if (!diff.files.find((f) => f.depotPath === a.file)?.binary) err(at, `${a.file} has no hunks`);
        return;
      }
      resolved++;
      if (cover) for (const h of hits) covered.add(h.hunk.id);
    });
    return resolved;
  };

  if (!Array.isArray(review?.chapters)) err("review.chapters", "must be an array");
  (review?.chapters ?? []).forEach((c, ci) => {
    const where = `chapters[${ci}]`;
    seen(c?.id, where);
    if (!c?.title) err(where + ".title", "is required");
    if (!Array.isArray(c?.items) || !c.items.length) return err(where + ".items", "needs at least one item");
    c.items.forEach((item, ii) => {
      const at = `${where}.items[${ii}]`;
      seen(item?.id, at);
      if (!item?.title) err(at + ".title", "is required");
      if (!IMPORTANCE.includes(item?.importance)) err(at + ".importance", `must be one of ${IMPORTANCE.join(", ")}`);
      if (!EVIDENCE.includes(item?.evidence)) err(at + ".evidence", `must be one of ${EVIDENCE.join(", ")}`);
      checkAnchors(item?.anchors, at, true);
    });
  });

  if (review?.findings !== undefined && !Array.isArray(review.findings)) err("review.findings", "must be an array");
  (review?.findings ?? []).forEach((f, fi) => {
    const at = `findings[${fi}]`;
    seen(f?.id, at);
    if (!f?.title) err(at + ".title", "is required");
    if (!SEVERITY.includes(f?.severity)) err(at + ".severity", `must be one of ${SEVERITY.join(", ")}`);
    if (!EVIDENCE.includes(f?.evidence)) err(at + ".evidence", `must be one of ${EVIDENCE.join(", ")}`);
    checkAnchors(f?.anchors, at, true);
  });

  const mechanical = review?.mechanical;
  if (mechanical !== undefined) {
    if (!Array.isArray(mechanical?.hunks)) err("mechanical.hunks", "must be an array of hunk ids");
    else mechanical.hunks.forEach((id, i) => checkAnchors([{ hunk: id }], `mechanical.hunks[${i}]`, false));
  }

  const placeIds = new Set([
    ...(review?.chapters ?? []).flatMap((c) => [c?.id, ...(c?.items ?? []).map((i) => i?.id)]),
    ...(review?.findings ?? []).map((f) => f?.id),
  ].filter((id) => typeof id === "string"));
  validateFigures(review, {
    err, warn: (msg) => warnings.push(msg), seen, placeIds, evidence: EVIDENCE,
    checkAnchors: (anchors, where) => checkAnchors(anchors, where, false, false),
  });

  // Coverage: every hunk is explained somewhere.
  const all = diff.files.flatMap((f) => f.hunks.map((h) => ({ f, h })));
  const missing = all.filter(({ h }) => !covered.has(h.id));
  for (const { f, h } of missing.slice(0, 50)) {
    err("coverage", `hunk ${h.id} (${f.depotPath} @@ -${h.oldStart},${h.oldLines} +${h.newStart},${h.newLines}) is not referenced; cite it in an item or finding, or list it in mechanical.hunks`);
  }
  if (missing.length > 50) err("coverage", `${missing.length - 50} more hunks are not referenced`);
  for (const f of diff.files.filter((f) => f.binary)) {
    const mentioned = JSON.stringify(review).includes(JSON.stringify(f.depotPath).slice(1, -1));
    if (!mentioned) warnings.push(`binary file ${f.depotPath} is not mentioned`);
  }
  for (const f of diff.files) for (const h of f.hunks) if (h.truncated) warnings.push(`hunk ${h.id} of ${f.depotPath} was truncated when collected`);

  if (options.current) {
    const now = new Set(options.current.files.flatMap((f) => f.hunks.map((h) => h.id)));
    const gone = all.filter(({ h }) => !now.has(h.id));
    for (const { f, h } of gone) warnings.push(`stale: hunk ${h.id} of ${f.depotPath} has changed since the diff was collected`);
    const fresh = options.current.files.flatMap((f) => f.hunks.filter((h) => !all.some((x) => x.h.id === h.id)).map((h) => ({ f, h })));
    for (const { f, h } of fresh) warnings.push(`stale: ${f.depotPath} has a new hunk ${h.id}; collect again and update the review`);
  }

  return { errors, warnings, stats: { hunks: all.length, covered: all.length - missing.length } };
}
