package io.github.chrislee0.rowbind;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import static io.github.chrislee0.rowbind.RowBind.*;

/** Per-operation projection, scratch buffers and accounting. */
final class RowScan<T> {
    final long start = System.nanoTime();
    final List<RowError> samples = new ArrayList<>();
    final ReadLimits limits;
    final FormulaPolicy formulas;
    final Storage storage;
    final long budget;
    final ErrorPolicy policy;
    private final int retention;
    private final long threshold;
    private final Runnable check;
    private final Mapping.Compiler<T> mapping;
    private final long headerRow;
    private final boolean excel;
    private final Consumer<ReadReport> listener;
    private final long interval, millis;
    private long last = start;
    private List<String> header = new ArrayList<>();
    private Mapping.Plan<T> plan;
    private String[] values;
    // XLSB exact integers only. Long.MIN_VALUE cannot be a fast-path value.
    private long[] integers;
    private RowView.Kind[] kinds;
    private boolean nonempty;
    private long rowChars;
    private int width;
    boolean date1904;
    String sheet;
    long read, accepted, errors, tempBytes;
    T current;
    RuntimeException cancelled;

    RowScan(RowBind<?> reader, Mapping.Compiler<T> mapping, long headerRow, boolean excel) {
        this.mapping = mapping;
        this.headerRow = headerRow;
        this.excel = excel;
        check = reader.check;
        limits = reader.limits;
        formulas = reader.formulas;
        storage = reader.storage;
        budget = reader.budget;
        policy = reader.policy;
        retention = reader.retention;
        threshold = reader.threshold;
        listener = reader.listener;
        interval = reader.interval;
        millis = reader.millis;
    }

    void checkpoint() {
        if (check != null) {
            try { check.run(); }
            catch (RuntimeException e) { cancelled = e; throw e; }
        }
    }

    boolean wants(int column) { return plan == null || plan.slot(column) != 0; }
    void markNonempty() { nonempty = true; }
    void put(int column,String text) throws IOException { put(column,text,RowView.Kind.STRING); }
    void put(int column,String text,RowView.Kind kind) throws IOException {
        if (column >= limits.columns || text.length() > limits.cellChars) throw new IOException("Cell limit exceeded");
        if ((rowChars += text.length()) > limits.recordBytes)
            throw new IOException("Decoded row limit exceeded");
        if (values == null) {
            while (header.size() < column) header.add("");
            header.add(text);
            return;
        }
        if (!text.isEmpty()) nonempty = true;
        if (mapping == null) {
            width = Math.max(width,column+1);
            if (column >= values.length) {
                int length = Math.min(limits.columns,Math.max(column+1,values.length*2));
                values = Arrays.copyOf(values,length);
                kinds = Arrays.copyOf(kinds,length);
            }
            values[column] = kind == RowView.Kind.BLANK ? null : text;
            kinds[column] = kind;
        } else if (!text.isEmpty()) {
            int slot = plan.slot(column);
            if (slot != 0) values[slot] = text;
        }
    }

    boolean putIntegral(int column, long value) throws IOException {
        if (plan == null) return false;
        int slot = plan.slot(column);
        if (!plan.acceptsIntegral(slot)) return false;
        // Preserve the old text-based limits without allocating a decimal string.
        long magnitude = Math.abs(value);
        int chars = value < 0 ? 2 : 1;
        while (magnitude >= 10) { magnitude /= 10; chars++; }
        if (column >= limits.columns || chars > limits.cellChars) throw new IOException("Cell limit exceeded");
        if ((rowChars += chars) > limits.recordBytes) throw new IOException("Decoded row limit exceeded");
        if (integers == null) {
            integers = new long[plan.width()];
            Arrays.fill(integers, Long.MIN_VALUE);
        }
        integers[slot] = value;
        nonempty = true;
        return true;
    }

    void reset() {
        if (mapping == null && current != null) ((RowView)current).expire();
        current = null;
        if (values != null) Arrays.fill(values,null);
        if (integers != null) Arrays.fill(integers,Long.MIN_VALUE);
        if (kinds != null) Arrays.fill(kinds,null);
        nonempty = false;
        width = header.size();
        rowChars = 0;
    }

    @SuppressWarnings("unchecked")
    boolean end(long number) {
        if (values == null) {
            if (number < headerRow) { header.clear(); return false; }
            if (number != headerRow) throw new IllegalArgumentException("Missing header row " + headerRow);
            header = Collections.unmodifiableList(header);
            if (mapping == null) {
                values = new String[header.size()];
                kinds = new RowView.Kind[header.size()];
            } else {
                plan = mapping.compile(header);
                values = new String[plan.width()];
            }
            return false;
        }
        if (!nonempty) return false;
        read++;
        current = mapping == null ? (T)new RowView(values,kinds,header,excel,date1904,number,width)
                : plan.bind(number,values,integers,excel,date1904,this);
        if (current != null) accepted++;
        if (listener != null && (read % interval == 0 || (read % 256 == 0 && (System.nanoTime()-last)/1000000 >= millis))) {
            last = System.nanoTime();
            listener.accept(new ReadReport(this,ReadReport.Reason.READING));
        }
        return current != null;
    }
    void error(long row,int col,String field,String text,RuntimeException cause) {
        errors++;
        if (policy == ErrorPolicy.FAIL_FAST || (threshold > 0 && errors >= threshold))
            throw new IllegalArgumentException("Row " + row + ", column " + (col+1) + ", field " + field + ": invalid value",cause);
        if (samples.size() < retention)
            samples.add(new RowError(sheet,header.get(col),field,text,row,col+1,cause));
    }
    void complete() {
        if (values == null) throw new IllegalArgumentException("Missing header row " + headerRow);
    }
}
