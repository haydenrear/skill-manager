"""MRC-30: the engine's verbs on real git, one behaviour per test, every outcome a catalog case.

Everything runs in pytest's tmp_path with HOME and GIT_CONFIG_GLOBAL pointed there; no real
home, no real store. Each test builds an upstream with two published commits, then drives
``wta`` in-process (wta.cli.as_json, the same code path as the console script).
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
from pathlib import Path

import pytest

from wta.cases import CaseClass, WtaCase
from wta.cli import as_json, main


@pytest.fixture(autouse=True)
def scratch_env(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    home = tmp_path / "fakehome"
    home.mkdir()
    cfg = tmp_path / "gitconfig"
    cfg.write_text("[user]\n\temail = wta@example.invalid\n\tname = wta-test\n[init]\n\tdefaultBranch = main\n"
                   "[advice]\n\tdetachedHead = false\n[protocol \"file\"]\n\tallow = always\n")
    monkeypatch.setenv("HOME", str(home))
    monkeypatch.setenv("GIT_CONFIG_GLOBAL", str(cfg))
    monkeypatch.setenv("GIT_CONFIG_NOSYSTEM", "1")
    for var in ("GIT_DIR", "GIT_WORK_TREE"):
        monkeypatch.delenv(var, raising=False)


def g(cwd: Path, *args: str, check: bool = True) -> str:
    p = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True)
    if check and p.returncode != 0:
        raise AssertionError(f"git {args} in {cwd}: {p.stderr}")
    return p.stdout.strip()


class W:
    """A world: an upstream, a store root, and homes under tmp."""

    def __init__(self, tmp: Path) -> None:
        self.tmp = tmp
        up = tmp / "upstream"
        up.mkdir()
        g(up, "init", "-q", "-b", "main")
        (up / "README.md").write_text("# repo\n")
        (up / ".gitignore").write_text("*.cache\n")
        g(up, "add", "-A")
        g(up, "commit", "-q", "-m", "A")
        (up / "README.md").write_text("# repo\nB\n")
        g(up, "commit", "-q", "-am", "B")
        self.remote = tmp / "remote.git"
        g(tmp, "clone", "-q", "--bare", str(up), str(self.remote))
        self.store = tmp / "stores" / "repo.git"

    def home(self, hid: str) -> Path:
        return self.tmp / "homes" / hid

    def checkout(self, hid: str) -> Path:
        return self.home(hid) / "repos" / "repo"

    def add(self, hid: str, **kw) -> dict:
        argv = ["add", "--store", str(self.store), "--url", str(self.remote), "--home-id", hid,
                "--path", str(self.checkout(hid)), "--home", str(self.home(hid))]
        for k, v in kw.items():
            argv += [f"--{k.replace('_', '-')}", v]
        return run(argv)

    def commit(self, hid: str, name: str = "work.txt") -> str:
        c = self.checkout(hid)
        (c / name).write_text(name + "\n")
        g(c, "add", name)
        g(c, "commit", "-q", "-m", name)
        return g(c, "rev-parse", "HEAD")


#: the catalog operation (cases.yaml `operations:`) each verb performs
OPERATION = {"list": "show", "manifest": "show", "add": "add", "remove": "remove", "release": "release",
             "prune": "prune", "move-detect": "move", "close-out": "close-out", "adopt": "adopt",
             "trash": "trash", "journal": "journal"}
EMITTED: set[tuple[str, str]] = set()


def run(argv: list[str]) -> dict:
    doc = as_json(argv)
    for case in doc["cases"]:
        member = WtaCase.by_id(case["id"])  # every outcome names a catalog case
        assert case["remedy"], case
        assert not case["detail"].startswith("internal:"), case  # no engine fault in any test
        if doc["verb"] in OPERATION:
            # The catalog says which operations meet each case; the engine must agree.
            assert OPERATION[doc["verb"]] in member.operations, (doc["verb"], case["id"], member.operations)
            EMITTED.add((doc["verb"], case["id"]))
    return doc


def ids(doc: dict) -> list[str]:
    return [c["id"] for c in doc["cases"]]


def assert_refused(doc: dict, case: str) -> None:
    assert doc["outcome"] == "refused", doc
    assert doc["exit_code"] == CaseClass.REFUSAL.exit_code
    assert case in ids(doc), doc


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


# ---------------------------------------------------------------------- add / list


def test_add_creates_the_store_and_a_worktree_on_the_home_branch(w: W) -> None:
    doc = w.add("h1")
    assert doc["outcome"] == "ok", doc
    assert doc["result"]["created_store"] is True
    assert doc["result"]["branch"] == "refs/heads/home/h1/main"
    assert g(w.checkout("h1"), "symbolic-ref", "HEAD") == "refs/heads/home/h1/main"  # never detached
    assert (w.store / "wta" / "store.json").is_file()
    lst = run(["list", "--store", str(w.store)])
    assert lst["outcome"] == "ok"
    [wt] = lst["result"]["worktrees"]
    assert wt["home_id"] == "h1" and wt["state"] == "here" and wt["head"]["branch"] == "refs/heads/home/h1/main"
    assert lst["result"]["namespaces"] == ["h1"]


def test_add_twice_for_one_home_refuses_branch_checked_out(w: W) -> None:
    w.add("h1")
    doc = run(["add", "--store", str(w.store), "--home-id", "h1", "--path", str(w.tmp / "elsewhere")])
    assert_refused(doc, "WTA-WT-BRANCH-CHECKED-OUT")


def test_add_two_homes_share_one_store(w: W) -> None:
    w.add("h1")
    doc = w.add("h2")
    assert doc["result"]["created_store"] is False
    regs = run(["list", "--store", str(w.store)])["result"]["worktrees"]
    assert sorted(r["home_id"] for r in regs) == ["h1", "h2"]


def test_add_keeps_an_occupied_path_aside(w: W) -> None:
    c = w.checkout("h1")
    c.mkdir(parents=True)
    (c / "mine.txt").write_text("operator\n")
    doc = w.add("h1")
    assert doc["outcome"] == "ok" and "WTA-CHECKOUT-PATH-OCCUPIED" in ids(doc)
    kept = [p for p in c.parent.iterdir() if p.name.startswith("repo.kept-")]
    assert len(kept) == 1 and (kept[0] / "mine.txt").read_text() == "operator\n"


def test_usage_errors_are_a_case(w: W) -> None:
    assert_refused(run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "a/b",
                        "--path", str(w.tmp / "x")]), "WTA-USAGE-INVALID")
    assert_refused(run(["remove"]), "WTA-USAGE-INVALID")
    assert_refused(run(["frobnicate"]), "WTA-USAGE-INVALID")


def test_console_script_prints_json_and_exits_with_the_class_code(w: W, capsys) -> None:
    code = main(["list", "--store", str(w.tmp / "nope")])
    out = json.loads(capsys.readouterr().out)
    assert code == 20 and out["cases"][0]["id"] == "WTA-NOT-INSTALLED"


# ---------------------------------------------------------------------- remove


def test_remove_clean_keeps_the_namespace(w: W) -> None:
    w.add("h1")
    w.commit("h1")
    g(w.checkout("h1"), "push", "-q", "origin", "home/h1/main:refs/heads/h1-work")
    g(w.checkout("h1"), "fetch", "-q", "origin")
    doc = run(["remove", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok", doc
    assert not w.checkout("h1").exists()
    assert g(w.store, "rev-parse", "refs/heads/home/h1/main")  # the namespace stays


def test_remove_keeps_unpushed_branch_work_on_the_branch(w: W) -> None:
    """Removing the checkout alone loses nothing: the home's branch still names the commit."""
    w.add("h1")
    sha = w.commit("h1")
    doc = run(["remove", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok", doc
    assert g(w.store, "rev-parse", "refs/heads/home/h1/main") == sha


@pytest.mark.parametrize("what,case", [
    ("edit", "WTA-WORK-UNCOMMITTED"),
    ("stage", "WTA-WORK-UNCOMMITTED"),
    ("untracked", "WTA-WORK-UNTRACKED-FILE"),
    ("ignored", "WTA-WORK-IGNORED-FILE"),
    ("nested", "WTA-WORK-NESTED-REPO"),
    ("skip-worktree", "WTA-WORK-HIDDEN-BY-INDEX-FLAG"),
    ("merge", "WTA-GIT-OP-IN-PROGRESS"),
])
def test_remove_refuses_working_tree_custody(w: W, what: str, case: str) -> None:
    w.add("h1")
    c = w.checkout("h1")
    if what == "edit":
        (c / "README.md").write_text("changed\n")
    elif what == "stage":
        (c / "new.txt").write_text("x\n")
        g(c, "add", "new.txt")
    elif what == "untracked":
        (c / "notes.md").write_text("mine\n")
    elif what == "ignored":
        (c / "build.cache").write_text("mine\n")
    elif what == "nested":
        (c / "inner").mkdir()
        g(c / "inner", "init", "-q")
    elif what == "skip-worktree":
        g(c, "update-index", "--skip-worktree", "README.md")
        (c / "README.md").write_text("hidden change\n")
    elif what == "merge":
        gd = Path(g(c, "rev-parse", "--path-format=absolute", "--git-dir"))
        (gd / "MERGE_HEAD").write_text(g(c, "rev-parse", "HEAD") + "\n")
    doc = run(["remove", "--checkout", str(c)])
    assert_refused(doc, case)
    assert c.is_dir()


def test_ignored_files_a_manifest_proves_regenerable_do_not_refuse(w: W) -> None:
    w.add("h1")
    c = w.checkout("h1")
    (c / "build.cache").write_text("generated\n")
    m = w.tmp / "m.json"
    assert run(["manifest", "--root", str(c), "--out", str(m)])["outcome"] == "ok"
    doc = run(["remove", "--checkout", str(c), "--manifest", str(m)])
    assert doc["outcome"] == "ok", doc


def test_remove_refuses_a_detached_head_with_its_own_commits(w: W) -> None:
    w.add("h1")
    c = w.checkout("h1")
    g(c, "switch", "-q", "--detach")
    w.commit("h1")
    assert_refused(run(["remove", "--checkout", str(c)]), "WTA-WORK-DETACHED-COMMITS")


def test_remove_refuses_a_commit_held_only_by_the_worktrees_head_reflog(w: W) -> None:
    w.add("h1")
    c = w.checkout("h1")
    g(c, "switch", "-q", "--detach")
    w.commit("h1")
    g(c, "switch", "-q", "home/h1/main")
    assert_refused(run(["remove", "--checkout", str(c)]), "WTA-WORK-REFLOG-ONLY")


def test_a_stash_is_store_wide_so_removing_a_worktree_keeps_it(w: W) -> None:
    """git keeps one refs/stash per repository: a stash made in h1's worktree is the store's."""
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    (c / "README.md").write_text("stashed\n")
    g(c, "stash", "-q")
    assert run(["remove", "--checkout", str(c)])["outcome"] == "ok"
    assert g(w.checkout("h2"), "stash", "list")  # still there, seen from h2


def test_remove_refuses_a_locked_worktree(w: W) -> None:
    w.add("h1")
    g(w.store, "worktree", "lock", "--reason", "on a usb disk", str(w.checkout("h1")))
    assert_refused(run(["remove", "--checkout", str(w.checkout("h1"))]), "WTA-WT-LOCKED")


def test_remove_refuses_when_another_writer_holds_a_lock(w: W) -> None:
    w.add("h1")
    gd = Path(g(w.checkout("h1"), "rev-parse", "--path-format=absolute", "--git-dir"))
    (gd / "index.lock").write_text("")
    doc = run(["remove", "--checkout", str(w.checkout("h1"))])
    assert "WTA-STORE-BUSY" in ids(doc) and doc["exit_code"] == CaseClass.ERROR.exit_code


def test_remove_of_an_orphaned_checkout_refuses(w: W) -> None:
    w.add("h1")
    gd = Path(g(w.checkout("h1"), "rev-parse", "--path-format=absolute", "--git-dir"))
    shutil.rmtree(gd)
    assert_refused(run(["remove", "--checkout", str(w.checkout("h1"))]), "WTA-WT-ORPHANED")
    assert (w.checkout("h1") / "README.md").exists()


def test_remove_of_a_main_worktree_with_linked_worktrees_refuses_store_has_dependents(w: W) -> None:
    clone = w.tmp / "clone"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "worktree", "add", "-q", "--detach", str(w.tmp / "linked"))
    assert_refused(run(["remove", "--checkout", str(clone)]), "WTA-STORE-HAS-DEPENDENTS")


def test_remove_of_a_private_clone_judges_every_ref(w: W) -> None:
    clone = w.tmp / "clone"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "switch", "-q", "-c", "fix")
    (clone / "f.txt").write_text("f\n")
    g(clone, "add", "f.txt")
    g(clone, "commit", "-q", "-m", "fix")
    g(clone, "switch", "-q", "main")
    assert_refused(run(["remove", "--checkout", str(clone)]), "WTA-WORK-UNPUSHED-BRANCH")
    g(clone, "push", "-q", "origin", "fix")
    g(clone, "fetch", "-q")
    doc = run(["remove", "--checkout", str(clone)])
    assert doc["outcome"] == "ok", doc
    assert not clone.exists()


# ---------------------------------------------------------------------- moved and missing worktrees


def test_a_missing_worktree_is_not_guessed_moved_or_deleted(w: W) -> None:
    w.add("h1")
    moved = w.tmp / "moved-h1"
    os.rename(w.home("h1"), moved)
    doc = run(["remove", "--store", str(w.store), "--home-id", "h1"])
    assert_refused(doc, "WTA-WT-MISSING")
    # Addressed from where it now is, the directory points back: that is a move.
    assert_refused(run(["release", "--checkout", str(moved / "repos" / "repo")]), "WTA-WT-MOVED")
    assert run(["prune", "--store", str(w.store)])["outcome"] == "refused"
    det = run(["move-detect", "--store", str(w.store), "--search", str(w.tmp)])
    [e] = det["result"]["registrations"]
    assert e["state"] == "moved" and e["case"] == "WTA-WT-MOVED"
    rep = run(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert rep["result"]["registrations"][0]["repaired"] is True
    lst = run(["list", "--store", str(w.store)])["result"]
    assert lst["worktrees"][0]["state"] == "here"
    assert lst["records"][0]["checkout"].endswith("moved-h1/repos/repo")
    assert run(["remove", "--store", str(w.store), "--home-id", "h1"])["outcome"] == "ok"


def test_prune_names_only_what_the_operator_says_is_gone_and_still_judges_it(w: W) -> None:
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    g(c, "switch", "-q", "--detach")
    sha = w.commit("h1")
    shutil.rmtree(w.home("h1"))
    shutil.rmtree(w.home("h2"))
    # nothing named gone: refuse, naming both
    doc = run(["prune", "--store", str(w.store)])
    assert_refused(doc, "WTA-WT-MISSING")
    assert len([c for c in doc["cases"] if c["id"] == "WTA-WT-MISSING"]) == 2
    # h1 named gone: its detached HEAD is the only name of a commit
    assert_refused(run(["prune", "--store", str(w.store), "--gone", str(c)]), "WTA-WORK-DETACHED-COMMITS")
    g(w.store, "branch", "rescue", sha)
    doc = run(["prune", "--store", str(w.store), "--gone", str(c)])
    assert doc["outcome"] == "ok", doc
    assert "WTA-PRUNE-SIBLING-KEPT" in ids(doc)  # h2 left in place
    regs = run(["list", "--store", str(w.store)])["result"]["worktrees"]
    assert [r["home_id"] for r in regs] == ["h2"]


def test_removing_one_home_never_prunes_a_moved_sibling(w: W) -> None:
    """MAN3-2: a sibling's remove must leave a moved worktree's registration and HEAD alone."""
    w.add("h1")
    w.add("h2")
    c2 = w.checkout("h2")
    g(c2, "switch", "-q", "--detach")
    sha = w.commit("h2")
    os.rename(w.home("h2"), w.tmp / "h2-moved")
    doc = run(["remove", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok" and "WTA-PRUNE-SIBLING-KEPT" in ids(doc)
    regs = run(["list", "--store", str(w.store)])["result"]["worktrees"]
    assert any(r["head"].get("detached") == sha for r in regs)


def test_release_of_the_last_present_home_keeps_the_store_while_a_registration_is_missing(w: W) -> None:
    w.add("h1")
    w.add("h2")
    shutil.rmtree(w.home("h2"))
    w.commit("h1")
    g(w.checkout("h1"), "push", "-q", "origin", "home/h1/main:refs/heads/x")
    g(w.store, "fetch", "-q", "origin")
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok", doc
    assert doc["result"]["store_removed"] is False and w.store.is_dir()


# ---------------------------------------------------------------------- release


def test_release_refuses_unpushed_work_on_the_home_branch(w: W) -> None:
    w.add("h1")
    w.commit("h1")
    assert_refused(run(["release", "--checkout", str(w.checkout("h1"))]), "WTA-WORK-UNPUSHED-BRANCH")
    assert w.checkout("h1").is_dir()


def test_release_of_the_last_home_removes_the_store_once_nothing_is_unique(w: W) -> None:
    w.add("h1")
    w.commit("h1")
    g(w.checkout("h1"), "push", "-q", "origin", "home/h1/main:refs/heads/h1")
    g(w.store, "fetch", "-q", "origin")
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok", doc
    assert doc["result"]["store_removed"] is True and not w.store.exists()


def test_release_keeps_the_store_another_home_uses(w: W) -> None:
    w.add("h1")
    w.add("h2")
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "ok" and doc["result"]["store_removed"] is False
    assert run(["list", "--store", str(w.store)])["result"]["namespaces"] == ["h2"]


def test_release_of_the_last_home_refuses_a_store_wide_stash(w: W) -> None:
    w.add("h1")
    c = w.checkout("h1")
    (c / "README.md").write_text("stashed\n")
    g(c, "stash", "-q")
    assert_refused(run(["release", "--checkout", str(c)]), "WTA-WORK-STASH")


def test_release_refuses_a_branch_commit_held_only_by_its_reflog(w: W) -> None:
    """MAN3-6: a commit a non-HEAD branch's reflog holds is custody too."""
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    g(c, "switch", "-q", "-c", "home/h1/side")
    w.commit("h1", "side.txt")
    g(c, "switch", "-q", "home/h1/main")
    g(w.store, "update-ref", "-m", "reset", "refs/heads/home/h1/side", "refs/heads/home/h1/side~1")
    g(c, "reflog", "expire", "--expire=now", "--expire-unreachable=now", "HEAD")  # only side's reflog holds it
    doc = run(["release", "--checkout", str(c)])
    assert_refused(doc, "WTA-WORK-REFLOG-ONLY")


@pytest.mark.parametrize("mode", ["chmod", "garbage"])
def test_release_refuses_a_namespace_ref_it_cannot_read(w: W, mode: str) -> None:
    """MAN3-1: a ref git skips is named, never read as nothing."""
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    g(c, "branch", "home/h1/side")
    loose = w.store / "refs" / "heads" / "home" / "h1" / "side"
    assert loose.exists()
    if mode == "chmod":
        loose.chmod(0)
    else:
        loose.write_text("not-a-sha\n")
    try:
        doc = run(["release", "--checkout", str(c)])
        assert_refused(doc, "WTA-REF-UNREADABLE")
        assert "WTA-GIT-QUERY-FAILED" not in ids(doc)
        # remove does not drop the ref, so it does not depend on reading it
        assert run(["remove", "--checkout", str(c)])["outcome"] == "ok"
    finally:
        loose.chmod(0o644)


def test_a_record_the_engine_cannot_read_is_never_absent(w: W) -> None:
    """MAN3-3: an unparsable record refuses; it never reads as 'not installed'."""
    w.add("h1")
    rec = w.store / "wta" / "homes" / "h1.json"
    rec.write_bytes(rec.read_bytes()[:20])
    assert_refused(run(["release", "--store", str(w.store), "--home-id", "h1"]), "WTA-REC-UNREADABLE")
    assert_refused(run(["remove", "--checkout", str(w.checkout("h1"))]), "WTA-REC-UNREADABLE")
    assert run(["list", "--store", str(w.store)])["result"]["records"][0]["readable"] is False


def test_an_unknown_home_is_not_installed(w: W) -> None:
    w.add("h1")
    doc = run(["release", "--store", str(w.store), "--home-id", "nobody"])
    assert_refused(doc, "WTA-NOT-INSTALLED")
    assert "h1" in doc["cases"][0]["detail"]
    assert_refused(run(["remove", "--checkout", str(w.tmp / "nothing-here")]), "WTA-NOT-INSTALLED")


def test_release_of_a_namespace_without_a_checkout(w: W) -> None:
    w.add("h1")
    w.add("h2")
    assert run(["remove", "--checkout", str(w.checkout("h1"))])["outcome"] == "ok"
    doc = run(["release", "--store", str(w.store), "--home-id", "h1"])
    assert doc["outcome"] == "ok", doc
    assert doc["result"]["deleted_refs"] == ["refs/heads/home/h1/main"]


# ---------------------------------------------------------------------- close-out


def _manifest(w: W, hid: str) -> Path:
    m = w.tmp / f"{hid}.manifest.json"
    run(["manifest", "--root", str(w.home(hid)), "--out", str(m)])
    return m


def test_close_out_removes_a_home_holding_nothing_unique(w: W) -> None:
    w.add("h1")
    w.add("h2")
    (w.home("h1") / "installed.json").write_text("{}\n")
    m = _manifest(w, "h1")
    chk = run(["close-out", "--home", str(w.home("h1")), "--manifest", str(m), "--check"])
    assert chk["outcome"] == "ok" and chk["result"]["removed"] is False and w.home("h1").is_dir()
    doc = run(["close-out", "--home", str(w.home("h1")), "--manifest", str(m)])
    assert doc["outcome"] == "ok", doc
    assert not w.home("h1").exists()
    lst = run(["list", "--store", str(w.store)])["result"]
    assert lst["namespaces"] == ["h2"] and [r["home_id"] for r in lst["worktrees"]] == ["h2"]


def test_close_out_refuses_operator_files_and_edited_generated_files(w: W) -> None:
    """MAN3-5: the whole home is read, not only its units."""
    w.add("h1")
    (w.home("h1") / "installed.json").write_text("{}\n")
    m = _manifest(w, "h1")
    (w.home("h1") / "bin").mkdir()
    (w.home("h1") / "bin" / "mytool").write_text("#!/bin/sh\n")
    (w.home("h1") / "installed.json").write_text('{"edited": true}\n')
    doc = run(["close-out", "--home", str(w.home("h1")), "--manifest", str(m)])
    assert_refused(doc, "WTA-HOME-OPERATOR-FILE")
    assert "WTA-HOME-TREE-EDITED" in ids(doc)
    assert w.home("h1").is_dir()


def test_close_out_refuses_unpushed_work_of_the_last_home(w: W) -> None:
    w.add("h1")
    w.commit("h1")
    doc = run(["close-out", "--home", str(w.home("h1")), "--manifest", str(_manifest(w, "h1"))])
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert w.home("h1").is_dir()


def test_close_out_of_a_home_holding_its_own_clone(w: W) -> None:
    home = w.tmp / "homes" / "p1"
    clone = home / "repos" / "repo"
    clone.parent.mkdir(parents=True)
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    m = w.tmp / "p1.json"
    run(["manifest", "--root", str(home), "--out", str(m)])
    g(clone, "switch", "-q", "--detach")
    (clone / "d.txt").write_text("d\n")
    g(clone, "add", "d.txt")
    g(clone, "commit", "-q", "-m", "d")
    assert_refused(run(["close-out", "--home", str(home), "--manifest", str(m)]), "WTA-WORK-DETACHED-COMMITS")
    g(clone, "switch", "-q", "main")
    doc = run(["close-out", "--home", str(home), "--manifest", str(m)])
    assert_refused(doc, "WTA-WORK-REFLOG-ONLY")


# ---------------------------------------------------------------------- interruption


def test_an_interrupted_operation_is_finished_first(w: W) -> None:
    w.add("h1")
    w.add("h2")
    j = w.store / "wta" / "journal.json"
    j.write_text(json.dumps({"verb": "remove", "argv": ["remove", "--checkout", str(w.checkout("h1"))]}) + "\n")
    doc = run(["remove", "--checkout", str(w.checkout("h2"))])
    assert doc["outcome"] == "ok", doc
    assert "WTA-OP-INTERRUPTED" in ids(doc)
    assert not w.checkout("h1").exists() and not w.checkout("h2").exists()
    assert not j.exists()


# ---------------------------------------------------------------------- the harness reads the engine


def test_the_refusal_table_takes_the_engines_case_ids_as_they_are() -> None:
    from .adapters.refusals import classify
    tags = classify("wta-remove", ["WTA-WT-MISSING", "WTA-HOME-TREE-EDITED"], "")
    assert [t.case for t in tags] == ["WTA-WT-MISSING", "WTA-HOME-TREE-EDITED"]
    assert classify("wta-remove", ["WTA-NO-SUCH-CASE"], "") == []  # unmapped: a finding
    # today's text still goes through the table
    assert [t.case for t in classify("uninstall", ["✗ the stash holds entries"], "")] == ["WTA-WORK-STASH"]


def test_a_failed_step_clears_its_journal(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    # MRC-45: remove no longer runs `git worktree remove`; its step is the move into the trash.
    from wta import trash
    w.add("h1")
    w.add("h2")

    def failing(self, src, what, **kw):
        from wta.outcome import refuse
        raise refuse(WtaCase.OP_STEP_FAILED, f"move {src} into the trash", "simulated")

    monkeypatch.setattr(trash.Trash, "move_dir", failing)
    doc = run(["remove", "--checkout", str(w.checkout("h1"))])
    assert doc["outcome"] == "error" and doc["exit_code"] == 21 and ids(doc) == ["WTA-OP-STEP-FAILED"]
    assert not (w.store / "wta" / "journal.json").exists()
    assert w.checkout("h1").is_dir()
