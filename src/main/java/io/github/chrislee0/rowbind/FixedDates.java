package io.github.chrislee0.rowbind;

import io.github.chrislee0.rowbind.internal.binding.Values;
import java.time.*;
import java.time.format.*;
import java.time.temporal.ChronoField;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

/** Only our own exact formatter instances can select the specialized decoder. */
final class FixedDates {
    private static final Map<String,DateTimeFormatter> FORMATS = new HashMap<>();
    private static final Map<DateTimeFormatter,FixedDates> PLANS = new IdentityHashMap<>();
    static {
        for (String date : new String[]{"yyyyMMdd","dd/MM/yyyy","MM/dd/yyyy","dd-MM-yyyy","yyyy/MM/dd","yyyy-MM-dd"}) {
            for (String time : new String[]{""," HH:mm"," HH:mm:ss"," HH:mm:ss.SSS"}) {
                String pattern = date+time;
                DateTimeFormatter format = build(pattern);
                FORMATS.put(pattern,format);
                PLANS.put(format,new FixedDates(pattern));
            }
        }
    }

    private final String pattern;
    private final int year, month, day, hour, second, fraction;

    private FixedDates(String pattern) {
        this.pattern = pattern;
        year = pattern.indexOf('y');
        month = pattern.indexOf('M');
        day = pattern.indexOf('d');
        hour = pattern.indexOf('H');
        second = pattern.indexOf('s');
        fraction = pattern.indexOf('S');
    }

    private static DateTimeFormatter build(String pattern) {
        return new DateTimeFormatterBuilder().appendPattern(pattern)
                .parseDefaulting(ChronoField.ERA,1).toFormatter().withResolverStyle(ResolverStyle.STRICT);
    }

    static DateTimeFormatter format(String pattern) {
        DateTimeFormatter cached = FORMATS.get(pattern);
        return cached != null && cached.getLocale().equals(Locale.getDefault(Locale.Category.FORMAT))
                ? cached : build(pattern);
    }

    static Values.Decoder decoder(Class<?> type, DateTimeFormatter format, ZoneId zone, boolean converted) {
        Values.Decoder fallback = Values.decoder(type,format,zone);
        FixedDates plan = format == null || converted ? null : PLANS.get(format);
        if (plan == null || (type == LocalTime.class && plan.hour < 0)) return fallback;
        return (value,excel,epoch) -> {
            String text = value.trim();
            if (plan.matches(text)) {
                try { return plan.decode(text,type,zone); }
                catch (DateTimeException ignored) { /* retain the formatter diagnostic */ }
            }
            return fallback.decode(value,excel,epoch);
        };
    }

    private boolean matches(String text) {
        if (text.length() != pattern.length()) return false;
        for (int i=0;i<text.length();i++) {
            char c = text.charAt(i), expected = pattern.charAt(i);
            if (expected < 'A' ? c != expected : c < '0' || c > '9') return false;
        }
        return true;
    }

    private static int pair(String text,int i) {
        return (text.charAt(i)-'0')*10 + text.charAt(i+1)-'0';
    }

    private Object decode(String text,Class<?> type,ZoneId zone) {
        int y = pair(text,year)*100 + pair(text,year+2);
        if (y == 0) throw new DateTimeException("Expected positive year of era");
        LocalDate date = LocalDate.of(y,pair(text,month),pair(text,day));
        int ms = fraction < 0 ? 0 : pair(text,fraction)*10 + text.charAt(fraction+2)-'0';
        LocalTime time = hour < 0 ? LocalTime.MIDNIGHT : LocalTime.of(pair(text,hour),pair(text,hour+3),
                second < 0 ? 0 : pair(text,second),ms*1000000);
        if (type == LocalDate.class) return date;
        if (type == LocalTime.class) return time;
        LocalDateTime stamp = date.atTime(time);
        return type == Date.class ? Date.from(stamp.atZone(zone).toInstant()) : stamp;
    }
}
