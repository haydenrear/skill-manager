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

# [agent] is read by a later ticket. Any other top-level table is parsed and
# kept, never refused.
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
message naming its repository. The same verbs on the repository itself are
not built yet.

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
target, by convention in a project named `workflows`. A `[build]` table that
cannot be read (another runner, a version range, a pattern that is not
`<project|*>:<task|*>`) does not stop the mono-repo installing; `repo show`
reports it as a problem.

### Commands

| command | does |
| --- | --- |
| `skill-manager repo provision <name> [--cache <mode>] [--fix]` | installs `@moonrepo/cli@<version>` through the npm backend into `<home>/npm/<name>/` when the home does not hold that version, records the `cli-lock.toml` row (`npm` / `@moonrepo/cli`, requested by the mono-repo), and places the output store for the resolved mode. `--cache` first states a mode for `moon-store` in the home's own layer. `--fix` writes the two workspace settings. Runs no target. |
| `skill-manager repo show <name> [--json]` | the `build` section below |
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

### `repo show --json`: the `build` section

```json
"build": {
  "declared": true,
  "runner": "moon", "version": "2.6.8", "package": "npm:@moonrepo/cli@2.6.8",
  "wrap": [], "exposes": ["*:*"],
  "provisioned": true, "installed_version": "2.6.8", "pin_matches": true,
  "binary": "<home>/npm/hello-mono-repo/lib/node_modules/@moonrepo/cli/node_modules/@moonrepo/core-macos-arm64/moon",
  "lock": {"backend": "npm", "tool": "@moonrepo/cli", "version": "2.6.8", "requested_by": ["hello-mono-repo"]},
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
  "targets": [{
    "target": "cli:build", "project": "cli", "task": "build", "type": "build",
    "command": "sh build.sh", "inputs": ["hello_mono/**/*.py", "…"], "outputs": ["build"],
    "artifact": "repo-build-target:hello-mono-repo/cli:build",
    "state": "passed",
    "last_run": {"hash": "24cd6de4…", "exit_code": 0, "at": "2026-12-07T20:12:56.791Z",
                 "cache": "hit", "commit": "cfff3e7f…", "store_holds": true, "source": "runner-state"}
  }],
  "targets_error": null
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
