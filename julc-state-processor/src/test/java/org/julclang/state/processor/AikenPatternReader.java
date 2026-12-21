package org.julclang.state.processor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reads Aiken binding positions by tokens for the structural checks (Codex C38/C39, r12): the names a pattern binds,
 * however it is written. A binding position is a comma-separated list of parameters, each a pattern with an optional type
 * annotation: a {@code let}/{@code expect} pattern (one parameter, or several before a backpassing {@code <-}), a
 * function's or lambda's parameters, an {@code if … is} pattern, a {@code when} clause's pattern.
 * <p>
 * Within a pattern a binder is a lower-case name that is not a discard ({@code _x}), a keyword ({@code as}), a module or
 * field path ({@code m.C}, {@code x.f}) or a record field's label ({@code Wrap { inner: x }}: {@code inner} is the label,
 * {@code x} the binder; {@code Wrap { x }} binds {@code x}). Everything after a parameter's top-level {@code :} is its type.
 * <p>
 * {@link #ifPatternEnd} finds where an {@code if … is} pattern ends: at the branch's brace, telling a record pattern's
 * brace ({@code Wrap { … }}, with an optional {@code as} alias, followed by {@code :} or the branch) from the branch's. {@link #whenClauses} reads every
 * {@code when} clause's whole pattern, forward from the clause's start to its {@code ->}, so a pattern broken over lines
 * ({@code Some(current)} then {@code as opt} on the next line) is read whole.
 */
final class AikenPatternReader {

    private AikenPatternReader() {
    }

    static final Set<String> KEYWORDS = Set.of("as", "is", "if", "else", "when", "let", "expect", "fn", "pub", "const", "trace",
            "fail", "todo", "and", "or", "via", "use", "type", "opaque", "test", "validator");

    /** A token: an identifier, a number, a string or bytes literal, or punctuation ({@code ..} {@code ->} {@code <-} as one). */
    record Tok(String text, int at) {
        boolean ident() {
            return Character.isLetter(text.charAt(0)) || text.charAt(0) == '_';
        }
    }

    static List<Tok> tokens(String s) {
        var out = new ArrayList<Tok>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && s.startsWith("//", i)) {
                while (i < s.length() && s.charAt(i) != '\n') i++;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                out.add(new Tok(s.substring(i, j), i));
                i = j;
            } else if (Character.isDigit(c)) {
                int j = i;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                out.add(new Tok(s.substring(i, j), i));
                i = j;
            } else if (c == '"' || (c == '#' && i + 1 < s.length() && s.charAt(i + 1) == '"')) {
                int j = s.indexOf('"', c == '#' ? i + 2 : i + 1);
                j = j < 0 ? s.length() : j + 1;
                out.add(new Tok(s.substring(i, j), i));
                i = j;
            } else if (s.startsWith("..", i) || s.startsWith("->", i) || s.startsWith("<-", i) || s.startsWith("|>", i)
                    || s.startsWith("==", i) || s.startsWith("!=", i) || s.startsWith("<=", i) || s.startsWith(">=", i)
                    || s.startsWith("&&", i) || s.startsWith("||", i)) {
                out.add(new Tok(s.substring(i, i + 2), i));
                i += 2;
            } else {
                out.add(new Tok(String.valueOf(c), i));
                i++;
            }
        }
        return out;
    }

    private static boolean opens(String t) {
        return t.equals("(") || t.equals("[") || t.equals("{");
    }

    private static boolean closes(String t) {
        return t.equals(")") || t.equals("]") || t.equals("}");
    }

    /** The names a binding position binds: its parameters split at top-level commas, each one's type annotation dropped. */
    static List<String> binders(String position) {
        var toks = tokens(position);
        var out = new ArrayList<String>();
        int depth = 0, start = 0;
        for (int i = 0; i <= toks.size(); i++) {
            String t = i < toks.size() ? toks.get(i).text() : ",";
            if (opens(t) || t.equals("<")) depth++;
            else if ((closes(t) || t.equals(">")) && depth > 0) depth--;
            else if (t.equals(",") && depth == 0) {
                out.addAll(parameter(toks.subList(start, i)));
                start = i + 1;
            }
        }
        return out;
    }

    /** One parameter: its pattern, up to a top-level {@code :} (the type annotation). */
    private static List<String> parameter(List<Tok> toks) {
        int depth = 0, end = toks.size();
        for (int i = 0; i < toks.size(); i++) {
            String t = toks.get(i).text();
            if (opens(t)) depth++;
            else if (closes(t) && depth > 0) depth--;
            else if (t.equals(":") && depth == 0) {
                end = i;
                break;
            }
        }
        return pattern(toks.subList(0, end));
    }

    /** The binders of a pattern's tokens (no type annotation at its top level). */
    static List<String> pattern(List<Tok> toks) {
        var out = new ArrayList<String>();
        var stack = new ArrayList<Boolean>();   // per open bracket: whether it is a record pattern's brace
        for (int i = 0; i < toks.size(); i++) {
            Tok tok = toks.get(i);
            String t = tok.text();
            String prev = i > 0 ? toks.get(i - 1).text() : "", next = i + 1 < toks.size() ? toks.get(i + 1).text() : "";
            if (opens(t)) {
                stack.add(t.equals("{") && i > 0 && toks.get(i - 1).ident() && Character.isUpperCase(prev.charAt(0)));
                continue;
            }
            if (closes(t)) {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
                continue;
            }
            if (!tok.ident() || !Character.isLowerCase(t.charAt(0)) || KEYWORDS.contains(t)) continue;
            if (prev.equals(".") || next.equals(".")) continue;                      // a module or field path
            boolean record = !stack.isEmpty() && stack.get(stack.size() - 1);
            if (record && next.equals(":")) continue;                                // a record field's label
            out.add(t);
        }
        return out;
    }

    /**
     * Where the pattern of an {@code if … is} starting at {@code from} (just after {@code is}) ends: the index of the
     * branch's opening brace, or -1. A constructor followed by a brace opens a record pattern when its closing brace,
     * with an optional alias ({@code as name}) after it, is followed by the type annotation's {@code :} or by another
     * brace (the branch); otherwise that brace is the branch's.
     * After a top-level {@code :}, the first top-level brace is the branch's.
     */
    static int ifPatternEnd(String code, int from) {
        var toks = tokens(code.substring(from));
        int depth = 0;
        boolean type = false;
        for (int i = 0; i < toks.size(); i++) {
            String t = toks.get(i).text();
            if (t.equals("{") && depth == 0) {
                boolean afterCtor = !type && i > 0 && toks.get(i - 1).ident() && Character.isUpperCase(toks.get(i - 1).text().charAt(0));
                if (afterCtor) {
                    // The whole record pattern, then an optional alias (`as name`; Codex C47, #238 final pass), then the
                    // type annotation's `:` or the branch's brace.
                    int close = matching(toks, i), next = close + 1;
                    if (close >= 0 && next + 1 < toks.size() && toks.get(next).text().equals("as") && toks.get(next + 1).ident()) next += 2;
                    String after = close >= 0 && next < toks.size() ? toks.get(next).text() : "";
                    if (after.equals(":") || after.equals("{")) {
                        i = next - 1;
                        continue;
                    }
                }
                return from + toks.get(i).at();
            }
            if (opens(t)) depth++;
            else if (closes(t)) {
                if (depth == 0) return -1;
                depth--;
            } else if (t.equals(":") && depth == 0) type = true;
        }
        return -1;
    }

    private static int matching(List<Tok> toks, int open) {
        int depth = 0;
        for (int i = open; i < toks.size(); i++) {
            String t = toks.get(i).text();
            if (opens(t)) depth++;
            else if (closes(t) && --depth == 0) return i;
        }
        return -1;
    }

    /**
     * Every {@code when} clause's whole pattern in {@code code} (comments removed): after each {@code when … is {}, clause
     * by clause, the text from the clause's start to its top-level {@code ->}; a clause's body is a balanced block, or an
     * expression that ends at a top-level line break unless the next line continues it (it starts with an operator,
     * {@code .} or {@code |>}).
     */
    static List<String> whenClauses(String code) {
        var out = new ArrayList<String>();
        var when = java.util.regex.Pattern.compile("(?<![A-Za-z0-9_.])when(?![A-Za-z0-9_])").matcher(code);
        while (when.find()) {
            int open = whenBlock(code, when.end());
            if (open < 0) continue;
            int i = open + 1;
            while (true) {
                while (i < code.length() && Character.isWhitespace(code.charAt(i))) i++;
                if (i >= code.length() || code.charAt(i) == '}') break;
                int arrow = topLevel(code, i, "->");
                if (arrow < 0) break;
                out.add(code.substring(i, arrow));
                i = bodyEnd(code, arrow + 2);
                if (i < 0) break;
            }
        }
        return out;
    }

    /** The index of the {@code {} opening a {@code when}'s clauses: after its subject's top-level {@code is}. */
    private static int whenBlock(String code, int from) {
        int depth = 0;
        for (int i = from; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if ((c == ')' || c == ']') && depth > 0) depth--;
            else if (depth == 0 && code.startsWith("is", i) && !Character.isLetterOrDigit(code.charAt(i - 1)) && code.charAt(i - 1) != '_'
                    && i + 2 < code.length() && !Character.isLetterOrDigit(code.charAt(i + 2)) && code.charAt(i + 2) != '_') {
                int b = i + 2;
                while (b < code.length() && Character.isWhitespace(code.charAt(b))) b++;
                return b < code.length() && code.charAt(b) == '{' ? b : -1;
            } else if (depth == 0 && (c == '{' || c == '}')) return -1;
        }
        return -1;
    }

    /** The first top-level {@code what} from {@code from}, or -1 at the enclosing block's end. */
    private static int topLevel(String code, int from, String what) {
        int depth = 0;
        for (int i = from; i < code.length(); i++) {
            char c = code.charAt(i);
            if (depth == 0 && code.startsWith(what, i)) return i;
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) return -1;
                depth--;
            } else if (c == '"') {
                int j = code.indexOf('"', i + 1);
                if (j < 0) return -1;
                i = j;
            }
        }
        return -1;
    }

    /** Where a clause body starting at {@code from} ends (exclusive), or -1. */
    private static int bodyEnd(String code, int from) {
        int i = from;
        while (i < code.length() && Character.isWhitespace(code.charAt(i))) i++;
        int depth = 0;
        for (; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) return i;                     // the when block's own closing brace
                if (--depth == 0 && c == '}' && blockBody(code, from)) return i + 1;
            } else if (c == '"') {
                int j = code.indexOf('"', i + 1);
                if (j < 0) return -1;
                i = j;
            } else if (c == '\n' && depth == 0 && !continues(code, i)) return i;
        }
        return -1;
    }

    /** Whether the body starting at {@code from} is a block ({@code {} first). */
    private static boolean blockBody(String code, int from) {
        int i = from;
        while (i < code.length() && Character.isWhitespace(code.charAt(i))) i++;
        return i < code.length() && code.charAt(i) == '{';
    }

    /** Whether the expression goes on past the line break at {@code nl}: the line ends, or the next one starts, with an operator. */
    private static boolean continues(String code, int nl) {
        int p = nl - 1;
        while (p >= 0 && (code.charAt(p) == ' ' || code.charAt(p) == '\t')) p--;
        if (p >= 0 && "+-*/%=<>&|!,(.".indexOf(code.charAt(p)) >= 0) return true;
        int n = nl + 1;
        while (n < code.length() && Character.isWhitespace(code.charAt(n))) n++;
        return n < code.length() && ("+*/%=<>&|!.?".indexOf(code.charAt(n)) >= 0 || code.startsWith("- ", n));
    }
}
