package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.ProjectedColumn;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.sql.Date;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Objects;
import java.util.function.*;
import java.time.format.DateTimeFormatter;
import io.github.chrislee0.rowbind.RowBind;

/** Immutable metadata. Use the destination column name for ordinal-to-name mappings. */
public final class BulkColumn {
    private static final int[] NANO_UNITS = {1000000000,100000000,10000000,1000000,100000,10000,1000,100};
    private static final LocalDateTime DATETIME_MIN = LocalDateTime.of(1753,1,1,0,0);
    // Half a 1/300-second tick before midnight. The next nanosecond rounds into year 10000.
    private static final LocalDateTime DATETIME_LAST_INPUT = LocalDateTime.of(9999,12,31,23,59,59,998333333);
    private final boolean legacyDatetime;
    final String name;
    final int type, precision, scale;
    private final Class<?> valueClass;
    final Charset charset;
    private final Rule rule;

    private static final class Rule {
        String[] aliases;
        Function<String,String> converter;
        DateTimeFormatter format;
        Function<Object[],Object> compute;
        Object fallback;
        boolean optional, trim, required, truncate, emptyAsNull;
        Rule(String name) { aliases = new String[]{name}; }
        Rule(Rule r) {
            aliases = r.aliases;
            converter = r.converter;
            format = r.format;
            compute = r.compute;
            fallback = r.fallback;
            optional = r.optional;
            trim = r.trim;
            required = r.required;
            truncate = r.truncate;
            emptyAsNull = r.emptyAsNull;
        }
    }

    private BulkColumn(String name, int type, int precision, int scale, Class<?> valueClass, Charset charset) {
        this(name,type,precision,scale,valueClass,charset,new Rule(name),false);
    }

    private BulkColumn(String name, int type, int precision, int scale, Class<?> valueClass, Charset charset,
                       Rule rule, boolean legacyDatetime) {
        if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("Missing column name");
        this.legacyDatetime = legacyDatetime;
        this.rule = rule;
        this.name = name;
        this.type = type;
        this.precision = precision;
        this.scale = scale;
        this.valueClass = valueClass;
        this.charset = charset;
    }

    private BulkColumn with(Consumer<Rule> change) {
        Rule copy = new Rule(rule);
        change.accept(copy);
        return new BulkColumn(name,type,precision,scale,valueClass,charset,copy,legacyDatetime);
    }

    public BulkColumn from(String... headers) {
        if (headers == null || headers.length == 0) throw new IllegalArgumentException("Missing source header");
        for (String h : headers) if (h == null || h.isEmpty()) throw new IllegalArgumentException("Missing source header");
        return with(r -> { r.aliases = headers.clone(); r.compute = null; });
    }

    public BulkColumn convert(Function<String,String> converter) {
        return with(r -> r.converter = Objects.requireNonNull(converter));
    }
    public BulkColumn format(String pattern) { return format(RowBind.dateFormat(pattern)); }
    public BulkColumn format(DateTimeFormatter format) {
        if (type != Types.TIMESTAMP && type != Types.DATE) throw new IllegalArgumentException("Expected a date column");
        return with(r -> r.format = Objects.requireNonNull(format));
    }
    public BulkColumn computed(Function<Object[],Object> fn) { return with(r -> r.compute = Objects.requireNonNull(fn)); }
    /** Configure once, independently of the runtime validation level. */
    public BulkColumn constant(Object value) {
        Object typed = configuredValue(value);
        return computed(row -> typed);
    }

    public BulkColumn defaultValue(Object value) {
        Object typed = configuredValue(value);
        return with(r -> r.fallback = typed);
    }

    private Object configuredValue(Object value) {
        if (value == null) return null;
        if (valueClass.isInstance(value)) {
            if (type == Types.TINYINT && !isTinyint((Short)value))
                throw configurationError("outside 0–255",null);
            // Freeze mutable configuration before another thread can observe the writer.
            if (value instanceof byte[]) return ((byte[])value).clone();
            if (value instanceof Timestamp) {
                Timestamp time = (Timestamp)value;
                Timestamp copy = new Timestamp(time.getTime());
                copy.setNanos(time.getNanos());
                return copy;
            }
            if (value instanceof Date) return new Date(((Date)value).getTime());
            return value;
        }
        if (!(value instanceof Number) || (type != Types.BIT && !Number.class.isAssignableFrom(valueClass)))
            throw configurationError("expected "+valueClass.getSimpleName(),null);

        BigDecimal number;
        if (value instanceof BigDecimal) number = (BigDecimal)value;
        else if (value instanceof BigInteger) number = new BigDecimal((BigInteger)value);
        else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            number = BigDecimal.valueOf(((Number)value).longValue());
        else if (value instanceof Float || value instanceof Double) {
            double d = ((Number)value).doubleValue();
            if (!Double.isFinite(d)) throw configurationError("non-finite number",null);
            // Preserve the actual binary value, including integers above 2^53.
            number = new BigDecimal(d);
        } else throw configurationError("unsupported numeric type "+value.getClass().getName(),null);

        try {
            switch (type) {
                case Types.BIT:
                    if (number.signum()==0) return false;
                    if (number.compareTo(BigDecimal.ONE)==0) return true;
                    throw configurationError("expected 0 or 1",null);
                case Types.TINYINT:
                    if (number.signum()<0 || number.compareTo(BigDecimal.valueOf(255))>0)
                        throw configurationError("outside 0–255",null);
                    return number.shortValueExact();
                case Types.SMALLINT: return number.shortValueExact();
                case Types.INTEGER: return number.intValueExact();
                case Types.BIGINT: return number.longValueExact();
                case Types.DECIMAL: return number;
                default: throw configurationError("unsupported conversion",null);
            }
        } catch (ArithmeticException invalid) {
            throw configurationError("fractional value or integer overflow",invalid);
        }
    }

    private IllegalArgumentException configurationError(String reason, Throwable cause) {
        return new IllegalArgumentException("Column "+name+" ("+JDBCType.valueOf(type)+"): "+reason,cause);
    }

    public BulkColumn trim() { return with(r -> r.trim = true); }
    /** Allow a missing file header. Defaults and required value checks still apply. */
    public BulkColumn optional() { return with(r -> r.optional = true); }
    public BulkColumn required() { return with(r -> r.required = true); }
    public BulkColumn emptyAsNull() { return with(r -> r.emptyAsNull = true); }
    public BulkColumn truncate() {
        if (type != Types.NVARCHAR) throw new IllegalArgumentException("Automatic truncation requires nvarchar");
        return with(r -> r.truncate = true);
    }

    private Object normalize(Object value) {
        if (value instanceof String) {
            String text = (String)value;
            if (rule.trim) text = text.trim();
            value = text.isEmpty() && rule.emptyAsNull ? null : text;
        }
        if (value == null) value = rule.fallback;
        // Defaults and computed values bypass the core's exact Short conversion.
        if (value != null && (type == Types.TINYINT || type == Types.SMALLINT)) {
            if (!(value instanceof Short)) throw new IllegalArgumentException("Expected Short for "+name);
            if (type == Types.TINYINT && !isTinyint((Short)value))
                throw new IllegalArgumentException("Expected tinyint (0–255) for "+name);
        }
        if (rule.required && value == null) throw new IllegalArgumentException("Missing "+name);
        if (value != null && rule.truncate && ((String)value).length() > precision) {
            String text = (String)value;
            int end = Character.isHighSurrogate(text.charAt(precision-1)) ? precision-1 : precision;
            return text.substring(0,end);
        }
        return value;
    }

    ProjectedColumn projection() {
        boolean normalize = rule.trim || rule.required || rule.fallback != null || rule.truncate || rule.emptyAsNull
                || type == Types.TINYINT || (type == Types.SMALLINT && rule.compute != null);
        ProjectedColumn base = baseProjection();
        return (rule.optional ? base.optional() : base).configure(rule.aliases,rule.converter,rule.format,rule.compute,
                normalize ? this::normalize : null);
    }

    private ProjectedColumn baseProjection() {
        String header = name;
        switch (type) {
            case Types.DATE:
                return new ProjectedColumn(header,LocalDate.class,value -> Date.valueOf((LocalDate)value));
            case Types.TIMESTAMP:
                return new ProjectedColumn(header,LocalDateTime.class,value -> Timestamp.valueOf((LocalDateTime)value));
            case Types.VARBINARY:
                return new ProjectedColumn(header,(text,excel,epoch) -> Base64.getDecoder().decode(text));
            default:
                return new ProjectedColumn(header,valueClass);
        }
    }

    private static boolean isTinyint(short value) { return value >= 0 && value <= 255; }

    /** SQL Server tinyint is unsigned. Supply a Short in custom arrays. */
    public static BulkColumn tinyint(String name) {
        return new BulkColumn(name,Types.TINYINT,3,0,Short.class,null);
    }

    public static BulkColumn smallint(String name) {
        return new BulkColumn(name,Types.SMALLINT,5,0,Short.class,null);
    }

    public static BulkColumn integer(String name) {
        return new BulkColumn(name,Types.INTEGER,10,0,Integer.class,null);
    }

    public static BulkColumn bigint(String name) {
        return new BulkColumn(name,Types.BIGINT,19,0,Long.class,null);
    }

    public static BulkColumn bit(String name) {
        return new BulkColumn(name,Types.BIT,1,0,Boolean.class,null);
    }

    public static BulkColumn decimal(String name, int precision, int scale) {
        if (precision < 1 || precision > 38 || scale < 0 || scale > precision)
            throw new IllegalArgumentException("Invalid decimal precision or scale");
        return new BulkColumn(name,Types.DECIMAL,precision,scale,BigDecimal.class,null);
    }

    public static BulkColumn date(String name) {
        return new BulkColumn(name,Types.DATE,10,0,Date.class,null);
    }

    /** Legacy SQL Server datetime. Leave rounding to the driver/server. */
    public static BulkColumn datetime(String name) {
        // Allow the full Timestamp.toString() in the driver's temporal text mode.
        return new BulkColumn(name,Types.TIMESTAMP,29,3,Timestamp.class,null,new Rule(name),true);
    }

    public static BulkColumn datetime2(String name, int scale) {
        if (scale < 0 || scale > 7) throw new IllegalArgumentException("Invalid datetime2 scale");
        // Timestamp.toString includes ".0" even at scale zero in the driver's text mode.
        return new BulkColumn(name,Types.TIMESTAMP,20 + Math.max(1,scale),scale,Timestamp.class,null);
    }

    public static BulkColumn nvarchar(String name, int units) {
        if (units < 1 || units > 4000) throw new IllegalArgumentException("Invalid nvarchar length");
        return new BulkColumn(name,Types.NVARCHAR,units,0,String.class,null);
    }

    public static BulkColumn nvarcharMax(String name) {
        return new BulkColumn(name,Types.NVARCHAR,Integer.MAX_VALUE / 2,0,String.class,null);
    }

    /** Inherit the writer's validation charset (UTF-8 by default). */
    public static BulkColumn varchar(String name, int bytes) {
        return varcharColumn(name,bytes,null);
    }

    /** Supply the encoding of the target collation. Prefer nvarchar for arbitrary Unicode. */
    public static BulkColumn varchar(String name, int bytes, Charset encoding) {
        return varcharColumn(name,bytes,Objects.requireNonNull(encoding,"charset"));
    }

    private static BulkColumn varcharColumn(String name, int bytes, Charset encoding) {
        if (bytes < 1 || bytes > 8000) throw new IllegalArgumentException("Invalid varchar length");
        return new BulkColumn(name,Types.VARCHAR,bytes,0,String.class,encoding);
    }

    public static BulkColumn varcharMax(String name) {
        return new BulkColumn(name,Types.VARCHAR,Integer.MAX_VALUE,0,String.class,null);
    }

    public static BulkColumn varcharMax(String name, Charset encoding) {
        return new BulkColumn(name,Types.VARCHAR,Integer.MAX_VALUE,0,String.class,Objects.requireNonNull(encoding,"charset"));
    }

    public static BulkColumn varbinary(String name, int bytes) {
        if (bytes < 1 || bytes > 8000) throw new IllegalArgumentException("Invalid varbinary length");
        return new BulkColumn(name,Types.VARBINARY,bytes,0,byte[].class,null);
    }

    public static BulkColumn varbinaryMax(String name) {
        return new BulkColumn(name,Types.VARBINARY,Integer.MAX_VALUE,0,byte[].class,null);
    }

    static final class TextBuffer {
        private final CharsetEncoder encoder;
        private final int limit;
        private final CharBuffer chars;
        private final ByteBuffer bytes;

        TextBuffer(Charset charset, int limit) {
            encoder = charset.newEncoder();
            this.limit = limit;
            int capacity = Math.min(limit,8192);
            chars = CharBuffer.allocate(capacity);
            bytes = ByteBuffer.allocate(Math.max(32,capacity));
        }

        boolean fits(String text) throws CharacterCodingException {
            // Reuse the fast array-backed buffer for short values. Wrap large strings
            // without copying so a surrogate pair can straddle output chunks.
            CharBuffer input;
            if (text.length() <= chars.capacity()) {
                chars.clear();
                chars.put(text).flip();
                input = chars;
            } else {
                input = CharBuffer.wrap(text);
            }
            encoder.reset();
            long total = 0;
            boolean flushing = false;
            while (true) {
                bytes.clear();
                CoderResult result = flushing ? encoder.flush(bytes) : encoder.encode(input,bytes,true);
                if (result.isError()) result.throwException();
                total += bytes.position();
                if (total > limit) return false;
                if (result.isUnderflow()) {
                    if (flushing) return true;
                    flushing = true;
                } else if (bytes.position() == 0) {
                    throw new CharacterCodingException();
                }
            }
        }
    }

    void validate(Object value, long row, TextBuffer buffer) {
        if (!valueClass.isInstance(value))
            throw invalid(row,"expected " + valueClass.getSimpleName());
        switch (type) {
            case Types.TINYINT:
                if (!isTinyint((Short)value)) throw invalid(row,"tinyint outside 0–255");
                break;
            case Types.NVARCHAR:
                if (((String)value).length() > precision) throw invalid(row,"too many UTF-16 units");
                break;
            case Types.VARCHAR:
                try {
                    if (!buffer.fits((String)value))
                        throw invalid(row,"too many bytes");
                } catch (CharacterCodingException e) {
                    throw new IllegalArgumentException("Output row " + row + ", column " + name + ": unencodable text",e);
                }
                break;
            case Types.VARBINARY:
                if (((byte[])value).length > precision) throw invalid(row,"too many bytes");
                break;
            case Types.DECIMAL:
                BigDecimal number = (BigDecimal)value;
                if (number.scale() > scale || (number.signum() != 0 &&
                        (long)number.precision() - number.scale() > precision - scale))
                    throw invalid(row,"decimal precision or scale exceeded");
                break;
            case Types.TIMESTAMP:
                if (legacyDatetime) {
                    LocalDateTime time = ((Timestamp)value).toLocalDateTime();
                    if (time.isBefore(DATETIME_MIN) || time.isAfter(DATETIME_LAST_INPUT))
                        throw invalid(row,"datetime outside SQL Server range");
                } else if (((Timestamp)value).getNanos() % NANO_UNITS[scale] != 0)
                    throw invalid(row,"datetime2 scale exceeded");
                break;
            default:
                break;
        }
    }

    private IllegalArgumentException invalid(long row, String reason) {
        return new IllegalArgumentException("Output row " + row + ", column " + name + ": " + reason);
    }
}
