---
name: p4-review
description: Review a Perforce changelist and produce a guided walkthrough plus a findings list, checked against the real diff, shown in the P4Deck Review panel in Rider, as a local HTML page or as Markdown. Use only when the user explicitly asks to review, walk through or explain a specific changelist (for example "review CL 1234", "帮我 review 一下 1234"). Do not use it on your own initiative or for general Perforce questions.
---

# Reviewing a Perforce changelist with p4review

`p4review` collects the diff of a changelist from Perforce, checks a review you write against that
diff, and renders it. You write the reasoning; the tool guarantees that every reference points at
real code and that no changed hunk is left out.

## Tool

Run `p4review` if it is on PATH. Otherwise run `node <p4deck>/review/bin/p4review.mjs`, where
`<p4deck>` is a checkout of the P4Deck repository; ask the user for its location if you cannot find
it. Node 22 or later is needed. p4 must be logged in; the tool uses the current P4PORT, P4USER and
P4CLIENT (or P4CONFIG), like p4 itself, so run it from the user's workspace.

## Workflow

1. **Collect.** `p4review collect <change>` writes `~/.p4deck/reviews/<change>/diff.json` and
   prints the number of files and hunks. Never write review files into the workspace.
   Pending changes of the current workspace are read from the local files; changes pending
   elsewhere need a shelf; submitted changes come from the depot.
2. **Read.** `p4review show <dir>` prints every hunk with its id (`h-…`). For a large change, read it
   file by file with `--file <depot path>`. Open the surrounding source when a hunk cannot be
   understood alone (callers, the definition of a changed type, the test of a changed function).
3. **Write** `review.json` next to `diff.json` (format below).
4. **Validate.** `p4review validate <dir>/review.json`. Fix every error and validate again; errors
   name the entry and the reason (unknown hunk, line outside every hunk, hunk not covered,
   duplicate id). Warnings (binary files not mentioned, truncated hunks) are for you to judge.
5. **Deliver** what the user asked for; if they did not say, use the Rider panel when Rider is
   running and fall back to HTML:
   - Rider: `p4review open <dir>/review.json` loads it into the P4Deck Review tab. Clicking an
     entry opens the changelist diff at the referenced line.
   - HTML: `p4review render <dir>/review.json --html <dir>/review.html`, a single self-contained
     page with the diffs, read check boxes and "open in Rider" links.
   - Markdown: `p4review render <dir>/review.json --md <dir>/review.md` for pasting into a chat or
     a code review comment. Add `--no-diffs` for a short version; add `--links` only when the reader
     is the user on this machine (the links go to the local IDE).
   Do not post the review anywhere yourself; give the user the file or the text.
6. **Report** in a few lines: the risk, the findings by severity, and where the output is.

## review.json

```json
{
  "schema": "p4deck.review/v1",
  "change": "1001",
  "title": "Clamp ship speed and replace the trail",
  "summary": "Ships could exceed `MaxSpeed` after a boost. Velocity is now clamped every tick, and the old trail is replaced by a point-based one. Read the clamp first; the trail is self-contained.",
  "risk": "low",
  "chapters": [
    {
      "id": "speed",
      "title": "Speed clamp",
      "intent": "Keep ships under `MaxSpeed` whatever the thrust.",
      "items": [
        {
          "id": "clamp",
          "title": "Clamp after thrust in Tick",
          "importance": "critical",
          "evidence": "from-code",
          "body": "Applied after thrust and before the position update, so a boost can no longer carry over a frame.",
          "anchors": [{ "file": "//depot/main/Source/Game/Ship.cpp", "line": 13 }]
        }
      ]
    }
  ],
  "findings": [
    {
      "id": "size-vs-length",
      "title": "GetSpeed now uses Size()",
      "severity": "question",
      "evidence": "inference",
      "body": "`Size()` and `Length()` look equivalent here. If `Size()` is the squared length, speeds shown in the HUD change. Check the vector type.",
      "anchors": [{ "file": "//depot/main/Source/Game/Ship.cpp", "side": "old", "line": 42 }]
    }
  ],
  "mechanical": { "note": "Include order only.", "hunks": ["h-0123456789"] }
}
```

- `anchors`: `{ "hunk": "h-…" }` for a whole hunk, or `{ "file": "<depot path>", "line": N,
  "endLine": M, "side": "old" | "new" }` for lines. `side` defaults to `new`; use `old` for removed
  lines. A line must fall inside a changed hunk of that file. `{ "file": … }` alone covers all of a
  file's hunks, and is how binary files are mentioned.
- `importance`: `critical` (must read to understand the change) › `important` › `supporting` ›
  `context` (background, no action).
- `severity`: `blocker` (must not be submitted as is) › `major` › `minor` › `nit`; `question` when you
  need the author to answer rather than change something.
- `evidence`: `verified` (you built, ran or tested it), `from-code` (you read it in the code),
  `inference` (a reasoned guess). Be honest; most review statements are `from-code`.
- Every hunk must be cited by an item or a finding, or listed in `mechanical.hunks`.
- Markdown in `summary`, `intent` and `body`: paragraphs, lists, `code`, **bold**, fenced code.

## Figures

Add `figures` when a picture explains the change faster than text. Most changes need none. Pick
the view by what the picture is about:

- **Structure and flow** (calls in a frame, data across modules or threads, a state machine,
  before/after): 2D. `mermaid` for flows and state machines, `svg` when layout matters. A change
  across many systems usually deserves one overview figure.
- **What a graphics feature looks like or how an algorithm behaves** (an X-ray or outline pass,
  dithered fading, a culling volume, a blend or depth trick, a falloff curve on geometry): `demo`,
  a small live rendering the reader can orbit and tweak. This is where 3D earns its place.
- `scene` (3D boxes and arrows) only when the structure really is spatial, such as instances inside
  a camera radius; never for a plain flow.
- `html` (own page and script, sandboxed, offline) for anything else interactive: a 2D canvas
  simulation, a plot of a curve.

```json
"figures": [{
  "id": "xray", "title": "Occluded heroes show through walls", "evidence": "inference", "at": "xray",
  "caption": "Second pass draws the hero only where it is behind something (depth test `greater`).",
  "anchors": [{ "file": "//depot/main/Shaders/XRay.usf", "line": 12 }],
  "demo": {
    "objects": [
      { "id": "floor", "mesh": "plane", "scale": [8, 1, 8], "color": "slate", "passes": ["lit"] },
      { "id": "wall", "mesh": "cube", "position": [0, 1, 0], "scale": [3, 2, 0.2], "color": "amber", "passes": ["lit"] },
      { "id": "hero", "mesh": "capsule", "position": [0, 0.9, -1.2], "scale": [0.8, 1.8, 0.8], "color": "blue",
        "label": "Hero", "passes": ["lit", "xray"] }
    ],
    "materials": {
      "lit": { "fragment": "void main(){ gl_FragColor = vec4(lit(uColor), 1.0); }" },
      "xray": { "fragment": "void main(){ gl_FragColor = vec4(uTint, uStrength * (0.35 + 0.65 * fresnel(2.0))); }",
                "depthTest": "greater", "depthWrite": false, "blend": "alpha" }
    },
    "params": [
      { "name": "uStrength", "label": "Strength", "min": 0, "max": 1, "value": 0.8, "animate": 4 },
      { "name": "uTint", "label": "Tint", "type": "color", "value": "cyan" }
    ],
    "camera": { "position": [3, 2.5, 5], "target": [0, 0.8, -0.5] }
  }
}]
```

**Demo.** Objects use built-in unit meshes (`cube`, `sphere`, `cylinder`, `capsule`, `torus`,
`plane` on y = 0, `quad` facing +z) with `position`, `rotation` (degrees), `scale` and `color`.
Each object is drawn once per material in `passes`: pass 0 of every object first, then pass 1,
so a later pass sees the depth of the whole scene. Materials are GLSL ES 1.0 bodies; the page
declares `uModel`, `uView`, `uProj`, `uCameraPos`, `uLightDir`, `uColor` (the object colour),
`uTime`, `uResolution`, every param, the varyings `vWorldPos`, `vNormal`, `vUV`, and in fragment
shaders the helpers `lit(vec3)`, `fresnel(float)`, `bayer2/4/8(vec2)` (ordered dither thresholds;
pass `gl_FragCoord.xy`) and `hash12(vec2)`. Set `depthTest` (`less`, `lequal`, `greater`, `gequal`,
`equal`, `always`), `depthWrite`, `blend` (`none`, `alpha`, `additive`) and `cull` (`back`, `front`,
`none`) per material. `params` become uniforms with controls: float sliders (`animate`: sweep
period in seconds), `bool` (0 or 1) and `color` (vec3).

- **Model the idea, not the engine.** Reproduce the rule the change implements (the depth
  comparison, the dither threshold, the fade distance) on simple shapes; do not port engine
  shaders. Name params after the real settings (CVars, material parameters) and use their real
  ranges and defaults when the code shows them.
- **Say what is illustrative.** A demo is a model. Set `evidence` to `inference` unless the shader
  logic is the changed code itself, and say in the caption what is simplified.
- **Tie it to code.** Give the figure `anchors` to the shader, CVar or function it models.
  Validation checks them; a figure with none gets a warning. Anchors in figures do not count as
  coverage: every hunk still needs an item, a finding or `mechanical`.
- **Never draw what the code does not do.** A node, an arrow or a pass is a claim like any
  sentence. If part of a figure is a guess, say so in its `note` or caption.
- `at` places the figure under a chapter, item or finding; without it the figure goes in an
  overview before the chapters. HTML shows several views of one figure as tabs (demo first);
  Markdown uses `mermaid` or says to see the HTML.
- `scene`: nodes `{ id, label, position, size?, shape: box|sphere|cylinder|plane, color, opacity,
  note, anchors }`, edges `{ from, to, label, style: solid|dashed }`, `layers` `{ label, y }`,
  `camera`. A node is about 2 × 0.6 × 1 units; translucent nodes (opacity below 1) are volumes
  other nodes sit inside.
- SVG must be self-contained: no scripts, event handlers, `foreignObject` or external links.
- Colours: `#rrggbb` or `blue`, `green`, `amber`, `purple`, `red`, `cyan`, `pink`, `slate`, `gray`.
- Validate, then open the HTML in a browser: a demo shows shader compile errors over the
  picture, and labels should not pile up.

## Writing the review

- **Start from the intent.** The summary says what problem the change solves and the order in
  which to read it. Use the changelist description, but check it against the code.
- **Chapters follow meaning, not files.** Group by feature, symbol or concern; one chapter may span
  several files, and one file may appear in several chapters. Put the change that everything else
  depends on first.
- **Findings are concrete.** Each says where (anchor), what goes wrong and when, the impact, and a
  suggested fix. Do not report style preferences as `major`. Say so when nothing is wrong; an empty
  findings list is a valid result.
- **Never invent code or behaviour.** Quote nothing that is not in the diff or the source you read.
  If you could not check something, mark it `inference` or ask a `question`.
- **Mechanical changes** (renames, formatting, generated files, moved code) go to `mechanical` with
  one note, so the reader can skip them.
- **Write in the user's language.** Keep identifiers, paths and code as they are.
- Keep it proportional: a 3-line fix needs one chapter and a short summary.

## Extending

This skill is project-neutral on purpose. To add rules for your own code base (engine
conventions, performance or threading rules, what counts as a blocker), keep them in a private
skill or instructions file that refers to this one, not in the P4Deck repository.
