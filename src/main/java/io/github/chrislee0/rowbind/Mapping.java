package io.github.chrislee0.rowbind;
import io.github.chrislee0.rowbind.internal.binding.Values;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Set;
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
        final boolean prefix, explicit;
        final String[] aliases;
        final DateTimeFormatter format;
        final Function<String, String> converter;

        Rule(Duplicate policy, boolean prefix, String[] aliases, DateTimeFormatter format,
             Function<String, String> converter) {
            this(policy, prefix, aliases, format, converter, false);
        }

        Rule(Duplicate policy, boolean prefix, String[] aliases, DateTimeFormatter format,
             Function<String, String> converter, boolean explicit) {
            this.explicit = explicit;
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
    private boolean automatic = true;
    private final Set<String> ignored = new HashSet<>();
    private boolean caseSensitive;
    private boolean ignoreWhitespace;
    private ZoneId zone = ZoneId.systemDefault();
    void timeZone(ZoneId zone) { this.zone = zone; lastPlan = null; }

    private boolean prefix;
    private Duplicate duplicates = Duplicate.ERROR;
    private BiFunction<String, String, String> globalConverter;

    @SuppressWarnings("unchecked")
    Mapping(Class<T> type, boolean raw) {
        if (raw) { model = null; return; }
        model = (Model<T>) MODELS.get(type);
    }

    Mapping(Mapping<T> source) {
        model = source.model;
        rules.putAll(source.rules);
        automatic = source.automatic;
        ignored.addAll(source.ignored);
        zone = source.zone;
        caseSensitive = source.caseSensitive;
        ignoreWhitespace = source.ignoreWhitespace;
        prefix = source.prefix;
        duplicates = source.duplicates;
        globalConverter = source.globalConverter;
        unicode = source.unicode;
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

    void autoMapping(boolean enabled) {
        if (model == null) throw new IllegalStateException("autoMapping requires DTO binding");
        automatic = enabled;
        lastPlan = null;
    }

    void ignore(String[] fields) {
        if (model == null) throw new IllegalStateException("ignore requires DTO binding");
        if (fields == null) throw new IllegalArgumentException("Missing field names");
        for (String field : fields) {
            if (!model.fields.containsKey(field)) throw new IllegalArgumentException("Unknown writable field: " + field);
        }
        ignored.addAll(Arrays.asList(fields));
        lastPlan = null;
    }

    void add(String field, Duplicate policy, boolean startsWith, String[] aliases,
             DateTimeFormatter format, Function<String, String> converter, boolean explicit) {
        if (model == null) throw new IllegalStateException("Cannot map raw rows");
        if (!model.fields.containsKey(field)) throw new IllegalArgumentException("Unknown writable field: " + field);
        if (aliases.length == 0 && (format != null || converter != null)) aliases = new String[]{field};
        if (aliases.length == 0) throw new IllegalArgumentException("Missing aliases for " + field);
        for (String alias : aliases) {
            if (alias == null || alias.isEmpty()) throw new IllegalArgumentException("Empty alias for " + field);
        }
        rules.put(field, new Rule(policy, startsWith, aliases, format, converter, explicit));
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

    interface Compiler<R> {
        Plan<R> compile(List<String> header);
    }

    private List<String> normalized(List<String> header) {
        List<String> names = new ArrayList<>(header.size());
        for (String name : header) names.add(normalize(name));
        return names;
    }

    Plan<T> compile(List<String> header) {
        if (lastPlan != null && header.equals(lastHeader)) return lastPlan;
        List<String> names = normalized(header);
        List<Column> columns = new ArrayList<>();
        // Slot zero means ignored. Sparse rows never allocate placeholders for column gaps.
        int[] slots = new int[header.size()];
        int width = 1;
        for (Field field : model.fields.values()) {
            String key = field.getName();
            if (ignored.contains(key)) continue;
            Rule rule = rules.get(key);
            if (!automatic && (rule == null || !rule.explicit)) continue;
            if (rule == null) rule = new Rule(null, false, new String[]{key}, null, null);
            int index = find(names, rule);
            if (index >= 0) {
                if (slots[index] == 0) slots[index] = width++;
                columns.add(new Column(field, index, slots[index], rule.format, converterFor(rule, header.get(index)),zone));
            } else if (rules.containsKey(key)) {
                throw new IllegalArgumentException("No header for " + key + " among " + Arrays.toString(rule.aliases));
            }
        }
        if (columns.isEmpty()) throw new IllegalArgumentException("No matching writable fields");
        lastHeader = new ArrayList<>(header);
        lastPlan = new BeanPlan<>(model.constructor, columns, slots, width,zone);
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
        final byte nativeTarget;
        final int integralKind;
        final boolean primitiveDouble, primitiveBoolean;
        final byte mode;

        Column(Field field, int index, int slot, DateTimeFormatter format, Function<String, String> converter, ZoneId zone) {
            this.field = field;
            this.index = index;
            this.slot = slot;
            this.converter = converter;
            field.setAccessible(true);
            decoder = FixedDates.decoder(field.getType(),format,zone,converter != null);
            Class<?> type = field.getType();
            nativeTarget = RowBuffer.target(type);
            primitiveDouble = type==double.class;
            primitiveBoolean = type==boolean.class;
            mode = converter != null || format != null ? RowBuffer.TEXT : RowBuffer.mode(type);
            integralKind = converter != null || format != null ? 0
                    : type == long.class ? 1 : type == Long.class ? 2
                    : type == int.class ? 3 : type == Integer.class ? 4
                    : type == short.class ? 5 : type == Short.class ? 6
                    : type == byte.class ? 7 : type == Byte.class ? 8 : 0;
        }

        // Out-of-range values take the existing decoder/error path.
        boolean assignIntegral(Object target, long value) throws IllegalAccessException {
            switch (integralKind) {
                case 1: field.setLong(target, value); return true;
                case 2: field.set(target, Long.valueOf(value)); return true;
                case 3: case 4:
                    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) return false;
                    if (integralKind == 3) field.setInt(target, (int)value);
                    else field.set(target, Integer.valueOf((int)value));
                    return true;
                case 5: case 6:
                    if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) return false;
                    if (integralKind == 5) field.setShort(target, (short)value);
                    else field.set(target, Short.valueOf((short)value));
                    return true;
                case 7: case 8:
                    if (value < Byte.MIN_VALUE || value > Byte.MAX_VALUE) return false;
                    if (integralKind == 7) field.setByte(target, (byte)value);
                    else field.set(target, Byte.valueOf((byte)value));
                    return true;
                default: return false;
            }
        }
    }

    abstract static class Plan<T> {
        private final int[] slots;
        final ZoneId zone;
        private final byte[] modes;
        boolean sharedDates;

        void require(int slot, byte mode) {
            // Any mixed representation, custom converter or lexical consumer requires text.
            if (mode == RowBuffer.SERIAL && modes[slot] == mode) sharedDates = true;
            modes[slot] = modes[slot] == 0 || modes[slot] == mode ? mode : RowBuffer.TEXT;
        }

        Plan(int[] slots, int width, ZoneId zone) {
            this.slots = slots;
            this.zone = zone;
            modes = new byte[width];
        }

        int slot(int index) {
            return index < slots.length ? slots[index] : 0;
        }

        int width() {
            return modes.length;
        }

        byte mode(int slot) { return modes[slot]; }

        abstract T bind(long row, RowBuffer buffer, boolean excel, boolean date1904, RowScan<?> scan);
    }

    Plan<Object[]> project(List<String> header, ProjectedColumn[] fields, boolean owned) {
        List<String> names = normalized(header);
        int[] slots = new int[header.size()];
        int[] indices = new int[fields.length];
        int width = 1;
        boolean hasSource = false;
        for (int i = 0; i < fields.length; i++) {
            String name = fields[i].header;
            if (fields[i].compute != null) { indices[i] = -1; continue; }
            hasSource = true;
            int index = find(names,new Rule(null,false,fields[i].aliases,null,null));
            if (index < 0) {
                if (!fields[i].optional) throw new IllegalArgumentException("No header for " + name);
                indices[i] = -1;
                continue;
            }
            if (slots[index] == 0) slots[index] = width++;
            indices[i] = index;
        }
        if (hasSource && width == 1) throw new IllegalArgumentException("No matching source headers");
        return new ArrayPlan(slots,width,indices,fields,header,globalConverter,zone,owned);
    }

    private static final class ArrayPlan extends Plan<Object[]> {
        private final Object[] reusable;
        private final int[] indices, inputs;
        private final ProjectedColumn[] fields;
        private final Function<String,String>[] converters;
        private final byte[] nativeTargets;
        private final ProjectedColumn.Decoder[] decoders;
        private final int[] computed;
        private final boolean sparse;

        @SuppressWarnings("unchecked")

        ArrayPlan(int[] slots, int width, int[] indices, ProjectedColumn[] fields, List<String> header,
                  BiFunction<String,String,String> converter,ZoneId zone,boolean owned) {
            super(slots,width,zone);
            this.indices = indices;
            this.fields = fields;
            converters = new Function[fields.length];
            decoders = new ProjectedColumn.Decoder[fields.length];
            nativeTargets = new byte[fields.length];
            int[] virtual = new int[fields.length];
            int size = 0;
            boolean direct = width >= 256 && width == fields.length+1;
            reusable = owned ? null : new Object[fields.length];
            inputs = new int[fields.length];
            for (int i = 0; i < fields.length; i++) {
                if (indices[i] < 0) {
                    if (fields[i].compute != null) virtual[size++] = i;
                    continue;
                }
                inputs[i] = slots[indices[i]];
                ProjectedColumn field = fields[i];
                if (field.normalize != null) direct = false;
                String actual = header.get(indices[i]);
                converters[i] = field.converter != null ? field.converter :
                        converter == null ? null : value -> converter.apply(value,actual);
                Class<?> type = fields[i].type;
                nativeTargets[i] = RowBuffer.target(type);
                decoders[i] = field.format != null || type == java.util.Date.class
                        ? FixedDates.decoder(type,field.format,zone,converters[i] != null)::decode : field.decoder;
                require(inputs[i],converters[i] == null && field.format == null ? RowBuffer.mode(type) : RowBuffer.TEXT);
            }
            computed = Arrays.copyOf(virtual,size);
            sparse = direct && size==0;
        }

        @Override Object[] bind(long row, RowBuffer buffer, boolean excel, boolean date1904,
                                RowScan<?> scan) {
            Object[] output = reusable == null ? new Object[fields.length] : reusable;
            int[] present = sparse ? buffer.sparseSlots() : null;
            if (present != null && reusable != null) Arrays.fill(output,null);
            for (int pos=0; pos<fields.length; pos++) {
                int i = present == null ? pos : present[pos]-1;
                if (i<0) break;
                if ((pos & 63) == 63) scan.checkpoint();
                int slot = inputs[i];
                output[i] = null;
                try {
                    if (slot == 0) {
                        // Normalize absent inputs before any computed column can read them.
                        if (fields[i].compute == null && fields[i].normalize != null)
                            output[i] = fields[i].normalize.apply(null);
                        continue;
                    }
                    String text = buffer.text[slot];
                    if (buffer.tag(slot) > RowBuffer.TEXT) {
                        output[i] = buffer.nativeValue(slot,nativeTargets[i],date1904,zone);
                    } else if (text != null) {
                        if (converters[i] != null) text = converters[i].apply(text);
                        if (text != null && !text.isEmpty()) output[i] = decoders[i].decode(text,excel,date1904);
                    }
                    if (output[i] != null && fields[i].finish != null) output[i] = fields[i].finish.apply(output[i]);
                    if (fields[i].normalize != null) output[i] = fields[i].normalize.apply(output[i]);
                } catch (RuntimeException failure) {
                    output[i] = null;
                    scan.error(row,indices[i],fields[i].header,slot == 0 ? -1 : slot,failure);
                    if (scan.policy == RowBind.ErrorPolicy.COLLECT || scan.policy == RowBind.ErrorPolicy.SKIP_ROW)
                        return null;
                }
            }
            for (int i : computed) {
                ProjectedColumn field = fields[i];
                try {
                    Object value = field.compute.apply(output);
                    output[i] = field.normalize == null ? value : field.normalize.apply(value);
                } catch (RuntimeException e) {
                    scan.error(row,-1,field.header,-1,e);
                    if (scan.policy == RowBind.ErrorPolicy.COLLECT || scan.policy == RowBind.ErrorPolicy.SKIP_ROW)
                        return null;
                }
            }
            return output;
        }
    }

    private static final class BeanPlan<T> extends Plan<T> {
        private final Constructor<T> constructor;
        private final Column[] columns;

        BeanPlan(Constructor<T> constructor, List<Column> columns, int[] slots, int width, ZoneId zone) {
            super(slots,width,zone);
            this.constructor = constructor;
            this.columns = columns.toArray(new Column[0]);
            for (Column column : this.columns) require(column.slot,column.mode);
        }

        T bind(long row, RowBuffer buffer, boolean excel, boolean date1904, RowScan<?> scan) {
            T result;
            try {
                result = constructor.newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException("Cannot create DTO at row " + row, e);
            }
            int[] present = columns.length+1 == width() ? buffer.sparseSlots() : null;
            for (int pos=0; pos<columns.length; pos++) {
                int index = present == null ? pos : present[pos]-1;
                if (index<0) break;
                Column column = columns[index];
                if ((pos & 63) == 63) scan.checkpoint();
                String value = buffer.text[column.slot];
                byte tag = buffer.tag(column.slot);
                if (tag == RowBuffer.EMPTY) continue;
                try {
                    if (tag == RowBuffer.INTEGER) {
                        long integer = buffer.bits(column.slot);
                        if (column.assignIntegral(result, integer)) continue;
                        value = Long.toString(integer);
                    }
                    else if (tag > RowBuffer.TEXT) {
                        if (tag == RowBuffer.REAL && column.primitiveDouble)
                            column.field.setDouble(result,Double.longBitsToDouble(buffer.bits(column.slot)));
                        else if (tag == RowBuffer.BOOL && column.primitiveBoolean)
                            column.field.setBoolean(result,buffer.bits(column.slot) != 0);
                        else column.field.set(result,buffer.nativeValue(column.slot,column.nativeTarget,date1904,zone));
                        continue;
                    }
                    if (column.converter != null) {
                        value = column.converter.apply(value);
                        if (value == null || value.isEmpty()) continue;
                    }
                    column.field.set(result, column.decoder.decode(value, excel, date1904));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                } catch (RuntimeException e) {
                    scan.error(row,column.index,column.field.getName(),column.slot,e);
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
