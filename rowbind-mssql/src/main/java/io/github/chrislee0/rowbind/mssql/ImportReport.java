package io.github.chrislee0.rowbind.mssql;

/** Per-operation snapshot. Only confirmed local commits are counted. */
public final class ImportReport {
    public enum Outcome { LOCAL, CALLER_MANAGED, UNKNOWN }
    public final long sourceRows, transformedRows, driverRows, committedRows, readErrors, elapsedMillis;
    public final java.nio.file.Path file;
    public final String sheet;
    /** Last source row consumed by the emitting iterator. Zero when unavailable. */
    public final long physicalRow, splitOrdinal;
    public final Outcome outcome;
    public final Throwable failure;
    public final boolean producerTerminated;

    static final class Status {
        java.lang.ref.WeakReference<Thread> producer;
        volatile String stage = "idle";
        volatile Throwable error;
    }
    private final Status status;
    public boolean isProducerAlive() {
        Thread thread = status.producer == null ? null : status.producer.get();
        return thread != null && thread.isAlive();
    }
    public String resourceStage() { return status.stage; }
    public Throwable resourceError() { return status.error; }

    ImportReport(long start, Throwable failure) {
        file = null; sheet = null; physicalRow = splitOrdinal = 0;
        status = new Status();
        sourceRows = transformedRows = driverRows = committedRows = readErrors = 0;
        elapsedMillis = (System.nanoTime()-start)/1000000;
        outcome = Outcome.LOCAL;
        this.failure = failure;
        producerTerminated = true;
    }

    ImportReport(BulkInput input, Throwable failure) {
        status = input.status;
        file = input.file;
        sheet = input.sheet;
        physicalRow = input.physicalRow;
        splitOrdinal = input.ordinal;
        sourceRows = input.sourceRows;
        transformedRows = input.transformed;
        driverRows = input.sent;
        committedRows = input.committed;
        readErrors = input.errors;
        elapsedMillis = (System.nanoTime()-input.start)/1000000;
        outcome = input.outcome;
        this.failure = failure;
        producerTerminated = input.terminated();
    }
}
