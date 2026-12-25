package io.github.chrislee0.rowbind;

import io.github.chrislee0.rowbind.internal.binding.Values;
import java.util.Objects;

/** A required input header and its compiled conversion for a reusable array cursor. */
public final class ProjectedColumn {
    @FunctionalInterface
    public interface Decoder {
        Object decode(String text, boolean excel, boolean date1904);
    }

    final String header;
    final Decoder decoder;
    final Class<?> type;

    public ProjectedColumn(String header, Class<?> type) {
        this(header,type,decoder(type));
    }

    /** Called only for nonempty input, after any global text conversion. */
    public ProjectedColumn(String header, Decoder decoder) {
        this(header,null,decoder);
    }

    private ProjectedColumn(String header, Class<?> type, Decoder decoder) {
        if (header == null || header.isEmpty()) throw new IllegalArgumentException("Missing projected header");
        this.header = header;
        this.type = type;
        this.decoder = Objects.requireNonNull(decoder,"decoder");
    }

    /** Use the same type conversions and Excel epochs as DTO fields. */
    public static Decoder decoder(Class<?> type) {
        return Values.decoder(Objects.requireNonNull(type,"type"),null)::decode;
    }
}
