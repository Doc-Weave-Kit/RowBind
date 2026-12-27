package io.github.chrislee0.rowbind;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.github.chrislee0.rowbind.ImportManager.Job;
import static io.github.chrislee0.rowbind.ImportStatus.GroupState;
import static io.github.chrislee0.rowbind.ImportTask.State;

final class GroupedImportChecks {
    private static final Duration LIMIT = Duration.ofSeconds(5);
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    private static void await(CountDownLatch latch) throws InterruptedException {
        check(latch.await(5,TimeUnit.SECONDS));
    }

    static void run() throws Exception {
        history();
        ordered();
        failures();
        direct();
        System.out.println("Ordered group scheduling, snapshots, history and cancellation passed");
    }

    private static void history() throws Exception {
        Queue<Runnable> queue = new ArrayDeque<>();
        ImportManager manager = new ImportManager(queue::add,4);
        Map<String,Double> seed = new LinkedHashMap<>();
        seed.put("A",12.0);
        seed.put("B",20.0);
        manager.restoreAverageMinutes(seed);
        seed.clear();
        ImportTask idle = manager.current();
        check(idle.isTerminated() && !idle.cancel() && idle.getState()==State.IDLE);
        check(idle.snapshot().getGroup("A").lastAverageMinutesPerFile==12);
        check(idle.snapshot().estimatedRemainingMinutes==null);
        try { idle.snapshot().groups.clear(); throw new AssertionError(); }
        catch (UnsupportedOperationException expected) { }
        List<Job> files = Collections.nCopies(10,t -> {});
        ImportTask task = manager.plan().group("A",files).group("B",files).submit();
        ImportStatus before = task.snapshot();
        check(before.getGroup("A").estimatedRemainingMinutes==36);
        check(before.getGroup("B").estimatedRemainingMinutes==60 && before.estimatedRemainingMinutes==96);
        check(before.getGroup("B").state==GroupState.PENDING && task.getCurrentGroup().equals("A"));
        check(task.cancel() && task.awaitTermination(LIMIT) && task.getState()==State.CANCELLED);
        check(task.getGroup("B").state==GroupState.SKIPPED && before.state==State.RUNNING);
        check(task.snapshot().estimatedRemainingMinutes==null);
        while (!queue.isEmpty()) queue.remove().run();
        try { manager.restoreAverageMinutes(seed); throw new AssertionError(); }
        catch (IllegalStateException expected) { }
        task = manager.plan().group("A",files).group("new",files).submit();
        check(task.getGroup("A").lastAverageMinutesPerFile==12 && task.getEstimatedRemainingMinutes()==-1);
        check(task.cancel());
        task = manager.plan().group("B",files).initialAverageMinutes("B",5).submit();
        check(task.getEstimatedRemainingMinutes()==15 && task.getGroup("B").lastAverageMinutesPerFile==20);
        check(task.cancel());
        ImportTiming timing = new ImportTiming(4);
        long min = TimeUnit.MINUTES.toNanos(1);
        for (int i=0;i<4;i++) timing.start(i,0);
        timing.complete(0,4*min);
        check(timing.remainingMinutes(8,4*min,12.0)==16); // blended mean = 10
        for (int i=1;i<4;i++) timing.complete(i,8*min);
        check(timing.remainingMinutes(8,8*min,12.0)==7);
    }

    private static void ordered() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch busy = new CountDownLatch(4), release = new CountDownLatch(1);
        CountDownLatch second = new CountDownLatch(4), finish = new CountDownLatch(1);
        AtomicLong id = new AtomicLong();
        AtomicInteger published = new AtomicInteger();
        AtomicReference<Map<String,Double>> saved = new AtomicReference<>();
        try {
            ImportManager manager = new ImportManager(pool,4);
            Job a = token -> { busy.countDown(); await(release); check(id.incrementAndGet()<=9); };
            Job b = token -> { check(id.get()>=9); second.countDown(); await(finish); id.incrementAndGet(); };
            ImportTask task = manager.plan().group("A",Collections.nCopies(9,a))
                    .group("B",Collections.nCopies(6,b)).onSuccess(status -> {
                        check(status.state==State.FINALIZING && status.progressPercent==100);
                        check(id.get()==15 && !manager.current().cancel());
                        saved.set(status.completedAverages());
                        published.incrementAndGet();
                    }).submit();
            await(busy);
            ImportStatus first = manager.current().snapshot();
            check(first.activeFiles==4 && first.totalFiles==15 && first.estimatedRemainingMinutes==null);
            check(first.getGroup("B").state==GroupState.PENDING && second.getCount()==4);
            release.countDown();
            await(second);
            ImportStatus current = task.snapshot();
            check(first.completedFiles==0 && current.completedFiles==9 && current.activeFiles==4);
            check(current.getGroup("A").state==GroupState.SUCCEEDED && current.currentGroup.equals("B"));
            check(current.progressPercent==60 && current.getGroup("B").averageMinutesPerFile==null);
            finish.countDown();
            check(task.awaitTermination(LIMIT) && task.getState()==State.SUCCEEDED);
            check(published.get()==1 && saved.get().size()==2 && task.getCurrentGroup()==null);
            ImportManager restored = new ImportManager(pool,4);
            restored.restoreAverageMinutes(saved.get());
            check(restored.current().getGroup("B").lastAverageMinutesPerFile.equals(saved.get().get("B")));
        } finally { release.countDown(); finish.countDown(); pool.shutdownNow(); }
    }

    private static void failures() throws Exception {
        AtomicInteger later = new AtomicInteger();
        List<Job> b = Collections.singletonList(t -> later.incrementAndGet());
        ImportManager manager = new ImportManager(Runnable::run,4);
        manager.restoreAverageMinutes(Collections.singletonMap("A",7.0));
        for (boolean fail : new boolean[]{false,true}) {
            ImportTask task = manager.plan().group("A",Collections.singletonList(t -> {
                if (fail) throw new Exception("file");
                t.cancel();
            })).group("B",b).onSuccess(later::incrementAndGet).submit();
            check(task.isTerminated() && task.getState()==(fail ? State.FAILED : State.CANCELLED));
            check(task.getGroup("B").state==GroupState.SKIPPED && later.get()==0);
            check(task.getGroup("A").lastAverageMinutesPerFile==7);
        }
        ImportTask bad = manager.plan().group("A",b).onSuccess(() -> {
            throw new IllegalStateException("publication");
        }).submit();
        check(bad.getState()==State.FAILED && bad.getGroup("A").lastAverageMinutesPerFile==7);
        check(bad.getGroup("A").state==GroupState.SUCCEEDED && bad.getEstimatedRemainingMinutes()==-1);
        AtomicInteger calls = new AtomicInteger();
        ImportManager reject = new ImportManager(command -> {
            if (calls.incrementAndGet()==2) throw new RejectedExecutionException();
            command.run();
        },1);
        ImportTask task = reject.plan().group("A",b).group("B",b).group("C",b).submit();
        check(task.awaitTermination(LIMIT) && task.failure() instanceof RejectedExecutionException);
        check(task.getGroup("B").state==GroupState.FAILED && task.getGroup("C").state==GroupState.SKIPPED);
        check(reject.submit(t -> {}).getState()==State.SUCCEEDED);
    }

    private static void direct() {
        ImportManager manager = new ImportManager(Runnable::run,1);
        List<Job> one = Collections.singletonList(token -> {});
        try { manager.plan().group(one).group(" default ",one); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        try { manager.plan().group("X",one).initialAverageMinutes("X",Double.NaN); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        ImportPlan plan = manager.plan();
        for (int i=0;i<1000;i++) plan.group("group"+i,one);
        check(plan.submit().getProgress()==1000);
        try { plan.submit(); throw new AssertionError(); } catch (IllegalStateException expected) { }
    }
}
