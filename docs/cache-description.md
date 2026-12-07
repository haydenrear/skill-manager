# Cache description: API summary

MRC-5 (#468) of epic `monorepo-cache` (#463). A home's cache description says,
per cache class, how that class is held in the home. This ticket parses,
resolves and reports it. `cache set` changes what a class resolves to and moves
nothing on disk. Shapes are made by `home clone` (MRC-8) and `cache apply`
(MRC-11). Since MRC-7 one thing acts on it: a `skill-script` install that is
not skipped takes its tree from the shared store when the class resolves to
`shared` (`docs/shared-store.md`).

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

The mono-repo layer has no file reader here. MRC-10 parses its manifest, calls
`CacheDescription.parse(table, origin)` and passes the result to
`CacheResolver.forHome(store, monorepo, monorepoBase)`.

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
`kind` is `absent`, `directory`, `link` or `file`. `occupies` reports paths and
entry counts, not bytes; bytes are `cache report` (MRC-11). On failure with
`--json` the document is `{"error": "<code>", "message": "..."}`.
