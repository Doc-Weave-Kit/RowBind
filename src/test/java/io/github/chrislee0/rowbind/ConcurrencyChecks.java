package io.github.chrislee0.rowbind;

import javax.naming.*;
import java.util.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class ConcurrencyChecks {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        timingChecks();
        GroupedImportChecks.run();
        awaitAndErrorChecks();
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
            groupTiming(imports);
            AtomicInteger finished = new AtomicInteger();
            ImportTask group = imports.submit(Collections.nCopies(20,t -> t.run()),finished::incrementAndGet);
            check(group.awaitTermination(Duration.ofSeconds(3)) && group.getProgress()==20 && finished.get()==1);
            CountDownLatch began = new CountDownLatch(1);
            group = imports.submit(Arrays.asList(t -> { began.countDown(); while (!t.isCancelled()) Thread.yield(); },
                    t -> { began.await(); throw new IllegalStateException(); }),finished::incrementAndGet);
            check(group.awaitTermination(Duration.ofSeconds(3)) && group.getState()==ImportTask.State.FAILED);
            check(group.getEstimatedRemainingMinutes()==-1);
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

    private static void awaitAndErrorChecks() throws Exception {
        List<Runnable> queued = new ArrayList<>();
        ImportManager manual = new ImportManager(queued::add,1);
        AtomicInteger callbacks = new AtomicInteger();
        ImportTask task = manual.plan().group(Collections.singletonList(t -> {}))
                .onSuccess(callbacks::incrementAndGet)
                .onError(e -> { throw new AssertionError("unexpected error"); }).submit();
        try { task.await(Duration.ZERO); throw new AssertionError("expected timeout"); }
        catch (TimeoutException expected) { check(!task.isTerminated()); }
        Thread.currentThread().interrupt();
        try { task.await(); throw new AssertionError("expected interruption"); }
        catch (InterruptedException expected) { check(!task.isTerminated()); }
        queued.remove(0).run();
        check(task.await().state == ImportTask.State.SUCCEEDED && callbacks.get()==1);
        task.awaitTermination();
        check(task.await(Duration.ZERO).completedFiles==1);
        try { new ImportManager(Runnable::run,1).current().await(); throw new AssertionError(); }
        catch (IllegalStateException expected) { }

        RuntimeException root = new RuntimeException("file"), observer = new RuntimeException("observer");
        AtomicInteger failures = new AtomicInteger();
        ImportManager direct = new ImportManager(Runnable::run,1);
        ImportTask failed = direct.plan().group("A",Collections.singletonList(t -> { throw root; }))
                .group("B",Collections.singletonList(t -> { throw new AssertionError("skipped"); }))
                .onSuccess(() -> { throw new AssertionError("unexpected success"); })
                .onError((status,cause) -> {
                    check(status.state==ImportTask.State.FAILED && status.activeFiles==0);
                    check(status.getGroup("B").state==ImportStatus.GroupState.SKIPPED);
                    check(cause==root);
                    failures.incrementAndGet();
                    throw observer;
                }).submit();
        try { failed.await(); throw new AssertionError(); }
        catch (ExecutionException expected) {
            check(expected.getCause()==root && root.getSuppressed().length==1
                    && root.getSuppressed()[0]==observer);
        }
        check(failures.get()==1 && failed.isTerminated());
        RuntimeException publish = new RuntimeException("publish");
        ImportTask finalFailure = direct.plan().group(Collections.singletonList(t -> {}))
                .onSuccess(() -> { throw publish; })
                .onError(e -> { check(e==publish); failures.incrementAndGet(); }).submit();
        try { finalFailure.await(Duration.ZERO); throw new AssertionError(); }
        catch (ExecutionException expected) { check(expected.getCause()==publish); }
        check(failures.get()==2);

        ImportTask cancelled = manual.plan().group(Collections.singletonList(t -> {}))
                .onError(e -> failures.incrementAndGet()).submit();
        check(cancelled.cancel());
        cancelled.awaitTermination();
        try { cancelled.await(); throw new AssertionError(); }
        catch (CancellationException expected) { check(failures.get()==2); }
        queued.remove(0).run();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch errorEntered = new CountDownLatch(1), errorRelease = new CountDownLatch(1);
        try {
            ImportTask running = new ImportManager(pool,2).plan().group(Arrays.asList(
                    t -> { entered.countDown(); release.await(); },
                    t -> { entered.await(); throw new IllegalStateException("file"); }))
                    .onError((status,cause) -> {
                        errorEntered.countDown();
                        try { errorRelease.await(); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }).submit();
            check(entered.await(3,TimeUnit.SECONDS));
            try { running.await(Duration.ZERO); throw new AssertionError(); }
            catch (TimeoutException expected) { check(errorEntered.getCount()==1); }
            release.countDown();
            check(errorEntered.await(3,TimeUnit.SECONDS));
            check(!running.isTerminated() && running.getState()==ImportTask.State.FAILED);
            try { running.await(Duration.ZERO); throw new AssertionError(); }
            catch (TimeoutException expected) { }
            errorRelease.countDown();
            try { running.await(Duration.ofSeconds(3)); throw new AssertionError(); }
            catch (ExecutionException expected) { check(expected.getCause() instanceof IllegalStateException); }
        } finally { release.countDown(); errorRelease.countDown(); pool.shutdownNow(); }
    }

    private static void timingChecks() {
        long min = TimeUnit.MINUTES.toNanos(1);
        ImportTiming timing = new ImportTiming(4);
        check(timing.averageMinutes()==-1 && timing.remainingMinutes(20,0)==-1);
        for (int i=0;i<4;i++) timing.start(i,0);
        for (int i=0;i<4;i++) timing.complete(i,10*min);
        check(timing.averageMinutes()==10 && timing.remainingMinutes(20,10*min)==40);
        for (int i=0;i<4;i++) timing.start(i,10*min);
        check(timing.remainingMinutes(20,12*min)==38);
        // A partial last round still needs a full file on the first available worker.
        check(timing.remainingMinutes(9,12*min)==18);
        check(timing.remainingMinutes(8,12*min+1)==8);
        timing.complete(0,13*min);
        timing.complete(1,14*min);
        check(timing.averageMinutes()==47.0/6);
        check(timing.remainingMinutes(8,15*min)==3);
        timing.start(0,15*min);
        check(timing.remainingMinutes(10,15*min)==8);
        timing.start(1,15*min);
        check(timing.remainingMinutes(10,24*min)==1);
        ImportTiming single = new ImportTiming(1);
        single.start(0,-min);
        single.complete(0,min/2);
        check(single.averageMinutes()==1.5 && single.remainingMinutes(4,min)==5);
        check(single.remainingMinutes(1,min)==0);
    }

    private static void groupTiming(ImportManager imports) throws Exception {
        CountDownLatch ready = new CountDownLatch(2), release = new CountDownLatch(1);
        CountDownLatch publishing = new CountDownLatch(1), finish = new CountDownLatch(1);
        ImportManager.Job blocked = t -> { ready.countDown(); release.await(); };
        ImportTask task = imports.submit(Arrays.asList(t -> {},blocked,blocked), () -> {
            publishing.countDown();
            try { finish.await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        try {
            check(ready.await(3,TimeUnit.SECONDS));
            check(task.getTotalFiles()==3 && task.getProgress()==1);
            check(task.getAverageMinutesPerFile()>=0 && task.getEstimatedRemainingMinutes()>=1);
            release.countDown();
            check(publishing.await(3,TimeUnit.SECONDS));
            check(task.getState()==ImportTask.State.FINALIZING && task.getEstimatedRemainingMinutes()==0);
        } finally { release.countDown(); finish.countDown(); }
        check(task.awaitTermination(Duration.ofSeconds(3)) && task.getEstimatedRemainingMinutes()==0);
        check(task.getState()==ImportTask.State.SUCCEEDED && task.getProgress()==3);

        CountDownLatch entered = new CountDownLatch(1), unblock = new CountDownLatch(1);
        ImportTask fresh = imports.submit(t -> { entered.countDown(); unblock.await(); });
        try {
            check(entered.await(3,TimeUnit.SECONDS));
            check(fresh.getAverageMinutesPerFile()==-1 && fresh.getEstimatedRemainingMinutes()>=1);
            check(fresh.getGroup("default").lastAverageMinutesPerFile.equals(task.getGroup("default").averageMinutesPerFile));
            check(fresh.cancel() && fresh.getEstimatedRemainingMinutes()==-1);
        } finally { unblock.countDown(); }
        check(fresh.awaitTermination(Duration.ofSeconds(3)) && fresh.getProgress()==0);
        check(fresh.getState()==ImportTask.State.CANCELLED && fresh.getEstimatedRemainingMinutes()==-1);
    }
}
