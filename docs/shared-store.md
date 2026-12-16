# Shared store: API summary

MRC-7 (#470) of epic `monorepo-cache` (#463). A cache class whose effective mode
is `shared` is built once per fingerprint into a per-user store and
materialized into each home that needs it. This ticket ships the store and its
first user, the `skill-script` class. MRC-9 (#472) adds `uv-tools`, `npm` and
`tools`, and decides `pm` (below). `cache apply` (MRC-11, see cache-description.md) reshapes homes with it.

Model: `specs/desired_program_model/CacheInternal.tla`, actions
`BuildIntoSharedStore`, `MaterializeFromSharedStore`, `PruneSharedStore`;
invariants `StoreEntryIsNeverModifiedInPlace`,
`MaterializedTreeMatchesItsStoreEntryAndIsOwned`,
`PruneRemovesOnlyUnreferencedEntries`, `NoTreeNamesAnotherHomeUnlessDeclaredLink`,
`NoHomeWritesAnotherHomesTree`.

The cache description that decides the mode is `docs/cache-description.md`.

## The four rules

1. **An entry is written once.** It is built in a staging directory, made
   read-only, and renamed into place. A key that is already present is never
   rebuilt. Changed inputs are another fingerprint, so another entry.
2. **A materialized tree is the home's own.** It is a copy (a clone where the
   filesystem can, a byte copy where it cannot), owner-writable, with every
   spelling of the place it was built re-anchored to the home it stands in.
   Nothing in the home points into the store.
3. **A materialization is a reference for as long as its tree stands.** The
   home and the store each record it.
4. **Prune removes only entries with no live reference.**

## Location

`SharedStore.open()` resolves, in order:

1. the system property `skillmanager.sharedStore` (one JVM; for tests);
2. the environment variable `SKILL_MANAGER_SHARED_STORE`;
3. the user's cache directory: `~/Library/Caches/skill-manager/shared-store` on
   macOS; elsewhere `$XDG_CACHE_HOME/skill-manager/shared-store`, or
   `~/.cache/skill-manager/shared-store`.

The default is never inside a home. Nothing is created until an entry is
published. A clone needs the store and the home on one volume; a home on
another volume works and pays for a byte copy.

A home records the store path each entry was materialized from. When the store
is moved and the new path configured, `cache report` and `cache apply` look the
entry up at the recorded path first and then in the configured store
(`SharedStore.locate`); the report names the store it found the entry in
(`store`) beside the recorded one (`recorded_store`).

## On-disk layout

```
<store>/v1/
  .lock                                   serializes publish, materialize and prune
  entries/<class>/<fingerprint>/
    entry.json
    payload/<home-relative output>...     laid out as a home lays it out
  refs/<class>/<fingerprint>/<home id>-<slot>.json
  staging/<class>-<fingerprint 16>-<nonce>/   a build in progress
```

`entry.json`:

```json
{
  "schema": 1,
  "class": "skill-script",
  "fingerprint": "<64 hex>",
  "built_at": "2026-12-07T18:45:22Z",
  "outputs": ["bin/cli/tool", "cache/skill-script-unit-tool"],
  "staging_anchors": ["/abs/store/v1/staging/.../payload"],
  "home_anchors": ["/abs/home/.skill-manager"],
  "facts": {"unit": "unit", "tool": "tool", "platform": "darwin-arm64",
            "install_fingerprint": "<64 hex>"},
  "files": 3,
  "bytes": 67108956
}
```

- `outputs` are the home-relative paths the entry provides. Materializing
  replaces each of them in the home.
- `staging_anchors` and `home_anchors` are the spellings (as given, and with
  links resolved) of the staging directory and of the home that ran the build.
  Both mean "the home" inside the payload.
- `facts` is whatever the builder said. The store does not read it.

### The reference record

A materialization is recorded on both sides, so prune never searches the disk
for homes.

Store side, `refs/<class>/<fingerprint>/<home id>-<slot>.json` (`home id` is the
first 16 hex of the SHA-256 of the home's absolute path):

```json
{"schema": 1, "class": "skill-script", "fingerprint": "<64 hex>",
 "home": "/abs/home/.skill-manager", "slot": "unit--tool",
 "outputs": ["bin/cli/tool", "cache/skill-script-unit-tool"],
 "materialized_at": "2026-12-07T18:45:23Z"}
```

Home side, `<home>/cache/shared-store.json`:

```json
{"schema": 1,
 "slots": {"skill-script/unit--tool": {
   "class": "skill-script", "slot": "unit--tool", "fingerprint": "<64 hex>",
   "store": "/abs/store", "outputs": ["bin/cli/tool", "cache/skill-script-unit-tool"],
   "facts": {"install_fingerprint": "<64 hex>"},
   "materialized_at": "2026-12-07T18:45:23Z"}}}
```

A **slot** is the home's name for one use of a class (`<unit>--<tool>` for
skill-script). A home holds one entry per slot; materializing another entry
into the slot releases the first.

A reference is **live** when the home's record for the slot still names the
entry and at least one of the recorded outputs exists in the home. Removing the
tree, removing the home, or rebuilding the slot privately ends it. The home
record lives under `cache/`, which `home clone` does not copy: a clone holds
neither the tree nor a claim to it, and materializes for itself.

## Types (`dev.skillmanager.store.SharedStore`)

```java
public final class SharedStore {
    static final String ENV = "SKILL_MANAGER_SHARED_STORE";
    static final String PROPERTY = "skillmanager.sharedStore";
    static final String HOME_RECORD = "cache/shared-store.json";
    static final int SCHEMA = 1;

    static SharedStore open();              // property, else env, else defaultRoot()
    static SharedStore at(Path root);
    static Path defaultRoot();
    Path root();

    record Key(String cacheClass, String fingerprint) {}   // [a-z0-9-]+ and 16..128 hex
    record Entry(Key key, Path dir, List<String> outputs, List<String> stagingAnchors,
                 List<String> homeAnchors, Map<String, String> facts, String builtAt,
                 long files, long bytes) { Path payload(); }
    record Publication(Entry entry, boolean built) {}
    record Materialization(Entry entry, boolean built, Path home, String slot,
                           List<String> outputs, int reanchored) {}
    record Reference(Key key, Path home, String slot, List<String> outputs,
                     String materializedAt, boolean live, Path record) {}
    record HomeSlot(Key key, String slot, Path store, List<String> outputs,
                    Map<String, String> facts, String materializedAt) {}
    record PruneReport(List<Entry> removed, List<Entry> kept, List<Reference> staleReferences,
                       long bytesRemoved, boolean dryRun) {}

    @FunctionalInterface interface Builder { List<String> build(Path staging) throws IOException; }
    final class NotRelocatableException extends IOException {}
    final class EntryGoneException extends IOException {}

    // The one call a backend needs: publish on a miss, then materialize.
    Materialization obtain(Key key, String slot, Path homeRoot, Path buildingHome,
                           Map<String, String> facts, Builder builder) throws IOException;

    Publication publish(Key key, Path buildingHome, Map<String, String> facts, Builder builder) throws IOException;
    Materialization materialize(Key key, String slot, Path homeRoot) throws IOException;
    static void release(Path homeRoot, String cacheClass, String slot) throws IOException;

    Optional<Entry> find(Key key);
    List<Entry> list();
    List<Reference> references(Key key);
    static List<HomeSlot> materialized(Path homeRoot);                       // reads the home only
    static Optional<HomeSlot> materialized(Path homeRoot, String cacheClass, String slot);

    PruneReport prune(boolean dryRun) throws IOException;
}
```

The store is class-agnostic: it never reads a class name or a fact. A new class
needs a `Key`, a slot name, and a `Builder`.

### `Builder`

`build(staging)` fills `staging` the way a home is laid out and returns the
home-relative paths it wrote (`cache/x`, `bin/cli/y`, `venvs/z`). Each returned
path must exist under `staging`, be relative, and stay inside it. An empty list
is refused. A builder that throws publishes nothing and its staging directory is
removed.

### Publish

- A key that exists returns `built = false` and runs no builder.
- The build runs outside the store lock. Two homes that miss the same key both
  build; one rename wins, the other build is discarded, and both callers get
  the published entry.
- After the rename every file and directory of the entry has no write bit.
  A plain `rm -rf` of a store therefore fails on its directories; use `cache
  store prune`, or `chmod -R u+w` first.

### Materialize

For each output: copy `payload/<output>` to a temporary sibling of
`<home>/<output>` (`Fs.copyRecursive`, the `COPY_ATTRIBUTES` path `HomeCloner`
uses), give the owner write permission, re-anchor. When every output is
prepared, swap them in.

**The swap is all or nothing** (MRC-17). What stands at an output path is
renamed aside, never deleted first, and the prepared copy is moved in. If any
move fails, the copies already placed are removed and everything set aside is
put back: the home holds what it held, and `cache/shared-store.json` still
describes it. A link at an output path is removed, never followed.

**What stood there is deleted only when nothing is lost by it.** That is: a
materialization this home recorded for the slot; a symbolic link; a cold shim;
a file equal to the one replacing it; an empty directory; or a tree that is
file for file what an install recorded (`cache/tree-records/`, see
[cache-description.md](cache-description.md)), which an install reproduces.
Anything else, a private build nobody recorded or a file some other tool put
at `bin/cli/<name>`, is kept beside the output as `.<name>.kept-<UTC time>`
and named in a warning. The entry still takes the output path.

Re-anchoring replaces every anchor with the home's path, **where it occurs as
that path**: followed by the end of the file, a `/`, or a character that cannot
continue a file name. `/x/.skill-manager` inside `/x/.skill-manager-other/...`
or `/x/.skill-manager.bak` is another directory's name and is left alone
(MRC-17; text used to be a raw substring replace while links already asked for
the boundary). It is replaced:

- in every non-binary file of at most 8 MiB (a file with a NUL byte is binary),
  keeping the file's modification time;
- in the target of every absolute symbolic link.

It refuses with `NotRelocatableException`, placing nothing, when:

- a rewritten `#!` line would exceed what the kernel reads (512 bytes on macOS
  and BSD, 256 elsewhere);
- a binary file names the home that built the entry, and this is another home;
- a file over 8 MiB, which is never rewritten, is text naming any anchor, or a
  binary naming the home that built the entry (MRC-11; such a file used to be
  copied unread).

A staging path left in a binary file (a `.pyc` holds its source path) is left:
it names a directory that no longer exists.

File modes are the entry's plus owner-write. A file the build left without
owner-write gains it.

### Prune

Under the store lock: for each entry, reference records that are not live are
deleted; an entry with no live reference is deleted with its `refs/` directory.
Staging directories older than 24 hours are deleted. `prune(true)` removes
nothing and reports what would be.

## Commands

```
skill-manager cache store list  [--store <dir>] [--json]
skill-manager cache store prune [--store <dir>] [--dry-run] [--json]
```

Neither needs a home. Exit codes: 0; 1 when a prune fails.

`cache store list --json`:

```json
{"schema": 1, "store": "/abs/store",
 "entries": [{"class": "skill-script", "fingerprint": "<64 hex>",
   "built_at": "...", "files": 3, "bytes": 67108956,
   "outputs": ["bin/cli/tool", "cache/skill-script-unit-tool"],
   "facts": {"unit": "unit", "tool": "tool"},
   "referenced": true,
   "references": [{"home": "/abs/home/.skill-manager", "slot": "unit--tool",
                   "live": true, "materialized_at": "..."}]}]}
```

`cache store prune --json`:

```json
{"schema": 1, "store": "/abs/store", "dry_run": false,
 "removed": [{"class": "skill-script", "fingerprint": "<64 hex>", "bytes": 1}],
 "kept": [{"class": "skill-script", "fingerprint": "<64 hex>", "bytes": 67108956}],
 "stale_references": [{"home": "...", "slot": "...", "live": false,
                       "materialized_at": "...", "class": "...", "fingerprint": "..."}],
 "bytes_removed": 1}
```

## The skill-script class

`SkillScriptBackend` asks
`CacheResolver.forHome(store).resolve(CacheClass.SKILL_SCRIPT, unit)` and takes
the shared path only when the mode is `shared`. Every other mode runs the code
that ran before this ticket. A description that cannot be read is a warning and
a private install.

The skip check is unchanged and comes first: a matching `install_fingerprint`
in `cli-lock.toml` with the declared binary usable does nothing, in either
mode. So changing a home's description alone moves nothing; a reshape of an
existing home is `cache apply` (MRC-11).

**Key.** `skill-script/<fingerprint>`, where the fingerprint is the SHA-256
(scheme `shared-store-skill-script-v1`) of the unit name, the tool name, the
platform, the `install_fingerprint` the lock records (the `skill-scripts/` tree,
the script path and its args), and every file of the unit root the script runs
from except `.git/`, `__pycache__/`, `.venv/` and `node_modules/` (derived trees
that spell the home they stand in, so they differ in every home) and the
packaging by-products `*.egg-info/`, `.eggs/`, `*.pyc` and `*.pyo` (MRC-17: a
script that runs `pip install -e` on the unit writes them into the unit, and
the key then moved on every run; `build/` and `dist/` still count, since they
can be authored). A private run over a tree that came from the store releases
the home's reference before the script runs, so a failed run never leaves the
home claiming the entry. The unit's bytes are in the key because
a script that installs the unit's own package builds a different tree from
different sources, and the install fingerprint does not cover them.

**Slot.** `<unit>--<tool>`.

**A hit** copies the entry into the home and runs nothing. No file is written
under `logs/skill-scripts/`.

**A miss** runs the script once, with `SKILL_MANAGER_HOME` naming the staging
directory. Staging looks like the home: `cache/` and `bin/cli/` are empty and
the script's to write; every other entry is a link to the home's own, so the
unit (`SKILL_DIR`), the bundled package managers and anything else the script
reads resolve. The links are removed before the entry is published. The entry's
outputs are what the script left under `cache/` and `bin/cli/`. The script's log
is written to the building home's `logs/skill-scripts/`.

**A script that writes elsewhere** (another directory of the home, or outside
it) has written something the entry does not hold. If it did not write its
declared `binary` into `bin/cli`, the build is refused with the advice to set
the class private. Otherwise the gap is silent: leave such a unit private.

**`--force-scripts` and `build --force`** over unchanged inputs materialize the
entry again. They never rebuild an entry.

**Fallback.** `NotRelocatableException` is a warning and a private install in
that home.

**Back to private.** A private script run in a slot that held a materialized
tree releases the reference.

## The uv-tools class (MRC-9)

`PipBackend` takes the shared path when `uv-tools` resolves to `shared` for the
requesting unit (`SharedUvTool`). The presence check comes first, as in private.

**Key.** `uv-tools/<fingerprint>`, scheme `shared-store-uv-tools-v1`: the
declared spec verbatim, the version of the distribution it resolves to, the
Python implementation and version (`cpython-3.13.1`), and the platform.

- The resolved version is known before anything is installed. An exact pin
  (`name==1.2.3`, extras allowed) states it. Any other spec is put to
  `uv pip compile --no-deps`, which reads index metadata and installs nothing.
  When neither gives a version (a URL or path requirement, or the index cannot
  be reached) the tool is installed privately, with a warning.
- The interpreter is the one `uv python find` names, and the build passes it
  to `uv tool install --python`. Its path is not in the key. When uv names no
  interpreter the tool is installed privately (uv may then download one).
- Transitive dependencies are not in the key. Two homes that hit one entry get
  the dependency versions the first build resolved.

**Slot.** The distribution name (`venvs/<name>`).

**Entry.** `venvs/<name>` and nothing else. `bin/cli` is not in it. A build
runs `uv tool install` with `UV_TOOL_DIR` and `UV_TOOL_BIN_DIR` naming the
staging view; `UV_LINK_MODE=hardlink` becomes `copy`, because sealing a
hard-linked file would seal the package cache's copy.

**Refused before publishing** (`SharedToolTree.requireRelocatable`), with the
file named, and installed privately instead:

- a compiled file other than `.pyc` that spells the build directory;
- a text file over 8 MiB that spells it (the store does not rewrite those);
- a built version that is not the keyed one;
- a build that fails. The shared build names its interpreter and a private
  install lets uv choose, so the private install is still tried and is what
  reports a package that cannot be installed.

**After the copy** (`SharedUvTool.repair`, then `verify`):

| What | How |
| --- | --- |
| entry-point shebangs, `activate*`, `uv-receipt.toml`, `.pth`, `direct_url.json` | the store's text rewrite: build directory to this home |
| `bin/python`, `pyvenv.cfg` `home` | left when the link reaches an executable; otherwise linked to the interpreter `uv python find` names now, and `home` set to its directory |
| a `bin/` script whose `#!` names a Python outside the environment | pointed at `bin/python` |
| `RECORD` rows of files under `bin/` | hash and size recomputed where the bytes changed; a `RECORD` with no such row is not written |
| `bin/cli/<entry point>` | linked in the home from `uv-receipt.toml`'s entry points |
| check | `bin/python` runs, reports this environment as `sys.prefix`, and `importlib.metadata.version(<name>)` is the keyed version; the declared tool is usable from `bin/cli` |

**A rewritten file is private to the home.** A materialized file shares its
bytes with the store's copy until something writes it. Every file a row of
this table rewrites (an entry script, `pyvenv.cfg`, a `RECORD` holding an entry
script's row) is from then on this home's own bytes in full, however small the
change: for `httpie`, about 106 KB across six `RECORD` files. The check itself
adds nothing: it runs `bin/python -B` with `PYTHONDONTWRITEBYTECODE=1` (MRC-17;
it used to leave 8-20 KB of `.pyc` in each home). Bytecode a later run of the
tool writes is the home's own too.

A copy that fails any step is removed, its reference released, and the tool is
installed privately with a warning that says which step.

**Lock and fingerprint.** `PipBackend.fingerprint` reads the `.dist-info` in
`venvs/<name>`, which the copy holds, so the `cli-lock.toml` row is the row a
private install writes. The entry's `install_fingerprint` fact is that digest.

## The npm class (MRC-9)

`NpmBackend` takes the shared path when `npm` resolves to `shared` for the
requesting unit (`SharedNpmTree`).

**Key.** `npm/<fingerprint>`, scheme `shared-store-npm-v1`: the requesting
unit, the declared spec verbatim, the resolved version, the platform, and the
bundled Node's version. The unit is in the key because the tree's place in a
home is `npm/<unit>/...`: two units asking for one package are two entries.

- An exact spec (`name@1.2.3`) states the version. Any other is put to
  `npm view <spec> version`; a range takes the highest version listed. When
  that gives none the package is installed privately, with a warning.

**Slot.** `<unit>--<package>` with characters outside `[A-Za-z0-9._-]` replaced.

**Dependencies.** `npm install -g` nests a package's dependencies under the
package (`lib/node_modules/<pkg>/node_modules`), so the package directory the
entry keeps holds them. Measured on `rimraf@5.0.5` (41 dependencies) and
`@moonrepo/cli@2.6.8`, whose platform binary is a separate package: a second
home that materialized both ran each without an install
(`results/epic-monorepo-cache/tickets/MRC-17/live-npm.txt`). An install that
does place a package *beside* the declared one is refused before publishing
(`requireNothingBeside`) and installed privately, whole: the entry is pruned to
the package directory and would not hold it.

**Entry.** `npm/<unit>/lib/node_modules/<package>`: the package with the
dependencies a global install nests under it. Not the prefix, so a unit with
two npm packages holds two entries side by side.

**Refused before publishing**, and installed privately instead: a package npm
installed as a link (a local directory spec); a relative link that leaves the
package; a compiled file that spells the build directory (a native addon); a
built version that is not the keyed one; a build that fails.

**After the copy:**

| What | How |
| --- | --- |
| absolute paths in text files | the store's text rewrite |
| `npm/<unit>/bin/<name>` | made from the package's own `bin` declaration, as a relative link (`SharedNpmTree.linkBins`) |
| `bin/cli/<name>` | linked in the home to the prefix link |
| check | the bundled Node reads the copied `package.json` and its version is the keyed one; each `bin/cli` link reaches an executable |

A copy that fails is removed and the package is installed privately.

**Lock and fingerprint.** `NpmBackend.fingerprint` reads the installed
`package.json`, so the row is a private install's.

## The tools class (MRC-9)

`tools/` has no installer of its own: skill-script installers write it. In mode
`shared` it is part of the skill-script entry of the script that wrote it.

- It takes effect only for a unit whose `skill-script` class is also `shared`.
- The staging view then holds a real `tools/` with links to the tools the home
  already has. What the script wrote there is an output of its entry
  (`tools/<name>`), copied into every home that materializes the entry.
- Such an entry has the key field `outputs = cache,bin/cli,tools` and the fact
  `captures = tools`. An entry built with `tools` not shared keeps its MRC-7
  key and outputs.
- With `tools` not shared, a script's write under `tools/` reaches the building
  home only (MRC-7 DF-02, unchanged).

## The pm class: `shared` is accepted and does nothing (MRC-9)

`pm/` (the bundled uv and node) is carried by `home clone`, which shares its
blocks with the parent home on a copy-on-write filesystem. The baseline
measured 0 private bytes of 203 MB in a worktree home. A store entry would
share the same blocks a second way, add a path-repair step to a toolchain every
other install depends on, and save nothing. So:

- `pm = "shared"` is a valid description and changes no behaviour: `pm/` is
  cloned and provisioned exactly as in `private`.
- `cache describe` says so: the `pm` row carries `shared_effect` ("no effect:
  ...") in JSON and a `shared:` line in the human report.
- On a filesystem that cannot clone, `pm/` is a byte copy per home in either
  mode. That cost is not addressed here.

## The artifact DAG

A home that materialized an entry names it:

- `cli-shim:skill-script/<tool>` and `provisioned-tree:cache/<dir>` each gain
  the input `shared-store:<class>/<fingerprint>` (`ArtifactIds.sharedStoreInput`),
  read from the home's `cache/shared-store.json` by output path. The scheme is
  terminal in `ArtifactGraph`: the entry is outside the home.
- The shim's record gains `store_entry` and `store_entry_install_fingerprint`.
- `artifacts stale` decides these artifacts as before, by the install
  fingerprint. One case is added: a lock row that records other inputs than the
  entry the tree came from is `stale`.
- `build` says, in the plan, that the rebuild materializes the entry for the
  current inputs and never rewrites an entry.

For uv-tools and npm (MRC-9) the entry holds the tree and not the `bin/cli`
link, so the join is by path: `cli-shim:pip/<tool>` and `cli-shim:npm/<tool>`
take the input from the materialized tree their link ends in, and
`provisioned-tree:npm/<unit>` names every entry materialized beneath it.
`store_entry_install_fingerprint` is the `pip-v1` / `npm-v1` digest, which is
what the lock row records, so a materialized tool is not `stale`.

A home in mode `private` has no `cache/shared-store.json` and none of the above.
