package io.github.chrislee0.rowbind;

/** Parses borrowed characters immediately. Unsupported or ambiguous spellings stay on the text path. */
final class NumberSlice {
    private NumberSlice() {}

    static boolean parse(RowBuffer row, int slot, byte mode, char[] chars, int start, int size,
                         boolean excel, boolean date1904) {
        if (size == 0 || mode <= RowBuffer.TEXT || (mode == RowBuffer.SERIAL && !excel)) return false;
        if (mode == RowBuffer.DECIMAL) {
            try { row.decimal(slot,new java.math.BigDecimal(chars,start,size)); return true; }
            catch (NumberFormatException invalid) { return false; }
        }
        int end = start + size;
        if (mode == RowBuffer.BOOL) {
            if (size != 1 || (chars[start] != '1' && chars[start] != '0')) return false;
            row.set(slot,mode,chars[start]-'0');
            return true;
        }
        boolean negative = chars[start] == '-';
        if (negative && ++start == end) return false;
        // Retain lexical diagnostics for non-canonical integers and narrowing overflow.
        if (mode == RowBuffer.INTEGER && chars[start] == '0' && end-start > 1) return false;
        long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        long value = 0;
        int point = -1;
        for (int i = start; i < end; i++) {
            if (chars[i] == '.' && point < 0 && mode != RowBuffer.INTEGER && i > start && i+1 < end) {
                point = i;
                continue;
            }
            int digit = chars[i]-'0';
            if (digit < 0 || digit > 9 || value < limit/10) return false;
            value *= 10;
            if (value < limit+digit) return false;
            value -= digit;
        }
        if (mode == RowBuffer.INTEGER) {
            row.set(slot,mode,negative ? value : -value);
            return true;
        }
        // Both operands are exact in binary64. Avoid double rounding for float inputs.
        if (value < -9007199254740991L) return false;
        int places = point < 0 ? 0 : end-point-1;
        if (places > 15 || (mode == RowBuffer.FLOAT && places != 0)) return false;
        double divisor = 1;
        for (int i = 0; i < places; i++) divisor *= 10;
        double number = (negative ? (double)value : -(double)value) / divisor;
        if (value == 0) number = negative ? -0.0 : 0.0;
        if (mode == RowBuffer.SERIAL) {
            double days = Math.floor(number);
            double ms = (number-days)*86400000d;
            if (Math.abs(number) > 1e8 || (!date1904 && days == 60)
                    || Math.abs(ms-Math.floor(ms)-0.5) <= 2*Math.ulp(number)*86400000d+1e-7)
                return false;
        }
        row.set(slot,mode,Double.doubleToRawLongBits(number));
        return true;
    }
}
