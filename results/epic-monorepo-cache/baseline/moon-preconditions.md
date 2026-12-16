# moon pre-conditions for MRC-13 (measured 2026-12-05)

moon 2.6.8 (`@moonrepo/cli`), macOS, APFS. Scratch git repository with one
project whose `build` task writes a 512 MiB incompressible file to `dist/`.
The task appends a line to a log each time it really runs. Free space is
`df -k` after `sync`; idle noise over 5 s was about 30 MiB.

Workspace settings under test:

```yaml
experiments:
  casOutputsCache: true
cache:
  unstable_sharedWorktreeCache: true
```

| Check | Result |
| --- | --- |
| Default settings | outputs archived as `.moon/cache/outputs/<hash>.tar.gz`: a second full copy per checkout |
| Cold build in the main checkout | free space fell 565 MiB for a 512 MiB output: stored once, not twice |
| Same task in a git worktree | cache hit in 56 ms, no real build, free space fell 6 MiB |
| Same task in a second worktree | cache hit in 57 ms, no real build, free space fell 6 MiB |
| Where the store is | `blobs/` and `manifests/` exist only in the MAIN checkout's `.moon/cache`; each worktree keeps only `hashes`, `locks`, `outputs`, `states` |
| Editing a restored output | the store is unaffected; a later worktree restores the original bytes |
| Two worktrees building the SAME key at once | both exit 0, both really build (no cross-worktree build lock), a third worktree then restores it |
| Two worktrees building DIFFERENT keys at once | both exit 0 |
| Store moved outside the repository | `blobs` and `manifests` replaced by symlinks to an external directory: a new worktree hits the cache and new keys are written there |
| Task list for an agent | `moon query tasks` prints JSON (command, args, inputs, outputs per project) |

Not tested: a store shared between two separate CLONES (only worktrees of one
repository share), eviction (`cache.cas.maxSize`), Linux, and a real Cargo or
Gradle build. Both settings are marked experimental or unstable upstream.
