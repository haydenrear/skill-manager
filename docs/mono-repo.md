# Mono-repos

A mono-repo is one git repository that holds built source and several units.
Installing it gives a home **one checkout**; each member unit is loaded from
inside that checkout and is recorded with the repository it belongs to and its
path in it. Nothing is copied apart from the repository, and a member does not
version, pin, sync or leave apart from it.

`examples/hello-mono-repo` is a working one: a small built CLI, one skill, and
one plugin with a contained skill.

## The manifest: `skill-manager-repo.toml`

At the repository root. A repository is a mono-repo because this file is there
and holds a `[repo]` table.

```toml
[repo]
name = "hello-mono-repo"          # first half of <repo>/<unit>; no '/', ':' or '..'
version = "0.1.0"                 # the repository has ONE version
description = "…"                 # optional
members = ["skills/*", "plugins/*", "tools/one-unit"]

[[source]]                        # built source; any number
path = "cli"                      # inside the repository
language = "python"               # optional
name = "cli"                      # optional; defaults to the path

[cache]                           # optional: the mono-repo layer of the cache description
repos = "shared"                  # how a child home holds this repository (see below)

[[cache.dir]]
name = "cli-build"
path = "cli/build"

[build]                    # optional: the build runner, see "Builds" below
runner = "moon"
version = "2.6.8"

[agent]                    # optional: what a session is told, see "For an agent" below
summary = "…"
status_lines = ["…"]

# Any other top-level table is parsed and kept, never refused.
```

### Membership is the listed set

`members` is a list of paths and **one-level globs**:

- a path (`tools/one-unit`) names one directory, which must hold a unit
  manifest (`SKILL.md`, `.claude-plugin/plugin.json`, `harness.toml`, or a
  doc-repo `skill-manager.toml`); if it does not, the manifest is refused;
- `dir/*` takes each directory directly under `dir` that holds a unit
  manifest, and passes over the ones that do not and over dot-directories;
- `**`, a partial glob (`sk*/x`, `skills/a*`), an absolute path and a path
  with `..` are refused.

Nothing searches the tree. A directory that holds a unit manifest and is
listed by nothing is not a member. Two members with one name are refused:
names are unique within a mono-repo.

## Installing

```
skill-manager install github:owner/repo          # or git+<url>, or file:<dir>
skill-manager install file:/path/to/checkout
```

`install` recognises a mono-repo by the manifest at the source's root. A
coordinate that names a subdirectory (`#:path`) names one unit and installs it
alone, as before. A mono-repo is installed from a git repository; a plain
directory is refused.

What the home holds afterwards:

| path | what |
| --- | --- |
| `repos/<repo>/` | the checkout (see the two layouts below) |
| `installed/<repo>.json` | the repository's record: `unitKind: REPO`, origin, commit, and `checkout` (absent = this home's `repos/<repo>`, `"project"`, or `"link"`) |
| `installed/<repo>/<unit>.json` | one record per member: `repository`, `subpath` (the member's path), the repository's version and commit |

`skills/` and `plugins/` hold nothing for a member. Its dependencies are
installed and it is projected into agents like any unit.

Installing is refused when the repository is already installed, when its name
is the name of an installed unit, and in a child home whose root home does not
hold the repository (the primary clone belongs in the root; install it there
first).

## Names

- `<repo>/<unit>` is a member's identity: `hello-mono-repo/hello-mono-skill`.
- `<repo>/<plugin>:<skill>` is a skill a member plugin contains.
- `./<unit>` is the unit installed alone in this home (under `skills/`,
  `plugins/`, `docs/` or `harnesses/`). It is the only spelling that reaches
  such a unit when a member shares its name; `sync`, `uninstall` and `remove`
  accept it.
- A **bare** name resolves when exactly one installed unit has it. When
  several do, the command is refused and lists them, each by a name that
  addresses it alone.

Two mono-repos may hold members of one name; installing the second is not
refused. Where names are flat (an agent's skills directory, the plugin
marketplace) the unit installed first keeps the bare name, and the other is
installed, addressable by its qualified name and not projected. `install`
says so, and `repo show --json` reports it as `holds_flat_name: false`.

`list` shows members under their qualified names and says which repository
each belongs to (`repository` and `path` in `--json`).

`sync`, `upgrade`, `uninstall` and `remove` of a member are refused with a
message naming its repository. `sync`, `uninstall` and `remove` act on the
repository itself (below); `upgrade <repo>` is refused and names
`sync <repo> --git-latest`.

## The two layouts

**The project is the mono-repo.** When the home sits inside the repository's
own working tree (`<repo>/.skill-manager`), the project checkout is the
checkout and no home holds a copy. A ticket worktree's home reads the ticket
worktree.

**A project uses a mono-repo.** The root home holds the one primary clone at
`<root>/repos/<repo>`. A home cloned from a home that holds the repository is
given its checkout by the `repos` cache class:

| mode | the child home holds |
| --- | --- |
| `shared` (default) | a git worktree of the primary clone, detached at the commit its parent is at |
| `link` | no checkout; it reads its parent's and does not write it |
| `private` | a full clone with its own object store, whose origin is the repository's |
| `none` | nothing, and no record |

`home clone` is what applies this: it never copies `repos/`. For each
mono-repo the source home holds it resolves the class for that repository and
provisions the copy, and `home clone --cache repos=<mode>` or
`--cache-profile <name>` chooses at creation time (profile `cheap` says
`link`). `--portable` gives a full clone, since a worktree and a link both
reach back into the source home. `home verify` lists a worktree's
`repos/<name>/.git` with the declared links: it names the parent's clone on
purpose. When the source home's repository is its project, the copy reads the
checkout it sits in, or carries no record when it sits in none.

A home that holds a repository as a link cannot write its checkout, and the
refusal prints the two commands that give it one of its own:
`skill-manager cache set repos shared --home <home>` then
`skill-manager cache apply --home <home>`. The apply provisions the checkout
(nothing is deleted; see "`repos`: one move" in
[cache-description.md](cache-description.md)) and takes the home off the
primary clone's list of linkers. A clone that fails its own verification is
left in place but does not stay on that list: its links are released, so a
copy nobody can use does not refuse the repository's removal from the home it
was made from. Releasing deletes nothing: the copy's record of the repository
is marked `released` (it holds and reads none of it), and its member records
stay until `skill-manager repo release <name> --home <copy>` drops them, after
which the repository can be installed into the copy again. The copy's
applied-shape record and the clone's report say `none` for each released
repository.

`shared` is the default for this class only, and it is stated at the mono-repo
layer (the built-in profile `full` says `private`); a manifest, project, home
or creation-time layer that names `repos` wins as for any class. A home below
a private clone may link or clone but not take a worktree, since its parent's
commits are not in the primary clone's object store; `shared` there is carried
out as `private`, with a note.

## Syncing: `sync <repo>`

```
skill-manager sync <repo>                 # fetch, move the one checkout, restate the members
skill-manager sync <repo> --merge         # ... folding in local edits
skill-manager sync <repo> --to <rev>      # hold the WHOLE repository at a revision
skill-manager sync                        # every unit, and every mono-repo once
```

The repository is the unit of sync. There is one fetch and one checkout move,
made under the rules a single unit syncs by: a checkout with uncommitted edits
or unpushed commits is not moved without `--merge`, a conflict leaves the
merge open for you and records `MERGE_CONFLICT`, and a failed move is rolled
back.

Then, in the same step, every member record is restated from the manifest as
it is at the new commit: a member added upstream gets a record, a member
removed upstream loses its record and is unprojected from the agents, and
every record names the repository's one commit. A move that did not happen
restates nothing, so no member is ever recorded at a commit its checkout is
not at. If the manifest at the new commit cannot be read, the sync fails, the
records stay as they were, and a checkout that held no local edits is put
back where it was.

Installers and agent projection then run for the members whose content
changed, and for no others.

`sync <repo>/<unit>` is refused, and so is `--to` on a member: a member does
not move or pin apart from its repository. A bare `sync` moves each mono-repo
once, before the units. The exception is a repository that is the project's
own checkout: bare `sync` re-reads its member list and does not move it,
because that working tree is yours; `sync <repo>` moves it when you ask by
name.

A home that holds the repository as a `link` has no checkout to move: its
records are restated from its parent's checkout, and `--to` is refused.

**When a sync or a removal stops part way** (MRC-17). A sync or removal that
cannot take a member out of the agents and the lock stops there: no record is
dropped, the lock lists every member again, and the message names the member
and the command to run again. `repo show` lists it as a problem when the
records name a different commit than the checkout, with the `sync <repo>`
command that restates them; it also lists any error recorded on the
repository's or a member's record.

## Publishing: `repo publish`

```
skill-manager repo publish <repo> --ticket <id> [--dry-run] [--path <rel>]... [--no-pr] [--direct]
skill-manager unit publish <repo>/<unit> --ticket <id>     # the same publish
```

An edit across the built source and several members goes out as **one
commit**, on **one branch**, pushed once.

- What is committed is staged **by path**: the manifest, each `[[source]]`
  path and each member path (the ones the manifest lists now, and the ones
  this home has a record for, so a member you deleted is committed as a
  deletion). A changed path anywhere else is left uncommitted and listed;
  `--path <rel>` adds one. Nothing is ever staged with `git add -A`.
- In a project that is the mono-repo, the project's own home (`.skill-manager`)
  and agent directories (`.claude`, `.codex`, `.gemini`) are inside the
  checkout. Their files are never published and are not listed one by one: the
  result gives their count and the directories. A path under them that
  `--path` names is still committed.
- Generated content (`__pycache__`, `*.pyc` and the like) is never
  committed.
- If the push is rejected, the commit stays on the checkout's branch and the
  records name it; nothing is undone, and the result says so and that no
  remote has it. Run `repo publish <repo> --ticket <id>` again: it pushes the
  commit already made and makes no second one.
- `--dry-run` prints the branch and exactly the paths the commit would hold,
  computed the same way the commit is.
- The commit is pushed to `skill/<ticket>-<repo>` and a pull request is
  opened against `--base` (default `main`); `--no-pr` only pushes (and the dry
  run says no pull request will be opened), `--direct` pushes to the base
  branch.
- Every member record in the publishing home then names the new commit.

In a child home the commit is made on the branch named for the home (next
section) and that branch's tip is what is pushed. `--child-home <dir>`
publishes from a child home's checkout while standing in its parent.

## Between homes

A child home's worktree starts **detached** at the commit its parent is at.
The first commit made in it (by `repo publish`, or by you) is made on a
branch named for the home, `home/<directory>-<hash>`
(`MonoRepos.homeBranch`).

**`home sync --from <child> --to <parent>`** is, for a mono-repo, a git merge
of that branch into the nearest ancestor home that *holds a checkout* (a home
that only links is skipped, and its records are restated). A parent that is
itself a detached child home goes onto its own branch when it receives the
merge. A conflict aborts the merge and leaves the parent as it was. The
parent's member records move with its checkout. `--dry-run` reports the
commits and merges nothing. Nothing travels the other way: a child reaches the
trunk with its own `sync <repo>`.

**`home close-out`** treats each mono-repo as one unit of custody. It is
refused while the checkout holds

- uncommitted edits (generated content does not count),
- commits its parent's checkout lacks,
- any other local name holding a commit that exists nowhere else (MRC-22):
  in a private clone every branch, tag and stash entry; in a worktree or a
  clone, every entry of HEAD's reflog (a commit made detached and switched
  away from); in a worktree also its own refs (`refs/worktree/*`,
  `refs/bisect/*`), which `git worktree remove` deletes with it. Such a
  commit is held elsewhere when a remote-tracking ref
  reaches it, or the parent's checkout reaches it from a branch, a tag, a
  remote-tracking ref or its HEAD,
- files git **ignores** that are not known generated output (MRC-17), or
- a directory that is not a readable git repository, or one git cannot answer
  about (a failed `git status`, for example over a corrupt index: "cannot
  say" refuses, it never reads as "nothing there"). The same holds outside
  custody: every caller that resets, retires or overwrites a checkout refuses
  when `git status` or HEAD cannot be read (`sync <repo>`, a migration's
  retirement, a pull, a project lib ref switch, a child-home
  materialization), and a report says it cannot say.

**It can refuse more than it must** in one case, on purpose: a git worktree
whose home has no ancestor holding a checkout to merge into is judged against
the remotes over the WHOLE shared store (`GitOps.unpushedCommits`), so a
sibling home's unpushed branch or stash blocks its close-out too. Normally the
primary's home is that ancestor and this does not arise.

An ignored file is in no commit and on no remote, so "nothing uncommitted,
nothing unpushed" says nothing about it, and removing the checkout destroys
it: a local `.env`, a per-machine config, notes a `.gitignore` excludes. They
are read with `git status --ignored`. Left out by rule is what a tool writes
back: `__pycache__`, `*.pyc`, `.gradle`, `.pytest_cache`, `.mypy_cache`,
`.ruff_cache`, `.tox`, `build`, `target`, `node_modules`, `.venv`, `venv`,
`.DS_Store`, the build runner's `.moon/cache`, and every cache directory the
repository's own manifest declares (`[[cache.dir]]`), at the path it declares:
a declared `cache` does not excuse `services/cache/.env`.

**A pushed branch does not clear the second**: pushed is not merged, and the
parent's checkout is what the next home is cloned from. The remedy printed is
the `home sync` above. In `--json` the verdict carries `repos: [{repo,
holding, checkout, target, branch, blocked, dirty, ahead, stranded, ignored,
unreadable, detail, remedy}]`; `stranded` lists each other local name as
`"<name> <commit>"`.

## Removing

```
skill-manager uninstall <repo>            # or: remove <repo>
skill-manager repo release <repo> --home <home>     # the same, for a named home
skill-manager repo release --all --home <home>      # before deleting a home's directory
```

The repository leaves whole: every member is unprojected and every record is
dropped. What happens to the checkout depends on what the home holds:

| the home holds | removal |
| --- | --- |
| a git worktree | `git worktree remove`, then `git worktree prune`, run in the primary clone; the home's merged branch is deleted. **The primary clone is never touched.** |
| a private clone | the clone is deleted |
| a link, or the project's own checkout | records only |
| the primary clone | the clone is deleted, unless refused (below) |

A worktree or a private clone is not removed while it holds uncommitted edits,
commits its parent lacks, a branch, tag, stash entry or HEAD reflog entry whose
commit exists nowhere else, ignored files that are not known generated output,
or is not a readable git repository git can answer about (the close-out
rule). skill-manager deletes no such commit: push it, merge it, or delete the
name yourself.

**One decision, reached by every removal.** `uninstall`, `remove` and `repo
release` all go through `MonoRepoCustody.releaseRefusal`, before any member is
unprojected. The store-removal effect of any other program
(`RemoveUnitFromStore`) refuses a mono-repo outright and names `repo release`:
it deletes a directory and knows nothing of branches, worktrees or unpushed
commits, and a mono-repo's "unit directory" is its checkout (for a project
placement, the developer's own working tree).

**A home that links to a clone is noted inside that clone's `.git`**
(`skill-manager-linkers`), so the primary is not removed while any home links
to it, whether or not a registry lists that home. Releasing the link drops the
note. A home that links to a parent's git *worktree* is not noted.

**An install whose member program is rolled back leaves nothing**: no record,
no checkout this install placed, no git worktree it provisioned (removed the
way `repo release` removes one), and a non-zero exit. A partial result that a
single-unit install would also keep (a refused CLI dependency, a markdown
import violation) is kept, and the install says the repository IS installed,
the exit code, and the `sync <repo>` command. A member plugin that does not
hold its flat name is not registered with any harness under it.

**`repo release --force`** deletes the ignored files with the checkout and
names each one in its output. It overrides nothing else: uncommitted edits,
commits the parent lacks and an unreadable checkout still refuse.

**A checkout that is not a readable git repository is never deleted** (a
damaged or missing `.git`, a plain directory left under `repos/`). Git cannot
say whether it holds work, and "cannot say" used to read as "nothing to lose".
Look at it, move out what is worth keeping, remove the directory by hand, and
run the release again: with no directory there, it drops the records.

**The primary clone outlives its worktrees.** Removing it is refused while

- any git worktree of it is registered, present OR NOT: a worktree that is
  not where git recorded it belongs to a home that moved (or was deleted) and
  still uses this clone as its object store (MRC-22). If it moved, `git -C
  <primary> worktree repair <new path>` and release it from its home; only if
  it is gone for good, `git -C <primary> worktree prune`,
- any home links to it, or a clone of a home it knows of borrows its objects
  through git alternates, or
- it holds uncommitted edits, or commits no remote has: on any branch, tag,
  the stash (every entry), HEAD or HEAD's reflog, or the HEAD of any
  registered worktree (remotes are fetched once before deciding; an
  unreachable remote reads as "unpushed"),
- it holds ignored files that are not known generated output (`--force`
  deletes them and names them), or
- it is not a readable git repository.

Run `repo release --all --home <home>` before deleting a child home's
directory, so the primary is not left naming a worktree that is gone.
`--dry-run` says what would be removed, or why not. Exit codes: `0`; `1`
refused, nothing changed; `2` no mono-repo of that name; `4` the removal
started and did not finish.

## In a skill project

`skill-project.toml` declares a mono-repo in a `repos` section, in the two
shapes every unit section takes:

```toml
repos = ["github:owner/mono"]            # coordinates

[repos.mono]                             # or a keyed table
source = "github:owner/mono"
revision = "<sha>"                       # optional: holds the WHOLE repository there
install = true                           # optional
```

`project resolve` installs each declared mono-repo the home does not hold
(exactly as `install` would: the primary clone in a root home, a worktree
below a home that holds it), before the unit sections are resolved. A sha
`revision` pins the repository's one checkout and every member with it; there
is no per-member revision.

A project that **is** a mono-repo declares no `[repos]` entry for itself, but
it is still a project: `project resolve` refuses a directory with no
`skill-project.toml`, and the file needs its `[project]` table.

```toml
# skill-project.toml, beside skill-manager-repo.toml
[project]
name = "my-mono-repo-dev"
```

When the project checkout holds `skill-manager-repo.toml` and the home being
resolved is that checkout's own `.skill-manager`, `project resolve` records it
as the project-is-the-mono-repo layout: no copy, every member read from the
project tree, and each member projected into the agent directories by that same
resolve, with or without a gateway (`--skip-gateway` skips only the agents' MCP
entry). Resolved into a home somewhere else, nothing is recorded, with a note.

## `repo list`, `repo show`

```
skill-manager repo list [--home <dir>] [--json]
skill-manager repo show <name> [--home <dir>] [--json]
```

`show <repo>` (the unit command) prints the same report. `--json` is the
stable form, `schema: 1`:

```json
{
  "schema": 1,
  "name": "hello-mono-repo",
  "version": "0.1.0",
  "description": "…",
  "home": "/…/.skill-manager",
  "holding": "primary",
  "checkout": {
    "path": "/…/.skill-manager/repos/hello-mono-repo",
    "writable": true,
    "commit": "<sha>", "branch": "main", "detached": false,
    "recorded_commit": "<sha>",
    "origin": "<url>", "repository": "<identity>",
    "object_store": "/…/repos/hello-mono-repo/.git"
  },
  "manifest": "/…/repos/hello-mono-repo/skill-manager-repo.toml",
  "source_roots": [
    {"name": "cli", "path": "cli", "language": "python",
     "absolute_path": "/…/repos/hello-mono-repo/cli", "present": true}
  ],
  "members": [
    {"name": "hello-mono-repo/hello-mono-plugin", "unit": "hello-mono-plugin",
     "kind": "plugin", "path": "plugins/hello-mono-plugin",
     "absolute_path": "/…", "listed": true, "recorded": true, "present": true,
     "holds_flat_name": true, "unit_version": "0.1.0", "description": "…",
     "skills": [{"name": "hello-mono-repo/hello-mono-plugin:hello-mono-contained",
                 "path": "plugins/hello-mono-plugin/skills/hello-mono-contained"}]}
  ],
  "cache": {
    "classes": [{"class": "repos", "mode": "shared", "layer": "monorepo",
                 "source": "…", "declared_by_repo": false}],
    "dirs": [{"name": "cli-build", "path": "cli/build", "mode": "private"}]
  },
  "agent": {"declared": true, "summary": "…", "status_lines": ["…"],
            "entry_points": [{"name": "cli", "path": "cli/hello_mono/__main__.py",
                              "absolute_path": "/…", "present": true}],
            "notes": {"path": "docs/agent-notes.md", "absolute_path": "/…", "present": true},
            "unknown": {}, "raw": {"summary": "…", "…": "…"}},
  "dependencies": [
    {"member": "…", "kind": "cli", "name": "…", "backend": "…", "spec": "…",
     "provisioned": true, "path": "…", "resolved_path": "…"}
  ],
  "derived": {"path": "/…/.skill-manager/cache/mono-repos/hello-mono-repo.json",
              "exists": true, "commit": "<sha>", "generated_at": "…",
              "current": true, "reason": null,
              "regenerate": "skill-manager repo derive hello-mono-repo --home /…/.skill-manager"},
  "tables": ["repo", "cache"],
  "problems": []
}
```

`holding` is one of `primary`, `worktree`, `clone`, `link`, `project`.
`problems` lists what disagrees between the manifest and the records (a member
listed with no record, a record the manifest no longer lists, an unreadable
member), a malformed `[agent]` key, and derived data that is stale or missing,
with the command that rewrites it. Exit codes: `0`; `1` the repository could not be read; `2` no
mono-repo of that name; and the not-a-home code for a `--home` that is not one.

`repo list --json` is `{"schema": 1, "home": "…", "repos": [{name, version,
holding, checkout, commit, origin, members}]}`.

## For an agent: the derived data, `[agent]`, `skt status`

A session that opens in a home holding a mono-repo is told about it by the
tools it already has. There is no per-repository skill and no extra hook:

- **one skill**, `mono-repo`, ships in the `tla-spec-dev` plugin beside `skt`
  and holds the how-to; it carries no facts about any one repository;
- **one file per mono-repo per home** carries the facts, and `skt status`
  (so the existing session-start report) prints a few lines from it.

### The derived data

```
<home>/cache/mono-repos/<repo>.json
```

It is the `repo show --json` document above as it was when the checkout last
moved, written by the same code, with the `derived` section replaced by a
header:

```json
"derived": {"schema": 1, "kind": "skill-manager/mono-repo-derived",
            "path": "<home>/cache/mono-repos/hello-mono-repo.json",
            "commit": "<sha the checkout was at>",
            "manifest_sha256": "<of skill-manager-repo.toml as read>",
            "generated_at": "2026-12-07T21:04:11.120Z",
            "regenerate": "skill-manager repo derive hello-mono-repo --home <home>"}
```

So it holds the name, version and description, the home and what it holds,
the checkout's path, commit, branch and whether it is writable, the source
roots, every member with its qualified name, kind, path, contained skills and
`holds_flat_name`, the `[agent]` table, the build runner with its exposed
targets and `workflows` (the targets of the project named `workflows`) and
what the runner last said of each, the cache modes in effect for every class
and for the runner's store, and the run log's path.

**It is rewritten in the step that moves the checkout**: install, `sync
<repo>` (and a pin), `repo publish`, a `home sync` merge, provisioning a child
home, `project resolve`. `repo provision` rewrites it too, because it is what
makes the runner's targets readable. All of them restate the records through one function
(`MonoRepos.restate`), and that function writes the file last. It is deleted
when the repository leaves the home. Writing is atomic (a temporary file,
then a rename), so a reader never sees half of it. A failure to write it does
not fail the step: a warning is logged and `repo show` reports it.

It lives under `cache/`, which `home clone` never copies (the file names this
home's absolute paths; a clone's own is written when its checkout is
provisioned) and which is not a place a mono-repo is looked for. It is never
inside the checkout, so it is never committed.

For a home that holds the repository as a git worktree or a link, the file
names the parent home's clone (`checkout.object_store`,
`build.cache.primary_checkout`). `home verify` lists it with the declared
links, as it does `repos/<name>/.git`, and only when the file describes the
home it is in. The excuse is for a mention of the parent's clone of that
repository (`<parent>/repos/<name>` or a path under it) and nothing else: any
other mention of the parent home in the file is a leak, reported with the
`repo derive` command (MRC-17; the whole file used to be excused).

An `[agent]` entry point or notes file that is a link leaving the checkout is
a problem line and is not shown as an entry; the outside path is printed
nowhere.

`repo show --json` says whether the file is **current**: it names this home,
the checkout's commit, the manifest's content and whether the runner is
provisioned. A move skill-manager did not
make leaves it stale: a commit made in the checkout with `git`, a manifest
edited in place, or, for a home that only links, its parent's checkout
moving. That is a `problem` naming the fix:

```
skill-manager repo derive <name> [--check] [--home <dir>] [--json]
skill-manager repo derive --all
```

`--check` writes nothing and exits `1` when a file is stale or missing.

What the runner last said about a target (`build.targets[].state`,
`last_run`) is as of the file's `generated_at`: a run does not move the
checkout and does not rewrite the file. `repo show` reads the runner's state
live, and `skt repo` lays the run log over the file.

### The `[agent]` table

```toml
[agent]
summary      = "One line: what this repository is for."
status_lines = [                      # skt status prints these, verbatim
  "build: skt moon run cli:build   check: skt moon run workflows:smoke",
]
notes        = "docs/agent-notes.md"  # a markdown file in the repository

[agent.entry_points]                  # what to read first, by name
cli = "cli/hello_mono/__main__.py"
```

| key | shape | limit |
| --- | --- | --- |
| `summary` | one line | 160 characters |
| `status_lines` | array of one-line strings | the first 5, each cut to 160 characters; a line holding a line break or control character is dropped |
| `entry_points` | table of `name = "path"`, paths inside the repository | the first 12 |
| `notes` | path of a markdown file inside the repository | one |

The table is advice, so nothing in it refuses the manifest. A key of the
wrong shape, a line over a cap, an absolute path or one holding `..` is
dropped or cut and listed in `problems`; so is an entry point or a notes file
that is not in the checkout. A key not in this list is kept: `repo show
--json` reports it under `agent.unknown` and the whole table as written under
`agent.raw`.

### What `skt status` prints

When the home holds a mono-repo, `skt status` adds a section read from the
derived files, with no subprocess:

```
mono-repos 1 — how-to: the `mono-repo` skill; one in full: skt repo <name>; build: skt moon run <project>:<task>
  hello-mono-repo@bc08c89 worktree, writable — 2 members; moon 2.6.8 provisioned, 2 targets (1 workflow); cache repos=shared, moon-store=shared
    | build: skt moon run cli:build   check: skt moon run workflows:smoke
    | publish source + units as ONE commit: skill-manager repo publish hello-mono-repo --ticket <id>
```

A member that does not hold its flat name, a runner that is not provisioned or
whose pin does not match, each `problem`, and derived data that is stale (with
`skill-manager repo derive <name>`) are named on lines of their own.
`skt repo [<name>] [--json]` prints one repository in full from the same file
and falls back to `skill-manager repo show --json` when it is missing.

## Builds: `[build]`, `repo provision`, `skt moon`

A mono-repo's builds go through a pinned build runner, which does the hashing,
the skipping and the output caching. skill-manager names the runner, pins its
version, installs that version into the home, decides where its output store
is from the cache description, and reports. It hashes nothing and translates
none of the runner's configuration.

```toml
[build]
runner  = "moon"                  # the only runner
version = "2.6.8"                 # an exact version: the pin
targets = ["cli:*", "workflows:*"]   # optional; which targets are exposed. Default: all
wrap    = "capture --tag build --"   # optional; a command prefix every run goes under
```

Projects, tasks, inputs and outputs are moon's own files (`.moon/workspace.yml`,
`<project>/moon.yml`). A target is moon's `<project>:<task>`. A workflow is a
target, by convention in a project named `workflows`; `build.workflows` lists
those. To add one, add a task to `workflows/moon.yml`. A `[build]` table that
cannot be read (another runner, a version range, a pattern that is not
`<project|*>:<task|*>`) does not stop the mono-repo installing; `repo show`
reports it as a problem.

### Commands

| command | does |
| --- | --- |
| `skill-manager repo provision <name> [--cache <mode>] [--fix]` | installs `@moonrepo/cli@<version>` through the npm backend into `<home>/npm/<name>/` when the home does not hold that version, records the `cli-lock.toml` row (`npm` / `<name>/@moonrepo/cli`, one per mono-repo, so two mono-repos may pin different runner versions; a row an older version wrote under `npm` / `@moonrepo/cli` is still read and is moved here), re-records it when the row names another pin, and places the output store for the resolved mode. `--cache` first states a mode for `moon-store` in the home's own layer; `--cache link` is refused in a home with no parent, as `cache set` is, and nothing is written. An entry the checkout and the shared store both hold with different bytes is kept in `.moon/cache/blobs.not-merged` or `manifests.not-merged` and reported by `repo show`. `--fix` writes the two workspace settings: the new text is built, parsed and checked before the file is written, a new key goes in at the indent of the keys beside it, and a file it cannot edit safely is left as it was with the lines to add printed. Runs no target. |
| `skill-manager repo show <name> [--json]` | the `build` section below |
| `skill-manager repo derive <name> [--check]` | rewrites the derived data by hand; see "For an agent" above |
| `skill-manager repo env [<name>] [--dir <path>] --json` | the same section without the target list, for the mono-repo whose checkout contains `--dir` (default: the working directory). One cheap call; it is what `skt moon` makes. Exit `2` with `{"error": "no_repo"}` outside every checkout, `1` with `{"error": "no_build"}` when there is no `[build]` table. |
| `skt moon <moon arguments...>` | the door for an agent: runs the pinned moon in the checkout that owns the working directory (or `--repo <name>`), with the store environment and the `wrap` prefix applied, and appends to the run log. Refuses outside a mono-repo and when the pin is not provisioned. |
| `skill-manager build repo-build-target:<name>/<project>:<task>` | the same run, by artifact id |

Provisioning is explicit. Installing a mono-repo does not reach npm; a home
that has not provisioned reports `provisioned: false` and a `refusal` naming
the command, and that is a state, not a problem. A home holding another
version than the pin IS a problem (`pin mismatch`), and a run is refused until
`repo provision` reinstalls the pin.

### Where the output store is

The runner's store is a cache directory named `moon-store` (path
`.moon/cache`), declared at the mono-repo layer in mode `shared` by the
presence of `[build]`. Like any `[[cache.dir]]` it is overridden by name in a
more specific layer; `repo provision --cache <mode>` writes the home's.

| mode | entries are read from | written to | environment of a run |
| --- | --- | --- | --- |
| `shared` (default; `lazy` is held as `shared`) | the user-wide store `<shared store>/moon-store/<name>-<id>/` | the same | `MOON_CACHE=read-write`, `MOON_EXPERIMENT_CAS_OUTPUTS_CACHE=true`, `MOON_CACHE_SHARED_WORKTREE_CACHE=true` |
| `link` | the same store | nowhere: a miss builds in this checkout and is not archived | `MOON_CACHE=read`, the other two `true` |
| `private` | this checkout's own `.moon/cache/` | the same | `MOON_CACHE=read-write`, `MOON_EXPERIMENT_CAS_OUTPUTS_CACHE=true`, `MOON_CACHE_SHARED_WORKTREE_CACHE=false` |
| `none` | nothing | nothing | `MOON_CACHE=off` |

`<shared store>` is `$SKILL_MANAGER_SHARED_STORE` or the default shared-store
root. `<id>` is twelve hex digits of the repository's identity, so every
checkout of one repository names one directory. Placement is two symlinks in
the PRIMARY checkout, `.moon/cache/blobs` and `.moon/cache/manifests`, into
that directory; entries already there are moved in first. A git worktree of
the primary reaches the same store through moon's shared worktree cache and
keeps no `blobs/` or `manifests/` of its own. moon's per-checkout state
(`hashes/`, `states/`, `runReport.json`) stays in each checkout. A home that
only LINKS its parent's checkout is refused a run: it would write the parent's
tree.

moon decides sharing from two settings in `.moon/workspace.yml`,
`experiments.casOutputsCache: true` and `cache.unstable_sharedWorktreeCache:
true`. A run through `skt moon` or `build` passes both through the
environment, so it shares either way. A bare `moon` reads only the file, so
under `shared` or `link` a workspace file missing either one is reported in
`problems`, and `repo provision --fix` writes them. Nothing rewrites the file
without `--fix`.

`[[cache.dir]]` entries with an `env` table reach every run: a value that is
the directory's own path (or starts with `./` or with that path) is made
absolute, against the primary checkout when the directory is `shared` or
`link` and against this checkout otherwise. A directory in mode `none` gives
no variable.

### Freshness is the runner's answer

Each exposed target is one artifact, kind `repo-build-target`, id
`repo-build-target:<name>/<project>:<task>`, listed by `artifacts list`,
`artifacts show` and `artifacts stale` once the home holds the runner.
skill-manager computes no hash for it. moon 2.6.8 has no "would this hit"
query, so the answer is asked by running the target, which costs milliseconds
when nothing moved:

| the runner | `artifacts stale` says | `repo show` state |
| --- | --- | --- |
| has not run the target in this checkout | unverifiable | `never-run` |
| last ran it and it failed | stale | `failed` |
| last ran it and it passed | unverifiable, with the hash it ran under and whether that run was a hit | `passed` |

It is never reported current: an input may have moved since, and only the
runner can say. `build --all` does not select these artifacts; name one.

### The target list is kept, and never waited on for long

The runner's target list is kept at `<home>/cache/mono-repos/targets/<repo>.json`
and reused while the checkout's commit, the runner's config files
(`.moon/**/*.yml`, every `moon.yml`) and the runner version are unchanged: an
unchanged checkout spawns nothing. Otherwise `moon query tasks` is asked once,
for at most 10 s (MRC-17; `repo show`, `repo env`, `artifacts list|stale` and
every checkout move used to wait up to 120 s on it). If it does not answer,
`build.targets_known` is `false`, `targets_error` and a problem line name
`skt moon query tasks`, no target is made up, and the checkout move that asked
still succeeds. A derived file written while the targets were unknown reads
`derived.current: false` until `repo derive` is run. There is no negative
cache: while the runner hangs, each read waits the 10 s again.

`skill-manager build` runs no runner step after a program that failed, halted
or was rolled back; each such target is recorded `skipped` and named with the
command that runs it.

### `repo show --json`: the `build` section

```json
"build": {
  "declared": true,
  "runner": "moon", "version": "2.6.8", "package": "npm:@moonrepo/cli@2.6.8",
  "wrap": [], "exposes": ["*:*"],
  "provisioned": true, "installed_version": "2.6.8", "pin_matches": true,
  "binary": "<home>/npm/hello-mono-repo/lib/node_modules/@moonrepo/cli/node_modules/@moonrepo/core-macos-arm64/moon",
  "lock": {"backend": "npm", "tool": "hello-mono-repo/@moonrepo/cli", "version": "2.6.8", "requested_by": ["hello-mono-repo"]},
  "run_in": "<home>/repos/hello-mono-repo",
  "runnable": true, "refusal": null,
  "door": "skt moon",
  "cache": {
    "dir": "moon-store", "mode": "shared", "layer": "monorepo", "source": "…",
    "store": "<shared store>/moon-store/hello-mono-repo-65a20333fef5",
    "user_store": "<shared store>/moon-store/hello-mono-repo-65a20333fef5",
    "placed": true, "read_only": false,
    "primary_checkout": "…/repos/hello-mono-repo", "linked_worktree": false,
    "workspace_settings": {"file": "…/.moon/workspace.yml", "present": true,
                           "casOutputsCache": true, "unstable_sharedWorktreeCache": true}
  },
  "env": {"MOON_CACHE": "read-write", "MOON_EXPERIMENT_CAS_OUTPUTS_CACHE": "true",
          "MOON_CACHE_SHARED_WORKTREE_CACHE": "true"},
  "run_log": "<home>/logs/repo-build/hello-mono-repo.jsonl", "run_log_schema": 1,
  "freshness": "runner-on-run",
  "notes": [],
  "targets_known": true,
  "targets": [{
    "target": "cli:build", "project": "cli", "task": "build", "type": "build",
    "command": "sh build.sh", "inputs": ["hello_mono/**/*.py", "…"], "outputs": ["build"],
    "artifact": "repo-build-target:hello-mono-repo/cli:build",
    "state": "passed",
    "last_run": {"hash": "24cd6de4…", "exit_code": 0, "at": "2026-12-07T20:12:56.791Z",
                 "cache": "hit", "commit": "cfff3e7f…", "store_holds": true, "source": "runner-state"}
  }],
  "targets_error": null,
  "workflows": ["workflows:smoke"]
}
```

A mono-repo with no `[build]` table has `"build": {"declared": false}`. One
whose table cannot be read has `{"declared": true, "error": "…"}`. `store` is
null in mode `none`. `targets` is empty and `targets_error` says why when the
runner is not provisioned; the list is read with `moon query tasks`. `state`
is `never-run`, `passed` or `failed`, from moon's own
`.moon/cache/states/<project>/<task>/lastRun.json` (`last_run.source` is
`runner-state`), or from this home's run log when moon wrote no state, as
under `link` (`run-log`); `last_run.cache` is `hit`, `miss` or null, from the
run log. `notes` are states worth saying
(not provisioned, store not placed yet); `problems`, at the top level of the
document, are disagreements (pin mismatch, no workspace file, a missing
workspace setting, an unreadable lock).

### The run log

`<home>/logs/repo-build/<name>.jsonl`, one line per run of targets (`moon run`,
`exec`, `check`, `ci`), appended by whichever door ran it:

```json
{"schema":1,"at":"2026-12-07T20:00:30.529101Z","door":"skt moon",
 "repo":"hello-mono-repo","home":"<home>","checkout":"<home>/repos/hello-mono-repo",
 "commit":"99d9a408…","dirty":false,
 "runner":"moon","runner_version":"2.6.8","args":["run","cli:build"],"wrap":[],
 "cache_mode":"shared",
 "targets":[{"target":"cli:build","hash":"24cd6de4…","hash_origin":"runner",
             "cache":"hit","status":"cached","exit_code":null,"duration_ms":26}],
 "exit_code":0,"wall_ms":587}
```

`door` is `skt moon` or `skill-manager build`. `hash` is the runner's input
hash and `hash_origin` says so. `cache` is `hit` when moon restored the
outputs and `miss` when the task ran; `exit_code` of a target is null on a
hit, because nothing ran. `targets` is read from moon's `runReport.json` and
is empty when moon wrote none for that run. `schema` moves on a breaking
change; adding a field does not move it.

## For code that needs a mono-repo

| need | call |
| --- | --- |
| is this directory a mono-repo | `MonoRepoParser.looksLikeMonoRepo(dir)` |
| the manifest, with tables this code does not read | `MonoRepoParser.load(dir)`, `manifest.table("build")` |
| the members the manifest lists | `MonoRepoParser.members(manifest, dir)` |
| the mono-repos a home holds | `MonoRepos.names(store)` |
| a mono-repo's checkout in a home | `MonoRepos.checkout(store, repo)` (the directory to read), `MonoRepos.holding(store, repo)` |
| its manifest as checked out | `MonoRepos.manifest(store, repo)` |
| its member records | `MonoRepos.memberRecords(store, repo)` |
| re-read the member list and restate the records | `MonoRepos.restate(store, manifest, checkout, place, origin, installSource)` |
| the same, from the checkout a home holds, with what changed | `MonoRepos.restateFromCheckout(store, repo)` → `Reconciled(added, removed, changed, …)` |
| **regenerate data derived from the checkout** | `MonoRepoDerivedData.afterCheckoutMove(store, repo, checkout)`: called by `MonoRepos.restate` after every move of a checkout (install, `sync <repo>`, pin, publish, a `home sync` merge, provisioning a child home). `afterRemoval(store, repo)` is called when the repository leaves a home. They write and delete the derived file through `MonoRepoDataGenerator`; neither throws. |
| the derived file: where, write, read, is it current | `MonoRepoDataGenerator.file(store, repo)`, `.write(store, repo)`, `.read(store, repo)`, `.status(store, repo, RepoCommand.describeCheckout(store, repo))` |
| a mono-repo's `[agent]` table | `RepoAgent.of(manifest)` (never throws; `problems()` says what was dropped) |
| is this directory inside a repository (a member is; it is not a root) | `GitOps.isInsideRepo(dir)`, `GitOps.repoRoot(dir)`, `GitOps.pathInRepo(dir)`; `GitOps.isGitRepo(dir)` still means "is the root" |
| a member's cheap content identity | `GitOps.cleanSubtree(dir)` (its git tree, when its subtree is exactly what HEAD holds) |
| what a home would lose of a mono-repo | `MonoRepoCustody.inspect(home, repo)` |
| merge a child home's branch into its parent | `MonoRepoCustody.syncToParent(child, parent, dryRun)` |
| take a mono-repo out of a home | `MonoRepoRemover.remove(store, gateway, repo, dryRun)` |
| publish a mono-repo as one commit | `new MonoRepoPublisher(store, opener).publish(repo, options, ticket, extraPaths)` |
| find any unit by name | `new UnitLocator(store).locate(name)` → `Resolved`, `Ambiguous`, `NotFound` |
| a mono-repo's members, located | `new UnitLocator(store).members(repo)` |
| a mono-repo's `[build]` table | `RepoBuild.of(manifest)` |
| the runner as this home holds it: pin, store, mode, environment, problems | `BuildRunner.view(store, repo)`; `BuildRunner.owning(store, dir)` for the mono-repo whose checkout contains a directory |
| provision the pin and place the store | `BuildRunner.provision(store, repo, fixWorkspace, mode)` |
| the exposed targets, and what the runner last said | `BuildRunner.targets(view)`, `BuildRunner.lastRun(view, target)` |
| run the runner and log it | `BuildRunner.run(view, store, args, door)` |
| give a child home its checkout | `ProvisionHomeCheckout.provision(parent, child, repo, mode)`; `provisionForClone(parent, child, portable)` is what `home clone` calls |
| may this home write the checkout | `MonoRepos.writeRefusal(store, repo, operation)` (a linked checkout is read-only) |
| the git repository of any installed unit | `UnitRepo.of(store, record)` (a member's is the shared checkout) |
