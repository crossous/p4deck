# Changelog

The section of the version being built becomes the plugin's change notes.

## 0.3.2

- Submitted: scrolling near the end of the list loads the next page; a Load More button does the
  same, and Stop keeps the place to continue from.
- Builds for all JetBrains IDEs (P4Deck uses platform APIs only), with a plugin icon and a fuller
  description.

## 0.3.0

- Swarm Update Review re-shelves the changelist like P4V, and Swarm's server trigger builds the new
  version; the shelve is sent with P4V's program name, which some servers require.
- Swarm tasks can be cancelled and report failures.
- Submitted: a time range (any time, last 24 hours, week, month, quarter or year).
- Submitted: filters the server can't run search older history page by page; progress and Stop.

## 0.2.0

- AI-assisted changelist review: a Review tab with findings, chapters and mechanical changes,
  read check boxes, and double-click to the exact diff line.
- Review figures: Mermaid, SVG, 3D diagrams and WebGL demos, inline or in an editor tab.
- The `p4review` CLI and the `p4-review` agent skill.
- REST: `POST /api/p4deck/review`, and `side=old|new` on `/api/p4deck/diff`.

## 0.1.0

- Pending and Submitted changelists queried from the server, with P4V-style icons, scopes and filters.
- Whole-changelist diffs on the real workspace file, with Back / Forward, pinned scopes and
  Changed Symbols.
- Compare with Have, Head or any revision.
- Swarm review badges, Update Review and Request Review.
- Local HTTP endpoints (`/api/p4deck/...`) for tools and agents.
