package org.julclang.state.aiken;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The types an Aiken binding may place outside the contract's types module (ADR-0026 D3a; review C8/R7 on #243): each
 * one's Java class, Aiken name and module. The single source is the dsl's table (julc-state-dsl's
 * {@code AikenEmitter.LIB_TYPES} and {@code AikenGov}: the support library's, the stdlib's and the ledger types of purpose
 * handlers, certificates and proposals as joust/ledger's own); this class reads the list generated from it,
 * {@code META-INF/joust/aiken/library-types.json}, so the processor's binding reader and the emitter cannot disagree.
 * The dsl's JscV2AikenLibraryTypesTest fails when the file is stale.
 */
public final class LibraryTypes {
    private LibraryTypes() {}

    /** The resource holding the list. */
    public static final String RESOURCE = AikenResources.ROOT + "library-types.json";
    /** The list's schema; another one is refused. */
    public static final String SCHEMA = "joust.aiken.library-types/1";

    /** A library type: its Java class (fully qualified), its Aiken name, the Aiken module that declares it. */
    public record Type(String java, String aiken, String module) {}

    private static final List<Type> ALL = load();

    /** Every library type, by Java class name order. */
    public static List<Type> all() {
        return ALL;
    }

    /** The library types by Java class name. */
    public static Map<String, Type> byJava() {
        var out = new LinkedHashMap<String, Type>();
        for (Type t : ALL) out.put(t.java(), t);
        return Collections.unmodifiableMap(out);
    }

    /** The module of each library type, by Aiken name (a binding's {@code typeModules} must agree with it). */
    public static Map<String, String> modules() {
        var out = new LinkedHashMap<String, String>();
        for (Type t : ALL) out.put(t.aiken(), t.module());
        return Collections.unmodifiableMap(out);
    }

    @SuppressWarnings("unchecked")
    private static List<Type> load() {
        String text;
        try (InputStream in = LibraryTypes.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("JOUST internal error: " + RESOURCE + " is missing from julc-state-aiken");
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("JOUST internal error: cannot read " + RESOURCE, e);
        }
        Map<String, Object> root = Json.object(text);
        if (!SCHEMA.equals(root.get("schema"))) throw new IllegalStateException(RESOURCE + ": schema " + root.get("schema") + ", expected " + SCHEMA);
        var out = new ArrayList<Type>();
        var javas = new java.util.HashSet<String>();
        var aikens = new java.util.HashSet<String>();
        for (Object o : (List<Object>) root.get("types")) {
            var m = (Map<String, Object>) o;
            var t = new Type((String) m.get("java"), (String) m.get("aiken"), (String) m.get("module"));
            if (t.java() == null || t.aiken() == null || t.module() == null) throw new IllegalStateException(RESOURCE + ": incomplete entry " + m);
            // Each Java class and each Aiken name once: the reader tells types apart by either.
            if (!javas.add(t.java()) || !aikens.add(t.aiken())) throw new IllegalStateException(RESOURCE + ": duplicate entry " + m);
            out.add(t);
        }
        return List.copyOf(out);
    }
}
