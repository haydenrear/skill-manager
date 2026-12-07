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

# [build] and [agent] are read by later tickets. Any other top-level table is
# parsed and kept, never refused.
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
- A **bare** name resolves when exactly one installed unit has it. When
  several do, the command is refused and lists them.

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
- Generated content (`__pycache__`, `*.pyc` and the like) is never
  committed.
- `--dry-run` prints the branch and exactly the paths the commit would hold,
  computed the same way the commit is.
- The commit is pushed to `skill/<ticket>-<repo>` and a pull request is
  opened against `--base` (default `main`); `--no-pr` only pushes, `--direct`
  pushes to the base branch.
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

- uncommitted edits (generated content does not count), or
- commits its parent's checkout lacks.

**A pushed branch does not clear the second**: pushed is not merged, and the
parent's checkout is what the next home is cloned from. The remedy printed is
the `home sync` above. In `--json` the verdict carries `repos: [{repo,
holding, checkout, target, branch, blocked, dirty, ahead, detail, remedy}]`.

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

A worktree or a private clone is not removed while it holds uncommitted edits
or commits its parent lacks (the close-out rule).

**The primary clone outlives its worktrees.** Removing it is refused while

- any git worktree of it exists,
- any home links to it, or
- it holds uncommitted edits, or commits no remote has (remotes are fetched
  once before deciding; an unreachable remote reads as "unpushed").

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

A project that **is** a mono-repo declares nothing. When the project checkout
holds `skill-manager-repo.toml` and the home being resolved is that
checkout's own `.skill-manager`, `project resolve` records it as the
project-is-the-mono-repo layout: no copy, every member read from the project
tree. Resolved into a home somewhere else, nothing is recorded, with a note.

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
  "dependencies": [
    {"member": "…", "kind": "cli", "name": "…", "backend": "…", "spec": "…",
     "provisioned": true, "path": "…", "resolved_path": "…"}
  ],
  "tables": ["repo", "cache"],
  "problems": []
}
```

`holding` is one of `primary`, `worktree`, `clone`, `link`, `project`.
`problems` lists what disagrees between the manifest and the records (a member
listed with no record, a record the manifest no longer lists, an unreadable
member). Exit codes: `0`; `1` the repository could not be read; `2` no
mono-repo of that name; and the not-a-home code for a `--home` that is not one.

`repo list --json` is `{"schema": 1, "home": "…", "repos": [{name, version,
holding, checkout, commit, origin, members}]}`.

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
| **regenerate data derived from the checkout** | `MonoRepoDerivedData.afterCheckoutMove(store, repo, checkout)`: called by `MonoRepos.restate` after every move of a checkout (install, `sync <repo>`, pin, publish, a `home sync` merge, provisioning a child home). `afterRemoval(store, repo)` is called when the repository leaves a home. Both are empty; put regeneration there and no caller changes. |
| is this directory inside a repository (a member is; it is not a root) | `GitOps.isInsideRepo(dir)`, `GitOps.repoRoot(dir)`, `GitOps.pathInRepo(dir)`; `GitOps.isGitRepo(dir)` still means "is the root" |
| a member's cheap content identity | `GitOps.cleanSubtree(dir)` (its git tree, when its subtree is exactly what HEAD holds) |
| what a home would lose of a mono-repo | `MonoRepoCustody.inspect(home, repo)` |
| merge a child home's branch into its parent | `MonoRepoCustody.syncToParent(child, parent, dryRun)` |
| take a mono-repo out of a home | `MonoRepoRemover.remove(store, gateway, repo, dryRun)` |
| publish a mono-repo as one commit | `new MonoRepoPublisher(store, opener).publish(repo, options, ticket, extraPaths)` |
| find any unit by name | `new UnitLocator(store).locate(name)` → `Resolved`, `Ambiguous`, `NotFound` |
| a mono-repo's members, located | `new UnitLocator(store).members(repo)` |
| give a child home its checkout | `ProvisionHomeCheckout.provision(parent, child, repo, mode)`; `provisionForClone(parent, child, portable)` is what `home clone` calls |
| may this home write the checkout | `MonoRepos.writeRefusal(store, repo, operation)` (a linked checkout is read-only) |
| the git repository of any installed unit | `UnitRepo.of(store, record)` (a member's is the shared checkout) |
