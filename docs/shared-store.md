# Shared store: API summary

MRC-7 (#470) of epic `monorepo-cache` (#463). A cache class whose effective mode
is `shared` is built once per fingerprint into a per-user store and
materialized into each home that needs it. This ticket ships the store and its
first user, the `skill-script` class. MRC-9 adds classes; MRC-11 reshapes homes
with it.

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
uses), give the owner write permission, re-anchor, then replace
`<home>/<output>`. A link at an output path is removed, never followed.

Re-anchoring replaces every anchor with the home's path:

- in every non-binary file of at most 8 MiB (a file with a NUL byte is binary),
  keeping the file's modification time;
- in the target of every absolute symbolic link.

It refuses with `NotRelocatableException`, placing nothing, when:

- a rewritten `#!` line would exceed what the kernel reads (512 bytes on macOS
  and BSD, 256 elsewhere);
- a binary file names the home that built the entry, and this is another home.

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
that spell the home they stand in, so they differ in every home). The unit's bytes are in the key because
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

A home in mode `private` has no `cache/shared-store.json` and none of the above.
