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
