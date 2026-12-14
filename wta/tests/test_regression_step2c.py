"""MRC-47: the step-2c review's engine reproductions (review.md §3 R2C-E1..E6 and its lower-severity
list), one regression each, plus the classes they belong to: the trash judges what it deletes,
every destructive act is journaled before its first step, a remote confirms only when it is
outside and plain, the fingerprint is taken before the load it guards.

Each test builds the reviewer's reproduction (results/epic-monorepo-cache/review/step-2c/repros/engine)
in tmp_path and drives the verb in-process. A second process or a slow window is replaced by a
deterministic seam, as in test_regression_step2b.py. They were committed failing on the 4ae9b7ba
engine before it was fixed.

    uv run --project wta pytest wta/tests -q -k 'regression or trash'
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import time
from pathlib import Path

import pytest

from wta import custody, fingerprint

from .test_engine import W, assert_refused, g, ids, run, scratch_env  # noqa: F401 - scratch_env is autouse
from .test_regression_step2 import _exists
from .test_regression_step2b import push_untracked


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def _held(store: Path, sha: str) -> bool:
    """Some ref outside the trash, or a registration's HEAD, of ``store`` still reaches ``sha``."""
    if not _exists(store, sha):
        return False
    refs = [r for r in g(store, "--git-dir", str(store), "for-each-ref", "--contains", sha,
                         "--format=%(refname)").split() if not r.startswith("refs/wta-trash/")]
    if refs:
        return True
    wroot = store / "worktrees"
    return any((a / "HEAD").read_text().strip() == sha for a in (wroot.iterdir() if wroot.is_dir() else []))


def _works(c: Path) -> bool:
    return subprocess.run(["git", "-C", str(c), "rev-parse", "--verify", "-q", "HEAD"],
                          capture_output=True).returncode == 0


def _trash(doc: dict) -> tuple[str, str]:
    t = doc["result"].get("trash")
    assert t and t.get("op_id") and t.get("root"), doc
    return t["op_id"], t["root"]


def _ops(doc: dict) -> list[str]:
    return [e["op_id"] for e in doc["result"]["ops"]]


def _published(w: W, hid: str) -> str:
    sha = w.commit(hid)
    push_untracked(w, w.checkout(hid), hid)
    return sha


class _FailOnce:
    """os.rename that fails once, for the first rename whose source matches ``pred``."""

    def __init__(self, monkeypatch: pytest.MonkeyPatch, pred) -> None:
        self.real = os.rename
        self.pred = pred
        self.fired = False
        monkeypatch.setattr(os, "rename", self)

    def __call__(self, src, dst, *a, **kw):
        if not self.fired and self.pred(Path(src), Path(dst)):
            self.fired = True
            raise OSError(13, "Permission denied (injected)", str(src))
        return self.real(src, dst, *a, **kw)


# ---------------------------------------------------------------------- R2C-E1


def test_regression_r2c_e1_close_out_refuses_a_namespace_branch_checked_out_outside_the_home(w: W) -> None:
    """R2C-E1-closeout-homeid-live-branch.sh: close-out --home H --home-id X trashed X's branch while a
    live worktree outside H had it checked out, and reported safe; that worktree was left unborn."""
    home = w.home("H")
    elsewhere = w.tmp / "elsewhere" / "wt"
    assert run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "X", "--path",
                str(elsewhere), "--home", str(home)])["outcome"] == "ok"
    assert run(["add", "--store", str(w.store), "--url", str(w.remote), "--home-id", "Y", "--path",
                str(home / "wt"), "--home", str(home)])["outcome"] == "ok"
    g(elsewhere, "commit", "-q", "--allow-empty", "-m", "LOCAL WORK")
    g(elsewhere, "push", "-q", str(w.remote), "HEAD:refs/heads/x-pushed")
    (elsewhere / "f").write_text("uncommitted staged edit\n")
    g(elsewhere, "add", "f")
    check = run(["close-out", "--home", str(home), "--home-id", "X", "--check"])
    assert_refused(check, "WTA-WT-BRANCH-CHECKED-OUT")
    assert any(str(elsewhere) in c["subject"] or str(elsewhere) in c["detail"] for c in check["cases"]), check
    doc = run(["close-out", "--home", str(home), "--home-id", "X"])
    assert_refused(doc, "WTA-WT-BRANCH-CHECKED-OUT")
    assert _works(elsewhere), "the live worktree outside the home lost its branch"
    assert home.is_dir()


def test_regression_r2c_e1_release_refuses_a_namespace_branch_another_worktree_has_checked_out(w: W) -> None:
    """The same class through release --store S --home-id X: X's branch is checked out by a worktree
    that is not X's recorded checkout."""
    w.add("h1")
    w.add("h2")
    other = w.tmp / "other-wt"
    g(w.tmp, "--git-dir", str(w.store), "worktree", "add", "-q", "--detach", str(other), "home/h1/main")
    g(other, "checkout", "-q", "home/h1/main", "--ignore-other-worktrees")
    assert run(["remove", "--checkout", str(w.checkout("h1"))])["outcome"] == "ok"
    doc = run(["release", "--store", str(w.store), "--home-id", "h1"])
    assert_refused(doc, "WTA-WT-BRANCH-CHECKED-OUT")
    assert _works(other)


# ---------------------------------------------------------------------- R2C-E2 / E2b: preconditions


def test_regression_r2c_e2_a_trash_root_inside_the_home_spelled_through_a_symlink_refuses(w: W) -> None:
    """R2C-E2-closeout-partial-act.sh: a --trash-root inside the home, spelled through a symlink, was
    compared unresolved with the resolved home; the act ran, then the home's rename failed."""
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    alias = w.tmp / "alias"
    alias.symlink_to(w.tmp)
    tr = alias / "homes" / "h1" / "tr"
    check = run(["close-out", "--home", str(w.home("h1")), "--trash-root", str(tr), "--check"])
    assert_refused(check, "WTA-OP-PRECONDITION-FAILED")
    doc = run(["close-out", "--home", str(w.home("h1")), "--trash-root", str(tr)])
    assert_refused(doc, "WTA-OP-PRECONDITION-FAILED")
    assert _works(w.checkout("h1")), "the checkout was broken by a partial close-out"
    assert (w.store / "wta" / "homes" / "h1.json").is_file()
    assert "refs/heads/home/h1/main" in g(w.tmp, "--git-dir", str(w.store), "for-each-ref", "--format=%(refname)")


@pytest.mark.skipif(hasattr(os, "geteuid") and os.geteuid() == 0, reason="root writes into a read-only directory")
def test_regression_r2c_e2b_check_is_unsafe_and_the_act_refuses_when_the_homes_parent_is_read_only(w: W) -> None:
    """R2C-E2b-closeout-partial-readonly-parent.sh: --check said safe; the act then moved the refs and
    registrations and failed renaming the home out of its read-only parent."""
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    parent = w.home("h1").parent
    os.chmod(parent, 0o555)
    try:
        check = run(["close-out", "--home", str(w.home("h1")), "--check"])
        assert_refused(check, "WTA-OP-PRECONDITION-FAILED")
        assert check["result"].get("verdict") != "safe", check
        doc = run(["close-out", "--home", str(w.home("h1"))])
        assert_refused(doc, "WTA-OP-PRECONDITION-FAILED")
    finally:
        os.chmod(parent, 0o755)
    assert _works(w.checkout("h1")), "the checkout was broken by a partial close-out"
    assert (w.store / "wta" / "homes" / "h1.json").is_file()


# ---------------------------------------------------------------------- R2C-E2 / E5: a failed step keeps its journal


def test_regression_r2c_e2_a_failed_home_move_keeps_the_journal_and_a_rerun_completes_the_act(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    home = w.home("h1")
    fail = _FailOnce(monkeypatch, lambda s, d: s == home)
    doc = run(["close-out", "--home", str(home)])
    assert fail.fired and doc["outcome"] != "ok", doc
    assert "WTA-OP-STEP-FAILED" in ids(doc), doc
    pending = run(["list", "--store", str(w.store)])["result"]["journal"]
    assert pending and pending.get("op") == "close-out", "the partial act left no journal"
    again = run(["close-out", "--home", str(home)])
    assert again["outcome"] == "ok", again
    assert "WTA-OP-INTERRUPTED" in ids(again), again
    assert not home.exists()
    assert run(["list", "--store", str(w.store)])["result"]["journal"] is None


def test_regression_r2c_e2_a_failed_home_move_can_be_abandoned_which_rolls_the_act_back(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    w.add("h1")
    w.add("h2")
    tip = _published(w, "h1")
    home = w.home("h1")
    _FailOnce(monkeypatch, lambda s, d: s == home)
    doc = run(["close-out", "--home", str(home)])
    assert doc["outcome"] != "ok", doc
    ab = run(["journal", "--store", str(w.store), "--abandon"])
    assert ab["outcome"] == "ok" and ab["result"]["abandoned"], ab
    assert _works(w.checkout("h1")), "abandoning did not roll the completed steps back"
    assert g(w.checkout("h1"), "rev-parse", "HEAD") == tip
    assert (w.store / "wta" / "homes" / "h1.json").is_file()
    assert run(["list", "--store", str(w.store)])["result"]["journal"] is None


def test_regression_r2c_e5_a_failed_step_of_release_keeps_the_journal_and_resume_completes(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """R2C-E5's second half: `journal()` treated every Stop as rolled back and deleted the journal of
    an act whose ref had already moved."""
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    c = w.checkout("h1")
    fail = _FailOnce(monkeypatch, lambda s, d: "items" in d.parts and s == c)
    doc = run(["release", "--checkout", str(c)])
    assert fail.fired and "WTA-OP-STEP-FAILED" in ids(doc), doc
    pending = run(["list", "--store", str(w.store)])["result"]["journal"]
    assert pending and pending.get("op") == "release", "the partial act left no journal"
    again = run(["release", "--checkout", str(c)])
    assert "WTA-OP-INTERRUPTED" in ids(again), again
    assert not c.exists()
    assert "refs/heads/home/h1/main" not in g(w.tmp, "--git-dir", str(w.store), "for-each-ref",
                                              "--format=%(refname)", "refs/heads/")
    assert run(["list", "--store", str(w.store)])["result"]["journal"] is None


def test_a_failed_step_after_the_checkout_moved_is_finished_by_journal_resume(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """Found by the MRC-47 property run (wta-failstep, seed 12): remove moved the checkout into the
    trash, then its registration's rename failed. Re-running `remove --checkout C` refuses
    WTA-NOT-INSTALLED (C is gone), so the remedy must not depend on C: `wta journal --resume`."""
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    c = w.checkout("h1")
    fail = _FailOnce(monkeypatch, lambda s, d: "items" in d.parts and "worktrees" in s.parts)
    doc = run(["remove", "--checkout", str(c)])
    assert fail.fired and "WTA-OP-STEP-FAILED" in ids(doc), doc
    assert "--resume" in json.dumps(doc), doc
    assert not c.exists()
    assert_refused(run(["remove", "--checkout", str(c)]), "WTA-NOT-INSTALLED")
    done = run(["journal", "--store", str(w.store), "--resume"])
    assert done["outcome"] == "ok" and done["result"]["resumed"] and done["result"]["pending"] is None, done
    assert "WTA-OP-INTERRUPTED" in ids(done), done
    assert str(c) not in g(w.tmp, "--git-dir", str(w.store), "worktree", "list", "--porcelain")
    assert run(["list", "--store", str(w.store)])["result"]["journal"] is None


# ---------------------------------------------------------------------- R2C-E3: print before load


@pytest.mark.parametrize("verb", ["remove", "release"])
def test_regression_r2c_e3_a_commit_between_the_load_and_the_print_is_judged(
        w: W, monkeypatch: pytest.MonkeyPatch, verb: str) -> None:
    """R2C-E3-remove-load-before-print.sh: the store was loaded (and judged) before the print was
    taken, so a commit made in between was in the print and passed the re-check."""
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    g(c, "checkout", "-q", "--detach")
    made: list[str] = []
    real = fingerprint.judged

    def writer_first(*a, **kw):
        if not made:
            g(c, "commit", "-q", "--allow-empty", "-m", "DETACHED WORK made mid-" + verb)
            made.append(g(c, "rev-parse", "HEAD"))
        return real(*a, **kw)

    monkeypatch.setattr(fingerprint, "judged", writer_first)
    doc = run([verb, "--checkout", str(c)])
    assert made, "the seam never ran"
    assert doc["outcome"] == "refused" or _held(w.store, made[0]), doc
    assert_refused(doc, "WTA-WORK-DETACHED-COMMITS")


# ---------------------------------------------------------------------- R2C-E4: publication trust


def _decoy_release(w: W, monkeypatch: pytest.MonkeyPatch, how: str) -> tuple[dict, str]:
    w.add("h1")
    sha = w.commit("h1")
    decoy = w.tmp / "decoy.git"
    g(w.tmp, "init", "-q", "--bare", str(decoy))
    st = str(w.store)
    if how == "uploadpack":
        g(w.tmp, "--git-dir", st, "remote", "add", "mirror", str(decoy))
        g(w.tmp, "--git-dir", st, "config", "remote.mirror.uploadpack", f"git-upload-pack {st} #")
    elif how == "ssh-command":
        fake = w.tmp / "fake-ssh"
        fake.write_text(f"#!/bin/sh\nexec git-upload-pack '{st}'\n")
        fake.chmod(0o755)
        g(w.tmp, "--git-dir", st, "remote", "add", "mirror", "ssh://localhost/srv/decoy.git")
        g(w.tmp, "--git-dir", st, "config", "core.sshCommand", str(fake))
    elif how == "git-ssh-env":
        fake = w.tmp / "fake-ssh"
        fake.write_text(f"#!/bin/sh\nexec git-upload-pack '{st}'\n")
        fake.chmod(0o755)
        g(w.tmp, "--git-dir", st, "remote", "add", "mirror", "ssh://git.example.invalid/srv/decoy.git")
        monkeypatch.setenv("GIT_SSH_COMMAND", str(fake))
    elif how == "ext":
        g(w.tmp, "--git-dir", st, "config", "protocol.ext.allow", "always")
        g(w.tmp, "--git-dir", st, "remote", "add", "mirror", f"ext::git %s {st}")
    return run(["release", "--checkout", str(w.checkout("h1"))]), sha


@pytest.mark.parametrize("how", ["uploadpack", "ssh-command", "git-ssh-env", "ext"])
def test_regression_r2c_e4_a_remote_with_a_transport_override_confirms_nothing(
        w: W, monkeypatch: pytest.MonkeyPatch, how: str) -> None:
    """R2C-E4-selfremote-uploadpack.sh: a decoy remote whose uploadpack served the store advertised
    the store's own heads, so release deleted the store holding an unpushed commit (ok, exit 0)."""
    doc, sha = _decoy_release(w, monkeypatch, how)
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert w.store.is_dir() and _held(w.store, sha)
    assert any("mirror" in c["detail"] for c in doc["cases"]), doc


@pytest.mark.parametrize("url", ["ssh://localhost/{p}", "ssh://127.0.0.1/{p}", "localhost:{p}",
                                 "ssh://{host}/{p}", "file://localhost{p}"])
def test_regression_r2c_e4_ssh_and_file_urls_naming_this_host_are_local(tmp_path: Path, url: str) -> None:
    import socket
    p = str(tmp_path / "x.git")
    u = url.format(p=p, host=socket.gethostname())
    assert custody._local_paths(u, tmp_path) == [Path(os.path.realpath(p))], u


def test_regression_r2c_e4_receivepack_and_vcs_overrides_are_untrusted(w: W) -> None:
    from wta.store import load
    w.add("h1")
    decoy = w.tmp / "decoy.git"
    g(w.tmp, "init", "-q", "--bare", str(decoy))
    g(w.tmp, "--git-dir", str(w.store), "remote", "add", "a", str(decoy))
    g(w.tmp, "--git-dir", str(w.store), "remote", "add", "b", str(decoy))
    g(w.tmp, "--git-dir", str(w.store), "config", "remote.a.receivepack", "git-receive-pack /elsewhere")
    g(w.tmp, "--git-dir", str(w.store), "config", "remote.b.vcs", "fake")
    st = load(w.store)
    assert custody._self_confirming(st, "a", custody.excluded_paths(st))
    assert custody._self_confirming(st, "b", custody.excluded_paths(st))
    assert custody._self_confirming(st, "origin", custody.excluded_paths(st)) == ""


# ---------------------------------------------------------------------- R2C-E5: a symlinked cross-device trash root


def test_regression_r2c_e5_a_trash_root_under_a_symlink_to_another_device_refuses(
        w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    """R2C-E5-xdev-symlinked-trash-root.sh: same_device lstat()ed the nearest existing ancestor, a
    symlink onto another filesystem, so the device check passed and the act failed with EXDEV half way.
    The other device is simulated: stat() of anything under ``other`` reports another st_dev."""
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    other = w.tmp / "other-device"
    other.mkdir()
    real_other = os.path.realpath(other)
    link = w.tmp / "other-disk"
    link.symlink_to(other)
    real_stat = os.stat

    def stat(p, *a, **kw):
        r = real_stat(p, *a, **kw)
        follow = kw.get("follow_symlinks", True)
        rp = os.path.realpath(p) if follow else os.path.abspath(p)
        if rp == real_other or rp.startswith(real_other + os.sep):
            t = list(r)
            t[2] = r.st_dev + 1
            return os.stat_result(t)
        return r

    monkeypatch.setattr(os, "stat", stat)
    doc = run(["release", "--checkout", str(w.checkout("h1")), "--trash-root", str(link / "tr")])
    assert_refused(doc, "WTA-TRASH-CROSS-DEVICE")
    assert _works(w.checkout("h1"))


# ---------------------------------------------------------------------- R2C-E6: restore judges its destination


def test_regression_r2c_e6_restore_into_a_store_a_later_op_removed_refuses_and_fabricates_nothing(w: W) -> None:
    """R2C-E6-restore-into-vanished-store.sh: restoring an older remove after a later release had
    removed the store made fake <store>/worktrees/... directories and reported ok; the real store's
    restore was then blocked."""
    w.add("h1")
    w.add("h2")
    op1, root = _trash(run(["remove", "--checkout", str(w.checkout("h1"))]))
    assert run(["release", "--store", str(w.store), "--home-id", "h1"])["outcome"] == "ok"
    op2, root2 = _trash(run(["release", "--checkout", str(w.checkout("h2"))]))
    assert not w.store.exists()
    early = run(["trash", "restore", op1, "--root", root])
    assert_refused(early, "WTA-TRASH-RESTORE-BLOCKED")
    assert not w.store.exists(), "restore fabricated directories at the removed store's path"
    back = run(["trash", "restore", op2, "--root", root2])
    assert back["outcome"] == "ok", back
    assert _works(w.checkout("h2"))
    # Found re-running the repro after the fix: the older remove, restored now, would put back a
    # worktree whose branch the later release of h1 took -- a checkout with no HEAD, reported ok.
    again = run(["trash", "restore", op1, "--root", root])
    if again["outcome"] == "ok":
        assert _works(w.checkout("h1")), "restore said ok, but the restored checkout has no HEAD"
    else:
        assert_refused(again, "WTA-TRASH-RESTORE-BLOCKED")
        assert "restore that first" in json.dumps(again), again
        assert not w.checkout("h1").exists()


def test_regression_r2c_e6_restore_refuses_a_store_that_is_not_the_one_recorded(w: W) -> None:
    w.add("h1")
    w.add("h2")
    op1, root = _trash(run(["remove", "--checkout", str(w.checkout("h1"))]))
    # The store is replaced by another repository at the same path.
    os.rename(w.store, w.tmp / "the-real-store.git")
    g(w.tmp, "clone", "-q", "--bare", str(w.remote), str(w.store))
    doc = run(["trash", "restore", op1, "--root", root])
    assert_refused(doc, "WTA-TRASH-RESTORE-BLOCKED")
    assert not (w.store / "worktrees").exists()


def test_regression_r2c_restore_keeps_the_current_reflog_of_a_re_created_ref(w: W) -> None:
    w.add("h1")
    w.add("h2")
    tip = _published(w, "h1")
    # A bare store keeps no reflog by default: give the branch one, so release has one to trash.
    old_log = w.store / "logs" / "refs" / "heads" / "home" / "h1" / "main"
    old_log.parent.mkdir(parents=True, exist_ok=True)
    old_log.write_text(f"{'0' * 40} {tip} t <t@t> 1700000000 +0000\tOLD HISTORY\n")
    op, _ = _trash(run(["release", "--checkout", str(w.checkout("h1"))]))
    g(w.tmp, "--git-dir", str(w.store), "update-ref", "--create-reflog", "-m", "RE-CREATED BY HAND",
      "refs/heads/home/h1/main", tip)
    log = w.store / "logs" / "refs" / "heads" / "home" / "h1" / "main"
    assert "RE-CREATED BY HAND" in log.read_text()
    back = run(["trash", "restore", op, "--store", str(w.store)])
    assert back["outcome"] == "ok", back
    text = log.read_text()
    assert "RE-CREATED BY HAND" in text, "restore overwrote the current reflog"
    assert "OLD HISTORY" in text, "the trashed reflog was not kept"


# ---------------------------------------------------------------------- the trash judges what it deletes


def _age(root: str, op: str, days: float = 20) -> None:
    m = Path(root) / op / "manifest.json"
    doc = json.loads(m.read_text())
    doc["created"] = time.time() - days * 86400
    m.write_text(json.dumps(doc))


def test_trash_prune_refuses_an_entry_holding_the_only_copy_of_a_commit_and_force_drops_it(w: W) -> None:
    w.add("h1")
    w.add("h2")
    sha = _published(w, "h1")
    op, root = _trash(run(["release", "--checkout", str(w.checkout("h1"))]))
    g(w.tmp, "--git-dir", str(w.remote), "update-ref", "-d", "refs/heads/h1")  # the remote no longer has it
    _age(root, op)
    doc = run(["prune", "--trash", "--store", str(w.store)])
    assert_refused(doc, "WTA-TRASH-HOLDS-WORK")
    [case] = [c for c in doc["cases"] if c["id"] == "WTA-TRASH-HOLDS-WORK"]
    assert op in case["subject"] and sha[:12] in case["detail"], case
    assert op in _ops(run(["trash", "list", "--store", str(w.store)])), "the entry holding work was deleted"
    assert _exists(w.store, sha)
    forced = run(["prune", "--trash", "--store", str(w.store), "--force"])
    assert forced["outcome"] == "ok", forced
    assert forced["result"]["deleted"] == [op], forced
    assert any(sha[:12] in json.dumps(d) for d in forced["result"]["dropped"]), forced
    assert op not in _ops(run(["trash", "list", "--store", str(w.store)]))


def test_trash_prune_refuses_an_entry_whose_trashed_checkout_holds_a_file_nowhere_else(w: W) -> None:
    w.add("h1")
    w.add("h2")
    op, root = _trash(run(["remove", "--checkout", str(w.checkout("h1"))]))
    items = json.loads((Path(root) / op / "manifest.json").read_text())["items"]
    [co] = [it for it in items if it.get("what") == "checkout"]
    (Path(root) / op / co["to"] / "late-notes.txt").write_text("written after the judgement\n")
    _age(root, op)
    doc = run(["prune", "--trash", "--store", str(w.store)])
    assert_refused(doc, "WTA-TRASH-HOLDS-WORK")
    assert "late-notes.txt" in json.dumps(doc["cases"]), doc
    assert op in _ops(run(["trash", "list", "--store", str(w.store)]))


def test_trash_list_shows_bytes_and_whether_each_entry_holds_unique_work(w: W) -> None:
    w.add("h1")
    w.add("h2")
    w.add("h3")
    clean, _ = _trash(run(["remove", "--checkout", str(w.checkout("h1"))]))
    sha = _published(w, "h2")
    held, _ = _trash(run(["release", "--checkout", str(w.checkout("h2"))]))
    g(w.tmp, "--git-dir", str(w.remote), "update-ref", "-d", "refs/heads/h2")
    doc = run(["trash", "list", "--store", str(w.store)])
    by = {e["op_id"]: e for e in doc["result"]["ops"]}
    assert by[clean]["bytes"] > 0 and by[held]["bytes"] >= 0, by
    assert by[clean]["holds_work"] is False, by[clean]
    assert by[held]["holds_work"] is True and sha[:12] in json.dumps(by[held]["work"]), by[held]


def test_trash_one_index_per_store_lists_every_trash_root_an_operation_used(w: W) -> None:
    w.add("h1")
    w.add("h2")
    _published(w, "h1")
    elsewhere = w.tmp / "my-trash"
    op, root = _trash(run(["release", "--checkout", str(w.checkout("h1")), "--trash-root", str(elsewhere)]))
    assert Path(root) == Path(os.path.realpath(elsewhere))
    listed = run(["trash", "list", "--store", str(w.store)])
    assert op in _ops(listed), listed
    _age(root, op)
    pr = run(["prune", "--trash", "--store", str(w.store)])
    assert op in pr["result"]["deleted"], pr


def test_trash_prune_store_touches_only_that_stores_entries(w: W) -> None:
    w.add("h1")
    w.add("h2")
    other = w.tmp / "stores" / "other.git"
    for hid in ("o1", "o2"):
        assert run(["add", "--store", str(other), "--url", str(w.remote), "--home-id", hid, "--path",
                    str(w.tmp / "ohomes" / hid / "repo")])["outcome"] == "ok"
    mine, root = _trash(run(["remove", "--checkout", str(w.checkout("h1"))]))
    theirs, root2 = _trash(run(["remove", "--checkout", str(w.tmp / "ohomes" / "o1" / "repo")]))
    assert root == root2  # one shared <store-root>/trash
    pr = run(["prune", "--trash", "--store", str(w.store), "--older-than", "0"])
    assert pr["result"]["deleted"] == [mine], pr
    assert theirs in _ops(run(["trash", "list", "--store", str(other)]))
    assert theirs not in _ops(run(["trash", "list", "--store", str(w.store)]))


def test_trash_prune_sweeps_a_stale_creating_dir_whose_pid_is_gone(w: W) -> None:
    w.add("h1")
    p = subprocess.Popen([sys.executable, "-c", "pass"])
    p.wait()
    stale = w.store.parent / f".{w.store.name}.wta-creating-{p.pid}-abc123"
    stale.mkdir()
    (stale / "HEAD").write_text("ref: refs/heads/main\n")
    live = w.store.parent / f".{w.store.name}.wta-creating-{os.getpid()}-def456"
    live.mkdir()
    doc = run(["prune", "--trash", "--store", str(w.store)])
    assert doc["outcome"] == "ok", doc
    assert not stale.exists() and str(stale) in doc["result"]["swept"], doc
    assert live.is_dir(), "a creating dir whose process is alive was swept"


def test_trash_an_unmanaged_bare_store_keeps_its_trash_under_its_own_git_dir(w: W) -> None:
    bare = w.tmp / "user" / "project.git"
    g(w.tmp, "clone", "-q", "--bare", str(w.remote), str(bare))
    wt = w.tmp / "user" / "wt"
    g(w.tmp, "--git-dir", str(bare), "worktree", "add", "-q", str(wt), "main")
    doc = run(["remove", "--checkout", str(wt)])
    assert doc["outcome"] == "ok", doc
    _, root = _trash(doc)
    assert Path(root).is_relative_to(Path(os.path.realpath(bare))), root
    assert not (w.tmp / "user" / "trash").exists()


# ---------------------------------------------------------------------- close-out --check --fast


def test_close_out_check_fast_skips_the_shared_cache_and_says_so(w: W) -> None:
    w.add("h1")
    w.add("h2")
    cache = w.home("h1") / "cache" / "venvs"
    cache.mkdir(parents=True)
    (cache / "x.py").write_text("x\n")
    full = run(["close-out", "--home", str(w.home("h1")), "--check", "--offline"])
    assert_refused(full, "WTA-HOME-OPERATOR-FILE")
    fast = run(["close-out", "--home", str(w.home("h1")), "--check", "--fast"])
    assert "WTA-CACHE-NOT-JUDGED" in ids(fast), fast
    assert "WTA-HOME-OPERATOR-FILE" not in ids(fast), fast
    assert fast["result"]["offline"] is True and fast["result"]["fast"] is True, fast
    assert_refused(run(["close-out", "--home", str(w.home("h1")), "--fast"]), "WTA-USAGE-INVALID")
    # MRC-48's skt status passes both: --offline beside --fast is a harmless redundancy.
    both = run(["close-out", "--home", str(w.home("h1")), "--check", "--fast", "--offline"])
    assert sorted(ids(both)) == sorted(ids(fast)), both


# ---------------------------------------------------------------------- the catalog (MRC-47 owns it for MRC-48)


def test_mrc47_cases_are_in_the_catalog() -> None:
    from wta.cases import CaseClass, WtaCase
    assert WtaCase.by_id("WTA-TRASH-HOLDS-WORK").case_class is CaseClass.REFUSAL
    assert WtaCase.by_id("WTA-OP-PRECONDITION-FAILED").case_class is CaseClass.REFUSAL
    assert WtaCase.by_id("WTA-CACHE-NOT-JUDGED").case_class is CaseClass.WARNING


def test_client_cases_carry_a_remedy_per_client() -> None:
    """R2C-C6: skt reads SKT_WTA, Java SKILL_MANAGER_WTA; each client's remedy names its own."""
    from wta.cases import ClientCase
    for c in ClientCase:
        assert set(c.remedies) == {"java", "skt"}, c
        assert c.remedy == c.remedies["skt"] and c.remedy_for("java") == c.remedies["java"]
        assert "SKILL_MANAGER_WTA" not in c.remedies["skt"], c
        assert "SKT_WTA" not in c.remedies["java"], c
    assert "SKT_WTA" in ClientCase.UNAVAILABLE.remedies["skt"]
    assert "SKILL_MANAGER_WTA" in ClientCase.UNAVAILABLE.remedies["java"]
    assert "SKT_WTA" in ClientCase.NOT_JSON.remedies["skt"]
    from pathlib import Path as _P
    java = (_P(__file__).resolve().parents[2] / "src/main/java/dev/skillmanager/wta/WtaCase.java").read_text()
    assert "remedyFor" in java and "remedySkt" in java
