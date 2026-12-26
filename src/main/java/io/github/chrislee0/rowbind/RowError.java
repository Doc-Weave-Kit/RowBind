package io.github.chrislee0.rowbind;

/** Conversion diagnostics. Column and row numbers are one-based. */
public final class RowError {
    public final String sheet, header, field, raw;
    public final long row;
    public final int column;
    public final Throwable cause;
    RowError(String sheet, String header, String field, String raw, long row, int column, Throwable cause) {
        this.sheet=sheet;
        this.header=header;
        this.field=field;
        this.raw=raw==null ? null : raw.substring(0,Math.min(raw.length(),128));
        this.row=row;
        this.column=column;
        this.cause=cause;
    }
}
