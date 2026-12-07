// @ts-check
// Unified diff parsing and hunk identity.
import { createHash } from "node:crypto";

/**
 * @typedef {{ id: string, oldStart: number, oldLines: number, newStart: number, newLines: number,
 *   lines: string[], truncated?: boolean }} Hunk
 */

const HUNK_HEADER = /^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/;

/**
 * A hunk id depends on the file and the hunk's text, not on its position, so references stay valid
 * when unrelated parts of the file move.
 */
export function hunkId(depotPath, lines) {
  const text = depotPath + "\n" + lines.map((l) => l.replace(/\s+$/, "")).join("\n");
  return "h-" + createHash("sha1").update(text, "utf8").digest("hex").slice(0, 10);
}

/**
 * Parses the hunks of one file's unified diff body (lines after the file header).
 * @param {string} depotPath
 * @param {string[]} lines
 * @returns {Hunk[]}
 */
export function parseHunks(depotPath, lines) {
  /** @type {Hunk[]} */
  const hunks = [];
  /** @type {Omit<Hunk, "id"> | null} */
  let current = null;
  const finish = () => {
    if (!current) return;
    while (current.lines.length && current.lines[current.lines.length - 1] === "") current.lines.pop();
    // Identical hunks in one file (the same edit repeated) get the same text id; number the
    // repeats in order so every hunk keeps an id of its own.
    const base = hunkId(depotPath, current.lines);
    const repeat = hunks.filter((h) => h.id === base || h.id.startsWith(base + "-")).length;
    hunks.push({ id: repeat ? `${base}-${repeat + 1}` : base, ...current });
    current = null;
  };
  for (const raw of lines) {
    const line = raw.replace(/\r$/, "");
    const m = HUNK_HEADER.exec(line);
    if (m) {
      finish();
      current = {
        oldStart: Number(m[1]), oldLines: m[2] === undefined ? 1 : Number(m[2]),
        newStart: Number(m[3]), newLines: m[4] === undefined ? 1 : Number(m[4]), lines: [],
      };
      continue;
    }
    if (!current) continue;
    if (line.startsWith("\\")) continue; // "\ No newline at end of file"
    if (line === "") { current.lines.push(" "); continue; }
    if (" +-".includes(line[0])) current.lines.push(line);
  }
  finish();
  // A blank context line at the very end is an artefact of splitting; drop it.
  for (const h of hunks) {
    while (h.lines.length && h.lines[h.lines.length - 1] === " " && countSides(h).old > h.oldLines) h.lines.pop();
  }
  return hunks;
}

function countSides(h) {
  let old = 0, nw = 0;
  for (const l of h.lines) {
    if (l[0] !== "+") old++;
    if (l[0] !== "-") nw++;
  }
  return { old, new: nw };
}

/**
 * Splits `p4 describe -du` output into hunks per depot path. File sections start with
 * `==== //depot/path#rev (type) ====`.
 * @returns {Map<string, Hunk[]>}
 */
export function parseDescribeDiff(text) {
  const result = new Map();
  const header = /^==== (\/\/.+?)#(\d+|none) \((.+?)\) ====/;
  let path = null;
  let body = [];
  const flush = () => { if (path) result.set(path, parseHunks(path, body)); body = []; };
  for (const line of text.split("\n")) {
    const m = header.exec(line.replace(/\r$/, ""));
    if (m) { flush(); path = m[1]; continue; }
    if (path) body.push(line);
  }
  flush();
  return result;
}

/**
 * Splits `p4 diff -du` output (one `--- depot` / `+++ local` pair per file) into hunks per depot
 * path.
 * @returns {Map<string, Hunk[]>}
 */
export function parseClientDiff(text) {
  const result = new Map();
  const lines = text.split("\n");
  let path = null;
  let body = [];
  const flush = () => { if (path) result.set(path, parseHunks(path, body)); body = []; };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].replace(/\r$/, "");
    const next = (lines[i + 1] ?? "").replace(/\r$/, "");
    if (line.startsWith("--- //") && next.startsWith("+++ ")) {
      flush();
      path = line.slice(4).split("\t")[0].replace(/#\d+$/, "").trim();
      i++;
      continue;
    }
    // Some p4 versions print "==== //depot/path#rev - local ====" instead.
    const alt = /^==== (\/\/.+?)#\d+ - .+ ====/.exec(line);
    if (alt) { flush(); path = alt[1]; continue; }
    if (path) body.push(line);
  }
  flush();
  return result;
}

/**
 * The whole file as one hunk of added (`+`) or removed (`-`) lines.
 * @param {"+" | "-"} sign
 * @returns {Hunk}
 */
export function wholeFileHunk(depotPath, text, sign, maxLines) {
  let lines = text.replace(/\r\n/g, "\n").split("\n");
  if (lines.length && lines[lines.length - 1] === "") lines.pop();
  const total = lines.length;
  const truncated = total > maxLines;
  if (truncated) lines = lines.slice(0, maxLines);
  const body = lines.map((l) => sign + l);
  const hunk = {
    id: hunkId(depotPath, body),
    oldStart: sign === "-" ? 1 : 0, oldLines: sign === "-" ? total : 0,
    newStart: sign === "+" ? 1 : 0, newLines: sign === "+" ? total : 0,
    lines: body,
  };
  return truncated ? { ...hunk, truncated: true } : hunk;
}

/** Old- and new-side line numbers of each hunk line (null where the side has no line). */
export function numberLines(hunk) {
  let o = hunk.oldStart, n = hunk.newStart;
  return hunk.lines.map((l) => {
    const kind = l[0];
    const row = { kind, text: l.slice(1), old: kind === "+" ? null : o, new: kind === "-" ? null : n };
    if (kind !== "+") o++;
    if (kind !== "-") n++;
    return row;
  });
}

/** The first changed line of a hunk, on the side where the change is. */
export function firstChange(hunk) {
  for (const row of numberLines(hunk)) {
    if (row.kind === "+") return { side: "new", line: row.new };
    if (row.kind === "-") return { side: "old", line: row.old };
  }
  return { side: "new", line: hunk.newStart };
}

/** Whether `line` on `side` falls inside the hunk's range. */
export function hunkCovers(hunk, side, line) {
  const start = side === "old" ? hunk.oldStart : hunk.newStart;
  const count = side === "old" ? hunk.oldLines : hunk.newLines;
  return count > 0 && line >= start && line < start + count;
}
