<p align="center"><img src="rider-plugin/src/main/resources/icons/toolWindow.svg" width="64" alt="P4Deck"></p>

<h1 align="center">P4Deck</h1>

<p align="center">A P4V-style Perforce workbench for JetBrains Rider.</p>

<p align="center"><b>English</b> · <a href="README.zh-CN.md">简体中文</a></p>

![P4Deck: changelists and a changelist diff](docs/images/overview.png)

The Perforce integration bundled with JetBrains IDEs is built around the IDE's own change tracking:
files opened outside the IDE (by a script, P4V or an AI agent) show up late, there is no way to jump
to a changelist by number, and diffs are a few clicks away. P4Deck asks the Perforce server directly,
the way P4V does, and puts changelists and their diffs one click away.

> Status: early. Developed and tested on Rider 2026.3 on Windows. It only depends on the IntelliJ
> platform, so other JetBrains IDEs may work but are untested.

## Features

**Changelists**
- Pending and Submitted tabs, queried from the server (no local disk scan). Pending changes of
  your workspace refresh every few seconds, so files opened from the command line appear at once.
- Scopes like P4V: this workspace, all my workspaces, everyone; a drop-down switches workspace.
- Filters on description, author, workspace, path or branch, change number, date and shelved state,
  combined with AND or OR. "Author contains" matches part of a user name or full name.
- Submitted shows the newest matches, not just matches among the newest changes: when a filter
  can't be run on the server (a description, "contains", OR), older history is read page by page
  until enough match. A time range (any time, last 24 hours … last year) bounds the search;
  progress shows in the status line and **Stop** keeps what was found so far.
- Icons follow P4V: your changes are red with open files and blue without, other workspaces are
  black, submitted ones grey; a folder badge marks shelved files.
- The usual context menu: new changelist, edit description, move files, shelve / unshelve / delete
  shelf, revert unchanged, revert (whole changelist or single files), submit, delete, file history,
  details.
- Like P4V, a changelist's shelved files are listed after its open files (collapsed until opened);
  single shelved files can be diffed, unshelved or deleted from the shelf.
- **Get Latest Revision** for open files, with P4V's markers: a warning badge on files that are not
  at the head revision and a red question mark on files that need resolving. **Resolve** offers
  Merge… (the IDE's three-way merge), auto-resolve, Accept Source and Accept Target; resolves that
  need no decision (one side changed, or the same change submitted elsewhere) are done right away.
- **Open In** shows a file in P4V's Workspace or Depot tree or in the system file manager.
- **Go to Changelist** by number; the Lookup tab keeps any changelist at hand.

**Diffs**
- A whole changelist opens as one diff tab, file after file. For pending changes the right side is
  the real workspace file, so Go to Declaration, Find Usages and Rider's semantic highlighting work.
- Jumping into another file of the changelist opens that file's diff; **Back / Forward** return to
  where the jump started. The file a diff shows is selected in the P4Deck tab and the Project view.
- **Open Source File** from the diff (either side) or its tab opens the workspace file at that line.
- A **P4Deck** submenu on editors, their tabs and the Project view: **Open in Pending Changelist**
  selects the file in the Pending tab and opens its changelist diff.
- Enclosing scopes stay pinned at the top; **Changed Symbols** lists the functions and types touched.
- **Compare with Revision…** diffs a file against any revision in its history, from the changelist
  menu, the editor, its tab or the project view. Compare with Have / Head are there too.

<img src="docs/images/diff.png" alt="A changelist diff: the base revision on the left, the workspace file on the right" width="900">

**Swarm reviews**
- When the server sets `P4.Swarm.URL` (as P4V expects), changelists in review get a badge:
  needs review, needs revision, approved or closed.
- Open Review in Browser, **Update Review** (re-shelve and add a version, like P4V) and Request
  Review. Requests use the logged-in Perforce user and ticket; there is nothing else to configure.
- Like P4V, Update Review only re-shelves: Swarm's server trigger turns the shelve into a new
  version. The shelve is sent with P4V's program name (`-zprog=P4V`), because some servers only
  act on shelves that come from P4V.

<img src="docs/images/swarm-menu.png" alt="Swarm submenu on a changelist in review" width="480">

**Reviews with an AI agent** – see [Reviewing changelists](#reviewing-changelists) below.
- A **Review** tab shows a review written by an agent: findings by severity, a walkthrough in
  chapters, and the mechanical changes to skip. Double-click an entry to open the changelist diff
  at that line; tick entries off as you read them.

**Endpoints for tools and agents**, on the IDE's built-in web server (port 63342 by default):

| Request | Does |
| --- | --- |
| `GET /api/p4deck/open?path=<depot or local path>&line=<n>` | Opens a file at a line |
| `GET /api/p4deck/diff?cl=<n>&path=<file>&line=<n>&side=old\|new` | Opens a changelist diff at a file and line |
| `GET /api/p4deck/change?cl=<n>` | Shows a changelist in the tool window |
| `GET /api/p4deck/swarm?cl=<n>` | Returns the changelist's Swarm review as JSON |
| `POST /api/p4deck/swarm?cl=<n>&action=update` | Re-shelves and updates its review |
| `POST /api/p4deck/swarm?cl=<n>&action=request` | Shelves and requests a review |
| `POST /api/p4deck/review` | Shows a review (`{review, diff}`, as sent by `p4review open`) in the Review tab |

Requests from web pages go through the IDE's origin check. Paths are resolved through Perforce, so
only files mapped in the current workspace can be opened.

P4Deck runs alongside the bundled Perforce plugin; keep that one for check-out on edit.

## Reviewing changelists

[`review/`](review) holds `p4review`, a small command-line tool (Node 22+, no dependencies), and
[`skills/p4-review`](skills/p4-review/SKILL.md) an agent skill that uses it. Ask your agent to
"review CL 1234" and it:

1. collects the changelist's diff from Perforce (`p4review collect 1234`), with an id per hunk;
2. writes a review: the intent, chapters that walk through the change in reading order, findings
   with severity and evidence, and the mechanical hunks to skip;
3. validates it (`p4review validate`): every reference must point at a changed line, and every
   hunk must be covered, so nothing is skipped silently;
4. shows it in the Review tab (`p4review open`), as one self-contained HTML page
   (`p4review render --html`) or as Markdown for a chat or review comment (`p4review render --md`).

Reviews can carry **figures** tied to the code. Structure and flow are 2D: Mermaid diagrams (also
in Markdown) and SVG. A graphics feature or algorithm can come with a live **demo**: built-in
meshes drawn with GLSL materials (several passes, depth test, blending, culling) and sliders for
its parameters, so a reader can see an X-ray pass, a dither fade or a culling radius at work and
tweak it. There are also 3D diagrams (nodes, layers, animated data flow) and sandboxed interactive
HTML. Everything is drawn by a small WebGL runtime inside the page, with no dependencies or
network. The Review tab lists one node per changelist (also reachable with **Show Review
Walkthrough** in the changelist menu); entries are ticked off one by one. In Rider, entries and chapters with figures carry a small mark and show them below their
text, and **Open in editor** shows them large in an editor tab; figures that belong to no entry
sit under one Figures node. Nothing changes when a review
has no figures.

Files go to `~/.p4deck/reviews/<change>/`, never into the workspace.

```shell
npm install -g ./review          # or run node review/bin/p4review.mjs
cp -r skills/p4-review ~/.claude/skills/   # or wherever your agent reads skills
```

The skill is deliberately project-neutral. Keep rules for your own code base in a private skill
that builds on it. Formats: [`review/schema`](review/schema).

## Install

1. Install P4Deck from [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37133-p4deck):
   click **Install to IDE** on the plugin page, or search for P4Deck in Rider's
   **Settings | Plugins | Marketplace**. Updates then arrive like any other plugin's.
   - Without Marketplace access: download `p4deck-rider-<version>.zip` from
     [Releases](../../releases) and use **Settings | Plugins | ⚙ | Install Plugin from Disk…**.
     A plugin installed from disk is not updated automatically.
2. Restart Rider.
3. Make sure the `p4` command-line client is on `PATH` and the project has a Perforce connection
   (`P4CONFIG`, `p4 set` or environment variables), then open the **P4Deck** tool window.

## Build

Requirements: a local Rider installation (2026.3 or later; its bundled JBR works as the JDK).

```shell
cd rider-plugin
./gradlew buildPlugin -PriderPath=<path to Rider installation>
```

`p4review` is tested with `cd review && npm test`.

The zip is written to `rider-plugin/build/distributions/`. `./gradlew runIde -PriderPath=...`
starts a sandboxed Rider with the plugin; `-PrunIdeProject=<folder>` opens a project in it.
`riderPath` can also be set once in `~/.gradle/gradle.properties`.

## Contributing

Issues and pull requests are welcome. Enable the repository hooks once:

```shell
git config core.hooksPath .githooks
```

The hooks run `scripts/check-leaks.mjs`, which rejects absolute local paths, private hosts, email
addresses and a non-noreply commit email, plus any words you list in `~/.p4deck/leakwords.txt`
(kept outside the repository). Test data must be invented, for example `//depot/main/...`.

## License

[Apache License 2.0](LICENSE)
