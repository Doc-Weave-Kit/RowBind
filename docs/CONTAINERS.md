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
