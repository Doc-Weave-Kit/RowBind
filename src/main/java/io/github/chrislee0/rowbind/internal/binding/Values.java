package io.github.chrislee0.rowbind.internal.binding;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;

public final class Values {
    public interface Decoder {
        Object decode(String value, boolean excel, boolean date1904);
    }

    private Values() {}

    public static Decoder decoder(Class<?> type, DateTimeFormatter format) {
        if (format != null) return formatted(type, format);
        if (type == String.class || type == Object.class) return (v, x, d) -> v;
        if (type == int.class || type == Integer.class) return (v, x, d) -> integer(v);
        if (type == long.class || type == Long.class) return (v, x, d) -> longValue(v);
        if (type == short.class || type == Short.class) return (v, x, d) -> new BigDecimal(v.trim()).shortValueExact();
        if (type == byte.class || type == Byte.class) return (v, x, d) -> new BigDecimal(v.trim()).byteValueExact();
        if (type == double.class || type == Double.class) return (v, x, d) -> Double.valueOf(v);
        if (type == float.class || type == Float.class) return (v, x, d) -> Float.valueOf(v);
        if (type == BigDecimal.class) return (v, x, d) -> new BigDecimal(v.trim());
        if (type == BigInteger.class) return (v, x, d) -> new BigDecimal(v.trim()).toBigIntegerExact();
        if (type == boolean.class || type == Boolean.class) return (v, x, d) -> bool(v.trim());
        if (type == LocalDate.class) return (v, x, d) -> date(v.trim(), x, d).toLocalDate();
        if (type == LocalDateTime.class) return (v, x, d) -> date(v.trim(), x, d);
        if (type == LocalTime.class) return (v, x, d) -> x && serial(v.trim())
                ? date(v.trim(), true, d).toLocalTime() : LocalTime.parse(v.trim());
        if (type.isEnum()) return (v, x, d) -> enumValue(type, v.trim());
        throw new IllegalArgumentException("Unsupported mapped field type: " + type.getName());
    }

    private static Decoder formatted(Class<?> type, DateTimeFormatter format) {
        if (type == LocalDate.class) return (v, x, d) -> LocalDate.parse(v.trim(), format);
        if (type == LocalTime.class) return (v, x, d) -> LocalTime.parse(v.trim(), format);
        if (type == LocalDateTime.class) {
            return (v, x, d) -> {
                TemporalAccessor parsed = format.parse(v.trim());
                return parsed.isSupported(ChronoField.HOUR_OF_DAY)
                        ? LocalDateTime.from(parsed) : LocalDate.from(parsed).atStartOfDay();
            };
        }
        throw new IllegalArgumentException("Date format cannot be used with " + type.getName());
    }

    private static boolean decimal(String s) {
        return s.indexOf('.') >= 0 || s.indexOf('E') >= 0 || s.indexOf('e') >= 0;
    }

    private static int integer(String s) {
        s = s.trim();
        return decimal(s) ? new BigDecimal(s).intValueExact() : Integer.parseInt(s);
    }

    private static long longValue(String s) {
        s = s.trim();
        return decimal(s) ? new BigDecimal(s).longValueExact() : Long.parseLong(s);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object enumValue(Class<?> type, String value) {
        return Enum.valueOf((Class) type, value);
    }

    private static boolean bool(String s) {
        if ("1".equals(s) || "true".equalsIgnoreCase(s)) return true;
        if ("0".equals(s) || "false".equalsIgnoreCase(s)) return false;
        throw new IllegalArgumentException("Expected true, false, 1 or 0");
    }

    private static boolean serial(String s) {
        return s.indexOf('-') < 0 && s.indexOf(':') < 0;
    }

    private static LocalDateTime date(String s, boolean excel, boolean date1904) {
        if (!excel || !serial(s)) {
            return s.length() == 10 ? LocalDate.parse(s).atStartOfDay()
                    : LocalDateTime.parse(s.replace(' ', 'T'));
        }
        BigDecimal serial = new BigDecimal(s);
        long days = serial.setScale(0, RoundingMode.FLOOR).longValueExact();
        if (!date1904 && days == 60) throw new IllegalArgumentException("Excel's fictitious 1900-02-29");
        LocalDate epoch = date1904 ? LocalDate.of(1904, 1, 1)
                : LocalDate.of(1899, 12, days < 60 ? 31 : 30);
        long millis = serial.subtract(BigDecimal.valueOf(days)).multiply(BigDecimal.valueOf(86400000))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        return epoch.plusDays(days).atStartOfDay().plusNanos(millis * 1000000);
    }
}
