package org.julclang.state.processor.gen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The record constructors an Aiken module declares, with their fields in declaration order: {@code pub type X { a: T, ... }}
 * (a record) and each {@code C { a: T, ... }} of a {@code pub type X { C { ... } D }} (an enum). It reads the dsl's
 * {@code types.ak} (ADR-0026 D3a) so that the binding's {@code fields} can be compared with what the module really
 * declares, field by field and in order (review V2 on #238: a swapped declaration passed every other static check, and
 * a read state is in no blueprint for the wire check to see). Comments and doc comments are skipped; a type's body is
 * matched by braces, generics by angle brackets.
 */
public final class AikenDeclarations {

    private AikenDeclarations() {
    }

    /** A declared field: its Aiken name and its type, written without spaces. */
    public record Decl(String name, String type) {
        @Override
        public String toString() {
            return name + ": " + type;
        }
    }

    /** Every record constructor of {@code source}: the record's name (or the enum constructor's) to its fields. */
    public static Map<String, List<Decl>> parse(String source) {
        String s = stripComments(source);
        var out = new LinkedHashMap<String, List<Decl>>();
        int at = 0;
        while (true) {
            int k = s.indexOf("pub type ", at);
            if (k < 0) break;
            int open = s.indexOf('{', k);
            if (open < 0) break;
            String head = s.substring(k + "pub type ".length(), open).trim();
            if (head.contains("=")) {   // an alias: pub type A = B
                at = k + "pub type ".length();
                continue;
            }
            int close = match(s, open);
            String name = head.replaceAll("<.*", "").trim();
            String body = s.substring(open + 1, close).trim();
            if (!body.isEmpty() && Character.isLowerCase(body.charAt(0))) {
                out.put(name, fields(body));
            } else {
                constructors(body, out);
            }
            at = close + 1;
        }
        return out;
    }

    private static void constructors(String body, Map<String, List<Decl>> out) {
        int i = 0;
        while (i < body.length()) {
            while (i < body.length() && !Character.isLetter(body.charAt(i))) i++;
            int start = i;
            while (i < body.length() && (Character.isLetterOrDigit(body.charAt(i)) || body.charAt(i) == '_')) i++;
            if (start == i) break;
            String ctor = body.substring(start, i);
            int j = i;
            while (j < body.length() && Character.isWhitespace(body.charAt(j))) j++;
            if (j < body.length() && body.charAt(j) == '{') {
                int close = match(body, j);
                out.put(ctor, fields(body.substring(j + 1, close)));
                i = close + 1;
            } else if (j < body.length() && body.charAt(j) == '(') {
                int depth = 0;
                for (i = j; i < body.length(); i++) {
                    if (body.charAt(i) == '(') depth++;
                    if (body.charAt(i) == ')' && --depth == 0) break;
                }
                i++;
            } else {
                out.put(ctor, List.of());
            }
        }
    }

    private static List<Decl> fields(String body) {
        var out = new ArrayList<Decl>();
        int depth = 0, start = 0;
        for (int i = 0; i <= body.length(); i++) {
            char ch = i < body.length() ? body.charAt(i) : ',';
            if (ch == '<' || ch == '(' || ch == '{') depth++;
            if (ch == '>' || ch == ')' || ch == '}') depth--;
            if (ch == ',' && depth == 0) {
                String f = body.substring(start, i).trim();
                start = i + 1;
                if (f.isEmpty()) continue;
                int colon = f.indexOf(':');
                if (colon < 0) throw new IllegalArgumentException("a field without a type: " + f);
                out.add(new Decl(f.substring(0, colon).trim(), f.substring(colon + 1).replaceAll("\\s+", "")));
            }
        }
        return out;
    }

    private static int match(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            if (s.charAt(i) == '{') depth++;
            if (s.charAt(i) == '}' && --depth == 0) return i;
        }
        throw new IllegalArgumentException("an unclosed brace");
    }

    private static String stripComments(String s) {
        var b = new StringBuilder();
        for (String line : s.split("\n", -1)) {
            int c = line.indexOf("//");
            b.append(c < 0 ? line : line.substring(0, c)).append('\n');
        }
        return b.toString();
    }
}
