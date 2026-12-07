-------------------------- MODULE MonoRepoBuildInternal -------------------------
\* monorepo-cache epic, DESIRED slice: one mono-repo's build runner (moon) --
\* the pinned version, the targets as DAG artifacts, who answers "is it fresh",
\* and the runner's output store across two checkouts of one repository.
\* Ticket MRC-13 (and MRC-14's "a workflow is a moon task").
\*
\* WHY A SIBLING OF External AND NOT A DIMENSION INSIDE IT. External's artifact
\* DAG decides freshness by fingerprints skill-manager computes. The point of
\* MRC-13 is an artifact kind whose freshness skill-manager does NOT compute,
\* and whose cache is another program's store placed by the cache description.
\* Neither an input hash owned by a foreign tool nor an in-flight build exists
\* in External; this module holds them alone.
\*
\* THE ABSTRACTION. Two checkouts of one repository: "main" (the primary
\* checkout, where the shared store sits) and "wt" (a git worktree of it). One
\* target stands for all of them. The runner hashes a checkout's inputs; that
\* hash is the ORACLE and skill-manager never computes it.
\*   runner       -- the runner version pinned in skill-manager-repo.toml, or None
\*   artifacts    -- the DAG artifacts recorded for the repository's targets
\*   input[w]     -- the runner's input hash for the checkout as it is now
\*   output[w]    -- the input hash the outputs present in w were built from
\*   building[w]  -- the key of a real build in flight in w, or None
\*   entries[s]   -- how many entries store s holds for each key ("main": the
\*                   store beside the primary checkout; "wt": a store of w's own)
\*   wasted       -- ghost: checkouts that really built a key the primary's
\*                   store already held
\*
\* MEASURED, NOT POLICY (results/epic-monorepo-cache/baseline/moon-preconditions.md,
\* moon 2.6.8): there is no cross-worktree build lock, so two checkouts may
\* both really build one key; both succeed and the store keeps one entry. The
\* store write below is that measurement, an assumption about the runner.
\*
\* THE POLICY CONSTANTS:
\*   RunnerCache     -- the cache description's mode for the runner-output
\*                      class in the worktree: "shared" (the primary's store,
\*                      read and written), "link" (the primary's store,
\*                      read-only), "private" (a store of its own), "none" (the
\*                      worktree does not build and holds nothing). All four
\*                      are healthy; each has a passing configuration.
\*   StorePlacement  -- "PER_CHECKOUT" (moon's default: every checkout archives
\*                      into its own .moon/cache) | "WITH_PRIMARY" (the
\*                      generated workspace config turns the shared store on).
\*   FreshnessSource -- "OWN_HASH" (skill-manager fingerprints what it knows
\*                      of and compares) | "RUNNER" (the runner's answer).
\*
\* NO CASE ADAPTERS. Test graphs and CI steps are not state here.
\*
\* HOW TO RUN (from this directory):
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal.cfg              -> No error
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal_{link,private,none}.cfg -> No error
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal_regression_*.cfg -> MUST FAIL
\*   run_tlc.sh MonoRepoBuildInternal.tla MonoRepoBuildInternal_probe_concurrent.cfg -> MUST FAIL (reach)

EXTENDS Naturals, FiniteSets

CONSTANTS
  Pins,            \* runner versions a manifest can pin
  Hashes,          \* input hashes the runner can compute
  Targets,         \* the runner's <project>:<task> list for this repository
  None,
  RunnerCache,
  StorePlacement,
  FreshnessSource

ASSUME RunnerCache \in {"shared", "link", "private", "none"}
ASSUME StorePlacement \in {"PER_CHECKOUT", "WITH_PRIMARY"}
ASSUME FreshnessSource \in {"OWN_HASH", "RUNNER"}

Checkouts == {"main", "wt"}

VARIABLES runner, artifacts, input, output, building, entries, wasted

vars == << runner, artifacts, input, output, building, entries, wasted >>

TypeOK ==
  /\ runner \in Pins \cup {None}
  /\ artifacts \subseteq Targets
  /\ input \in [Checkouts -> Hashes]
  /\ output \in [Checkouts -> Hashes \cup {None}]
  /\ building \in [Checkouts -> Hashes \cup {None}]
  /\ entries \in [Checkouts -> [Hashes -> 0..2]]
  /\ wasted \subseteq Checkouts

Init ==
  /\ runner = None
  /\ artifacts = {}
  /\ input \in [Checkouts -> Hashes]
  /\ output = [w \in Checkouts |-> None]
  /\ building = [w \in Checkouts |-> None]
  /\ entries = [s \in Checkouts |-> [k \in Hashes |-> 0]]
  /\ wasted = {}

-----------------------------------------------------------------------------
\* DERIVED VIEWS

SharesPrimaryStore == RunnerCache \in {"shared", "link"} /\ StorePlacement = "WITH_PRIMARY"

\* The store a checkout's runner reads.
StoreOf(w) == IF w = "main" \/ SharesPrimaryStore THEN "main" ELSE "wt"

\* A link is read-only for the linking home.
MayWrite(w) == w = "main" \/ ~(SharesPrimaryStore /\ RunnerCache = "link")

MayRun(w) == w = "main" \/ RunnerCache # "none"

\* THE ORACLE. The runner's answer for a checkout: the outputs present were
\* built from the inputs as they are now.
RunnerSaysFresh(w) == output[w] # None /\ output[w] = input[w]

\* What the artifact DAG reports for the target in a checkout. "OWN_HASH" is a
\* fingerprint over what skill-manager knows of (the manifest, the pin), which
\* an edit to the task's real inputs does not move.
DagSaysFresh(w) ==
  IF FreshnessSource = "RUNNER" THEN RunnerSaysFresh(w) ELSE output[w] # None

-----------------------------------------------------------------------------
\* ACTIONS

\* @command DeclareRepoBuildRunner             (MRC-13)
\* @port MonoRepoParser([build]) + BuildRunner (new) + the pinned-CLI backends
\* The manifest pins a runner version; it is provisioned as a pinned CLI, the
\* runner's task list is read, and each target becomes ONE artifact.
DeclareRepoBuildRunner(p) ==
  /\ runner # p
  /\ runner' = p
  /\ artifacts' = Targets
  /\ UNCHANGED << input, output, building, entries, wasted >>

\* A source edit in one checkout: the runner's input hash moves. No
\* skill-manager code runs.
EditInputs(w) ==
  /\ \E k \in Hashes \ {input[w]}: input' = [input EXCEPT ![w] = k]
  /\ UNCHANGED << runner, artifacts, output, building, entries, wasted >>

\* @command RunRepoBuildTask                   (MRC-13: `skt moon run <target>`,
\*                                              also a workflow, MRC-14)
\* @port BuildRunner -> the pinned moon, in the checkout that owns the cwd
\* The runner hashes the inputs. A key its store holds is a cache HIT: outputs
\* are restored and nothing is built. Otherwise a real build starts.
RunRepoBuildTask(w) ==
  /\ runner # None
  /\ MayRun(w)
  /\ building[w] = None
  /\ ~RunnerSaysFresh(w)
  /\ LET k == input[w]
     IN IF entries[StoreOf(w)][k] > 0
          THEN /\ output' = [output EXCEPT ![w] = k]
               /\ UNCHANGED << building, wasted >>
          ELSE /\ building' = [building EXCEPT ![w] = k]
               /\ wasted' = IF entries["main"][k] > 0 THEN wasted \cup {w} ELSE wasted
               /\ UNCHANGED output
  /\ UNCHANGED << runner, artifacts, input, entries >>

\* The real build ends: the outputs are in the checkout and, where the mode
\* lets this checkout write, archived under the key. The write is idempotent
\* per key (measured): a second writer of one key leaves one entry.
FinishRepoBuildTask(w) ==
  /\ building[w] # None
  /\ LET k == building[w]
     IN /\ output' = [output EXCEPT ![w] = k]
        /\ entries' = IF MayWrite(w)
                        THEN [entries EXCEPT ![StoreOf(w)][k] = 1]
                        ELSE entries
  /\ building' = [building EXCEPT ![w] = None]
  /\ UNCHANGED << runner, artifacts, input, wasted >>

Next ==
  \/ \E p \in Pins: DeclareRepoBuildRunner(p)
  \/ \E w \in Checkouts:
       \/ EditInputs(w)
       \/ RunRepoBuildTask(w)
       \/ FinishRepoBuildTask(w)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* MRC-13. Nothing is built, restored or recorded without a pinned runner, and
\* with one each target is exactly one artifact.
EachTargetIsOneArtifactOfThePinnedRunner ==
  IF runner = None
    THEN /\ artifacts = {}
         /\ \A w \in Checkouts: output[w] = None /\ building[w] = None
    ELSE artifacts = Targets

\* MRC-13. The artifact's freshness is the runner's answer, in every checkout
\* and after every edit: skill-manager computes no hash of its own.
FreshnessIsTheRunnersAnswer ==
  \A w \in Checkouts: DagSaysFresh(w) = RunnerSaysFresh(w)

\* MRC-13. Under shared and link the worktree uses the store beside the primary
\* checkout: it keeps none of its own, and never really builds a key that
\* store already holds (a run in one checkout is a cache hit in the other).
CheckoutsOfOneRepositoryShareTheRunnerStore ==
  RunnerCache \in {"shared", "link"} =>
    /\ wasted = {}
    /\ \A k \in Hashes: entries["wt"][k] = 0

\* MRC-13 (measured). Two checkouts building one key at once both finish, and
\* the store ends with one entry for it.
TheStoreHoldsOneEntryPerKey ==
  \A s \in Checkouts: \A k \in Hashes: entries[s][k] <= 1

\* MRC-13, DISK (c). Mode none: the worktree does not build and holds nothing.
ModeNoneHoldsNothing ==
  RunnerCache = "none" =>
    /\ output["wt"] = None
    /\ building["wt"] = None
    /\ \A k \in Hashes: entries["wt"][k] = 0

\* REACH PROBE, expected to FAIL under the healthy constants: the two checkouts
\* really do build one key at the same time, so TheStoreHoldsOneEntryPerKey is
\* not vacuous.
ProbeTwoCheckoutsNeverBuildOneKeyAtOnce ==
  ~(building["main"] # None /\ building["main"] = building["wt"])

=============================================================================
