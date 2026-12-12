#!/bin/sh
# Build the hello-mono CLI into build/: the package and a launcher. Offline,
# and needs nothing but a POSIX shell (running the result needs python3).
set -eu
rm -rf build
mkdir -p build/lib
cp -R hello_mono build/lib/hello_mono
rm -rf build/lib/hello_mono/__pycache__
cat > build/hello-mono <<'LAUNCHER'
#!/bin/sh
here="$(cd "$(dirname "$0")" && pwd)"
PYTHONPATH="$here/lib${PYTHONPATH:+:$PYTHONPATH}" exec python3 -m hello_mono "$@"
LAUNCHER
chmod +x build/hello-mono
# Not an output and not an input: when this variable names a file, every REAL
# build appends a line to it. A cache hit runs no build and appends nothing,
# which is how a reader tells the two apart.
if [ -n "${HELLO_MONO_BUILD_LOG:-}" ]; then
  echo "built cli" >> "$HELLO_MONO_BUILD_LOG"
fi
echo "built build/hello-mono"
