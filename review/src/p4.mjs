// @ts-check
// Runs the p4 command-line client. P4REVIEW_P4 overrides the executable (for tests and demos).
import { spawnSync } from "node:child_process";

export class P4Error extends Error {}

function executable() {
  return process.env.P4REVIEW_P4 || "p4";
}

/**
 * @param {string[]} args
 * @param {{ cwd?: string, input?: string[] }} [options]  input: arguments fed through `-x -`
 * @returns {{ stdout: Buffer, stderr: string, status: number }}
 */
export function runRaw(args, options = {}) {
  let exe = executable();
  let full = options.input ? ["-x", "-", ...args] : args;
  // A JavaScript stand-in for p4 (tests, demos) runs with this Node.
  if (/\.m?js$/i.test(exe)) {
    full = [exe, ...full];
    exe = process.execPath;
  }
  const r = spawnSync(exe, full, {
    cwd: options.cwd,
    input: options.input ? options.input.join("\n") + "\n" : undefined,
    maxBuffer: 1024 * 1024 * 1024,
    // .cmd / .bat wrappers need a shell on Windows.
    shell: /\.(cmd|bat)$/i.test(exe),
    windowsHide: true,
  });
  if (r.error) throw new P4Error(`cannot run ${exe}: ${r.error.message}`);
  return { stdout: r.stdout ?? Buffer.alloc(0), stderr: (r.stderr ?? Buffer.alloc(0)).toString("utf8").trim(), status: r.status ?? 1 };
}

/** Untagged output as text; fails when p4 fails without output. */
export function runText(args, options = {}) {
  const r = runRaw(args, options);
  if (r.status !== 0 && r.stdout.length === 0) throw new P4Error(r.stderr || `p4 ${args[0]} failed`);
  return r.stdout.toString("utf8");
}

/**
 * Tagged JSON records (`-ztag -Mj`). Server errors throw unless some records came back.
 * @returns {Record<string, string>[]}
 */
export function runTagged(args, options = {}) {
  const r = runRaw(["-ztag", "-Mj", ...args], options);
  const records = [];
  const errors = [];
  for (const line of r.stdout.toString("utf8").split(/\r?\n/)) {
    const t = line.trim();
    if (!t.startsWith("{")) continue;
    const o = JSON.parse(t);
    if ("generic" in o) {
      if ((o.severity ?? 0) >= 3) errors.push(String(o.data ?? "").trim());
      continue;
    }
    records.push(o);
  }
  if (!records.length && (errors.length || (r.status !== 0 && r.stderr))) {
    throw new P4Error(errors.join("\n") || r.stderr);
  }
  return records;
}

/** Indexed fields of a tagged record (`depotFile0`, `action0`, …) as objects. */
export function indexed(record, fields) {
  const out = [];
  for (let i = 0; `${fields[0]}${i}` in record; i++) {
    const item = {};
    for (const f of fields) item[f] = record[`${f}${i}`] ?? "";
    out.push(item);
  }
  return out;
}
