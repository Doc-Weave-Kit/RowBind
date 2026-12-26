package io.github.chrislee0.rowbind;

/** Conversion diagnostics. Column and row numbers are one-based. */
public final class RowError {
    public final String sheet, header, field, raw;
    public final long row;
    public final int column;
    /** Bounded summary only. Never pin the original throwable, its cause graph or its backtrace. */
    public final Throwable cause;
    public final String causeType;

    private static final class Summary extends RuntimeException {
        private static final long serialVersionUID = 1L;
        Summary(String message) { super(message,null,false,false); }
    }

    private static String clip(String text, int limit) {
        if (text == null || text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit-1)) ? limit-1 : limit;
        return text.substring(0,end);
    }

    private static String message(Throwable error) {
        try { return clip(error.getMessage(),256); }
        catch (RuntimeException badMessage) { return null; }
    }

    int estimatedBytes() {
        // File and column metadata already belong to the scan. Charge only sample-specific data.
        String message = cause.getMessage();
        return 256 + 2 * (causeType.length() + (raw == null ? 0 : raw.length())
                + (message == null ? 0 : message.length()));
    }
    RowError(String sheet, String header, String field, String raw, long row, int column, Throwable cause) {
        this.sheet=sheet;
        this.header=header;
        this.field=field;
        this.raw=clip(raw,128);
        this.row=row;
        this.column=column;
        this.causeType=clip(cause.getClass().getName(),256);
        this.cause=new Summary(message(cause));
    }
}
