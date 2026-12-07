#!/usr/bin/env bash
# A fixed-size APFS volume for the agentic-cache graph to be measured on.
#
#   test_graph/sources/agentic-cache/volume.sh create    # prints the mountpoint
#   AGENTIC_CACHE_VOLUME=<mountpoint> python3 test_graph/run-graphs.py --only agentic-cache
#   test_graph/sources/agentic-cache/volume.sh release
#
# Why: free space on the host volume is everybody's. Measured at the epic base
# with other agents' graphs running, it moved 48 MiB in an idle 11 s window; on
# this volume the same window reads 0 KiB and a 32 MiB write reads 32768 KiB.
# Fixed-size and not sparse, because a sparse image's free space is bounded by
# the disk backing it and reports the host after all.
#
# Why a script the OPERATOR runs and not a graph node: a mounted image is held
# by a helper process that outlives whatever attached it, and the test-graph
# executor treats a process that outlives its node as a leak. The volume
# belongs to whoever runs the graph.
#
# macOS only (hdiutil). Without it the graph measures on the host volume and
# its report says `volume.kind = shared`.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
dir="$(cd "$here/../.." && pwd)/build/agentic-cache-volume"
image="$dir/volume.dmg"
mnt="$dir/mnt"
size="${AGENTIC_CACHE_VOLUME_SIZE:-3g}"

mounted() { mount | grep -qF " on $(cd "$mnt" 2>/dev/null && pwd -P) ("; }

case "${1:-}" in
  create)
    command -v hdiutil >/dev/null || { echo "volume.sh: no hdiutil on this platform" >&2; exit 2; }
    mkdir -p "$mnt"
    if mounted; then
      echo "volume.sh: already mounted; release it first" >&2
      exit 1
    fi
    rm -f "$image"
    hdiutil create -size "$size" -fs APFS -type UDIF -volname agentic-cache -quiet "$image"
    hdiutil attach "$image" -mountpoint "$mnt" -nobrowse -owners on -quiet
    (cd "$mnt" && pwd -P)
    ;;
  release)
    if [ -d "$mnt" ] && mounted; then
      hdiutil detach "$mnt" -quiet || hdiutil detach "$mnt" -force -quiet
    fi
    rm -f "$image"
    rmdir "$mnt" 2>/dev/null || true
    rmdir "$dir" 2>/dev/null || true
    ;;
  *)
    echo "usage: volume.sh create|release" >&2
    exit 2
    ;;
esac
