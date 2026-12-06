---
trigger: always_on
description: Consult and ALWAYS update the graphify knowledge graph at graphify-out/ after every file modification.
---

## graphify

This project has a graphify knowledge graph at `graphify-out/`.

Rules:
- For codebase or architecture questions, when `graphify-out/graph.json` exists, first run `graphify query "<question>"` (CLI) or `query_graph` (MCP). Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts.
- If `graphify-out/wiki/index.md` exists, navigate it instead of reading raw files.
- Read `graphify-out/GRAPH_REPORT.md` only for broad architecture review or when query/path/explain do not surface enough context.
- **MANDATORY — ALWAYS UPDATE:** Every single time you create, edit, or delete any code or project file in this session, you MUST run `graphify update .` BEFORE finishing your turn so `graphify-out/` (`graph.json`, `graph.html`, `GRAPH_REPORT.md`) is always up-to-date. Never leave `graphify-out/` stale.
