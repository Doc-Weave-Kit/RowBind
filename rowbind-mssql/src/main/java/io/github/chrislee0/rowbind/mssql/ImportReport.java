package io.github.chrislee0.rowbind.mssql;

/** Per-operation snapshot. Only confirmed local commits are counted. */
public final class ImportReport {
    public enum Outcome { LOCAL, CALLER_MANAGED, UNKNOWN }
    public final long sourceRows, transformedRows, driverRows, committedRows, readErrors, elapsedMillis;
    public final Outcome outcome;
    public final Throwable failure;
    public final boolean producerTerminated;

    ImportReport(BulkInput input, Throwable failure) {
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
