"""MRC-53: the step-2f engine findings R2F-E1..E5, the `_rmtree` defect and strict argv, each as a
test that fails on 0132354d / 7aef48d0 and passes after (results/epic-monorepo-cache/review/
step-2f/review.md §3; repros in review/step-2f/repros/engine/). Owner Q1: a directory holding
another home is REFUSED (WTA-HOME-NESTED), never kept. Model: RefuseNested, _regression_nestedkeep.

MRC-56 (step-2g owner Q1, list and delete) supersedes the refusal: each nested test below now
expects the other home inside to be LISTED (`result.inside`) and deleted only as that named item on
confirm; a change inside after the announcement is PLAN-CHANGED, or stops the act's re-walk; only
an unreadable directory refuses (WTA-DIR-UNREADABLE). The step-2g findings are test_list_inside.py.

    E1  G2   a home nested inside the parent's checkout refuses every verb that removes the checkout
    E2  G2   an unsearchable rebase-merge/ is unreadable: release refuses, and an act keeps the branch
    E3  G2   a record belongs to the home its home_id names, never to the home its checkout sits in
    E4  G2   an unreadable directory refuses (never skipped); _rmtree never calls an fd function by hand
    E5  G2   a home whose worktree is of a store INSIDE the parent is still another home
    re-walk  each directory is walked again right before it goes; anything new stops the act
    argv     allow_abbrev=False on every parser; `--help` is one JSON document on stdout

    uv run --project wta pytest wta/tests -q -k 'nested or guarantee or unreadable'
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

from wta import plan
from wta.cli import main

from .gitworld import W, act, announce, assert_refused, g, ids, run, scratch_env, wta_subprocess  # noqa: F401


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path / "w")


def add(w: W, hid: str, path: Path, home: Path | None, store: Path | None = None, remote: Path | None = None) -> None:
    argv = ["add", "--store", str(store or w.store), "--url", str(remote or w.remote), "--home-id", hid,
            "--path", str(path)] + (["--home", str(home)] if home is not None else [])
    doc = run(argv)
    assert doc["outcome"] == "ok", doc


def act_if_announced(argv: list[str]) -> dict:
    """What an agent does: announce, and confirm what was announced. The answer that counts is the
    act's when there was one (the step-2f repros' shape), else the refusal."""
    doc = run(argv)
    if doc["outcome"] == "announced":
        return act(argv, doc)
    return doc


def hook(monkeypatch: pytest.MonkeyPatch, fn) -> None:
    real = plan._before_step

    def before(index: int, step: dict) -> None:
        fn(step)
        real(index, step)

    monkeypatch.setattr(plan, "_before_step", before)


@pytest.fixture()
def restore_modes():
    """Directories a test makes unreadable, made readable again so tmp_path can be removed."""
    paths: list[Path] = []
    yield paths
    for p in paths:
        try:
            os.chmod(p, 0o755)
        except OSError:
            pass


# ---------------------------------------------------------------------- E1: a home inside a checkout


def _e1(w: W) -> tuple[Path, Path]:
    a = w.home("A")
    b = a / "repo" / "sub" / "B"
    add(w, "A", a / "repo", a)
    add(w, "B", b / "repo", b)
    (b / "repo" / "work.txt").write_text("B's work\n")
    g(b / "repo", "add", "work.txt")
    g(b / "repo", "commit", "-qm", "B's work")
    return a, b


@pytest.mark.parametrize("verb", ["close-out-home", "close-out-worktree", "remove", "release"])
def test_nested_e1_a_home_inside_the_parents_checkout_is_listed(w: W, verb: str) -> None:
    """R2F-E1: home B at A/repo/sub/B. The MRC-51 walk stopped at A/repo and the worktree verbs
    deleted B unannounced; MRC-53 refused. MRC-56: B's home and worktree are listed (its commit,
    on B's branch, stays in the store), and go with A/repo on confirm as those named items."""
    a, b = _e1(w)
    argv = {"close-out-home": ["close-out", "--home", str(a)],
            "close-out-worktree": ["close-out", "--worktree", str(a / "repo")],
            "remove": ["remove", "--checkout", str(a / "repo")],
            "release": ["release", "--checkout", str(a / "repo")]}[verb]
    ann = announce(argv)
    items = {(i["kind"], i["path"]): i for x in ann["result"]["inside"] for i in x["items"]}
    assert ("home", str(b.resolve())) in items, items
    wt = items[("worktree", str((b / "repo").resolve()))]
    assert (wt["home_id"], wt["branch"]) == ("B", "refs/heads/home/B/main"), wt
    b_main = w.refs()["refs/heads/home/B/main"]
    done = act(argv, ann)
    assert done["outcome"] == "ok", done
    assert not (b / "repo").exists() and w.refs().get("refs/heads/home/B/main") == b_main


def test_nested_e1_the_parent_goes_once_the_child_is_closed_out(w: W) -> None:
    a, b = _e1(w)
    assert act(["close-out", "--home", str(b)], announce(["close-out", "--home", str(b)]))["outcome"] == "ok"
    argv = ["close-out", "--home", str(a)]
    ann = announce(argv)
    assert ann["result"]["delete"]["directories"] == [str(a.resolve())]
    assert act(argv, ann)["outcome"] == "ok" and not a.exists()


# ---------------------------------------------------------------------- E2: an unsearchable rebase state


def _e2(w: W) -> tuple[Path, Path]:
    w.add("A")
    w.add("B")
    a, b = w.checkout("A"), w.checkout("B")
    w.branch("A", "side")
    g(a, "switch", "-q", "home/A/side")
    (a / "README.md").write_text("side\n")
    g(a, "commit", "-qam", "side")
    g(a, "switch", "-q", "home/A/main")
    (b / "README.md").write_text("mine\n")
    g(b, "commit", "-qam", "mine")
    return a, b


def _rebase(b: Path) -> Path:
    g(b, "rebase", "home/B/main", "home/A/side", check=False)  # stops on the conflict, HEAD detached
    rm = Path(g(b, "rev-parse", "--path-format=absolute", "--git-dir")) / "rebase-merge"
    assert (rm / "head-name").read_text().strip() == "refs/heads/home/A/side"
    return rm


def test_unreadable_e2_an_unsearchable_rebase_dir_refuses_release(w: W, restore_modes: list[Path]) -> None:
    """R2F-E2: rebase-merge/ at mode 000 made lexists() answer False, so B's rebase held nothing
    and release of A deleted home/A/side under it. Now it is unreadable: WTA-REF-UNREADABLE."""
    _, b = _e2(w)
    rm = _rebase(b)
    side = w.refs()["refs/heads/home/A/side"]
    os.chmod(rm, 0)
    restore_modes.append(rm)
    argv = ["release", "--store", str(w.store), "--home-id", "A"]
    doc = act_if_announced(argv)
    os.chmod(rm, 0o755)
    assert w.refs().get("refs/heads/home/A/side") == side, f"home/A/side deleted under B's rebase: {doc}"
    assert_refused(doc, "WTA-REF-UNREADABLE")


def test_unreadable_e2_the_act_keeps_the_branch_when_the_rebase_dir_turns_unsearchable(
        w: W, monkeypatch: pytest.MonkeyPatch, restore_modes: list[Path]) -> None:
    _, b = _e2(w)
    argv = ["release", "--store", str(w.store), "--home-id", "A"]
    ann = announce(argv)
    assert "refs/heads/home/A/side" in [x["ref"] for x in ann["result"]["delete"]["branches"]]
    side = w.refs()["refs/heads/home/A/side"]

    def rebase_then_hide(step: dict) -> None:
        if step["op"] == "branch" and step["item"]["ref"] == "refs/heads/home/A/side" and not restore_modes:
            rm = _rebase(b)
            os.chmod(rm, 0)
            restore_modes.append(rm)

    hook(monkeypatch, rebase_then_hide)
    doc = act(argv, ann)
    os.chmod(restore_modes[0], 0o755)
    assert w.refs().get("refs/heads/home/A/side") == side, doc
    assert doc["outcome"] == "ok" and "WTA-BRANCH-KEPT" in ids(doc), doc


# ---------------------------------------------------------------------- E3: ownership by record


def test_nested_e3_a_record_belongs_to_the_home_it_names(w: W) -> None:
    """R2F-E3: B's record (home_id B, no `home`) has its checkout inside A. close-out --home A
    --home-id A took it as A's and deleted B's worktree, branch and store. It is B's: listed with
    its home, and only its directory goes with A; B's registration, branch and the store stay."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    add(w, "B", a / "b-repo", None)
    (a / "b-repo" / "b.txt").write_text("B's work\n")
    g(a / "b-repo", "add", "b.txt")
    g(a / "b-repo", "commit", "-qm", "B's commit")
    b_main = w.refs()["refs/heads/home/B/main"]
    argv = ["close-out", "--home", str(a), "--home-id", "A"]
    ann = announce(argv)
    d = ann["result"]["delete"]
    assert [r["home_id"] for r in d["records"]] == ["A"] and d["stores"] == [], d
    [item] = [i for x in ann["result"]["inside"] for i in x["items"] if i["kind"] == "worktree"]
    assert (item["home_id"], item["home_by"]) == ("B", "record"), item
    assert act(argv, ann)["outcome"] == "ok"
    assert w.store.is_dir() and w.refs().get("refs/heads/home/B/main") == b_main


def test_nested_e3_a_record_outside_naming_another_home_is_never_claimed(w: W) -> None:
    """The record of B (no `home`) whose checkout is NOT in A: A's close-out leaves B's record and
    namespace alone, even with --home-id A."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    add(w, "B", w.tmp / "elsewhere" / "repo", None)
    ann = announce(["close-out", "--home", str(a), "--home-id", "A"])
    d = ann["result"]["delete"]
    assert [r["home_id"] for r in d["records"]] == ["A"] and d["stores"] == [], d
    assert [b["ref"] for b in d["branches"]] == ["refs/heads/home/A/main"], d


# ---------------------------------------------------------------------- E4: an unreadable directory


def test_unreadable_e4_an_unreadable_directory_refuses_close_out(w: W, tmp_path: Path, restore_modes: list[Path]) -> None:
    """R2F-E4: A/sub at mode 000 hid home B (store s2) from a walk that ignored errors; the act's
    _rmtree died on a TypeError after the rename and the re-run deleted B's work. Now refused."""
    w2 = W(tmp_path / "w2")
    a = w.home("A")
    b = a / "sub" / "B"
    add(w, "A", a / "repo", a)
    add(w2, "B", b / "repo", b)
    (b / "repo" / "work.txt").write_text("B's uncommitted work\n")
    os.chmod(a / "sub", 0)
    restore_modes.append(a / "sub")
    argv = ["close-out", "--home", str(a)]
    doc = act_if_announced(argv)
    if doc["outcome"] != "refused":  # the old engine: the re-run sweeps the leftover (G5)
        os.chmod(a / "sub", 0o755)
        again = run(argv)
        if again["outcome"] == "announced":
            act(argv, again)
    os.chmod(a / "sub", 0o755)
    assert (b / "repo" / "work.txt").exists(), f"nested home B deleted with A: {doc}"
    assert_refused(doc, "WTA-DIR-UNREADABLE")
    assert [c["subject"] for c in doc["cases"]] == [str((a / "sub").resolve())], doc
    assert "cannot be read" in doc["cases"][0]["detail"]


def test_unreadable_rmtree_never_calls_the_failing_fd_function(tmp_path: Path, restore_modes: list[Path]) -> None:
    """The `_rmtree` defect: its onerror retried ``fn(path)``, a TypeError when fn is ``os.open``
    (Python 3.12+'s fd-based rmtree). Now a directory it may not enter fails with OSError and
    stays; a read-only one it could list is made writable and goes."""
    top = tmp_path / "t"
    (top / "ro").mkdir(parents=True)
    (top / "ro" / "f").write_text("x")
    os.chmod(top / "ro", 0o555)
    restore_modes.append(top / "ro")
    plan._rmtree(top)
    assert not top.exists()
    top2 = tmp_path / "t2"
    (top2 / "locked").mkdir(parents=True)
    (top2 / "locked" / "f").write_text("x")
    os.chmod(top2 / "locked", 0)
    restore_modes.append(top2 / "locked")
    with pytest.raises(OSError) as exc:
        plan._rmtree(top2)
    assert not isinstance(exc.value, TypeError)
    os.chmod(top2 / "locked", 0o755)
    assert (top2 / "locked" / "f").read_text() == "x"


def test_unreadable_a_failed_removal_is_step_failed_and_the_leftover_is_announced_next(
        w: W, monkeypatch: pytest.MonkeyPatch, restore_modes: list[Path]) -> None:
    """A directory that turns unremovable after its rename aside: WTA-STEP-FAILED naming it (not an
    `internal` TypeError); the next run announces the leftover and, once fixable, removes it."""
    w.add("h1")
    (w.home("h1") / "data" / "deep").mkdir(parents=True)
    (w.home("h1") / "data" / "deep" / "f").write_text("x")
    argv = ["close-out", "--home", str(w.home("h1"))]
    ann = announce(argv)
    real = plan._after_rename

    def lock_inside(aside: Path) -> None:
        real(aside)
        if (aside / "data" / "deep").is_dir():
            os.chmod(aside / "data" / "deep", 0)
            restore_modes.append(aside / "data" / "deep")

    monkeypatch.setattr(plan, "_after_rename", lock_inside)
    doc = act(argv, ann)
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-STEP-FAILED"], doc
    assert "internal" not in doc["cases"][0]["detail"] and "TypeError" not in doc["cases"][0]["detail"], doc
    monkeypatch.setattr(plan, "_after_rename", real)
    # still unreadable: the next run refuses on it rather than deleting what it cannot list
    again = run(argv)
    assert_refused(again, "WTA-DIR-UNREADABLE")
    for p in restore_modes:
        os.chmod(p, 0o755)
    again = announce(argv)
    [left] = again["result"]["delete"]["directories"]
    assert ".wta-deleting-" in left
    assert act(argv, again)["outcome"] == "ok" and not Path(left).exists()


# ---------------------------------------------------------------------- E5: a store inside the parent


@pytest.mark.parametrize("inside", [True, False])
def test_nested_e5_a_home_on_a_store_inside_the_parent_is_listed(w: W, inside: bool) -> None:
    """R2F-E5: home B's worktree is of a store INSIDE home A; MRC-51 looked for homes only in
    stores outside. MRC-56: B's home and worktree are listed either way (and, inside, the store
    with home B's branch), and go with A on confirm."""
    a = w.home("A")
    b = a / "sub" / "B"
    store = (a / "stores" / "s.git") if inside else w.store
    a.mkdir(parents=True)
    add(w, "A", a / "repo", a, store=store)
    add(w, "B", b / "repo", b, store=store)
    (b / "repo" / "work.txt").write_text("B's uncommitted work\n")
    argv = ["close-out", "--home", str(a)]
    ann = announce(argv)
    items = {(i["kind"], i["path"]): i for x in ann["result"]["inside"] for i in x["items"]}
    assert ("home", str(b.resolve())) in items, items
    assert items[("worktree", str((b / "repo").resolve()))]["untracked"] == 1
    if inside:
        assert "refs/heads/home/B/main" in items[("store", str(store.resolve()))]["refs"]
    assert act(argv, ann)["outcome"] == "ok" and not a.exists()
    if not inside:
        assert "refs/heads/home/B/main" in w.refs()


# ---------------------------------------------------------------------- what is and is not "another home"


def test_nested_a_skill_manager_home_layout_inside_is_listed_the_worktrees_own_too(w: W) -> None:
    """A skill-manager home (installed/ and skills/) is recognised by its layout, not by any store.
    MRC-56: no exemption -- the worktree's own <worktree>/.skill-manager is listed like any other
    home; a home made inside after the announcement changes the plan."""
    clone = w.tmp / "project"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    wt = w.tmp / "wt-T1"
    g(clone, "worktree", "add", "-q", str(wt), "-b", "feature/T1")
    for d in ("installed", "skills"):
        (wt / ".skill-manager" / d).mkdir(parents=True)
    argv = ["close-out", "--worktree", str(wt)]
    ann = announce(argv)
    assert [(i["kind"], i["path"]) for x in ann["result"]["inside"] for i in x["items"]] == \
        [("home", str((wt / ".skill-manager").resolve()))]
    other = wt / "nested" / "child"
    for d in ("installed", "skills"):
        (other / d).mkdir(parents=True)
    assert_refused(act(argv, ann), "WTA-PLAN-CHANGED")
    ann = announce(argv)
    assert ("home", str(other.resolve())) in [(i["kind"], i["path"]) for x in ann["result"]["inside"] for i in x["items"]]
    assert act(argv, ann)["outcome"] == "ok" and not wt.exists()


def test_nested_a_home_appearing_between_announce_and_act_changes_the_plan(w: W) -> None:
    w.add("h1")
    argv = ["close-out", "--home", str(w.home("h1"))]
    ann = announce(argv)
    child = w.home("h1") / "child"
    for d in ("installed", "skills"):
        (child / d).mkdir(parents=True)
    (child / "installed" / "x.json").write_text("{}")
    refs = w.refs()
    doc = act(argv, ann)
    assert_refused(doc, "WTA-PLAN-CHANGED")
    assert w.refs() == refs and (child / "installed" / "x.json").exists() and w.checkout("h1").is_dir()


@pytest.mark.parametrize("op", ["directory", "worktree"])
def test_nested_the_act_walks_again_right_before_each_directory(
        w: W, tmp_path: Path, monkeypatch: pytest.MonkeyPatch, op: str) -> None:
    """Model Step "hd" under ActRewalks: a home made inside the directory after the act's re-plan
    stops the act at that directory (WTA-STEP-FAILED); it is not removed."""
    w.add("h1")
    w2 = W(tmp_path / "w2")
    argv = (["close-out", "--home", str(w.home("h1"))] if op == "directory"
            else ["remove", "--checkout", str(w.checkout("h1"))])
    ann = announce(argv)
    root = w.home("h1") if op == "directory" else w.checkout("h1")
    child = root / "late" / "C"

    def nest(step: dict) -> None:
        if step["op"] == op and not child.exists():
            add(w2, "C", child / "repo", child)
            (child / "repo" / "c.txt").write_text("C's work\n")

    hook(monkeypatch, nest)
    doc = act(argv, ann)
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-STEP-FAILED"], doc
    assert "not what was announced" in doc["cases"][0]["detail"], doc
    assert (child / "repo" / "c.txt").read_text() == "C's work\n"
    assert subprocess.run(["git", "-C", str(child / "repo"), "status"], capture_output=True).returncode == 0


# ---------------------------------------------------------------------- strict argv


@pytest.mark.parametrize("argv", [
    ["release", "--ye", "--pl", "0123456789abcdef"],
    ["release", "--yes", "--pl", "0123456789abcdef"],
    ["remove", "--chec", "x"],
])
def test_nested_argv_no_abbreviation_is_accepted(w: W, argv: list[str]) -> None:
    """R2F-C2/C3: argparse took `--ye --pl D` for `--yes --plan D` (and deleted). allow_abbrev=False."""
    w.add("h1")
    target = ["--store", str(w.store), "--home-id", "h1"]
    ann = announce(["release", *target])
    real = [a if a != "0123456789abcdef" else ann["result"]["plan"] for a in argv]
    doc = run([*real, *target])
    assert_refused(doc, "WTA-USAGE-INVALID")
    assert w.checkout("h1").is_dir() and "refs/heads/home/h1/main" in w.refs()


def test_nested_argv_close_out_check_abbreviation_is_refused(w: W) -> None:
    w.add("h1")
    assert_refused(run(["close-out", "--home", str(w.home("h1")), "--chec"]), "WTA-USAGE-INVALID")


@pytest.mark.parametrize("argv", [["--help"], ["-h"], ["close-out", "--help"], ["release", "-h"], ["add", "--help"]])
def test_nested_help_is_one_json_document_on_stdout(argv: list[str], capsys: pytest.CaptureFixture) -> None:
    """DEF-MRC52-001: `wta <verb> --help` printed argparse's text before its JSON."""
    code = main(argv)
    out = capsys.readouterr()
    doc = json.loads(out.out)  # exactly one document: anything before it fails here
    assert code == 0 and doc["outcome"] == "ok" and doc["result"]["help"].startswith("usage: wta")
    if len(argv) > 1:
        assert doc["result"]["help"].startswith(f"usage: wta {argv[0]}"), doc["result"]["help"][:80]
    assert out.err == ""


def test_nested_help_as_a_process_prints_only_json(tmp_path: Path) -> None:
    p = subprocess.run([sys.executable, "-m", "wta", "close-out", "--help"], capture_output=True, text=True)
    assert p.returncode == 0 and json.loads(p.stdout)["result"]["help"].startswith("usage: wta close-out")
    assert p.stdout.lstrip().startswith("{")


def test_nested_this_homes_own_worktree_left_aside_by_a_kill_is_not_another(w: W) -> None:
    """Found by MRC-53's property run: close-out --home killed between its worktree's rename aside
    and the registration's removal leaves `.repo.wta-deleting-*` inside the home, whose `.git`
    names a registration at the (gone) original path. It is this home's own: the re-run plans that
    registration (announced missing) and the leftover, and finishes; it is not refused as nested."""
    w.add("h1")
    w.add("h2")
    argv = ["close-out", "--home", str(w.home("h1"))]
    ann = announce(argv)
    p = wta_subprocess([*argv, "--yes", "--plan", ann["result"]["plan"]], env={"WTA_TEST_KILL_AFTER_RENAME": "0"})
    assert p.returncode == -9, p.stdout + p.stderr
    assert [x.name for x in (w.home("h1") / "repos").iterdir() if ".wta-deleting-" in x.name]
    again = announce(argv)
    d = again["result"]["delete"]
    assert [x["state"] for x in d["worktrees"]] == ["missing"], d
    done = act(argv, again)
    assert done["outcome"] == "ok" and not w.home("h1").exists(), done["cases"]
    assert [r for r in g(w.store, "worktree", "list", "--porcelain").splitlines() if "homes/h1" in r] == []
    assert w.checkout("h2").is_dir()
