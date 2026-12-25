#!/bin/sh
# Exercise an ordinary application with an isolated Maven cache and just the core JAR.
set -eu
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
"${MVN:-mvn}" -B -ntp -Dmaven.repo.local="$tmp/repository" clean install
if [ -e "$tmp/repository/com/microsoft/sqlserver" ]; then
    echo "Core unexpectedly resolved a Microsoft SQL Server dependency" >&2
    exit 1
fi
set -- target/rowbind-*.jar
test "$#" -eq 1
cat > "$tmp/Plain.java" <<'JAVA'
import io.github.chrislee0.rowbind.RowBind;
import java.nio.file.Paths;
import java.util.List;

class Plain {
    static class Row { long id; }
    static long sum;
    static void save(List<Row> rows) throws Exception {
        for (Row row : rows) sum += row.id;
    }
    public static void main(String[] args) throws Exception {
        long count = RowBind.read(Paths.get(args[0]),Row.class).saveBatches(2,Plain::save);
        if (count != 3 || sum != 6) throw new AssertionError();
    }
}
JAVA
printf 'id\n1\n2\n3\n' > "$tmp/rows.csv"
javac -cp "$1" "$tmp/Plain.java"
java -cp "$1:$tmp" Plain "$tmp/rows.csv"
echo "Core-only import passed without resolving or loading mssql-jdbc"
