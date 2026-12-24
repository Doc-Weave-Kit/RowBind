package io.github.chrislee0.rowbind;

import java.util.*;

public final class ReadReport {
    public enum Reason { READING, COMPLETED, LIMIT, CALLBACK_STOP, CLOSED, FAILED }
    public final long read, accepted, skipped, errors, elapsedMillis;
    /** Peak logical temporary shared-string bytes; excludes filesystem overhead. */
    public final long tempBytes;
    public final double rowsPerSecond;
    public final Reason reason;
    public final List<RowError> samples;

    ReadReport(RowScan<?> scan, Reason reason) {
        read = scan.read;
        accepted = scan.accepted;
        skipped = read - accepted;
        errors = scan.errors;
        tempBytes = scan.tempBytes;
        elapsedMillis = (System.nanoTime() - scan.start)/1000000;
        rowsPerSecond = read * 1000.0 / Math.max(1,elapsedMillis);
        this.reason = reason;
        samples = Collections.unmodifiableList(new ArrayList<>(scan.samples));
    }
}
