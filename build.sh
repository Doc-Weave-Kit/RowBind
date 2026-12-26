#!/bin/sh
set -eu
# Resolve a relative driver path against the caller's directory, even outside the checkout.
if [ -n "${MSSQL_JDBC_JAR:-}" ]; then
    case "$MSSQL_JDBC_JAR" in /*) ;; *) export MSSQL_JDBC_JAR="$PWD/$MSSQL_JDBC_JAR";; esac
fi
cd "$(dirname "$0")"
if [ -n "${JAVA_HOME:-}" ]; then
    if [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
        echo "JAVA_HOME must point to a full JDK with java and javac" >&2
        exit 1
    fi
    PATH="$JAVA_HOME/bin:$PATH"
    export PATH
fi
if [ -z "${GITHUB_SHA:-}" ] && [ -e .git ] && command -v git >/dev/null 2>&1; then
    GITHUB_SHA=$(git rev-parse --verify HEAD 2>/dev/null || :)
    export GITHUB_SHA
fi
mkdir -p target/launcher
javac -proc:none -encoding UTF-8 -d target/launcher tools/Build.java
exec java -cp target/launcher Build "$@"
