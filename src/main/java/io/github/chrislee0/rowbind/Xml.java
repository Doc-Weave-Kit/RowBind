package io.github.chrislee0.rowbind;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** One streaming cursor per open package part. */
final class Xml implements Closeable {
    private final int limit;
    private final char[] scalar = new char[64];
    private int scalarLength;
    private final InputStream input;
    private final XMLStreamReader reader;

    static XMLInputFactory factory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setXMLResolver((publicId, systemId, base, ns) -> {
            throw new XMLStreamException("External XML references are disabled");
        });
        return factory;
    }

    Xml(PackageInput zip, String path, XMLInputFactory factory) throws IOException, XMLStreamException {
        limit = zip.scan.limits.cellChars;
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) throw new IOException("Missing XLSX part: " + path);
        input = new BufferedInputStream(zip.getInputStream(entry), 32768);
        try {
            reader = factory.createXMLStreamReader(input);
        } catch (XMLStreamException | RuntimeException e) {
            input.close();
            throw e;
        }
    }

    boolean next() throws XMLStreamException {
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT || event == XMLStreamConstants.END_ELEMENT) return true;
            if (event == XMLStreamConstants.DTD) throw new XMLStreamException("DTD is disabled");
        }
        return false;
    }

    /** Advance within a known element, skipping text and closing tags of nested runs. */
    String child(String parent) throws XMLStreamException {
        while (true) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) return reader.getLocalName();
            if (event == XMLStreamConstants.END_ELEMENT && parent.equals(reader.getLocalName())) return null;
            if (event == XMLStreamConstants.END_DOCUMENT || event == XMLStreamConstants.DTD) {
                throw new XMLStreamException("Invalid content in " + parent);
            }
        }
    }

    boolean start(String tag) {
        return reader.isStartElement() && tag.equals(reader.getLocalName());
    }

    boolean end(String tag) {
        return reader.isEndElement() && tag.equals(reader.getLocalName());
    }

    // Most worksheet cells have only r, or r and t. Inspect both in one pass.
    String cellType;
    String cellReference() {
        String ref = null;
        cellType = null;
        for (int i=0, n=reader.getAttributeCount(); i<n; i++) {
            String key = reader.getAttributeLocalName(i);
            if (reader.getAttributeNamespace(i) != null && !reader.getAttributeNamespace(i).isEmpty()) continue;
            if ("r".equals(key)) ref = reader.getAttributeValue(i);
            else if ("t".equals(key)) cellType = reader.getAttributeValue(i);
        }
        return ref;
    }

    String attr(String name) {
        return reader.getAttributeValue(null, name);
    }

    String required(String name) throws IOException {
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            if (reader.getAttributeLocalName(i).equals(name)) return reader.getAttributeValue(i);
        }
        throw new IOException("Missing " + name + " on " + reader.getLocalName());
    }

    // StAX may recycle its backing array on next(). Keep only a short, owned slice
    // across events. Spill to text for longer values or fragmented large input.
    String readScalar() throws XMLStreamException {
        scalarLength = 0;
        StringBuilder longValue = null;
        while (true) {
            switch (reader.next()) {
                case XMLStreamConstants.CHARACTERS:
                case XMLStreamConstants.CDATA:
                case XMLStreamConstants.SPACE:
                case XMLStreamConstants.ENTITY_REFERENCE:
                    int n = reader.getTextLength();
                    if (n > limit-scalarLength) throw new XMLStreamException("Cell limit exceeded");
                    if (scalarLength+n <= scalar.length) {
                        System.arraycopy(reader.getTextCharacters(),reader.getTextStart(),scalar,scalarLength,n);
                    } else {
                        if (longValue == null) longValue = new StringBuilder().append(scalar,0,scalarLength);
                        longValue.append(reader.getTextCharacters(),reader.getTextStart(),n);
                    }
                    scalarLength += n;
                    break;
                case XMLStreamConstants.END_ELEMENT:
                    return longValue == null ? null : longValue.toString();
                case XMLStreamConstants.COMMENT:
                case XMLStreamConstants.PROCESSING_INSTRUCTION:
                    break;
                default: throw new XMLStreamException("Expected scalar content",reader.getLocation());
            }
        }
    }

    boolean bindScalar(RowScan<?> scan,int column) throws IOException {
        return scan.slice(column,scalar,0,scalarLength);
    }

    String scalarText() { return new String(scalar,0,scalarLength); }

    /** Avoid a builder for the usual single text event. StAX can split entities and long values. */
    String text() throws XMLStreamException {
        String first = null;
        StringBuilder joined = null;
        while (true) {
            switch (reader.next()) {
                case XMLStreamConstants.CHARACTERS:
                case XMLStreamConstants.CDATA:
                case XMLStreamConstants.SPACE:
                case XMLStreamConstants.ENTITY_REFERENCE:
                    if (reader.getTextLength() > limit - (joined != null ? joined.length() : first == null ? 0 : first.length()))
                        throw new XMLStreamException("Cell limit exceeded");
                    if (first == null) first = reader.getText();
                    else {
                        if (joined == null) joined = new StringBuilder(first);
                        joined.append(reader.getTextCharacters(),reader.getTextStart(),reader.getTextLength());
                    }
                    break;
                case XMLStreamConstants.END_ELEMENT:
                    return joined == null ? (first == null ? "" : first) : joined.toString();
                case XMLStreamConstants.COMMENT:
                case XMLStreamConstants.PROCESSING_INSTRUCTION:
                    break;
                default: throw new XMLStreamException("Expected text content", reader.getLocation());
            }
        }
    }

    /** Inspect an unbound v/is element without constructing strings for its text. */
    boolean skipValue() throws XMLStreamException {
        boolean inText = start("v");
        boolean phonetic = false;
        boolean content = false;
        int depth = 1, remaining = limit;
        while (depth != 0) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if (start("rPh")) phonetic = true;
                if (start("t")) inText = !phonetic;
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                depth--;
                if (end("rPh")) phonetic = false;
                if (end("t")) inText = false;
            } else if (inText && (event == XMLStreamConstants.CHARACTERS
                    || event == XMLStreamConstants.CDATA || event == XMLStreamConstants.SPACE)) {
                if ((remaining -= reader.getTextLength()) < 0) throw new XMLStreamException("Cell limit exceeded");
                content |= reader.getTextLength() != 0;
            }
        }
        return content;
    }

    private StringBuilder runs;

    // Append successive runs directly. Decode escapes per run, never across a run boundary.
    private void appendRun(StringBuilder out) throws XMLStreamException {
        int start = out.length();
        boolean escaped = false;
        while (true) {
            switch (reader.next()) {
                case XMLStreamConstants.CHARACTERS:
                case XMLStreamConstants.CDATA:
                case XMLStreamConstants.SPACE:
                case XMLStreamConstants.ENTITY_REFERENCE:
                    int n = reader.getTextLength();
                    if (n > limit-(out.length()-start)) throw new XMLStreamException("Cell limit exceeded");
                    char[] chars = reader.getTextCharacters();
                    int offset = reader.getTextStart();
                    out.append(chars,offset,n);
                    if (!escaped) for (int i=offset;i<offset+n;i++) {
                        if (chars[i]=='_') { escaped=true; break; }
                    }
                    break;
                case XMLStreamConstants.END_ELEMENT:
                    if (escaped) {
                        decodeRun(out,start);
                    }
                    if (out.length() > limit) throw new XMLStreamException("Cell limit exceeded");
                    return;
                case XMLStreamConstants.COMMENT:
                case XMLStreamConstants.PROCESSING_INSTRUCTION:
                    break;
                default: throw new XMLStreamException("Expected text content",reader.getLocation());
            }
        }
    }

    // Compact in place without making a substring of a large run. Do not decode
    // characters produced by an escape a second time.
    static void decodeRun(StringBuilder out, int start) {
        int write = start;
        for (int read=start, end=out.length(); read<end; read++) {
            char ch = out.charAt(read);
            if (ch=='_' && read+6<end && out.charAt(read+1)=='x' && out.charAt(read+6)=='_') {
                int value = 0;
                for (int digit=read+2; digit<read+6; digit++) {
                    int hex = Character.digit(out.charAt(digit),16);
                    if (hex < 0) { value = -1; break; }
                    value = (value<<4) | hex;
                }
                if (value>=0) { ch=(char)value; read+=6; }
            }
            if (write!=read) out.setCharAt(write,ch);
            write++;
        }
        out.setLength(write);
    }

    /** Join rich text runs, excluding phonetic annotations. */
    String richText(String parent) throws XMLStreamException {
        String first = null;
        StringBuilder joined = null;
        String tag;
        while ((tag = child(parent)) != null) {
            if ("rPh".equals(tag)) {
                while (child("rPh") != null) { /* ignore phonetic annotations */ }
            } else if ("t".equals(tag)) {
                if (first == null) first = unescape(text());
                else {
                    if (joined == null) {
                        joined = runs == null ? new StringBuilder(Math.max(64,first.length()*2)) : runs;
                        joined.setLength(0);
                        joined.append(first);
                    }
                    appendRun(joined);
                }
            }
        }
        if (joined == null) return first == null ? "" : first;
        runs = joined.capacity() <= 65536 ? joined : null;
        return joined.toString();
    }

    // One pass only: _x005F_x0041_ encodes the literal text _x0041_.
    static String unescape(String value) {
        int pos = value.indexOf("_x");
        if (pos < 0) return value;
        StringBuilder out = new StringBuilder(value.length());
        int from = 0;
        while (pos >= 0 && pos + 6 < value.length()) {
            int code = 0;
            if (value.charAt(pos + 6) == '_') {
                for (int i = pos + 2; i < pos + 6; i++) {
                    int digit = Character.digit(value.charAt(i), 16);
                    if (digit < 0) { code = -1; break; }
                    code = code * 16 + digit;
                }
                if (code >= 0) {
                    out.append(value, from, pos).append((char) code);
                    from = pos + 7;
                }
            }
            pos = value.indexOf("_x", Math.max(pos + 2, from));
        }
        return out.append(value, from, value.length()).toString();
    }

    @Override public void close() throws IOException {
        try {
            reader.close();
        } catch (XMLStreamException e) {
            throw new IOException(e);
        } finally {
            input.close();
        }
    }
}
