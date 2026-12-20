package org.julclang.state.toolchain;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;

import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A {@link ProcessingEnvironment} over a model javac has already attributed (JuLC's {@code JavacFrontend.attribute}),
 * so JOUST's generators run outside annotation processing (ADR-0015 D2). Messages are collected with their file and
 * line; there is no {@link Filer}: the toolchain returns what is generated.
 */
final class AttributedEnvironment implements ProcessingEnvironment, org.julclang.state.processor.OnchainMarker.DocSource {

    private final Elements elements;
    private final Types types;
    private final Trees trees;
    private final Map<String, String> options;
    private final List<Toolchain.Diagnostic> diagnostics;

    AttributedEnvironment(Elements elements, Types types, Trees trees, Map<String, String> options,
                          List<Toolchain.Diagnostic> diagnostics) {
        this.elements = elements;
        this.types = types;
        this.trees = trees;
        this.options = Map.copyOf(options);
        this.diagnostics = diagnostics;
    }

    @Override public Map<String, String> getOptions() { return options; }
    @Override public Elements getElementUtils() { return elements; }
    @Override public Types getTypeUtils() { return types; }
    @Override public SourceVersion getSourceVersion() { return SourceVersion.latestSupported(); }
    @Override public Locale getLocale() { return Locale.ROOT; }

    @Override
    public Filer getFiler() {
        throw new UnsupportedOperationException("the toolchain returns generated sources; it has no Filer");
    }

    @Override
    public Messager getMessager() {
        return new Messager() {
            @Override
            public void printMessage(Diagnostic.Kind kind, CharSequence msg) {
                add(kind, msg, null);
            }

            @Override
            public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e) {
                add(kind, msg, e);
            }

            @Override
            public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a) {
                add(kind, msg, e);
            }

            @Override
            public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a, AnnotationValue v) {
                add(kind, msg, e);
            }
        };
    }

    /**
     * The Javadoc of {@code e} as javac read it; when the model kept no comment, the documentation comments written
     * before {@code e}'s declaration in its source (the comments between the previous token and the declaration's first
     * modifier or keyword), joined. Never the rest of the unit: a comment elsewhere, a string literal or another
     * declaration's documentation is not {@code e}'s (review C15 on #242). Null when it has none.
     */
    @Override
    public String docComment(Element e) {
        String doc = elements.getDocComment(e);
        if (doc != null) return doc;
        TreePath path = trees.getPath(e);
        if (path == null) return null;
        CompilationUnitTree unit = path.getCompilationUnit();
        long start = trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
        if (start < 0) return null;
        String text;
        try {
            CharSequence cs = unit.getSourceFile().getCharContent(true);
            if (cs == null) return null;
            text = cs.toString();
        } catch (java.io.IOException ex) {
            return null;
        }
        return leadingDocComments(text, (int) Math.min(start, text.length()));
    }

    /**
     * The documentation comments ({@code /** … *}{@code /}) among the comments that directly precede offset {@code start}
     * of {@code text}, in source order, joined by a newline; null when there is none. Scans backwards over whitespace, block
     * comments and line comments only, and stops at anything else (code).
     */
    static String leadingDocComments(String text, int start) {
        var docs = new java.util.ArrayDeque<String>();
        int i = start;
        while (true) {
            while (i > 0 && Character.isWhitespace(text.charAt(i - 1))) i--;
            if (i >= 2 && text.startsWith("*/", i - 2)) {
                int open = text.lastIndexOf("/*", i - 2);
                if (open < 0) break;
                String c = text.substring(open, i);
                if (c.startsWith("/**") && c.length() > 4) docs.addFirst(c);
                i = open;
                continue;
            }
            // A line comment ends the line before i: the line's text from its "//" (outside a string) to its end.
            int lineStart = text.lastIndexOf('\n', i - 1) + 1;
            String line = text.substring(lineStart, i);
            int slash = lineComment(line);
            if (slash >= 0 && line.substring(0, slash).isBlank()) {
                i = lineStart + slash;
                continue;
            }
            break;
        }
        return docs.isEmpty() ? null : String.join("\n", docs);
    }

    /** The index of a line comment's "//" in {@code line} when the line is only a comment (after whitespace), else -1. */
    private static int lineComment(String line) {
        int k = 0;
        while (k < line.length() && Character.isWhitespace(line.charAt(k))) k++;
        return line.startsWith("//", k) ? k : -1;
    }

    /** Adds {@code d} to the build's diagnostics. */
    void report(Toolchain.Diagnostic d) {
        diagnostics.add(d);
    }

    /** A diagnostic at {@code e} (its file and line), with its source and code. */
    Toolchain.Diagnostic diagnostic(Toolchain.Severity severity, String message, Element e, String source, String code) {
        String file = null;
        long line = -1;
        TreePath path = e == null ? null : trees.getPath(e);
        if (path != null) {
            CompilationUnitTree unit = path.getCompilationUnit();
            file = unit.getSourceFile().getName();
            long pos = trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
            if (pos >= 0) line = unit.getLineMap().getLineNumber(pos);
        }
        return new Toolchain.Diagnostic(severity, message, file, line, -1, source, code);
    }

    private void add(Diagnostic.Kind kind, CharSequence msg, Element e) {
        String file = null;
        long line = -1;
        if (e != null) {
            TreePath path = trees.getPath(e);
            if (path != null) {
                CompilationUnitTree unit = path.getCompilationUnit();
                file = unit.getSourceFile().getName();
                long pos = trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
                if (pos >= 0) line = unit.getLineMap().getLineNumber(pos);
            }
        }
        diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.of(kind), String.valueOf(msg), file, line, "joust"));
    }
}
