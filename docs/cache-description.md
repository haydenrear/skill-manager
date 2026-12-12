# Cache description: API summary

MRC-5 (#468) of epic `monorepo-cache` (#463). A home's cache description says,
per cache class, how that class is held in the home. This ticket parses,
resolves and reports it. `cache set` changes what a class resolves to and moves
nothing on disk. Shapes are made by `home clone` (MRC-8, #471; see
[Clone under a description](#clone-under-a-description)) and `cache apply`
(MRC-11). Since MRC-7 (#470) a `skill-script` install that is not skipped takes
its tree from the shared store when the class resolves to `shared`
(`docs/shared-store.md`).

Model: `specs/desired_program_model/CacheInternal.tla`, actions
`SetHomeCacheDescription` and `ResolveEffectiveCacheMode`, invariant
`EffectiveModeIsTheMostSpecificLayerSet`.

## Vocabulary

| Class (`CacheClass`) | Wire name | Home-relative paths | Modes it honours |
| --- | --- | --- | --- |
| `SKILL_SCRIPT` | `skill-script` | `cache/skill-script-*` | all five |
| `UV_TOOLS` | `uv-tools` | `venvs` | all five |
| `NPM` | `npm` | `npm` | all five |
| `TOOLS` | `tools` | `tools` | all five |
| `PM` | `pm` | `pm` | all five |
| `UNITS` | `units` | `skills`, `plugins`, `docs`, `harnesses` | `private` only |
| `REPOS` | `repos` | `repos` | all but `lazy` |

Modes (`Mode`): `private` (built in this home; today's behaviour), `shared`,
`link`, `lazy`, `none`.

Layers (`CacheResolver.Layer`), most specific first: `creation`, `home`,
`project`, `monorepo`, `unit`, `default`.

Built-in profiles: `full` (every class `private`; the default layer) and
`cheap` (`link` for every class that can be a link: all but `units`, which it
does not name).

`private` says where a class's trees live, not that they are there. A home made
by `home clone` under `full` holds `pm` and the units, and for `skill-script`,
`uv-tools`, `npm` and `tools` an entry point per tool with **no tree behind
it**: a cold shim that exits 86 and prints the `skill-manager build <id>` line
which builds it. Nothing is built by running the tool, and nothing is built at
clone time. `skill-manager build --stale` (or `sync`) builds every one; see
"What is and is not built" below.

## Types (`dev.skillmanager.policy`)

```java
// One layer's [cache] table.
public record CacheDescription(
        String use,                                   // selected profile, or null
        Map<CacheClass, Mode> classes,                // explicit class = mode
        Map<String, Map<CacheClass, Mode>> profiles,  // [cache.profile.<name>]
        List<Dir> dirs,                               // [[cache.dir]]
        String origin) {                              // file it came from

    enum CacheClass { ...; String wire(); List<String> paths(); String whyNot(Mode); static CacheClass parse(String); }
    enum Mode { PRIVATE, SHARED, LINK, LAZY, NONE; String wire(); static Mode parse(String); }
    record Dir(String name, String path, Mode mode, Map<String, String> env) {}

    static final CacheDescription EMPTY;
    static CacheDescription read(Path tomlFile) throws IOException;                 // [cache] of any TOML file
    static CacheDescription parse(TomlTable cache, String origin) throws IOException; // an already-parsed table
    static Map<CacheClass, Mode> builtinProfile(String name);   // "full" | "cheap" | null
    static List<String> builtinProfiles();

    Mode mode(CacheClass cls);                        // explicit entry, else the selected profile's, else null
    Map<CacheClass, Mode> effectiveClasses();
    Map<CacheClass, Mode> profile(String name);       // this table's definition, else a built-in
    Dir dir(String name);
    boolean isEmpty();

    CacheDescription withClass(CacheClass cls, Mode modeOrNull);   // null clears the class
    CacheDescription withProfile(String name, Map<CacheClass, Mode> definitionToCarryOrNull);
    static CacheDescription inherited(CacheDescription parentOwn, CacheDescription parentCreation);
    String toToml(String table);

    // The two layers home.policy.toml holds.
    record HomeFile(CacheDescription creation, CacheDescription own) {
        static HomeFile read(SkillStore store) throws IOException;
        void write(SkillStore store) throws IOException;   // keeps policy and lazy_artifacts
    }
}

// The one resolver.
public final class CacheResolver {
    enum Layer { CREATION, HOME, PROJECT, MONOREPO, UNIT, DEFAULT; String wire(); }
    record Decision(Mode mode, Layer layer, String source, List<String> notes) {}
    record DirDecision(Dir dir, Layer declaredBy, String declaredIn, Path base, Decision decision) { Path path(); }

    static CacheResolver forHome(SkillStore store) throws IOException;
    static CacheResolver forHome(SkillStore store, CacheDescription monorepo, Path monorepoBase) throws IOException;
    static Builder builder();     // hasParent, parentHome, creation, home, lazyArtifacts, project, monorepo, unit, base, unitBase
    static Path parentHome(SkillStore store);   // recorded clone source that still exists, or null
    static Path projectDir(SkillStore store);   // directory whose skill-project.toml governs the home, or null

    Decision resolve(CacheClass cls);                 // home-wide
    Decision resolve(CacheClass cls, String unit);    // as owned by one unit
    Mode declared(Layer layer, CacheClass cls);       // what a layer says, reached or not
    List<DirDecision> dirs();
    Map<String, Mode> unitsNaming(CacheClass cls);
    Map<CacheClass, Mode> profile(String name);       // across layers, then built-ins
    Set<String> profileNames();
    List<String> problems();                          // refused project/unit tables
    boolean hasParent(); Path parentHome(); Boolean lazyArtifacts();
    CacheDescription creation(); home(); project(); monorepo(); Map<String, CacheDescription> units();
}
```

Manifest readers, each returning `CacheDescription.EMPTY` when the file or the
table is absent, and leaving the existing `load` untouched:

```java
SkillParser.cacheDescription(Path skillDir)            // skill-manager.toml
PluginParser.cacheDescription(Path pluginDir)          // skill-manager-plugin.toml
SkillProjectParser.cacheDescription(Path projectDir)   // skill-project.toml (or the legacy name)
CacheDescription.HomeFile.read(SkillStore store)       // home.policy.toml
```

The mono-repo layer is read by `MonoRepoParser.load(dir)` from the `[cache]`
table of `skill-manager-repo.toml` (`docs/mono-repo.md`), and is passed to
`CacheResolver.forHome(store, monorepo, monorepoBase)`. It adds
`repos = shared` when the manifest does not name the class
(`MonoRepoManifest.cacheForHome()`), which is how `shared` is the default for
`repos` and for no other class.

## File format

The same table in every file. Unknown classes, unknown modes and modes a class
cannot honour are refused when the table is read, naming the file.

```toml
[cache]
use = "cheap"              # select a profile: full, cheap, or one defined in this file
skill-script = "shared"    # class = mode; wins over the selected profile
npm = "none"

[cache.profile.ci]         # define a profile: a named set of class = mode
skill-script = "lazy"
tools = "none"

[[cache.dir]]              # declare a directory as cache
name = "target"            # optional; defaults to path. The identity across layers
path = "target"            # relative to the manifest's directory; may not leave it
mode = "link"              # optional; without it the layers decide, default private
env = { CARGO_TARGET_DIR = "target" }   # optional
```

A mono-repo whose manifest has a `[build]` table declares one directory
without writing it: `moon-store`, path `.moon/cache`, mode `shared`, at the
mono-repo layer. It is the build runner's output store, and its mode is what
decides whether worktrees of the repository share built outputs. A
`[[cache.dir]]` named `moon-store` in the manifest or in a more specific layer
replaces it. See [mono-repo.md](mono-repo.md), "Where the output store is".

`home.policy.toml` alone may also carry the creation-time choice:

```toml
policy = "live"
lazy_artifacts = true

[cache]                    # the home's own layer; `cache set` and `cache profile` write it
npm = "none"

[cache.creation]           # class = mode and use only; written by home clone from MRC-8
use = "cheap"
tools = "lazy"
```

`profile = "cheap"` is refused with a message saying to write `use = "cheap"`:
`profile` is the table of definitions, so the key cannot also select one.

## Resolution rules

1. The most specific layer that says something the home can honour decides.
2. `link` does not reach a home with no parent: the layer is skipped for that
   class and the next is asked. A parent is the home `home.provenance.json`
   records this one was cloned from, while that directory exists. The operator
   root has none.
3. The project layer is the `skill-project.toml` beside a home named
   `.skill-manager`. It never governs the operator root.
4. `lazy_artifacts` is part of the home's own layer for `skill-script`,
   `uv-tools`, `npm`, `tools` and `pm`: declared `true` reads as `lazy`,
   declared `false` as `private`. A `[cache]` entry for the class in the same
   file wins over it. Undeclared, it says nothing.
5. The unit layer: `resolve(cls, unit)` uses that unit's table.
   `resolve(cls)` uses the unit layer only when every installed unit that names
   the class names the same mode; otherwise it falls through and says so in
   `notes`.
6. A declared directory resolves by `name` through home, project, mono-repo and
   the declaring unit. A home re-declares a name to override its mode.
7. A profile name resolves against the table that uses it, then the built-ins.
   `cache profile <name>` also accepts a profile another layer defines and
   copies the definition into the home's file.

## Commands

```
skill-manager cache describe [--home <dir>] [--json]
skill-manager cache set <class> <mode|unset> [--home <dir>]
skill-manager cache profile <name> [--home <dir>]
skill-manager cache apply [--home <dir>] [--class <class>]... [--dry-run] [--json]
skill-manager cache report [--home <dir>] [--store] [--json]
```

- `set` writes the home's own layer and clears that class's creation-time
  choice. `profile` replaces the home's per-class entries with `use = "<name>"`
  and clears the creation-time choice for the classes the profile names.
- Exit codes: 0; 1 refused (a mode the class cannot honour, `link` in a home
  with no parent, an unreadable description); 2 not a home, or a name that is
  not a class, mode or profile.
- `home describe` prints a `cache:` section (human output only; its JSON is the
  persisted descriptor and is unchanged). `artifacts show` prints a `cache:`
  section and adds a top-level `cache` array to its JSON.

### `cache describe --json`

```json
{
  "schema": 1,
  "home": "/abs/project/.skill-manager",
  "root_home": false,
  "parent_home": "/abs/parent/.skill-manager",
  "layers": {
    "creation": {"present": false, "source": null, "use": null},
    "home":     {"present": true,  "source": "/abs/project/.skill-manager/home.policy.toml", "use": null},
    "project":  {"present": true,  "source": "/abs/project/skill-project.toml", "use": "cheap"},
    "monorepo": {"present": false, "source": null, "use": null},
    "unit":     {"present": true,  "source": "alpha (/abs/.../skill-manager.toml)", "use": null},
    "default":  {"present": true,  "source": "built-in profile full", "use": "full"}
  },
  "lazy_artifacts": {"declared": true, "effective": true},
  "classes": [
    {
      "class": "skill-script",
      "mode": "lazy",
      "layer": "home",
      "source": "home.policy.toml lazy_artifacts = true",
      "notes": [],
      "declared": {"creation": null, "home": "lazy", "project": "link",
                   "monorepo": null, "unit": "shared", "default": "private"},
      "units": {"alpha": "shared"},
      "shared_effect": "built once per fingerprint in the per-user shared store and copied into this home",
      "occupies": [
        {"path": "cache/skill-script-alpha-tool", "kind": "directory", "entries": 3, "link_target": null}
      ]
    }
  ],
  "dirs": [
    {
      "name": "target", "path": "target",
      "declared_by": "project", "declared_in": "/abs/project/skill-project.toml",
      "mode": "link", "layer": "project", "source": "/abs/project/skill-project.toml [[cache.dir]] target",
      "notes": [], "env": {"CARGO_TARGET_DIR": "target"},
      "occupies": [{"path": "/abs/project/target", "kind": "absent", "entries": 0, "link_target": null}]
    }
  ],
  "profiles": {"full": {"skill-script": "private"}, "cheap": {"skill-script": "link"}},
  "problems": []
}
```

`classes` always holds the seven classes in the order of the table above.
`shared_effect` (MRC-9) is a sentence saying what `shared` does for the class,
present when the home or one of its units says `shared` for it and null
otherwise. For `pm` it says that `shared` has no effect and why; for `tools`,
that it follows the unit's `skill-script` class.
`kind` is `absent`, `directory`, `link` or `file`. `occupies` reports paths and
entry counts, not bytes; bytes are `cache report`.

MRC-11 fields. Per class: `applied` (the shape record's row, or null),
`observed` (`absent`, `private`, `shared`, `link` or `mixed`, read from the
disk) and `in_sync`. Top level: `apply_needed` (classes whose description and
shape differ), `apply_command` (null when none) and `defers_unbuilt` (whether
a declared, unbuilt artifact is normal here; a class no layer names then reads
`private (default)` and its trees are still left unbuilt until `skill-manager
build` is run for them: `cache apply` does not install them). For `repos` the
row is answered per repository: `mode`, `layer` and `source` are what the
repositories this home holds resolve to (the mono-repo's manifest is a layer),
`observed` is how they are held, and `repos[]` lists each one (`name`,
`holding`, `held_as`, `mode`, `layer`, `source`). `apply_needed` names `repos`
only when `cache apply` has a move to make for it. On failure with
`--json` the document is `{"error": "<code>", "message": "..."}`.

## Clone under a description

MRC-8 (#471). Model: `CloneHomeWithCacheProfile`, `LinkClassToParentHome`,
`RefuseWriteThroughLink`; invariants `NoTreeNamesAnotherHomeUnlessDeclaredLink`,
`AWriteAttemptOnALinkIsRefused`, `NoHomeWritesAnotherHomesTree`.

```
skill-manager home clone --to <dir> [--from <home>]
                         [--cache-profile <name>] [--cache <class>=<mode>]...
```

`--cache-profile` takes `full`, `cheap`, or a profile the source home, its
project or the destination's project defines. `--cache` is repeatable and wins
over the profile for its class. Exit 2 for a name that is not a profile, class
or mode; exit 1 for a mode the class cannot honour and for `link` when the
source is not a home the copy can name as its parent. A profile is held to the
same rule as `--cache`: `--cache-profile cheap` for a copy at the operator
root is refused, as `cache profile cheap` is in a home with no parent, and
nothing is copied.

A link at a cache-class path in the source is left out of the copy only when
the source's cache description declares it; any other such link is reported
as a leak. If a directory of projection records cannot be listed, `home clone`
stops and names it rather than leave records that still point at the source
home (other commands warn and name it). `home repair` also reports a mono-repo
member's projection record (`installed/<repo>/<unit>.projections.json`) that
outlived the member, and `--fix` deletes that record only.

### What the clone writes into `home.policy.toml`

| Table or key | Content |
| --- | --- |
| `policy` | as before |
| `[cache]` | the parent's own layer with the parent's creation-time choice folded over it (`CacheDescription.inherited`) |
| `[cache.creation]` | this command's `--cache-profile` / `--cache`; absent when neither was given |
| `lazy_artifacts` | written only when `--lazy-artifacts` was given; otherwise the key is absent, including when the parent's file carries one |

A clone told nothing therefore says nothing in its own layer for a class its
parent said nothing about, and the project layer decides
(`skill-project.toml` beside the new home).

### Shape per class and effective mode

| Mode | `skill-script`, `uv-tools`, `npm`, `tools` | `pm` | `units` | `repos` |
| --- | --- | --- | --- | --- |
| `private` | left out, provisioned here | carried | carried | a full clone per mono-repo |
| `shared` | left out, then taken from the shared store by the install (`docs/shared-store.md`) | as `private`: `shared` does nothing for `pm` | n/a | a detached git worktree per mono-repo |
| `link` | symbolic link to the parent home's tree | link | n/a | a record per mono-repo; no `repos/` |
| `lazy` | left out; entry points become cold shims | left out | n/a | n/a |
| `none` | left out; a use that needs it is refused | left out | n/a | left out |

### What is and is not built

A clone leaves `skill-script`, `uv-tools`, `npm` and `tools` trees out under
every mode but `link`. Each entry point in `bin/cli` whose tree is not in the
copy is replaced by a cold shim, whether it was a link into the tree, a wrapper
holding the tree's absolute path, or a wrapper that names the tree relative to
the home it stands in (`rel="cache/<tree>/…"`, the form `ShimHomeContract` asks
for). The cold shim prints the artifact id and the command; **running it builds
nothing**. To build:

```
skill-manager build <artifact-id>      # one tool; the id is in the cold shim's message
skill-manager build --stale            # everything this home declares and does not hold
```

`build` treats an entry point whose tree is absent as stale and rebuilds it
without `--force`, and `home verify` reports a wrapper whose target is absent
(`<entry> -> <path>`, exit 1) with the `build` command for the artifact that
owns it. With `skill-script = shared` the rebuild is an install like any other
and takes the store entry when one exists.

- `repos` is never copied and never a symbolic link (MRC-10). Each mono-repo
  the parent holds is resolved on its own, because its manifest is a layer,
  and provisioned: see "The two layouts" in `docs/mono-repo.md`. The row's
  shape is `provisioned` and its note says what each repository got.
  `--portable` makes each a full clone.
- A link is absolute and is placed per class tree: `venvs`, `npm`, `tools`,
  `pm`, and one per `cache/skill-script-<unit>-<tool>`. It is placed
  only for a tree the parent holds; a class the parent does not hold is absent
  in the copy.
- A class tree that is itself a link in the parent is never copied. The child
  links to its own parent's path, or leaves the class out.
- `--portable` leaves `pm` out whatever its mode.
- `cache/`, `tmp/` and `logs/` content that belongs to no class is never
  carried.
- `home clone --json` reports the outcome under `cache`: per class the mode,
  the deciding layer, the shape (`carried`, `left-out`, `linked`) and the links.

### Declared and undeclared links

`CacheShape.links(store)` lists every class tree that is a symbolic link. A
link is declared when the description resolves the class to `link`, the home
has a parent, and the link names the same home-relative path in that parent.
`home verify` reports declared links as such and does not fail on them, nor on
a path that resolves through one. Every other link at a class tree is reported
as it always was (`FOREIGN_HOME` or `SYMLINK_TARGET`), with the reason it is
not declared.

Since MRC-11 the home's shape record answers first: a link is declared when
`cache/applied-shape.json` lists it among the links placed for a class shaped
`link` and it names that path in the home's parent. So a link stays declared after `cache set <class> private`, until
`cache apply` removes it. The three-part rule above is the fallback for a home
with no record.

### Refusals

`CacheGuard` refuses a write into a class that is a link on disk, or that the
description resolves to `link` or `none`. The message names the class and
`skill-manager cache set <class> private --home <home>`. Nothing is changed in
either home.

| Class | Asked by | Refused when |
| --- | --- | --- |
| `uv-tools` | `PipBackend.install` | link or none |
| `npm` | `NpmBackend.install` | link or none |
| `skill-script` | `SkillScriptBackend.install` | link or none |
| `tools` | `SkillScriptBackend.install` | `tools/` is a link on disk |
| `pm` | `PackageManagerRuntime.install` | link or none |
| any, by path | `ArtifactPrune.whyUndeletable`, `CliDependencyCleaner` | the path is at or under a linked tree |

Each backend asks after its own presence check, so a tool the link already
provides is reported present and nothing is refused. `InstallerRegistry`
rethrows the refusal as `CliRefusedException` with kind `cache-class-linked` or
`cache-class-none`.

`home sync` reconciles units only and does not read or write class trees.
`home close-out` writes none either, but it reads them (MRC-23): every tree of
`skill-script`, `uv-tools` and `npm` the home holds as its own, and every
`bin/cli` entry point that runs out of one, is held to the proof `cache apply`
asks before it removes a tree (below, "Proof before delete", without the half
that asks whether the lock can rebuild it: a home being removed is not
rebuilt). A tree or entry point that fails it refuses the removal: exit 1, the
path and the first file that differs, in the text and in `--json` as `trees`.
`skt ticket close` and `skt ticket sweep` run this gate, so neither deletes a
hand edit `cache apply` would have kept. `pm` and `tools` record nothing at
install and are not read (MRC-23-DF-01).

### Leaving classes alone in a bulk pass

`SKILL_MANAGER_DEFER_CACHE_CLASSES` (space- or comma-separated class names)
makes a non-forced install skip the backends that write those classes
(`pip` -> `uv-tools`, `npm` -> `npm`, `skill-script` -> `skill-script`).
`bootstrap-home.sh` sets it around the `sync` that projects a new home, to the
classes `cache describe` resolves to link, lazy or none. `skill-manager build`
and a forced install ignore it.

### `lazy_artifacts` after MRC-8

`CacheResolver.defersArtifacts(store)` answers "is a declared artifact that is
not built normal in this home": true when any of the five provisioned classes
resolves to `lazy` or `none`, else the declared `lazy_artifacts`, else the tier
default (on for every home but the operator root). `home verify` and
`home repair` use it in place of `HomePolicy.lazyArtifacts`.

## Applying a description to an existing home (MRC-11)

`cache apply` (`policy/CacheReshaper`) moves each class from the shape it has
to the mode it resolves to. It plans from the disk every time and runs the
plan's own steps, so `--dry-run` prints what a real run does and a second run
has nothing to do.

| to | from a tree this home holds | from a link | from nothing |
| --- | --- | --- | --- |
| `private` | stays; a shared-store reference is released | link removed; tools installed by their backend, `tools/` and `pm/` copied from the parent and re-anchored | tools installed by their backend, unless the home defers unbuilt artifacts and no layer names the class |
| `shared` | published as the store entry when none exists, or replaced by the entry when the contents match; a tree that differs from the entry is kept private, with the reason | link removed; tools installed by their backend, which takes the store | same as `private` |
| `link` | removed once proven, then linked to the parent's | kept, or re-pointed | linked where the parent holds the tree, declared-but-absent where it does not |
| `lazy` | removed once proven; entry points become cold shims. A tree in a class last shaped `lazy`, or never shaped, stays: it is what first use built | link removed; cold shims | nothing |
| `none` | removed once proven, with its `bin/cli` entries | link and entries removed | nothing |

Classes are reshaped in dependency order, not table order: `pm`, `tools`,
`skill-script`, `uv-tools`, `npm`, `units`, `repos`. A backend of `uv-tools` or
`npm` runs the bundled package managers out of `pm/` and is refused while `pm`
is still a link, so `pm` is given its own tree first and one apply is enough
(MRC-21). `--dry-run` and the JSON list the classes in that order.

**Proof before delete.** A tree is removed only when one of these holds, and
the step says which:

1. the parent home holds the same tree (each home's own path read as "the
   home", `__pycache__` aside);
2. it is an unchanged copy of a store entry the store still holds;
3. every tool in it has a `cli-lock.toml` row whose install fingerprint is the
   one its inputs hash to now, **and the tree is file for file what its
   install recorded**.

The third needs both halves. The lock's fingerprint hashes the install's
*inputs*; a file added to the tree, or changed in it, moves no input. So every
completed install, and every materialization, writes what the tree then held
to `cache/tree-records/<tree>.json`: a digest of each file, its executable
bit, and each link's target (`TreeRecord`). The proof compares the tree with
that record and names the first path that was added, changed or is gone.
`__pycache__`, `*.pyc` and `*.pyo` are left out by rule: an interpreter writes
them back. A tree with **no record** (installed before records were kept, or
not by a backend) is not provably what an install produces and is refused,
saying so; `skill-manager build` reinstalls it and records it. For npm the
record is of the unit's whole prefix `npm/<unit>`, so a package the install
placed beside the declared one is part of that install, and one added
afterwards is named in the refusal.

Otherwise the whole class is refused, naming the path and the reason, and the
exit code is 1.

**Entry points are under the same rule** (MRC-21). `-> none` removes a tool's
`bin/cli/<name>` and `-> lazy` replaces it with a cold shim; `-> private` and
`-> shared` put the installed one back over whatever stands there. Before any
of those, a regular file at `bin/cli/<name>` must be one of: the file an
install or materialization recorded (`cache/tree-records/bin__cli__<name>.json`,
written beside the tree's record); the same bytes the parent home holds at that
path; or an unchanged copy of the store entry's. A link and a cold shim need no
proof. A file that is none of those (a wrapper somebody edited, a script some
other tool put there) is **kept**: copied to `bin/cli/.<name>.kept-<digest>`
by a `keep-aside` step before the step that replaces it, and named in a
warning. The class is not refused for it. A failure later in the class puts
the entry point back and removes the copy.

**Proof before publishing.** A tree becomes a store entry (`shared`, no entry
for its key yet) only under the same proof: the key is derived from the inputs
alone, and every home with those inputs takes the entry without an install
running. A tree that is not what its install recorded stays private, as a
`keep-private` step with the reason, and is listed in `kept_private`.

**A copy of an older entry.** A tree materialized from an entry whose key is
no longer the one this home's inputs name is not called in sync: it is a
`keep-private` step saying which entry it is a copy of, which entry the inputs
name now, and that `skill-manager build` rebuilds it; `kept_private` lists it.

**Atomic per class.** Trees are renamed aside, not deleted, until every step of
the class succeeded; `bin/cli` and `cli-lock.toml` are snapshotted before a
backend runs. A failure puts the class back. The moves are journalled in
`cache/reshape-journal.json` first, so an apply that was killed is undone by
the next one before it plans (`recovered` in the JSON). Writing "committed" to
the journal is the last step that can be undone and is inside the rollback.
After it the class is in its new shape and is reported `applied` with its
record written, whatever happens to the copies set aside: one that cannot be
deleted is named in a warning, the journal stays (saying committed), and the
next apply removes it and undoes nothing.

**Not reshaped.** `units` and `[[cache.dir]]` directories.

**`repos`: one move.** A mono-repo this home holds as a **link** (a record
that reads the parent home's checkout) is given a checkout of its own when its
description now says `shared` or `private`: a `provision-checkout` step per
repository, the same provisioning `home clone` does (a detached git worktree of
the primary clone for `shared`, a full clone for `private`, at the commit the
parent's checkout holds). This is what the refusal a linked checkout gives a
write prints:

```
skill-manager cache set repos shared --home <home>
skill-manager cache apply --home <home>
```

Nothing is deleted by it. Before any repository moves, every one the class
would move is checked: still a link, a parent home that holds it with a
readable checkout (or as its project), nothing at its `repos/<name>`. If any check fails the class fails and every repository still
links. A failure while a checkout is being placed removes only the checkout
that step placed, and only while the home's records still say link. Once a
repository has its checkout, the home is removed from the primary clone's list
of linkers, and its member records, which did not change, are read from its own
checkout.

Repositories are moved one at a time. A failure after an earlier repository
was given its checkout (git refusing the second, say) does not take the first
away: it is now a git repository the home reads, and `cache apply` removes no
checkout. The class reports FAILED with `repos was applied in part`, naming
each repository given a checkout (and what it is held as now) and each one
still linking, and the applied-shape record is restated from the holdings.
Running `cache apply` again moves the rest.

Every other move of a checkout (worktree to clone, a checkout to a link, a
checkout to nothing) is **not** made by `cache apply`: those delete a checkout,
which is `repo release`'s decision and custody check. The class is then skipped
in a whole-home apply and refused with `--class repos`, `cache describe` shows
it not in sync with a note naming `skill-manager repo release <name>` followed
by the install, and `apply_needed` does not list it.

`cache apply --json` is `cache-apply/v1`: `home`, `parent_home`, `dry_run`,
`recovered`, `changes`, `bytes_freed`, `bytes_needed`, `problems`, and per
class `from`, `to`, `layer`, `source`, `outcome` (`applied`, `unchanged`,
`planned`, `refused`, `skipped`, `failed`), `refusal`, `skipped`, `error`,
`bytes_freed`, `bytes_freed_measured`, `bytes_needed`, `bytes_needed_known`,
`notes` and `steps[]` (`action`, including `keep-aside` and `provision-checkout`, `path`, `target`, `detail`, `tool`,
`store_key`, `bytes_freed`, `bytes_needed`). Exit 0, 1 on a refusal or
failure, 2 for an unknown class or not a home. A frozen home is refused.

### The shape record

For `repos` the row is written from what the home holds when the clone or the
apply finished, not from the home's own layer: a home whose repositories are
git worktrees records `shared`. A home whose repositories are held in
different modes (each manifest is a layer) records `mixed`: the record names no
single mode, and the per-repository rows of `cache describe` and `cache report`
say how each is held. `cache describe`, `cache report`, this record (which
`skt status` prints) and `repo show` read one answer (`policy/ReposShape`).

`cache/applied-shape.json` (`policy/CacheShapeRecord`) is the model's `shaped`:
per class the mode it was last made to match, the deciding layer, who wrote it
(`home clone` or `cache apply`), and for `link` the links placed and the trees
declared but absent; for `shared`, the trees kept private. It holds no
absolute path: the parent is the one `home.provenance.json` names. A home with
no record is read from the disk.

## `cache report` (MRC-11)

Per class: `mode`, `layer`, `source`, `applied`, `observed`, `in_sync`,
`apparent_bytes` (file lengths), `private_bytes` (blocks this home alone
holds), `measured`, `measure_note`, `files`, `symlinks`,
`files_sharing_blocks`, `hard_linked_files`, `unmeasured_files`,
`shared_store` (`bytes`, `entries[]` with `key`, `slot`, `outputs`, `bytes`,
`store`, `entry_present`), `links` (`bytes` reachable through links,
`links[]`, `declared_absent`), `would_free_bytes`, `kept_private`,
`cheaper_modes` and `trees[]`. Top level: `schema` (`cache-report/v1`), `home`,
`parent_home`, `instrument` (`name`, `measured`, `reason`,
`private_bytes_means`), `dirs`, `class_totals`, `home_totals` (the whole home,
which is what removing it frees), `apply_needed`, `apply_command`, `problems`
and `store` (null without `--store`; else `root`, `entries`, `bytes`,
`private_bytes`, `references`, `stale_references`, `unreferenced_entries`,
`unreferenced_bytes`, `reclaim_command`).

Private bytes are measured, never estimated (`store/DiskProbe`): on macOS,
`getattrlist(2)` with `ATTR_CMNEXT_PRIVATESIZE` per regular file, called
through `java.lang.foreign`. A copy-on-write clone answers 0; a hard-linked
file is counted once and only when every one of its links is inside the tree.
Links are counted and never followed. Where the call is not available (Linux,
a volume that does not answer it) `private_bytes` is null, `measured` is false
and `instrument.reason` says why; apparent bytes and the link and store counts
are still reported.
