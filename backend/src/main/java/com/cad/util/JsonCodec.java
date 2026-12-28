package com.cad.util;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.*;

/**
 * Compact zero-dependency JSON parser and serializer for the Java 21 CAD server.
 * Supports Maps, Lists, arrays, records, POJO public fields, primitives, and escapes.
 */
public final class JsonCodec {
    private JsonCodec() {}

    public static String stringify(Object obj) {
        StringBuilder sb = new StringBuilder(256);
        writeValue(sb, obj);
        return sb.toString();
    }

    private static void writeValue(StringBuilder sb, Object obj) {
        if (obj == null) {
            sb.append("null");
            return;
        }
        if (obj instanceof String s) {
            writeString(sb, s);
            return;
        }
        if (obj instanceof Boolean b) {
            sb.append(b ? "true" : "false");
            return;
        }
        if (obj instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) sb.append("0");
            else sb.append(d);
            return;
        }
        if (obj instanceof Float f) {
            if (f.isNaN() || f.isInfinite()) sb.append("0");
            else sb.append(f);
            return;
        }
        if (obj instanceof Number n) {
            sb.append(n);
            return;
        }
        if (obj instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeValue(sb, e.getValue());
            }
            sb.append('}');
            return;
        }
        if (obj instanceof Collection<?> col) {
            sb.append('[');
            boolean first = true;
            for (Object item : col) {
                if (!first) sb.append(',');
                first = false;
                writeValue(sb, item);
            }
            sb.append(']');
            return;
        }
        Class<?> cls = obj.getClass();
        if (cls.isArray()) {
            sb.append('[');
            int len = Array.getLength(obj);
            for (int i = 0; i < len; i++) {
                if (i > 0) sb.append(',');
                writeValue(sb, Array.get(obj, i));
            }
            sb.append(']');
            return;
        }
        if (cls.isEnum()) {
            writeString(sb, ((Enum<?>) obj).name());
            return;
        }
        if (cls.isRecord()) {
            sb.append('{');
            var comps = cls.getRecordComponents();
            for (int i = 0; i < comps.length; i++) {
                if (i > 0) sb.append(',');
                writeString(sb, comps[i].getName());
                sb.append(':');
                try {
                    writeValue(sb, comps[i].getAccessor().invoke(obj));
                } catch (Exception e) {
                    sb.append("null");
                }
            }
            sb.append('}');
            return;
        }
        // POJO public fields
        sb.append('{');
        boolean first = true;
        for (Field f : cls.getFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (!first) sb.append(',');
            first = false;
            writeString(sb, f.getName());
            sb.append(':');
            try {
                writeValue(sb, f.get(obj));
            } catch (Exception e) {
                sb.append("null");
            }
        }
        sb.append('}');
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    public static Object parse(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<String, Object>();
        return new Parser(json).parseValue();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        Object v = parse(json);
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return new LinkedHashMap<>();
    }

    private static final class Parser {
        private final String s;
        private int i = 0;

        Parser(String s) { this.s = s; }

        void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }

        Object parseValue() {
            skipWs();
            if (i >= s.length()) return null;
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> expect("true", Boolean.TRUE);
                case 'f' -> expect("false", Boolean.FALSE);
                case 'n' -> expect("null", null);
                default -> parseNumber();
            };
        }

        Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            i++; // '{'
            skipWs();
            if (i < s.length() && s.charAt(i) == '}') { i++; return map; }
            while (i < s.length()) {
                skipWs();
                String key = parseString();
                skipWs();
                if (i < s.length() && s.charAt(i) == ':') i++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (i >= s.length()) break;
                char next = s.charAt(i++);
                if (next == '}') break;
                if (next != ',') throw new IllegalArgumentException("Expected ',' or '}' at pos " + (i - 1));
            }
            return map;
        }

        List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            i++; // '['
            skipWs();
            if (i < s.length() && s.charAt(i) == ']') { i++; return list; }
            while (i < s.length()) {
                list.add(parseValue());
                skipWs();
                if (i >= s.length()) break;
                char next = s.charAt(i++);
                if (next == ']') break;
                if (next != ',') throw new IllegalArgumentException("Expected ',' or ']' at pos " + (i - 1));
            }
            return list;
        }

        String parseString() {
            skipWs();
            if (i >= s.length() || s.charAt(i) != '"') {
                throw new IllegalArgumentException("Expected '\"' at pos " + i);
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) break;
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            String hex = s.substring(i, Math.min(i + 4, s.length()));
                            sb.append((char) Integer.parseInt(hex, 16));
                            i += 4;
                        }
                        default -> sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        Object expect(String token, Object value) {
            if (s.startsWith(token, i)) {
                i += token.length();
                return value;
            }
            throw new IllegalArgumentException("Expected " + token + " at pos " + i);
        }

        Number parseNumber() {
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            boolean isFloat = false;
            if (i < s.length() && s.charAt(i) == '.') {
                isFloat = true;
                i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                isFloat = true;
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            }
            String num = s.substring(start, i);
            if (num.isEmpty()) throw new IllegalArgumentException("Invalid number at pos " + start);
            if (isFloat) return Double.parseDouble(num);
            long l = Long.parseLong(num);
            if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) return (int) l;
            return l;
        }
    }
}
