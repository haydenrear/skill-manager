"""Fast checks of the property harness itself (run by default; no skill-manager build).

- The guard refuses every way a subprocess could reach the operator's real home.
- The refusal table names only catalog cases, and its rows are unique.
- The oracle, on real git: a named commit left only in a reflog is LOST; a ref git cannot
  read still names its commit (the operator has it), and removing the repository then
  loses it as WTA-REF-UNREADABLE (MAN3-1's shape); a commit held only by a branch's reflog
  is lost as WTA-WORK-REFLOG-ONLY (MAN3-6's shape); an operator file is lost when it goes.
"""

from __future__ import annotations

import shutil
from pathlib import Path

import pytest

from ..adapters.refusals import TABLE, classify
from ..adapters.today import TODAY
from .harness import catalog_ids
from .judge import classify_loss
from .oracle import lost, snapshot
from .sandbox import RealHomeGuard, RealHomeTouched, Sandbox, real_home
from .world import World


@pytest.fixture()
def sb(tmp_path: Path):
    s = Sandbox.create(tmp_path / "scratch", cli=False)
    yield s
    s.close()


def test_guard_refuses_a_scratch_root_that_is_or_holds_the_real_home() -> None:
    with pytest.raises(RealHomeTouched):
        RealHomeGuard(real_home())
    with pytest.raises(RealHomeTouched):
        RealHomeGuard(real_home().parent)
    with pytest.raises(RealHomeTouched):
        RealHomeGuard(real_home() / ".claude" / "scratch")


@pytest.mark.parametrize("var", ["HOME", "CLAUDE_HOME", "CLAUDE_CONFIG_DIR", "CODEX_HOME",
                                 "GEMINI_HOME", "SKILL_MANAGER_HOME", "SKT_ROOT_HOME"])
def test_guard_refuses_any_home_variable_outside_scratch(sb: Sandbox, var: str) -> None:
    env = sb.env(sb.root / "w" / "proj" / ".skill-manager")
    sb.guard.check_env(env, sb.root)  # the sandbox's own env passes
    for bad in (str(real_home()), str(real_home() / ".claude"), str(real_home() / ".skill-manager")):
        with pytest.raises(RealHomeTouched):
            sb.guard.check_env({**env, var: bad}, sb.root)
    with pytest.raises(RealHomeTouched):
        sb.guard.check_env({k: v for k, v in env.items() if k != var}, sb.root)


def test_guard_refuses_a_working_directory_outside_scratch(sb: Sandbox) -> None:
    with pytest.raises(RealHomeTouched):
        sb.run(["true"], cwd=real_home())


def test_refusal_table_names_only_catalog_cases() -> None:
    ids = set(catalog_ids())
    assert len({r.id for r in TABLE}) == len(TABLE)
    for row in TABLE:
        assert row.case is None or row.case in ids, row
        assert row.case is not None or row.label, row
        assert row.adapter == "*" or row.adapter in {a.name for a in TODAY}, row


def test_unmatched_refusal_is_unmapped() -> None:
    assert classify("uninstall", ["✗ something nobody wrote a row for"], "") == []
    tags = classify("sync-to", ["✗ HEAD 0acd carries commits past the installed baseline fa05"], "")
    assert [t.case for t in tags] == ["WTA-SYNC-PIN-DISCARDS-COMMITS"]


def _repo(world: World) -> Path:
    # Where a mono-repo primary lives, so MAN3 attribution (mono-repo custody) applies.
    c = world.live / "proj" / ".skill-manager" / "repos" / "hello-mono-repo"
    c.mkdir(parents=True)
    world.git(c, "init", "-q", "-b", "main")
    (c / "README.md").write_text("# p\n")
    world.git(c, "add", "-A")
    world.git(c, "commit", "-q", "-m", "init")
    (world.live / "remotes").mkdir()
    world.git(world.live, "clone", "-q", "--bare", str(c), str(world.live / "remotes" / "mono.git"))
    return c


def test_named_commit_left_in_a_reflog_is_lost(sb: Sandbox) -> None:
    w = World(sb, "solo")
    c = _repo(w)
    w.side_branch(c)
    before = snapshot(w)
    w.git(c, "branch", "-D", "side-1")
    losses = lost(before, snapshot(w))
    assert [loss.became for loss in losses] == ["reflog-only"]


def test_unreadable_ref_still_names_its_commit_and_its_loss_is_ref_unreadable(sb: Sandbox) -> None:
    w = World(sb, "solo")
    c = _repo(w)
    w.side_branch(c)
    w.expire_reflog(c, "all")
    w.corrupt_ref(c, "side-1", "chmod")
    before = snapshot(w)
    assert lost(before, snapshot(w)) == []  # git skips the ref; the oracle does not
    shutil.rmtree(c)
    losses = lost(before, snapshot(w))
    assert len(losses) == 1
    j = classify_loss(w, before, losses[0], "uninstall", "root")
    assert (j.case, j.man3) == ("WTA-REF-UNREADABLE", "MAN3-1")


def test_branch_reflog_only_commit_is_reflog_only_and_man3_6(sb: Sandbox) -> None:
    w = World(sb, "solo")
    c = _repo(w)
    w.side_branch(c)
    w.reset_side(c, "side-1")
    w.expire_reflog(c, "HEAD")
    before = snapshot(w)
    assert before.reachable - before.named
    shutil.rmtree(c)
    losses = lost(before, snapshot(w))
    j = classify_loss(w, before, losses[0], "uninstall", "root")
    assert (j.case, j.man3) == ("WTA-WORK-REFLOG-ONLY", "MAN3-6")


def test_operator_file_removed_is_lost(sb: Sandbox) -> None:
    w = World(sb, "solo")
    c = _repo(w)
    w.untracked(c)
    before = snapshot(w)
    for f in c.glob("notes-*.md"):
        f.unlink()
    losses = lost(before, snapshot(w))
    assert [(x.kind, x.became) for x in losses] == [("file", "missing")]


# ---------------------------------------------------------------------- MRC-41 (#534)
# The step-1 review's harness findings, each pinned by the check that would have caught it.

import os  # noqa: E402

from ..adapters.today import is_green_verdict  # noqa: E402
from .judge import triggers  # noqa: E402
from .sandbox import PRODUCT_GUARD_PROPERTY  # noqa: E402
from .world import MONO, SKILL  # noqa: E402


def test_guard_refuses_a_scratch_root_inside_any_home(tmp_path: Path) -> None:
    # H3: not only the operator's agent directories -- any home on the machine.
    for home in (".skill-manager", ".claude", ".codex", ".gemini"):
        with pytest.raises(RealHomeTouched):
            RealHomeGuard(tmp_path / "proj" / home / "scratch")
    fake = tmp_path / "somehome"
    (fake / "installed").mkdir(parents=True)
    (fake / "policy.toml").write_text("")
    with pytest.raises(RealHomeTouched):
        RealHomeGuard(fake / "scratch")
    RealHomeGuard(tmp_path / "plain" / "scratch")  # an ordinary temp directory passes


def test_guard_refuses_a_toolchain_cache_inside_a_home(sb: Sandbox) -> None:
    sb.guard.check_toolchain({"JBANG_DIR": "/opt/jbang", "JBANG_REPO": "/opt/m2"})
    with pytest.raises(RealHomeTouched):
        sb.guard.check_toolchain({"JBANG_DIR": str(real_home() / ".claude" / "jbang")})


def test_every_skill_manager_jvm_gets_a_scratch_user_home_and_the_product_guard(sb: Sandbox) -> None:
    # H3, the JVM hole: on macOS the JVM ignores $HOME, so without -Duser.home the product's
    # AgentHomes.operatorHome() is the operator's real home whatever the env says.
    sb.java = "/scratch-jdk/bin/java"
    argv = sb.sm_argv("list")
    sb.guard.check_argv(argv, sb.java)
    props = dict(a[2:].split("=", 1) for a in argv if a.startswith("-D") and "=" in a)
    assert Path(props["user.home"]).is_relative_to(sb.root)
    assert props[PRODUCT_GUARD_PROPERTY] == str(sb.root)
    without_home = [a for a in argv if not a.startswith("-Duser.home=")]
    with pytest.raises(RealHomeTouched):
        sb.guard.check_argv(without_home, sb.java)
    with pytest.raises(RealHomeTouched):
        sb.run(without_home, cwd=sb.root)  # refused before anything is spawned
    without_guard = [a for a in argv if not a.startswith(f"-D{PRODUCT_GUARD_PROPERTY}=")]
    with pytest.raises(RealHomeTouched):
        sb.guard.check_argv(without_guard, sb.java)


@pytest.mark.skipif(shutil.which("java") is None, reason="no JVM on PATH")
def test_the_jvm_probe_catches_a_jvm_that_resolved_the_real_home(sb: Sandbox) -> None:
    java = os.path.realpath(shutil.which("java"))
    probe = [java, *sb.jvm_scratch_opts(), "-XshowSettings:properties", "-version"]
    sb.guard.check_jvm_properties(sb.run(probe, cwd=sb.root).output)
    # The MRC-28 harness: scratch $HOME, no -Duser.home. The JVM resolves the real home.
    hole = [java, "-XshowSettings:properties", "-version"]
    out = sb.run(hole, cwd=sb.root).output
    with pytest.raises(RealHomeTouched):
        sb.guard.check_jvm_properties(out)


def test_close_out_green_is_its_verdict_line_not_its_exit_code() -> None:
    # H4: today.py read green from the exit code only.
    line = "✓ /s/w/homes/p1/.skill-manager holds nothing that removing it would destroy\n"
    assert is_green_verdict(0, "  · unit pbt-skill: clean\n" + line)
    assert not is_green_verdict(0, "")
    assert not is_green_verdict(0, "✗ 1 unit(s) in /s would be lost if it were removed now\n")
    assert not is_green_verdict(1, line)


def _record(world: World, home: str, unit: str, sha: str) -> None:
    rec = world.homes[home].path / "installed" / f"{unit}.json"
    rec.parent.mkdir(parents=True, exist_ok=True)
    rec.write_text('{"name": "%s", "gitHash": "%s"}' % (unit, sha))


def test_a_co_present_hazard_does_not_name_the_loss(sb: Sandbox) -> None:
    # H1: reproductions/uninstall__WTA-WT-MOVED.txt was an unpushed branch lost by
    # uninstall, tagged WT-MOVED because another home had moved; and any corrupt record of
    # the same home tagged REC-UNREADABLE by unit-name substring.
    w = World(sb, "ticket")
    c = _repo(w)
    w.side_branch(c)
    _record(w, "root", SKILL, "0" * 40)
    w.corrupt_record(w.root, SKILL)  # the OTHER unit's record
    w.homes["t1"].state = "moved"  # a home elsewhere moved
    before = snapshot(w)
    shutil.rmtree(c)
    [loss] = [x for x in lost(before, snapshot(w)) if x.kind == "commit"]
    j = classify_loss(w, before, loss, "uninstall", "root", unit=MONO)
    assert (j.case, j.man3) == ("WTA-WORK-UNPUSHED-BRANCH", None), j
    assert j.in_scope and j.holders and j.repo.endswith(f"repos/{MONO}/.git")


def test_rec_unreadable_only_when_the_record_read_is_the_corrupt_one(sb: Sandbox) -> None:
    w = World(sb, "solo")
    c = _repo(w)
    w.commit(c)
    _record(w, "root", MONO, "0" * 40)
    w.corrupt_record(w.root, MONO)
    before = snapshot(w)
    shutil.rmtree(c)
    [loss] = lost(before, snapshot(w))
    # close-out read root's mono record, the corrupt one, and was green: MAN3-3
    j = classify_loss(w, before, loss, "close-out", "root", removed_on_green=True)
    assert (j.case, j.man3) == ("WTA-REC-UNREADABLE", "MAN3-3")
    # an operation on the skill does not read the mono record: the holder's case
    j = classify_loss(w, before, loss, "uninstall", "root", unit=SKILL)
    assert j.case == "WTA-WORK-UNPUSHED-BRANCH" and not j.in_scope


def _skill_repo(world: World) -> Path:
    c = world.root.path / "skills" / SKILL
    c.mkdir(parents=True)
    world.git(c, "init", "-q", "-b", "main")
    (c / "SKILL.md").write_text("# s\n")
    world.git(c, "add", "-A")
    world.git(c, "commit", "-q", "-m", "A")
    (world.live / "remotes").mkdir(exist_ok=True)
    world.git(world.live, "clone", "-q", "--bare", str(c), str(world.live / "remotes" / "skill.git"))
    return c


def test_man3_4_needs_the_unpushed_baseline_not_just_sync_to(sb: Sandbox) -> None:
    # H2: any sync-to loss held by a ref or HEAD was credited to MAN3-4.
    for baseline_is_unpushed in (False, True):
        w = World(sb, "solo")
        if w.live.exists():
            shutil.rmtree(w.live)
        c = _skill_repo(w)
        published = w.git(c, "rev-parse", "HEAD").stdout.strip()
        w.commit(c)
        mine = w.git(c, "rev-parse", "HEAD").stdout.strip()
        _record(w, "root", SKILL, mine if baseline_is_unpushed else published)
        before = snapshot(w)
        w.git(c, "reset", "-q", "--hard", published)  # what sync --to <published> does
        losses = [x for x in lost(before, snapshot(w)) if x.item == mine]
        j = classify_loss(w, before, losses[0], "sync-to", "root", unit=SKILL)
        assert j.case == "WTA-SYNC-PIN-DISCARDS-COMMITS"
        assert j.man3 == ("MAN3-4" if baseline_is_unpushed else None)


def test_named_is_judged_per_repository(sb: Sandbox) -> None:
    # H4: "named" pooled by SHA across every repo, so a copy in another clone hid a loss.
    w = World(sb, "solo")
    c = _repo(w)
    other = w.live / "elsewhere"
    w.git(w.live, "clone", "-q", str(c), str(other))
    w.commit(c)
    sha = w.git(c, "rev-parse", "HEAD").stdout.strip()
    w.git(other, "fetch", "-q", "origin", f"{sha}:refs/heads/copy")
    before = snapshot(w)
    assert sha in before.named_in[str(other / ".git")]
    shutil.rmtree(c)
    losses = lost(before, snapshot(w))
    assert [x.item for x in losses] == [sha]  # the copy elsewhere does not hide it
    # A commit a published remote holds is not lost with the clone.
    w2 = World(sb, "solo")
    shutil.rmtree(w2.live)
    c2 = _repo(w2)
    w2.commit(c2)
    w2.git(c2, "push", "-q", str(w2.live / "remotes" / "mono.git"), "HEAD:refs/heads/main")
    before = snapshot(w2)
    shutil.rmtree(c2)
    assert lost(before, snapshot(w2)) == []


def test_triggers_are_tied_to_what_the_operation_acts_on(sb: Sandbox) -> None:
    # H5: triggers were world-wide, so any stash anywhere "reached" WTA-WORK-STASH.
    w = World(sb, "solo")
    c = _repo(w)
    s = _skill_repo(w)
    w.stash(s)
    w.untracked(s)
    snap = snapshot(w)
    on_mono = triggers(w, snap, "uninstall", "root", MONO)
    assert "WTA-WORK-STASH" not in on_mono and "WTA-WORK-UNTRACKED-FILE" not in on_mono
    on_skill = triggers(w, snap, "uninstall", "root", SKILL)
    assert {"WTA-WORK-STASH", "WTA-WORK-UNTRACKED-FILE"} <= on_skill
    assert c.is_dir()


def test_the_race_wrapper_compiles_and_wraps_the_store_lock() -> None:
    """MRC-42: wta-race runs RACE with `python -c`; a syntax error there made every race op an
    uncataloged exit 1 (caught by the 20x40 run as an unmapped refusal)."""
    from .adapters.wta_engine import RACE
    compile(RACE, "<race>", "exec")
    assert "ops.store_lock = racy" in RACE
