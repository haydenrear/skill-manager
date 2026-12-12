-------------------------- MODULE MonoRepoBuildInternal -------------------------
\* monorepo-cache epic, DESIRED slice: one mono-repo's build runner (moon) --
\* the pinned version, the explicit step that provisions it, the targets as DAG
\* artifacts, what skill-manager may say about a target's freshness, and the
\* runner's output store across two checkouts of one repository.
\* Ticket MRC-13 (and MRC-14's "a workflow is a moon task").
\*
\* WHY A SIBLING OF External AND NOT A DIMENSION INSIDE IT. External's artifact
\* DAG decides freshness by fingerprints skill-manager computes. The point of
\* MRC-13 is an artifact kind whose freshness skill-manager does NOT compute,
\* and whose cache is another program's store placed by the cache description.
\* Neither an input hash owned by a foreign tool nor an in-flight build exists
\* in External; this module holds them alone.
\*
\* THE ABSTRACTION. Two checkouts of one repository, each in its own home:
\* "main" (the primary clone) and "second", which SecondCheckout says is a git
\* worktree of the primary or a separate full clone. One target stands for all
\* of them. The runner hashes a checkout's inputs; that hash is the ORACLE and
\* skill-manager never computes it.
\*   runner         -- the runner version pinned in skill-manager-repo.toml, or None
\*   provisioned[w] -- the runner version the home of checkout w holds, or None
\*   explicit       -- ghost: the homes `repo provision` has run in
\*   artifacts[w]   -- the DAG artifacts listed for the targets in w's home
\*   input[w]       -- the runner's input hash for the checkout as it is now
\*   output[w]      -- the input hash the outputs present in w were built from
\*   last[w]        -- what the runner last said of the target in w: it has
\*                     never run it, the last run passed, the last run failed
\*   building[w]    -- the key of a real build in flight in w, or None
\*   entries[s]     -- how many entries store s holds for each key. "shared":
\*                     the user-wide store named for the REPOSITORY'S IDENTITY,
\*                     which every checkout of the repository names; "own": a
\*                     store of the second checkout's own
\*   wasted         -- ghost: checkouts that really built a key the shared
\*                     store already held
\*   archived       -- ghost: checkouts that have written the shared store
\*
\* FRESHNESS IS THREE-VALUED AND NEVER "CURRENT" (MRC-13 as built). The runner
\* has no "would this hit" query, so its answer exists only as of the last
\* run: never-run, passed, failed. An input may have moved since a pass, and
\* only the runner can say -- by running, which costs milliseconds when
\* nothing moved. So `artifacts stale` says `stale` after a failed run and
\* `unverifiable` otherwise. skill-manager hashes nothing.
\*
\* MEASURED, NOT POLICY (results/epic-monorepo-cache/baseline/moon-preconditions.md,
\* moon 2.6.8): there is no cross-worktree build lock, so two checkouts may
\* both really build one key; both succeed and the store keeps one entry. The
\* store write below is that measurement, an assumption about the runner.
\*
\* THE POLICY CONSTANTS:
\*   RunnerCache     -- the cache description's mode for the runner's store
\*                      (`moon-store`) in the second checkout: "shared" (the
\*                      repository's store, read and written), "link" (the
\*                      same store, READ-ONLY: a miss builds here and is not
\*                      archived), "private" (a store of its own), "none" (the
\*                      runner's cache is off: the target still runs, and
\*                      builds every time). All four are healthy; each has a
\*                      passing configuration.
\*   SecondCheckout  -- "WORKTREE" | "CLONE". Both are healthy.
\*   StorePlacement  -- "PER_CHECKOUT" (moon's default: every checkout archives
\*                      into its own .moon/cache) | "WORKTREES_OF_PRIMARY" (the
\*                      store sits beside the primary clone and only its git
\*                      worktrees reach it) | "BY_REPOSITORY_IDENTITY" (MRC-13).
\*   FreshnessSource -- "OWN_HASH" (skill-manager fingerprints what it knows
\*                      of and reports the target current) | "RUNNER".
\*   ProvisionOn     -- "INSTALL" (installing the mono-repo reaches npm for the
\*                      runner) | "EXPLICIT" (`repo provision` does).
\*   LinkedStore     -- "READ_WRITE" | "READ_ONLY".
\*   NoneRunnerCache -- "LEFT_ON" (mode none still reads and archives) | "OFF".
\*
\* NO CASE ADAPTERS. Test graphs and CI steps are not state here.
\*
\* SCOPE. A home that holds the repository as a LINK (the repos class, not the
\* runner store's mode) is refused a run: MonoRepoSyncInternal's read-only
\* checkout. The `wrap` prefix, the run log, `--fix` of the workspace file and
\* the exposed-target patterns are not modelled.
\*
\* HOW TO RUN (from this directory):
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal.cfg              -> No error
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal_{link,private,none,clone}.cfg -> No error
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal_regression_*.cfg -> MUST FAIL
\*   tlc2 -continue ... MonoRepoBuildInternal_probe_*.cfg                        -> MUST FAIL (reach)

EXTENDS Naturals, FiniteSets

CONSTANTS
  Pins,            \* runner versions a manifest can pin
  Hashes,          \* input hashes the runner can compute
  Targets,         \* the runner's <project>:<task> list for this repository
  None,
  RunnerCache,
  SecondCheckout,
  StorePlacement,
  FreshnessSource,
  ProvisionOn,
  LinkedStore,
  NoneRunnerCache

ASSUME RunnerCache \in {"shared", "link", "private", "none"}
ASSUME SecondCheckout \in {"WORKTREE", "CLONE"}
ASSUME StorePlacement \in {"PER_CHECKOUT", "WORKTREES_OF_PRIMARY", "BY_REPOSITORY_IDENTITY"}
ASSUME FreshnessSource \in {"OWN_HASH", "RUNNER"}
ASSUME ProvisionOn \in {"INSTALL", "EXPLICIT"}
ASSUME LinkedStore \in {"READ_WRITE", "READ_ONLY"}
ASSUME NoneRunnerCache \in {"LEFT_ON", "OFF"}

Checkouts == {"main", "second"}
Stores == {"shared", "own"}
LastRuns == {"never-run", "passed", "failed"}

VARIABLES runner, provisioned, explicit, artifacts, input, output, last,
          building, entries, wasted, archived

vars == << runner, provisioned, explicit, artifacts, input, output, last,
           building, entries, wasted, archived >>

TypeOK ==
  /\ runner \in Pins \cup {None}
  /\ provisioned \in [Checkouts -> Pins \cup {None}]
  /\ explicit \subseteq Checkouts
  /\ artifacts \in [Checkouts -> SUBSET Targets]
  /\ input \in [Checkouts -> Hashes]
  /\ output \in [Checkouts -> Hashes \cup {None}]
  /\ last \in [Checkouts -> LastRuns]
  /\ building \in [Checkouts -> Hashes \cup {None}]
  /\ entries \in [Stores -> [Hashes -> 0..2]]
  /\ wasted \subseteq Checkouts
  /\ archived \subseteq Checkouts

Init ==
  /\ runner = None
  /\ provisioned = [w \in Checkouts |-> None]
  /\ explicit = {}
  /\ artifacts = [w \in Checkouts |-> {}]
  /\ input \in [Checkouts -> Hashes]
  /\ output = [w \in Checkouts |-> None]
  /\ last = [w \in Checkouts |-> "never-run"]
  /\ building = [w \in Checkouts |-> None]
  /\ entries = [s \in Stores |-> [k \in Hashes |-> 0]]
  /\ wasted = {}
  /\ archived = {}

-----------------------------------------------------------------------------
\* DERIVED VIEWS

\* Does the second checkout reach the repository's store? The store is named
\* by the repository's identity, so a separate clone names the same directory
\* a worktree does. WORKTREES_OF_PRIMARY is moon's shared worktree cache alone.
ReachesSharedStore ==
  /\ RunnerCache \in {"shared", "link"}
  /\ \/ StorePlacement = "BY_REPOSITORY_IDENTITY"
     \/ StorePlacement = "WORKTREES_OF_PRIMARY" /\ SecondCheckout = "WORKTREE"

\* The store a checkout's runner uses.
StoreOf(w) == IF w = "main" \/ ReachesSharedStore THEN "shared" ELSE "own"

\* Mode none turns the runner's cache off: nothing is read, nothing archived.
CacheOff(w) == w = "second" /\ RunnerCache = "none" /\ NoneRunnerCache = "OFF"

\* A link is read-only for the linking home.
MayWrite(w) ==
  /\ ~CacheOff(w)
  /\ ~(w = "second" /\ RunnerCache = "link" /\ LinkedStore = "READ_ONLY")

\* THE ORACLE. The runner's answer for a checkout, had by running: the outputs
\* present were built from the inputs as they are now.
RunnerSaysFresh(w) == output[w] # None /\ output[w] = input[w]

\* What the artifact DAG (`artifacts stale`) reports for the target in a
\* checkout. From the runner's last run it is `stale` (the run failed) or
\* `unverifiable` (it passed, or never ran). "OWN_HASH" is a fingerprint over
\* what skill-manager knows of (the manifest, the pin), which an edit to the
\* task's real inputs does not move: it reports `current`.
DagReport(w) ==
  IF FreshnessSource = "RUNNER"
    THEN (IF last[w] = "failed" THEN "stale" ELSE "unverifiable")
    ELSE (IF output[w] # None THEN "current" ELSE "unverifiable")

-----------------------------------------------------------------------------
\* ACTIONS

\* @command DeclareRepoBuildRunner             (MRC-13)
\* @port MonoRepoParser([build]) + RepoBuild.of
\* The manifest pins a runner version: installing the mono-repo, or a sync
\* that moves the pin, reads it. Nothing is installed -- no home reaches npm
\* for it -- and a home holding another version than the pin is refused a run
\* until it provisions. INSTALL is the reading in which this step provisions.
DeclareRepoBuildRunner(p) ==
  /\ runner # p
  /\ runner' = p
  /\ IF ProvisionOn = "INSTALL"
       THEN /\ provisioned' = [w \in Checkouts |-> p]
            /\ artifacts' = [w \in Checkouts |-> Targets]
       ELSE UNCHANGED << provisioned, artifacts >>
  /\ UNCHANGED << explicit, input, output, last, building, entries, wasted, archived >>

\* @command ProvisionRepoBuildRunner           (MRC-13: `repo provision`)
\* @port BuildRunner.provision -> the npm backend, one home
\* The pinned version is installed into this home as a pinned CLI and the
\* store is placed for the resolved mode. The runner's task list is then
\* readable, and each exposed target becomes ONE artifact. Runs no target.
ProvisionRepoBuildRunner(w) ==
  /\ runner # None
  /\ provisioned[w] # runner
  /\ provisioned' = [provisioned EXCEPT ![w] = runner]
  /\ artifacts' = [artifacts EXCEPT ![w] = Targets]
  /\ explicit' = explicit \cup {w}
  /\ UNCHANGED << runner, input, output, last, building, entries, wasted, archived >>

\* A source edit in one checkout: the runner's input hash moves. No
\* skill-manager code runs, and what the runner LAST said does not move.
EditInputs(w) ==
  /\ \E k \in Hashes \ {input[w]}: input' = [input EXCEPT ![w] = k]
  /\ UNCHANGED << runner, provisioned, explicit, artifacts, output, last,
                  building, entries, wasted, archived >>

\* @command RunRepoBuildTask                   (MRC-13: `skt moon run <target>`,
\*                                              `build repo-build-target:...`,
\*                                              also a workflow, MRC-14)
\* @port BuildRunner.run -> the pinned moon, in the checkout that owns the cwd
\* Refused unless this home holds the pinned version. The runner hashes the
\* inputs. Outputs already built from them, or a key its store holds, is a
\* cache HIT: nothing is built. Otherwise a real build starts. With the cache
\* off (mode none) there is no hit: the target builds every time.
RunRepoBuildTask(w) ==
  /\ runner # None
  /\ provisioned[w] = runner
  /\ building[w] = None
  /\ LET k == input[w]
     IN IF ~CacheOff(w) /\ RunnerSaysFresh(w)
          THEN /\ last' = [last EXCEPT ![w] = "passed"]
               /\ UNCHANGED << output, building, wasted >>
        ELSE IF ~CacheOff(w) /\ entries[StoreOf(w)][k] > 0
          THEN /\ output' = [output EXCEPT ![w] = k]
               /\ last' = [last EXCEPT ![w] = "passed"]
               /\ UNCHANGED << building, wasted >>
        ELSE /\ building' = [building EXCEPT ![w] = k]
             /\ wasted' = IF entries["shared"][k] > 0 THEN wasted \cup {w} ELSE wasted
             /\ UNCHANGED << output, last >>
  /\ UNCHANGED << runner, provisioned, explicit, artifacts, input, entries, archived >>

\* The real build ends. Passed: the outputs are in the checkout and, where
\* the mode lets this checkout write, archived under the key. The write is
\* idempotent per key (measured): a second writer of one key leaves one
\* entry. Failed: nothing is archived and the outputs are as they were.
FinishRepoBuildTask(w, passed) ==
  /\ building[w] # None
  /\ LET k == building[w]
         writes == passed /\ MayWrite(w)
     IN /\ output' = IF passed THEN [output EXCEPT ![w] = k] ELSE output
        /\ entries' = IF writes THEN [entries EXCEPT ![StoreOf(w)][k] = 1] ELSE entries
        /\ archived' = IF writes /\ StoreOf(w) = "shared"
                         THEN archived \cup {w} ELSE archived
  /\ last' = [last EXCEPT ![w] = IF passed THEN "passed" ELSE "failed"]
  /\ building' = [building EXCEPT ![w] = None]
  /\ UNCHANGED << runner, provisioned, explicit, artifacts, input, wasted >>

Next ==
  \/ \E p \in Pins: DeclareRepoBuildRunner(p)
  \/ \E w \in Checkouts:
       \/ ProvisionRepoBuildRunner(w)
       \/ EditInputs(w)
       \/ RunRepoBuildTask(w)
       \/ \E passed \in BOOLEAN: FinishRepoBuildTask(w, passed)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* MRC-13. Nothing is built, restored or listed in a home that does not hold
\* the runner, and in one that does each target is exactly one artifact.
EachTargetIsOneArtifactOfThePinnedRunner ==
  \A w \in Checkouts:
    IF provisioned[w] = None
      THEN /\ artifacts[w] = {}
           /\ output[w] = None /\ building[w] = None /\ last[w] = "never-run"
      ELSE artifacts[w] = Targets

\* MRC-13. Provisioning is an explicit step: a home holds the runner only
\* because `repo provision` ran in it. Installing a mono-repo reaches nothing.
ProvisioningIsExplicit ==
  \A w \in Checkouts: provisioned[w] # None => w \in explicit

\* MRC-13. The artifact's freshness is the runner's answer, in every checkout
\* and after every edit: skill-manager computes no hash of its own. So a
\* target is `stale` exactly when the runner last failed it, and is NEVER
\* reported current.
FreshnessIsTheRunnersAnswer ==
  \A w \in Checkouts:
    /\ DagReport(w) # "current"
    /\ (DagReport(w) = "stale") = (last[w] = "failed")

\* MRC-13. Under shared and link the second checkout -- a git worktree or a
\* separate clone -- uses the repository's store: it keeps none of its own,
\* and never really builds a key that store already holds (a run in one
\* checkout is a cache hit in the other).
CheckoutsOfOneRepositoryShareTheRunnerStore ==
  RunnerCache \in {"shared", "link"} =>
    /\ wasted = {}
    /\ \A k \in Hashes: entries["own"][k] = 0

\* MRC-13. Under link the store is read-only for the linking checkout: a miss
\* builds there and the store gains nothing from it.
ALinkedStoreIsNeverWrittenByTheLinkingCheckout ==
  RunnerCache = "link" => "second" \notin archived

\* MRC-13 (measured). Two checkouts building one key at once both finish, and
\* the store ends with one entry for it.
TheStoreHoldsOneEntryPerKey ==
  \A s \in Stores: \A k \in Hashes: entries[s][k] <= 1

\* MRC-13, DISK (c). Mode none: the runner caches nothing. The second
\* checkout archives into no store. (It still builds: see the probe.)
ModeNoneCachesNothing ==
  RunnerCache = "none" =>
    /\ "second" \notin archived
    /\ \A k \in Hashes: entries["own"][k] = 0

\* REACH PROBES, expected to FAIL under the healthy constants.

\* The two checkouts really do build one key at the same time, so
\* TheStoreHoldsOneEntryPerKey is not vacuous.
ProbeTwoCheckoutsNeverBuildOneKeyAtOnce ==
  ~(building["main"] # None /\ building["main"] = building["second"])

\* Under mode none the second checkout does run its target and hold outputs.
ProbeACheckoutUnderNoneNeverBuilds ==
  ~(RunnerCache = "none" /\ output["second"] # None)

\* A target whose inputs moved after a passing run is still not reported
\* stale: the report is as of the last run.
ProbeAPassedTargetIsAlwaysFresh ==
  \A w \in Checkouts: last[w] = "passed" => RunnerSaysFresh(w)

=============================================================================
