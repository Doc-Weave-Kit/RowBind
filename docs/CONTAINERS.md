# Container-managed imports / 容器线程与停机

Resolve resources at startup on a component thread. With Java EE 7/8 Liberty enable
`concurrent-1.0` or a platform feature that provides it. No Spring profile is needed.
Spring MVC example (application code only, Java 8, javax.servlet):

在应用启动阶段调用。Tomcat 的本地池由 Spring 关闭，Liberty 的默认并发资源由服务器管理。
自定义数据源名称不能用来推断默认并发资源名称。容器名称仅用于判断是否允许显式的本地后备池。

```java
@Bean
ContainerThreads threads(ServletContext context) {
    return ContainerThreads.detect(context.getServerInfo());
}

@Bean
ImportManager imports(ContainerThreads threads,
                      @Qualifier("localPool") ObjectProvider<ExecutorService> local) {
    Executor fallback = threads.server == ContainerThreads.Server.TOMCAT
            ? local.getObject() : null;
    return new ImportManager(threads.executor(fallback), 4);
}

@Bean(destroyMethod = "shutdownNow")
@Lazy
ExecutorService localPool() {
    return new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(20));
}
```

The resolver probes `java:comp/DefaultManagedExecutorService` first. Only a missing
binding or context on recognized Tomcat permits the supplied fallback. Liberty,
WebSphere and unknown containers fail closed. For aliases use
`threads.required("concurrent/import", Executor.class)`. Server names are hints,
not proof of capabilities. Test against your actual naming provider.
Use a Spring destruction callback before the local pool closes to invoke
`imports.shutdown(Duration.ofSeconds(30))`. Check its boolean result and restore
interrupt status on InterruptedException. Never shut down a server executor.

```java
List<ImportManager.Job> jobs = new ArrayList<>();
for (Path file : files) {
    jobs.add(token -> RowBind.read(file, RecordDto.class)
        .cancellationCheck(token).saveBatches(5000, dao::save));
}
ImportTask group = imports.submit(jobs, this::afterAllFiles);
```

The manager rejects excess groups, reserves up to four workers across groups and
runs the success callback once on the last worker after all file jobs return.
getProgress counts successful files. Cancellation is cooperative. Hooks must
return immediately. A false shutdown result means work may still be running.
Keep the executor alive until shutdown returns. Do not submit children and wait
on the same saturated pool. Never hold application locks or JDBC locks across
queue waits. Budget at least one connection per writer and avoid producer SQL.
Do not copy Spring transaction state or connections. Explicitly bind and clear
any application MDC in finally blocks. Use separate application lifecycle scopes.

每个文件默认同步处理。任务组共享取消令牌，某个文件失败会请求其他文件停止，已提交的数据不会撤销。
最后一个工作线程在所有文件成功后执行一次后续操作。关闭时先停止任务组，再销毁本地池。
返回 false 代表退出未确认。不可在同一个满载池中等待子任务，生产者不要持有应用锁或再次借连接。
不要跨线程传递 Spring 事务或 JDBC 连接，应用自行设置并清理 MDC。容器和 SQL Server 实机未验证。

## Bulk Copy

```java
ImportTask task = imports.submit(token -> writer
    .cancellation(token)
    .shutdownTimeout(Duration.ofSeconds(3))
    .onReport(r -> log.info("confirmed rows {}", r.committedRows))
    .write(dataSource, file));
```

For optional overlap use `writer.async(256, threads.threadFactory(localFactory))`.
On Liberty use null as the fallback. The managed default is
`java:comp/DefaultManagedThreadFactory`. A Tomcat fallback must return a fresh
unstarted thread and the application must track its lifetime. The convenience
`async(256)` creates an ordinary thread unless threadFactory was set first.
The JDBC caller runs cancellationCheck and onReport. Reader callbacks run on
the parser thread. Pass the same token to a custom reader or long transform.
Set a pool acquisition timeout independently of the driver's bulk timeout.
Only opt into abortOnCancel with a separate nonblocking cleanup executor and
a pool that supports JDBC abort and evicts aborted connections. A borrowed
Connection is never aborted. Test your wrapper, driver and network timeouts.

Cancellation before the commit gate prevents that commit. An already admitted
commit can succeed or have unknown outcome. Earlier windows remain committed.
The per-write report covers iteration through cleanup (not factory creation
or startup failure). A thrown report listener can follow a successful commit.
Do not retry blindly. The shutdown timeout limits producer join only. Check
producerTerminated separately from the task, which tracks file jobs. Blocking
callbacks, pool waits, driver calls or cleanup can outlive a shutdown deadline.

默认同步导入。需要流水线时显式传入受管线程工厂，JDBC 仍在调用线程执行。
读取回调在解析线程，写入检查和报告在 JDBC 线程。长时间的自定义转换也应检查令牌。
连接池获取、驱动写入、等待生产者退出和应用停机分别计时。只有明确支持 JDBC abort
和连接淘汰的独占数据源才能启用 abortOnCancel，必须使用独立清理池。
取消无法撤回已提交的窗口，在途提交结果可能未知。任务退出时仍需检查生产者是否终止。

### Optional resource deadlines / 可选的资源时限

Prefer pool-native acquisition and network timeouts. For a dedicated local
DataSource that **explicitly supports** acquiring, using and closing a connection
on different threads, use `connectionTimeout(Duration.ofSeconds(10), resources)`.
Do not enable this for JTA, thread-bound or unverified container data sources.
Supply a separate live asynchronous executor with capacity for cleanup and
a rejection policy that throws. Never use caller-runs or discard policies.
Keep it running until resourceStage() is idle. A rejected cleanup falls back
to the owner thread to prevent connection leaks and may exceed the timeout.

Acquisition has a separate budget. Rollback, close and producer join share
shutdownTimeout when offloading resources. A late acquisition closes its own
connection. A blocked driver call can outlive the wait and is never treated as
a confirmed rollback. Inspect resourceStage(), resourceError() and isProducerAlive()
on the report. Use tryWrite(pool, file) for failure-as-data, including open
failures. Check report.failure before continuing. Ordinary write throws.
A cancelled queued job is disarmed even when its executor never starts it.

优先配置连接池自身获取超时和网络超时。只有连接池明确支持跨线程借用、使用和归还独占连接时，
才开启 connectionTimeout 并提供独立、持续可用、拒绝时抛异常的异步资源池。
JTA、线程绑定或尚未验证的容器数据源不要开启。获取单独计时，回滚、关闭和生产者退出共享
shutdownTimeout。资源池拒绝清理时为避免泄漏会在当前线程清理，可能超过时限。
tryWrite 将包括打开失败在内的异常记录到 failure。继续处理前检查该字段、资源阶段、
清理错误和生产者存活状态。超时不能证明数据库调用已结束。
