# 流式读取 API

[字段映射和转换](../README.zh-CN.md) · [English](API.md) · [性能验证](../benchmarks/README.md)

所有读取入口共用同步游标。每个读取器限单线程使用，切换工作表前应结束或关闭当前游标。库负责内部文件流、ZIP 和临时文件，不启动后台线程。

```java
import io.github.chrislee0.rowbind.*;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CancellationException;

class Import {
    static void run(Path file, AtomicBoolean stop) throws Exception {
        RowBind<RowView> input = RowBind.raw(file)
            .sharedStrings(RowBind.Storage.AUTO, 1L << 20)
            .cancellationCheck(() -> {
                if (stop.get()) throw new CancellationException();
            });
        try (RowCursor<RowView> rows = input.cursor()) {
            while (rows.hasNext()) {
                RowView row = rows.next();
                long id = row.longValue(0);
                String name = row.text(1);
                // 在此把当前行绑定到数据库记录。
            }
        }
        ReadReport report = input.report();
        System.out.println(report.reason + " " + report.accepted);
    }
}
```

## 游标、转换与数据库写入

[两种导入场景及完整代码](IMPORT-GUIDE.zh-CN.md)

- `saveBatches(size, writer)` 与 `saveBatches(writer)` 同步交付独立列表。后一种使用 `batchSize` 配置，默认 1,000。`BatchWriter<T,E>` 可抛出受检异常，失败即停止。回调返回值被忽略。用 `forEachBatch` 控制正常提前停止。普通保存的事务由应用负责。
- `cursor().map(fn)` 惰性一对一转换，`transform(factory)` 支持过滤与拆行。两者均返回接管上游资源的新游标。
- `RowBindBulkCopy.write` 接管并关闭游标。传入独立 DataSource 默认每个文件提交一次，可用 `commitEvery(n)` 按输出行分窗。传入 Connection 由外层事务控制，禁止分窗提交。

### Bulk Copy 转换顺序

所有转换方法均返回新的 `RowBindBulkCopy`。可重复调用 `mapMapped` 和 `transformMapped`，每次按声明顺序追加一个阶段。只允许在首个转换位置使用一次 `map` 或 `transform`。配置顺序错误会立即抛出 `IllegalStateException`。

| 写入输入 | 第一阶段 | 后续处理 |
|---|---|---|
| `Path` 或 `RowBind.raw(file)` | 默认按列映射，或用原始转换接管 | 按声明顺序执行映射后阶段 |
| `write(target, reader, mapper)` | 调用方的 mapper 生成数组 | 仅接受映射后阶段 |
| `RowCursor<Object[]>` 或 `CursorFactory` | 使用已有数组 | 仅接受映射后阶段 |

`target` 可为 DataSource 或 Connection。数组入口若配置了原始转换，会在打开工厂前拒绝，已传入的游标会关闭。`tryWrite(pool, path)` 和 `tryWrite(pool, factory)` 沿用对应规则，失败见 `ImportReport.failure`。每个阶段只执行一次，写入前必须配置列。

### 直接投影和输出校验

- `RowBindBulkCopy.into(table).columns(bigint("id").from("Record ID")).write(pool, file)` 使用 Path 或配置过的 `RowBind.raw(file)`，也接受调用方的 Connection。未设置 `from` 时按目标列名匹配。每列都要求源表头存在。`from` 不影响用户生成的数组。
- `RowBind.raw(file).projectedCursor(columns)` 每行返回独立数组，自定义元素为浅拷贝语义。Bulk Copy 可用 `mapMapped` 修改映射结果，或用 `transformMapped` 惰性拆行。两者均按目标列顺序接收独立数组，隔离支持的可变 JDBC 值。
- `RowBind.raw(file).reusingCursor(new ProjectedColumn("ID", Long.class))` 返回 `RowCursor<Object[]>`。每个游标只分配一个输出数组，下一次 `hasNext` 就可能覆盖它。需要保存、排队或缓存时先 `clone()`。普通 DTO、原始行快照和回调批次的所有权保持不变。
- 输出校验默认 `BASIC`，只检查数组非空和列数。`NONE` 跳过结构和值检查，`STRICT` 增加类型、编码、长度和精度校验。文件解析、公式检查、声明合法性及源字段转换不受影响。`map` 沿用源行的取消检查，任意 `transform` 每次输出前另检查一次。

### SQL Server 列声明

使用 `.columns(varchar("owner", 100), varcharMax("details")).varcharCharset(charset)` 设置当前写入器的 STRICT 校验编码。默认 UTF-8，两种列的显式字符集均优先。返回的新写入器会保留已有规则。CSV 解码独立配置。

`tinyint`（0 至 255）及 `smallint` 使用 `Short`，`bit` 使用 `Boolean`，`varbinaryMax` 使用 `byte[]`，`datetime` 使用 `Timestamp`。旧版 datetime 写入时按 1/300 秒舍入，固定小数秒精度使用 `datetime2(name, scale)`。详见[列声明、校验及 MAX 内存占用](IMPORT-GUIDE.zh-CN.md#varchar-字符集与-sql-server-字段类型)。

### 游标生命周期

旧版的布尔 next() 和 get() 已移除。cursor() 返回实现 Iterator 和 AutoCloseable 的 RowCursor。打开时可能抛出 IOException，迭代和关闭时用 UncheckedIOException 保留原始原因。回调入口仍抛出受检 IOException。重复 hasNext() 最多预读一行，可能立即使上一个 RowView 失效。需要保留时先 snapshot()。到达末尾后 hasNext() 返回 false，next() 抛出 NoSuchElementException。提前关闭或出错后再迭代会抛出 IllegalStateException。读取过程中禁止修改配置。

每次 transform 只调用一次工厂，可连续过滤、延迟输出或拆行。用 try-with-resources 管理最外层，勿交替使用上下游。自动关闭实现 AutoCloseable 的转换器，清理异常附加到首个异常。limit 和 report 按源行统计，包含已预读的源行。取消检查也覆盖同一源行产生的连续输出，长时间运行的用户代码仍需自行检查。

[拆行示例](../src/test/java/io/github/chrislee0/rowbind/RecordSplitIterator.java)保留空 ID 及连续分隔符。[可选 SQL Server 适配器](../rowbind-mssql/README.md)的底层 `IteratorBulkData` 借用迭代器。数组下标从 0 开始，驱动列序号从 1 开始。每个工作线程独立使用连接、游标和 Bulk Copy。分窗只限制输出行，事务由调用方提交或回滚。驱动批次大小与事务边界分别配置。

```java
try (RowCursor<Object[]> rows = RowBind.read(path, RecordSplitIterator.SourceRecord.class)
        .cursor().transform(RecordSplitIterator::new)) {
    IteratorBulkData data = new IteratorBulkData(rows, columns);
    data.addMappings(bulk);
    bulk.writeToServer(data);
}
```

## 数据生命周期

- `RowBind.read(path, Type.class)` 与 `RowBind.raw(path)` 都支持 cursor、forEach、forEachBatch、saveBatches、read(n)、readAll。用 hasNext() 判断是否还有数据，用 next() 获取该行。可以重复关闭。limit 只计接收的非空行。回调返回 false 正常停止，每批为独立列表，最后一批允许不足。
- RowView 在下一次推进或关闭后失效。需保留时调用 `snapshot()`。批次和全量返回值已经持有快照。每行创建独立对象。未限制行数时 readAll 内存随结果增长。
- 用 headers、number、size、kind、text、decimal、longValue、booleanValue、dateTime 读取原始内容。行号从 1 开始，列下标从 0 开始。MISSING 表示缺失，BLANK 表示 Excel 明确的空单元格，STRING 可以是空字符串。CSV 单元格保留文本。对象映射跳过空值并保留初始化值，完全空行跳过。
- 读取默认检查线程中断并保留中断标记。cancellationCheck(Runnable) 可传入额外检查或共享 CancellationToken。参见[部署说明](CONTAINERS.md)。
- `progress(10000,1000,listener)` 每 10,000 条非空记录或约 1 秒回调一次，每 256 条检查时间。`report()` 返回读取、接收、跳过和错误数、错误样本、耗时、吞吐和结束原因。正常结束包括 COMPLETED、LIMIT、CALLBACK_STOP、CLOSED。不会为估算进度预扫输入。

## 映射与错误

使用 `RowBind.read(file, Item.class).autoMapping(false).map("id","ID")` 只读取 id。需要转换时写 `.map(RowBind.field("name").from("Name").convert(String::trim))`。仅指定转换器或日期格式不会选中字段。切回 `autoMapping(true)` 后恢复按字段名自动匹配。

`ignore("name")` 的优先级最高，即使之后显式映射该字段也会跳过。可重复调用。请按大小写填写 Java 字段名，支持继承字段，未知、静态或 final 字段会报错。被排除字段保留初始值，跳过转换。文件级公式和共享字符串检查仍然有效。已选的显式字段缺少表头或没有任何字段命中时会报错。两个设置均只用于 DTO，会随模板一起复制。

`normalizeUnicode(java.text.Normalizer.Form.NFKC)` 可在处理空白和大小写前统一表头和别名。重复匹配默认报错。别名按声明顺序匹配，字段转换器替代全局转换器，日期解析在文本转换之后。表头或映射变更时重新编译最近一次绑定计划。

| ErrorPolicy | 转换失败时的处理 |
|---|---|
| FAIL_FAST | 默认立即抛出，包含行、列、字段和原因。 |
| SKIP_ROW、COLLECT | 跳过错误行，按配置保留有限样本。 |
| USE_NULL | 引用字段置空，基本类型报错。 |
| USE_DEFAULT | 保留对象中原来的初始化值。 |

`errorPolicy(RowBind.ErrorPolicy.COLLECT).errorLimits(50,1000)` 最多保留 50 条，在第 1,000 个错误时终止。默认保留 100 条，无终止阈值。样本含工作表、行列、表头、字段及最多 128 个 UTF-16 单元的原文，空单元格的原文为 null。达到保留条数或每次扫描约 256 KiB 的样本预算后停止采样。错误计数和终止阈值继续生效。

**诊断行为变更。** 原异常类名请读 `RowError.causeType`。`cause` 现在仅保留最多 256 个 UTF-16 单元的消息摘要，不包含原始异常链和堆栈。原文和消息均可能含敏感信息。立即失败或达到终止阈值时抛出的异常保留原始原因。格式损坏、I/O、公式策略及构造器异常直接抛出。转换器或计算列抛出的 `CancellationException` 在所有错误策略下均原样传播，不计入坏行。

`formulaPolicy(RowBind.FormulaPolicy.REJECT)` 默认拒绝公式，包括未映射列。CACHED_VALUE 等同 allowFormulas(true)，缓存可能过期，缺失、非法值或错误结果会报错，空文本缓存有效。FORMULA_TEXT 返回 XLSX 存储的表达式，不含前导等号。该模式无法还原没有表达式的共享公式从属单元格或 XLSB 二进制公式。CSV 保留字面值。

## 资源限制

`sharedStrings(mode, bytes)` 按每项约 160 字节加每个 UTF-16 单元 2 字节估算预算。AUTO 和 HYBRID 先在内存存储，超过预算转为有界双探测缓存和磁盘索引。MEMORY 超预算报错，DISK 立即落盘且不缓存。UTF-8 内容和每项 8 字节索引（临时上限超过 1 TiB 或单元格上限达到 2^24 字符时为 12 字节）共用临时空间预算。另需两个 64 KiB 写入缓冲区、最多两个 8 KiB 读取页、编码缓冲区及解析器、表头、行、批次、元数据和返回结果的内存。临时文件在 java.io.tmpdir 下，关闭时删除。

`limits(new ReadLimits(columns, cellChars, recordBytes, entries, expandedBytes, tempBytes))` 默认为 16,384 列、单元格 1,048,576 字符、二进制记录 16 MiB 或保留行 16,777,216 个解码字符、65,536 个 ZIP 条目、实际解压总量 64 GiB、临时数据 16 GiB。CSV 跳过的字段也计入字符限制。XLSB 字符串另受 65,535 单元限制。XML 禁用外部实体和 DTD。JDK ZIP 元数据或单个巨大 XML 标记仍可能额外占用内存。

## 类型转换与临时存储统计

每个游标独占一个行缓冲区。按表头编译各列的转换需求。兼容的 XLSB 数值、布尔值、日期和公式缓存可直接绑定。XLSX 和 CSV 的数值字符按片段解析。自定义文本转换、需要保留原文的混合映射、无法安全转换的浮点值、精确小数及边界值使用文本路径。XLSB 原生浮点目标保留负零。日期序列支持负值，按毫秒四舍五入并处理跨日。1900 日期系统拒绝序列日 60。原始 RowView 继续保留源类型和文本。

`ReadReport.tempBytes` 表示共享字符串临时存储的逻辑峰值字节，含尚未刷盘的缓冲区。文件系统实际占用请见[基准](../benchmarks/README.md)。

## java.util.Date

DTO 和类型投影支持 `java.util.Date`。无时区的输入默认按创建 reader 时 JVM 的系统时区解释，可通过 `reader.timeZone(ZoneId.of("Asia/Shanghai"))` 修改。每次生成独立对象，保留毫秒，亚毫秒部分按 Instant 的毫秒值处理。按 Java 的 atZone 规则，夏令时跳时缺口向前平移，重复时刻选较早的偏移量。LocalDateTime 等本地类型不受此选项影响。自定义格式、文本转换及 Excel 日期系统沿用现有规则。

`RowBind.dateFormat` 对六种固定日期格式预编译快速转换。支持 `yyyyMMdd`、`dd/MM/yyyy`、`MM/dd/yyyy`、`dd-MM-yyyy`、`yyyy/MM/dd`、`yyyy-MM-dd`，可选以空格连接 `HH:mm`、`HH:mm:ss` 或 `HH:mm:ss.SSS`。外部格式器、带自定义文本转换器的列和其他格式仍使用严格格式器。无效日期不会自动调整成有效日期。

## 字段和数组迁移

简单别名保留 `map("owner","Owner","Name")`，复杂参数改为
`map(RowBind.field("due").prefix().duplicates(RowBind.Duplicate.FIRST).format("dd/MM/yyyy").convert(String::trim).from("Due"))`。
`RowBind.arrays(path, new ProjectedColumn("id", Long.class))` 支持独立数组、
cursor、preview(n)、first() 和分批保存。仅 reusingCursor 复用数组。

## 按文件创建会话

```java
Function<Path,RowBind<Item>> open = RowBind.read(sample,Item.class)
    .map("id","Record ID","ID").template();
List<String> sheets = open.apply(book).sheetNames();
List<String> headers = open.apply(book).sheet(0).headers();
try (RowCursor<Long> ids = open.apply(book).cursor()
        .filter(row -> row.id > 0)
        .<Long>mapMulti((row,emit) -> emit.accept((long)row.id))) {
    while (ids.hasNext()) consume(ids.next());
}
```

template 冻结配置，每次 apply 返回独立读取器。转换器和回调对象仍共享，必须线程安全。
File 重载委托给 Path。`RowBind.withInput(stream,".xlsx",maxBytes,
p -> RowBind.raw(p).preview(10))` 限量暂存输入到磁盘，回调结束即删除，输入流由调用方关闭。
禁止返回仍在使用的游标。flatMap 逐个读取并关闭可关闭的子迭代器。mapMulti 按源行复用一个缓冲区，
不能留存 emit 或修改已发出的值。单行拆分数量很大时使用 flatMap。

原生目标转换在表头绑定时确定。整数 Excel 日期直接生成 LocalDate 并可转为 JDBC Date。
带小数的日期保留原有毫秒舍入与纪元规则。二进制 Float 在舍入边界回退到文本解析。
多段富文本中后续片段的转义字符在原缓冲区解码。

同一检查点使用共享取消令牌时只检查一次中断。错误采样只为保留的样本格式化原始值。参见[分配量回归检查](../benchmarks/README.md)。
