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

## GitHub Actions 下载 JAR

### 企业内网 GitHub Enterprise Server

1. 在获准的内部仓库中导入源码。提交前将 [ghes-build.yml](ci/ghes-build.yml) 复制为
   `.github/workflows/build.yml`，替换公共云版本。内网完全隔离时，先移除内部副本的
   `.github/workflows/verify.yml` 或将其改为内网 Runner 和已安装的 JDK。原文件使用公共 Runner 和 setup-java。
2. 确认管理员启用了 Actions 和 Artifact 存储。将模板中 `runs-on` 改为企业已授权的
   Linux Runner 标签。默认示例要求同时匹配 `self-hosted`、`linux`、`rowbind`。
   Runner 需有 JDK 8、Git、sh 和 sha256sum。只在受信任的仓库和提交上使用自托管 Runner。
3. 模板使用 `actions/checkout@v4` 和 `actions/upload-artifact@v3` 作为 GHES 示例。
   请按服务器版本和白名单替换为公司已同步的 Action 与版本。离线打包脚本本身无需下载工具，
   但 Runner 仍需能访问企业 GitHub 和内部产物存储。
4. 如需适配器，将仓库 Actions 变量 `MSSQL_JDBC_JAR` 设置为 Runner 本地驱动的绝对路径，
   例如 `/opt/jdbc/mssql-jdbc-13.6.2.jre8.jar`。也可以在 Runner 的服务环境中设置同名变量。
   不要填开发电脑的文件路径。
5. 将工作流提交到默认分支。在 **Actions → Build RowBind offline → Run workflow**
   选择 `core` 或 `all`。成功后打开该次运行，在 **Artifacts** 下载
   `rowbind-模块-提交号`，解压并核对 SHA256SUMS。模板默认保留 14 天，实际期限受企业策略限制。

无 Actions、无可用 Runner 或企业禁止上传构建产物时，可直接在获准的开发机或内部 CI
使用上述离线脚本。企业有内网 Nexus 或 Artifactory 时，可将审核通过的产物按内部流程入库。
普通仓库写权限并不自动赋予 Runner、包仓库或公开发布权限。

### GitHub.com 公共 Runner

[build.yml](../.github/workflows/build.yml) 在推送 main 或 `v*` 标签时自动打包两个模块。
在 **Actions → Build RowBind JARs → Run workflow** 手动运行时，默认只生成核心库。
`all` 按适配器 POM 里的版本通过 Maven 获取编译驱动。Linux 任务上传 JAR 和校验文件，
Windows 任务单独检查 `build.bat core`。工作流不上传驱动，不自动发布 Release 或 Maven Central。
GitHub Enterprise Cloud 若限制外部下载，也应选用内网模板并调整 Action 版本。

## 独立源码包

`all` 模式额外生成 `rowbind-mssql-standalone-sources.zip`，包含 Core 和 MSSQL 模块的全部生产 Java 源码及许可证。解压后将 `io/` 目录复制到项目的 `src/main/java`，并使用项目已有的兼容 Microsoft JDBC 驱动。源码包不包含编译产物、测试或 JDBC 驱动。合并源码会在发布前重新编译，ZIP 的哈希也会写入 `SHA256SUMS`。GitHub Actions 的 Artifacts 中可下载此文件。
