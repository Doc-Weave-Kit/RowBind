# Build RowBind

[简体中文](BUILD.zh-CN.md) · [Import examples](IMPORT-GUIDE.md) · [Containers](CONTAINERS.md)

## Build offline from a source ZIP

Unpack the archive and open the directory containing the root pom.xml.
Use a full JDK 8, or a newer JDK supporting `javac --release 8`.
Set JAVA_HOME to the JDK root or place its java and javac on PATH.
No Git checkout, Maven, network, database or administrator access is required.

| Scope | Unix | Windows CMD | Output |
|---|---|---|---|
| Core only | `sh build.sh` | `build.bat` | `target/dist/core/` |
| Core and SQL Server adapter | `sh build.sh all` | `build.bat all` | `target/dist/all/` |

For all modules, supply an approved Java 8 Microsoft JDBC driver. Use a local file path.
Do not commit drivers or credentials.

```sh
export MSSQL_JDBC_JAR="/opt/java libs/mssql-jdbc-13.6.2.jre8.jar"
sh build.sh all
(cd target/dist/all && sha256sum -c SHA256SUMS)
```

On macOS use `shasum -a 256 -c SHA256SUMS`. The Windows CMD commands follow.

```bat
set "JAVA_HOME=C:\Java\jdk8"
set "MSSQL_JDBC_JAR=C:\Java libs\mssql-jdbc-13.6.2.jre8.jar"
build.bat all
```

PowerShell users can compare hashes against the manifest.

```powershell
$env:MSSQL_JDBC_JAR = 'C:\Java libs\mssql-jdbc-13.6.2.jre8.jar'
.\build.bat all
if ($LASTEXITCODE -ne 0) { throw 'RowBind build failed' }
Get-FileHash .\target\dist\all\*.jar -Algorithm SHA256
Get-Content .\target\dist\all\SHA256SUMS
```

## Artifacts and tests

- `rowbind-0.1.0-SNAPSHOT.jar` has no third-party dependencies.
- `rowbind-mssql-0.1.0-SNAPSHOT.jar` contains only the adapter. Bulk Copy also
  needs the core and the JDBC driver at runtime. Check visibility before using
  a Liberty shared driver and avoid duplicate driver copies.
- `SHA256SUMS` covers the JARs. The offline build reads module versions from
  the POMs. Each manifest records the version, UTC time and commit when known.
  A ZIP without Git metadata reports `unknown`. Reimported repositories report
  the internal commit. Timestamps can change hashes across builds.

Compilation uses clean staging directories. Test JVMs run against the packaged
JARs at 32 MiB. All-module builds also run adapter, cancellation and simulated
transaction checks. The launcher removes the SQL Server test URL from the child
environment. Verify real CCI writes, pool behavior, class loading and shutdown
separately. Check the exit status before consuming files. A failed build may
leave a previous successful output. Reserve output directories for the build
and run only one build per workspace.

## Maven and internal repositories

Configure an approved mirror in `~/.m2/settings.xml` or populate the local
plugin and dependency cache. Run these commands in order. The root project
does not aggregate the adapter.

```sh
mvn -B clean install
mvn -B -f rowbind-mssql/pom.xml clean package
```

Maven outputs go to `target/` and `rowbind-mssql/target/`. The adapter POM
transitively brings the core and driver. Exclude `com.microsoft.sqlserver:mssql-jdbc`
in applications with a visible container driver. The offline scripts install
no dependencies and publish no packages. Keep internal repositories and
credentials separate from public publishing.
