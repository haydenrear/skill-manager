#!/usr/bin/env bash
# R2D-C4 (doc/remedy): the Java client's SKM-WTA-TIMEOUT remedy tells a skill-manager user to run
# `skt wta <verb> ...` -- the other client's command (skt may not be installed; and skt's passthrough has no
# timeout, R2D-C3). gen_catalog.py's lint rejects only the other client's VARIABLE (SKT_WTA vs
# SKILL_MANAGER_WTA), not its command. Exits non-zero when a java remedy names skt.
S=/private/tmp/claude-501/s/781985507452/scratchpad/review2d-clients
hits=$(PYTHONPATH=$S/sm/wta/src /opt/homebrew/bin/python3 -c '
from wta import cases
import enum
for v in vars(cases).values():
    if isinstance(v, type) and issubclass(v, enum.Enum):
        for m in v:
            r = getattr(m, "remedies", None)
            if isinstance(r, dict) and "skt " in r.get("java", ""): print(m.id, "java remedy:", r["java"])')
echo "$hits"; [ -z "$hits" ]
