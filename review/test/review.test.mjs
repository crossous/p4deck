import { test } from "node:test";
import assert from "node:assert/strict";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { parseHunks, parseDescribeDiff, hunkId, hunkCovers, firstChange } from "../src/udiff.mjs";
import { collect } from "../src/collect.mjs";
import { validate } from "../src/validate.mjs";
import { renderHtml, renderFigurePages, figurePageName } from "../src/render-html.mjs";
import { renderMarkdown, renderDiffText } from "../src/render-md.mjs";
import { markdownToHtml } from "../src/markdown.mjs";

const here = dirname(fileURLToPath(import.meta.url));
process.env.P4REVIEW_P4 = join(here, "fixtures", "mock-p4.mjs");
const D = "//depot/main/Source/Game/";

test("parses hunk headers, including omitted counts", () => {
  const hunks = parseHunks("//d/a.cpp", ["@@ -3 +3,2 @@", "-a", "+b", "+c", "\\ No newline at end of file"]);
  assert.equal(hunks.length, 1);
  assert.deepEqual([hunks[0].oldStart, hunks[0].oldLines, hunks[0].newStart, hunks[0].newLines], [3, 1, 3, 2]);
  assert.deepEqual(hunks[0].lines, ["-a", "+b", "+c"]);
});

test("hunk ids depend on content, not position", () => {
  const a = parseHunks("//d/a.cpp", ["@@ -1,2 +1,2 @@", " x", "-y", "+z"])[0];
  const b = parseHunks("//d/a.cpp", ["@@ -90,2 +95,2 @@", " x", "-y", "+z"])[0];
  const c = parseHunks("//d/b.cpp", ["@@ -1,2 +1,2 @@", " x", "-y", "+z"])[0];
  assert.equal(a.id, b.id);
  assert.notEqual(a.id, c.id);
  assert.match(a.id, /^h-[0-9a-f]{10}$/);
  assert.equal(a.id, hunkId("//d/a.cpp", [" x", "-y", "+z"]));
});

test("identical hunks in one file get ids of their own", () => {
  const hunks = parseHunks("//d/a.cpp", [
    "@@ -1,2 +1,2 @@", " x", "-y", "+z",
    "@@ -40,2 +40,2 @@", " x", "-y", "+z",
    "@@ -80,2 +80,2 @@", " x", "-y", "+z",
  ]);
  const base = hunkId("//d/a.cpp", [" x", "-y", "+z"]);
  assert.deepEqual(hunks.map((h) => h.id), [base, `${base}-2`, `${base}-3`]);
});

test("line ranges and first change", () => {
  const h = parseHunks("//d/a.cpp", ["@@ -10,3 +10,4 @@", " a", "+b", " c", " d"])[0];
  assert.ok(hunkCovers(h, "new", 13));
  assert.ok(!hunkCovers(h, "new", 14));
  assert.ok(hunkCovers(h, "old", 12));
  assert.deepEqual(firstChange(h), { side: "new", line: 11 });
});

test("splits describe output per file", () => {
  const m = parseDescribeDiff("==== //d/a.cpp#2 (text) ====\n\n@@ -1 +1 @@\n-a\n+b\n\n==== //d/b.png#1 (binary) ====\n\n");
  assert.equal(m.get("//d/a.cpp").length, 1);
  assert.equal(m.get("//d/b.png").length, 0);
});

test("collects a submitted change: edits, adds, deletes and binaries", () => {
  const diff = collect("1001");
  assert.equal(diff.kind, "submitted");
  const byName = Object.fromEntries(diff.files.map((f) => [f.depotPath.split("/").pop(), f]));
  assert.equal(byName["Ship.cpp"].hunks.length, 2);
  assert.equal(byName["Ship.cpp"].baseRev, 3);
  assert.ok(byName["Trail.cpp"].hunks[0].lines.every((l) => l.startsWith("+")));
  assert.ok(byName["OldTrail.cpp"].hunks[0].lines.every((l) => l.startsWith("-")));
  assert.equal(byName["ship_icon.png"].binary, true);
});

test("collects a pending change of this workspace from the workspace files", () => {
  const diff = collect("1002");
  assert.equal(diff.kind, "pending");
  const score = diff.files.find((f) => f.depotPath.endsWith("Score.cpp"));
  const combo = diff.files.find((f) => f.depotPath.endsWith("Combo.cpp"));
  assert.equal(score.hunks.length, 1);
  assert.equal(score.baseRev, 2);
  assert.equal(combo.hunks[0].newLines, 5);
});

function sampleReview(diff) {
  const ship = diff.files.find((f) => f.depotPath.endsWith("Ship.cpp"));
  const trail = diff.files.find((f) => f.depotPath.endsWith("Trail.cpp"));
  const old = diff.files.find((f) => f.depotPath.endsWith("OldTrail.cpp"));
  return {
    schema: "p4deck.review/v1", change: "1001", title: "Clamp ship speed, new trail", risk: "low",
    summary: "Clamps velocity each tick and replaces the old trail.",
    chapters: [{
      id: "speed", title: "Speed clamp", intent: "Keep ships under `MaxSpeed`.",
      items: [{ id: "clamp", title: "Clamp in Tick", importance: "important", evidence: "from-code", body: "Applied **after** thrust.", anchors: [{ file: ship.depotPath, line: 13 }] }],
    }, {
      id: "trail", title: "Trail", items: [{ id: "new-trail", title: "New Trail", importance: "supporting", evidence: "from-code", anchors: [{ hunk: trail.hunks[0].id }, { file: old.depotPath }, { file: `${D}ship_icon.png` }] }],
    }],
    findings: [{ id: "f1", title: "Size() vs Length()", severity: "question", evidence: "inference", body: "Same result?", anchors: [{ file: ship.depotPath, side: "old", line: 42 }] }],
    mechanical: { note: "None", hunks: [] },
  };
}

test("a complete review validates", () => {
  const diff = collect("1001");
  const r = validate(sampleReview(diff), diff);
  assert.deepEqual(r.errors, []);
  assert.equal(r.stats.covered, r.stats.hunks);
});

test("validation reports bad references, missing coverage and duplicates", () => {
  const diff = collect("1001");
  const review = sampleReview(diff);
  review.findings[0].anchors = [{ hunk: "h-0000000000" }];
  review.chapters[0].items[0].anchors = [{ file: review.chapters[0].items[0].anchors[0].file, line: 300 }];
  review.chapters[1].items[0].id = "clamp";
  review.risk = "huge";
  const { errors } = validate(review, diff);
  const text = errors.join("\n");
  assert.match(text, /h-0000000000 is not in the diff/);
  assert.match(text, /:300 \(new side\) is outside every changed hunk/);
  assert.match(text, /id "clamp" is already used/);
  assert.match(text, /review.risk/);
  assert.match(text, /coverage: hunk h-/);
});

test("stale hunks are reported against a fresh collection", () => {
  const diff = collect("1001");
  const current = structuredClone(diff);
  current.files[0].hunks[0].id = "h-ffffffffff";
  const { warnings } = validate(sampleReview(diff), diff, { current });
  assert.ok(warnings.some((w) => w.startsWith("stale:")));
});

test("renders HTML and Markdown", () => {
  const diff = collect("1001");
  const review = sampleReview(diff);
  const html = renderHtml(review, diff);
  assert.match(html, /<title>Change 1001: Clamp ship speed, new trail<\/title>/);
  assert.match(html, /api\/p4deck\/diff\?cl=1001&amp;path=%2F%2Fdepot/);
  assert.match(html, /class="tag sev-question"/);
  assert.doesNotMatch(html, /<script src=|<link /);
  const md = renderMarkdown(review, diff);
  assert.match(md, /### \[question\] Size\(\) vs Length\(\)/);
  assert.match(md, /```diff/);
  assert.doesNotMatch(md, /localhost/);
  assert.match(renderMarkdown(review, diff, { links: true }), /localhost:63342/);
  assert.match(renderDiffText(diff), /--- h-[0-9a-f]{10} @@ -10,6 \+10,7 @@/);
});

test("markdown subset escapes HTML", () => {
  assert.equal(markdownToHtml("a <b> `x<y>`"), "<p>a &lt;b&gt; <code>x&lt;y&gt;</code></p>");
  assert.match(markdownToHtml("- one\n- two"), /<ul><li>one<\/li><li>two<\/li><\/ul>/);
  assert.doesNotMatch(markdownToHtml("[x](javascript:alert(1))"), /href/);
});

function withFigures(diff) {
  const review = sampleReview(diff);
  const ship = diff.files.find((f) => f.depotPath.endsWith("Ship.cpp"));
  review.figures = [{
    id: "flow", title: "Where speed is clamped", evidence: "from-code", at: "speed",
    caption: "Thrust feeds the clamp before the move.",
    mermaid: "flowchart LR\n  Thrust --> Clamp --> Move",
    svg: '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10"/></svg>',
    scene: {
      layers: [{ label: "Game thread", y: 0 }],
      nodes: [
        { id: "thrust", label: "Thrust", position: [-3, 0.5, 0], color: "blue" },
        { id: "clamp", label: "Clamp <MaxSpeed>", position: [0, 0.5, 0], color: "#10b981", note: "See `Tick`.", anchors: [{ file: ship.depotPath, line: 13 }] },
        { id: "move", label: "Move", position: [3, 0.5, 0], shape: "sphere" },
      ],
      edges: [{ from: "thrust", to: "clamp", label: "velocity" }, { from: "clamp", to: "move", style: "dashed" }],
    },
  }];
  return review;
}

test("figures validate, and their anchors do not count as coverage", () => {
  const diff = collect("1001");
  const review = withFigures(diff);
  assert.deepEqual(validate(review, diff).errors, []);
  // A hunk cited only by a figure is still uncovered.
  const ship = diff.files.find((f) => f.depotPath.endsWith("Ship.cpp"));
  review.chapters[0].items[0].anchors = [{ file: `${D}ship_icon.png` }];
  assert.ok(validate(review, diff).errors.some((m) => m.startsWith("coverage: hunk h-") && m.includes(ship.depotPath)));
});

test("figure errors: views, scene references, unsafe SVG, placement", () => {
  const diff = collect("1001");
  const review = withFigures(diff);
  const fig = review.figures[0];
  fig.at = "nowhere";
  fig.svg = '<svg onload="alert(1)"><script>alert(1)</script></svg>';
  fig.scene.edges.push({ from: "clamp", to: "ghost" });
  fig.scene.nodes[2].position = [1, 2];
  fig.scene.nodes[0].anchors = [{ hunk: "h-0000000000" }];
  review.figures.push({ id: "empty", title: "Nothing", evidence: "inference" });
  const text = validate(review, diff).errors.join("\n");
  assert.match(text, /figures\[0\]\.at: "nowhere"/);
  assert.match(text, /figures\[0\]\.svg: must not contain <script>/);
  assert.match(text, /figures\[0\]\.svg: must not contain event handler/);
  assert.match(text, /edges\[2\]\.to: "ghost" is not a node/);
  assert.match(text, /nodes\[2\]\.position: must be \[x, y, z\]/);
  assert.match(text, /nodes\[0\]\.anchors\[0\]: hunk h-0000000000 is not in the diff/);
  assert.match(text, /figures\[1\]: needs at least one view/);
});

test("renders figures: 3D scene with viewer, tabs, Mermaid in Markdown", () => {
  const diff = collect("1001");
  const review = withFigures(diff);
  const html = renderHtml(review, diff);
  assert.match(html, /<div class="scene" data-scene="flow"/);
  assert.match(html, /<script type="application\/json" id="scene-data-flow">/);
  assert.match(html, /new Viewer\(root/);
  assert.match(html, /data-view="svg"/);
  // Labels and notes are escaped, and "<" cannot end the data script early.
  const data = html.split('id="scene-data-flow">')[1].split("</script>")[0];
  assert.doesNotMatch(data, /</);
  assert.ok(JSON.parse(data).nodes[1].info.includes("&lt;MaxSpeed&gt;"));
  assert.match(JSON.parse(data).nodes[1].info, /Open in IDE/);
  assert.doesNotMatch(html, /<script src=|<link /);
  // No viewer when there is no scene.
  assert.doesNotMatch(renderHtml(sampleReview(diff), diff), /new Viewer/);
  const md = renderMarkdown(review, diff);
  assert.match(md, /```mermaid\nflowchart LR/);
  delete review.figures[0].mermaid;
  assert.match(renderMarkdown(review, diff), /\*Figure: Where speed is clamped \(see the HTML version/);
});

/** An X-ray demo: the hero is drawn lit, then again where it is hidden, with depth test "greater". */
const XRAY_DEMO = {
  objects: [
    { id: "floor", mesh: "plane", scale: [8, 1, 8], color: "slate", passes: ["lit"] },
    { id: "wall", mesh: "cube", position: [0, 1, 0], scale: [3, 2, 0.2], color: "amber", passes: ["lit"] },
    { id: "hero", mesh: "capsule", position: [0, 0.9, -1.2], scale: [0.8, 1.8, 0.8], color: "blue", label: "Hero", passes: ["lit", "xray"] },
  ],
  materials: {
    lit: { fragment: "void main(){ gl_FragColor = vec4(lit(uColor), 1.0); }" },
    xray: {
      fragment: "void main(){ gl_FragColor = vec4(uXrayColor, uStrength * (0.35 + 0.65 * fresnel(2.0))); }",
      depthTest: "greater", depthWrite: false, blend: "alpha",
    },
  },
  params: [
    { name: "uStrength", label: "Strength", min: 0, max: 1, value: 0.8, animate: 4 },
    { name: "uXrayColor", label: "Colour", type: "color", value: "cyan" },
  ],
  camera: { position: [3, 2.5, 5], target: [0, 0.8, -0.5] },
};

test("demo figures: validated, rendered with the runtime, described in Markdown", () => {
  const diff = collect("1001");
  const review = withFigures(diff);
  review.figures[0].demo = structuredClone(XRAY_DEMO);
  assert.deepEqual(validate(review, diff).errors, []);
  const html = renderHtml(review, diff);
  assert.match(html, /<div class="demo" data-demo="flow"/);
  assert.match(html, /data-view="demo" class="on"/);
  const data = JSON.parse(html.split('id="demo-data-flow">')[1].split("</script>")[0]);
  assert.equal(data.params[1].value, "#06b6d4");
  assert.equal(data.objects[2].color, "#3b82f6");
  assert.match(html, /new Demo\(root/);

  const bad = review.figures[0].demo;
  bad.objects[2].passes.push("ghost");
  bad.objects[0].mesh = "teapot";
  bad.materials.xray.depthTest = "sometimes";
  bad.materials.lit.fragment = "gl_FragColor = vec4(1.0);";
  bad.params.push({ name: "uTime", min: 0, max: 1, value: 2 });
  const text = validate(review, diff).errors.join("\n");
  assert.match(text, /objects\[2\]\.passes: "ghost" is not a material/);
  assert.match(text, /objects\[0\]\.mesh: must be one of/);
  assert.match(text, /materials\.xray\.depthTest: must be one of/);
  assert.match(text, /materials\.lit\.fragment: must be a GLSL fragment shader body/);
  assert.match(text, /params\[2\]\.name: "uTime" is declared by the runtime/);
  assert.match(text, /params\[2\]: a float parameter needs/);
});


test("figure pages for the IDE: one per place, entry links the IDE can catch", () => {
  const diff = collect("1001");
  assert.deepEqual(renderFigurePages(sampleReview(diff), diff), {});
  const review = withFigures(diff);
  review.figures.push({ id: "xray", title: "X-ray", evidence: "inference", demo: structuredClone(XRAY_DEMO) });
  const pages = renderFigurePages(review, diff);
  assert.deepEqual(Object.keys(pages).sort(), ["", "speed"]);
  assert.match(pages.speed, /data-scene="flow"/);
  assert.match(pages.speed, /http:\/\/p4deck\.local\/entry\/i-clamp/);
  assert.doesNotMatch(pages.speed, /data-demo=/);
  assert.match(pages[""], /data-demo="xray"/);
  assert.match(pages[""], /new Demo\(root/);
  assert.match(pages[""], /:root\.dark\{--bg:/);
  assert.equal(figurePageName(""), "overview.html");
  assert.equal(figurePageName("a.b/c"), "at-a_b_c.html");
});
