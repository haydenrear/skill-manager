#!/bin/sh
# The one workflow of this example: check that the CLI was built.
set -eu
launcher="../cli/build/hello-mono"
if [ ! -x "$launcher" ]; then
  echo "workflow smoke: $launcher is not built" >&2
  exit 1
fi
echo "workflow smoke: ok"
