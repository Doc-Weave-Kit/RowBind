package io.github.chrislee0.rowbind.internal.binding;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Date;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;

public final class Values {
    public interface Decoder {
        Object decode(String value, boolean excel, boolean date1904);
    }

    private Values() {}

    public static Decoder decoder(Class<?> type, DateTimeFormatter format) {
        return decoder(type,format,ZoneId.systemDefault());
    }

    public static Decoder decoder(Class<?> type, DateTimeFormatter format, ZoneId zone) {
        if (type == Date.class) {
            Decoder local = decoder(LocalDateTime.class,format);
            return (v,x,d) -> Date.from(((LocalDateTime)local.decode(v,x,d)).atZone(zone).toInstant());
        }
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
        if (type == LocalDate.class) return (v, x, d) -> {
            String text = v.trim();
            if (text.length() == 10 && (!x || !serial(text))) return isoDay(text);
            return date(text,x,d).toLocalDate();
        };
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
        return s.indexOf(':') < 0 && (s.indexOf('-',1) < 0 ||
                (s.indexOf('E') >= 0 || s.indexOf('e') >= 0));
    }

    // Common fixed-width ISO forms. Keep JDK parsing for all other shapes.
    private static int digits(String text, int start, int end) {
        int result = 0;
        for (int i = start; i < end; i++) {
            int digit = text.charAt(i)-'0';
            if (digit < 0 || digit > 9) return -1;
            result = result*10 + digit;
        }
        return result;
    }

    private static LocalDate isoDay(String text) {
        if (text.charAt(4) == '-' && text.charAt(7) == '-') {
            int year = digits(text,0,4);
            if (year >= 0) return LocalDate.of(year,digits(text,5,7),digits(text,8,10));
        }
        return LocalDate.parse(text);
    }

    private static LocalDateTime isoTime(String text) {
        int n = text.length();
        if (n == 10) return isoDay(text).atStartOfDay();
        if ((n == 19 || (n >= 21 && n <= 29 && text.charAt(19) == '.'))
                && text.charAt(4) == '-' && text.charAt(7) == '-'
                && (text.charAt(10) == 'T' || text.charAt(10) == ' ')
                && text.charAt(13) == ':' && text.charAt(16) == ':') {
            int nanos = n == 19 ? 0 : digits(text,20,n);
            if (nanos >= 0) {
                if (n > 19) for (int i = n; i < 29; i++) nanos *= 10;
                return LocalDateTime.of(isoDay(text),LocalTime.of(digits(text,11,13),
                        digits(text,14,16),digits(text,17,19),nanos));
            }
        }
        return LocalDateTime.parse(text.replace(' ', 'T'));
    }

    private static final LocalDate EPOCH_1904 = LocalDate.of(1904,1,1);
    private static final LocalDate EARLY_1900 = LocalDate.of(1899,12,31);
    private static final LocalDate EPOCH_1900 = LocalDate.of(1899,12,30);
    private static final BigDecimal MILLIS_PER_DAY = BigDecimal.valueOf(86400000);

    private static LocalDateTime date(String s, boolean excel, boolean date1904) {
        if (!excel || !serial(s)) return isoTime(s);
        BigDecimal serial = new BigDecimal(s);
        long days = serial.setScale(0, RoundingMode.FLOOR).longValueExact();
        long millis = serial.subtract(BigDecimal.valueOf(days)).multiply(MILLIS_PER_DAY)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        return excelDate(days,millis,date1904);
    }

    /** For binary Excel inputs. Fall back to the original decimal at rounding boundaries. */
    public static LocalDateTime excelDate(double value, boolean date1904) {
        long days = (long)Math.floor(value);
        double millis = (value-days)*86400000d;
        double margin = Math.ulp(value)*86400000d*2 + 0.0000001d;
        if (Math.abs(millis - Math.floor(millis) - 0.5) <= margin || Math.abs(value) > 1e9)
            return date(Double.toString(value),true,date1904);
        return excelDate(days,Math.round(millis),date1904);
    }

    public static LocalDate excelDay(long days,boolean date1904) {
        if (!date1904 && days == 60) throw new IllegalArgumentException("Excel's fictitious 1900-02-29");
        LocalDate epoch = date1904 ? EPOCH_1904 : days < 60 ? EARLY_1900 : EPOCH_1900;
        return epoch.plusDays(days);
    }

    private static LocalDateTime excelDate(long days,long millis,boolean date1904) {
        LocalDate day = excelDay(days,date1904);
        if (millis == 86400000) return day.plusDays(1).atStartOfDay();
        return day.atTime(LocalTime.ofNanoOfDay(millis * 1000000));
    }
}
