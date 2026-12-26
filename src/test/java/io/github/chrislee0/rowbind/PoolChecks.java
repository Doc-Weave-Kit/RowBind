package io.github.chrislee0.rowbind;

import java.util.*;
import java.util.concurrent.*;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

public final class PoolChecks {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static final Duration LIMIT = Duration.ofSeconds(3);
    public static void main(String[] args) throws Exception {
        ThreadLocal<String> request=new ThreadLocal<>();
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            ImportManager imports=ImportManager.bounded(pool,4,2,1);
            AtomicInteger peak=new AtomicInteger(), active=new AtomicInteger();
            CountDownLatch started=new CountDownLatch(2), resume=new CountDownLatch(1);
            List<ImportManager.Job> jobs=Collections.nCopies(30, token -> {
                int n=active.incrementAndGet();
                peak.accumulateAndGet(n,Math::max);
                started.countDown();
                try { check(resume.await(3,TimeUnit.SECONDS)); }
                finally { active.decrementAndGet(); }
            });
            ImportTask task=imports.submit(jobs,() -> {});
            check(started.await(3,TimeUnit.SECONDS));
            try { imports.submit(t -> {}); throw new AssertionError(); }
            catch (RejectedExecutionException expected) { }
            resume.countDown();
            check(task.awaitTermination(LIMIT) && peak.get()==2 && task.getProgress()==30);
            for (int i=0;i<100;i++) {
                final int test=i;
                ImportTask scoped=imports.submit(ImportManager.scoped(() -> {
                    check(request.get()==null);
                    request.set("job");
                    return request::remove;
                },token -> {
                    check("job".equals(request.get()));
                    if (test%3==0) throw new IllegalStateException("broken");
                    if (test%3==1) Thread.currentThread().interrupt();
                }));
                check(scoped.awaitTermination(LIMIT));
                check(scoped.getState()==(i%3==0 ? ImportTask.State.FAILED :
                        i%3==1 ? ImportTask.State.CANCELLED : ImportTask.State.SUCCEEDED));
            }
            // Model both a single-connection pool and a lock held by a consumer
            // waiting on a producer. No worker can outlive these timed probes.
            for (int test=0;test<2;test++) {
                Semaphore connections=new Semaphore(1);
                ReentrantLock lock=new ReentrantLock();
                boolean database=test==0;
                if (database) connections.acquire(); else lock.lock();
                CountDownLatch blocked=new CountDownLatch(1);
                try {
                    ImportTask waiter=imports.submit(t -> {
                        blocked.countDown();
                        while (true) {
                            t.run();
                            boolean acquired=database ? connections.tryAcquire(10,TimeUnit.MILLISECONDS)
                                    : lock.tryLock(10,TimeUnit.MILLISECONDS);
                            if (acquired) {
                                if (database) connections.release(); else lock.unlock();
                                throw new AssertionError();
                            }
                        }
                    });
                    check(blocked.await(3,TimeUnit.SECONDS));
                    check(!waiter.awaitTermination(Duration.ofMillis(20)));
                    waiter.cancel();
                    check(waiter.awaitTermination(LIMIT) && waiter.getState()==ImportTask.State.CANCELLED);
                } finally { if (database) connections.release(); else lock.unlock(); }
            }
            check(imports.shutdown(LIMIT));
        } finally { pool.shutdownNow(); }

        ExecutorService single=Executors.newSingleThreadExecutor();
        try {
            Future<?> outer=single.submit(() -> {
                ImportManager group=new ImportManager(single,1);
                ImportTask child=group.submit(t -> { throw new AssertionError(); });
                check(!child.awaitTermination(Duration.ofMillis(20)));
                check(group.shutdown(LIMIT));
                return null;
            });
            outer.get(4,TimeUnit.SECONDS);
        } finally { single.shutdownNow(); }
        System.out.println("Worker, lock, connection budget and context tests passed");
    }
}
