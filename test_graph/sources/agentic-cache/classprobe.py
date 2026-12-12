"""Attribute a home's bytes to the trees they share storage with.

`sources/lib/extentprobe.py` answers "which files of a TARGET tree share their
backing blocks with ONE reference tree". The agentic-cache graph asks that of
several references at once -- a worktree home's `venvs/` may be backed by the
project home it was cloned from, by the package cache uv materialized it out of,
or by a sibling worktree home -- and needs the UNION too, because "private to
this home" means shared with none of them, and that cannot be derived from the
per-reference totals (one file may be shared with two references).

So this imports the probe's own `index` and `measure` and calls them once per
reference and once over the union of every reference's keys. It adds no second
opinion about what sharing is: the syscalls, the unaddressable-extent rule, the
overlayfs hazard and the "a file the probe cannot answer about is a counted
error, never a quiet zero" rule are all the probe's.

Usage:
    classprobe.py --ref NAME=DIR [--ref NAME=DIR ...] --target NAME=DIR [...]

A reference or target directory that does not exist contributes an empty tree,
which is what an unprovisioned cache class is.

Output: one JSON object on stdout.
    {"platform": ..., "references": {NAME: {files, bytes, ...}},
     "targets": {NAME: {"files", "bytes", "measurableFiles", "measurableBytes",
                        "probeErrors", "sharedWith": {REF: bytes},
                        "sharedWithAny": bytes}},
     "errors": [first few distinct probe errors]}
"""
import json
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "lib"))
import extentprobe as ep  # noqa: E402


def _pairs(argv, flag):
    out = []
    for position, word in enumerate(argv):
        if word == flag and position + 1 < len(argv):
            name, _, path = argv[position + 1].partition("=")
            if not name or not path:
                raise SystemExit("classprobe: %s wants NAME=DIR, got %r"
                                 % (flag, argv[position + 1]))
            out.append((name, os.path.abspath(path)))
    return out


def main(argv):
    refs = _pairs(argv, "--ref")
    targets = _pairs(argv, "--target")
    if not targets:
        raise SystemExit("classprobe: no --target given")
    mounts = ep._mountinfo()
    errors = []

    indexed = {}
    union_inodes, union_extents = set(), set()
    union_hazard = None
    references = {}
    for name, path in refs:
        hazard = ep.device_scope_hazard(mounts, path)
        inodes, extents, stats, ref_errors = ep.index(path, hazard)
        indexed[name] = (inodes, extents, hazard)
        union_inodes |= inodes
        union_extents |= extents
        union_hazard = union_hazard or hazard
        errors.extend(ref_errors)
        references[name] = stats

    out_targets = {}
    for name, path in targets:
        target_hazard = ep.device_scope_hazard(mounts, path)
        union_stats, union_errors = ep.measure(
            path, union_inodes, union_extents, union_hazard or target_hazard)
        errors.extend(union_errors)
        shared_with = {}
        for ref_name, (inodes, extents, hazard) in indexed.items():
            stats, _ = ep.measure(path, inodes, extents, hazard or target_hazard)
            shared_with[ref_name] = stats["sharedBytes"]
        out_targets[name] = {
            "files": union_stats["files"],
            "bytes": union_stats["bytes"],
            "measurableFiles": union_stats["measurableFiles"],
            "measurableBytes": union_stats["measurableBytes"],
            "probeErrors": union_stats["probeErrors"],
            "sharedWith": shared_with,
            "sharedWithAny": union_stats["sharedBytes"],
        }

    distinct = []
    for error in errors:
        if error not in distinct:
            distinct.append(error)
    json.dump({"platform": sys.platform, "references": references,
               "targets": out_targets, "errors": distinct[:5]}, sys.stdout)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
