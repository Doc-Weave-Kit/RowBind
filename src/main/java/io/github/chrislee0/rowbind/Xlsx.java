package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import javax.xml.stream.XMLStreamException;

final class Xlsx extends Excel {
    Xlsx(PackageInput zip) {
        super(zip);
    }

    @Override void select(String workbook) throws IOException, XMLStreamException {
        try (Xml xml = new Xml(zip, workbook, factory)) {
            while (xml.next()) {
                if (xml.start("workbookPr")) {
                    String flag = xml.attr("date1904");
                    date1904 = "1".equals(flag) || "true".equalsIgnoreCase(flag);
                }
                if (xml.start("sheet") && selectSheet(xml.required("id"), Xml.unescape(xml.required("name")))) return;
            }
        }
    }

    private Xml xml;
    private long number;
    private boolean inData;
    @Override void init(String path) throws IOException, XMLStreamException {
        part = xml = new Xml(zip,path,factory);
    }

    @Override public long next(RowScan<?> sink) throws IOException, XMLStreamException {
        while (xml.next()) {
            if (xml.start("sheetData")) inData = true;
            if (xml.end("sheetData")) return -1;
            if (!inData || !xml.start("row")) continue;
            String row = xml.attr("r");
            long next = row == null ? number + 1 : Long.parseLong(row);
            if (next <= number || next > 1048576) throw new IOException("Unordered worksheet row " + next);
            number = next;
            int nextColumn = 0, visited = 0;
            String tag;
            while ((tag = xml.child("row")) != null) {
                if (!"c".equals(tag)) continue;
                String ref = xml.cellReference();
                int col = ref == null ? nextColumn : column(ref);
                if (col < nextColumn || col >= 16384 || col >= sink.limits.columns) throw new IOException("Invalid cell position: " + ref);
                if ((++visited & 63) == 0) sink.checkpoint();
                nextColumn = col + 1;
                cell(xml, table, number, col, sink);
            }
            return number;
        }
        throw new IOException("Missing worksheet data");
    }

    private static int column(String ref) throws IOException {
        int number = 0;
        for (int i = 0; i < ref.length(); i++) {
            char ch = ref.charAt(i);
            if (ch < 'A' || ch > 'Z') break;
            if (i >= 3) throw new IOException("Invalid column: " + ref);
            number = number * 26 + ch - 'A' + 1;
        }
        return number - 1;
    }

    private void cell(Xml xml, SharedStrings table, long row, int col, RowScan<?> sink)
            throws IOException, XMLStreamException {
        String type = xml.cellType;
        String value = null;
        String expression = null;
        boolean formula = false, scalar = false;
        boolean capture = sink.wants(col) || "s".equals(type);
        String tag;
        while ((tag = xml.child("c")) != null) {
            if ("f".equals(tag)) {
                checkFormula(row, col);
                formula = true;
                if (formulas == RowBind.FormulaPolicy.FORMULA_TEXT) expression = xml.text();
            } else if (!capture && !formula && ("is".equals(tag) || "v".equals(tag))) {
                if (xml.skipValue()) sink.markNonempty();
            } else if ("is".equals(tag)) {
                scalar = false;
                value = xml.richText("is");
            } else if ("v".equals(tag)) {
                boolean numeric = !formula && sink.mode(col) > RowBuffer.TEXT &&
                        (type == null || "n".equals(type) || "b".equals(type));
                value = numeric ? xml.readScalar() : xml.text();
                scalar = value == null;
            }
        }
        if (expression != null) {
            if (expression.isEmpty()) throw formulaError(row,col,"formula text unavailable");
            sink.put(col,expression,RowView.Kind.FORMULA);
            return;
        }
        if (scalar) {
            if (!formula && xml.bindScalar(sink,col)) return;
            value = xml.scalarText();
        }
        if (formula) validateResult(row, col, type, value);
        if (value == null) {
            sink.put(col,"",RowView.Kind.BLANK);
            return;
        }
        if ("s".equals(type)) {
            try {
                int id = Integer.parseInt(value.trim());
                if (!sink.wants(col)) {
                    sink.unmappedShared(table.length(id));
                    return;
                }
                value = table.get(id);
            } catch (NumberFormatException | IOException e) {
                if (formula) throw formulaError(row, col, "invalid shared string result");
                throw e;
            }
        }
        if ("str".equals(type)) value = Xml.unescape(value);
        RowView.Kind kind = formula ? RowView.Kind.FORMULA : "e".equals(type) ? RowView.Kind.ERROR
            : "b".equals(type) ? RowView.Kind.BOOLEAN : type == null || "n".equals(type)
            ? (value.isEmpty() ? RowView.Kind.BLANK : RowView.Kind.NUMBER) : RowView.Kind.STRING;
        sink.put(col, value, kind);
    }

    private void validateResult(long row, int col, String type, String value) throws IOException {
        if ("e".equals(type)) throw formulaError(row, col, "Excel error " + value);
        if (value == null) throw formulaError(row, col, "missing cached result");
        // A formula returning the empty string is distinct from a missing result.
        if ("str".equals(type) || "inlineStr".equals(type)) return;
        String text = value.trim();
        if (text.isEmpty()) throw formulaError(row, col, "missing cached result");
        if ("s".equals(type)) return; // resolved by the shared string table
        try {
            if (type == null || "n".equals(type)) {
                if (Double.isFinite(new BigDecimal(text).doubleValue())) return;
            } else if ("b".equals(type)) {
                if ("1".equals(text) || "0".equals(text) || "true".equals(text) || "false".equals(text)) return;
            } else if ("d".equals(type)) {
                if (text.contains("T")) DateTimeFormatter.ISO_DATE_TIME.parse(text);
                else LocalDate.parse(text);
                return;
            }
        } catch (NumberFormatException | DateTimeParseException e) {
            // Report the worksheet location below, even for unmapped cells.
        }
        throw formulaError(row, col, "invalid cached result");
    }
}
