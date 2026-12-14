# WorktreeEngine, retired by MRC-49 (#557, 2026-12-14)

This is the TLA+ model of wta's first design, in which the engine proved no
work was lost before it deleted anything (MRC-27 through MRC-47; its owners
were the step-1 through step-2d reviews). The owner replaced that design with
announce-then-delete
(`results/epic-monorepo-cache/design/announce-then-delete.md`), which
`specs/program_model/AnnounceThenDelete.tla` models. MRC-49 deleted the code
this module described.

The files are as they stood at retirement. `slice_models.rows.yaml` holds the
manifest rows that declared them. The last full run was 20/20 as declared at
94d257c5 (`results/epic-monorepo-cache/review/step-2d/model/tlc.txt`).
