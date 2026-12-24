package io.github.chrislee0.rowbind;
import io.github.chrislee0.rowbind.internal.binding.Values;

import java.util.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Columns are zero-based. Call snapshot before advancing or closing a raw cursor. */
public final class RowView {
    public enum Kind { MISSING, BLANK, STRING, NUMBER, BOOLEAN, ERROR, FORMULA }
    private final String[] values;
    private final Kind[] kinds;
    private final List<String> header;
    private final boolean excel, date1904;
    private final long number;
    private final int width;
    private boolean valid = true;

    RowView(String[] values, Kind[] kinds, List<String> header, boolean excel, boolean date1904, long number, int width) {
        this.width=width;
        this.values=values;
        this.kinds=kinds;
        this.header=header;
        this.excel=excel;
        this.date1904=date1904;
        this.number=number;
    }
    void expire() { valid=false; }
    private void check() { if (!valid) throw new IllegalStateException("Row expired. Use snapshot()"); }
    public long number() { check(); return number; }
    public List<String> headers() { check(); return header; }
    public int size() { check(); return width; }
    private void index(int i) { check(); if (i < 0 || i >= width) throw new IndexOutOfBoundsException(); }
    public Kind kind(int i) { index(i); return kinds[i] == null ? Kind.MISSING : kinds[i]; }
    public String text(int i) { index(i); return values[i]; }
    public BigDecimal decimal(int i) { return new BigDecimal(text(i)); }
    public long longValue(int i) { return decimal(i).longValueExact(); }
    public boolean booleanValue(int i) { return (Boolean)Values.decoder(Boolean.class,null).decode(text(i),excel,date1904); }
    public LocalDateTime dateTime(int i) { return (LocalDateTime)Values.decoder(LocalDateTime.class,null).decode(text(i),excel,date1904); }
    public RowView snapshot() { check(); return new RowView(Arrays.copyOf(values,width),Arrays.copyOf(kinds,width),header,excel,date1904,number,width); }
}
