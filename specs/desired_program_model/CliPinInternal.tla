----------------------------- MODULE CliPinInternal -----------------------------
\* #404 policy slice: what `install` / `sync` do with a CLI dep whose declaring
\* unit bumped ITS OWN pin since this home installed it.
\*
\* WHY A SIBLING OF SkillManager AND NOT A DIMENSION INSIDE IT. SkillManager
\* models cli_cli_lock and cli_tool_records as SETS of packages: a row is there
\* or it is not. #404 is entirely about what that abstraction leaves out -- the
\* VERSION a row records versus the version of the bytes in bin/cli. Adding a
\* version to every package in SkillManager multiplies a monolith for one
\* question; this module holds it alone, the way GitHistoryInternal holds
\* ancestry for External.
\*
\* THE ABSTRACTION. One governed dep (pip / npm / tar) in one home.
\*   declared   -- the pin the unit's manifest names now (CliPin.of)
\*   installed  -- the pin of the binary at bin/cli/<name>, or NoPin
\*   recorded   -- the pin cli-lock.toml's row says was installed, or NoPin
\*   refused    -- the last pass refused (a loud error, nothing recorded)
\*   settled    -- the last pass returned normally
\*
\* THE POLICY CONSTANTS, one per pre-#404 behaviour:
\*   PinGate    -- "PRESENCE" (pre-#404): a present, executable binary is
\*                 ALREADY_PRESENT whatever was declared. "DECLARED_PIN":
\*                 InstallerRegistry.installOne compares the row's declared_pin
\*                 with CliPin.of(dep) first and forces a reinstall on a move.
\*   SkipPolicy -- what a forced reinstall the backend could not perform
\*                 (SKIPPED: no target for this platform) does. "RECORD" lets the
\*                 caller write the new pin over the old binary; "REFUSE" throws.
\*
\* NO CASE ADAPTERS. The @command annotation names the production path; the
\* executable pins are CliPinTest (unit) and the cli-pin test graph.
\*
\* SCOPE OF THE FIRST SLICE (Spec): one unit, one home.
\*
\* THE SHARED-ROW SLICE (SharedSpec, MRC-2 #465). A row claimed by SEVERAL units
\* was scoped out of this module until the honest-pins reviews (#428 R3-R5,
\* #434 F4-F5) found five defects in exactly that gap. It is the second half of
\* this file: two units, one row, its requested_by, and the guard
\* (CliPin.sharedConflict) that InstallerRegistry.installOne runs before any
\* backend. It has its OWN variables (sh_*) and its OWN specification, so the
\* two slices add their state spaces instead of multiplying them: Spec pins
\* every sh_* variable at its initial value and SharedSpec pins the first
\* slice's. No invariant reads both.
\*
\*   GuardReach        -- "EVERY_INSTALL_PATH": the guard lives in installOne.
\*                        "BULK_ONLY" (pre-#430, R3): only CliInstallRecorder.run
\*                        ran it, so `build` and the per-dependency install bumped
\*                        a shared row and restarted requested_by from the bumper.
\*   StaleRequesters   -- "PRUNE": CliClaimants drops a requester that is not
\*                        installed or no longer declares the row. "KEEP"
\*                        (pre-#430, R4): requested_by only ever grew, and a stale
\*                        name was a holdout forever.
\*   UnreadableRecords -- "NOBODY_IS_STALE": a partial read decides nothing.
\*                        "ABSENT_IS_GONE" (pre-#435, F5): a unit whose manifest
\*                        failed to read was missing from the list, so it was
\*                        pruned and stopped counting as a holdout.
\*   PinEquality       -- "SELECTION": two declarations that choose the same
\*                        bytes agree, whatever min_version floor each states.
\*                        "FULL_DIGEST" (pre-#435, F4): a floor difference read
\*                        as a moved pin, refused on every run.
\*   RefusalExit       -- "NONZERO": CliRefusedException reaches the exit code.
\*                        "ZERO" (pre-#430, R5): a warning and exit 0.
\*
\* HOW TO RUN:
\*   run_tlc.sh CliPinInternal.tla CliPinInternal.cfg                      -> No error
\*   run_tlc.sh CliPinInternal.tla CliPinInternal_regression_presence.cfg  -> MUST FAIL
\*   run_tlc.sh CliPinInternal.tla CliPinInternal_regression_skiprecord.cfg -> MUST FAIL
\*   run_tlc.sh CliPinInternal.tla CliPinInternal_shared.cfg               -> No error
\*   run_tlc.sh CliPinInternal.tla CliPinInternal_regression_shared*.cfg   -> MUST FAIL
\*   tlc2 -continue -config CliPinInternal_probe_shared.cfg CliPinInternal.tla
\*                                                       -> all 4 probes violated

EXTENDS Naturals, FiniteSets

CONSTANTS
  Pins,          \* the versions a unit can declare
  NoPin,         \* nothing installed / no row
  PinGate,       \* "PRESENCE" (pre-#404) | "DECLARED_PIN"
  SkipPolicy,    \* "RECORD" (pre-#404) | "REFUSE"
  \* shared-row slice (SharedSpec)
  GuardReach,        \* "BULK_ONLY" (pre-#430) | "EVERY_INSTALL_PATH"
  StaleRequesters,   \* "KEEP" (pre-#430) | "PRUNE"
  UnreadableRecords, \* "ABSENT_IS_GONE" (pre-#435) | "NOBODY_IS_STALE"
  PinEquality,       \* "FULL_DIGEST" (pre-#435) | "SELECTION"
  RefusalExit        \* "ZERO" (pre-#430) | "NONZERO"

ASSUME PinGate \in {"PRESENCE", "DECLARED_PIN"}
ASSUME SkipPolicy \in {"RECORD", "REFUSE"}
ASSUME NoPin \notin Pins
ASSUME GuardReach \in {"BULK_ONLY", "EVERY_INSTALL_PATH"}
ASSUME StaleRequesters \in {"KEEP", "PRUNE"}
ASSUME UnreadableRecords \in {"ABSENT_IS_GONE", "NOBODY_IS_STALE"}
ASSUME PinEquality \in {"FULL_DIGEST", "SELECTION"}
ASSUME RefusalExit \in {"ZERO", "NONZERO"}

VARIABLES declared, installed, recorded, canReinstall, refused, settled

\* The shared-row slice's variables; see SHARED ROWS below.
VARIABLES
  sh_declares,   \* [Units -> Decls \cup {NoDecl}]  what each unit's manifest declares NOW
  sh_readable,   \* [Units -> BOOLEAN]              its installed record can be read
  sh_row,        \* the cli-lock.toml row, or NoRow
  sh_bin,        \* Pins \cup {NoPin}                the selection of the bytes in bin/cli
  sh_outcome,    \* "none" | "ok" | "refused"       the last pass
  sh_actor,      \* the unit whose pass that was
  sh_exit,       \* 0 | 1                           its exit code
  sh_stranded,   \* a pass ever took the binary a live claimant was served away
  sh_stale_block,\* a refusal ever named a requester that provably no longer claims
  sh_pruned_live \* a prune ever dropped a unit whose manifest still declares the row

vars == << declared, installed, recorded, canReinstall, refused, settled >>

shared_vars == << sh_declares, sh_readable, sh_row, sh_bin, sh_outcome, sh_actor,
                  sh_exit, sh_stranded, sh_stale_block, sh_pruned_live >>

all_vars == << vars, shared_vars >>

TypeOK ==
  /\ declared \in Pins
  /\ installed \in Pins \cup {NoPin}
  /\ recorded \in Pins \cup {NoPin}
  /\ canReinstall \in BOOLEAN
  /\ refused \in BOOLEAN
  /\ settled \in BOOLEAN

Init ==
  /\ declared \in Pins
  /\ installed = NoPin
  /\ recorded = NoPin
  /\ canReinstall \in BOOLEAN
  /\ refused = FALSE
  /\ settled = FALSE

\* A unit edits its manifest: the pin moves. No skill-manager code runs.
BumpDeclaredPin ==
  /\ \E p \in Pins \ {declared}: declared' = p
  /\ settled' = FALSE
  /\ refused' = FALSE
  /\ UNCHANGED << installed, recorded, canReinstall >>

\* The platform's install target appears or disappears (tar: no target for
\* this os/arch is SKIPPED). Models every reason a backend cannot reinstall.
FlipBackendAbility ==
  /\ canReinstall' = ~canReinstall
  /\ UNCHANGED << declared, installed, recorded, refused, settled >>

\* Would this pass's gate treat the present binary as already provided?
PinMoved == recorded # NoPin /\ recorded # declared

Present == installed # NoPin

\* @command InstallCliDep
\* @result InstallOutcome
\* @port InstallerRegistry.installOne + CliInstallRecorder.record
InstallCliDep ==
  LET force == PinGate = "DECLARED_PIN" /\ PinMoved
  IN
  \/ \* ALREADY_PRESENT: the presence check wins; the row is (re)recorded from
     \* the CURRENT declaration -- which is the pre-#404 lie when it moved.
     /\ Present /\ ~force
     /\ recorded' = declared
     /\ settled' = TRUE /\ refused' = FALSE
     /\ UNCHANGED << declared, installed, canReinstall >>
  \/ \* INSTALLED: absent, or forced by a moved pin, and the backend can act.
     /\ (~Present \/ force) /\ canReinstall
     /\ installed' = declared
     /\ recorded' = declared
     /\ settled' = TRUE /\ refused' = FALSE
     /\ UNCHANGED << declared, canReinstall >>
  \/ \* SKIPPED on a first install: nothing landed, nothing to contradict.
     /\ ~Present /\ ~canReinstall
     /\ recorded' = declared
     /\ settled' = TRUE /\ refused' = FALSE
     /\ UNCHANGED << declared, installed, canReinstall >>
  \/ \* SKIPPED on a forced reinstall: the old binary is still there.
     /\ Present /\ force /\ ~canReinstall
     /\ IF SkipPolicy = "REFUSE"
          THEN /\ refused' = TRUE /\ settled' = FALSE
               /\ UNCHANGED recorded
          ELSE /\ recorded' = declared
               /\ settled' = TRUE /\ refused' = FALSE
     /\ UNCHANGED << declared, installed, canReinstall >>

Next == BumpDeclaredPin \/ FlipBackendAbility \/ InstallCliDep

\* ---- shared-row slice: its domain and its idle state (the slice is below) ----
Units == {"A", "B"}
Floors == {0, 1}
\* A declaration: the bytes it selects (CliPin.selection) and a min_version
\* floor. Every floor here is one the installed version meets, so two
\* declarations with one selection want the same artifact (CliPin.satisfiedBy).
Decls == [sel : Pins, floor : Floors]
NoDecl == [sel |-> NoPin, floor |-> 0]
NoRow == [pin |-> NoDecl, req |-> {}]

SharedIdle ==
  /\ sh_declares = [u \in Units |-> NoDecl]
  /\ sh_readable = [u \in Units |-> TRUE]
  /\ sh_row = NoRow
  /\ sh_bin = NoPin
  /\ sh_outcome = "none"
  /\ sh_actor = "A"
  /\ sh_exit = 0
  /\ sh_stranded = FALSE
  /\ sh_stale_block = FALSE
  /\ sh_pruned_live = FALSE

\* SharedIdle is defined just above, with the shared-row slice's domain: every sh_* variable
\* at its initial value, which Spec never moves.
Spec == Init /\ SharedIdle /\ [][Next /\ UNCHANGED shared_vars]_all_vars

-----------------------------------------------------------------------------
\* INVARIANTS

\* #404's goal, verbatim: after a pass that returned normally, the binary in
\* this home is the declared one (or there is none at all) -- never the old one.
NoSilentlyKeptPin ==
  settled => (installed = NoPin \/ installed = declared)

\* The lock row describes the bytes that are actually there.
LockDescribesBinary ==
  (installed # NoPin /\ recorded # NoPin) => recorded = installed

\* A refusal leaves the lock describing the old binary rather than the new pin.
RefusalRecordsNothing ==
  refused => recorded = installed

-----------------------------------------------------------------------------
\* SHARED ROWS (SharedSpec) -- one governed dep, one home, two units that may
\* both declare it. Executable pins: CliSharedPinPathsTest, CliPinTest F4.

SharedTypeOK ==
  /\ sh_declares \in [Units -> Decls \cup {NoDecl}]
  /\ sh_readable \in [Units -> BOOLEAN]
  /\ sh_row \in [pin : Decls \cup {NoDecl}, req : SUBSET Units]
  /\ sh_bin \in Pins \cup {NoPin}
  /\ sh_outcome \in {"none", "ok", "refused"}
  /\ sh_actor \in Units
  /\ sh_exit \in {0, 1}
  /\ sh_stranded \in BOOLEAN
  /\ sh_stale_block \in BOOLEAN
  /\ sh_pruned_live \in BOOLEAN

\* A unit is installed, edits its [[cli_dependencies]] entry, drops it, or is
\* removed by a path that does not clean the lock. No install pass runs, so
\* requested_by is NOT touched: this is how a stale requester comes to exist.
SetDeclaration(u, d) ==
  /\ d # sh_declares[u]
  /\ sh_declares' = [sh_declares EXCEPT ![u] = d]
  /\ sh_outcome' = "none"
  /\ sh_exit' = 0
  /\ UNCHANGED << sh_readable, sh_row, sh_bin, sh_actor, sh_stranded,
                  sh_stale_block, sh_pruned_live >>

\* A unit's manifest stops or starts parsing (SkillStore.listInstalledUnits
\* reports it under problems(), and leaves it out of units()).
FlipReadable(u) ==
  /\ sh_readable' = [sh_readable EXCEPT ![u] = ~@]
  /\ UNCHANGED << sh_declares, sh_row, sh_bin, sh_outcome, sh_actor, sh_exit,
                  sh_stranded, sh_stale_block, sh_pruned_live >>

AllReadable == \A o \in Units : sh_readable[o]

\* What u's pass believes o declares. Its own declaration is the pass's
\* (declaredThisPass); another unit's comes from its installed manifest, and an
\* unreadable one is simply missing from the listing.
Seen(u, o) ==
  IF o = u \/ sh_readable[o] THEN sh_declares[o] ELSE NoDecl

\* CliClaimants.installedPinsByKey returns null -- "nobody can be called
\* stale" -- when any record failed to read. Before #435 it built the map from
\* the partial list.
Known == UnreadableRecords = "ABSENT_IS_GONE" \/ AllReadable

Agree(d1, d2) ==
  IF PinEquality = "SELECTION" THEN d1.sel = d2.sel ELSE d1 = d2

\* CliClaimants.prune: the requesters left after dropping the stale ones.
Pruned(u) ==
  IF StaleRequesters = "PRUNE" /\ Known
    THEN {o \in sh_row.req : Seen(u, o) # NoDecl}
    ELSE sh_row.req

\* CliPin.moved, with CliPin.satisfiedBy folded in: under SELECTION a floor
\* the row already meets is not a move.
Moved(u) == sh_row # NoRow /\ ~Agree(sh_row.pin, sh_declares[u])

\* CliPin.sharedConflict's holdouts: every other requester still on the row
\* that does not declare u's pin. With unreadable records every other
\* requester is one.
Holdouts(u) ==
  {o \in Pruned(u) \ {u} :
     \/ ~Known
     \/ ~(Seen(u, o) # NoDecl /\ Agree(sh_declares[u], Seen(u, o)))}

Paths == {"bulk", "single"}
Guarded(path) == GuardReach = "EVERY_INSTALL_PATH" \/ path = "bulk"

\* @command ClaimSharedCliRow
\* @result InstallOutcome | CliRefusedException(SHARED_PIN_CONFLICT)
\* @port CliClaimants.prune + InstallerRegistry.installOne (CliPin.sharedConflict)
\*       + CliInstallRecorder.record / CliLock.recordInstall
\* One unit's pass reaches the row: the bulk sync pass ("bulk"), or the
\* per-dependency install effect and `build` ("single").
ClaimSharedCliRow(u, path) ==
  LET mine == sh_declares[u]
      req1 == Pruned(u)
      refuse == Moved(u) /\ Guarded(path) /\ Holdouts(u) # {}
  IN
  /\ mine # NoDecl
  /\ sh_actor' = u
  /\ sh_pruned_live' =
       (sh_pruned_live \/ \E o \in sh_row.req \ req1 : sh_declares[o] # NoDecl)
  /\ IF refuse
       THEN \* Refused before any backend runs. The prune is still saved.
            /\ sh_row' = [sh_row EXCEPT !.req = req1]
            /\ sh_outcome' = "refused"
            /\ sh_exit' = IF RefusalExit = "NONZERO" THEN 1 ELSE 0
            /\ sh_stale_block' =
                 (sh_stale_block
                    \/ (AllReadable /\ \E o \in Holdouts(u) : sh_declares[o] = NoDecl))
            /\ UNCHANGED << sh_bin, sh_stranded >>
       ELSE /\ sh_outcome' = "ok"
            /\ sh_exit' = 0
            /\ UNCHANGED sh_stale_block
            /\ IF sh_row = NoRow
                 THEN \* first install
                      /\ sh_bin' = mine.sel
                      /\ sh_row' = [pin |-> mine, req |-> {u}]
                      /\ UNCHANGED sh_stranded
                 ELSE IF ~Moved(u)
                 THEN \* joins a row that already serves it; the row is kept whole
                      /\ sh_row' = [sh_row EXCEPT !.req = req1 \cup {u}]
                      /\ UNCHANGED << sh_bin, sh_stranded >>
                 ELSE \* a bump nobody holds out against (or nobody checked)
                      /\ sh_bin' = mine.sel
                      /\ sh_row' = [pin |-> mine,
                                     req |-> IF GuardReach = "EVERY_INSTALL_PATH"
                                               THEN req1 \cup {u} ELSE {u}]
                      /\ sh_stranded' =
                           (sh_stranded
                              \/ \E o \in sh_row.req \ {u} :
                                    /\ sh_declares[o] # NoDecl
                                    /\ sh_declares[o].sel = sh_bin
                                    /\ mine.sel # sh_bin)
  /\ UNCHANGED << sh_declares, sh_readable >>

SharedNext ==
  \/ \E u \in Units, d \in Decls \cup {NoDecl} : SetDeclaration(u, d)
  \/ \E u \in Units : FlipReadable(u)
  \/ \E u \in Units, path \in Paths : ClaimSharedCliRow(u, path)

\* The first slice held at one point of its Init.
BaseIdle ==
  /\ declared = CHOOSE p \in Pins : TRUE
  /\ installed = NoPin
  /\ recorded = NoPin
  /\ canReinstall = TRUE
  /\ refused = FALSE
  /\ settled = FALSE

SharedSpec == BaseIdle /\ SharedIdle /\ [][SharedNext /\ UNCHANGED vars]_all_vars

\* The row describes the bytes that are there.
SharedRowDescribesBinary ==
  sh_row # NoRow => sh_row.pin.sel = sh_bin

\* #428 R3: no pass, on any path, replaces the binary a live claimant on the
\* row is being served with one it does not declare.
ABumpNeverStrandsALiveClaimant == ~sh_stranded

\* #428 R4: a requester that provably no longer claims the row (every record
\* readable, and its manifest does not declare the dep) never blocks a bump.
AStaleRequesterNeverBlocksABump == ~sh_stale_block

\* #434 F5: "could not read" is not "gone". A unit whose manifest still
\* declares the row is never dropped from requested_by.
AnUnreadableManifestIsNotAStaleRequester == ~sh_pruned_live

\* #434 F4: a refusal means the refused unit chose different BYTES from the
\* ones installed. A min_version floor the installed version meets is not a move.
AUnitThatDidNotMoveItsPinIsNeverRefused ==
  sh_outcome = "refused" => sh_declares[sh_actor].sel # sh_row.pin.sel

\* #428 R5: a refusal reaches the exit code.
ARefusalExitsNonZero ==
  sh_outcome = "refused" => sh_exit # 0

\* ---- reach probes, healthy constants, `tlc2 -continue`: each MUST be violated.
\* TLC names only the FIRST violated invariant of a state, so the probe config
\* lists the narrower probe before the one it implies.
ProbeSharedNeverRefused == sh_outcome # "refused"
ProbeSharedNeverJoined == sh_row.req # Units
ProbeSharedNeverHeldAStaleRequester == \A o \in sh_row.req : sh_declares[o] # NoDecl
ProbeSharedNeverHeldOnUnreadable == ~(sh_outcome = "refused" /\ ~AllReadable)

=============================================================================
