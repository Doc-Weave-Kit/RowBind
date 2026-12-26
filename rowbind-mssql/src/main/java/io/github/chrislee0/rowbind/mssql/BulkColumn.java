package io.github.chrislee0.rowbind.mssql;

import io.github.chrislee0.rowbind.ProjectedColumn;
import java.math.BigDecimal;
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

/** Immutable metadata. Use the destination column name for ordinal-to-name mappings. */
public final class BulkColumn {
    private static final int[] NANO_UNITS = {1000000000,100000000,10000000,1000000,100000,10000,1000,100};
    final String name;
    final int type, precision, scale;
    private final Class<?> valueClass;
    final Charset charset;
    private final String header;

    private BulkColumn(String name, int type, int precision, int scale, Class<?> valueClass, Charset charset) {
        this(name,type,precision,scale,valueClass,charset,name);
    }

    private BulkColumn(String name, int type, int precision, int scale, Class<?> valueClass, Charset charset,
                       String header) {
        if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("Missing column name");
        this.header = header;
        this.name = name;
        this.type = type;
        this.precision = precision;
        this.scale = scale;
        this.valueClass = valueClass;
        this.charset = charset;
    }

    /** File input header. Defaults to the destination name. Ignored for user-produced arrays. */
    public BulkColumn from(String header) {
        if (header == null || header.isEmpty()) throw new IllegalArgumentException("Missing source header");
        return new BulkColumn(name,type,precision,scale,valueClass,charset,header);
    }

    ProjectedColumn projection() {
        switch (type) {
            case Types.DATE:
                ProjectedColumn.Decoder date = ProjectedColumn.decoder(LocalDate.class);
                return new ProjectedColumn(header,(text,excel,epoch) ->
                        Date.valueOf((LocalDate)date.decode(text,excel,epoch)));
            case Types.TIMESTAMP:
                ProjectedColumn.Decoder timestamp = ProjectedColumn.decoder(LocalDateTime.class);
                return new ProjectedColumn(header,(text,excel,epoch) ->
                        Timestamp.valueOf((LocalDateTime)timestamp.decode(text,excel,epoch)));
            case Types.VARBINARY:
                return new ProjectedColumn(header,(text,excel,epoch) -> Base64.getDecoder().decode(text));
            default:
                return new ProjectedColumn(header,valueClass);
        }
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

    /** Supply the encoding of the target collation. Prefer nvarchar for arbitrary Unicode. */
    public static BulkColumn varchar(String name, int bytes, Charset encoding) {
        if (bytes < 1 || bytes > 8000) throw new IllegalArgumentException("Invalid varchar length");
        return new BulkColumn(name,Types.VARCHAR,bytes,0,String.class,Objects.requireNonNull(encoding));
    }

    public static BulkColumn varbinary(String name, int bytes) {
        if (bytes < 1 || bytes > 8000) throw new IllegalArgumentException("Invalid varbinary length");
        return new BulkColumn(name,Types.VARBINARY,bytes,0,byte[].class,null);
    }

    static final class TextBuffer {
        private final CharsetEncoder encoder;
        private final CharBuffer chars;
        private final ByteBuffer bytes;

        TextBuffer(BulkColumn column) {
            encoder = column.charset.newEncoder();
            chars = CharBuffer.allocate(column.precision);
            bytes = ByteBuffer.allocate(column.precision);
        }

        boolean fits(String text) throws CharacterCodingException {
            if (text.length() > chars.capacity()) return false;
            chars.clear();
            chars.put(text).flip();
            bytes.clear();
            CoderResult result = encoder.reset().encode(chars,bytes,true);
            if (result.isUnderflow()) result = encoder.flush(bytes);
            if (result.isError()) result.throwException();
            return !result.isOverflow();
        }
    }

    void validate(Object value, long row, TextBuffer buffer) {
        if (!valueClass.isInstance(value))
            throw invalid(row,"expected " + valueClass.getSimpleName());
        switch (type) {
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
                if (((Timestamp)value).getNanos() % NANO_UNITS[scale] != 0)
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
