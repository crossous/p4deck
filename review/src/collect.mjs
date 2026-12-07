// @ts-check
// Collects a changelist's diff from the Perforce server into a diff.json document.
import { readFileSync, existsSync } from "node:fs";
import { runRaw, runTagged, runText, indexed, P4Error } from "./p4.mjs";
import { parseClientDiff, parseDescribeDiff, wholeFileHunk } from "./udiff.mjs";

export const DIFF_SCHEMA = "p4deck.diff/v1";

const BINARY_TYPE = /binary|apple|resource|symlink/i;
const REMOVED = /delete|move\/delete|purge|archive/;
const ADDED = /add|branch|import|move\/add/;

/**
 * @param {string} change
 * @param {{ maxLines?: number, cwd?: string }} [options]
 */
export function collect(change, options = {}) {
  const maxLines = options.maxLines ?? 2000;
  const cwd = options.cwd;
  if (!/^\d+$/.test(change)) throw new P4Error(`not a changelist number: ${change}`);

  const me = runTagged(["info"], { cwd })[0] ?? {};
  const meta = runTagged(["describe", "-s", change], { cwd })[0];
  if (!meta) throw new P4Error(`changelist ${change} not found`);
  const status = meta.status;
  const isLocal = status === "pending" && meta.client?.toLowerCase() === String(me.clientName ?? "").toLowerCase();
  const kind = status === "submitted" ? "submitted" : isLocal ? "pending" : "shelved";

  /** @type {{ depotFile: string, action: string, rev: string, type: string }[]} */
  let files;
  /** @type {Map<string, import("./udiff.mjs").Hunk[]>} */
  let diffs;
  if (kind === "submitted") {
    files = indexed(meta, ["depotFile", "action", "rev", "type"]);
    diffs = parseDescribeDiff(runText(["describe", "-du", change], { cwd }));
  } else if (kind === "shelved") {
    if (!("shelved" in meta)) throw new P4Error(`changelist ${change} is pending in another workspace and has no shelved files`);
    const shelf = runTagged(["describe", "-s", "-S", change], { cwd })[0] ?? {};
    files = indexed(shelf, ["depotFile", "action", "rev", "type"]);
    diffs = parseDescribeDiff(runText(["describe", "-S", "-du", change], { cwd }));
  } else {
    files = runTagged(["opened", "-c", change], { cwd }).map((r) => ({
      depotFile: r.depotFile, action: r.action, rev: r.haveRev || r.rev || "0", type: r.type,
    }));
    const edited = files.filter((f) => !REMOVED.test(f.action) && !ADDED.test(f.action) && !BINARY_TYPE.test(f.type));
    diffs = edited.length ? parseClientDiff(runText(["diff", "-du"], { cwd, input: edited.map((f) => f.depotFile) })) : new Map();
  }

  const where = kind === "pending" ? localPaths(files.filter((f) => ADDED.test(f.action)).map((f) => f.depotFile), cwd) : new Map();

  const out = files.map((f) => {
    const rev = Number(f.rev) || 0;
    const binary = BINARY_TYPE.test(f.type);
    const removed = REMOVED.test(f.action);
    const added = ADDED.test(f.action);
    // The base is the revision before the change: have for pending files, rev-1 for submitted ones.
    const baseRev = kind === "submitted" ? (added ? 0 : rev - 1) : added ? 0 : rev;
    const file = { depotPath: f.depotFile, action: f.action, type: f.type, baseRev, binary, hunks: diffs.get(f.depotFile) ?? [] };
    if (binary || file.hunks.length) return file;
    try {
      if (added) {
        const text = kind === "pending" ? readLocal(where.get(f.depotFile)) : print(`${f.depotFile}${kind === "shelved" ? "@=" + change : "#" + rev}`, cwd);
        if (text !== null) file.hunks = [wholeFileHunk(f.depotFile, text, "+", maxLines)];
      } else if (removed && baseRev > 0) {
        file.hunks = [wholeFileHunk(f.depotFile, print(`${f.depotFile}#${baseRev}`, cwd), "-", maxLines)];
      }
    } catch (e) {
      file.note = `content unavailable: ${e instanceof Error ? e.message : e}`;
    }
    return file;
  });

  for (const f of out) {
    for (const h of f.hunks) {
      if (h.lines.length > maxLines) {
        h.lines = h.lines.slice(0, maxLines);
        h.truncated = true;
      }
    }
  }

  return {
    schema: DIFF_SCHEMA,
    change,
    kind,
    user: meta.user ?? "",
    client: meta.client ?? "",
    description: (meta.desc ?? "").trimEnd(),
    collectedAt: new Date().toISOString(),
    files: out,
  };
}

function print(spec, cwd) {
  const r = runRaw(["print", "-q", spec], { cwd });
  if (r.status !== 0 && r.stdout.length === 0) throw new P4Error(r.stderr || `cannot print ${spec}`);
  return decode(r.stdout);
}

function readLocal(path) {
  if (!path || !existsSync(path)) return null;
  return decode(readFileSync(path));
}

/** UTF-8 text, or null-free placeholder for binary content. */
function decode(buffer) {
  if (buffer.includes(0)) return "(binary content)";
  let text = buffer.toString("utf8");
  if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
  return text;
}

function localPaths(depotPaths, cwd) {
  const map = new Map();
  if (!depotPaths.length) return map;
  for (const r of runTagged(["where"], { cwd, input: depotPaths })) {
    if (!("unmap" in r) && r.depotFile && r.path) map.set(r.depotFile, r.path);
  }
  return map;
}

/** Totals for a short report. */
export function summarize(diff) {
  const hunks = diff.files.reduce((n, f) => n + f.hunks.length, 0);
  const binary = diff.files.filter((f) => f.binary).length;
  return { files: diff.files.length, hunks, binary };
}
