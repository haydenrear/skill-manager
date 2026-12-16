"""MRC-56: list and delete (step-2g owner Q1; design announce-then-delete.md, step-2g amendment).
Each step-2g engine finding R2G-E1..E8 and R2G-C2 (results/epic-monorepo-cache/review/step-2g/
repros/engine/) as a test that fails on the epic base 6be0b1a6 and passes after. The expectation is
no longer a refusal: another home's work inside a deleted directory is deleted only as a NAMED,
ANNOUNCED item (``result.inside``, covered by the digest), and the act stops if what is inside
changed. Only an unreadable directory refuses (WTA-DIR-UNREADABLE). Model: ListNested, ActRewalks,
_regression_nestedsilent, _regression_norewalk.

    E1  a worktree's own .skill-manager is walked: another home's checkout in it is listed
    E2  a case-only path difference: compared by file identity, listed as registered here
    E3  a store inside the deleted directory is listed with the worktrees outside that use it
    E4  a killed act whose worktree holds its own home re-runs to completion
    E5  _rmtree never changes the mode of the target's parent
    E6  a moved worktree plus a reused path: listed as moved (registered elsewhere), no "copy" rule
    E7  a leftover of another home's killed remove is never planned as this home's registration
    E8  a marker-less (layout-less) home found by wta's marker and its record, listed
    C2  a checkout or home placed inside after the announcement: PLAN-CHANGED, or the re-walk stops

    uv run --project wta pytest wta/tests -q -k 'nested or inside or guarantee or unreadable'
"""

from __future__ import annotations

import os
import stat
from pathlib import Path

import pytest

from wta import plan

from .gitworld import (W, act, announce, assert_refused, deleted_within_announced, g, ids, run,  # noqa: F401
                       scratch_env, wta_subprocess)


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path / "w")


@pytest.fixture()
def restore_modes():
    paths: list[Path] = []
    yield paths
    for p in paths:
        try:
            os.chmod(p, 0o755)
        except OSError:
            pass


def add(w: W, hid: str, path: Path, home: Path | None, store: Path | None = None) -> None:
    argv = ["add", "--store", str(store or w.store), "--url", str(w.remote), "--home-id", hid,
            "--path", str(path)] + (["--home", str(home)] if home is not None else [])
    doc = run(argv)
    assert doc["outcome"] == "ok", doc


def inside(ann: dict) -> list[dict]:
    """Every item the announcement lists inside the directories it deletes (MRC-56)."""
    return [i for d in ann["result"]["inside"] for i in d["items"]]


def named(ann: dict, path: Path, kind: str | None = None) -> dict:
    """The listed item at ``path`` (by file identity: the listing spells paths as it walked them)."""
    key = os.stat(path)
    for i in inside(ann):
        try:
            st = os.stat(i["path"])
        except OSError:
            continue
        if (st.st_dev, st.st_ino) == (key.st_dev, key.st_ino) and (kind is None or i["kind"] == kind):
            return i
    raise AssertionError(f"{path} is not listed: {[(i['kind'], i['path']) for i in inside(ann)]}")


def hook(monkeypatch: pytest.MonkeyPatch, fn) -> None:
    real = plan._before_step

    def before(index: int, step: dict) -> None:
        fn(step)
        real(index, step)

    monkeypatch.setattr(plan, "_before_step", before)


def verb_argv(verb: str, a: Path) -> list[str]:
    return {"close-out-home": ["close-out", "--home", str(a)],
            "close-out-worktree": ["close-out", "--worktree", str(a / "repo")],
            "remove": ["remove", "--checkout", str(a / "repo")],
            "release": ["release", "--checkout", str(a / "repo")]}[verb]


# ---------------------------------------------------------------------- E1 (and C2's layout)


def _e1(w: W) -> tuple[Path, Path, Path]:
    a = w.home("A")
    t = w.tmp / "stores" / "t.git"
    add(w, "A", a / "repo", a)
    sm = a / "repo" / ".skill-manager"
    for d in ("installed", "skills"):
        (sm / d).mkdir(parents=True)
    unit = sm / "skills" / "unit"
    add(w, "B", unit, w.home("B"), store=t)
    (unit / "work.txt").write_text("B's uncommitted work\n")
    return a, unit, t


@pytest.mark.parametrize("verb", ["close-out-worktree", "close-out-home", "remove", "release"])
def test_inside_e1_another_homes_checkout_in_the_worktrees_own_home_is_listed(w: W, verb: str) -> None:
    """R2G-E1: <wt>/.skill-manager was exempt and the walk stopped at every home layout, so home B's
    worktree at A/repo/.skill-manager/skills/unit was deleted unnamed. Now the own home is walked
    like anything else: the home and B's worktree (its home, branch, tip, untracked file) are
    listed, and on confirm they go as those named items."""
    a, unit, t = _e1(w)
    argv = verb_argv(verb, a)
    ann = announce(argv)
    assert named(ann, a / "repo" / ".skill-manager", "home")["found_by"] == ["layout"]
    item = named(ann, unit, "worktree")
    assert (item["registration"], item["home_id"], item["home_by"]) == ("here", "B", "record"), item
    assert item["branch"] == "refs/heads/home/B/main" and item["untracked"] == 1 and item["changes"] == 0, item
    assert any("home B (by record)" in n and "unit" in n for n in ann["result"]["notes"]), ann["result"]["notes"]
    assert "inside" in ann["result"]["text"] and str(unit.name) in ann["result"]["text"]
    done = act(argv, ann)
    assert done["outcome"] == "ok", done
    deleted_within_announced(ann, done)
    assert not unit.exists()
    assert "refs/heads/home/B/main" in w.refs(t), "B's branch lives in its store, untouched"


# ---------------------------------------------------------------------- E2


def _case_insensitive(p: Path) -> bool:
    return os.path.exists(str(p).swapcase()) or os.path.exists(str(p.parent / p.name.upper()))


def test_inside_e2_a_case_only_difference_is_the_same_directory(w: W) -> None:
    """R2G-E2: B registered via .../HOMES/A/sub/B/repo, A closed out via .../homes/A. Text compare
    said "not here", the path existed, so it was skipped as "a copy" and deleted unnamed. By file
    identity it is registered here, home B's, and listed."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    if not _case_insensitive(a):
        pytest.skip("case-sensitive file system: no case-only spelling of one directory")
    upper = w.tmp / "HOMES" / "A"
    t = w.tmp / "stores" / "t.git"
    add(w, "B", upper / "sub" / "B" / "repo", w.home("B"), store=t)
    (a / "sub" / "B" / "repo" / "work.txt").write_text("B's uncommitted work\n")
    from wta.store import same
    assert same(upper / "sub", a / "sub") and not str(upper).endswith(str(a.relative_to(w.tmp)))
    argv = ["close-out", "--home", str(a)]
    ann = announce(argv)
    item = named(ann, a / "sub" / "B" / "repo", "worktree")
    assert (item["registration"], item["home_id"], item["untracked"]) == ("here", "B", 1), item
    assert not any("a copy" in n for n in ann["result"]["notes"]), ann["result"]["notes"]
    done = act(argv, ann)
    assert done["outcome"] == "ok" and not a.exists(), done


def test_inside_identity_same_compares_by_inode(tmp_path: Path) -> None:
    from wta.store import ident, same
    d = tmp_path / "x" / "dir"
    d.mkdir(parents=True)
    (tmp_path / "link").symlink_to(d)
    assert same(d, tmp_path / "link") and ident(d) == ident(tmp_path / "x" / "." / "dir")
    assert not same(d, tmp_path / "x")
    assert same(tmp_path / "gone", tmp_path / "x" / ".." / "gone") and not same(d, tmp_path / "gone")


# ---------------------------------------------------------------------- E3


@pytest.mark.parametrize("verb", ["close-out-worktree", "remove", "release", "close-out-home"])
def test_inside_e3_a_store_inside_is_listed_with_the_worktrees_outside_that_use_it(w: W, verb: str) -> None:
    """R2G-E3: store T inside A/repo, home B's worktree of it at B/repo outside A. The worktree
    verbs deleted T unnamed (B's branch and commit gone); close-out --home refused. Now T is listed
    as a store with its refs and "home B's worktree at B/repo uses it and loses its store"."""
    a, b = w.home("A"), w.home("B")
    add(w, "A", a / "repo", a)
    t = a / "repo" / "vendor" / "t.git"
    add(w, "B", b / "repo", b, store=t)
    (b / "repo" / "work.txt").write_text("B's work\n")
    g(b / "repo", "add", "work.txt")
    g(b / "repo", "commit", "-qm", "B's commit")
    sha = g(b / "repo", "rev-parse", "HEAD")
    argv = verb_argv(verb, a)
    ann = announce(argv)
    item = named(ann, t, "store")
    assert item["refs"]["refs/heads/home/B/main"] == sha, item
    [user] = item["users"]
    assert (user["home_id"], user["branch"], user["tip"], user["state"]) == ("B", "refs/heads/home/B/main", sha,
                                                                            "present"), user
    assert any("home B's worktree at" in n and "loses its store" in n for n in ann["result"]["notes"])
    done = act(argv, ann)
    assert done["outcome"] == "ok", done
    assert not t.exists() and (b / "repo" / "work.txt").exists()


# ---------------------------------------------------------------------- E4


def test_inside_e4_a_killed_close_out_of_a_worktree_holding_its_home_reruns_to_completion(w: W) -> None:
    """R2G-E4: the exemption was keyed on A/repo/.skill-manager, not the leftover's, so every
    re-run refused WTA-HOME-NESTED forever. No exemption now: the leftover and the home inside it
    are listed, and the re-run finishes (G5)."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    for d in ("installed", "skills"):
        (a / "repo" / ".skill-manager" / d).mkdir(parents=True)
    argv = ["close-out", "--worktree", str(a / "repo")]
    ann = announce(argv)
    p = wta_subprocess([*argv, "--yes", "--plan", ann["result"]["plan"]], env={"WTA_TEST_KILL_AFTER_RENAME": "0"})
    assert p.returncode == -9, p.stdout + p.stderr
    [left] = [x for x in a.iterdir() if ".wta-deleting-" in x.name]
    again = announce(argv)
    assert named(again, left / ".skill-manager", "home")["found_by"] == ["layout"]
    done = act(argv, again)
    assert done["outcome"] == "ok", done
    assert not left.exists() and not (a / "repo").exists()
    assert not (w.store / "worktrees").is_dir() or not list((w.store / "worktrees").iterdir())


# ---------------------------------------------------------------------- E5


def test_inside_e5_rmtree_never_chmods_the_targets_parent(w: W) -> None:
    """R2G-E5: the leftover step removes a .<name>.wta-deleting-* in place; _rmtree's retry made
    os.path.dirname(<target>) writable -- home A, which its owner had made 0555."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    argv = ["close-out", "--worktree", str(a / "repo")]
    ann = announce(argv)
    p = wta_subprocess([*argv, "--yes", "--plan", ann["result"]["plan"]], env={"WTA_TEST_KILL_AFTER_RENAME": "0"})
    assert p.returncode == -9
    os.chmod(a, 0o555)
    try:
        again = announce(argv)
        act(argv, again)
        assert stat.S_IMODE(os.stat(a).st_mode) == 0o555
    finally:
        os.chmod(a, 0o755)


def test_inside_e5_rmtree_unit_keeps_the_parent_mode(tmp_path: Path) -> None:
    parent = tmp_path / "parent"
    target = parent / "t"
    (target / "ro").mkdir(parents=True)
    (target / "ro" / "f").write_text("x")
    os.chmod(target / "ro", 0o555)
    os.chmod(parent, 0o555)
    try:
        with pytest.raises(OSError):
            plan._rmtree(target)  # the target's own entry cannot go from a read-only parent
        assert stat.S_IMODE(os.stat(parent).st_mode) == 0o555
        assert not (target / "ro").exists()  # what was inside it (made writable) went
    finally:
        os.chmod(parent, 0o755)


# ---------------------------------------------------------------------- E6


def test_inside_e6_a_moved_worktree_on_a_reused_path_is_listed_as_moved(w: W) -> None:
    """R2G-E6: B moved its worktree into A and B's old path was reused by a plain directory. The
    "copy" rule checked only that the registered path existed and deleted B's real worktree
    unnamed. No copy rule now: it is listed, registered elsewhere (at B/repo), home B's."""
    a, b = w.home("A"), w.home("B")
    t = w.tmp / "stores" / "t.git"
    add(w, "A", a / "repo", a)
    add(w, "B", b / "repo", b, store=t)
    (b / "repo" / "work.txt").write_text("B's uncommitted work\n")
    (a / "sub").mkdir()
    os.rename(b / "repo", a / "sub" / "repo")
    (b / "repo").mkdir()
    (b / "repo" / "notes.txt").write_text("unrelated\n")
    argv = ["close-out", "--home", str(a)]
    ann = announce(argv)
    item = named(ann, a / "sub" / "repo", "worktree")
    assert (item["registration"], item["home_id"]) == ("elsewhere", "B"), item
    assert Path(item["registered_at"]).resolve() == (b / "repo").resolve(), item
    assert [x["path"] for x in ann["result"]["delete"]["worktrees"]] == [str((a / "repo").resolve())]
    done = act(argv, ann)
    assert done["outcome"] == "ok" and not a.exists(), done
    assert (b / "repo" / "notes.txt").read_text() == "unrelated\n"
    assert "refs/heads/home/B/main" in w.refs(t)


# ---------------------------------------------------------------------- E7


def test_inside_e7_another_homes_leftover_is_never_this_homes_registration(w: W) -> None:
    """R2G-E7: B's remove of its worktree at A/sub/repo was killed after the rename aside (its
    record's checkout already cleared). _aside_of claimed the leftover for A by location, and A's
    act deleted B's registration. Whose it is follows the store (record, else namespace): B's. It
    is listed inside A, not planned as A's."""
    a, b = w.home("A"), w.home("B")
    t = w.tmp / "stores" / "t.git"
    add(w, "A", a / "repo", a)
    add(w, "B", a / "sub" / "repo", b, store=t)
    argv_b = ["remove", "--checkout", str(a / "sub" / "repo")]
    ann_b = announce(argv_b)
    p = wta_subprocess([*argv_b, "--yes", "--plan", ann_b["result"]["plan"]], env={"WTA_TEST_KILL_AFTER_RENAME": "0"})
    assert p.returncode == -9
    argv = ["close-out", "--home", str(a)]
    ann = announce(argv)
    claimed = [x for x in ann["result"]["delete"]["worktrees"] if x["store"] == str(t.resolve())]
    assert claimed == [], claimed
    [left] = [i for i in inside(ann) if ".wta-deleting-" in i["path"] and i["kind"] == "worktree"]
    assert (left["home_id"], left["home_by"], left["registration"]) == ("B", "namespace", "elsewhere"), left
    done = act(argv, ann)
    assert done["outcome"] == "ok", done
    assert [d.name for d in (t / "worktrees").iterdir()], "B's registration is B's to finish, not A's"


# ---------------------------------------------------------------------- E8


def test_inside_e8_a_home_with_no_layout_is_found_by_its_marker_and_record(w: W) -> None:
    """R2G-E8: home B's directory A/sub/B (no installed/+skills/), its worktree and store outside A.
    Nothing led the walk to B's record, so close-out --home A deleted B's home unnamed. `wta add
    --home` now writes .wta-home.json in the home, whose stores lead to the record too."""
    a = w.home("A")
    b = a / "sub" / "B"
    t = w.tmp / "stores" / "t.git"
    add(w, "A", a / "repo", a)
    b.mkdir(parents=True)
    (b / "policy.toml").write_text("B's config, not in git\n")
    add(w, "B", w.tmp / "worktrees" / "B-repo", b, store=t)
    assert (b / ".wta-home.json").is_file()
    argv = ["close-out", "--home", str(a)]
    ann = announce(argv)
    item = named(ann, b, "home")
    assert item["home_ids"] == ["B"] and "marker" in item["found_by"], item
    assert any(x.startswith("record in ") for x in item["found_by"]), item
    done = act(argv, ann)
    assert done["outcome"] == "ok" and not b.exists(), done
    assert (w.tmp / "worktrees" / "B-repo" / ".git").is_file() and "refs/heads/home/B/main" in w.refs(t)


def test_inside_e8_a_record_alone_names_a_home(w: W) -> None:
    """A home with no marker and no layout (wta add --home before it existed) is still found by a
    record naming it, in any store the walk reaches."""
    a = w.home("A")
    b = a / "sub" / "B"
    add(w, "A", a / "repo", a)
    add(w, "B", b / "repo", b)  # same store as A: the walk reaches it through A's worktree
    (b / ".wta-home.json").unlink()
    ann = announce(["close-out", "--home", str(a)])
    item = named(ann, b, "home")
    assert item["home_ids"] == ["B"] and item["found_by"] == [f"record in {w.store.resolve()}"], item


# ---------------------------------------------------------------------- C2: the listing is the plan


def _project_worktree(w: W) -> Path:
    clone = w.tmp / "project"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    wt = w.tmp / "wt-T1"
    g(clone, "worktree", "add", "-q", str(wt), "-b", "feature/T1")
    for d in ("installed", "skills"):
        (wt / ".skill-manager" / d).mkdir(parents=True)
    return wt


def _place(w: W, wt: Path) -> tuple[Path, Path]:
    unit = wt / ".skill-manager" / "skills" / "other"
    add(w, "P", unit, w.home("P"), store=w.tmp / "stores" / "t.git")
    (unit / "work.txt").write_text("P's uncommitted work\n")
    child = wt / ".skill-manager" / "child"
    for d in ("installed", "skills"):
        (child / d).mkdir(parents=True)
    return unit, child


def test_inside_c2_what_appears_after_the_announcement_changes_the_plan(w: W) -> None:
    """R2G-C2: another repository's worktree with uncommitted work, and another home, placed under
    the worktree's own home after the plan, were both deleted with no refusal. The digest covers
    the listing: the confirm is WTA-PLAN-CHANGED, nothing deleted; the new announcement names both."""
    wt = _project_worktree(w)
    argv = ["close-out", "--worktree", str(wt)]
    ann = announce(argv)
    unit, child = _place(w, wt)
    doc = act(argv, ann)
    assert_refused(doc, "WTA-PLAN-CHANGED")
    assert (unit / "work.txt").exists() and wt.is_dir()
    again = announce(argv)
    assert named(again, unit, "worktree")["home_id"] == "P" and named(again, child, "home")
    done = act(argv, again)
    assert done["outcome"] == "ok" and not wt.exists(), done


@pytest.mark.parametrize("change", ["new-checkout", "commit", "new-home"])
def test_inside_c2_the_act_rewalks_and_stops_on_any_difference(w: W, monkeypatch: pytest.MonkeyPatch,
                                                              change: str) -> None:
    """Model ActRewalks: a change inside after the act's re-plan (between its digest check and the
    step) stops the act at that directory (WTA-STEP-FAILED); nothing in it is removed."""
    wt = _project_worktree(w)
    unit, _ = _place(w, wt)
    argv = ["close-out", "--worktree", str(wt)]
    ann = announce(argv)
    done: list[bool] = []

    def late(step: dict) -> None:
        if step["op"] == "worktree" and not done:
            done.append(True)
            if change == "new-checkout":
                add(w, "Q", wt / "late" / "repo", w.home("Q"), store=w.tmp / "stores" / "q.git")
            elif change == "commit":
                g(unit, "add", "work.txt")
                g(unit, "commit", "-qm", "P's commit")
            else:
                for d in ("installed", "skills"):
                    (wt / "late-home" / d).mkdir(parents=True)

    hook(monkeypatch, late)
    doc = act(argv, ann)
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-STEP-FAILED"], doc
    assert "not what was announced" in doc["cases"][0]["detail"], doc
    assert wt.is_dir() and (unit / "work.txt").exists()


def test_inside_the_digest_covers_the_state_of_each_listed_item(w: W) -> None:
    """A commit, or a new untracked file, in a listed worktree changes the plan."""
    a, unit, _ = _e1(w)
    argv = ["close-out", "--worktree", str(a / "repo")]
    ann = announce(argv)
    (unit / "more.txt").write_text("more\n")
    assert_refused(act(argv, ann), "WTA-PLAN-CHANGED")
    ann = announce(argv)
    g(unit, "add", "-A")
    g(unit, "commit", "-qm", "B")
    assert_refused(act(argv, ann), "WTA-PLAN-CHANGED")
    assert (unit / "more.txt").exists()


# ---------------------------------------------------------------------- unreadable: the only refusal


@pytest.mark.parametrize("verb", ["close-out-worktree", "close-out-home"])
def test_unreadable_inside_refuses_dir_unreadable(w: W, verb: str, restore_modes: list[Path]) -> None:
    a = w.home("A")
    add(w, "A", a / "repo", a)
    hidden = a / "repo" / "hidden"
    hidden.mkdir()
    (hidden / "f").write_text("x\n")
    os.chmod(hidden, 0)
    restore_modes.append(hidden)
    refs = w.refs()
    doc = run(verb_argv(verb, a))
    assert_refused(doc, "WTA-DIR-UNREADABLE")
    assert [c["subject"] for c in doc["cases"]] == [str(hidden.resolve())], doc
    assert w.refs() == refs and (a / "repo" / ".git").is_file()
    assert "WTA-HOME-NESTED" not in ids(doc)
