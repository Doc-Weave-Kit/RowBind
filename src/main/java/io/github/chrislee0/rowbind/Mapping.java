package io.github.chrislee0.rowbind;
import io.github.chrislee0.rowbind.internal.binding.Values;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

import io.github.chrislee0.rowbind.RowBind.Duplicate;

final class Mapping<T> {
    // ClassValue follows the DTO's classloader lifetime, including application redeploys.
    private static final ClassValue<Model<?>> MODELS = new ClassValue<Model<?>>() {
        protected Model<?> computeValue(Class<?> type) {
            return new Model<>(type);
        }
    };

    private static final class Model<T> {
        final Constructor<T> constructor;
        final Map<String, Field> fields = new LinkedHashMap<>();

        Model(Class<T> type) {
            try {
                constructor = type.getDeclaredConstructor();
                constructor.setAccessible(true);
            } catch (NoSuchMethodException e) {
                throw new IllegalArgumentException(type.getName() + " needs a no-argument constructor", e);
            }
            for (Class<?> c = type; c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    int mods = f.getModifiers();
                    if (!Modifier.isStatic(mods) && !Modifier.isFinal(mods) && !f.isSynthetic()) {
                        fields.putIfAbsent(f.getName(), f);
                    }
                }
            }
        }
    }

    private static final class Rule {
        final Duplicate policy;
        final boolean prefix;
        final String[] aliases;
        final DateTimeFormatter format;
        final Function<String, String> converter;

        Rule(Duplicate policy, boolean prefix, String[] aliases, DateTimeFormatter format,
             Function<String, String> converter) {
            this.policy = policy;
            this.prefix = prefix;
            this.aliases = aliases.clone();
            this.format = format;
            this.converter = converter;
        }
    }

    private final Model<T> model;
    private final Map<String, Rule> rules = new LinkedHashMap<>();
    // Retain only the last layout. A workbook may have many unrelated worksheets.
    private List<String> lastHeader;
    private Plan<T> lastPlan;
    private boolean caseSensitive;
    private boolean ignoreWhitespace;
    private boolean prefix;
    private Duplicate duplicates = Duplicate.ERROR;
    private BiFunction<String, String, String> globalConverter;

    @SuppressWarnings("unchecked")
    Mapping(Class<T> type, boolean raw) {
        if (raw) { model = null; return; }
        model = (Model<T>) MODELS.get(type);
    }

    void caseSensitive(boolean enabled) {
        caseSensitive = enabled;
        lastPlan = null;
    }

    void ignoreWhitespace(boolean enabled) {
        ignoreWhitespace = enabled;
        lastPlan = null;
    }

    void prefix(boolean enabled) {
        prefix = enabled;
        lastPlan = null;
    }

    void duplicates(Duplicate policy) {
        duplicates = Objects.requireNonNull(policy);
        lastPlan = null;
    }

    void globalConverter(BiFunction<String, String, String> converter) {
        globalConverter = converter;
        lastPlan = null;
    }

    void add(String field, Duplicate policy, boolean startsWith, String[] aliases,
             DateTimeFormatter format, Function<String, String> converter) {
        if (model == null) throw new IllegalStateException("Cannot map raw rows");
        if (!model.fields.containsKey(field)) throw new IllegalArgumentException("Unknown writable field: " + field);
        if (aliases.length == 0 && (format != null || converter != null)) aliases = new String[]{field};
        if (aliases.length == 0) throw new IllegalArgumentException("Missing aliases for " + field);
        for (String alias : aliases) {
            if (alias == null || alias.isEmpty()) throw new IllegalArgumentException("Empty alias for " + field);
        }
        rules.put(field, new Rule(policy, startsWith, aliases, format, converter));
        lastPlan = null;
    }

    private java.text.Normalizer.Form unicode;
    void normalizeUnicode(java.text.Normalizer.Form form) { unicode = form; lastPlan = null; }
    private String normalize(String text) {
        if (unicode != null) text = java.text.Normalizer.normalize(text,unicode);
        if (ignoreWhitespace) {
            StringBuilder out = new StringBuilder(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) out.append(c);
            }
            text = out.toString();
        }
        return caseSensitive ? text : text.toLowerCase(Locale.ROOT);
    }

    Plan<T> compile(List<String> header) {
        if (lastPlan != null && header.equals(lastHeader)) return lastPlan;
        List<String> names = new ArrayList<>(header.size());
        for (String name : header) names.add(normalize(name));
        List<Column> columns = new ArrayList<>();
        // Slot zero means ignored. Sparse rows never allocate placeholders for column gaps.
        int[] slots = new int[header.size()];
        int width = 1;
        for (Field field : model.fields.values()) {
            String key = field.getName();
            Rule rule = rules.get(key);
            if (rule == null) rule = new Rule(null, false, new String[]{key}, null, null);
            int index = find(names, rule);
            if (index >= 0) {
                if (slots[index] == 0) slots[index] = width++;
                columns.add(new Column(field, index, slots[index], rule.format, converterFor(rule, header.get(index))));
            } else if (rules.containsKey(key)) {
                throw new IllegalArgumentException("No header for " + key + " among " + Arrays.toString(rule.aliases));
            }
        }
        if (columns.isEmpty()) throw new IllegalArgumentException("No matching writable fields");
        lastHeader = new ArrayList<>(header);
        lastPlan = new Plan<>(model.constructor, columns, slots, width);
        return lastPlan;
    }

    // Capture the actual header and the chosen converter once per layout.
    private Function<String, String> converterFor(Rule rule, String rawHeader) {
        if (rule.converter != null) return rule.converter;
        BiFunction<String, String, String> global = globalConverter;
        return global == null ? null : text -> global.apply(text, rawHeader);
    }

    private int find(List<String> names, Rule rule) {
        Duplicate policy = rule.policy == null ? duplicates : rule.policy;
        for (String alias : rule.aliases) {
            String target = normalize(alias);
            if (target.isEmpty()) throw new IllegalArgumentException("Empty normalized alias");
            int found = -1;
            for (int i = 0; i < names.size(); i++) {
                String name = names.get(i);
                if ((prefix || rule.prefix) ? name.startsWith(target) : name.equals(target)) {
                    if (policy == Duplicate.FIRST) return i;
                    if (found >= 0 && policy == Duplicate.ERROR) {
                        throw new IllegalArgumentException("Ambiguous header '" + alias + "' at columns "
                                + (found + 1) + " and " + (i + 1));
                    }
                    found = i;
                }
            }
            if (found >= 0) return found;
        }
        return -1;
    }

    private static final class Column {
        final Field field;
        final int index;
        final int slot;
        final Values.Decoder decoder;
        final Function<String, String> converter;

        Column(Field field, int index, int slot, DateTimeFormatter format, Function<String, String> converter) {
            this.field = field;
            this.index = index;
            this.slot = slot;
            this.converter = converter;
            field.setAccessible(true);
            decoder = Values.decoder(field.getType(), format);
        }
    }

    static final class Plan<T> {
        private final Constructor<T> constructor;
        private final Column[] columns;
        private final int[] slots;
        private final int width;

        Plan(Constructor<T> constructor, List<Column> columns, int[] slots, int width) {
            this.slots = slots;
            this.width = width;
            this.constructor = constructor;
            this.columns = columns.toArray(new Column[0]);
        }

        int slot(int index) {
            return index < slots.length ? slots[index] : 0;
        }

        int width() {
            return width;
        }

        T bind(long row, String[] values, boolean excel, boolean date1904, RowScan<?> scan) {
            T result;
            try {
                result = constructor.newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException("Cannot create DTO at row " + row, e);
            }
            int index = 0;
            for (Column column : columns) {
                if ((++index & 63) == 0) scan.checkpoint();
                String value = values[column.slot];
                if (value == null) continue;
                try {
                    if (column.converter != null) {
                        value = column.converter.apply(value);
                        if (value == null || value.isEmpty()) continue;
                    }
                    column.field.set(result, column.decoder.decode(value, excel, date1904));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                } catch (RuntimeException e) {
                    scan.error(row,column.index,column.field.getName(),values[column.slot],e);
                    switch (scan.policy) {
                        case COLLECT: case SKIP_ROW: return null;
                        case USE_NULL:
                            if (column.field.getType().isPrimitive())
                                throw new IllegalArgumentException("Cannot set primitive to null",e);
                            try { column.field.set(result,null); }
                            catch (IllegalAccessException failure) { throw new IllegalStateException(failure); }
                            break;
                        case USE_DEFAULT: break;
                        default: throw e;
                    }
                }
            }
            return result;
        }
    }
}
