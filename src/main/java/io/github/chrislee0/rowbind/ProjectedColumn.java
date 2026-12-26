package io.github.chrislee0.rowbind;

import io.github.chrislee0.rowbind.internal.binding.Values;
import java.util.Objects;
import java.util.function.Function;

/** An input header and its compiled conversion for a reusable array cursor. */
public final class ProjectedColumn {
    @FunctionalInterface
    public interface Decoder {
        Object decode(String text, boolean excel, boolean date1904);
    }

    final boolean optional;
    final String[] aliases;
    final Function<String,String> converter;
    final java.time.format.DateTimeFormatter format;
    final Function<Object[],Object> compute;
    final Function<Object,Object> normalize;
    final String header;
    final Decoder decoder;
    final Class<?> type;
    final Function<Object,Object> finish;

    /** Apply one final conversion to a non-null typed value, including native Excel values. */
    public ProjectedColumn(String header, Class<?> type, Function<Object,Object> finish) {
        this(header,type,decoder(type),Objects.requireNonNull(finish,"finish"));
    }

    public ProjectedColumn(String header, Class<?> type) {
        this(header,type,decoder(type),null);
    }

    /** Called only for nonempty input, after any global text conversion. */
    public ProjectedColumn(String header, Decoder decoder) {
        this(header,null,decoder,null);
    }

    ProjectedColumn(String header, Class<?> type, Decoder decoder, Function<Object,Object> finish) {
        this(header,type,decoder,finish,new String[]{header},null,null,null,null,false);
    }

    /** Accept a missing header as null without decoding it. */
    public ProjectedColumn optional() {
        return new ProjectedColumn(header,type,decoder,finish,aliases,converter,format,compute,normalize,true);
    }

    public ProjectedColumn configure(String[] aliases, Function<String,String> converter,
            java.time.format.DateTimeFormatter format, Function<Object[],Object> compute,
            Function<Object,Object> normalize) {
        return new ProjectedColumn(header,type,decoder,finish,aliases,converter,format,compute,normalize,optional);
    }

    private ProjectedColumn(String header, Class<?> type, Decoder decoder, Function<Object,Object> finish,
            String[] aliases, Function<String,String> converter, java.time.format.DateTimeFormatter format,
            Function<Object[],Object> compute, Function<Object,Object> normalize, boolean optional) {
        this.optional = optional;
        this.aliases = aliases.clone();
        this.converter = converter;
        this.format = format;
        this.compute = compute;
        this.normalize = normalize;
        this.finish = finish;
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
