package io.github.chrislee0.rowbind;

import java.io.IOException;
import javax.xml.stream.XMLStreamException;

/** Workbook and worksheet streams, using MS-XLSB section 2.3.2 record numbers. */
final class Xlsb extends Excel {
    private static final int ROW = 0, BLANK = 1, RK = 2, ERROR = 3, BOOL = 4, REAL = 5,
            STRING = 6, SHARED = 7, FORMULA_STRING = 8, FORMULA_NUMBER = 9,
            FORMULA_BOOL = 10, FORMULA_ERROR = 11, RICH = 62;
    private static final int BEGIN_DATA = 145, END_DATA = 146, WB_PROP = 153, BUNDLE_SHEET = 156;

    Xlsb(PackageInput zip) {
        super(zip);
    }

    @Override void select(String workbook) throws IOException {
        try (Biff in = new Biff(zip, workbook)) {
            int type;
            while ((type = in.next()) >= 0) {
                if (type == WB_PROP) date1904 = (in.i32() & 1) != 0;
                if (type != BUNDLE_SHEET) continue;
                in.skip(4); // visibility
                // Some older producers insert a reserved DWORD before the nonzero sheet ID.
                if (in.i32() == 0) in.skip(4);
                int length = in.i32();
                if (length != -1 && selectSheet(in.wide(length), in.wide())) return;
            }
        }
    }

    private Biff in;
    private int nextColumn;
    private long row;
    private boolean inData, done, pending;

    @Override void init(String path) throws IOException { part = in = new Biff(zip,path); }

    @Override public long next(RowScan<?> sink) throws IOException, XMLStreamException {
        if (done) return -1;
        int type, visited = 0;
        while ((type = pending ? ROW : in.next()) >= 0) {
            if (type == BEGIN_DATA) inData = true;
            if (!inData) continue;
            if (type == END_DATA) {
                done = true;
                return row == 0 ? -1 : row;
            }
            if (type == ROW) {
                if (!pending && row != 0) {
                    pending = true;
                    return row;
                }
                pending = false;
                long next = 1L + in.i32();
                if (next <= row || next > 1048576) throw new IOException("Invalid XLSB row " + next);
                row = next;
                nextColumn = 0;
            } else if (type <= 18 || type == RICH) {
                if (row == 0) throw new IOException("XLSB cell before first row");
                boolean shortCell = type >= 12 && type <= 18;
                int col = shortCell ? nextColumn : in.i32();
                if (col < nextColumn || col >= 16384 || col >= sink.limits.columns)
                    throw new IOException("Invalid XLSB column " + col);
                if ((++visited & 63) == 0) sink.checkpoint();
                nextColumn = col + 1;
                in.skip(4);
                int kind = shortCell ? type - 11 : type;
                if (!sink.wants(col)) {
                    if (kind == SHARED) {
                        sink.unmappedShared(table.length(in.i32()));
                        continue;
                    }
                    if (skipLiteral(in,kind,sink)) continue;
                }
                RowView.Kind cell = kind >= FORMULA_STRING && kind <= FORMULA_ERROR ? RowView.Kind.FORMULA
                    : kind == BLANK ? RowView.Kind.BLANK : kind == BOOL ? RowView.Kind.BOOLEAN
                    : kind == RK || kind == REAL ? RowView.Kind.NUMBER
                    : kind == ERROR ? RowView.Kind.ERROR : RowView.Kind.STRING;
                if (kind == RK || kind == REAL || kind == BOOL || kind == FORMULA_NUMBER || kind == FORMULA_BOOL) {
                    boolean formula = kind == FORMULA_NUMBER || kind == FORMULA_BOOL;
                    boolean flag = kind == BOOL || kind == FORMULA_BOOL;
                    if (formula) checkCached(row,col);
                    double numeric;
                    try {
                        numeric = flag ? in.u8() : kind == RK ? rk(in.i32()) : in.real();
                        if (flag && numeric > 1) throw new IOException("Invalid boolean result");
                        if (!Double.isFinite(numeric)) throw new IOException("Non-finite numeric result");
                        if (formula) in.formulaTail();
                    } catch (IOException e) {
                        if (!formula) throw e;
                        IOException failure = formulaError(row,col,e.getMessage());
                        failure.initCause(e);
                        throw failure;
                    }
                    if (!sink.binary(col,numeric,flag)) sink.put(col,numberText(numeric),cell);
                } else {
                    sink.put(col, value(in, kind, row, col, table), cell);
                }
            }
        }
        throw new IOException("Missing XLSB end of worksheet data");
    }

    // Skip formatting, never validation. Formulas and shared strings always take the regular path.
    private static boolean skipLiteral(Biff in, int type, RowScan<?> sink) throws IOException {
        switch (type) {
            case STRING:
            case RICH:
                if (type == RICH) in.skip(1);
                if (in.skipWide()) sink.markNonempty();
                return true;
            case RK:
            case REAL:
                double value = type == RK ? rk(in.i32()) : in.real();
                if (!Double.isFinite(value)) throw new IOException("Non-finite numeric result");
                sink.markNonempty();
                return true;
            default: return false;
        }
    }

    private void checkCached(long row,int col) throws IOException {
        checkFormula(row,col);
        if (formulas == RowBind.FormulaPolicy.FORMULA_TEXT)
            throw formulaError(row,col,"XLSB formula text unavailable");
    }

    private String value(Biff in, int type, long row, int col, SharedStrings table)
            throws IOException, XMLStreamException {
        boolean formula = type >= FORMULA_STRING && type <= FORMULA_ERROR;
        if (formula) checkCached(row,col);
        try {
            String result;
            switch (type) {
                case BLANK: return "";
                case ERROR: return error(in.u8());
                case RICH: return in.rich();
                case SHARED: return table.get(in.i32());
                case STRING:
                case FORMULA_STRING:
                    result = in.wide();
                    break;
                case FORMULA_ERROR:
                    throw new IOException("Excel error " + error(in.u8()));
                default: throw new IOException("Unknown XLSB cell type " + type);
            }
            if (formula) in.formulaTail();
            return result;
        } catch (IOException e) {
            if (!formula) throw e;
            IOException failure = formulaError(row, col, e.getMessage());
            failure.initCause(e);
            throw failure;
        }
    }

    private static double rk(int raw) {
        // Two low bits select /100 scaling and signed integer vs high IEEE-754 bits.
        double value = (raw & 2) != 0 ? raw >> 2 : Double.longBitsToDouble((long) (raw & ~3) << 32);
        return (raw & 1) == 0 ? value : value / 100.0;
    }

    static String numberText(double value) {
        if (Math.abs(value) <= 9007199254740991L && value == (long) value) return Long.toString((long) value);
        return Double.toString(value);
    }

    private static String error(int code) {
        switch (code) {
            case 0: return "#NULL!";
            case 7: return "#DIV/0!";
            case 15: return "#VALUE!";
            case 23: return "#REF!";
            case 29: return "#NAME?";
            case 36: return "#NUM!";
            case 42: return "#N/A";
            case 43: return "#GETTING_DATA";
            default: return "#ERROR(" + code + ")";
        }
    }
}
