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
| give a child home its checkout | `ProvisionHomeCheckout.provision(parent, child, repo, mode)`; `provisionForClone(parent, child, portable)` is what `home clone` calls |
| may this home write the checkout | `MonoRepos.writeRefusal(store, repo, operation)` (a linked checkout is read-only) |
| the git repository of any installed unit | `UnitRepo.of(store, record)` (a member's is the shared checkout) |
