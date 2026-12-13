"""MRC-31: ``wta adopt`` on real git -- a full clone, a copied unit, a moved worktree -- and
every refusal a catalog case. Nothing the directory held is lost: every branch, tag, stash
entry, reflog entry, staged change, untracked, ignored and nested-repository file survives.

Same scaffolding as test_engine.py (tmp_path, HOME and GIT_CONFIG_GLOBAL pointed there).
"""

from __future__ import annotations

import json
import os
import shutil
from pathlib import Path

import pytest

from wta import adopt as adopt_mod
from wta.store import load

from .test_engine import W, assert_refused, g, ids, run, scratch_env  # noqa: F401 - scratch_env is autouse


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def clone(w: W, name: str = "c") -> Path:
    d = w.tmp / "homes" / name / "repos" / "repo"
    d.parent.mkdir(parents=True, exist_ok=True)
    g(w.tmp, "clone", "-q", str(w.remote), str(d))
    return d


def adopt(w: W, d: Path, hid: str = "h1", *extra: str) -> dict:
    return run(["adopt", str(d), "--store", str(w.store), "--home-id", hid, *extra])


def status(d: Path) -> str:
    return g(d, "status", "--porcelain=v1", "--untracked-files=all", "--ignored=matching")


def busy_clone(w: W) -> tuple[Path, dict]:
    """A clone holding every kind of work adopt must carry."""
    d = clone(w)
    facts: dict = {}
    # an unpushed branch, a reflog-only commit (its branch reset past it), an annotated tag
    g(d, "switch", "-q", "-c", "side")
    (d / "side.txt").write_text("side\n")
    g(d, "add", "side.txt")
    g(d, "commit", "-q", "-m", "side")
    facts["side"] = g(d, "rev-parse", "HEAD")
    (d / "gone.txt").write_text("gone\n")
    g(d, "add", "gone.txt")
    g(d, "commit", "-q", "-m", "reflog-only")
    facts["reflog_only"] = g(d, "rev-parse", "HEAD")
    g(d, "reset", "-q", "--hard", "HEAD~1")
    g(d, "tag", "-a", "v1", "-m", "release v1")
    g(d, "switch", "-q", "main")
    (d / "main.txt").write_text("main work\n")
    g(d, "add", "main.txt")
    g(d, "commit", "-q", "-m", "main work")
    facts["main"] = g(d, "rev-parse", "HEAD")
    # a stash, a staged change, an edit, untracked, ignored and a nested repository
    (d / "README.md").write_text("# repo\nB\nstashed\n")
    g(d, "stash", "push", "-q", "-m", "my stash")
    facts["stash"] = g(d, "rev-parse", "refs/stash")
    (d / "staged.txt").write_text("staged\n")
    g(d, "add", "staged.txt")
    (d / "README.md").write_text("# repo\nB\nedited\n")
    (d / "notes.md").write_text("operator notes\n")
    (d / "build.cache").write_text("ignored but mine\n")
    nested = d / "vendor" / "lib"
    nested.mkdir(parents=True)
    g(nested, "init", "-q", "-b", "main")
    (nested / "x.txt").write_text("x\n")
    g(nested, "add", "x.txt")
    g(nested, "commit", "-q", "-m", "nested")
    facts["nested"] = g(nested, "rev-parse", "HEAD")
    hook = d / ".git" / "hooks" / "pre-commit"
    hook.write_text("#!/bin/sh\necho mine\n")
    facts["head_reflog"] = len(g(d, "reflog", "--format=%H").splitlines())
    facts["side_reflog"] = len(g(d, "reflog", "--format=%H", "side").splitlines())
    facts["status"] = status(d)
    return d, facts


# ---------------------------------------------------------------------- a full clone


def test_a_full_clone_is_adopted_keeping_everything(w: W) -> None:
    w.add("h0")  # the store exists, with another home in it
    d, f = busy_clone(w)
    doc = adopt(w, d)
    assert doc["outcome"] == "ok", doc
    assert ids(doc) == ["WTA-ADOPT-FULL-CLONE"]
    assert (d / ".git").is_file()
    assert Path(g(d, "rev-parse", "--path-format=absolute", "--git-common-dir")).resolve() == w.store.resolve()
    # the same HEAD, branch in the home's namespace, the same status (staged, edited, untracked, ignored)
    assert g(d, "symbolic-ref", "HEAD") == "refs/heads/home/h1/main"
    assert g(d, "rev-parse", "HEAD") == f["main"]
    assert status(d) == f["status"]
    assert g(d, "diff", "--cached", "--name-only") == "staged.txt"
    # every branch, the tag, the stash, the reflog-only commit named, the reflogs kept
    s = str(w.store)
    assert g(w.tmp, "--git-dir", s, "rev-parse", "refs/heads/home/h1/side") == f["side"]
    assert g(w.tmp, "--git-dir", s, "cat-file", "-t", "refs/tags/v1") == "tag"
    assert g(d, "rev-parse", "refs/stash") == f["stash"]
    assert "my stash" in g(d, "stash", "list")
    pins = doc["result"]["reflog_pins"]
    assert pins and g(w.tmp, "--git-dir", s, "merge-base", "--is-ancestor", f["reflog_only"], pins[0]) == ""
    assert len(g(d, "reflog", "--format=%H").splitlines()) == f["head_reflog"]
    assert len(g(d, "reflog", "--format=%H", "refs/heads/home/h1/side").splitlines()) == f["side_reflog"]
    # files outside git's view: untouched
    assert (d / "notes.md").read_text() == "operator notes\n"
    assert (d / "build.cache").read_text() == "ignored but mine\n"
    assert g(d / "vendor" / "lib", "rev-parse", "HEAD") == f["nested"]
    # the old git dir is kept in the store (hooks, config), its proven objects dropped
    kept = Path(doc["result"]["kept_gitdir"])
    assert (kept / "hooks" / "pre-commit").read_text() == "#!/bin/sh\necho mine\n"
    assert not (kept / "objects").exists()
    assert not (d / adopt_mod.ADOPTING).exists()
    assert not (w.store / "wta" / "journal.json").exists()
    # the engine now guards it like any home's checkout
    lst = run(["list", "--store", s])
    assert {wt["home_id"] for wt in lst["result"]["worktrees"]} == {"h0", "h1"}
    rm = run(["remove", "--checkout", str(d)])
    assert rm["outcome"] == "refused"
    assert {"WTA-WORK-UNCOMMITTED", "WTA-WORK-UNTRACKED-FILE", "WTA-WORK-IGNORED-FILE",
            "WTA-WORK-NESTED-REPO"} <= set(ids(rm))
    # adopting it again changes nothing
    again = adopt(w, d)
    assert again["outcome"] == "ok", again
    assert again["result"]["adopted_from"] == "worktree"


def test_store_root_derives_the_store_from_the_clones_origin(w: W) -> None:
    d = clone(w)
    doc = run(["adopt", str(d), "--store-root", str(w.tmp / "stores"), "--home-id", "h1"])
    assert doc["outcome"] == "ok", doc
    store = Path(doc["result"]["store"])
    assert store.parent == (w.tmp / "stores").resolve() and (store / "wta" / "store.json").is_file()
    assert g(d, "symbolic-ref", "HEAD") == "refs/heads/home/h1/main"


def test_a_detached_clone_stays_detached_at_its_commit(w: W) -> None:
    d = clone(w)
    g(d, "switch", "-q", "--detach")
    (d / "d.txt").write_text("d\n")
    g(d, "add", "d.txt")
    g(d, "commit", "-q", "-m", "detached")
    sha = g(d, "rev-parse", "HEAD")
    doc = adopt(w, d, "h1", "--url", str(w.remote))
    assert doc["outcome"] == "ok", doc
    assert g(d, "rev-parse", "HEAD") == sha
    assert g(d, "symbolic-ref", "-q", "HEAD", check=False) == ""


def test_the_stores_own_stash_is_kept_beside_the_clones(w: W) -> None:
    w.add("h0")
    c0 = w.checkout("h0")
    (c0 / "README.md").write_text("store stash\n")
    g(c0, "stash", "push", "-q", "-m", "store stash")
    d = clone(w)
    (d / "README.md").write_text("clone stash\n")
    g(d, "stash", "push", "-q", "-m", "clone stash")
    assert adopt(w, d)["outcome"] == "ok"
    listed = g(d, "stash", "list")
    assert "store stash" in listed and "clone stash" in listed


def test_a_tag_the_store_has_differently_is_kept_under_the_home(w: W) -> None:
    w.add("h0")
    g(w.checkout("h0"), "tag", "v1")
    d = clone(w)
    w.commit("h0")
    (d / "x.txt").write_text("x\n")
    g(d, "add", "x.txt")
    g(d, "commit", "-q", "-m", "x")
    g(d, "tag", "v1")
    doc = adopt(w, d)
    assert doc["outcome"] == "ok", doc
    assert g(w.tmp, "--git-dir", str(w.store), "rev-parse", "refs/tags/home/h1/v1") == g(d, "rev-parse", "HEAD")


def test_a_sparse_clone_keeps_its_patterns(w: W) -> None:
    d = clone(w)
    g(d, "sparse-checkout", "set", "--no-cone", "/README.md")
    assert not (d / ".gitignore").exists()
    doc = adopt(w, d, "h1", "--url", str(w.remote))
    assert doc["outcome"] == "ok", doc
    assert "WTA-WT-SPARSE" in ids(doc)
    assert not (d / ".gitignore").exists()
    assert g(d, "sparse-checkout", "list") == "/README.md"
    assert status(d) == ""


# ---------------------------------------------------------------------- refusals: nothing changes


def unchanged(d: Path) -> None:
    assert (d / ".git").is_dir()
    assert g(d, "rev-parse", "--git-dir") == ".git"


def test_a_clone_of_another_repository_is_refused(w: W) -> None:
    w.add("h0")
    other = w.tmp / "other"
    other.mkdir()
    g(other, "init", "-q", "-b", "main")
    (other / "o").write_text("o\n")
    g(other, "add", "o")
    g(other, "commit", "-q", "-m", "o")
    d = w.tmp / "homes" / "c" / "repos" / "other"
    g(w.tmp, "clone", "-q", str(other), str(d))
    before = sorted(load(w.store).refs.items())
    doc = adopt(w, d)
    assert_refused(doc, "WTA-ADOPT-REMOTE-MISMATCH")
    unchanged(d)
    assert sorted(load(w.store).refs.items()) == before
    assert_refused(run(["adopt", str(clone(w, "c2")), "--store-root", str(w.tmp / "s"), "--url", str(other),
                        "--home-id", "h2"]), "WTA-ADOPT-REMOTE-MISMATCH")


def test_a_clone_with_its_own_worktrees_is_refused(w: W) -> None:
    d = clone(w)
    g(d, "worktree", "add", "-q", str(w.tmp / "wt"), "-b", "wt")
    doc = adopt(w, d, "h1", "--url", str(w.remote))
    assert_refused(doc, "WTA-STORE-HAS-DEPENDENTS")
    unchanged(d)


def test_absorbed_submodules_are_refused(w: W) -> None:
    d = clone(w)
    g(d, "-c", "protocol.file.allow=always", "submodule", "add", "-q", str(w.remote), "sub")
    assert (d / ".git" / "modules").is_dir()
    doc = adopt(w, d, "h1", "--url", str(w.remote))
    assert_refused(doc, "WTA-ADOPT-CANNOT-CARRY")
    unchanged(d)


def test_alternates_are_refused(w: W) -> None:
    d = w.tmp / "homes" / "c" / "repos" / "repo"
    d.parent.mkdir(parents=True)
    g(w.tmp, "clone", "-q", "--shared", str(w.remote), str(d))
    assert_refused(adopt(w, d, "h1", "--url", str(w.remote)), "WTA-ADOPT-CANNOT-CARRY")
    unchanged(d)


def test_an_in_progress_merge_is_refused(w: W) -> None:
    d = clone(w)
    (d / ".git" / "MERGE_HEAD").write_text(g(d, "rev-parse", "HEAD") + "\n")
    assert_refused(adopt(w, d, "h1", "--url", str(w.remote)), "WTA-GIT-OP-IN-PROGRESS")
    unchanged(d)


def test_an_unreadable_ref_is_refused(w: W) -> None:
    d = clone(w)
    g(d, "branch", "b")
    (d / ".git" / "refs" / "heads" / "b").write_text("not-a-sha\n")
    assert_refused(adopt(w, d, "h1", "--url", str(w.remote)), "WTA-REF-UNREADABLE")
    unchanged(d)
    assert not w.store.exists()  # a store created for the refused adopt is not left behind


def test_the_stores_own_checkout_is_refused(w: W) -> None:
    d = clone(w)
    assert_refused(run(["adopt", str(d), "--store", str(d / ".git"), "--home-id", "h1"]), "WTA-ADOPT-CANNOT-CARRY")
    unchanged(d)


def test_a_home_that_already_holds_a_checkout_is_refused(w: W) -> None:
    w.add("h1")
    d = clone(w)
    assert_refused(adopt(w, d, "h1"), "WTA-WT-BRANCH-CHECKED-OUT")
    unchanged(d)


def test_a_missing_directory_is_not_installed(w: W) -> None:
    assert_refused(adopt(w, w.tmp / "nope"), "WTA-NOT-INSTALLED")


# ---------------------------------------------------------------------- a copied unit


def copied(w: W, rev: str = "HEAD~1") -> tuple[Path, str]:
    """A unit directory copied out of a clone at ``rev`` (no .git), then edited."""
    src = clone(w, "src")
    g(src, "switch", "-q", "--detach", rev)
    sha = g(src, "rev-parse", "HEAD")
    d = w.tmp / "homes" / "u" / "skills" / "repo"
    shutil.copytree(src, d, ignore=shutil.ignore_patterns(".git"))
    (d / "README.md").write_text("# repo\nmy local change\n")
    (d / "mine.md").write_text("mine\n")
    (d / "x.cache").write_text("ignored\n")
    return d, sha


def test_a_copied_unit_is_adopted_at_its_recorded_commit(w: W) -> None:
    w.add("h0")
    d, sha = copied(w)
    rec = w.tmp / "rec.json"
    rec.write_text(json.dumps({"name": "repo", "origin": str(w.remote), "gitHash": sha}))
    doc = adopt(w, d, "h1", "--record", str(rec))
    assert doc["outcome"] == "ok", doc
    assert ids(doc) == ["WTA-ADOPT-COPIED-UNIT"]
    assert g(d, "rev-parse", "HEAD") == sha
    assert g(d, "symbolic-ref", "HEAD") == "refs/heads/home/h1/main"
    st = status(d)
    assert "M README.md" in st and "?? mine.md" in st and "!! x.cache" in st
    assert (d / "README.md").read_text() == "# repo\nmy local change\n"
    assert (d / "x.cache").read_text() == "ignored\n"


def test_a_copied_unit_with_source_and_commit_flags(w: W) -> None:
    d, sha = copied(w, "HEAD")
    doc = run(["adopt", str(d), "--store-root", str(w.tmp / "stores"), "--home-id", "h1",
               "--source", str(w.remote), "--commit", sha])
    assert doc["outcome"] == "ok", doc
    assert g(d, "rev-parse", "HEAD") == sha


def test_a_copied_unit_without_provenance_is_refused(w: W) -> None:
    d, _ = copied(w)
    assert_refused(adopt(w, d), "WTA-ADOPT-NO-PROVENANCE")
    bad = w.tmp / "bad.json"
    bad.write_text("{trunc")
    assert_refused(adopt(w, d, "h1", "--record", str(bad)), "WTA-ADOPT-NO-PROVENANCE")
    assert not (d / ".git").exists()


def test_a_copied_unit_whose_commit_no_remote_has_is_refused(w: W) -> None:
    w.add("h0")
    d, _ = copied(w)
    doc = adopt(w, d, "h1", "--source", str(w.remote), "--commit", "1" * 40)
    assert_refused(doc, "WTA-ADOPT-COMMIT-UNKNOWN")
    assert not (d / ".git").exists() and (d / "mine.md").read_text() == "mine\n"


def test_an_orphaned_checkout_is_recovered_with_its_provenance(w: W) -> None:
    w.add("h0")
    c = w.checkout("h0")
    base = g(c, "rev-parse", "HEAD")
    (c / "mine.md").write_text("mine\n")
    shutil.rmtree(w.store / "worktrees" / Path(g(c, "rev-parse", "--git-dir")).name)
    assert_refused(adopt(w, c, "h9"), "WTA-WT-ORPHANED")
    doc = adopt(w, c, "h9", "--source", str(w.remote), "--commit", base)
    assert doc["outcome"] == "ok", doc
    assert g(c, "rev-parse", "HEAD") == base and "?? mine.md" in status(c)


# ---------------------------------------------------------------------- a moved worktree (the model's WtaAdopt)


def test_a_moved_worktree_is_re_registered(w: W) -> None:
    w.add("h1")
    old = w.checkout("h1")
    new = w.tmp / "moved" / "repo"
    new.parent.mkdir()
    os.rename(old, new)
    doc = run(["adopt", str(new), "--home-id", "h1"])
    assert doc["outcome"] == "ok", doc
    assert doc["result"]["re_registered_from"] == str(old.resolve())
    lst = run(["list", "--store", str(w.store)])
    [wt] = lst["result"]["worktrees"]
    assert wt["path"] == str(new.resolve()) and wt["state"] == "here" and wt["home_id"] == "h1"


def test_a_copy_of_a_live_worktree_is_refused(w: W) -> None:
    w.add("h1")
    cp = w.tmp / "copy"
    shutil.copytree(w.checkout("h1"), cp)
    assert_refused(run(["adopt", str(cp), "--home-id", "h2"]), "WTA-ADOPT-CANNOT-CARRY")


# ---------------------------------------------------------------------- interruption and rollback


def test_a_failed_verification_rolls_everything_back(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    d, f = busy_clone(w)
    w.add("h0")
    before = sorted(load(w.store).refs.items())
    real = adopt_mod._make_admin

    def bad_head(st, c, dd, head, undo):
        admin = real(st, c, dd, head, undo)
        (admin / "HEAD").write_text("ref: refs/heads/home/h1/nowhere\n")
        return admin

    monkeypatch.setattr(adopt_mod, "_make_admin", bad_head)
    doc = adopt(w, d)
    assert doc["outcome"] == "error" and ids(doc) == ["WTA-OP-STEP-FAILED"], doc
    unchanged(d)
    assert status(d) == f["status"] and g(d, "rev-parse", "refs/stash") == f["stash"]
    assert sorted(load(w.store).refs.items()) == before
    assert not any(load(w.store).registrations[i].path == d for i in range(len(load(w.store).registrations)))
    assert not (w.store / "wta" / "journal.json").exists()


def test_an_adopt_killed_after_the_swap_is_finished_by_the_next_run(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    d, f = busy_clone(w)
    w.add("h0")

    def die(*a, **k):
        raise KeyboardInterrupt  # the process dies here: no rollback, the journal stays

    monkeypatch.setattr(adopt_mod, "_keep_aside", die)
    with pytest.raises(KeyboardInterrupt):
        adopt(w, d)
    assert (w.store / "wta" / "journal.json").exists()
    assert (d / adopt_mod.ADOPTING).is_dir()
    monkeypatch.undo()
    # the next mutating verb on the store finishes it first
    doc = run(["remove", "--checkout", str(w.checkout("h0"))])
    assert doc["outcome"] == "ok", doc
    assert "WTA-OP-INTERRUPTED" in ids(doc)
    assert not (d / adopt_mod.ADOPTING).exists()
    assert g(d, "rev-parse", "HEAD") == f["main"] and status(d) == f["status"]
    assert not (w.store / "wta" / "journal.json").exists()


def test_an_adopt_killed_mid_swap_is_put_back_and_redone(w: W) -> None:
    d, f = busy_clone(w)
    w.add("h0")
    # the state a death between the two renames leaves: no .git, the clone's git dir aside
    os.rename(d / ".git", d / adopt_mod.ADOPTING)
    doc = adopt(w, d)
    assert doc["outcome"] == "ok", doc
    assert {"WTA-OP-INTERRUPTED", "WTA-ADOPT-FULL-CLONE"} <= set(ids(doc))
    assert g(d, "rev-parse", "HEAD") == f["main"] and status(d) == f["status"]
    assert "my stash" in g(d, "stash", "list")


def test_an_adopt_killed_before_the_swap_resumes(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    d, f = busy_clone(w)
    w.add("h0")

    def die(*a, **k):
        raise KeyboardInterrupt

    monkeypatch.setattr(adopt_mod, "_swap", die)
    with pytest.raises(KeyboardInterrupt):
        adopt(w, d)
    monkeypatch.undo()
    unchanged(d)  # the refs were written, the clone was not touched
    doc = adopt(w, d)
    assert doc["outcome"] == "ok", doc
    assert g(d, "rev-parse", "HEAD") == f["main"] and status(d) == f["status"]
    assert g(d, "stash", "list").count("my stash") == 1  # the stash is not carried twice
