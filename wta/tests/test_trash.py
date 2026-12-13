"""MRC-45: the trash net, and close-out's offline check.

close-out, release, remove and prune never rmtree or drop a ref outright: each directory they
would delete is renamed into ``<trash-root>/<op-id>/`` and each ref they would delete is moved to
``refs/wta-trash/<op-id>/...``, with a manifest. A rename that would cross devices refuses.
Trash is never custody and never published. ``wta trash list``, ``wta trash restore <op-id>`` and
``wta prune --trash --older-than <days>`` manage it; only the last deletes.

    uv run --project wta pytest wta/tests -q -k trash
"""

from __future__ import annotations

import json
import os
import time
from pathlib import Path

import pytest

from .test_engine import W, assert_refused, g, ids, run, scratch_env  # noqa: F401 - scratch_env is autouse
from .test_regression_step2 import _exists, _named


@pytest.fixture()
def w(tmp_path: Path) -> W:
    return W(tmp_path)


def _trash(doc: dict) -> tuple[str, str]:
    t = doc["result"].get("trash")
    assert t and t.get("op_id") and t.get("root"), doc
    return t["op_id"], t["root"]


def _store_refs(store: Path, prefix: str = "refs/") -> dict[str, str]:
    out = g(store, "--git-dir", str(store), "for-each-ref", "--format=%(refname) %(objectname)", prefix)
    return dict(line.split() for line in out.splitlines() if line.strip())


def test_trash_remove_moves_the_checkout_and_its_registration_and_restore_returns_them(w: W) -> None:
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    (c / "build.cache").write_text("ignored but here\n")
    head = g(c, "rev-parse", "HEAD")
    doc = run(["remove", "--checkout", str(c), "--manifest", str(_manifest(w, c))])
    assert doc["outcome"] == "ok", doc
    op, root = _trash(doc)
    assert not c.exists()
    assert Path(root).is_dir() and not Path(root).is_relative_to(w.home("h1"))
    listed = run(["trash", "list", "--store", str(w.store)])
    assert listed["outcome"] == "ok" and op in [e["op_id"] for e in listed["result"]["ops"]], listed
    back = run(["trash", "restore", op, "--store", str(w.store)])
    assert back["outcome"] == "ok", back
    assert (c / "build.cache").read_text() == "ignored but here\n"
    assert g(c, "rev-parse", "HEAD") == head and g(c, "status", "--porcelain") == ""
    assert op not in [e["op_id"] for e in run(["trash", "list", "--store", str(w.store)])["result"]["ops"]]


def _manifest(w: W, c: Path) -> Path:
    m = w.tmp / "m.json"
    assert run(["manifest", "--root", str(c), "--out", str(m)])["outcome"] == "ok"
    return m


def test_trash_release_moves_namespace_refs_and_restore_puts_them_back(w: W) -> None:
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    w.commit("h1")
    g(c, "push", "-q", str(w.remote), "HEAD:refs/heads/h1")
    tip = g(c, "rev-parse", "HEAD")
    doc = run(["release", "--checkout", str(c)])
    assert doc["outcome"] == "ok", doc
    op, _ = _trash(doc)
    refs = _store_refs(w.store)
    assert "refs/heads/home/h1/main" not in refs
    assert refs.get(f"refs/wta-trash/{op}/refs/heads/home/h1/main") == tip, refs
    back = run(["trash", "restore", op, "--store", str(w.store)])
    assert back["outcome"] == "ok", back
    refs = _store_refs(w.store)
    assert refs.get("refs/heads/home/h1/main") == tip
    assert not any(r.startswith("refs/wta-trash/") for r in refs), refs
    assert (w.store / "wta" / "homes" / "h1.json").is_file(), "the home's record was not restored"


def test_trash_release_of_the_last_home_moves_the_store_and_restore_returns_it(w: W) -> None:
    w.add("h1")
    c = w.checkout("h1")
    doc = run(["release", "--checkout", str(c)])
    assert doc["outcome"] == "ok" and doc["result"]["store_removed"], doc
    op, root = _trash(doc)
    assert not w.store.exists()
    assert Path(root) == w.store.parent / "trash"
    back = run(["trash", "restore", op, "--root", root])
    assert back["outcome"] == "ok", back
    assert w.store.is_dir() and c.is_dir()
    assert g(c, "status", "--porcelain") == ""


def test_trash_close_out_moves_the_home_outside_itself_and_restore_returns_it(w: W) -> None:
    w.add("h1")
    w.add("h2")
    home = w.home("h1")
    doc = run(["close-out", "--home", str(home)])
    assert doc["outcome"] == "ok" and doc["result"]["removed"], doc
    op, root = _trash(doc)
    assert not home.exists() and not Path(root).is_relative_to(home)
    back = run(["trash", "restore", op, "--root", root])
    assert back["outcome"] == "ok", back
    assert w.checkout("h1").is_dir() and g(w.checkout("h1"), "status", "--porcelain") == ""
    assert "refs/heads/home/h1/main" in _store_refs(w.store)


def test_trash_prune_moves_the_registration(w: W) -> None:
    w.add("h1")
    w.add("h2")
    c = w.checkout("h2")
    import shutil
    shutil.rmtree(w.home("h2"))
    doc = run(["prune", "--store", str(w.store), "--gone", str(c)])
    assert doc["outcome"] == "ok" and doc["result"]["pruned"], doc
    op, _ = _trash(doc)
    assert len(list((w.store / "worktrees").iterdir())) == 1
    back = run(["trash", "restore", op, "--store", str(w.store)])
    assert back["outcome"] == "ok", back
    assert len(list((w.store / "worktrees").iterdir())) == 2


def test_trash_restore_refuses_an_occupied_path(w: W) -> None:
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    op, _ = _trash(run(["remove", "--checkout", str(c)]))
    c.mkdir(parents=True)
    (c / "new.txt").write_text("someone else's\n")
    doc = run(["trash", "restore", op, "--store", str(w.store)])
    assert_refused(doc, "WTA-TRASH-RESTORE-BLOCKED")
    assert (c / "new.txt").read_text() == "someone else's\n"
    assert op in [e["op_id"] for e in run(["trash", "list", "--store", str(w.store)])["result"]["ops"]]


def test_trash_a_rename_across_devices_refuses_and_changes_nothing(w: W, monkeypatch: pytest.MonkeyPatch) -> None:
    from wta import trash
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    monkeypatch.setattr(trash, "same_device", lambda a, b: False)
    doc = run(["remove", "--checkout", str(c)])
    assert_refused(doc, "WTA-TRASH-CROSS-DEVICE")
    assert c.is_dir() and g(c, "status", "--porcelain") == ""


def test_trash_refs_are_never_custody(w: W) -> None:
    """A trashed ref naming an unpushed commit never makes dropping that commit look safe."""
    w.add("h1")
    w.add("h2")  # the store is kept: only h1's namespace is dropped
    sha = w.commit("h1")
    g(w.tmp, "--git-dir", str(w.store), "update-ref", "refs/wta-trash/old-op/refs/heads/home/h1/main", sha)
    doc = run(["release", "--checkout", str(w.checkout("h1"))])
    assert_refused(doc, "WTA-WORK-UNPUSHED-BRANCH")
    assert _named(w.store, sha)


def test_trash_prune_trash_deletes_only_what_is_older_than_asked(w: W) -> None:
    w.add("h1")
    w.add("h2")
    w.add("h3")
    old, root = _trash(run(["remove", "--checkout", str(w.checkout("h1"))]))
    new, _ = _trash(run(["remove", "--checkout", str(w.checkout("h2"))]))
    m = Path(root) / old / "manifest.json"
    doc = json.loads(m.read_text())
    doc["created"] = time.time() - 20 * 86400
    m.write_text(json.dumps(doc))
    kept = run(["prune", "--trash", "--store", str(w.store)])  # default: older than 14 days
    assert kept["outcome"] == "ok", kept
    assert kept["result"]["deleted"] == [old], kept
    left = [e["op_id"] for e in run(["trash", "list", "--store", str(w.store)])["result"]["ops"]]
    assert left == [new], left
    gone = run(["prune", "--trash", "--store", str(w.store), "--older-than", "0"])
    assert gone["result"]["deleted"] == [new], gone
    assert not any(r.startswith("refs/wta-trash/") for r in _store_refs(w.store))


# ---------------------------------------------------------------------- close-out --check --offline


def _files(top: Path) -> list[str]:
    return sorted(str(Path(d, f).relative_to(top)) for d, _, fs in os.walk(top) for f in fs)


def test_trash_offline_check_asks_no_remote_and_counts_unconfirmed_as_at_risk(w: W) -> None:
    """--offline: no ls-remote, no fetch; a commit only a remote holds (not in the store) is at risk."""
    w.add("h1")
    w.add("h2")
    c = w.checkout("h1")
    w.commit("h1")
    g(c, "push", "-q", str(w.remote), "HEAD:refs/heads/elsewhere")  # published, but the store has no ref for it
    online = run(["close-out", "--home", str(w.home("h1")), "--check"])
    assert online["outcome"] == "ok", online
    packs = _files(w.store / "objects")
    g(w.tmp, "--git-dir", str(w.store), "config", "remote.origin.url", str(w.tmp / "no-such-remote.git"))
    offline = run(["close-out", "--home", str(w.home("h1")), "--check", "--offline"])
    assert_refused(offline, "WTA-WORK-UNPUSHED-BRANCH")
    assert _files(w.store / "objects") == packs, "the offline check wrote objects into the store"
    assert w.home("h1").is_dir()
    # DEF-MRC46-002: the case names the checkout holding the branch, and the remedy is filled.
    [case] = [c for c in offline["cases"] if c["id"] == "WTA-WORK-UNPUSHED-BRANCH"]
    assert str(w.home("h1")) in case["subject"], case
    assert "<checkout>" not in case["remedy"] and str(w.home("h1")) in case["remedy"], case


def test_trash_offline_needs_check(w: W) -> None:
    w.add("h1")
    assert_refused(run(["close-out", "--home", str(w.home("h1")), "--offline"]), "WTA-USAGE-INVALID")
    assert w.home("h1").is_dir()


def test_trash_list_reports_a_pending_journal(w: W) -> None:
    w.add("h1")
    j = w.store / "wta" / "journal.json"
    j.write_text(json.dumps({"verb": "release", "argv": ["release", "--store", str(w.store), "--home-id", "h1"],
                             "cwd": str(w.tmp), "pid": 1, "started": 0}) + "\n")
    doc = run(["list", "--store", str(w.store)])
    pending = doc["result"]["journal"]
    assert pending["case"] == "WTA-OP-INTERRUPTED" and pending["op"] == "release", doc
    assert pending["home_id"] == "h1" and pending["since"] == "1970-01-01T00:00:00Z", doc
    # read-only: list neither replays the journal nor leaves anything behind
    assert j.is_file() and w.home("h1").is_dir()
