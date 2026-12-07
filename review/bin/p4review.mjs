#!/usr/bin/env node
// @ts-check
import { mkdirSync, writeFileSync, existsSync, readdirSync, rmSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { collect, summarize } from "../src/collect.mjs";
import { loadReview, validate } from "../src/validate.mjs";
import { figurePageName, renderFigurePages, renderHtml } from "../src/render-html.mjs";
import { renderMarkdown, renderDiffText } from "../src/render-md.mjs";
import { openInIde } from "../src/open.mjs";
import { readFileSync } from "node:fs";

const USAGE = `p4review – collect, check and render reviews of Perforce changelists

  p4review collect <change> [--out <dir>] [--max-lines <n>]
      Write <dir>/diff.json (default ~/.p4deck/reviews/<change>/) and print a summary.
  p4review show <diff.json | dir> [--file <depot path>]
      Print the diff as text, with the id of every hunk.
  p4review validate <review.json> [--recollect]
      Check references and coverage. Exit code 1 when there are errors.
  p4review render <review.json> [--html <out.html>] [--md <out.md>] [--links] [--no-diffs] [--port <n>]
      Write a self-contained HTML page and/or Markdown. --links adds IDE links to Markdown.
  p4review open <review.json> [--port <n>]
      Load the review into the P4Deck Review panel (Rider must be running). Figures are also
      written as small pages to figures/ next to the review, for the panel.
`;

function parseArgs(argv) {
  const positional = [];
  const flags = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a.startsWith("--")) {
      const name = a.slice(2);
      const next = argv[i + 1];
      if (next !== undefined && !next.startsWith("--") && !["links", "recollect", "no-diffs", "help"].includes(name)) {
        flags[name] = next;
        i++;
      } else flags[name] = true;
    } else positional.push(a);
  }
  return { positional, flags };
}

function diffPathOf(arg) {
  const p = resolve(arg);
  return existsSync(join(p, "diff.json")) ? join(p, "diff.json") : p;
}

/** Replaces the figure pages in [dir]; other files there are left alone. */
function writeFigurePages(dir, pages) {
  if (existsSync(dir)) {
    for (const name of readdirSync(dir)) if (/^(overview|at-[A-Za-z0-9_-]+)\.html$/.test(name)) rmSync(join(dir, name));
  }
  const places = Object.keys(pages);
  if (!places.length) return;
  mkdirSync(dir, { recursive: true });
  for (const place of places) writeFileSync(join(dir, figurePageName(place)), pages[place]);
}

async function main() {
  const [command, ...rest] = process.argv.slice(2);
  const { positional, flags } = parseArgs(rest);
  const port = flags.port ? Number(flags.port) : undefined;
  switch (command) {
    case "collect": {
      const change = positional[0];
      if (!change) throw new Error("usage: p4review collect <change>");
      const diff = collect(change, { maxLines: flags["max-lines"] ? Number(flags["max-lines"]) : undefined });
      const dir = resolve(flags.out ? String(flags.out) : join(homedir(), ".p4deck", "reviews", change));
      mkdirSync(dir, { recursive: true });
      const file = join(dir, "diff.json");
      writeFileSync(file, JSON.stringify(diff, null, 1) + "\n");
      const s = summarize(diff);
      console.log(`collected change ${change} (${diff.kind}): ${s.files} files, ${s.hunks} hunks${s.binary ? `, ${s.binary} binary` : ""}`);
      console.log(`diff:   ${file}`);
      console.log(`review: write ${join(dir, "review.json")} (schema p4deck.review/v1), then: p4review validate ${join(dir, "review.json")}`);
      return 0;
    }
    case "show": {
      if (!positional[0]) throw new Error("usage: p4review show <diff.json>");
      const diff = JSON.parse(readFileSync(diffPathOf(positional[0]), "utf8"));
      process.stdout.write(renderDiffText(diff, { file: flags.file ? String(flags.file) : undefined }) + "\n");
      return 0;
    }
    case "validate": {
      if (!positional[0]) throw new Error("usage: p4review validate <review.json>");
      const { review, diff } = loadReview(positional[0]);
      const current = flags.recollect ? collect(String(diff.change)) : undefined;
      const { errors, warnings, stats } = validate(review, diff, { current });
      for (const w of warnings) console.log(`warning: ${w}`);
      for (const e of errors) console.log(`error: ${e}`);
      console.log(`${errors.length ? "FAILED" : "OK"}: ${errors.length} errors, ${warnings.length} warnings; ${stats.covered}/${stats.hunks} hunks covered`);
      return errors.length ? 1 : 0;
    }
    case "render": {
      if (!positional[0]) throw new Error("usage: p4review render <review.json> --html <file> | --md <file>");
      const { review, diff } = loadReview(positional[0]);
      const { errors } = validate(review, diff);
      if (errors.length) console.error(`warning: the review has ${errors.length} validation errors; run p4review validate`);
      if (!flags.html && !flags.md) flags.html = join(dirname(resolve(positional[0])), "review.html");
      if (flags.html) {
        const out = resolve(String(flags.html));
        writeFileSync(out, renderHtml(review, diff, { port }));
        console.log(`html: ${out}`);
      }
      if (flags.md) {
        const out = resolve(String(flags.md));
        writeFileSync(out, renderMarkdown(review, diff, { links: !!flags.links, port, diffs: !flags["no-diffs"] }));
        console.log(`markdown: ${out}`);
      }
      return 0;
    }
    case "open": {
      if (!positional[0]) throw new Error("usage: p4review open <review.json>");
      const { review, diff } = loadReview(positional[0]);
      const { errors } = validate(review, diff);
      if (errors.length) throw new Error(`the review has ${errors.length} validation errors; run p4review validate first`);
      const figurePages = renderFigurePages(review, diff, { port });
      writeFigurePages(join(dirname(resolve(positional[0])), "figures"), figurePages);
      const answer = await openInIde(review, diff, { port, reviewPath: resolve(positional[0]), figurePages });
      console.log(answer || "opened in the IDE");
      return 0;
    }
    case undefined:
    case "help":
    case "--help":
      console.log(USAGE);
      return 0;
    default:
      console.error(`unknown command: ${command}\n\n${USAGE}`);
      return 2;
  }
}

main().then(
  (code) => process.exit(code),
  (e) => {
    console.error(`p4review: ${e instanceof Error ? e.message : e}`);
    process.exit(1);
  },
);
