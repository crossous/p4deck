# Agent guide

P4Deck is an open-source project. Everything committed here must be generic.

## Hard rules

- Never commit names, hosts, depot paths, changelist numbers, file paths, screenshots or code from
  any private project or machine. Test data and demo content must be invented (for example
  `//depot/main/...`, users `alice` / `bob`).
- Never write absolute local paths in code, docs or build files. Machine-specific values go in
  `~/.gradle/gradle.properties`.
- Commits use a GitHub noreply email. Run `node scripts/check-leaks.mjs` before committing; the
  pre-commit and commit-msg hooks (`git config core.hooksPath .githooks`) do this too.
- Swarm and Perforce tickets are secrets: never log, print or store them.

## Layout

- `rider-plugin/` – the plugin (package `dev.p4deck`), built with the IntelliJ Platform Gradle
  Plugin 2.x against a local Rider installation (`-PriderPath=...`).
  - `p4/` – runs the `p4` CLI with `-ztag -Mj` and parses JSON records. All queries go to the server;
    nothing scans the workspace.
  - `ui/` – the P4Deck tool window, changelist menus and dialogs.
  - `diff/` – changelist and revision diffs (base revision via `p4 print`, right side is the local
    document), diff navigation history, pinned scopes, Changed Symbols.
  - `swarm/` – Swarm review look-up, update and request through Swarm's REST API.
  - `actions/` – IDE actions (Go to Changelist, Compare with Have / Head / Revision).
  - `rest/` – handlers on the IDE's built-in web server (`/api/p4deck/...`).
  - `review/` – the Review tab: model of the review files, panel, read state.
- `review/` – `p4review`, the review CLI (Node 22+, plain ESM JavaScript with `// @ts-check`, no
  dependencies). `collect` writes diff.json, `validate` checks a review.json against it, `render`
  writes HTML / Markdown, `open` posts to `/api/p4deck/review`. Formats in `review/schema/`; tests
  use a fake p4 (`test/fixtures/mock-p4.mjs`, selected with `P4REVIEW_P4`).
- `skills/p4-review/` – the agent skill that drives `p4review`. Keep it project-neutral.
- `scripts/check-leaks.mjs` – the leak check run by the git hooks.
- `CHANGELOG.md` – one section per version; the section of the version being built becomes the
  plugin's change notes on JetBrains Marketplace.
- `docs/images/` – README screenshots, taken from an invented demo project only.

## Build and check

```shell
cd rider-plugin
./gradlew buildPlugin test
./gradlew runIde
cd ../review
npm test
```

## Release

1. Bump `version` in `rider-plugin/build.gradle.kts` and `review/package.json`, and add its
   `CHANGELOG.md` section.
2. Merge to `main`, then push a `v<version>` tag. The `plugin` workflow builds, verifies, signs and
   uploads the plugin to JetBrains Marketplace (secrets `P4DECK_CERTIFICATE_CHAIN`,
   `P4DECK_PRIVATE_KEY`, `P4DECK_PRIVATE_KEY_PASSWORD`, `P4DECK_PUBLISH_TOKEN`).
3. Create the GitHub release with the zip from that workflow.
