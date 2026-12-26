package io.github.chrislee0.rowbind;

import java.util.Arrays;
import java.time.*;
import java.util.Date;
import io.github.chrislee0.rowbind.internal.binding.Values;

/** Owned by one scan. Raw views borrow text and source kinds only until reset. */
final class RowBuffer {
    static final byte EMPTY = 0, TEXT = 1, INTEGER = 2, REAL = 3, BOOL = 4, SERIAL = 5;
    String[] text;
    RowView.Kind[] kinds;
    private final byte[] tags;
    private long[] bits;
    private java.math.BigDecimal[] decimals;
    private int[] dirty;
    private int used;
    private boolean unsorted;

    int[] sparseSlots() {
        if (dirty == null || used*4 >= tags.length) return null;
        if (unsorted) Arrays.sort(dirty,0,used);
        dirty[used] = 0;
        return dirty;
    }
    private LocalDateTime[] dates;

    void decimal(int slot, java.math.BigDecimal value) {
        if (decimals == null) decimals = new java.math.BigDecimal[tags.length];
        decimals[slot] = value;
        set(slot,DECIMAL,0);
    }

    private void mark(int slot) {
        if (dirty != null && tags[slot] == EMPTY) {
            if (used > 0 && dirty[used-1] > slot) unsorted = true;
            dirty[used++] = slot;
        }
    }

    RowBuffer(int size, boolean raw) {
        text = new String[size];
        tags = raw ? null : new byte[size];
        if (!raw && size >= 256) dirty = new int[size];
        if (raw) kinds = new RowView.Kind[size];
    }

    void raw(int index, String value, RowView.Kind kind, int limit) {
        if (index >= text.length) {
            int size = Math.min(limit,Math.max(index+1,text.length*2));
            text = Arrays.copyOf(text,size);
            kinds = Arrays.copyOf(kinds,size);
        }
        text[index] = kind == RowView.Kind.BLANK ? null : value;
        kinds[index] = kind;
    }

    void set(int slot, String value) {
        mark(slot);
        tags[slot] = TEXT;
        text[slot] = value;
    }

    void set(int slot, byte tag, long payload) {
        if (bits == null) bits = new long[tags.length];
        mark(slot);
        tags[slot] = tag;
        bits[slot] = payload;
    }

    byte tag(int slot) { return tags[slot]; }
    long bits(int slot) { return bits[slot]; }

    static byte mode(Class<?> type) {
        if (type == Long.class || type == long.class || type == Integer.class || type == int.class
                || type == Byte.class || type == byte.class || type == Short.class || type == short.class)
            return INTEGER;
        if (type == java.math.BigDecimal.class) return DECIMAL;
        if (type == Double.class || type == double.class) return REAL;
        if (type == Float.class || type == float.class) return FLOAT;
        if (type == Boolean.class || type == boolean.class) return BOOL;
        if (type == LocalDate.class || type == LocalTime.class || type == LocalDateTime.class || type == Date.class)
            return SERIAL;
        return TEXT;
    }

    static final byte FLOAT = 6, DECIMAL = 7;

    // The parse mode is shared by all destinations of a slot. The target code
    // belongs to a single destination and is resolved once at header binding.
    private static final byte INT32=8, INT16=9, INT8=10, DAY=11, TIME=12, INSTANT=13;

    static byte target(Class<?> type) {
        if (type==int.class || type==Integer.class) return INT32;
        if (type==short.class || type==Short.class) return INT16;
        if (type==byte.class || type==Byte.class) return INT8;
        if (type==LocalDate.class) return DAY;
        if (type==LocalTime.class) return TIME;
        if (type==Date.class) return INSTANT;
        return mode(type);
    }

    Object nativeValue(int slot, byte target, boolean epoch, ZoneId zone) {
        long value = bits[slot];
        switch (target) {
            case INTEGER: return value;
            case INT32: return Math.toIntExact(value);
            case INT16:
                if ((short)value != value) throw new ArithmeticException("Short overflow");
                return (short)value;
            case INT8:
                if ((byte)value != value) throw new ArithmeticException("Byte overflow");
                return (byte)value;
            case BOOL: return value!=0;
            case REAL: return Double.longBitsToDouble(value);
            case FLOAT: return (float)Double.longBitsToDouble(value);
            case DECIMAL: return decimals[slot];
            case DAY:
                double serial = Double.longBitsToDouble(value);
                if (dates==null && Math.abs(serial)<=1e9 && serial==(long)serial)
                    return Values.excelDay((long)serial,epoch);
                return local(slot,epoch).toLocalDate();
            case TIME: return local(slot,epoch).toLocalTime();
            case INSTANT: return Date.from(local(slot,epoch).atZone(zone).toInstant());
            case SERIAL: return local(slot,epoch);
            default: throw new IllegalStateException("Expected native column");
        }
    }

    private LocalDateTime local(int slot,boolean epoch) {
        if (dates != null && dates[slot] != null) return dates[slot];
        LocalDateTime value = Values.excelDate(Double.longBitsToDouble(bits[slot]),epoch);
        if (dates != null) dates[slot] = value;
        return value;
    }

    String diagnostic(int slot) {
        // Empty slots have no payload. bits may be unallocated or belong to a previous row.
        if (tags[slot] == EMPTY) return null;
        if (text[slot] != null) return text[slot];
        if (tags[slot] == DECIMAL) return decimals[slot].toString();
        if (tags[slot] == INTEGER || tags[slot] == BOOL) return Long.toString(bits[slot]);
        return Xlsb.numberText(Double.longBitsToDouble(bits[slot]));
    }

    void shareDates() { dates = new LocalDateTime[tags.length]; }

    void reset() {
        if (dirty != null) {
            unsorted = false;
            while (used > 0) {
                int slot = dirty[--used];
                tags[slot] = EMPTY;
                text[slot] = null;
                if (decimals != null) decimals[slot] = null;
                if (dates != null) dates[slot] = null;
            }
            return;
        }
        if (decimals != null) Arrays.fill(decimals,null);
        if (dates != null) Arrays.fill(dates,null);
        Arrays.fill(text,null);
        if (tags != null) Arrays.fill(tags,EMPTY);
        if (kinds != null) Arrays.fill(kinds,null);
    }
}
