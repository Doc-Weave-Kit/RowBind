package io.github.chrislee0.rowbind;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;

/** Shared OPC package traversal, worksheet selection and formula policy. */
abstract class Excel implements RowSource {
    final PackageInput zip;
    final XMLInputFactory factory = Xml.factory();
    private final Map<String, String> worksheets = new HashMap<>();
    private String strings;
    private int wanted;
    private String wantedName;
    private String selected;
    private String sheetName;
    boolean date1904;
    SharedStrings table;
    java.io.Closeable part;
    RowBind.FormulaPolicy formulas;

    Excel(PackageInput zip) {
        this.zip = zip;
    }

    private java.util.List<String> names;

    static java.util.List<String> names(Path path, boolean binary, RowScan<?> scan) throws IOException {
        try (PackageInput zip = new PackageInput(path,scan)) {
            if (zip.size() > scan.limits.entries) throw new IOException("ZIP entry limit exceeded");
            Excel book = binary ? new Xlsb(zip) : new Xlsx(zip);
            book.names = new java.util.ArrayList<>();
            String workbook = book.workbookPath();
            book.relationships(workbook);
            book.select(workbook);
            return java.util.Collections.unmodifiableList(book.names);
        } catch (XMLStreamException e) { throw new IOException("Invalid workbook",e); }
    }

    static Excel open(Path path, boolean binary, int index, String name, RowScan<?> sink) throws IOException {
        PackageInput zip = new PackageInput(path,sink);
        try {
            if (zip.size() > sink.limits.entries) throw new IOException("ZIP entry limit exceeded");
            Excel book = binary ? new Xlsb(zip) : new Xlsx(zip);
            book.wanted = index;
            book.wantedName = name;
            book.formulas = sink.formulas;
            String workbook = book.workbookPath();
            book.relationships(workbook);
            book.select(workbook);
            if (book.selected == null)
                throw new IllegalArgumentException("Worksheet not found: " + (name == null ? index : name));
            sink.sheet = book.sheetName;
            sink.date1904 = book.date1904;
            book.table = new SharedStrings(zip,book.strings,book.factory,binary);
            book.init(book.selected);
            return book;
        } catch (IOException | RuntimeException | Error | XMLStreamException failure) {
            try { zip.close(); } catch (IOException e) { failure.addSuppressed(e); }
            if (failure instanceof XMLStreamException) throw new IOException("Invalid XML in "+path+": "+failure.getMessage(),failure);
            if (failure instanceof IOException) throw (IOException)failure;
            if (failure instanceof RuntimeException) throw (RuntimeException)failure;
            throw (Error)failure;
        }
    }

    @Override public void close() throws IOException {
        try (PackageInput archive = zip; SharedStrings strings = table; java.io.Closeable worksheet = part) {
            // Close in reverse ownership order, suppressing subsequent failures.
        }
    }

    abstract void init(String path) throws IOException, XMLStreamException;

    abstract void select(String workbook) throws IOException, XMLStreamException;



    final boolean selectSheet(String id, String name) {
        String part = worksheets.get(id);
        if (part == null) return false;
        if (names != null) { names.add(name); return false; }
        if (wantedName == null ? wanted-- != 0 : !wantedName.equals(name)) return false;
        selected = part;
        sheetName = name;
        return true;
    }

    final void checkFormula(long row, int column) throws IOException {
        if (formulas == RowBind.FormulaPolicy.REJECT) throw formulaError(row, column, "disabled; use formulaPolicy(CACHED_VALUE) to read cached results");
    }

    final IOException formulaError(long row, int column, String reason) {
        StringBuilder letters = new StringBuilder();
        for (int i = column + 1; i > 0; i = (i - 1) / 26) letters.append((char) ('A' + (i - 1) % 26));
        return new IOException("Formula at " + sheetName + "!" + letters.reverse() + row + ": " + reason);
    }

    private String workbookPath() throws IOException, XMLStreamException {
        try (Xml xml = new Xml(zip, "_rels/.rels", factory)) {
            while (xml.next()) {
                if (xml.start("Relationship") && xml.required("Type").endsWith("/officeDocument")) {
                    return target("", xml);
                }
            }
        }
        throw new IOException("Missing workbook relationship");
    }

    private void relationships(String book) throws IOException, XMLStreamException {
        int slash = book.lastIndexOf('/') + 1;
        String rels = book.substring(0, slash) + "_rels/" + book.substring(slash) + ".rels";
        try (Xml xml = new Xml(zip, rels, factory)) {
            while (xml.next()) {
                if (!xml.start("Relationship")) continue;
                String type = xml.required("Type");
                if (type.endsWith("/worksheet")) worksheets.put(xml.required("Id"), target(book, xml));
                if (type.endsWith("/sharedStrings")) strings = target(book, xml);
            }
        }
    }

    private static String target(String base, Xml xml) throws IOException {
        if ("External".equalsIgnoreCase(xml.attr("TargetMode"))) throw new IOException("External Excel part");
        String path = xml.required("Target").replace(" ", "%20");
        try {
            URI resolved = URI.create("/" + base.replace(" ", "%20")).resolve(path).normalize();
            if (resolved.isAbsolute() || resolved.getAuthority() != null || resolved.getPath().startsWith("/../")) {
                throw new IOException("Invalid Excel relationship target");
            }
            return resolved.getPath().substring(1);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid Excel relationship", e);
        }
    }
}
