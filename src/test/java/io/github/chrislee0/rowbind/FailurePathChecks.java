package io.github.chrislee0.rowbind;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.github.chrislee0.rowbind.RowBind.ErrorPolicy;

/** Exercise failure paths under the same small heap as the streaming checks. */
final class FailurePathChecks {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static final class Item { Integer id; }

    static void run(Path file) throws Exception {
        Files.write(file,Arrays.asList("id","1","2","3"));
        CancellationException stop = new CancellationException("stop");
        for (ErrorPolicy policy : ErrorPolicy.values()) {
            RowBind<Item> reader = RowBind.read(file,Item.class).errorPolicy(policy)
                    .map(RowBind.field("id").convert(text -> {
                        if (text.equals("2")) throw stop;
                        return text;
                    }));
            try { reader.readAll(); throw new AssertionError(); }
            catch (CancellationException ex) { check(ex == stop); }
            check(reader.report().errors == 0 && reader.report().accepted == 1);
        }
        for (int size : new int[]{2,300}) {
            RowBuffer buffer = new RowBuffer(size,false);
            check(buffer.diagnostic(1) == null);
            buffer.set(1,RowBuffer.INTEGER,42);
            buffer.reset();
            check(buffer.diagnostic(1) == null);
        }
        String huge = new String(new char[512*1024]).replace('\0','z');
        Files.write(file,Arrays.asList("id",huge));
        RowBind<Item> reader = RowBind.read(file,Item.class).errorPolicy(ErrorPolicy.COLLECT);
        check(reader.readAll().isEmpty());
        RowError sample = reader.report().samples.get(0);
        check(sample.causeType.equals(NumberFormatException.class.getName()));
        check(sample.raw.length()==128 && sample.cause.getMessage().length()<=256);
        check(sample.cause.getCause()==null && sample.cause.getStackTrace().length==0);
        // A high caller-provided count must not disable the per-scan budget.
        List<String> bad = new ArrayList<>(Collections.nCopies(2000,"invalid"));
        bad.add(0,"id");
        Files.write(file,bad);
        reader.errorLimits(Integer.MAX_VALUE,0).readAll();
        ReadReport report = reader.report();
        check(report.errors==2000 && !report.samples.isEmpty() && report.samples.size()<2000);
        check(report.samples.stream().mapToInt(RowError::estimatedBytes).sum()<=256*1024);
        finalization();
        System.out.println("Cancellation, bounded error samples and finalization checks passed");
    }

    private static void finalization() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1);
        Duration timeout = Duration.ofSeconds(5);
        try {
            ImportManager manager = new ImportManager(executor,1);
            AtomicReference<CancellationToken> token = new AtomicReference<>();
            AtomicInteger published = new AtomicInteger();
            ImportTask task = manager.submit(Collections.singletonList(token::set),() -> {
                entered.countDown();
                try { check(resume.await(5,TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                published.incrementAndGet();
            });
            check(entered.await(5,TimeUnit.SECONDS));
            check(task.getState()==ImportTask.State.FINALIZING);
            check(!task.cancel() && !token.get().cancel() && !task.isTerminated());
            resume.countDown();
            check(task.awaitTermination(timeout) && task.getState()==ImportTask.State.SUCCEEDED);
            check(published.get()==1);
            CancellationException failure = new CancellationException("publication failed");
            task = manager.submit(Collections.singletonList(t -> {}),() -> {throw failure;});
            check(task.awaitTermination(timeout) && task.getState()==ImportTask.State.FAILED);
            check(task.failure()==failure);
            task = manager.submit(Collections.singletonList(CancellationToken::cancel),published::incrementAndGet);
            check(task.awaitTermination(timeout) && task.getState()==ImportTask.State.CANCELLED);
            check(published.get()==1);
        } finally { resume.countDown(); executor.shutdownNow(); }
    }
}
