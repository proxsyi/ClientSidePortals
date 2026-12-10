#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."
build="$(mktemp -d "${TMPDIR:-/tmp}/portal-pip.XXXXXX")"
trap 'rm -r "$build"' EXIT
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -d "$build" \
    src/client/java/com/versyi/clientsideportals/pip/*.java \
    src/snapshotCheck/java/com/versyi/clientsideportals/pip/PortalViewGraphCheck.java
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$build" com.versyi.clientsideportals.pip.PortalViewGraphCheck
