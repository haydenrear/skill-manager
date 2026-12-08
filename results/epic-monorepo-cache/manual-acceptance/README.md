# Manual acceptance: epic monorepo-cache (#463)

A person-and-agent pass over the integrated epic: the caches, `skt ticket new`,
both mono-repo cases, the session hooks, and a set of deliberate wrong turns.
Nothing was fixed. No product code, test, graph or spec was changed.
Machine-readable rows are in [`findings.yaml`](findings.yaml).

**Result: 14 findings.** One loses an operator's edit, two leave an untrue
record, four refuse a valid use, five confuse, two are documentation. The core
promises held: proof-before-delete on trees, one commit per publish, custody at
close-out, moon cache hits across worktrees, an interrupted `cache apply`
recovering on rerun, and one SessionStart hook per session when each home has
its own agent directories.

## Summary

| id | scenario | severity | finding | introduced by |
| --- | --- | --- | --- | --- |
| MAN-1 | 1, 2 | refuses valid use | A cloned home keeps a skill-script wrapper whose tree was left out; `build` says "already current" and `home verify` passes | pre-epic; surfaced by MRC-8, MRC-11 |
| MAN-2 | 1 | data loss (low) | `cache apply` to `none` deletes, and to `lazy` overwrites, a hand-edited `bin/cli` entry point with no proof and no kept-aside copy | MRC-11 |
| MAN-3 | 3 | wrong record | A child home holding worktrees: `cache describe`, `cache report`, `applied-shape.json` and `skt status` say `repos private`; `repo show` says shared | MRC-10 |
| MAN-4 | 4 | wrong record | Case-1 `project resolve` records the mono-repo but does not project its member until a later `sync` | MRC-12 |
| MAN-5 | 3 | refuses valid use | The remedy printed for a link-held repository (`cache set repos shared`) changes nothing; only `repo release` then `install` works | MRC-10 |
| MAN-6 | 6 | refuses valid use | `home clone` to `<home>-x` fails verification: the source root is matched as a string prefix | MRC-17 |
| MAN-7 | 3 | refuses valid use | `skt moon` refuses without a home CLI pin, and the fix it prints uses `--root`, which is not an option | pre-epic plugin text; surfaced by MRC-13 |
| MAN-8 | 6 | confusing | After the parent moves, the first `cache apply` in a link child fails on uv-tools and npm because `pm` is reshaped last; the second run succeeds | MRC-11 |
| MAN-9 | 3 | confusing | `home clone` prints "repos private ... worktree (shared)" and "nothing to link ... link (link)" | MRC-10 |
| MAN-10 | 4 | confusing | Case-1 `repo publish` lists 4403 home files as changed paths outside the members | MRC-12 |
| MAN-11 | 5 | confusing | `refresh-plugins` with user-scope agent variables exported enables every home's plugin copy at user scope; nothing prunes or flags them | MRC-4 |
| MAN-12 | 6 | confusing | An install killed mid-way is recorded, half provisioned and unprojected; rerunning install refuses, `sync <unit>` recovers | pre-epic |
| MAN-13 | 4, 7 | doc | "A project that is a mono-repo declares nothing", but `project resolve` requires `skill-project.toml` | MRC-12 |
| MAN-14 | 2, 7 | doc | "`full` (the default) builds everything in the new home"; it builds nothing | MRC-14 (skt help: MRC-8) |

Exact commands, expected and actual text, attribution evidence, and the
automated layer that should have caught each one are in `findings.yaml`.

## Why the automated layers missed them

- **Fixtures that never run the tool.** The cache graphs use a fixture whose
  `on_path` never resolves, and assert on tree shape and store entries. No node
  executes every `bin/cli` entry of a fresh clone (MAN-1, MAN-14).
- **One surface per node.** `cache describe` and `repo show` are each asserted,
  never compared in one home (MAN-3). The agent directory is not read after a
  case-1 resolve (MAN-4).
- **Refusals asserted, remedies not followed.** Nodes check that a refusal
  appears and its exit code; none runs the command the refusal prints (MAN-5,
  MAN-7, MAN-8). A plugin unit test asserts the wrong `--root` text verbatim.
- **Tidy directories.** Graph homes live in unrelated temp directories with
  per-home agent directories, so a prefix-named destination (MAN-6), a project
  home inside the published repository (MAN-10) and an inherited
  `CLAUDE_CONFIG_DIR` (MAN-11) never occur.
- **Summary lines and prose are unread.** Graphs assert on `--json` and the
  filesystem (MAN-9, MAN-13, MAN-14).

## What passed

**1. Caches, new user.** Install with skill-script, pip and npm tools;
`cache describe` and `cache report`; clone under default, cheap and a project
`[cache]` shared; build refused in a link home with a usable remedy; `none`
refused where a tool needs the class; `cache set` / `cache profile`, then
`--dry-run`, then apply matched the dry run; a second apply changed nothing;
`cache store list` and `prune` (dry and real); deleting a worktree home left
the parent intact; an added file and an edited file inside a tree each refused
the delete.

**2. `skt ticket new`.** Default and `--cache-profile cheap` both made a
working ticket home; cheap linked the parent's trees; `skt status` showed the
cache line; `ticket close` refused with an unpublished unit edit; closing the
cheap ticket left the parent's trees intact; `sweep` dry run listed the right
homes.

**3. Mono-repo, case 2.** Install from a bare remote; `repo list`, `show`,
`env`; qualified names; member-level sync, uninstall and upgrade refused with
the repository named; an ambiguous bare name refused; children as shared, link
and private; `repo provision`; a moon cache hit in a second worktree with no
rebuild; `--cache none` rebuilt each time; a link home read the store without
writing it; publish dry run equalled publish; exactly one commit, and no second
commit on republish; upstream member add and remove arrived by `sync`;
`derive --check` went stale after a hand commit; `home close-out` refused for
an unmerged commit and for an ignored file; `home sync` merged; `repo release`
refused, and `--force` named the file it discarded; uninstall refused while
worktrees, linkers or unpushed commits existed.

**4. Mono-repo, case 1.** The home held no copy of the repository (60K); the
build hit the cache; publish made one commit.

**5. Hooks.** With per-home agent directories, the report showed one
SessionStart and one PostToolUse registration for claude and codex from the
root, the project and the worktree. The hook script run by hand from the root,
project, worktree and a worktree subdirectory printed the right home and tier
each time, including from the subdirectory, where Claude loads the root's
plugin copy but the hook still resolves the worktree home.

**6. Wrong turns.** Not-a-home, bad profile, `units link`, `repos lazy`, an
unknown class, link with no parent, and cheap at the root were each refused
clearly. A renamed parent was described correctly ("link cannot be honoured
here") and `home verify` named the dangling links. `cache apply` killed
mid-reshape left a journal and the next run recovered. Two homes building the
same store key at once produced one entry, with no staging leftovers. A
manifest with a missing member path or a recursive glob was refused at install;
a wrong-shaped `[agent]` table installed, with each bad key listed under
`problems`. Offline `repo provision` failed with npm's error, changed nothing,
and `repo show` said the runner was not provisioned.

**7. Docs as a newcomer.** `docs/cache-description.md` and
`docs/shared-store.md` matched behaviour except where MAN-1 and MAN-2 say
otherwise. `docs/mono-repo.md` matched except MAN-13 and the missing
link-to-checkout path (MAN-5).

## Not exercised

- A real Claude Code or Codex session start. The hook script was run by hand
  and registrations were read from `refresh-plugins --report`.
- GitHub: every remote was a local bare repository, so `repo publish` opening a
  pull request was not run.
- `skt ticket sweep --yes`, and closing ticket T-1 after `home sync`.
- A gitignored file in a primary checkout followed by `repo release`.
- Gemini beyond directory creation.
- `link` and `shared` across filesystems or volumes; everything was on one APFS
  volume.
- Linux. macOS only.
- The plugin as published: installing it needed credentials for a private
  repository it references, so the test used a copy with those three
  references removed, and the install reported import violations for the
  missing skill.
- Commits after `7d8a01dc` (the attribution record and #503, MRC-20 evals).
- Disk-full and permission failures in the shared store.

## Environment

| | |
| --- | --- |
| tested commit | skill-manager `7d8a01dc` on `epic/monorepo-cache` |
| plugin | tla-spec-dev `d84992f8` on `epic/monorepo-cache` |
| date | 2026-12-08 |
| tester | Claude Fable 5.2, as operator and as agent, driving the raw build |
| host | macOS 27.2.1, arm64, APFS |
| host load | 1-minute load average 15 to 25 for most of the pass, about 8 at the end |
| java / jbang | Java 21 / jbang 0.137.0 |
| uv | host 0.13.7; bundled 0.4.18 |
| node | host 25.6.1; bundled 22.9.0 |
| moon | 2.6.8 (npm `@moonrepo/cli`) |
| git / python | 2.54.0 / 3.11 (for skt) |
| Claude Code CLI | 2.1.337 |

Everything ran in a scratch directory: two scratch root homes, project and
worktree homes, local bare remotes, a scratch shared store and scratch agent
directories. The real homes, agent directories and caches were not written.
Two side effects fell outside scratch: the gateway bootstrap created
`virtual-mcp-gateway/.venv` (gitignored) in the epic worktree, and install logs
went to the system temp directory, where they were left (they sit beside other
sessions' logs).
