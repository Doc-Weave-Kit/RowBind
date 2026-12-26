#!/bin/sh
# Run with: sh verify.sh [stress-row-count|wide]
set -eu
cd "$(dirname "$0")"
out=target/verify
mkdir -p "$out/classes"
find src/main/java src/test/java -name '*.java' > "$out/sources.txt"
if command -v javac >/dev/null 2>&1; then
    case "$(javac -version 2>&1)" in
        javac\ 1.8*) javac -encoding UTF-8 -d "$out/classes" @"$out/sources.txt" ;;
        *) javac --release 8 -encoding UTF-8 -d "$out/classes" @"$out/sources.txt" ;;
    esac
else
    # Minimal runtime images may ship jdk.compiler without the javac launcher or ct.sym.
    java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -encoding UTF-8 -d "$out/classes" @"$out/sources.txt"
fi
tmp=$(mktemp -d "$out/tmp.XXXXXXXX")
run_check() {
    java -Xmx32m -Djava.io.tmpdir="$tmp" -cp "$out/classes" "io.github.chrislee0.rowbind.$1" "${2:-}"
}
run_check RowBindTest
run_check ConcurrencyChecks
run_check PoolChecks
run_check WorkflowChecks
run_check StorageChecks
run_check NativeChecks
if [ "${1:-}" = wide ]; then
    java -Xms96m -Xmx96m -Djava.io.tmpdir="$tmp" -cp "$out/classes" io.github.chrislee0.rowbind.WideRead
elif [ "$#" -gt 0 ]; then
    run_check LargeRead "$1"
fi
# Fail if a fixture or a shared-string temporary file was left behind.
rmdir "$tmp"
