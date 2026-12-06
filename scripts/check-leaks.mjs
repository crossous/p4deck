#!/usr/bin/env node
// Blocks commits that would leak private details into this open-source repository.
//
// Generic rules apply everywhere (absolute local paths, private network hosts, email addresses).
// Personal rules come from ~/.p4deck/leakwords.txt, which is never committed:
// one word or phrase per line, '#' starts a comment. Matching is case-insensitive
// and whole-word for plain words.
//
// Usage: node scripts/check-leaks.mjs [--all | --message <file>]
//   default    scan files staged for commit, and the commit author's email
//   --all      scan every tracked file
//   --message  scan a commit message (used by the commit-msg hook)

import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

const scanAll = process.argv.includes("--all");
const messageIndex = process.argv.indexOf("--message");
const messageFile = messageIndex > 0 ? process.argv[messageIndex + 1] : null;

// Addresses that are fine to publish: placeholders, GitHub noreply, commit trailers.
const allowedMail = /@(?:example\.(?:com|org|net)|users\.noreply\.github\.com|anthropic\.com)$/i;

const genericRules = [
  { name: "absolute Windows path", re: /\b[A-Za-z]:[\\/](?:Users|Project|Projects|Work|Dev)[\\/]/i },
  { name: "absolute home path", re: /\/(?:home|Users)\/[a-z0-9._-]+\//i },
  { name: "private IPv4 address", re: /\b(?:10\.\d+|192\.168|172\.(?:1[6-9]|2\d|3[01]))\.\d+\.\d+\b/ },
  {
    name: "email address",
    test: (line) => (line.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g) ?? []).some((m) => !allowedMail.test(m)),
  },
];

function loadPersonalRules() {
  const file = [join(homedir(), ".p4deck", "leakwords.txt"), join(homedir(), ".reviewlens", "leakwords.txt")].find(existsSync);
  if (!file) return [];
  return readFileSync(file, "utf8")
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line && !line.startsWith("#"))
    .map((word) => {
      const escaped = word.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      const bounded = /^\w+$/.test(word) ? `\\b${escaped}\\b` : escaped;
      return { name: "personal word list", re: new RegExp(bounded, "i") };
    });
}

const rules = [...genericRules, ...loadPersonalRules()];
const matches = (rule, text) => (rule.test ? rule.test(text) : rule.re.test(text));

function git(args) {
  return execFileSync("git", args, { encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
}

function report(findings, what) {
  if (!findings.length) return;
  console.error(`check-leaks: possible private details in ${what} (content not shown):`);
  for (const f of findings) console.error("  " + f);
  process.exit(1);
}

if (messageFile) {
  const findings = [];
  readFileSync(messageFile, "utf8").split(/\r?\n/).forEach((line, i) => {
    if (line.startsWith("#")) return;
    for (const rule of rules) if (matches(rule, line)) findings.push(`line ${i + 1}: ${rule.name}`);
  });
  report(findings, "the commit message");
  process.exit(0);
}

function listFiles() {
  const out = scanAll ? git(["ls-files"]) : git(["diff", "--cached", "--name-only", "--diff-filter=ACMR"]);
  return out.split("\n").filter(Boolean);
}

function readContent(path) {
  // Staged content is what gets committed, so read it from the index.
  return scanAll ? readFileSync(path, "utf8") : git(["show", `:${path}`]);
}

const binary = /\.(png|jpe?g|gif|ico|jar|zip|gz|woff2?|ttf)$/i;
const findings = [];

for (const path of listFiles()) {
  if (path === "LICENSE") continue;
  for (const rule of rules) {
    if (matches(rule, path)) findings.push(`${path}: path matches ${rule.name}`);
  }
  if (binary.test(path)) continue;
  readContent(path).split(/\r?\n/).forEach((line, i) => {
    for (const rule of rules) {
      if (matches(rule, line)) findings.push(`${path}:${i + 1}: ${rule.name}`);
    }
  });
}

if (!scanAll) {
  // Public commits should carry a noreply address, not a personal one.
  const email = git(["config", "user.email"]).trim();
  if (email && !allowedMail.test(email)) findings.push("git user.email is not a noreply address");
}

report(findings, "staged files");
console.log(`check-leaks: ok (${rules.length} rules)`);
