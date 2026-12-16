"""The engine's verbs on real git, one behaviour per test, every outcome a catalog case that is not
retired (MRC-30; rewritten by MRC-49 for announce-then-delete). The guarantees G1-G6 are
test_guarantees.py; this file is everything else each verb promises.

Everything runs in pytest's tmp_path with HOME and GIT_CONFIG_GLOBAL pointed there (gitworld.py).
"""

from __future__ import annotations

import json
import os
import shutil
from pathlib import Path

import pytest

from wta.cases import WtaCase
from wta.cli import main
from wta.store import load

from .gitworld import W, act, announce, assert_refused, deleted_within_announced, g, ids, run, scratch_env  # noqa: F401

#: the catalog operation (cases.yaml `operations:`) each verb performs
OPERATION = {"list": "show", "manifest": "show", "add": "add", "remove": "remove", "release": "release",
             "prune": "prune", "move-detect": "move", "close-out": "close-out"}


def checked(argv: list[str]) -> dict:
    """run(), and the catalog agrees the verb can meet each case it named."""
    doc = run(argv)
    for case in doc["cases"]:
        member = WtaCase.by_id(case["id"])
        assert OPERATION[doc["verb"]] in member.operations, (doc["verb"], case["id"], member.operations)
        assert not case["detail"].startswith("internal:"), case
    return doc


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def both(argv: list[str]) -> tuple[dict, dict]:
    """Announce, then confirm the announcement."""
    ann = announce(argv)
    done = act(argv, ann)
    assert done["outcome"] == "ok", done
    deleted_within_announced(ann, done)
    return ann, done


# ---------------------------------------------------------------------- add / list


def test_add_creates_the_store_and_a_worktree_on_the_home_branch(w: W) -> None:
    doc = w.add("h1")
    assert doc["result"]["created_store"] is True
    assert doc["result"]["branch"] == "refs/heads/home/h1/main"
    assert g(w.checkout("h1"), "symbolic-ref", "HEAD") == "refs/heads/home/h1/main"  # never detached
    assert (w.store / "wta" / "store.json").is_file()
    lst = checked(["list", "--store", str(w.store)])
    [wt] = lst["result"]["worktrees"]
    assert wt["home_id"] == "h1" and wt["state"] == "here" and wt["head"]["branch"] == "refs/heads/home/h1/main"
    assert lst["result"]["namespaces"] == ["h1"]


def test_add_twice_for_one_home_refuses_branch_checked_out(w: W) -> None:
    w.add("h1")
    doc = checked(["add", "--store", str(w.store), "--home-id", "h1", "--path", str(w.tmp / "elsewhere")])
    assert_refused(doc, "WTA-WT-BRANCH-CHECKED-OUT")


def test_add_two_homes_share_one_store(w: W) -> None:
    w.add("h1")
    doc = w.add("h2")
    assert doc["result"]["created_store"] is False
    regs = checked(["list", "--store", str(w.store)])["result"]["worktrees"]
    assert sorted(r["home_id"] for r in regs) == ["h1", "h2"]


def test_add_keeps_an_occupied_path_aside(w: W) -> None:
    c = w.checkout("h1")
    c.mkdir(parents=True)
    (c / "mine.txt").write_text("operator\n")
    doc = w.add("h1")
    assert "WTA-CHECKOUT-PATH-OCCUPIED" in ids(doc)
    kept = [p for p in c.parent.iterdir() if p.name.startswith("repo.kept-")]
    assert len(kept) == 1 and (kept[0] / "mine.txt").read_text() == "operator\n"


def test_add_refuses_while_git_holds_a_lock(w: W) -> None:
    w.add("h1")
    (w.store / "packed-refs.lock").write_text("")
    doc = checked(["add", "--store", str(w.store), "--home-id", "h2", "--path", str(w.checkout("h2"))])
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-STORE-BUSY"], doc


def test_usage_errors_are_a_case(w: W) -> None:
    w.add("h1")
    for argv in (["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "a/b", "--path", str(w.tmp / "x")],
                 ["remove"], ["frobnicate"], ["trash", "list", "--store", str(w.store)],
                 ["journal", "--store", str(w.store)], ["adopt", str(w.tmp)],
                 ["close-out", "--home", str(w.home("h1")), "--check", "--offline"],
                 ["close-out", "--home", str(w.home("h1")), "--worktree", str(w.checkout("h1"))],
                 ["close-out"],
                 ["release", "--checkout", str(w.checkout("h1")), "--plan", "abc"],
                 ["close-out", "--home", str(w.home("h1")), "--check", "--yes", "--plan", "abc"]):
        assert_refused(run(argv), "WTA-USAGE-INVALID")
    assert w.checkout("h1").is_dir()


def test_console_script_prints_json_and_exits_with_the_class_code(w: W, capsys) -> None:
    code = main(["list", "--store", str(w.tmp / "nope")])
    out = json.loads(capsys.readouterr().out)
    assert code == 20 and out["cases"][0]["id"] == "WTA-NOT-INSTALLED"
    w.add("h1")
    code = main(["release", "--store", str(w.store), "--home-id", "h1"])
    out = json.loads(capsys.readouterr().out)
    assert code == 0 and out["outcome"] == "announced" and out["exit_code"] == 0


def test_the_env_scrub_drops_every_relocating_git_variable(monkeypatch: pytest.MonkeyPatch) -> None:
    """MRC-42 E6: a caller's GIT_* variable never relocates what the engine reads or deletes."""
    from wta import git
    relocating = ("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
                  "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG_COUNT")
    for var in relocating:
        monkeypatch.setenv(var, "/nowhere")
    env = git._env()
    assert [v for v in relocating if v in env] == []


def test_a_callers_git_dir_does_not_redirect_a_deletion(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("h1")
    w.add("h2")
    monkeypatch.setenv("GIT_DIR", str(w.tmp / "remote.git"))
    both(["release", "--store", str(w.store), "--home-id", "h1"])
    monkeypatch.delenv("GIT_DIR")
    assert "refs/heads/home/h2/main" in w.refs() and "refs/heads/home/h1/main" not in w.refs()
    assert "refs/heads/main" in w.refs(w.remote)


# ---------------------------------------------------------------------- remove


def test_remove_announces_the_worktree_and_keeps_the_namespace(w: W) -> None:
    w.add("h1")
    sha = w.commit("h1")
    ann, done = both(["remove", "--checkout", str(w.checkout("h1"))])
    d = ann["result"]["delete"]
    assert [x["path"] for x in d["worktrees"]] == [str(w.checkout("h1"))]
    assert d["branches"] == [] and d["stores"] == [] and d["records"] == []
    assert [k["ref"] for k in ann["result"]["kept"]] == ["refs/heads/home/h1/main"]
    assert not w.checkout("h1").exists()
    assert w.refs()["refs/heads/home/h1/main"] == sha  # the namespace stays
    lst = checked(["list", "--store", str(w.store)])["result"]
    assert lst["worktrees"] == [] and lst["records"][0]["checkout"] is None


def test_remove_deletes_uncommitted_work_it_announced(w: W) -> None:
    """wta no longer judges: an edit, an untracked file and a nested repository are named by git's
    own status in the announcement, and confirming deletes them."""
    w.add("h1")
    c = w.checkout("h1")
    (c / "README.md").write_text("edited\n")
    (c / "new.txt").write_text("untracked\n")
    g(c, "init", "-q", "nested")
    ann = announce(["remove", "--checkout", str(c)])
    [info] = ann["result"]["information"]["worktrees"]
    assert " M README.md" in info["status"] and "?? new.txt" in info["status"]
    assert ann["result"]["text"].startswith(ann["result"]["warning"])
    done = act(["remove", "--checkout", str(c)], ann)
    assert done["outcome"] == "ok" and not c.exists(), done


def test_remove_of_a_locked_worktree_is_announced_locked_and_yes_overrides(w: W) -> None:
    w.add("h1")
    g(w.store, "worktree", "lock", "--reason", "on a stick", str(w.checkout("h1")))
    ann, _ = both(["remove", "--checkout", str(w.checkout("h1"))])
    assert ann["result"]["delete"]["worktrees"][0]["locked"] == "on a stick"
    assert not w.checkout("h1").exists() and checked(["list", "--store", str(w.store)])["result"]["worktrees"] == []


def test_remove_of_a_missing_worktree_is_announced_missing_and_deletes_the_registration(w: W) -> None:
    w.add("h1")
    shutil.rmtree(w.home("h1"))
    ann, done = both(["remove", "--store", str(w.store), "--home-id", "h1"])
    assert ann["result"]["delete"]["worktrees"][0]["state"] == "missing"
    assert checked(["list", "--store", str(w.store)])["result"]["worktrees"] == []


def test_remove_refuses_while_git_holds_a_lock(w: W) -> None:
    w.add("h1")
    ann = announce(["remove", "--checkout", str(w.checkout("h1"))])
    (w.store / "packed-refs.lock").write_text("")
    doc = act(["remove", "--checkout", str(w.checkout("h1"))], ann)
    assert doc["outcome"] == "error" and "WTA-STORE-BUSY" in ids(doc), doc
    assert w.checkout("h1").is_dir()


def test_remove_of_an_orphaned_checkout_refuses(w: W) -> None:
    w.add("h1")
    shutil.rmtree(w.store / "worktrees")
    assert_refused(checked(["remove", "--checkout", str(w.checkout("h1"))]), "WTA-WT-ORPHANED")


def test_remove_of_a_main_worktree_is_the_repository(w: W) -> None:
    clone = w.tmp / "clone"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "switch", "-q", "-c", "fix")
    (clone / "f.txt").write_text("f\n")
    g(clone, "add", "f.txt")
    g(clone, "commit", "-q", "-m", "fix")
    fix = g(clone, "rev-parse", "HEAD")
    ann, done = both(["remove", "--checkout", str(clone)])
    d = ann["result"]["delete"]
    assert d["worktrees"][0]["main"] is True and d["stores"] == [str(clone.resolve() / ".git")]
    assert {"ref": "refs/heads/fix", "sha": fix} in [{"ref": b["ref"], "sha": b["sha"]} for b in d["branches"]]
    assert not clone.exists()


def test_remove_of_a_main_worktree_with_linked_worktrees_lists_them(w: W) -> None:
    """MRC-58 (DEF-MRC56-002, owner step-2h Q1): no longer WTA-STORE-HAS-DEPENDENTS (retired). The
    linked worktree is listed as a user that loses its store, as one level down."""
    clone = w.tmp / "clone"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "worktree", "add", "-q", str(w.tmp / "linked"), "-b", "side")
    ann, done = both(["remove", "--checkout", str(clone)])
    users = ann["result"]["store_states"][0]["users"]
    assert [u["path"] for u in users] == [str((w.tmp / "linked").resolve())], users
    assert not clone.exists() and (w.tmp / "linked").is_dir()


# ---------------------------------------------------------------------- release


def test_release_of_the_last_home_deletes_the_store_with_every_branch_announced(w: W) -> None:
    w.add("h1")
    w.commit("h1")
    g(w.store, "tag", "v1", "refs/heads/home/h1/main")
    ann, done = both(["release", "--store", str(w.store), "--home-id", "h1"])
    d = ann["result"]["delete"]
    assert d["stores"] == [str(w.store.resolve())]
    assert {b["ref"] for b in d["branches"]} == {"refs/heads/home/h1/main", "refs/tags/v1"}
    assert all(b["with_store"] for b in d["branches"])
    assert not w.store.exists() and not w.checkout("h1").exists()
    assert not [p for p in w.store.parent.iterdir()], "the store's deleting directory was left"


def test_release_keeps_the_store_another_home_uses(w: W) -> None:
    w.add("h1")
    w.add("h2")
    ann, _ = both(["release", "--checkout", str(w.checkout("h1"))])
    d = ann["result"]["delete"]
    assert d["stores"] == [] and [b["ref"] for b in d["branches"]] == ["refs/heads/home/h1/main"]
    assert d["records"] == [{"store": str(w.store.resolve()), "home_id": "h1"}]
    lst = checked(["list", "--store", str(w.store)])["result"]
    assert lst["namespaces"] == ["h2"] and [r["home_id"] for r in lst["records"]] == ["h2"]


def test_release_of_a_namespace_without_a_checkout(w: W) -> None:
    w.add("h1")
    w.add("h2")
    both(["remove", "--checkout", str(w.checkout("h1"))])
    ann, _ = both(["release", "--store", str(w.store), "--home-id", "h1"])
    assert ann["result"]["delete"]["worktrees"] == []
    assert "refs/heads/home/h1/main" not in w.refs()


def test_release_refuses_a_namespace_ref_it_cannot_read(w: W) -> None:
    w.add("h1")
    w.add("h2")
    (w.store / "refs" / "heads" / "home" / "h1" / "broken").write_text("not-a-sha\n")
    assert_refused(checked(["release", "--store", str(w.store), "--home-id", "h1"]), "WTA-REF-UNREADABLE")


def test_a_record_the_engine_cannot_read_refuses_and_is_never_absent(w: W) -> None:
    w.add("h1")
    (w.store / "wta" / "homes" / "h1.json").write_text("{not json")
    assert_refused(checked(["release", "--store", str(w.store), "--home-id", "h1"]), "WTA-REC-UNREADABLE")
    assert_refused(checked(["release", "--checkout", str(w.checkout("h1"))]), "WTA-REC-UNREADABLE")


def test_an_unknown_home_is_not_installed(w: W) -> None:
    w.add("h1")
    assert_refused(checked(["release", "--store", str(w.store), "--home-id", "nobody"]), "WTA-NOT-INSTALLED")


def test_a_bare_store_with_an_unreadable_record_of_another_home_is_never_planned(w: W) -> None:
    w.add("h1")
    (w.store / "wta" / "homes" / "ghost.json").write_text("{not json")
    d = announce(["release", "--store", str(w.store), "--home-id", "h1"])["result"]["delete"]
    assert d["stores"] == []


# ---------------------------------------------------------------------- close-out --home


def test_close_out_home_deletes_the_home_its_worktrees_branches_and_records(w: W) -> None:
    w.add("h1")
    w.add("h2")
    (w.home("h1") / "installed.json").write_text("{}\n")
    (w.home("h1") / "bin").mkdir()
    (w.home("h1") / "bin" / "mytool").write_text("#!/bin/sh\n")
    chk = checked(["close-out", "--home", str(w.home("h1")), "--check"])
    assert chk["outcome"] == "announced" and w.home("h1").is_dir()
    ann, done = both(["close-out", "--home", str(w.home("h1"))])
    d = ann["result"]["delete"]
    assert d["directories"] == [str(w.home("h1"))]
    assert [b["ref"] for b in d["branches"]] == ["refs/heads/home/h1/main"] and d["stores"] == []
    assert not w.home("h1").exists()
    lst = checked(["list", "--store", str(w.store)])["result"]
    assert lst["namespaces"] == ["h2"] and [r["home_id"] for r in lst["worktrees"]] == ["h2"]


def test_close_out_home_of_the_last_home_deletes_its_store(w: W) -> None:
    w.add("h1")
    ann, _ = both(["close-out", "--home", str(w.home("h1"))])
    assert ann["result"]["delete"]["stores"] == [str(w.store.resolve())]
    assert not w.store.exists() and not w.home("h1").exists()


def test_close_out_home_holding_its_own_clone_announces_the_clone_and_its_branches(w: W) -> None:
    home = w.home("c")
    clone = home / "repos" / "clone"
    clone.parent.mkdir(parents=True)
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "switch", "-q", "-c", "wip")
    ann, _ = both(["close-out", "--home", str(home)])
    d = ann["result"]["delete"]
    assert d["stores"] == [str(clone.resolve() / ".git")]
    assert "refs/heads/wip" in [b["ref"] for b in d["branches"]]
    assert [i["path"] for i in ann["result"]["information"]["worktrees"]] == [str(clone.resolve())]
    assert not home.exists()


def test_close_out_home_lists_a_store_inside_it_that_a_worktree_outside_uses(w: W) -> None:
    """MRC-56 (owner step-2g Q1, R2G-E3): no longer STORE-HAS-DEPENDENTS. The repository inside the
    home is listed with the worktree outside that uses it, and goes with the home on confirm."""
    home = w.home("c")
    clone = home / "repos" / "clone"
    clone.parent.mkdir(parents=True)
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "worktree", "add", "-q", str(w.tmp / "outside"), "-b", "side")
    ann, _ = both(["close-out", "--home", str(home)])
    [repo] = [i for d in ann["result"]["inside"] for i in d["items"] if i["kind"] == "repository"]
    assert [u["path"] for u in repo["users"]] == [str((w.tmp / "outside").resolve())], repo
    assert repo["users"][0]["branch"] == "refs/heads/side"
    assert not home.exists() and (w.tmp / "outside").is_dir()


def test_close_out_home_announces_a_branch_checked_out_outside_as_kept(w: W) -> None:
    """R2C-E1's shape: --home-id names a namespace another home's worktree has checked out."""
    w.add("h1")
    w.add("h2")
    w.branch("h1", "side")
    g(w.checkout("h2"), "switch", "-q", "home/h1/side")
    ann, _ = both(["close-out", "--home", str(w.home("h1"))])
    assert "refs/heads/home/h1/side" in [k["ref"] for k in ann["result"]["kept"]]
    assert "refs/heads/home/h1/side" in w.refs()


def test_close_out_home_lists_a_moved_in_worktree(w: W) -> None:
    """MRC-56 (owner step-2g Q1, R2G-E6): another home's worktree moved INTO the home is listed --
    registered elsewhere, home h2's by its record -- and deleted with the home on confirm; its
    registration, record and branch are h2's and stay."""
    w.add("h1")
    w.add("h2")
    moved = w.home("h1") / "moved-in"
    os.rename(w.checkout("h2"), moved)
    ann, _ = both(["close-out", "--home", str(w.home("h1"))])
    [item] = [i for d in ann["result"]["inside"] for i in d["items"] if i["kind"] == "worktree"]
    assert (item["path"], item["registration"], item["home_id"]) == (str(moved.resolve()), "elsewhere", "h2"), item
    assert item["registered_at"] == str(w.checkout("h2").resolve())
    assert not moved.exists() and "refs/heads/home/h2/main" in w.refs() and "refs/heads/home/h1/main" not in w.refs()


# ---------------------------------------------------------------------- close-out --worktree


def test_close_out_worktree_deletes_the_directory_and_its_branch(w: W) -> None:
    w.add("h1")
    w.add("h2")
    ann, _ = both(["close-out", "--worktree", str(w.checkout("h1"))])
    d = ann["result"]["delete"]
    assert [x["path"] for x in d["worktrees"]] == [str(w.checkout("h1"))]
    assert [b["ref"] for b in d["branches"]] == ["refs/heads/home/h1/main"]
    assert d["records"] == [{"store": str(w.store.resolve()), "home_id": "h1"}] and d["stores"] == []
    assert "refs/heads/home/h1/main" not in w.refs() and w.checkout("h2").is_dir()


def test_close_out_worktree_keeps_another_homes_branch(w: W) -> None:
    w.add("h1")
    w.add("h2")
    w.branch("h2", "side")
    g(w.checkout("h1"), "switch", "-q", "home/h2/side")
    ann, _ = both(["close-out", "--worktree", str(w.checkout("h1"))])
    assert ann["result"]["delete"]["branches"] == []
    assert "refs/heads/home/h2/side" in w.refs()


def test_close_out_worktree_of_a_ticket_worktree_deletes_its_feature_branch(w: W) -> None:
    """skt ticket close's shape (design §3): a project worktree on feature/<T>, no wta home."""
    clone = w.tmp / "project"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    wt = w.tmp / "wt-T1"
    g(clone, "worktree", "add", "-q", str(wt), "-b", "feature/T1")
    ann, _ = both(["close-out", "--worktree", str(wt)])
    assert [b["ref"] for b in ann["result"]["delete"]["branches"]] == ["refs/heads/feature/T1"]
    assert not wt.exists() and "refs/heads/feature/T1" not in w.refs(clone / ".git")
    assert_refused(checked(["close-out", "--worktree", str(clone)]), "WTA-USAGE-INVALID")


# ---------------------------------------------------------------------- prune / move-detect


def test_prune_forgets_only_what_the_operator_names_gone(w: W) -> None:
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    shutil.rmtree(w.home("h1"))
    shutil.rmtree(w.home("h2"))
    doc = checked(["prune", "--store", str(w.store)])
    assert_refused(doc, "WTA-WT-MISSING")
    assert len([x for x in doc["cases"] if x["id"] == "WTA-WT-MISSING"]) == 2
    doc = checked(["prune", "--store", str(w.store), "--gone", str(c)])
    assert doc["outcome"] == "ok" and "WTA-PRUNE-SIBLING-KEPT" in ids(doc), doc
    regs = checked(["list", "--store", str(w.store)])["result"]["worktrees"]
    assert [r["home_id"] for r in regs] == ["h2"]
    assert "refs/heads/home/h1/main" in w.refs()  # prune forgets a registration, never a branch


def test_prune_refuses_a_present_worktree(w: W) -> None:
    w.add("h1")
    assert_refused(checked(["prune", "--store", str(w.store), "--gone", str(w.checkout("h1"))]), "WTA-NOT-INSTALLED")


def test_removing_one_home_never_prunes_a_moved_sibling(w: W) -> None:
    """MAN3-2: a sibling's remove leaves a moved worktree's registration alone, and says so."""
    w.add("h1")
    w.add("h2")
    os.rename(w.home("h2"), w.tmp / "h2-moved")
    ann = announce(["remove", "--checkout", str(w.checkout("h1"))])
    assert "WTA-PRUNE-SIBLING-KEPT" in ids(ann)
    done = act(["remove", "--checkout", str(w.checkout("h1"))], ann)
    assert done["outcome"] == "ok" and "WTA-PRUNE-SIBLING-KEPT" in ids(done)
    assert [r.label for r in load(w.store).registrations] == [str(w.checkout("h2"))]


def _moved(w: W) -> tuple[Path, Path]:
    w.add("h1")
    old = w.checkout("h1")
    new = w.tmp / "moved" / "repo"
    new.parent.mkdir()
    os.rename(old, new)
    return old, new


def test_a_moved_worktree_is_found_and_repaired(w: W) -> None:
    _, new = _moved(w)
    assert_refused(checked(["release", "--checkout", str(new)]), "WTA-WT-MOVED")
    det = checked(["move-detect", "--store", str(w.store), "--search", str(w.tmp)])
    [e] = det["result"]["registrations"]
    assert e["state"] == "moved" and e["case"] == "WTA-WT-MOVED"
    rep = checked(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert rep["result"]["registrations"][0]["repaired"] is True
    lst = checked(["list", "--store", str(w.store)])["result"]
    assert lst["worktrees"][0]["state"] == "here" and lst["records"][0]["checkout"] == str(new.resolve())


def test_move_detect_repair_refuses_two_copies(w: W) -> None:
    _, new = _moved(w)
    copy = w.tmp / "moved2" / "repo"
    shutil.copytree(new, copy, symlinks=True)
    doc = checked(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert_refused(doc, "WTA-WT-MOVED")
    assert [r for r in load(w.store).registrations if r.exists] == []


def test_move_detect_repair_refuses_a_busy_store_and_a_locked_registration(w: W) -> None:
    _, new = _moved(w)
    (w.store / "packed-refs.lock").write_text("")
    doc = checked(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"])
    assert "WTA-STORE-BUSY" in ids(doc) and doc["exit_code"] != 0
    (w.store / "packed-refs.lock").unlink()
    [admin] = list((w.store / "worktrees").iterdir())
    (admin / "locked").write_text("unmounted\n")
    assert_refused(checked(["move-detect", "--store", str(w.store), "--search", str(w.tmp), "--repair"]),
                   "WTA-WT-LOCKED")


def test_move_detect_repairs_beside_a_broken_sibling(w: W) -> None:
    """MRC-42 property run: `git worktree repair` exits 1 when ANY other registration is broken."""
    w.add("h2")
    sib = w.checkout("h2")
    shutil.rmtree(sib)
    g(w.tmp, "clone", "-q", str(w.remote), str(sib))
    _, new = _moved(w)
    doc = checked(["move-detect", "--store", str(w.store), "--search", str(w.tmp / "moved"), "--repair"])
    assert doc["outcome"] == "ok", doc
    reg = load(w.store).registration_at(new)
    assert reg is not None and reg.exists


# ---------------------------------------------------------------------- migration without adopt (design §6 Q3)


def test_migration_fetch_the_clones_branches_add_then_announce_the_clones_deletion(w: W) -> None:
    """The documented sequence that replaces `wta adopt` (wta/README.md, "Migrating a clone")."""
    clone = w.home("h1") / "repos" / "old"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    (clone / "x.txt").write_text("x\n")
    g(clone, "add", "x.txt")
    g(clone, "commit", "-q", "-m", "local work")
    g(clone, "branch", "side")
    work = g(clone, "rev-parse", "HEAD")
    w.add("h0")  # the store exists
    # 1. fetch every branch of the clone into the home's namespace: additive, never forced
    g(w.store, "fetch", "-q", str(clone), "refs/heads/*:refs/heads/home/h1/*")
    assert w.refs()["refs/heads/home/h1/main"] == work and "refs/heads/home/h1/side" in w.refs()
    # 2. a worktree on the home's branch, beside the clone
    run(["add", "--store", str(w.store), "--home-id", "h1", "--path", str(w.home("h1") / "repos" / "new"),
         "--home", str(w.home("h1"))])
    assert g(w.home("h1") / "repos" / "new", "rev-parse", "HEAD") == work
    # 3. announce the old clone's deletion; the agent reads it and confirms
    both(["remove", "--checkout", str(clone)])
    assert not clone.exists() and w.refs()["refs/heads/home/h1/main"] == work


# ---------------------------------------------------------------------- the catalog and the engine


def test_the_engine_never_names_a_retired_case() -> None:
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
    import gen_catalog
    assert gen_catalog.engine_uses_retired(gen_catalog.load()) == []
    # No case is retired today (MRC-50 deleted MRC-49's 29); a stand-in drives the runtime guard.
    from types import SimpleNamespace
    from wta.outcome import Finding
    with pytest.raises(RuntimeError, match="retired"):
        Finding(SimpleNamespace(id="WTA-EXAMPLE-RETIRED", retired=True), "x")


def test_the_refusal_table_takes_the_engines_case_ids_as_they_are() -> None:
    from .adapters.refusals import classify
    tags = classify("wta-remove", ["WTA-PLAN-CHANGED"], "")
    assert [t.case for t in tags] == ["WTA-PLAN-CHANGED"]
