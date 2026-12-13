"""MRC-45: the step-2b review's engine reproductions (review.md §3 R2B-E1..E9), one regression each.

Each test builds the reviewer's reproduction (results/epic-monorepo-cache/review/step-2b/repros/engine)
in tmp_path, drives the verb in-process, and asserts what NoSilentLoss requires: a refusal naming a
catalog case, or nothing lost. A slow remote or a second process is replaced by a deterministic
seam (a wrapped function runs the other writer at exactly the point the reviewer's timing hit).
They were committed failing on the 5066c2e0 engine before it was fixed.

    uv run --project wta pytest wta/tests -q -k regression

Same scaffolding as test_engine.py (tmp_path, HOME and GIT_CONFIG_GLOBAL pointed there).
"""

from __future__ import annotations

import json
import os
import subprocess
from pathlib import Path

import pytest

from wta import custody, git
from wta.cli import as_json

from .test_engine import W, assert_refused, g, ids, run, scratch_env  # noqa: F401 - scratch_env is autouse
from .test_regression_step2 import _exists, _named


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def _admin(c: Path) -> Path:
    text = (c / ".git").read_text().strip()
    return Path(text[len("gitdir:"):].strip())


def push_untracked(w: W, c: Path, branch: str) -> None:
    """Publish HEAD as ``branch`` on the remote WITHOUT a local remote-tracking ref: since git
    2.55 a push to a URL that matches a configured remote also updates
    `refs/remotes/<remote>/<branch>` (CI's git 2.56.1 does), which would hold the commit locally."""
    g(c, "push", "-q", str(w.remote), f"HEAD:refs/heads/{branch}")
    for ref in g(c, "for-each-ref", "--format=%(refname)", f"refs/remotes/*/{branch}").split():
        g(c, "update-ref", "-d", ref)


def _after_judgement(monkeypatch: pytest.MonkeyPatch, writer) -> list[bool]:
    """A non-wta writer runs while the verb waits on its remote: right after the engine asked
    the remotes what they hold (the reviewer's 5 s upload-pack), before anything is deleted."""
    real = custody.confirmed_published
    fired: list[bool] = []

    def slow_remote(store, *a, **kw):
        out = real(store, *a, **kw)
        if not fired:
            fired.append(True)
            writer()
        return out

    monkeypatch.setattr(custody, "confirmed_published", slow_remote)
    return fired


# ---------------------------------------------------------------------- R2B-E1: a remote inside what is judged


@pytest.mark.parametrize("where", ["store", "checkout"])
def test_regression_r2b_e1_a_remote_inside_what_is_judged_confirms_nothing(w: W, where: str) -> None:
    """r1-selfremote.sh: `git remote add mirror <store>`; release of the only home removed the
    store with an unpushed commit, ok, exit 0. A remote at the checkout being removed is the same."""
    w.add("h1")
    sha = w.commit("h1")
    target = w.store if where == "store" else w.checkout("h1")
    g(w.tmp, "--git-dir", str(w.store), "remote", "add", "mirror", str(target))
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert w.store.is_dir() and _named(w.store, sha), "release removed the only copy of an unpushed commit"


def test_regression_r2b_e1_a_file_url_into_the_home_confirms_nothing(w: W) -> None:
    """The same remote spelled file://, for close-out of the home that holds the checkout."""
    w.add("h1")
    sha = w.commit("h1")
    g(w.tmp, "--git-dir", str(w.store), "remote", "add", "mirror", f"file://{w.checkout('h1')}")
    doc = run(["close-out", "--home", str(w.home("h1"))])
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert w.home("h1").is_dir() and _named(w.store, sha)


# ---------------------------------------------------------------------- R2B-E2: judge, then act on the same state


def test_regression_r2b_e2_close_out_refuses_a_file_and_commit_written_while_it_judged(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """r2-closeout-toctou.sh: a file and a commit made in the worktree while close-out waited on
    the remote were deleted with the home, reported ok."""
    w.add("h1")
    c = w.checkout("h1")
    made: dict[str, str] = {}

    def writer() -> None:
        (c / "NOTES.txt").write_text("operator notes written mid-close-out\n")
        g(c, "commit", "-q", "--allow-empty", "-m", "committed mid-close-out")
        made["sha"] = g(c, "rev-parse", "HEAD")

    fired = _after_judgement(monkeypatch, writer)
    doc = run(["close-out", "--home", str(w.home("h1"))])
    assert fired, "the writer ran"
    assert_refused(doc, "WTA-CHANGED-DURING-OP")
    assert (c / "NOTES.txt").is_file(), "close-out deleted a file written after its judgement"
    assert _named(w.store, made["sha"]), "close-out lost a commit made after its judgement"


def test_regression_r2b_e2_release_refuses_a_commit_made_while_it_judged(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """r3-release-toctou.sh: release deleted a namespace ref holding a commit made while it waited
    on the remote; `update-ref -d` ran without the judged old value."""
    w.add("h1")
    w.add("h2")  # the store is kept: another home uses it
    c = w.checkout("h1")
    w.commit("h1")
    push_untracked(w, c, "h1")
    made: dict[str, str] = {}

    def writer() -> None:
        g(c, "commit", "-q", "--allow-empty", "-m", "committed mid-release")
        made["sha"] = g(c, "rev-parse", "HEAD")

    fired = _after_judgement(monkeypatch, writer)
    doc = run(["release", "--checkout", str(c)])
    assert fired, "the writer ran"
    assert_refused(doc, "WTA-CHANGED-DURING-OP")
    assert _named(w.store, made["sha"]), "release lost a commit made after its judgement"


def test_regression_r2b_e2_release_of_the_last_home_refuses_a_ref_made_while_it_judged(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """A non-wta writer adds a NEW ref to the store mid-judgement; removing the store would drop it."""
    w.add("h1")
    c = w.checkout("h1")
    made: dict[str, str] = {}

    def writer() -> None:
        g(c, "commit", "-q", "--allow-empty", "-m", "kept on a new ref")
        made["sha"] = g(c, "rev-parse", "HEAD")
        g(c, "update-ref", "refs/heads/keep-me", made["sha"])
        g(c, "reset", "-q", "--hard", "HEAD~1")

    fired = _after_judgement(monkeypatch, writer)
    doc = run(["release", "--checkout", str(c)])
    assert fired, "the writer ran"
    assert_refused(doc, "WTA-CHANGED-DURING-OP")
    assert w.store.is_dir() and _named(w.store, made["sha"])


# ---------------------------------------------------------------------- R2B-E3: gitlinks are judged


def _gitlinked_remote(w: W, gitmodules: bool) -> tuple[Path, Path]:
    """An upstream whose tree has a gitlink at lib/ (with or without .gitmodules), and lib's repo."""
    lib = w.tmp / "lib"
    g(w.tmp, "init", "-q", "-b", "main", str(lib))
    g(lib, "commit", "-q", "--allow-empty", "-m", "lib init")
    up = w.tmp / "up-gl"
    g(w.tmp, "clone", "-q", str(w.remote), str(up))
    sha = g(lib, "rev-parse", "HEAD")
    g(up, "update-index", "--add", "--cacheinfo", f"160000,{sha},lib")
    if gitmodules:
        (up / ".gitmodules").write_text(f'[submodule "lib"]\n\tpath = lib\n\turl = {lib}\n')
        g(up, "add", ".gitmodules")
    g(up, "commit", "-q", "-m", "gitlink lib")
    g(up, "push", "-q", "origin", "HEAD:main")
    return lib, up


@pytest.mark.parametrize("gitmodules", [False, True], ids=["no-gitmodules", "uninitialised"])
@pytest.mark.parametrize("verb", ["close-out", "remove"])
def test_regression_r2b_e3_a_repo_at_a_gitlink_path_is_judged(w: W, gitmodules: bool, verb: str) -> None:
    """r4-gitlink-nested.sh / r4b-gitmodules-uninit.sh: a clone at a gitlink path, with private
    work on a side branch, is invisible to `git status`; close-out deleted it with the home."""
    lib, _ = _gitlinked_remote(w, gitmodules)
    w.add("h1")
    c = w.checkout("h1")
    g(c, "clone", "-q", str(lib), str(c / "lib"))
    g(c / "lib", "switch", "-q", "-c", "private")
    g(c / "lib", "commit", "-q", "--allow-empty", "-m", "PRIVATE WORK in nested repo")
    private = g(c / "lib", "rev-parse", "private")
    g(c / "lib", "switch", "-q", "main")
    assert g(c, "status", "--porcelain", "--ignored", "--untracked-files=all") == ""
    if verb == "close-out":
        doc = run(["close-out", "--home", str(w.home("h1"))])
    else:
        doc = run(["remove", "--checkout", str(c)])
    assert doc["outcome"] == "refused", doc
    assert {"WTA-WORK-NESTED-REPO", "WTA-WT-SUBMODULE"} & set(ids(doc)), doc
    assert _exists(c / "lib" / ".git", private), "the nested repo's private work is gone"


# ---------------------------------------------------------------------- R2B-E4: nothing acts before the lock


def test_regression_r2b_e4_a_failed_create_never_removes_a_store_another_process_filled(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """r5-create-race.sh: `wta add` created the store and fetched before taking its lock; while the
    fetch hung, `wta adopt` carried a clone (the only copy of a commit) into that store; the failed
    fetch's rollback rmtree'd the store."""
    clone = w.tmp / "clone"
    g(w.tmp, "clone", "-q", str(w.remote), str(clone))
    g(clone, "commit", "-q", "--allow-empty", "-m", "ONLY COPY OF THIS WORK")
    work = g(clone, "rev-parse", "HEAD")
    p = w.tmp / "P.git"
    real = git.run
    fired: list[dict] = []

    def hanging_fetch(args, cwd=None, stdin=None, **kw):
        if "fetch" in args and not fired:
            fired.append(as_json(["adopt", str(clone), "--store", str(p), "--home-id", "h2"]))
            return git.Result(["git", *args], 128, "", "ssh: unreachable (simulated)")
        return real(args, cwd, stdin, **kw)

    monkeypatch.setattr(git, "run", hanging_fetch)
    doc = as_json(["add", "--store", str(p), "--url", str(w.remote), "--home-id", "h1",
                   "--path", str(w.tmp / "H1" / "wt")])
    assert fired, "the concurrent adopt ran"
    assert doc["outcome"] != "ok", doc
    assert g(clone, "rev-parse", "HEAD") == work, "the adopted clone no longer answers"
    assert _named(p, work), "the only copy of the clone's commit went with the rolled-back store"


# ---------------------------------------------------------------------- R2B-E5: adopt's resume is judged under the lock


def test_regression_r2b_e5_a_stray_swap_dir_never_drops_a_registration_unjudged(w: W) -> None:
    """r6-resume-swap.sh: a stray `.wta-adopting.git` and an unreadable admin HEAD; adopt rmtree'd
    the admin directory with no lock and no custody check, losing a reflog-only detached commit."""
    w.add("h1")
    c = w.checkout("h1")
    g(c, "checkout", "-q", "--detach")
    g(c, "commit", "-q", "--allow-empty", "-m", "DETACHED WORK")
    d = g(c, "rev-parse", "HEAD")
    admin = _admin(c)
    (admin / "HEAD").write_text("garbage\n")
    (c / ".wta-adopting.git").mkdir()
    doc = run(["adopt", str(c), "--store", str(w.store), "--home-id", "h1"])
    assert doc["outcome"] == "refused", doc
    assert admin.is_dir() and d in (admin / "logs" / "HEAD").read_text(), "the registration's reflog is gone"
    assert (c / ".git").is_file(), "the worktree's .git file was replaced"


def test_regression_r2b_e5_a_clone_beside_a_stray_swap_dir_is_refused_not_a_fault(w: W) -> None:
    """MRC-45 property run (fs_stray_swap_dir): a clone whose .git is a directory and beside it an
    operator's `.wta-adopting.git` -- the swap's rename hit ENOTEMPTY, an internal fault."""
    w.add("h1")
    d = w.tmp / "clone"
    g(w.tmp, "clone", "-q", str(w.remote), str(d))
    (d / ".wta-adopting.git").mkdir()
    (d / ".wta-adopting.git" / "notes.md").write_text("operator notes\n")
    doc = run(["adopt", str(d), "--store", str(w.store), "--home-id", "h9"])
    assert_refused(doc, "WTA-ADOPT-CANNOT-CARRY")
    assert (d / ".git").is_dir() and (d / ".wta-adopting.git" / "notes.md").read_text() == "operator notes\n"


# ---------------------------------------------------------------------- R2B-E6: the journal is replayed where it was written


def test_regression_r2b_e6_a_relative_journal_never_replays_against_another_cwd(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """r7-journal-relative.sh: `cd A && wta release --checkout repos/repo` killed mid-act; a later
    verb run from B replayed it against B and released B's checkout."""
    w.add("h1")
    w.add("h2")
    j = w.store / "wta" / "journal.json"
    j.write_text(json.dumps({"verb": "release", "argv": ["release", "--checkout", "repos/repo"], "pid": 1,
                             "started": 0}) + "\n")
    monkeypatch.chdir(w.home("h2"))
    run(["prune", "--store", str(w.store)])
    assert w.checkout("h2").is_dir(), "the journal's relative path was resolved against another home"
    assert "h2" in g(w.tmp, "--git-dir", str(w.store), "for-each-ref", "--format=%(refname)", "refs/heads/home/")


def test_regression_r2b_e6_the_journal_records_absolute_paths(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """A verb given a relative path journals it absolute, so its replay acts on the same checkout."""
    from wta import ops
    w.add("h1")
    w.add("h2")
    monkeypatch.chdir(w.home("h1"))
    seen: list[dict] = []
    real = ops.journal

    def peek(store, verb, argv):
        cm = real(store, verb, argv)

        class _Peek:
            def __enter__(self):
                out = cm.__enter__()
                seen.append(json.loads((store.common / "wta" / "journal.json").read_text()))
                return out

            def __exit__(self, *exc):
                return cm.__exit__(*exc)

        return _Peek()

    monkeypatch.setattr(ops, "journal", peek)
    doc = run(["remove", "--checkout", "repos/repo"])
    assert doc["outcome"] == "ok", doc
    assert seen, "remove journaled nothing"
    argv = seen[0]["argv"]
    assert argv[argv.index("--checkout") + 1] == str(w.checkout("h1")), argv


# ---------------------------------------------------------------------- R2B-E7/E8: move-detect --repair


def _moved_locked(w: W) -> tuple[Path, Path]:
    w.add("h1")
    c = w.checkout("h1")
    g(w.tmp, "--git-dir", str(w.store), "worktree", "lock", "--reason", "on removable media", str(c))
    bk = w.tmp / "bk"
    bk.mkdir()
    subprocess.run(["cp", "-R", str(c), str(bk / "backup-copy")], check=True)
    os.rename(w.home("h1"), w.tmp / "media.unmounted")
    return c, bk


def test_regression_r2b_e7_move_detect_repair_refuses_a_locked_registration(w: W) -> None:
    """r8-locked-relink.sh: a locked worktree on unmounted media; repair re-linked its registration
    to an old backup copy. The catalog says WT-LOCKED refuses move."""
    c, bk = _moved_locked(w)
    admin = w.store / "worktrees" / "repo"
    before = (admin / "gitdir").read_text()
    doc = run(["move-detect", "--store", str(w.store), "--search", str(bk), "--repair"])
    assert_refused(doc, "WTA-WT-LOCKED")
    assert (admin / "gitdir").read_text() == before


def test_regression_r2b_e8_relink_verifies_the_registration_names_the_new_directory(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """relink's post-check asked git from the new directory, which reads the .git FILE (already
    pointing at the admin dir): it passed whether or not admin/gitdir was rewritten."""
    w.add("h1")
    c = w.checkout("h1")
    new = w.tmp / "moved" / "repo"
    new.parent.mkdir()
    os.rename(c, new)
    real = os.replace

    def lost_write(src, dst, *a, **kw):
        if Path(dst).name == "gitdir":
            Path(src).unlink()
            return None
        return real(src, dst, *a, **kw)

    monkeypatch.setattr(os, "replace", lost_write)
    doc = as_json(["move-detect", "--store", str(w.store), "--search", str(w.tmp / "moved"), "--repair"])
    regs = doc["result"].get("registrations", [])
    assert not any(r.get("repaired") for r in regs), doc
    assert doc["outcome"] == "error" and "WTA-OP-STEP-FAILED" in ids(doc), doc


# ---------------------------------------------------------------------- R2B-E9: ls-remote --, and no wedged store


def test_regression_r2b_e9_a_remote_name_is_never_an_option(w: W) -> None:
    """`git ls-remote --heads --tags <name>` without `--`: a remote named `--upload-pack=<cmd>`
    ran <cmd>."""
    w.add("h1")
    marker = w.tmp / "pwned"
    evil = w.tmp / "evil.sh"
    evil.write_text(f"#!/bin/sh\ntouch {marker}\nexit 1\n")
    evil.chmod(0o755)
    g(w.tmp, "--git-dir", str(w.store), "config", f"remote.--upload-pack={evil}.url", str(w.remote))
    run(["release", "--checkout", str(w.checkout("h1"))])
    assert not marker.exists(), "a remote's name was passed to git as an option"


def test_regression_r2b_e9_a_finished_close_out_journal_never_wedges_the_store(w: W) -> None:
    """A close-out killed after its last store step left a journal naming a home that is gone;
    every later verb on the store replayed it, met WTA-NOT-INSTALLED, and refused."""
    w.add("h1")
    w.add("h2")
    j = w.store / "wta" / "journal.json"
    j.write_text(json.dumps({"verb": "close-out", "argv": ["close-out", "--home", str(w.tmp / "gone-home")],
                             "pid": 1, "started": 0}) + "\n")
    doc = run(["remove", "--checkout", str(w.checkout("h2"))])
    assert doc["outcome"] == "ok", doc
    assert "WTA-OP-INTERRUPTED" in ids(doc)
    assert not j.exists()


def test_regression_r2b_e9_an_unfinishable_journal_can_be_abandoned(w: W) -> None:
    """A journal whose replay refuses (its checkout now holds work) is abandoned explicitly; the
    abandoned journal is kept in the trash, and the store works again."""
    w.add("h1")
    w.add("h2")
    (w.checkout("h1") / "notes.md").write_text("operator notes\n")
    j = w.store / "wta" / "journal.json"
    j.write_text(json.dumps({"verb": "remove", "argv": ["remove", "--checkout", str(w.checkout("h1"))],
                             "pid": 1, "started": 0}) + "\n")
    assert run(["remove", "--checkout", str(w.checkout("h2"))])["outcome"] == "refused"
    doc = run(["journal", "--store", str(w.store), "--abandon"])
    assert doc["outcome"] == "ok", doc
    assert not j.exists()
    assert run(["remove", "--checkout", str(w.checkout("h2"))])["outcome"] == "ok"
    assert (w.checkout("h1") / "notes.md").read_text() == "operator notes\n"
