"""MRC-58: a listed repository's state is git's own view plus every commit that exists only here
(owner Q1 at step 2h; design announce-then-delete.md, step-2h amendment). Each step-2h engine
finding R2H-E1..E11 but E10 (results/epic-monorepo-cache/review/step-2h/repros/engine/) as a test
that fails on the epic base db312e60 and passes after, plus DEF-MRC56-001 (= E6) and DEF-MRC56-002.

    E1   a submodule's git directory: its commits on a branch not checked out are named
    E7   a per-worktree ref of the target, and older stash entries of a nested repository: named
    E2   a new file in an untracked directory, or a second edit to a modified file, is PLAN-CHANGED;
         a new IGNORED file is not looked at (the owner's rule): not named, not PLAN-CHANGED
    E3   the target worktree's own changes are in the digest
    E11  a `git status` that fails refuses like an unreadable directory
    E5   an unreadable directory inside a nested `.git` refuses before anything is deleted
    E8   a tree deeper than PATH_MAX refuses instead of an internal error
    E9   a repository whose work tree holds HEAD, objects/ and refs/ is a repository, not a store
    E6   the worktree verbs lock a store found inside the directory they remove (DEF-MRC56-001)
    E4   `wta add --home H` writes H's marker even when it creates H
    DEF-MRC56-002  removing a repository with linked worktrees lists them, never refuses

    uv run --project wta pytest wta/tests -q -k 'inside or only_here or guarantee'
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

from wta import plan

from .gitworld import (W, act, announce, assert_refused, deleted_within_announced, g, ids, run,  # noqa: F401
                       scratch_env, wta_subprocess)

ROOT = hasattr(os, "geteuid") and os.geteuid() == 0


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


def add(w: W, hid: str, path: Path, home: Path | None, store: Path | None = None) -> dict:
    argv = ["add", "--store", str(store or w.store), "--url", str(w.remote), "--home-id", hid,
            "--path", str(path)] + (["--home", str(home)] if home is not None else [])
    doc = run(argv)
    assert doc["outcome"] == "ok", doc
    return doc


def inside(ann: dict) -> list[dict]:
    return [i for d in ann["result"]["inside"] for i in d["items"]]


def item_at(ann: dict, path: Path, kind: str | None = None) -> dict:
    key = os.stat(path)
    for i in inside(ann):
        try:
            st = os.stat(i["path"])
        except OSError:
            continue
        if (st.st_dev, st.st_ino) == (key.st_dev, key.st_ino) and (kind is None or i["kind"] == kind):
            return i
    raise AssertionError(f"{path} is not listed: {[(i['kind'], i['path']) for i in inside(ann)]}")


def target(ann: dict, path: Path) -> dict:
    """The announced worktree (``delete.worktrees``) at ``path``."""
    for x in ann["result"]["delete"]["worktrees"]:
        if os.path.realpath(x["path"]) == os.path.realpath(path):
            return x
    raise AssertionError(f"{path} is not a deleted worktree: {ann['result']['delete']['worktrees']}")


def hook(monkeypatch: pytest.MonkeyPatch, fn) -> None:
    real = plan._before_step

    def before(index: int, step: dict) -> None:
        fn(step)
        real(index, step)

    monkeypatch.setattr(plan, "_before_step", before)


def clone(w: W, at: Path) -> Path:
    at.parent.mkdir(parents=True, exist_ok=True)
    g(w.tmp, "clone", "-q", str(w.remote), str(at))
    return at


def commit_file(repo: Path, name: str, text: str = "work\n") -> str:
    (repo / name).write_text(text)
    g(repo, "add", name)
    g(repo, "commit", "-qm", name)
    return g(repo, "rev-parse", "HEAD")


def submodule_source(w: W) -> Path:
    up = w.tmp / "subup"
    up.mkdir()
    g(up, "init", "-q", "-b", "main")
    commit_file(up, "s.txt", "s\n")
    return up


def add_submodule(w: W, parent: Path) -> tuple[Path, str, str]:
    """A submodule ``sub`` in ``parent`` holding a commit on a side branch that is not checked out
    (its HEAD is back on the recorded commit). Returns (submodule checkout, the commit, its git dir)."""
    up = submodule_source(w)
    g(parent, "-c", "protocol.file.allow=always", "submodule", "add", "-q", str(up), "sub")
    g(parent, "commit", "-qm", "add sub")
    sub = parent / "sub"
    g(sub, "switch", "-q", "-c", "feat")
    work = commit_file(sub, "w.txt")
    g(sub, "switch", "-q", "--detach", "HEAD~1")
    return sub, work, g(sub, "rev-parse", "--absolute-git-dir")


# ---------------------------------------------------------------------- E1: submodules


def test_only_here_e1_a_submodule_commit_in_the_target_worktree_is_named(w: W) -> None:
    """R2H-E1 (VARIANT=wt): the submodule's git dir is <store>/worktrees/<id>/modules/sub, removed
    with the worktree's admin dir. Its branch `feat` holds a commit that is nowhere else: the
    target worktree's own item names it (only_here), and only_here_from names that git dir."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    _sub, work, gd = add_submodule(w, a / "repo")
    argv = ["close-out", "--worktree", str(a / "repo")]
    ann = announce(argv)
    t = target(ann, a / "repo")
    assert work in t["only_here"], t
    assert t["only_here_count"] == len(t["only_here"]) >= 1
    assert os.path.realpath(gd) in [os.path.realpath(p) for p in t["only_here_from"]], t
    done = act(argv, ann)
    assert done["outcome"] == "ok" and not os.path.isdir(gd), done
    deleted_within_announced(ann, done)


def test_only_here_e1_a_submodule_commit_in_a_nested_repository_is_named(w: W) -> None:
    """R2H-E1 (VARIANT=nested): the submodule's git dir is <nested>/.git/modules/sub. The nested
    repository's item names the commit."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    n = clone(w, a / "repo" / "vendor" / "lib")
    _sub, work, _gd = add_submodule(w, n)
    ann = announce(["close-out", "--worktree", str(a / "repo")])
    item = item_at(ann, n, "repository")
    assert work in item["only_here"], item
    assert any(p.endswith("modules/sub") for p in item["only_here_from"]), item


# ---------------------------------------------------------------------- E7: per-worktree refs, stash history


def test_only_here_e7_a_per_worktree_ref_of_the_target_is_named(w: W) -> None:
    """R2H-E7 (MODE=wtref): refs/worktree/saved lives in the target's admin dir, which the act
    removes; the commit it holds is on no branch."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    r = a / "repo"
    x = commit_file(r, "w.txt")
    g(r, "update-ref", "refs/worktree/saved", x)
    g(r, "reset", "-q", "--hard", "HEAD~1")
    ann = announce(["close-out", "--worktree", str(r)])
    assert x in target(ann, r)["only_here"], target(ann, r)


def test_only_here_e7_older_stash_entries_of_a_nested_repository_are_named(w: W) -> None:
    """R2H-E7 (MODE=stash): stash@{1} lives only in logs/refs/stash."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    n = clone(w, a / "repo" / "vendor" / "lib")
    with open(n / "README.md", "a") as f:
        f.write("one\n")
    g(n, "stash", "-q")
    old = g(n, "rev-parse", "stash@{0}")
    with open(n / "README.md", "a") as f:
        f.write("two\n")
    g(n, "stash", "-q")
    ann = announce(["close-out", "--worktree", str(a / "repo")])
    item = item_at(ann, n, "repository")
    assert old in item["only_here"] and g(n, "rev-parse", "stash@{0}") in item["only_here"], item


def test_only_here_a_local_only_branch_is_named_and_a_pushed_commit_is_not(w: W) -> None:
    """The owner's "a branch that does not exist on the remote": a nested clone's branch `side`
    (not checked out) is named; the commits the remote has are not."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    n = clone(w, a / "repo" / "vendor" / "lib")
    g(n, "switch", "-q", "-c", "side")
    side = commit_file(n, "side.txt")
    g(n, "switch", "-q", "main")
    ann = announce(["close-out", "--worktree", str(a / "repo")])
    item = item_at(ann, n, "repository")
    assert item["only_here"] == [side] and item["only_here_count"] == 1, item
    assert g(n, "rev-parse", "origin/main") not in item["only_here"]
    assert "1 commit only here" in ann["result"]["text"], ann["result"]["text"]


def test_only_here_a_kept_branch_is_not_only_here_and_a_deleted_one_is(w: W) -> None:
    """The target worktree's commits on a branch the verb keeps (remove keeps the namespace) still
    exist after the act: not "only here". close-out --worktree deletes the branch: they are."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    c = commit_file(a / "repo", "work.txt")
    rm = announce(["remove", "--checkout", str(a / "repo")])
    assert target(rm, a / "repo")["only_here"] == [], target(rm, a / "repo")
    co = announce(["close-out", "--worktree", str(a / "repo")])
    assert target(co, a / "repo")["only_here"] == [c], target(co, a / "repo")


def test_only_here_a_long_list_is_bounded_with_its_count(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(plan, "ONLY_HERE_MAX", 2)
    a = w.home("A")
    add(w, "A", a / "repo", a)
    made = [commit_file(a / "repo", f"f{i}.txt") for i in range(4)]
    t = target(announce(["close-out", "--worktree", str(a / "repo")]), a / "repo")
    assert t["only_here_count"] == 4 and len(t["only_here"]) == 2 and set(t["only_here"]) <= set(made), t


def test_only_here_a_deleted_store_names_its_reflog_only_commits(w: W) -> None:
    """A store the plan deletes whole (release of its last home): a commit only its reflog holds."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    lost = commit_file(a / "repo", "work.txt")
    g(a / "repo", "reset", "-q", "--hard", "HEAD~1")
    ann = announce(["release", "--checkout", str(a / "repo")])
    st = [s for s in ann["result"]["store_states"] if os.path.realpath(s["store"]) == os.path.realpath(w.store)]
    assert st and lost in st[0]["only_here"], ann["result"]["store_states"]


# ---------------------------------------------------------------------- E2: git's view of changes


def _e2(w: W) -> tuple[Path, Path, list[str]]:
    a = w.home("A")
    add(w, "A", a / "repo", a)
    n = clone(w, a / "repo" / "vendor" / "lib")
    (n / "notes").mkdir()
    (n / "notes" / "one.md").write_text("draft1\n")
    (n / ".git" / "info" / "exclude").write_text("*.local\n")
    with open(n / "README.md", "a") as f:
        f.write("edit1\n")
    return a, n, ["close-out", "--worktree", str(a / "repo")]


@pytest.mark.parametrize("mode", ["untrackeddir", "reedit"])
def test_only_here_e2_a_change_git_reports_after_the_announcement_is_plan_changed(w: W, mode: str) -> None:
    """R2H-E2: status ran with -unormal (a new file in an untracked directory kept the one line
    `? notes/`) and carried no content (a second edit to a modified file kept its line). Now the
    state is porcelain v2 with -uall plus a hash of `git diff HEAD`."""
    _a, n, argv = _e2(w)
    ann = announce(argv)
    if mode == "untrackeddir":
        (n / "notes" / "two.md").write_text("hours of work\n")
    else:
        with open(n / "README.md", "a") as f:
            f.write("hours of work\n")
    assert_refused(act(argv, ann), "WTA-PLAN-CHANGED")
    assert n.is_dir()


def test_only_here_e2_an_ignored_file_is_not_looked_at_by_the_owners_rule(w: W) -> None:
    """R2H-E2 (MODE=ignored) is NOT a change under the owner's rule (step-2h Q1): files git ignores
    are not named and a change to them is not PLAN-CHANGED. The warning says so. This asserts the
    documented behaviour: the confirm deletes the ignored file with its repository."""
    _a, n, argv = _e2(w)
    ann = announce(argv)
    assert "ignores" in ann["result"]["warning"], ann["result"]["warning"]
    (n / "creds.local").write_text("SECRET=hours of work\n")
    again = announce(argv)
    assert again["result"]["plan"] == ann["result"]["plan"], "an ignored file does not change the plan"
    assert "creds.local" not in json.dumps(again["result"]["inside"])
    done = act(argv, ann)
    assert done["outcome"] == "ok" and not n.exists(), done


def test_only_here_the_state_counts_each_untracked_file(w: W) -> None:
    _a, n, argv = _e2(w)
    (n / "notes" / "two.md").write_text("x\n")
    item = item_at(announce(argv), n, "repository")
    assert item["untracked"] == 2 and item["changes"] == 1 and item["diff"], item


# ---------------------------------------------------------------------- E3: the target's own state


def test_only_here_e3_a_change_in_the_target_worktree_itself_is_plan_changed(w: W) -> None:
    """R2H-E3: the target worktree's own uncommitted state was information only, outside the
    digest; a nested repository's was inside. Now both are."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    clone(w, a / "repo" / "vendor" / "lib")
    argv = ["close-out", "--worktree", str(a / "repo")]
    ann = announce(argv)
    t = target(ann, a / "repo")
    assert (t["changes"], t["untracked"]) == (0, 1) and t["status"] and t["diff"], t
    (a / "repo" / "new.md").write_text("work\n")
    assert_refused(act(argv, ann), "WTA-PLAN-CHANGED")
    assert (a / "repo" / "new.md").exists()


@pytest.mark.parametrize("change", ["untracked", "reedit", "wtref"])
def test_only_here_e3_the_act_stops_when_the_target_changes_before_its_step(w: W, monkeypatch: pytest.MonkeyPatch,
                                                                           change: str) -> None:
    """After the digest check and before the worktree's step (after its branch step): the
    worktree's own changes, and a new commit only there, stop the act at that worktree."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    r = a / "repo"
    with open(r / "README.md", "a") as f:
        f.write("edit\n")
    argv = ["close-out", "--worktree", str(r)]
    ann = announce(argv)
    done: list[bool] = []

    def late(step: dict) -> None:
        if step["op"] == "worktree" and not done:
            done.append(True)
            if change == "untracked":
                (r / "late.md").write_text("late\n")
            elif change == "reedit":
                with open(r / "README.md", "a") as f:
                    f.write("late\n")
            else:
                tree = g(r, "write-tree")
                c = g(r, "commit-tree", tree, "-p", g(w.store, "rev-parse", "refs/remotes/origin/main"), "-m", "late")
                g(r, "update-ref", "refs/worktree/late", c)

    hook(monkeypatch, late)
    doc = act(argv, ann)
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-STEP-FAILED"], doc
    assert "not what was announced" in doc["cases"][0]["detail"], doc
    assert r.is_dir() and (r / ".git").is_file()


def test_only_here_a_store_step_stops_on_a_new_commit_only_in_its_worktree(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """release of the last home deletes the whole store BEFORE the worktree: a per-worktree ref
    made in between would go with the store's admin dir. The store step compares what is only
    here and keeps the store."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    r = a / "repo"
    argv = ["release", "--checkout", str(r)]
    ann = announce(argv)
    made: list[str] = []

    def late(step: dict) -> None:
        if step["op"] == "store" and not made:
            tree = g(r, "write-tree")
            made.append(g(r, "commit-tree", tree, "-p", "HEAD", "-m", "late"))
            g(r, "update-ref", "refs/worktree/late", made[0])

    hook(monkeypatch, late)
    doc = act(argv, ann)
    assert w.store.is_dir() and g(r, "rev-parse", "refs/worktree/late") == made[0], doc
    assert "WTA-BRANCH-KEPT" in ids(doc) or doc["outcome"] == "error", doc


# ---------------------------------------------------------------------- E11, E5, E8: refusals


@pytest.mark.skipif(ROOT, reason="root reads a mode-000 file")
def test_only_here_e11_a_git_status_that_fails_refuses(w: W, restore_modes: list[Path]) -> None:
    """R2H-E11: a nested repository whose index cannot be read gave a constant state ("git exited
    128") and the verb went ahead. Now it refuses like an unreadable directory."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    n = clone(w, a / "repo" / "vendor" / "lib")
    os.chmod(n / ".git" / "index", 0)
    restore_modes.append(n / ".git" / "index")
    doc = run(["close-out", "--worktree", str(a / "repo")])
    assert_refused(doc, "WTA-DIR-UNREADABLE")
    assert any("git" in c["detail"] for c in doc["cases"]), doc
    assert n.is_dir()


@pytest.mark.skipif(ROOT, reason="root reads a mode-000 directory")
@pytest.mark.parametrize("where", ["nested-git", "bare-store"])
def test_only_here_e5_an_unreadable_directory_inside_a_git_dir_refuses(w: W, where: str,
                                                                       restore_modes: list[Path]) -> None:
    """R2H-E5: the walk never looked inside `.git` or a bare repository, so a 000 directory there
    was found only by the removal, which stopped part way and could never finish."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    if where == "nested-git":
        x = clone(w, a / "repo" / "vendor" / "lib") / ".git" / "objects" / "locked"
    else:
        t = a / "repo" / "vendor" / "t.git"
        g(w.tmp, "clone", "-q", "--bare", str(w.remote), str(t))
        x = t / "objects" / "locked"
    (x / "d").mkdir(parents=True)
    (x / "d" / "f").write_text("x\n")
    os.chmod(x, 0)
    restore_modes.append(x)
    argv = ["close-out", "--worktree", str(a / "repo")]
    doc = run(argv)
    assert_refused(doc, "WTA-DIR-UNREADABLE")
    assert str(x.resolve()) in [c["subject"] for c in doc["cases"]], doc
    assert (a / "repo" / ".git").is_file() and not list(a.glob(".repo.wta-deleting-*"))


def test_only_here_e8_a_tree_deeper_than_path_max_refuses(w: W, tmp_path: Path) -> None:
    """R2H-E8: ENAMETOOLONG escaped the walk as `internal: OSError`. Now it refuses."""
    h = w.tmp / "homes" / "D"
    h.mkdir(parents=True)
    limit = os.pathconf(str(h), "PC_PATH_MAX")
    depth = limit // 7 + 40
    fd = os.open(h, os.O_RDONLY)
    try:
        for i in range(depth):
            os.mkdir(f"d{i:05d}", dir_fd=fd)
            nfd = os.open(f"d{i:05d}", os.O_RDONLY, dir_fd=fd)
            os.close(fd)
            fd = nfd
    finally:
        os.close(fd)
    doc = run(["close-out", "--home", str(h)])
    assert_refused(doc, "WTA-DIR-UNREADABLE")
    assert "internal" not in json.dumps(doc["cases"]), doc
    assert h.is_dir()


# ---------------------------------------------------------------------- E9: .git before "bare"


def test_only_here_e9_a_repository_shaped_like_a_store_is_a_repository(w: W) -> None:
    """R2H-E9: `_is_bare` was tested before `.git`, so a clone whose top holds HEAD, objects/ and
    refs/ was listed as an empty store and its uncommitted change went unnamed."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    f = clone(w, a / "repo" / "vendor" / "fx")
    (f / "objects").mkdir()
    (f / "refs").mkdir()
    (f / "HEAD").write_text("not a git file\n")
    with open(f / "README.md", "a") as fh:
        fh.write("uncommitted work\n")
    item = item_at(announce(["close-out", "--worktree", str(a / "repo")]), f)
    assert (item["kind"], item["changes"]) == ("repository", 1), item


# ---------------------------------------------------------------------- E6 = DEF-MRC56-001: locks


def test_only_here_e6_a_store_inside_the_worktree_is_locked_through_the_act(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """R2H-E6: close-out --worktree locked only the target's store; an add into a store T inside
    the worktree, between the re-walk and the rename, succeeded and lost its store unnamed. T is
    now locked like close-out --home locks its inside stores: the add is WTA-STORE-BUSY."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    t = a / "repo" / "vendor" / "t.git"
    add(w, "B", w.home("B") / "repo", None, store=t)
    argv = ["close-out", "--worktree", str(a / "repo")]
    ann = announce(argv)
    answers: list[dict] = []
    real = plan._Act.rewalk

    def rewalk(self, p: Path) -> None:
        real(self, p)
        if not answers:
            p2 = wta_subprocess(["add", "--store", str(t), "--home-id", "C", "--path", str(w.home("C") / "repo")])
            answers.append(json.loads(p2.stdout))

    monkeypatch.setattr(plan._Act, "rewalk", rewalk)
    done = act(argv, ann)
    assert done["outcome"] == "ok", done
    assert answers and "WTA-STORE-BUSY" in [c["id"] for c in answers[0]["cases"]], answers
    assert not (w.home("C") / "repo").exists()


# ---------------------------------------------------------------------- E4: the marker


def test_only_here_e4_add_writes_the_marker_of_a_home_it_creates(w: W) -> None:
    """R2H-E4: `wta add --home B` skipped the marker when B did not exist yet; B, made later, was
    then found by nothing (its record sits in a store the walk does not reach)."""
    a = w.home("A")
    add(w, "A", a / "repo", a)
    b = a / "sub" / "B"
    add(w, "B", w.tmp / "elsewhere" / "B-repo", b, store=w.tmp / "stores" / "s2.git")
    assert (b / ".wta-home.json").is_file()
    (b / "settings.json").write_text("B's settings\n")
    item = item_at(announce(["close-out", "--home", str(a)]), b, "home")
    assert "marker" in item["found_by"] and item["home_ids"] == ["B"], item


# ---------------------------------------------------------------------- DEF-MRC56-002: one level up


def test_only_here_def_mrc56_002_removing_a_repository_lists_its_linked_worktrees(w: W) -> None:
    """DEF-MRC56-002 (owner Q1 at step 2h): `remove --checkout C` of a repository's main worktree
    refused WTA-STORE-HAS-DEPENDENTS while one level down a store's users are listed. Now the
    repository is announced with each worktree that uses it ("loses its store"), and goes on
    confirm; the linked worktree's directory stays."""
    c = clone(w, w.tmp / "C")
    x = w.tmp / "X"
    g(c, "worktree", "add", "-q", str(x))
    argv = ["remove", "--checkout", str(c)]
    ann = announce(argv)
    st = ann["result"]["store_states"]
    assert len(st) == 1 and [os.path.realpath(u["path"]) for u in st[0]["users"]] == [os.path.realpath(x)], st
    assert "loses its store" in ann["result"]["text"]
    done = act(argv, ann)
    assert done["outcome"] == "ok" and not c.exists() and x.is_dir(), done
