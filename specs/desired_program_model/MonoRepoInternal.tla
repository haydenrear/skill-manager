---------------------------- MODULE MonoRepoInternal ----------------------------
\* monorepo-cache epic, DESIRED slice: what an installed mono-repo IS in one
\* home -- which directories are its members, how a member is named and found,
\* what its records say, and what is derived from it. Tickets MRC-6, MRC-10,
\* MRC-12 (the record half of sync) and MRC-14.
\*
\* WHY A SIBLING OF SkillManager AND NOT A DIMENSION INSIDE IT. SkillManager
\* keys an installed unit by its bare name and has no container above a plugin.
\* The questions here are about what that leaves out: a second unit with the
\* same bare name in another repository, a record that names a repository AND a
\* path inside it, and a commit that belongs to the repository rather than to
\* the unit. Adding a repository dimension to every unit in SkillManager
\* multiplies a monolith for one container kind; this module holds it alone,
\* the way CliPinInternal holds a pin's version.
\*
\* SIBLINGS. MonoRepoSyncInternal: where the checkout lives in a chain of homes
\* and how edits travel between them (MRC-10 layout, MRC-12 custody).
\* MonoRepoBuildInternal: the pinned runner and its output store (MRC-13).
\*
\* THE ABSTRACTION. Repositories Repos. A directory inside a repository is
\* named by the unit it holds (Dirs), so a path and a unit name are one value.
\*   Units        -- directories a repository's manifest may list as members
\*   FixtureDirs  -- directories that HOLD a unit manifest and are never listed
\*                   (fixtures, examples, vendored copies)
\*   upstream[r]  -- the remote's commit and the member list its manifest has
\*   checkout[r]  -- this home's checkout: the commit it is at and the member
\*                   list read at that commit, or None (not installed)
\*   member[r,d]  -- the installed record of member <r>/<d>, or None
\*   standalone   -- one unit installed alone from a repository subpath
\*                   (MRC-6), keyed by its bare name as today, or None
\*   derived[r]   -- the per-repository derived DATA (MRC-14), or None: the
\*                   commit and members it was generated from, and whether it
\*                   was generated after the checkout moved outside
\*   outside[r]   -- the checkout has moved since skill-manager last restated
\*                   its records, by a step skill-manager did not make: a
\*                   commit made with git, a manifest edited in place, the
\*                   parent's checkout moving under a home that only links
\*   flat[d]      -- who holds the FLAT name d in this home (an agent's skills
\*                   directory and the plugin marketplace hold one unit per
\*                   bare name): a repository, "standalone", or None
\*   displaced    -- ghost: an install took a flat name from a unit that
\*                   still held it
\*   hooks        -- how many hook registrations the home's agents carry
\*   last         -- the outcome of the last name lookup
\*
\* THE FLAT-NAME RULE (MRC-10, MRC-16; per home). <repo>/<unit> is an identity
\* inside a home and an agent has no such thing. When several installed units
\* share a bare name, the one installed FIRST keeps the flat name; the others
\* are installed, addressable by their qualified names, and NOT projected.
\* `install` says so and `repo show` reports `holds_flat_name`. When the holder
\* leaves, the name passes to a unit that is still installed.
\*
\* DERIVED DATA IS CURRENT AFTER EVERY MOVE skill-manager MAKES (MRC-14). It
\* is rewritten in the step that moves the checkout. A move skill-manager did
\* not make leaves it STALE, and that is a legal state: `repo show` reports it
\* with the command that rewrites it, RegenerateDerivedData (`repo derive`).
\*
\* THE POLICY CONSTANTS, one per behaviour the tickets must not ship:
\*   SubpathKind -- "LOCAL_DIR" (today: a unit found below the repository root
\*                  is recorded as a local directory, NEEDS_GIT_MIGRATION) |
\*                  "GIT" (MRC-6).
\*   Membership  -- "RECURSIVE" (every manifest-bearing directory is a member)
\*                  | "LISTED" (definitions.membership: exactly the listed set).
\*   MemberPin   -- "PER_MEMBER" (a member can be pinned or synced apart from
\*                  its repository) | "WITH_REPO" (MRC-12: it cannot).
\*   BareName    -- "FIRST_MATCH" (an ambiguous bare name silently picks one) |
\*                  "REFUSE_AMBIGUOUS" (definitions.collisions).
\*   DeriveOn    -- "INSTALL_ONLY" (derived data written once) |
\*                  "MANIFEST_OR_COMMIT" (MRC-14: regenerated in the step that
\*                  changes either).
\*   DerivedReport -- "TRUSTS_FILE" (a derived file that exists is reported
\*                  current) | "COMPARES_CHECKOUT" (MRC-14: `repo show` and
\*                  `repo derive --check` compare it with the checkout).
\*   FlatName    -- "LAST_INSTALLED" (a later install replaces what an agent
\*                  already loads under the bare name) | "FIRST_INSTALLED".
\*   HookPolicy  -- "PER_REPO" (installing a mono-repo registers a hook) |
\*                  "NONE_ADDED" (definitions.source_location: no new hooks).
\*
\* NO CASE ADAPTERS. The @command annotations name the intended production
\* path. Test graphs and CI steps are not state here (semantic_model_rule).
\*
\* SCOPE. Several standalone subpath units may be installed in the code, two
\* from one repository included, each with its own checkout; the model holds
\* ONE (a bound). A file: coordinate naming a subdirectory that is not inside
\* a git repository stays LOCAL_DIR and is not this slice. Install refusals
\* that are not about names -- already installed, a repository named like an
\* installed unit, a directory that is not a git repository -- are disabled
\* actions here. A merge conflict in a subpath unit's sync changes nothing
\* (the checkout is put back); it has no state in this module.
\*
\* HOW TO RUN (from this directory):
\*   run_tlc.sh MonoRepoInternal.tla MonoRepoInternal.cfg              -> No error
\*   run_tlc.sh MonoRepoInternal.tla MonoRepoInternal_outside.cfg      -> No error
\*   run_tlc.sh MonoRepoInternal.tla MonoRepoInternal_regression_*.cfg -> MUST FAIL
\*   tlc2 -continue ... MonoRepoInternal_probe_reach.cfg               -> MUST FAIL (reach)

EXTENDS Naturals, FiniteSets

CONSTANTS
  Repos,         \* repository identities
  Units,         \* directories a manifest may list
  FixtureDirs,   \* manifest-bearing directories no manifest lists
  MaxCommit,     \* highest commit an upstream reaches
  BaseHooks,     \* hook registrations before any mono-repo is installed
  OutsideMoves,  \* repositories whose checkout may move outside skill-manager (bound)
  None,
  SubpathKind,
  Membership,
  MemberPin,
  BareName,
  DeriveOn,
  DerivedReport,
  FlatName,
  HookPolicy

ASSUME SubpathKind \in {"LOCAL_DIR", "GIT"}
ASSUME Membership \in {"RECURSIVE", "LISTED"}
ASSUME MemberPin \in {"PER_MEMBER", "WITH_REPO"}
ASSUME BareName \in {"FIRST_MATCH", "REFUSE_AMBIGUOUS"}
ASSUME DeriveOn \in {"INSTALL_ONLY", "MANIFEST_OR_COMMIT"}
ASSUME DerivedReport \in {"TRUSTS_FILE", "COMPARES_CHECKOUT"}
ASSUME FlatName \in {"LAST_INSTALLED", "FIRST_INSTALLED"}
ASSUME HookPolicy \in {"PER_REPO", "NONE_ADDED"}
ASSUME OutsideMoves \subseteq Repos
ASSUME Units \cap FixtureDirs = {}

Dirs == Units \cup FixtureDirs
Commits == 0..MaxCommit
Tree == [commit: Commits, listed: SUBSET Units]
Record == [kind: {"GIT", "LOCAL_DIR"}, repo: Repos, subpath: Dirs, commit: Commits]
Keys == Repos \X Dirs
Derived == [commit: Commits, members: SUBSET Dirs, sawOutside: BOOLEAN]
Holders == Repos \cup {"standalone"}

VARIABLES upstream, checkout, member, standalone, derived, outside, flat,
          displaced, hooks, last

vars == << upstream, checkout, member, standalone, derived, outside, flat,
           displaced, hooks, last >>

TypeOK ==
  /\ upstream \in [Repos -> Tree]
  /\ checkout \in [Repos -> Tree \cup {None}]
  /\ member \in [Keys -> Record \cup {None}]
  /\ standalone \in Record \cup {None}
  /\ derived \in [Repos -> Derived \cup {None}]
  /\ outside \in [Repos -> BOOLEAN]
  /\ flat \in [Dirs -> Holders \cup {None}]
  /\ displaced \in BOOLEAN
  /\ hooks \in Nat
  /\ last \in [op: {"NONE", "BARE", "QUALIFIED"},
               outcome: {"NONE", "RESOLVED", "REFUSED", "NOT_FOUND"},
               n: 0..(Cardinality(Repos) + 1)]

Init ==
  /\ upstream \in [Repos -> [commit: {0}, listed: SUBSET Units]]
  /\ checkout = [r \in Repos |-> None]
  /\ member = [k \in Keys |-> None]
  /\ standalone = None
  /\ derived = [r \in Repos |-> None]
  /\ outside = [r \in Repos |-> FALSE]
  /\ flat = [d \in Dirs |-> None]
  /\ displaced = FALSE
  /\ hooks = BaseHooks
  /\ last = [op |-> "NONE", outcome |-> "NONE", n |-> 0]

-----------------------------------------------------------------------------
\* DERIVED VIEWS

\* Which directories a member list makes members. "RECURSIVE" is the search
\* for manifests the plan rules out.
MembersOf(listed) ==
  IF Membership = "LISTED" THEN listed ELSE listed \cup FixtureDirs

MembersInstalled(mem, r) == {d \in Dirs: mem[<< r, d >>] # None}

\* Every member record of r restated from one tree, in one step.
Reconciled(r, tree) ==
  [k \in Keys |->
     IF k[1] # r THEN member[k]
     ELSE IF k[2] \in MembersOf(tree.listed)
       THEN [kind |-> "GIT", repo |-> r, subpath |-> k[2], commit |-> tree.commit]
       ELSE None]

\* @command DeriveMonoRepoData   (the plan's DeriveMonoRepoSkill, REVISED: data,
\*                               not a skill and not a rendered reference: one
\*                               JSON file per mono-repo per home, the
\*                               `repo show --json` document, which `skt repo`
\*                               and `skt status` read)
\* @port MonoRepoDataGenerator, called by MonoRepos.restate after every move
DerivedFrom(r, tree, mem, moved) ==
  [commit |-> tree.commit, members |-> MembersInstalled(mem, r), sawOutside |-> moved]

\* The file was generated from the checkout as it is now.
DerivedIsCurrent(r) ==
  /\ derived[r] # None
  /\ checkout[r] # None
  /\ derived[r] = DerivedFrom(r, checkout[r], member, outside[r])

\* What `repo show` (and `repo derive --check`) says of the derived file.
DerivedStatus(r) ==
  IF derived[r] = None THEN "missing"
  ELSE IF DerivedReport = "TRUSTS_FILE" \/ DerivedIsCurrent(r) THEN "current"
  ELSE "stale"

\* The installed units that answer to the bare name d, given records mem and
\* standalone unit st.
NamedLike(mem, st, d) ==
  {r \in Repos: mem[<< r, d >>] # None}
    \cup (IF st # None /\ st.subpath = d THEN {"standalone"} ELSE {})

\* The flat names after a step that leaves records mem and standalone st, in
\* which `newcomers` were installed. A holder that is still installed keeps
\* its name (FIRST_INSTALLED); a name nobody holds goes to an installed unit.
FlatAfter(mem, st, newcomers) ==
  [d \in Dirs |->
     LET named == NamedLike(mem, st, d)
         arriving == named \cap newcomers
     IN IF named = {} THEN None
        ELSE IF FlatName = "LAST_INSTALLED" /\ arriving # {}
          THEN CHOOSE x \in arriving: TRUE
        ELSE IF flat[d] \in named THEN flat[d]
        ELSE CHOOSE x \in named: TRUE]

\* A flat name was taken from a unit that is still installed.
Displaces(mem, st, f) ==
  \E d \in Dirs: flat[d] # None /\ flat[d] \in NamedLike(mem, st, d) /\ f[d] # flat[d]

\* How many installed units answer to the bare name d.
BareMatches(d) ==
  (IF standalone # None /\ standalone.subpath = d THEN 1 ELSE 0)
    + Cardinality({r \in Repos: member[<< r, d >>] # None})

-----------------------------------------------------------------------------
\* ACTIONS

\* The remote moves: a new commit whose manifest lists any set of members
\* (added, removed, unchanged). No skill-manager code runs.
UpstreamMoves(r) ==
  /\ upstream[r].commit < MaxCommit
  /\ \E l \in SUBSET Units:
       upstream' = [upstream EXCEPT ![r] = [commit |-> upstream[r].commit + 1, listed |-> l]]
  /\ UNCHANGED << checkout, member, standalone, derived, outside, flat,
                  displaced, hooks, last >>

\* The checkout moves by a step skill-manager did not make. No record is
\* restated and the derived file is not rewritten.
MoveCheckoutOutside(r) ==
  /\ r \in OutsideMoves
  /\ checkout[r] # None
  /\ ~outside[r]
  /\ outside' = [outside EXCEPT ![r] = TRUE]
  /\ UNCHANGED << upstream, checkout, member, standalone, derived, flat,
                  displaced, hooks, last >>

\* @command InstallUnitFromRepoPath            (MRC-6)
\* @port Coord.DirectGit(subpath) + Fetcher.locateSkillRoot + SourceProvenanceRecorder
\* One unit, alone, from a path inside a git repository. Keyed by its bare
\* name as every non-member unit is today.
InstallUnitFromRepoPath(r, d) ==
  /\ standalone = None
  /\ d \in Units
  /\ LET st == [kind |-> SubpathKind, repo |-> r, subpath |-> d,
                commit |-> upstream[r].commit]
         f == FlatAfter(member, st, {"standalone"})
     IN /\ standalone' = st
        /\ flat' = f
        /\ displaced' = (displaced \/ Displaces(member, st, f))
  /\ UNCHANGED << upstream, checkout, member, derived, outside, hooks, last >>

RemoveStandaloneUnit ==
  /\ standalone # None
  /\ standalone' = None
  /\ flat' = FlatAfter(member, None, {})
  /\ UNCHANGED << upstream, checkout, member, derived, outside, displaced, hooks, last >>

\* @command InstallMonoRepo                    (MRC-10)
\* @port MonoRepoParser + LiveInterpreter(install) + UnitLocator
\* One checkout, and one record per listed member, in one step. A member whose
\* bare name another installed unit already has is NOT refused: <repo>/<unit>
\* is the identity (REVISED 2026-12-06, no --adopt). It is installed and not
\* projected under the bare name, which the unit installed first keeps.
InstallMonoRepo(r) ==
  /\ checkout[r] = None
  /\ LET tree == upstream[r]
         mem == Reconciled(r, tree)
         f == FlatAfter(mem, standalone, {r})
     IN /\ checkout' = [checkout EXCEPT ![r] = tree]
        /\ member' = mem
        /\ derived' = [derived EXCEPT ![r] = DerivedFrom(r, tree, mem, FALSE)]
        /\ flat' = f
        /\ displaced' = (displaced \/ Displaces(mem, standalone, f))
  /\ outside' = [outside EXCEPT ![r] = FALSE]
  /\ hooks' = IF HookPolicy = "PER_REPO" THEN hooks + 1 ELSE hooks
  /\ UNCHANGED << upstream, standalone, last >>

\* @command SyncMonoRepo                       (MRC-12, record half)
\* @port SyncGitHandler + SyncGitPin + RecordVersionRefresh
\* The checkout moves once; the member list is re-read and every record is
\* restated from it: added, removed and changed members in one step. A member
\* added upstream arrives as a later install does: it takes a flat name only
\* if nobody holds it. The restate reads the checkout as it is, so an outside
\* move is caught up with here.
SyncMonoRepo(r) ==
  /\ checkout[r] # None
  /\ checkout[r] # upstream[r]
  /\ LET tree == upstream[r]
         mem == Reconciled(r, tree)
         f == FlatAfter(mem, standalone, {})
     IN /\ checkout' = [checkout EXCEPT ![r] = tree]
        /\ member' = mem
        /\ derived' = IF DeriveOn = "MANIFEST_OR_COMMIT"
                        THEN [derived EXCEPT ![r] = DerivedFrom(r, tree, mem, FALSE)]
                        ELSE derived
        /\ flat' = f
  /\ outside' = [outside EXCEPT ![r] = FALSE]
  /\ UNCHANGED << upstream, standalone, displaced, hooks, last >>

\* @command RegenerateDerivedData              (MRC-14: `repo derive <name>`)
\* @port RepoCommand(derive) -> MonoRepoDataGenerator.write
\* Rewrites the derived file from the checkout as it is now. It is what makes
\* a file current again after a move skill-manager did not make; no record
\* is restated and nothing else changes.
RegenerateDerivedData(r) ==
  /\ checkout[r] # None
  /\ ~DerivedIsCurrent(r)
  /\ derived' = [derived EXCEPT ![r] = DerivedFrom(r, checkout[r], member, outside[r])]
  /\ UNCHANGED << upstream, checkout, member, standalone, outside, flat,
                  displaced, hooks, last >>

\* A pin or sync addressed at ONE member (`sync <repo>/<unit> --git-latest`).
\* MRC-12 refuses it -- the action is then disabled, state unchanged. Under
\* "PER_MEMBER" it moves that record alone.
PinMemberApart(r, d) ==
  /\ MemberPin = "PER_MEMBER"
  /\ member[<< r, d >>] # None
  /\ \E c \in Commits:
       /\ c # member[<< r, d >>].commit
       /\ c <= upstream[r].commit
       /\ member' = [member EXCEPT ![<< r, d >>].commit = c]
  /\ UNCHANGED << upstream, checkout, standalone, derived, outside, flat,
                  displaced, hooks, last >>

\* @command UninstallMonoRepo                  (MRC-12: `uninstall <repo>`,
\*                                              `remove <repo>`, `repo release`)
\* @port MonoRepoRemover
\* The repository leaves whole: every record is dropped, every member is
\* unprojected and the derived file is deleted. (Whether the CHECKOUT may be
\* removed is MonoRepoSyncInternal's question.)
UninstallMonoRepo(r) ==
  /\ checkout[r] # None
  /\ LET mem == [k \in Keys |-> IF k[1] = r THEN None ELSE member[k]]
     IN /\ member' = mem
        /\ flat' = FlatAfter(mem, standalone, {})
  /\ checkout' = [checkout EXCEPT ![r] = None]
  /\ derived' = [derived EXCEPT ![r] = None]
  /\ outside' = [outside EXCEPT ![r] = FALSE]
  /\ UNCHANGED << upstream, standalone, displaced, hooks, last >>

\* @command LoadMemberUnit                     (MRC-10)
\* @port UnitLocator.locate(<repo>/<unit>)
\* A qualified name is the identity: it finds its member whatever else is
\* installed, and is never refused.
LoadMemberUnit(r, d) ==
  /\ member[<< r, d >>] # None
  /\ last' = [op |-> "QUALIFIED", outcome |-> "RESOLVED", n |-> 1]
  /\ UNCHANGED << upstream, checkout, member, standalone, derived, outside,
                  flat, displaced, hooks >>

\* @command ResolveBareName                    (MRC-10; the plan's
\*                                              RefuseMemberNameCollision)
\* @port UnitLocator.locate(<unit>)
\* @result RESOLVED | REFUSED (lists the candidates) | NOT_FOUND
\* A refusal is an outcome: nothing else changes.
ResolveBareName(d) ==
  LET n == BareMatches(d)
      outcome == IF n = 0 THEN "NOT_FOUND"
                 ELSE IF n = 1 THEN "RESOLVED"
                 ELSE IF BareName = "REFUSE_AMBIGUOUS" THEN "REFUSED"
                 ELSE "RESOLVED"
  IN /\ last' = [op |-> "BARE", outcome |-> outcome, n |-> n]
     /\ UNCHANGED << upstream, checkout, member, standalone, derived, outside,
                     flat, displaced, hooks >>

Next ==
  \/ \E r \in Repos:
       \/ UpstreamMoves(r)
       \/ InstallMonoRepo(r)
       \/ SyncMonoRepo(r)
       \/ UninstallMonoRepo(r)
       \/ MoveCheckoutOutside(r)
       \/ RegenerateDerivedData(r)
       \/ \E d \in Dirs:
            \/ InstallUnitFromRepoPath(r, d)
            \/ PinMemberApart(r, d)
            \/ LoadMemberUnit(r, d)
  \/ RemoveStandaloneUnit
  \/ \E d \in Dirs: ResolveBareName(d)

Spec == Init /\ [][Next]_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* MRC-6. A unit installed from a path inside a git repository keeps its git
\* identity: kind GIT, the repository, the path. Never LOCAL_DIR, which is what
\* reads as NEEDS_GIT_MIGRATION.
ASubpathInstallKeepsItsGitIdentity ==
  standalone # None => (standalone.kind = "GIT" /\ standalone.repo \in Repos)

\* MRC-10. Every member record names its repository and its path, as GIT.
AMemberRecordNamesItsRepositoryAndPath ==
  \A k \in Keys:
    member[k] # None =>
      /\ member[k].kind = "GIT"
      /\ member[k].repo = k[1]
      /\ member[k].subpath = k[2]

\* MRC-10, definitions.membership. The members of an installed mono-repo are
\* exactly the directories its manifest lists at the checked-out commit: a
\* manifest-bearing directory that is not listed is not a member, and nothing
\* is a member of a repository that is not installed.
MembershipIsExactlyTheListedSet ==
  \A r \in Repos:
    MembersInstalled(member, r) = (IF checkout[r] = None THEN {} ELSE checkout[r].listed)

\* MRC-12, definitions.membership. No member is at a different commit than its
\* repository's checkout.
NoMemberIsApartFromItsRepository ==
  \A k \in Keys:
    member[k] # None => (checkout[k[1]] # None /\ member[k].commit = checkout[k[1]].commit)

\* MRC-10, definitions.collisions. A bare name resolves iff exactly one
\* installed unit has it; several is a refusal, none is not-found.
ABareNameResolvesOnlyWhenUnambiguous ==
  last.op = "BARE" =>
    /\ (last.outcome = "RESOLVED") <=> (last.n = 1)
    /\ (last.outcome = "REFUSED") <=> (last.n > 1)

\* MRC-10. The qualified name is the identity: it is never refused.
AQualifiedNameIsNeverRefused ==
  last.op = "QUALIFIED" => last.outcome = "RESOLVED"

\* MRC-14. After every move skill-manager makes, the derived data describes
\* the checkout as it is: the commit and the members of the manifest read at
\* that commit. It exists exactly while the repository is installed, it always
\* agrees with the records, and the ONE way it is stale is a move
\* skill-manager did not make, after it was written.
DerivedDataIsNeverStale ==
  \A r \in Repos:
    IF checkout[r] = None
      THEN derived[r] = None
      ELSE /\ derived[r] # None
           /\ derived[r].commit = checkout[r].commit
           /\ derived[r].members = MembersInstalled(member, r)
           /\ (derived[r].sawOutside => outside[r])

\* MRC-14. ...and then it is REPORTED: a derived file `repo show` calls
\* current was generated from the checkout as it is now.
ADerivedFileReportedCurrentIsCurrent ==
  \A r \in Repos: DerivedStatus(r) = "current" => DerivedIsCurrent(r)

\* MRC-10 / MRC-16. Where names are flat, a bare name that some installed unit
\* has is held by exactly one of them, and a name no installed unit has is
\* held by nobody.
AFlatNameIsHeldByOneInstalledUnit ==
  \A d \in Dirs:
    LET named == NamedLike(member, standalone, d)
    IN IF named = {} THEN flat[d] = None ELSE flat[d] \in named

\* MRC-10 / MRC-16. The unit installed first keeps the flat name: a later
\* install never replaces what an agent already loads.
ALaterInstallNeverTakesAFlatName ==
  ~displaced

\* MRC-14, definitions.source_location. Installing a mono-repo adds no hook
\* registration: the existing session hook prints the mono-repo lines.
InstallingAMonoRepoAddsNoHook ==
  hooks = BaseHooks

\* REACH PROBES, expected to FAIL under the healthy constants.

\* The derived data IS stale after an outside move, until `repo derive`.
ProbeDerivedDataIsCurrentEvenAfterAnOutsideMove ==
  \A r \in Repos: checkout[r] # None => DerivedIsCurrent(r)

\* Two installed units do share a bare name, and one of them is not projected.
ProbeNoInstalledUnitIsLeftUnprojected ==
  \A d \in Dirs: Cardinality(NamedLike(member, standalone, d)) <= 1

=============================================================================
