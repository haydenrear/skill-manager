"""MRC-42: the step-2 review's engine reproductions (review.md §3 E1-E6), one regression each.

Every reviewer reproduction lost work while the engine reported success (or mutated with no
journal, lock or custody check). Each test here builds the reproduction in tmp_path, runs the
verb, and asserts what NoSilentLoss requires: a refusal naming a catalog case, or nothing
lost. They were committed failing on 7bc786fe before the engine was fixed.

    uv run --project wta pytest wta/tests -q -k regression

Same scaffolding as test_engine.py (tmp_path, HOME and GIT_CONFIG_GLOBAL pointed there).
"""

from __future__ import annotations

import contextlib
import os
import shutil
from pathlib import Path

import pytest

from wta import adopt as adopt_mod
from wta import ops
from wta.cases import WtaCase
from wta.cli import as_json
from wta.store import load

from .test_engine import W, assert_refused, g, ids, run, scratch_env  # noqa: F401 - scratch_env is autouse


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def _exists(repo: Path, sha: str) -> bool:
    import subprocess
    return subprocess.run(["git", "--git-dir", str(repo), "cat-file", "-e", f"{sha}^{{commit}}"],
                          capture_output=True).returncode == 0


def _named(repo: Path, sha: str) -> bool:
    """Some ref, or a worktree HEAD, of ``repo`` still reaches ``sha``."""
    import subprocess
    if not _exists(repo, sha):
        return False
    refs = subprocess.run(["git", "--git-dir", str(repo), "for-each-ref", "--contains", sha, "--format=%(refname)"],
                          capture_output=True, text=True).stdout.split()
    if refs:
        return True
    wroot = repo / "worktrees"
    for admin in (wroot.iterdir() if wroot.is_dir() else []):
        head = (admin / "HEAD").read_text().strip()
        if head == sha:
            return True
    return False


# ---------------------------------------------------------------------- E1: close-out judges every git dir


def test_regression_e1_close_out_refuses_a_worktree_moved_into_the_home(w: W) -> None:
    """`wta add --path outside/wt`, an untracked file, `mv outside/wt home/wt`, close-out."""
    outside = w.tmp / "outside" / "wt"
    home = w.tmp / "homes" / "h1"
    run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "h1", "--path", str(outside)])
    (outside / "notes.md").write_text("operator notes\n")
    home.mkdir(parents=True)
    os.rename(outside, home / "wt")
    doc = run(["close-out", "--home", str(home)])
    assert_refused(doc, "WTA-WT-MOVED")
    assert (home / "wt" / "notes.md").read_text() == "operator notes\n"


@pytest.mark.parametrize("where", ["outside", "inside"])
def test_regression_e1_close_out_refuses_a_separate_git_dir_clone(w: W, where: str) -> None:
    """A `git clone --separate-git-dir` checkout in the home: its git dir is not `<checkout>/.git`."""
    home = w.tmp / "homes" / "p1"
    home.mkdir(parents=True)
    gitdir = (w.tmp / "sep.git") if where == "outside" else (home / ".gitdirs" / "repo.git")
    gitdir.parent.mkdir(parents=True, exist_ok=True)
    g(w.tmp, "clone", "-q", "--separate-git-dir", str(gitdir), str(w.remote), str(home / "repo"))
    (home / "repo" / "notes.md").write_text("operator notes\n")
    doc = run(["close-out", "--home", str(home)])
    assert_refused(doc, "WTA-WT-UNACCOUNTED")
    assert (home / "repo" / "notes.md").read_text() == "operator notes\n"


# ---------------------------------------------------------------------- E2: lock, then read, then judge


def _racing(monkeypatch: pytest.MonkeyPatch, module, racer) -> None:
    """The next store_lock acquisition first lets another wta process win the store: it runs
    ``racer`` (a whole other operation, which takes and releases the lock itself)."""
    real = module.store_lock
    fired: list[bool] = []

    @contextlib.contextmanager
    def racy(st):
        if not fired:
            fired.append(True)
            racer()
        with real(st):
            yield

    monkeypatch.setattr(module, "store_lock", racy)


def test_regression_e2_release_rereads_the_store_under_its_lock(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """Another process adds home h2 and commits there between release's read and its lock."""
    w.add("h1")
    made: dict[str, str] = {}

    def racer() -> None:
        assert w.add("h2")["outcome"] == "ok"
        made["sha"] = w.commit("h2")

    _racing(monkeypatch, ops, racer)
    run(["release", "--checkout", str(w.checkout("h1"))])
    assert made, "the racer ran"
    assert w.store.is_dir(), "release removed a store another home had just started using"
    assert _named(w.store, made["sha"]), "h2's commit is lost"


def test_regression_e2_close_out_judges_under_the_lock(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """close-out judged with no lock at all: a writer between its judgement and its act wins."""
    w.add("h1")
    made: dict[str, str] = {}

    def racer() -> None:
        assert w.add("h2")["outcome"] == "ok"
        made["sha"] = w.commit("h2")

    _racing(monkeypatch, ops, racer)
    run(["close-out", "--home", str(w.home("h1"))])
    assert made, "the racer ran"
    assert w.store.is_dir(), "close-out removed a store another home had just started using"
    assert _named(w.store, made["sha"]), "h2's commit is lost"


def test_regression_e2_prune_rereads_the_store_under_its_lock(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """prune --gone R: in the gap the operator puts the directory back and commits on a detached HEAD."""
    w.add("h1")
    w.add("h2")
    c = w.checkout("h2")
    aside = w.tmp / "aside"
    os.rename(c, aside)
    made: dict[str, str] = {}

    def racer() -> None:
        os.rename(aside, c)
        g(c, "switch", "-q", "--detach")
        (c / "d.txt").write_text("d\n")
        g(c, "add", "d.txt")
        g(c, "commit", "-q", "-m", "d")
        made["sha"] = g(c, "rev-parse", "HEAD")

    _racing(monkeypatch, ops, racer)
    run(["prune", "--store", str(w.store), "--gone", str(c)])
    assert made, "the racer ran"
    assert _named(w.store, made["sha"]), "prune dropped a registration that came back with a commit"


# ---------------------------------------------------------------------- E3: adopt keeps registrations


def _detached_then_gone(w: W) -> tuple[Path, str]:
    w.add("h1")
    c = w.checkout("h1")
    g(c, "switch", "-q", "--detach")
    (c / "d.txt").write_text("d\n")
    g(c, "add", "d.txt")
    g(c, "commit", "-q", "-m", "detached work")
    sha = g(c, "rev-parse", "HEAD")
    shutil.rmtree(c)
    return c, sha


def test_regression_e3_adopt_of_a_reclone_keeps_the_registrations_detached_commit(w: W) -> None:
    """Commit on a detached HEAD in a worktree, delete the directory, re-clone it there, adopt."""
    c, sha = _detached_then_gone(w)
    g(w.tmp, "clone", "-q", str(w.remote), str(c))
    doc = run(["adopt", str(c), "--store", str(w.store), "--home-id", "h1"])
    assert_refused(doc, "WTA-WORK-DETACHED-COMMITS")
    assert _named(w.store, sha), "the detached commit is unreachable"
    assert (c / ".git").is_dir(), "the clone was changed"


def test_regression_e3_adopt_of_a_copied_unit_keeps_the_registrations_detached_commit(w: W) -> None:
    c, sha = _detached_then_gone(w)
    src = w.tmp / "src"
    g(w.tmp, "clone", "-q", str(w.remote), str(src))
    shutil.copytree(src, c, ignore=shutil.ignore_patterns(".git"))
    commit = g(src, "rev-parse", "HEAD")
    doc = run(["adopt", str(c), "--store", str(w.store), "--home-id", "h1", "--branch", "unit",
               "--source", str(w.remote), "--commit", commit])
    assert_refused(doc, "WTA-WORK-DETACHED-COMMITS")
    assert _named(w.store, sha), "the detached commit is unreachable"


# ---------------------------------------------------------------------- E4: a tracking ref is not proof


def test_regression_e4_a_locally_written_tracking_ref_is_not_published(w: W) -> None:
    """`git update-ref refs/remotes/origin/wip HEAD` on an unpushed commit, then release."""
    w.add("h1")
    sha = w.commit("h1")
    g(w.checkout("h1"), "update-ref", "refs/remotes/origin/wip", "HEAD")
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert w.store.is_dir() and _named(w.store, sha)


def test_regression_e4_a_tracking_ref_the_remote_moved_past_still_counts(w: W) -> None:
    """Not a reproduction: the confirmation must not refuse a store whose remote has moved on."""
    w.add("h1")
    up = w.tmp / "upstream"
    g(up, "remote", "add", "origin", str(w.remote))
    (up / "later.txt").write_text("later\n")
    g(up, "add", "later.txt")
    g(up, "commit", "-q", "-m", "later")
    g(up, "push", "-q", "origin", "main")
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok", doc
    assert not w.store.exists()


# ---------------------------------------------------------------------- E5: replace refs hide nothing


def test_regression_e5_a_replace_ref_cannot_hide_an_unpushed_commit(w: W) -> None:
    """A replace ref swaps the published tip for a commit whose parent is the unpushed one, so
    with replacement on, the unpushed commit reads as an ancestor of what the remote has."""
    w.add("h1")
    sha = w.commit("h1")
    published = g(w.store, "rev-parse", "refs/remotes/origin/main")
    fake = g(w.store, "commit-tree", f"{published}^{{tree}}", "-p", sha, "-m", "fake")
    g(w.store, "replace", published, fake)
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    # The replace ref itself is a ref the store drops, so the release refused before too; but
    # the home branch's own commit was judged through the replacement and not named. Custody
    # must read the real history: the branch that holds the commit is the one named.
    subjects = [c["subject"] for c in doc["cases"] if c["id"] == "WTA-WORK-UNPUSHED-BRANCH"]
    assert "refs/heads/home/h1/main" in subjects, doc["cases"]
    assert w.store.is_dir() and _exists(w.store, sha)


# ---------------------------------------------------------------------- E6: the smaller defects


RELOCATING = ("GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE", "GIT_REPLACE_REF_BASE",
              "GIT_SHALLOW_FILE", "GIT_GRAFT_FILE", "GIT_QUARANTINE_PATH", "GIT_CONFIG_PARAMETERS",
              "GIT_CONFIG_COUNT", "GIT_CONFIG_KEY_0", "GIT_CONFIG_VALUE_0", "GIT_CEILING_DIRECTORIES",
              "GIT_DISCOVERY_ACROSS_FILESYSTEM", "GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE")


def test_regression_e6_the_env_scrub_drops_every_relocating_git_variable(monkeypatch: pytest.MonkeyPatch) -> None:
    from wta import git
    for var in RELOCATING:
        monkeypatch.setenv(var, "/nowhere")
    env = git._env()
    assert [v for v in RELOCATING if v in env] == []
    assert env.get("GIT_NO_REPLACE_OBJECTS") == "1"


def test_regression_e6_a_callers_object_directory_does_not_redirect_custody(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("h1")
    sha = w.commit("h1")
    empty = w.tmp / "empty-objects"
    empty.mkdir()
    monkeypatch.setenv("GIT_OBJECT_DIRECTORY", str(empty))
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    # the commit is unpushed: the engine must say so, not that it could not read the store
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert ids(doc) == ["WTA-WORK-UNPUSHED-BRANCH"], doc
    monkeypatch.delenv("GIT_OBJECT_DIRECTORY")
    assert _named(w.store, sha)


def _moved(w: W) -> tuple[Path, Path]:
    w.add("h1")
    old = w.checkout("h1")
    new = w.tmp / "moved" / "repo"
    new.parent.mkdir()
    os.rename(old, new)
    return old, new


def test_regression_e6_move_detect_repair_refuses_two_copies(w: W) -> None:
    """The first of two directories pointing back at one registration used to win."""
    _, new = _moved(w)
    copy = w.tmp / "moved2" / "repo"
    shutil.copytree(new, copy, symlinks=True)
    (copy / "only-in-the-copy.md").write_text("x\n")
    doc = run(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert_refused(doc, "WTA-WT-MOVED")
    assert not any(e.get("repaired") for e in doc["result"].get("registrations", [])), doc
    assert [r for r in load(w.store).registrations if not r.main and r.exists] == []


def test_regression_e6_move_detect_repair_refuses_a_busy_store(w: W) -> None:
    _, new = _moved(w)
    (w.store / "packed-refs.lock").write_text("")
    doc = run(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert "WTA-STORE-BUSY" in ids(doc) and doc["exit_code"] != 0, doc
    assert [r for r in load(w.store).registrations if not r.main and r.exists] == []


def test_regression_e6_move_detect_repair_runs_under_the_journal(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    _, new = _moved(w)
    seen: list[bool] = []
    real = getattr(ops, "relink", None)

    def watching(admin, new, what):
        seen.append((w.store / "wta" / "journal.json").exists())
        return real(admin, new, what)

    if real is not None:  # the re-link step (it was `git worktree repair` via ops._step on 7bc786fe)
        monkeypatch.setattr(ops, "relink", watching)
    else:
        real_step = ops._step

        def watching_step(args, cwd, what, rollback=None):
            if args[:2] == ["worktree", "repair"]:
                seen.append((w.store / "wta" / "journal.json").exists())
            return real_step(args, cwd, what, rollback)

        monkeypatch.setattr(ops, "_step", watching_step)
    doc = run(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert doc["outcome"] == "ok", doc
    assert seen == [True], "repair ran outside a journal"
    assert not (w.store / "wta" / "journal.json").exists()


def test_regression_e6_an_adopt_query_failure_rolls_back(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    d = w.tmp / "homes" / "c" / "repos" / "repo"
    d.parent.mkdir(parents=True)
    g(w.tmp, "clone", "-q", str(w.remote), str(d))
    g(d, "switch", "-q", "-c", "side")
    w.add("h0")
    before = sorted(load(w.store).refs.items())

    def failing_query(*a, **k):
        from wta.outcome import refuse
        raise refuse(WtaCase.GIT_QUERY_FAILED, str(d), "simulated: a git query failed mid-act")

    monkeypatch.setattr(adopt_mod, "_carry_stash", failing_query)
    doc = as_json(["adopt", str(d), "--store", str(w.store), "--home-id", "h1"])
    assert doc["outcome"] == "refused" and "WTA-GIT-QUERY-FAILED" in ids(doc), doc
    assert sorted(load(w.store).refs.items()) == before, "the refs adopt created were left behind"
    assert (d / ".git").is_dir()
    assert not (w.store / "wta" / "journal.json").exists()


def test_regression_mrc42_pbt_move_detect_repairs_beside_a_broken_sibling(w: W) -> None:
    """Found by the MRC-42 property run: `git worktree repair` exits 1 when ANY other
    registration is broken (a sibling's directory re-cloned, its .git a directory), after it
    has already re-linked the target -- so move-detect --repair reported WTA-OP-STEP-FAILED
    for a repair that had happened."""
    w.add("h2")
    sib = w.checkout("h2")
    shutil.rmtree(sib)
    g(w.tmp, "clone", "-q", str(w.remote), str(sib))
    _, new = _moved(w)
    doc = run(["move-detect", "--store", str(w.store), "--search", str(w.tmp / "moved"), "--repair"])
    assert doc["outcome"] == "ok", doc
    assert [e["repaired"] for e in doc["result"]["registrations"] if e["state"] == "moved"] == [True]
    reg = load(w.store).registration_at(new)
    assert reg is not None and reg.exists
