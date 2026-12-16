"""MRC-49: the engine's whole claim is G1-G6 (design announce-then-delete.md §2.3). One test (or
one small family) per guarantee, each driving the race or fault the guarantee is about.

The model (specs/program_model/AnnounceThenDelete.tla) names the mechanism behind each one; every
test below fails when that mechanism is taken out:

    G1  DeletedWasAnnounced    the plan digest (_regression_baredyes) and
                               `update-ref -d <ref> <announced sha>` (_regression_nocas)
    G2  OtherHomesUntouched    the in-use re-check right before a branch step (_regression_inuse)
    G3  StoreDeletedOnlyEmpty  the store is planned only empty, and `wta add` takes the store lock
                               (_regression_addnolock)
    G4  OneActAtATime          the store lock
    G5  (property obligation)  every step idempotent and ordered so a re-announce finds what is left
    G6  (property obligation)  a store is built in a temp dir and renamed into place, never rmtree'd

Races "between steps" use the engine's step hook (wta.plan._before_step), which runs immediately
before each act step; a kill uses WTA_TEST_KILL_AT_STEP in a real subprocess (SIGKILL).

    uv run --project wta pytest wta/tests -q -k 'announce or guarantee'
"""

from __future__ import annotations

import os
import signal
import subprocess
import sys
import time
from pathlib import Path

import pytest

from wta import git

try:  # the announce-then-delete engine (MRC-49); absent before it, so each test fails on its own
    from wta import plan
except ImportError:  # pragma: no cover - only on the pre-MRC-49 engine
    plan = None  # type: ignore[assignment]
from wta.cases import WtaCase

from .gitworld import (W, act, announce, assert_refused, deleted_within_announced, g, ids, run,  # noqa: F401
                       scratch_env, wta_subprocess)

WARNING = ("This will permanently delete everything listed below. Nothing is kept and nothing can be restored. "
           "Any work you have not committed and pushed, or saved elsewhere, will be lost. "
           "wta does not check this for you. "
           # MRC-58 (owner step-2h Q1): what a repository's state covers, and that ignored files are not looked at
           "Each repository is described by git's own view (`git status`, `git diff HEAD`) and the commits "
           "that exist only in it; files git ignores, and anything git does not report, are not listed "
           "and are not checked for changes.")


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def release(w: W, hid: str) -> list[str]:
    return ["release", "--store", str(w.store), "--home-id", hid]


def hook(monkeypatch: pytest.MonkeyPatch, fn) -> list[dict]:
    """Run ``fn(step)`` immediately before every act step; returns the steps seen."""
    seen: list[dict] = []

    def before(index: int, step: dict) -> None:
        seen.append(dict(step))
        fn(step)

    monkeypatch.setattr(plan, "_before_step", before)
    return seen


# ---------------------------------------------------------------------- announce: the shape


def test_announce_deletes_nothing_and_names_the_set_the_warning_and_the_key(w: W) -> None:
    w.add("h1")
    tip = w.commit("h1")
    (w.checkout("h1") / "scratch.txt").write_text("not committed\n")
    before = w.refs()
    doc = announce(release(w, "h1"))
    r = doc["result"]
    assert r["warning"] == WARNING
    assert r["plan"] and f"--yes --plan {r['plan']}" in r["confirm"]
    assert [x["path"] for x in r["delete"]["worktrees"]] == [str(w.checkout("h1"))]
    assert {"store": str(w.store.resolve()), "ref": "refs/heads/home/h1/main", "sha": tip} in \
        [{k: b[k] for k in ("store", "ref", "sha")} for b in r["delete"]["branches"]]
    assert r["delete"]["stores"] == [str(w.store.resolve())]
    info = r["information"]
    assert "not a guarantee" in info["note"]
    [wt] = info["worktrees"]
    assert "?? scratch.txt" in wt["status"] and wt["unpushed"] == "no upstream"
    # nothing changed
    assert w.checkout("h1").is_dir() and w.refs() == before and w.store.is_dir()


# ---------------------------------------------------------------------- G1: deleted is a subset of announced


def test_guarantee_g1_a_bare_yes_is_refused_plan_required(w: W) -> None:
    """_regression_baredyes: without the digest, a bare --yes acts on whatever the plan is now."""
    w.add("h1")
    before = w.refs()
    doc = run([*release(w, "h1"), "--yes"])
    assert_refused(doc, "WTA-PLAN-REQUIRED")
    assert w.checkout("h1").is_dir() and w.refs() == before


def test_guarantee_g1_a_commit_between_announce_and_act_is_plan_changed_and_deletes_nothing(w: W) -> None:
    w.add("h1")
    ann = announce(release(w, "h1"))
    moved = w.commit("h1")
    doc = act(release(w, "h1"), ann)
    assert_refused(doc, "WTA-PLAN-CHANGED")
    assert w.checkout("h1").is_dir() and w.refs()["refs/heads/home/h1/main"] == moved
    # the refusal carries the NEW announcement, which acts
    assert doc["result"]["plan"] != ann["result"]["plan"]
    again = act(release(w, "h1"), doc)
    assert again["outcome"] == "ok", again
    deleted_within_announced(doc, again)
    assert not w.checkout("h1").exists() and not w.store.exists()


def test_guarantee_g1_a_digest_that_was_never_announced_deletes_nothing(w: W) -> None:
    w.add("h1")
    doc = run([*release(w, "h1"), "--yes", "--plan", "0" * 16])
    assert_refused(doc, "WTA-PLAN-CHANGED")
    assert w.checkout("h1").is_dir()


@pytest.mark.parametrize("last_home", [False, True], ids=["store-kept", "store-planned"])
def test_guarantee_g1_a_branch_that_moves_between_steps_is_kept(w: W, monkeypatch: pytest.MonkeyPatch,
                                                                 last_home: bool) -> None:
    """_regression_nocas: the branch step deletes with `update-ref -d <ref> <announced sha>`, so a
    branch a user moved after the digest matched is kept (WTA-BRANCH-KEPT), never deleted. When the
    store was planned too, its step re-reads every tip and keeps the store: a moved branch never
    goes with the store either."""
    w.add("h1")
    if not last_home:
        w.add("h2")
    w.branch("h1", "side")
    ann = announce(release(w, "h1"))
    assert "refs/heads/home/h1/side" in [b["ref"] for b in ann["result"]["delete"]["branches"]]
    moved: dict[str, str] = {}

    def commit_on_side(step: dict) -> None:
        if not moved and step["op"] in ("branch", "store"):
            moved["sha"] = w.advance("refs/heads/home/h1/side")

    hook(monkeypatch, commit_on_side)
    doc = act(release(w, "h1"), ann)
    assert doc["outcome"] == "ok", doc
    assert "WTA-BRANCH-KEPT" in ids(doc), doc
    deleted_within_announced(ann, doc)
    assert w.store.is_dir(), "the store went, and the moved branch with it"
    assert w.refs()["refs/heads/home/h1/side"] == moved["sha"]
    assert "refs/heads/home/h1/side" in [k["ref"] for k in doc["result"]["kept"]]


# ---------------------------------------------------------------------- G2: another home is never touched


def test_guarantee_g2_another_homes_worktree_and_branches_are_never_in_a_plan(w: W) -> None:
    w.add("h1")
    w.add("h2")
    w.branch("h2", "side")
    for argv in (release(w, "h1"), ["remove", "--checkout", str(w.checkout("h1"))],
                 ["close-out", "--home", str(w.home("h1"))], ["close-out", "--worktree", str(w.checkout("h1"))]):
        d = announce(argv)["result"]["delete"]
        text = repr(d)
        assert "home/h2/" not in text and str(w.home("h2")) not in text, (argv, d)
        assert d["stores"] == [], (argv, d)


def test_guarantee_g2_a_branch_another_home_has_checked_out_is_announced_kept(w: W) -> None:
    w.add("h1")
    w.add("h2")
    w.branch("h1", "side")
    g(w.checkout("h2"), "switch", "-q", "home/h1/side")
    ann = announce(release(w, "h1"))
    assert "refs/heads/home/h1/side" not in [b["ref"] for b in ann["result"]["delete"]["branches"]]
    [kept] = [k for k in ann["result"]["kept"] if k["ref"] == "refs/heads/home/h1/side"]
    assert str(w.checkout("h2")) in kept["why"]
    doc = act(release(w, "h1"), ann)
    assert doc["outcome"] == "ok", doc
    assert "refs/heads/home/h1/side" in w.refs()
    assert g(w.checkout("h2"), "symbolic-ref", "HEAD") == "refs/heads/home/h1/side"


def test_guarantee_g2_another_home_switching_onto_the_branch_mid_act_keeps_it(w: W,
                                                                             monkeypatch: pytest.MonkeyPatch) -> None:
    """_regression_inuse: the branch step re-checks, right before it deletes, that no worktree the
    act is not deleting has the branch checked out."""
    w.add("h1")
    w.add("h2")
    w.branch("h1", "side")
    ann = announce(release(w, "h1"))
    switched: list[bool] = []

    def other_home_switches(step: dict) -> None:
        if not switched and step["op"] == "branch":
            g(w.checkout("h2"), "switch", "-q", "home/h1/side")
            switched.append(True)

    hook(monkeypatch, other_home_switches)
    doc = act(release(w, "h1"), ann)
    assert doc["outcome"] == "ok" and "WTA-BRANCH-KEPT" in ids(doc), doc
    deleted_within_announced(ann, doc)
    assert "refs/heads/home/h1/side" in w.refs(), "another home's checked-out branch was deleted"
    assert g(w.checkout("h2"), "rev-parse", "HEAD")  # h2's worktree is not on an unborn branch


# ---------------------------------------------------------------------- G3: a store goes only when empty


@pytest.mark.parametrize("other", ["nothing", "worktree", "branch-only"])
def test_guarantee_g3_a_store_is_planned_only_when_no_other_home_holds_anything(w: W, other: str) -> None:
    w.add("h1")
    if other == "worktree":
        w.add("h2")
    elif other == "branch-only":
        g(w.store, "update-ref", "refs/heads/home/h2/main", g(w.store, "rev-parse", "refs/heads/home/h1/main"))
    d = announce(release(w, "h1"))["result"]["delete"]
    assert d["stores"] == ([str(w.store.resolve())] if other == "nothing" else []), d


def test_guarantee_g3_an_add_between_announce_and_act_is_plan_changed(w: W) -> None:
    w.add("h1")
    ann = announce(release(w, "h1"))
    assert ann["result"]["delete"]["stores"]
    w.add("h2")
    doc = act(release(w, "h1"), ann)
    assert_refused(doc, "WTA-PLAN-CHANGED")
    assert w.store.is_dir() and w.checkout("h2").is_dir() and w.checkout("h1").is_dir()
    assert doc["result"]["delete"]["stores"] == []


def test_guarantee_g3_wta_add_takes_the_store_lock(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """_regression_addnolock: an add while an act holds the store's lock is WTA-STORE-BUSY, so no
    home joins a store between the act's plan check and the store's deletion."""
    w.add("h1")
    ann = announce(release(w, "h1"))
    tried: list[subprocess.CompletedProcess] = []

    def another_home_adds(step: dict) -> None:
        if not tried and step["op"] == "store":
            tried.append(wta_subprocess(["add", "--store", str(w.store), "--home-id", "h2",
                                         "--path", str(w.checkout("h2"))]))

    hook(monkeypatch, another_home_adds)
    doc = act(release(w, "h1"), ann)
    assert doc["outcome"] == "ok", doc
    [p] = tried
    assert p.returncode == 21 and '"WTA-STORE-BUSY"' in p.stdout, p.stdout + p.stderr  # STORE-BUSY is an error
    assert not w.checkout("h2").exists() and not w.store.exists()


# ---------------------------------------------------------------------- G4: one act at a time per store


def test_guarantee_g4_a_second_run_never_acts_while_one_holds_the_store(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("h1")
    w.add("h2")
    ann1 = announce(release(w, "h1"))
    ann2 = announce(release(w, "h2"))
    second: list[subprocess.CompletedProcess] = []

    def second_run(step: dict) -> None:
        if not second:
            second.append(wta_subprocess([*release(w, "h2"), "--yes", "--plan", ann2["result"]["plan"]]))

    hook(monkeypatch, second_run)
    doc = act(release(w, "h1"), ann1)
    assert doc["outcome"] == "ok", doc
    [p] = second
    assert p.returncode == 21 and '"WTA-STORE-BUSY"' in p.stdout, p.stdout + p.stderr  # STORE-BUSY is an error
    assert w.checkout("h2").is_dir() and "refs/heads/home/h2/main" in w.refs()


def test_guarantee_g4_an_act_refuses_while_another_process_holds_the_lock(w: W) -> None:
    w.add("h1")
    ann = announce(release(w, "h1"))
    holder = subprocess.Popen([sys.executable, "-c",
                               "import fcntl, os, sys, time\n"
                               "fd = os.open(sys.argv[1], os.O_RDWR | os.O_CREAT)\n"
                               "fcntl.flock(fd, fcntl.LOCK_EX)\nprint('held', flush=True)\ntime.sleep(60)\n",
                               str(w.store / "wta.lock")], stdout=subprocess.PIPE, text=True)
    try:
        assert holder.stdout.readline().strip() == "held"
        doc = act(release(w, "h1"), ann)
        assert doc["outcome"] == "error" and ids(doc) == ["WTA-STORE-BUSY"], doc
        assert w.checkout("h1").is_dir() and w.store.is_dir()
    finally:
        holder.kill()
        holder.wait()


# ---------------------------------------------------------------------- G5: a killed act re-runs to completion


def _verbs(w: W) -> dict[str, list[str]]:
    return {
        "release-last": release(w, "h1"),
        "remove": ["remove", "--checkout", str(w.checkout("h1"))],
        "close-out-home": ["close-out", "--home", str(w.home("h1"))],
        "close-out-worktree": ["close-out", "--worktree", str(w.checkout("h1"))],
    }


def _gone(w: W, announced: dict) -> None:
    d = announced["result"]["delete"]
    refs = {}
    for b in d["branches"]:
        store = Path(b["store"])
        if store.exists():
            refs.update({(b["store"], k): v for k, v in w.refs(store).items()})
    for b in d["branches"]:
        assert (b["store"], b["ref"]) not in refs, b
    for p in [x["path"] for x in d["worktrees"]] + d["stores"] + d["directories"]:
        assert not os.path.lexists(p), p


@pytest.mark.parametrize("verb", ["release-last", "remove", "close-out-home", "close-out-worktree"])
def test_guarantee_g5_a_kill_at_every_step_re_announces_and_completes(w: W, verb: str) -> None:
    """Each step is idempotent and the steps are ordered so the target can still be found after
    any prefix: kill -9 before step k (every k), then re-announce and act, finishes the set."""
    k = 0
    while True:
        w2 = W(w.tmp / f"k{k}")
        w2.add("h1")
        w2.add("h0")  # another home: its snapshot must not change
        w2.branch("h1", "side")
        (w2.home("h1") / "installed.json").write_text("{}\n")
        other = (w2.refs()["refs/heads/home/h0/main"], sorted(p.name for p in w2.checkout("h0").iterdir()))
        argv = _verbs(w2)[verb]
        first = announce(argv)
        p = wta_subprocess([*argv, "--yes", "--plan", first["result"]["plan"]],
                           env={"WTA_TEST_KILL_AT_STEP": str(k)})
        if p.returncode == 0:
            break  # k is past the last step: the act ran whole
        assert p.returncode == -signal.SIGKILL, (k, p.returncode, p.stdout, p.stderr)
        again = run(argv)
        if again["outcome"] == "refused":
            # what the target named is gone entirely: the act had finished its every step that matters
            assert ids(again) == ["WTA-NOT-INSTALLED"], again
        else:
            assert again["outcome"] == "announced", again
            done = act(argv, again)
            assert done["outcome"] == "ok", (k, done)
            deleted_within_announced(again, done)
        _gone(w2, first)
        assert (w2.refs()["refs/heads/home/h0/main"], sorted(p.name for p in w2.checkout("h0").iterdir())) == other
        k += 1
    assert k >= 2, f"{verb}: only {k} steps were killed"


# ---------------------------------------------------------------------- G6: creating a store never deletes one


def _racing_store(w: W, monkeypatch: pytest.MonkeyPatch, fail_fetch: bool) -> list[str]:
    """While this run builds its store, another run creates the same store and writes a ref to it."""
    real = git.effect
    done: list[str] = []

    def effect(args: list[str], cwd=None):
        if "fetch" in args and not done:
            g(w.tmp, "clone", "-q", "--bare", str(w.remote), str(w.store))
            sha = g(w.store, "rev-parse", "HEAD")
            g(w.store, "update-ref", "refs/heads/home/theirs/main", sha)
            done.append(sha)
            if fail_fetch:
                return git.Result(["git", *args], 128, "", "fatal: simulated fetch failure")
        return real(args, cwd)

    monkeypatch.setattr(git, "effect", effect)
    return done


@pytest.mark.parametrize("fail_fetch", [True, False], ids=["create-fails", "create-loses-the-race"])
def test_guarantee_g6_a_store_another_run_created_meanwhile_is_never_touched(w: W, monkeypatch: pytest.MonkeyPatch,
                                                                            fail_fetch: bool) -> None:
    done = _racing_store(w, monkeypatch, fail_fetch)
    doc = run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "h1",
               "--path", str(w.checkout("h1"))])
    assert done, "the race did not run"
    assert w.refs()["refs/heads/home/theirs/main"] == done[0], "the other run's store was touched"
    if fail_fetch:
        assert doc["outcome"] == "error" and doc["exit_code"] == 21, doc
    else:
        assert doc["outcome"] == "ok", doc
    leftovers = [p.name for p in w.store.parent.iterdir() if p.name != w.store.name]
    assert leftovers == [], leftovers


def test_guarantee_g6_a_failed_worktree_add_never_removes_the_store_it_created(w: W,
                                                                             monkeypatch: pytest.MonkeyPatch) -> None:
    real = git.effect

    def effect(args: list[str], cwd=None):
        if "worktree" in args and "add" in args:
            # another run writes to the new store before this run's worktree step fails
            g(w.store, "update-ref", "refs/heads/home/theirs/main", g(w.store, "rev-parse", "refs/remotes/origin/main"))
            return git.Result(["git", *args], 128, "", "fatal: simulated worktree add failure")
        return real(args, cwd)

    monkeypatch.setattr(git, "effect", effect)
    doc = run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "h1",
               "--path", str(w.checkout("h1"))])
    assert doc["outcome"] == "error", doc
    assert "refs/heads/home/theirs/main" in w.refs()


def test_the_step_hook_kill_is_a_real_sigkill(w: W) -> None:
    """The G5 harness's kill is the kernel's, not an exception the engine could catch."""
    w.add("h1")
    ann = announce(release(w, "h1"))
    t = time.time()
    p = wta_subprocess([*release(w, "h1"), "--yes", "--plan", ann["result"]["plan"]],
                       env={"WTA_TEST_KILL_AT_STEP": "0"})
    assert p.returncode == -signal.SIGKILL and p.stdout == "", (p.returncode, p.stdout)
    assert time.time() - t < 30
    assert w.checkout("h1").is_dir()
