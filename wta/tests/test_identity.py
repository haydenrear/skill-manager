"""MRC-51: the step-2e engine findings R2E-E1..E6, owner Q3 (nested homes) and the `_directory`
window, each as a test that fails on 0853c650 and passes after (results/epic-monorepo-cache/
review/step-2e/review.md §3; repros in review/step-2e/repros/engine/).

    E1  identity      a worktree is announced with its state; the act removes a directory only
                      while it is still that worktree (model: ActVerifiesIdentity, _regression_pathreuse)
    E2  G5            release removes branches and the record before the worktree; a re-run by
                      --checkout finds what is left
    E3  G2            "checked out" is git's own: a rebase or bisect in progress holds its branch
    E4  G3            the store step matches registrations by identity, never by id
    E5  G2            a worktree whose HEAD cannot be read is refused, not ignored
    E6  G5            a `.wta-deleting-*` left by a kill is announced and removed by the next act
    Q3  G2            a nested child home is kept by its parent's close-out
    dir G2/G3         the directory step never removes a worktree of an unplanned store added after
                      the re-plan

    uv run --project wta pytest wta/tests -q -k 'guarantee or identity or nested'
"""

from __future__ import annotations

import os
import shutil
import signal
import subprocess
from pathlib import Path

import pytest

from wta import plan

from .gitworld import (W, act, announce, assert_refused, deleted_within_announced, g, ids, run,  # noqa: F401
                       scratch_env, wta_subprocess)


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path / "w")


def hook(monkeypatch: pytest.MonkeyPatch, fn) -> None:
    real = plan._before_step

    def before(index: int, step: dict) -> None:
        fn(step)
        real(index, step)

    monkeypatch.setattr(plan, "_before_step", before)


def release(w: W, hid: str) -> list[str]:
    return ["release", "--store", str(w.store), "--home-id", hid]


def other_store_add(w2: W, hid: str, path: Path, home: Path) -> None:
    doc = run(["add", "--store", str(w2.store), "--url", str(w2.remote), "--home-id", hid,
               "--path", str(path), "--home", str(home)])
    assert doc["outcome"] == "ok", doc


# ---------------------------------------------------------------------- E1: identity


def test_identity_e1_a_stale_path_another_store_reused_is_plan_changed_and_then_kept(w: W, tmp_path: Path) -> None:
    """R2E-E1: home A's registration is stale and announced missing; home B (another store) adds
    its worktree at that path before the act. The digest covers the state: PLAN-CHANGED, and the
    new plan keeps B's directory and removes only A's registration."""
    w.add("A")
    p = w.checkout("A")
    shutil.rmtree(p)
    ann = announce(["remove", "--store", str(w.store), "--home-id", "A"])
    [item] = ann["result"]["delete"]["worktrees"]
    assert item["state"] == "missing", item
    w2 = W(tmp_path / "w2")
    other_store_add(w2, "B", p, w.home("B"))
    (p / "b.txt").write_text("B's work\n")
    doc = act(["remove", "--store", str(w.store), "--home-id", "A"], ann)
    assert_refused(doc, "WTA-PLAN-CHANGED")
    assert (p / "b.txt").read_text() == "B's work\n"
    [item] = doc["result"]["delete"]["worktrees"]
    assert item["state"] == "foreign", item
    assert str(p) in [k["ref"] for k in doc["result"]["kept"]], doc["result"]["kept"]
    done = act(["remove", "--store", str(w.store), "--home-id", "A"], doc)
    assert done["outcome"] == "ok" and "WTA-WT-KEPT" in ids(done), done
    deleted_within_announced(doc, done)
    assert (p / "b.txt").read_text() == "B's work\n", "B's worktree was deleted"
    assert g(p, "rev-parse", "--path-format=absolute", "--git-common-dir") == str(w2.store.resolve())
    assert not (w.store / "worktrees" / item["id"]).exists(), "A's stale registration stayed"


@pytest.mark.parametrize("verb", ["close-out-worktree", "release"])
def test_identity_e1_the_act_verifies_identity_between_its_steps(w: W, tmp_path: Path,
                                                                monkeypatch: pytest.MonkeyPatch, verb: str) -> None:
    """ActVerifiesIdentity: after the digest matched, A's directory is replaced by another
    store's worktree right before the worktree step. The step keeps it (WTA-WT-KEPT)."""
    w.add("A")
    w.add("C")  # the store stays: the worktree step is the one that meets the path
    p = w.checkout("A")
    argv = (["close-out", "--worktree", str(p)] if verb == "close-out-worktree" else release(w, "A"))
    ann = announce(argv)
    w2 = W(tmp_path / "w2")

    def swap(step: dict) -> None:
        if step["op"] == "worktree" and not (p / "b.txt").exists():
            shutil.rmtree(p)
            other_store_add(w2, "B", p, w.home("B"))
            (p / "b.txt").write_text("B's work\n")

    hook(monkeypatch, swap)
    doc = act(argv, ann)
    assert doc["outcome"] == "ok" and "WTA-WT-KEPT" in ids(doc), doc
    deleted_within_announced(ann, doc)
    assert (p / "b.txt").read_text() == "B's work\n"
    assert str(p) not in [x["path"] for x in doc["result"]["deleted"]["worktrees"]]


# ---------------------------------------------------------------------- E2: release converges by --checkout


@pytest.mark.parametrize("shared", [True, False], ids=["store-shared", "store-whole"])
def test_guarantee_g5_release_by_checkout_killed_at_every_step_is_finished_by_checkout(tmp_path: Path,
                                                                                       shared: bool) -> None:
    """R2E-E2: kill -9 before each step of `release --checkout P`; re-running the same command
    announces what is left and finishes it."""
    k = 0
    while True:
        w = W(tmp_path / f"k{k}")
        w.add("A")
        if shared:
            w.add("B")
        w.branch("A", "side")
        argv = ["release", "--checkout", str(w.checkout("A"))]
        first = announce(argv)
        p = wta_subprocess([*argv, "--yes", "--plan", first["result"]["plan"]],
                           env={"WTA_TEST_KILL_AT_STEP": str(k)})
        if p.returncode == 0:
            break
        assert p.returncode == -signal.SIGKILL, (k, p.returncode, p.stdout, p.stderr)
        again = run(argv)
        assert again["outcome"] == "announced", (k, again)
        done = act(argv, again)
        assert done["outcome"] == "ok", (k, done)
        deleted_within_announced(again, done)
        assert not w.checkout("A").exists(), k
        left = {n for n in (w.refs() if w.store.exists() else {}) if n.startswith("refs/heads/home/A/")}
        assert not left, (k, left)
        assert not (w.store / "wta" / "homes" / "A.json").exists(), k
        assert w.store.exists() == shared, k
        if shared:
            assert w.checkout("B").is_dir() and "refs/heads/home/B/main" in w.refs()
        k += 1
    assert k >= 2, k


def test_release_orders_branches_and_record_before_the_worktree(w: W) -> None:
    w.add("A")
    w.add("B")
    w.branch("A", "side")
    seen: list[str] = []
    real = plan._before_step
    try:
        plan._before_step = lambda i, s: seen.append(s["op"])
        act(["release", "--checkout", str(w.checkout("A"))], announce(["release", "--checkout", str(w.checkout("A"))]))
    finally:
        plan._before_step = real
    assert seen == ["branch", "branch", "record", "worktree"], seen


# ---------------------------------------------------------------------- E3: git's own "checked out"


def _rebasing(w: W) -> None:
    """Home B's worktree stops mid-rebase of home/A/side (HEAD detached; git holds the branch)."""
    w.branch("A", "side")
    a = w.checkout("A")
    g(a, "switch", "-q", "home/A/side")
    (a / "README.md").write_text("side\n")
    g(a, "commit", "-qam", "side")
    g(a, "switch", "-q", "home/A/main")
    b = w.checkout("B")
    (b / "README.md").write_text("mine\n")
    g(b, "commit", "-qam", "mine")
    g(b, "rebase", "home/B/main", "home/A/side", check=False)
    assert "rebase" in g(b, "status")


def test_identity_e3_a_branch_another_worktree_is_rebasing_is_kept(w: W) -> None:
    w.add("A")
    w.add("B")
    _rebasing(w)
    side = w.refs()["refs/heads/home/A/side"]
    ann = announce(release(w, "A"))
    assert "refs/heads/home/A/side" not in [b["ref"] for b in ann["result"]["delete"]["branches"]]
    [kept] = [k for k in ann["result"]["kept"] if k["ref"] == "refs/heads/home/A/side"]
    assert str(w.checkout("B")) in kept["why"]
    doc = act(release(w, "A"), ann)
    assert doc["outcome"] == "ok", doc
    assert w.refs()["refs/heads/home/A/side"] == side


def test_identity_e3_a_rebase_started_mid_act_keeps_the_branch(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("A")
    w.add("B")
    w.branch("A", "side")
    ann = announce(release(w, "A"))
    started: list[bool] = []

    def b_rebases(step: dict) -> None:
        if step["op"] == "branch" and not started:
            started.append(True)
            # what a rebase in progress leaves in B's admin dir (git's own files)
            admin = Path(g(w.checkout("B"), "rev-parse", "--path-format=absolute", "--git-dir"))
            (admin / "rebase-merge").mkdir()
            (admin / "rebase-merge" / "head-name").write_text("refs/heads/home/A/side\n")

    hook(monkeypatch, b_rebases)
    doc = act(release(w, "A"), ann)
    assert doc["outcome"] == "ok" and "WTA-BRANCH-KEPT" in ids(doc), doc
    assert "refs/heads/home/A/side" in w.refs()


def test_identity_e3_a_branch_another_worktree_is_bisecting_from_is_kept(w: W) -> None:
    w.add("A")
    w.add("B")
    w.branch("A", "side")
    b = w.checkout("B")
    g(b, "switch", "-q", "home/A/side")
    for i in range(3):
        (b / f"s{i}.txt").write_text(f"{i}\n")
        g(b, "add", f"s{i}.txt")
        g(b, "commit", "-qm", f"s{i}")
    g(b, "bisect", "start")
    g(b, "bisect", "bad")
    g(b, "bisect", "good", "HEAD~3")  # bisect checks out a commit between: HEAD detached
    assert g(b, "rev-parse", "--abbrev-ref", "HEAD") == "HEAD", "bisect left HEAD on the branch"
    ann = announce(release(w, "A"))
    assert "refs/heads/home/A/side" in [k["ref"] for k in ann["result"]["kept"]], ann["result"]


# ---------------------------------------------------------------------- E4: identity, not id


def test_identity_e4_a_worktree_added_between_steps_at_a_reused_id_keeps_the_store(w: W, tmp_path: Path,
                                                                                    monkeypatch: pytest.MonkeyPatch) -> None:
    """R2E-E4: a user adds a worktree of the store with plain git right before the store step, at
    a path whose basename is the planned worktree's id. The store is kept."""
    w.add("A")
    ann = announce(release(w, "A"))
    assert ann["result"]["delete"]["stores"]
    user = tmp_path / "user" / "repo"

    def add(step: dict) -> None:
        if step["op"] == "store" and not user.exists():
            g(w.store, "worktree", "add", "-q", "--detach", str(user), "refs/remotes/origin/main")

    hook(monkeypatch, add)
    doc = act(release(w, "A"), ann)
    assert doc["outcome"] == "ok", doc
    deleted_within_announced(ann, doc)
    assert w.store.is_dir(), "the store was deleted while another worktree was registered in it"
    assert g(user, "status", "--short") == ""


def test_identity_e4_the_store_recheck_matches_by_identity_not_id(w: W) -> None:
    """A registration whose id is planned but whose .git is elsewhere holds the store."""
    w.add("A")
    from wta.store import load
    st = load(w.store)
    [reg] = [r for r in st.registrations if not r.main]
    assert plan._others_hold(st, {reg.ident}, {"A"}) == []
    fake = f"{reg.admin}\n{w.tmp / 'elsewhere' / '.git'}"
    assert plan._others_hold(st, {fake}, {"A"}) == [f"worktree {reg.label}"]


# ---------------------------------------------------------------------- E5: an unreadable HEAD refuses


@pytest.mark.skipif(os.geteuid() == 0, reason="root reads a chmod 000 file")
def test_identity_e5_a_worktree_whose_head_cannot_be_read_refuses(w: W) -> None:
    w.add("A")
    w.add("B")
    w.branch("A", "side")
    g(w.checkout("B"), "switch", "-q", "home/A/side")
    head = Path(g(w.checkout("B"), "rev-parse", "--path-format=absolute", "--git-dir")) / "HEAD"
    head.chmod(0)
    try:
        doc = run(release(w, "A"))
        assert_refused(doc, "WTA-REF-UNREADABLE")
        assert "refs/heads/home/A/side" in w.refs()
    finally:
        head.chmod(0o644)


@pytest.mark.skipif(os.geteuid() == 0, reason="root reads a chmod 000 file")
def test_identity_e5_a_head_unreadable_mid_act_keeps_the_branch(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("A")
    w.add("B")
    w.branch("A", "side")
    ann = announce(release(w, "A"))
    head = Path(g(w.checkout("B"), "rev-parse", "--path-format=absolute", "--git-dir")) / "HEAD"

    def b_switches_then_unreadable(step: dict) -> None:
        if step["op"] == "branch" and head.stat().st_mode & 0o777:
            g(w.checkout("B"), "switch", "-q", "home/A/side")
            head.chmod(0)

    hook(monkeypatch, b_switches_then_unreadable)
    try:
        doc = act(release(w, "A"), ann)
    finally:
        head.chmod(0o644)
    assert doc["outcome"] == "ok" and "WTA-BRANCH-KEPT" in ids(doc), doc
    assert "refs/heads/home/A/side" in w.refs()


# ---------------------------------------------------------------------- E6: leftovers of a kill


def _leftovers(*dirs: Path) -> list[str]:
    return sorted(p.name for d in dirs if d.is_dir() for p in d.iterdir() if ".wta-deleting-" in p.name)


@pytest.mark.parametrize("n", [0, 1, 2])
def test_guarantee_g5_a_kill_between_rename_and_removal_is_announced_and_removed(tmp_path: Path, n: int) -> None:
    """R2E-E6: close-out --home of a home holding the store's last worktree renames aside the
    store, then the worktree, then the home. Kill after the n-th rename; the next announcement
    names the leftover and its act removes it."""
    w = W(tmp_path / f"n{n}")
    w.add("A")
    (w.home("A") / "big").write_bytes(b"0" * 100_000)
    argv = ["close-out", "--home", str(w.home("A"))]
    first = announce(argv)
    p = wta_subprocess([*argv, "--yes", "--plan", first["result"]["plan"]],
                       env={"WTA_TEST_KILL_AFTER_RENAME": str(n)})
    assert p.returncode == -signal.SIGKILL, (p.returncode, p.stdout, p.stderr)
    assert _leftovers(w.store.parent, w.home("A").parent, w.checkout("A").parent), "the kill left nothing aside"
    again = announce(argv)
    named = again["result"]["delete"]["directories"]
    left = [str(d.resolve() / x) for d in (w.store.parent, w.home("A").parent, w.checkout("A").parent) if d.is_dir()
            for x in _leftovers(d)]
    for x in left:  # each leftover is named, or lies inside a directory that is
        assert any(x == d or x.startswith(d + "/") for d in named), (x, named)
    done = act(argv, again)
    assert done["outcome"] == "ok", done
    deleted_within_announced(again, done)
    assert _leftovers(w.store.parent, w.home("A").parent, w.checkout("A").parent) == []
    assert not w.home("A").exists() and not w.store.exists()


def test_guarantee_g5_a_worktree_killed_after_its_rename_is_finished_by_checkout(w: W) -> None:
    """The worktree step renames the directory aside, then removes the registration: a kill
    between leaves both, and `release --checkout` names both from the leftover's .git."""
    w.add("A")
    w.add("B")
    argv = ["release", "--checkout", str(w.checkout("A"))]
    first = announce(argv)
    p = wta_subprocess([*argv, "--yes", "--plan", first["result"]["plan"]], env={"WTA_TEST_KILL_AFTER_RENAME": "0"})
    assert p.returncode == -signal.SIGKILL, (p.returncode, p.stdout, p.stderr)
    assert not w.checkout("A").exists() and _leftovers(w.checkout("A").parent)
    again = announce(argv)
    d = again["result"]["delete"]
    assert [x["state"] for x in d["worktrees"]] == ["missing"] and len(d["directories"]) == 1, d
    done = act(argv, again)
    assert done["outcome"] == "ok", done
    assert _leftovers(w.checkout("A").parent) == []
    assert [r for r in g(w.store, "worktree", "list", "--porcelain").splitlines() if "homes/A" in r] == []


# ---------------------------------------------------------------------- Q3: nested homes


def _nested(w: W) -> tuple[Path, Path]:
    parent = w.home("P")
    child = parent / "child-home"
    w.add("P")
    doc = run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "C",
               "--path", str(child / "repos" / "repo"), "--home", str(child)])
    assert doc["outcome"] == "ok", doc
    (child / "repos" / "repo" / "child-work.txt").write_text("the child's\n")
    return parent, child


def test_nested_a_child_home_is_kept_by_its_parents_close_out(w: W) -> None:
    parent, child = _nested(w)
    g(w.store, "update-ref", "refs/heads/home/C/side", g(w.store, "rev-parse", "refs/heads/home/C/main"))
    argv = ["close-out", "--home", str(parent)]
    ann = announce(argv)
    r = ann["result"]
    text = repr(r["delete"])
    assert "home/C/" not in text and str(child) not in text, r["delete"]
    assert [x["home_id"] for x in r["delete"]["records"]] == ["P"], r["delete"]
    assert r["delete"]["directories"] == [] and r["delete"]["stores"] == [], r["delete"]
    whys = {k["ref"]: k["why"] for k in r["kept"]}
    assert "a nested home, close it out first" in whys[str(child)], whys
    assert str(parent) in whys, whys
    doc = act(argv, ann)
    assert doc["outcome"] == "ok", doc
    deleted_within_announced(ann, doc)
    assert (child / "repos" / "repo" / "child-work.txt").read_text() == "the child's\n"
    assert {"refs/heads/home/C/main", "refs/heads/home/C/side"} <= set(w.refs())
    assert "refs/heads/home/P/main" not in w.refs() and not (parent / "repos" / "repo").exists()
    # once the child is closed out, the parent's directory goes
    child_ann = announce(["close-out", "--home", str(child)])
    assert act(["close-out", "--home", str(child)], child_ann)["outcome"] == "ok"
    last = announce(argv)
    assert last["result"]["delete"]["directories"] == [str(parent.resolve())], last["result"]
    assert act(argv, last)["outcome"] == "ok" and not parent.exists()


# ---------------------------------------------------------------------- the _directory window


def test_identity_the_directory_step_keeps_a_worktree_of_an_unplanned_store_added_inside(
        w: W, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("A")
    w2 = W(tmp_path / "w2")
    w2.add("X")
    argv = ["close-out", "--home", str(w.home("A"))]
    ann = announce(argv)
    intruder = w.home("A") / "intruder"

    def add_inside(step: dict) -> None:
        if step["op"] == "directory" and not intruder.exists():
            g(w2.store, "worktree", "add", "-q", "--detach", str(intruder), "refs/remotes/origin/main")
            (intruder / "x.txt").write_text("X's work\n")

    hook(monkeypatch, add_inside)
    doc = act(argv, ann)
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-STEP-FAILED"], doc
    assert (intruder / "x.txt").read_text() == "X's work\n"
    assert subprocess.run(["git", "-C", str(intruder), "status"], capture_output=True).returncode == 0


# ---------------------------------------------------------------------- DEF-MRC51-002: add reads git's "checked out" too


def test_identity_add_sees_a_branch_being_rebased_as_checked_out(w: W, tmp_path: Path) -> None:
    w.add("A")
    a = w.checkout("A")
    (a / "README.md").write_text("A's\n")
    g(a, "commit", "-qam", "A's")
    rm = ["remove", "--checkout", str(a)]  # A's worktree goes; its branch stays
    assert act(rm, announce(rm))["outcome"] == "ok"
    w.add("B")
    b = w.checkout("B")
    (b / "README.md").write_text("B's\n")
    g(b, "commit", "-qam", "B's")
    g(b, "rebase", "home/B/main", "home/A/main", check=False)  # stops on the conflict, HEAD detached
    assert "rebase" in g(b, "status")
    doc = run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "A",
               "--path", str(tmp_path / "again" / "repo"), "--home", str(w.home("A"))])
    assert doc["outcome"] == "refused" and "WTA-WT-BRANCH-CHECKED-OUT" in ids(doc), doc
