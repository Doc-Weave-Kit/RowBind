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
    // Per scan, independent of the caller's sample count. Includes an allowance for metadata.
    private int sampleBudget = 256 * 1024;
    private final long threshold;
    private final Runnable check;
    private final Mapping.Compiler<T> mapping;
    private final long headerRow;
    private final boolean excel;
    private final Consumer<ReadReport> listener;
    private final long interval, millis;
    private long last = start;
    boolean beforeHeader() { return buffer == null; }
    boolean headerOnly;
    List<String> headers() { return header; }
    private List<String> header = new ArrayList<>();
    private Mapping.Plan<T> plan;
    private RowBuffer buffer;
    private boolean nonempty;
    private long rowChars;
    private int width;
    boolean date1904;
    final java.nio.file.Path file;
    long physical;
    String sheet;
    long read, accepted, errors, tempBytes;
    T current;
    RuntimeException cancelled;

    RowScan(RowBind<?> reader, Mapping.Compiler<T> mapping, long headerRow, boolean excel) {
        file = reader.file;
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
        if (!(check instanceof CancellationToken) && Thread.currentThread().isInterrupted()) throw cancelled = new java.util.concurrent.CancellationException("Read interrupted");
        if (check != null) {
            try { check.run(); }
            catch (RuntimeException e) { cancelled = e; throw e; }
        }
    }

    boolean wants(int column) { return plan == null || plan.slot(column) != 0; }
    void unmappedShared(int length) throws IOException {
        if (length > limits.cellChars || (rowChars += length) > limits.recordBytes)
            throw new IOException("Shared string row limit exceeded");
        if (length != 0) markNonempty();
    }

    void markNonempty() { nonempty = true; }
    void put(int column,String text) throws IOException { put(column,text,RowView.Kind.STRING); }
    void put(int column,String text,RowView.Kind kind) throws IOException {
        if (column >= limits.columns || text.length() > limits.cellChars) throw new IOException("Cell limit exceeded");
        if ((rowChars += text.length()) > limits.recordBytes)
            throw new IOException("Decoded row limit exceeded");
        if (buffer == null) {
            while (header.size() < column) header.add("");
            header.add(text);
            return;
        }
        if (!text.isEmpty()) nonempty = true;
        if (mapping == null) {
            width = Math.max(width,column+1);
            buffer.raw(column,text,kind,limits.columns);
        } else if (!text.isEmpty()) {
            int slot = plan.slot(column);
            if (slot != 0) buffer.set(slot,text);
        }
    }

    byte mode(int column) { return plan == null ? RowBuffer.TEXT : plan.mode(plan.slot(column)); }

    boolean slice(int column, char[] chars, int start, int size) throws IOException {
        if (plan == null) return false;
        int slot = plan.slot(column);
        if (!NumberSlice.parse(buffer,slot,plan.mode(slot),chars,start,size,excel,date1904)) return false;
        if (size > limits.cellChars || (rowChars += size) > limits.recordBytes)
            throw new IOException("Decoded row limit exceeded");
        nonempty = true;
        return true;
    }

    private int deferredNumbers;

    boolean binary(int column, double value, boolean flag) throws IOException {
        byte mode = mode(column);
        if (mode <= RowBuffer.TEXT) return false;
        boolean integral = Math.abs(value) <= 9007199254740991L && value == (long)value;
        long bits = Double.doubleToRawLongBits(value);
        if (mode == RowBuffer.DECIMAL) {
            java.math.BigDecimal decimal;
            if (integral) decimal = java.math.BigDecimal.valueOf((long)value);
            else {
                // Only use a compact scaled long when Double.toString would use
                // plain decimal notation and exactly the same number of digits.
                if (Math.abs(value)>=1e7) return false;
                long cents = Math.round(value*100);
                if (cents/100d != value) return false;
                decimal = cents%10==0 ? java.math.BigDecimal.valueOf(cents/10,1)
                        : java.math.BigDecimal.valueOf(cents,2);
            }
            if (limits.cellChars < 17 && Xlsb.numberText(value).length() > limits.cellChars)
                throw new IOException("Cell limit exceeded");
            buffer.decimal(plan.slot(column),decimal);
            deferredNumbers++;
            nonempty = true;
            return true;
        }
        if (mode == RowBuffer.INTEGER) {
            if (!integral) return false;
            bits = (long)value;
        } else if (mode == RowBuffer.BOOL) {
            if (value != 0 && value != 1) return false;
            bits = (long)value;
        } else if (mode == RowBuffer.FLOAT && !integral && (double)(float)value != value) {
            // Preserve decimal parsing when the double might straddle a float midpoint.
            float rounded = (float)value;
            if (!Float.isFinite(rounded)) return false;
            float neighbor = rounded < value ? Math.nextUp(rounded) : Math.nextDown(rounded);
            if (!Float.isFinite(neighbor) ||
                    Math.abs(value-((double)rounded+neighbor)*0.5) <= Math.ulp(value)) return false;
        } else if (flag && mode == RowBuffer.SERIAL) {
            return false;
        }
        if (limits.cellChars < 25 && Xlsb.numberText(value).length() > limits.cellChars)
            throw new IOException("Cell limit exceeded");
        deferredNumbers++;
        buffer.set(plan.slot(column),mode,bits);
        nonempty = true;
        return true;
    }

    // A finite double's canonical spelling fits in 25 characters. Measure only tight rows.
    void checkLength() throws IOException {
        if (deferredNumbers == 0 || rowChars + 25L*deferredNumbers <= limits.recordBytes) return;
        for (int i = 1; i < plan.width(); i++) {
            if (buffer.tag(i) > RowBuffer.TEXT && (rowChars += buffer.diagnostic(i).length()) > limits.recordBytes)
                throw new IOException("Decoded row limit exceeded");
        }
    }

    void reset() {
        if (mapping == null && current != null) ((RowView)current).expire();
        current = null;
        if (buffer != null) buffer.reset();
        nonempty = false;
        width = header.size();
        rowChars = 0;
        deferredNumbers = 0;
    }

    @SuppressWarnings("unchecked")
    boolean end(long number) {
        if (buffer == null) {
            if (number < headerRow) { header.clear(); return false; }
            if (number != headerRow) throw new IllegalArgumentException("Missing header row " + headerRow);
            header = Collections.unmodifiableList(header);
            if (headerOnly) return true;
            if (mapping == null) {
                buffer = new RowBuffer(header.size(),true);
            } else {
                plan = mapping.compile(header);
                buffer = new RowBuffer(plan.width(),false);
                if (plan.sharedDates) buffer.shareDates();
            }
            return false;
        }
        if (!nonempty) return false;
        physical = number;
        read++;
        current = mapping == null ? (T)new RowView(buffer.text,buffer.kinds,header,excel,date1904,number,width)
                : plan.bind(number,buffer,excel,date1904,this);
        if (current != null) accepted++;
        if (listener != null) {
            boolean due = read % interval == 0;
            if (due || (read & 255) == 0) {
                long now = System.nanoTime();
                if (due || (now-last)/1000000 >= millis) {
                    last = now;
                    listener.accept(new ReadReport(this,ReadReport.Reason.READING));
                }
            }
        }
        return current != null;
    }
    void error(long row,int col,String field,int slot,RuntimeException cause) {
        // Cancellation is control flow, including when raised by a user converter.
        if (cause instanceof java.util.concurrent.CancellationException) throw cause;
        errors++;
        if (policy == ErrorPolicy.FAIL_FAST || (threshold > 0 && errors >= threshold))
            throw new IllegalArgumentException("Row " + row + ", column " + (col+1) + ", field " + field + ": invalid value in "+file+(sheet==null ? "" : " / "+sheet),cause);
        if (samples.size() < retention && sampleBudget > 0) {
            RowError sample = new RowError(sheet,col < 0 ? field : header.get(col),field,
                    slot<0 ? null : buffer.diagnostic(slot),row,col+1,cause);
            int cost = sample.estimatedBytes();
            if (cost > sampleBudget) { sampleBudget = 0; return; }
            sampleBudget -= cost;
            samples.add(sample);
        }
    }
    void complete() {
        if (buffer == null) throw new IllegalArgumentException("Missing header row " + headerRow);
    }
}
