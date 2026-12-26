# 构建 RowBind

[English](BUILD.md) · [导入示例](IMPORT-GUIDE.zh-CN.md) · [容器配置](CONTAINERS.md)

## 内网或离线构建

解压源码 ZIP，进入包含 `build.sh`、`build.bat` 和根 `pom.xml` 的目录。
推荐完整 JDK 8。也可使用支持 `javac --release 8` 的较新完整 JDK。
`JAVA_HOME` 指向 JDK 根目录。未设置时脚本使用 PATH 中的 Java 和 javac。
不需要 Git、Maven、网络、数据库或管理员权限。

| 用途 | Linux、macOS、容器 | Windows CMD | 输出目录 |
|---|---|---|---|
| 普通读取、批量自行保存 | `sh build.sh` | `build.bat` | `target/dist/core/` |
| 同时构建 SQL Server 适配器 | `sh build.sh all` | `build.bat all` | `target/dist/all/` |

只有 `all` 模式需要提前准备企业批准的 Java 8 版 Microsoft JDBC 驱动。路径支持空格。
环境变量只填 JAR 路径，不填 JDBC URL。请勿把驱动或数据库凭据提交到仓库。

### Linux / macOS

```sh
export MSSQL_JDBC_JAR="/opt/java libs/mssql-jdbc-13.6.2.jre8.jar"
sh build.sh all
(cd target/dist/all && sha256sum -c SHA256SUMS)
```

macOS 可用 `shasum -a 256 -c SHA256SUMS`。只需核心库时不要设置驱动变量。

### Windows

CMD 中执行以下命令。

```bat
set "JAVA_HOME=C:\Java\jdk8"
set "MSSQL_JDBC_JAR=C:\Java libs\mssql-jdbc-13.6.2.jre8.jar"
build.bat all
```

PowerShell 中执行以下命令。将哈希与同目录下的 SHA256SUMS 逐项比较。

```powershell
$env:MSSQL_JDBC_JAR = 'C:\Java libs\mssql-jdbc-13.6.2.jre8.jar'
.\build.bat all
if ($LASTEXITCODE -ne 0) { throw 'RowBind build failed' }
Get-FileHash .\target\dist\all\*.jar -Algorithm SHA256
Get-Content .\target\dist\all\SHA256SUMS
```

## 产物与测试

- `rowbind-0.1.0-SNAPSHOT.jar` 是零第三方依赖的核心库。
- `rowbind-mssql-0.1.0-SNAPSHOT.jar` 只包含适配器。Bulk Copy 运行时同时需要核心库和驱动。Liberty 共享库已经提供驱动时，确认适配器可见该驱动，避免重复加载。
- `SHA256SUMS` 校验此次构建的 JAR。版本从各模块 POM 读取。清单包含版本、UTC 构建时间以及可用时的提交号。普通 ZIP 无 Git 历史时为 `unknown`。重新导入企业仓库后记录的是内部提交号。时间戳使重复构建可能产生不同哈希。

脚本用独立目录编译，在 32 MiB 测试堆上直接加载新 JAR 执行测试。
`all` 会额外验证驱动接口、取消和事务模拟。脚本对子进程移除 SQL Server 测试 URL，
不会连接真实数据库。任何失败均返回非零退出码。只在命令成功后取件，失败时旧目录可能仍有上次产物。
同一工作区不要并行运行多个构建。请保留输出目录给脚本专用。
生产环境仍需验证真实 CCI 写入、连接池、驱动类加载和 Liberty 停机。

## Maven 与企业仓库

Maven 路径需要可用的插件源或完整的本地缓存。内网可通过用户目录下的
`.m2/settings.xml` 配置公司镜像。在仓库根目录依次执行，根项目不会自动构建适配器。

```sh
mvn -B clean install
mvn -B -f rowbind-mssql/pom.xml clean package
```

Maven 的 JAR 分别位于 `target/` 和 `rowbind-mssql/target/`。
使用 Maven 引入适配器时，当前 POM 会传递引入核心库和驱动。若由容器提供驱动，
在应用依赖中排除 `com.microsoft.sqlserver:mssql-jdbc` 并确认运行时可见性。
纯 JDK 脚本不安装依赖，也不发布 Maven 包。不要把内部 GitHub 仓库或凭据配置成公开发布目标。
