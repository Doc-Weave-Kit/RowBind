package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.CursorTimings;
import io.github.chrislee0.rowbind.RowCursor;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** One execution. The JDBC caller is the sole printer, including for async imports. */
final class ImportStatistics {
    private static final AtomicLong IDS = new AtomicLong();
    private final String prefix = "rowbind task="+IDS.incrementAndGet()+" ";
    private final Consumer<String> printer;
    private final String settings;
    private final long interval;
    private final int capacity;
    final ImportMetrics metrics;
    final long start = System.nanoTime();
    private long previous = start, lastRows, printerErrors, nextReport;

    ImportStatistics(ImportOptions config, int batch, int timeout, int capacity, BulkValidation validation,
                     long window) {
        this.capacity = capacity;
        nextReport = interval = config.printInterval;
        printer = config.printer;
        metrics = config.detailed ? new ImportMetrics() : null;
        String unit = config.blockRows > 1 ? "blocks" : "rows";
        settings = metrics == null ? null : "batchRows="+batch+" timeoutSeconds="+timeout+
                " commitEveryRows="+window+" validation="+validation+" async="+(capacity == 0 ? "off" : unit)+
                " capacity="+capacity+" queueUnit="+unit+" blockRows="+config.blockRows+
                " blockBytes="+(config.blockRows > 1 ? config.blockBytes : 0)+" intervalRows="+interval;
    }

    RowCursor<Object[]> observeProducer(BulkInput input, RowCursor<Object[]> cursor) {
        RowCursor<Object[]> rows = metrics == null ? cursor : metrics.observe(cursor);
        if (interval == 0) return rows;
        return rows.map(row -> {
            input.sourceRows = cursor.sourceRows();
            input.errors = cursor.readErrors();
            return row;
        });
    }

    void delivered(BulkInput input) {
        if (input.sent == nextReport) {
            nextReport += interval;
            input.refreshSource();
            report(input,null,false);
        }
    }

    void finish(BulkInput input, Throwable failure) { report(input,failure,true); }

    private void line(String value) {
        try { printer.accept(prefix+value); }
        catch (RuntimeException | Error observer) {
            // A diagnostic sink cannot change the transaction result or hide an import error.
            printerErrors++;
        }
    }

    private static String number(double n) { return String.format(Locale.ROOT,"%.3f",n); }
    private static String ms(long nanos) { return number(nanos/1e6); }
    private static String rate(long rows, long nanos) {
        return nanos <= 0 ? "na" : number(rows*1e9/nanos);
    }

    private void report(BulkInput input, Throwable error, boolean end) {
        long now = System.nanoTime(), elapsed = now-start;
        long source = input == null ? 0 : input.sourceRows;
        long output = input == null ? 0 : input.transformed;
        long driver = input == null ? 0 : input.sent;
        long committed = input == null ? 0 : input.committed;
        String state = !end ? "running" : error == null ? "success" :
                error instanceof CancellationException ? "cancelled" : "failed";
        String outcome = input == null ? "NOT_STARTED" : input.outcome.name();
        String period = driver == lastRows ? "na" : rate(driver-lastRows,now-previous);
        line("report="+(end ? "final" : "periodic")+" status="+state+" outcome="+outcome+
                " sourceRows="+source+" outputRows="+output+" driverRows="+driver+" committedRows="+committed+
                " elapsedMs="+ms(elapsed)+" avgRowsPerSec="+rate(driver,elapsed)+" intervalRowsPerSec="+period);
        previous = now;
        lastRows = driver;
        if (metrics == null) return;
        line(settings);
        boolean joined = input == null || input.terminated();
        line("expansion="+(source == 0 ? "na" : number(output/(double)source))+
                " readErrors="+(input == null ? 0 : input.errors)+" failure="+
                (error == null ? "none" : error.getClass().getSimpleName())+" printerErrors="+printerErrors+
                " producerTerminated="+joined+" resourceStage="+(input == null ? "idle" : input.status.stage));
        if (!end) return;
        ImportMetrics m = metrics;
        line("jdbcInclusiveMs="+ms(m.jdbc)+" writes="+m.writes+" commitMs="+ms(m.commit)+
                " commitAttempts="+m.commits+" rollbackMs="+ms(m.rollback)+
                " jdbcCleanupInclusiveMs="+ms(m.jdbcCleanup)+" inputCleanupInclusiveMs="+ms(m.inputCleanup));
        line("timing=wall_clock jdbcIncludes=iterator_driver_network cleanupIncludes=rollback_or_join asyncStages=overlap estimates=sample_extrapolation");
        if (joined) {
            CursorTimings s = m.scan;
            line("openMs="+ms(m.open)+" setupInclusiveMs="+ms(m.setup)+" headerMs="+ms(s.headerNanos())+
                    " sourceCloseMs="+ms(s.closeNanos())+" records="+s.records()+" recordSamples="+s.samples());
            line("readDecodeEstMs="+estimate(s.readNanos(),s.records(),s.samples())+
                    " bindProjectionEstMs="+estimate(s.bindNanos(),s.records(),s.samples())+
                    " transformExclusiveEstMs="+estimate(s.transformNanos(),s.pulls(),s.pullSamples())+
                    " pullSamples="+s.pullSamples()+" validationEstMs="+estimate(m.validation)+
                    " validationSamples="+m.validation.count);
            if (capacity > 0) {
                line("fullWaitMs="+ms(m.full)+" fullEvents="+m.fullEvents+" emptyWaitMs="+ms(m.empty)+
                        " emptyEvents="+m.emptyEvents+" offerAttempts="+m.offers+" pollAttempts="+m.polls+
                        " depthSamples="+m.depthSamples+" meanDepth="+(m.depthSamples == 0 ? "na" :
                        number(m.depthSum/(double)m.depthSamples))+" sampledPeak="+m.peak);
                line("snapshotEstMs="+estimate(m.snapshot)+" snapshotSamples="+m.snapshot.count+
                        " offerEstMs="+estimate(m.handoff)+" offerSamples="+m.handoff.count);
            }
        } else line("producerMetrics=unavailable");
        line("assessment="+m.assessment(driver,elapsed,capacity,joined && error == null && input != null
                && input.errors == 0 && printerErrors == 0));
    }

    private static String estimate(ImportMetrics.Sample sample) {
        return estimate(sample.nanos,sample.calls,sample.count);
    }
    private static String estimate(long nanos, long calls, long samples) {
        return samples == 0 ? "na" : number(ImportMetrics.estimateNanos(nanos,calls,samples)/1e6);
    }
}
