package io.github.chrislee0.rowbind;

import javax.naming.*;
import java.util.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class ConcurrencyChecks {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        ContainerThreads.Lookup missing = n -> { throw new NameNotFoundException(n); };
        Executor local = Runnable::run;
        check(new ContainerThreads("Apache Tomcat/9",missing).executor(local) == local);
        for (String name : Arrays.asList("WebSphere Liberty","Open Liberty","Jetty")) {
            try { new ContainerThreads(name,missing).executor(local); throw new AssertionError(); }
            catch (IllegalStateException expected) { check(expected.getCause() instanceof NameNotFoundException); }
        }
        ThreadFactory factory = Thread::new;
        ContainerThreads managed = new ContainerThreads("Liberty",n ->
            n.equals("java:comp/DefaultManagedThreadFactory") ? factory : local);
        check(managed.threadFactory(null) == factory && managed.required("custom",Executor.class) == local);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            ImportManager imports = new ImportManager(pool,2);
            AtomicInteger finished = new AtomicInteger();
            ImportTask group = imports.submit(Collections.nCopies(20,t -> t.run()),finished::incrementAndGet);
            check(group.awaitTermination(Duration.ofSeconds(3)) && group.getProgress()==20 && finished.get()==1);
            CountDownLatch began = new CountDownLatch(1);
            group = imports.submit(Arrays.asList(t -> { began.countDown(); while (!t.isCancelled()) Thread.yield(); },
                    t -> { began.await(); throw new IllegalStateException(); }),finished::incrementAndGet);
            check(group.awaitTermination(Duration.ofSeconds(3)) && group.getState()==ImportTask.State.FAILED);
            check(finished.get()==1 && group.failure() instanceof IllegalStateException);
            CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
            group = imports.submit(t -> { blocked.countDown(); release.await(); });
            check(blocked.await(3,TimeUnit.SECONDS));
            group.onCancel(finished::incrementAndGet);
            check(!imports.shutdown(Duration.ofMillis(5)) && !group.cancel());
            release.countDown();
            check(group.awaitTermination(Duration.ofSeconds(3)) && group.getState()==ImportTask.State.CANCELLED);
            check(finished.get()==2 && !pool.isShutdown());
            try { imports.submit(t -> {}); throw new AssertionError(); }
            catch (RejectedExecutionException expected) { }
            List<Runnable> queue = new ArrayList<>();
            ImportManager waiting = new ImportManager(queue::add,1);
            ImportTask queued = waiting.submit(t -> { throw new AssertionError(); });
            check(waiting.shutdown(Duration.ZERO) && queued.isTerminated());
            queue.get(0).run();
            check(queued.getState()==ImportTask.State.CANCELLED);
            ImportManager reject = new ImportManager(r -> {throw new RejectedExecutionException();},1);
            try { reject.submit(t -> {}); throw new AssertionError(); }
            catch (RejectedExecutionException expected) { check(reject.shutdown(Duration.ZERO)); }
            Thread.currentThread().interrupt();
            try { RowBind.raw(java.nio.file.Paths.get("absent.csv")).readAll(); throw new AssertionError(); }
            catch (CancellationException expected) { check(Thread.interrupted()); }
        } finally { pool.shutdownNow(); }
            RowBuffer sparse = new RowBuffer(300,false);
            for (int i=1;i<=299;i+=17) {
                sparse.set(i,"abc"); sparse.set(i,"def"); sparse.reset();
                check(sparse.text[i]==null && sparse.tag(i)==RowBuffer.EMPTY);
            }
            char[] decimal = "x-1.230e+4y".toCharArray();
            check(NumberSlice.parse(sparse,1,RowBuffer.DECIMAL,decimal,1,9,false,false));
            check(new java.math.BigDecimal("-1.230e+4").equals(sparse.nativeValue(1,RowBuffer.target(java.math.BigDecimal.class),false,null)));
        System.out.println("Concurrency checks passed");
    }
}
