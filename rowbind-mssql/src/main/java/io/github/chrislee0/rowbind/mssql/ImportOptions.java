package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.CancellationToken;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Only modified before publication by the immutable writer. */
final class ImportOptions {
    TransformPipeline pipeline = TransformPipeline.EMPTY;
    Charset varcharCharset = StandardCharsets.UTF_8;
    boolean trace;
    int blockRows = 1;
    long blockBytes;
    ThreadFactory threads;
    Runnable check;
    CancellationToken token;
    Executor abort, resources;
    long acquire;
    long wait = TimeUnit.SECONDS.toNanos(5);
    Consumer<ImportReport> report, progress;
    long interval, printInterval;
    Consumer<String> printer;
    boolean detailed;
    ImportOptions() {}
    ImportOptions(ImportOptions other) {
        pipeline = other.pipeline;
        varcharCharset = other.varcharCharset;
        trace = other.trace;
        blockRows = other.blockRows;
        blockBytes = other.blockBytes;
        threads = other.threads;
        check = other.check;
        token = other.token;
        abort = other.abort;
        resources = other.resources;
        acquire = other.acquire;
        wait = other.wait;
        report = other.report;
        progress = other.progress;
        interval = other.interval;
        printInterval = other.printInterval;
        printer = other.printer;
        detailed = other.detailed;
    }
}
