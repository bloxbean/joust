package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.NameAndTypeEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Wasm engines (GraalVM Web Images) reflect over nothing they have no metadata for: a reflective walk over the .jsc IR
 * (AikenEmitter.paramsFields) once failed every contract with params in the Node-only Aiken engine (JSC0005), while the
 * JVM built it (#286). This test reads, with the JDK's Class-File API, every class file of the image's JOUST class
 * directories (the ones {@code checkWasmUnreachable} checks: julc-state-processor, -dsl, -aiken, -runtime, -api, and this
 * module's main, wasm and wasmAiken outputs, {@code joust.engine.classDirs}) and fails on any reflective use: a member of
 * a {@code java.lang.reflect} type, a reflective member of {@code java.lang.Class} or {@code MethodHandles.Lookup}, or a
 * {@code java.lang.reflect} type in any class entry, descriptor or member reference, by owner and name (never by text).
 * The only exceptions are named below, each with its exact findings.
 */
class EngineReflectionScanTest {

    /** Class's members that need reflection metadata in a native image. */
    static final Set<String> CLASS_REFLECTIVE = Set.of("forName", "newInstance", "getRecordComponents", "getFields", "getField",
            "getMethods", "getMethod", "getConstructors", "getConstructor", "getDeclaredFields", "getDeclaredField", "getDeclaredMethods",
            "getDeclaredMethod", "getDeclaredConstructors", "getDeclaredConstructor", "getPermittedSubclasses", "getClasses",
            "getDeclaredClasses", "getEnclosingMethod", "getEnclosingConstructor", "getEnumConstants", "getNestMembers", "getAnnotation",
            "getAnnotations", "getDeclaredAnnotation", "getDeclaredAnnotations", "getAnnotationsByType", "getDeclaredAnnotationsByType",
            "isAnnotationPresent");
    static final String REFLECT = "java/lang/reflect/";

    /**
     * The State IR's classification (AikenValidatorGenerator.classify, ADR-0026 D3a) walks the processor's IR records by
     * reflection, in the Aiken engine too: those records are registered in the image's metadata, which
     * {@code AikenEngineTest.theAikenImageRegistersEveryClassifiedRecord} keeps complete. Exactly these uses, no more.
     */
    static final Map<String, Set<String>> PERMITTED = Map.of(
            "org/julclang/state/processor/gen/AikenValidatorGenerator", Set.of(
                    "java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;",
                    "java/lang/reflect/RecordComponent.getName()Ljava/lang/String;",
                    "java/lang/reflect/RecordComponent.getAccessor()Ljava/lang/reflect/Method;",
                    "java/lang/reflect/Method.invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;",
                    "type getRecordComponents()[Ljava/lang/reflect/RecordComponent;",
                    "type getAccessor()Ljava/lang/reflect/Method;",
                    "class java/lang/reflect/RecordComponent",
                    "class [Ljava/lang/reflect/RecordComponent;",
                    "class java/lang/reflect/Method",
                    "class java/lang/reflect/InvocationTargetException"));

    /**
     * The runtime's client-side classes (the engines take julc-state-runtime for PlutusBytes alone): they reflect over
     * generated contract classes on the JVM, and no class of the engines' class directories outside the runtime refers to
     * them, directly or through other runtime classes ({@link #theRuntimesReflectiveClasses_areNotReferencedByTheEngines}).
     * By class name (nested and lambda classes included); their findings are not listed.
     */
    static final Set<String> RUNTIME_ONLY = Set.of("org/julclang/state/runtime/MerkleSupport", "org/julclang/state/runtime/KeyedType",
            "org/julclang/state/runtime/OwnedObject", "org/julclang/state/runtime/ValidatorScripts", "org/julclang/state/runtime/DefaultMapStore",
            "org/julclang/state/runtime/JavaLibraryCheck");
    static final String RUNTIME = "org/julclang/state/runtime/";

    /** Classes the scan must see, one per class directory that matters (else it scanned the wrong place). */
    static final List<String> REPRESENTATIVE = List.of("org/julclang/state/dsl/v2/AikenEmitter",
            "org/julclang/state/toolchain/wasm/JoustToolchainWasm", "org/julclang/state/toolchain/wasm/JoustToolchainAikenWasm",
            "org/julclang/state/toolchain/AikenEngine", "org/julclang/state/toolchain/Toolchain", "org/julclang/state/processor/AikenContracts",
            "org/julclang/state/processor/gen/AikenValidatorGenerator", "org/julclang/state/aiken/AikenPins",
            "org/julclang/state/runtime/PlutusBytes");

    /** The reflective uses of one class file, sorted; empty when it has none. */
    static Set<String> reflectiveUses(byte[] classFile) {
        ClassModel cm = ClassFile.of().parse(classFile);
        var out = new TreeSet<String>();
        for (PoolEntry e : cm.constantPool()) {
            switch (e) {
                case MemberRefEntry m -> {
                    String owner = m.owner().asInternalName();
                    String name = m.name().stringValue();
                    String type = m.type().stringValue();
                    if (owner.startsWith(REFLECT) || owner.startsWith("[L" + REFLECT)
                            || owner.equals("java/lang/Class") && CLASS_REFLECTIVE.contains(name)
                            || owner.equals("java/lang/invoke/MethodHandles$Lookup") && (name.startsWith("find") || name.startsWith("unreflect"))
                            || type.contains("L" + REFLECT)) {
                        out.add(owner + "." + name + type);
                    }
                }
                case ClassEntry c -> {
                    if (c.asInternalName().contains(REFLECT)) out.add("class " + c.asInternalName());
                }
                case NameAndTypeEntry n -> {
                    if (n.type().stringValue().contains("L" + REFLECT)) out.add("type " + n.name().stringValue() + n.type().stringValue());
                }
                case MethodTypeEntry t -> {
                    if (t.descriptor().stringValue().contains("L" + REFLECT)) out.add("method type " + t.descriptor().stringValue());
                }
                default -> { }
            }
        }
        // The class's own fields and methods (a reflective type in a signature it declares but never calls through).
        for (FieldModel f : cm.fields()) {
            if (f.fieldType().stringValue().contains("L" + REFLECT)) out.add("field " + f.fieldName().stringValue() + " " + f.fieldType().stringValue());
        }
        for (MethodModel m : cm.methods()) {
            if (m.methodType().stringValue().contains("L" + REFLECT)) out.add("method " + m.methodName().stringValue() + m.methodType().stringValue());
        }
        return out;
    }

    /** The class names a class file refers to (its class entries, array element types included). */
    static Set<String> referencedClasses(byte[] classFile) {
        var out = new TreeSet<String>();
        for (PoolEntry e : ClassFile.of().parse(classFile).constantPool()) {
            if (e instanceof ClassEntry c) out.add(c.asInternalName().replaceAll("^\\[+L|;$", ""));
        }
        return out;
    }

    /** Every class file of the engines' class directories, by internal name. */
    static Map<String, byte[]> engineClasses() throws Exception {
        String dirs = System.getProperty("joust.engine.classDirs");
        assertNotNull(dirs, "the test task names the engines' class directories (joust.engine.classDirs, julc-state-toolchain/build.gradle)");
        var out = new TreeMap<String, byte[]>();
        for (String d : dirs.split(File.pathSeparator)) {
            Path root = Path.of(d);
            if (!Files.isDirectory(root)) continue;   // a source set without Java (e.g. no Groovy classes)
            try (Stream<Path> s = Files.walk(root)) {
                for (Path p : s.filter(f -> f.toString().endsWith(".class") && !f.getFileName().toString().equals("module-info.class")).toList()) {
                    String name = root.relativize(p).toString().replace(File.separatorChar, '/').replaceAll("\\.class$", "");
                    byte[] before = out.put(name, Files.readAllBytes(p));
                    assertNull(before, name + ": in two class directories");
                }
            }
        }
        return out;
    }

    private static String outer(String name) {
        int i = name.indexOf('$');
        return i < 0 ? name : name.substring(0, i);
    }

    private static byte[] fixture(Class<?> c) throws Exception {
        try (InputStream in = c.getResourceAsStream(c.getName().substring(c.getPackageName().length() + 1) + ".class")) {
            assertNotNull(in, c.getName());
            return in.readAllBytes();
        }
    }

    @Test
    void theScan_findsReflectiveCalls_byOwnerAndName() throws Exception {
        // The original regression: the call and the reflective type of its result.
        Set<String> walk = reflectiveUses(fixture(ReflectionScanFixtures.RecordWalk.class));
        assertTrue(walk.contains("java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;"), walk.toString());
        assertTrue(walk.contains("type getRecordComponents()[Ljava/lang/reflect/RecordComponent;"), walk.toString());
        // getFields, whose only other trace is a [Ljava/lang/reflect/Field; descriptor (review F1 on #286).
        Set<String> fields = reflectiveUses(fixture(ReflectionScanFixtures.FieldCount.class));
        assertTrue(fields.contains("java/lang/Class.getFields()[Ljava/lang/reflect/Field;"), fields.toString());
        // The same names on another owner are no reflection.
        assertEquals(Set.of(), reflectiveUses(fixture(ReflectionScanFixtures.SameNames.class)));
        assertEquals(Set.of(), reflectiveUses(fixture(ReflectionScanFixtures.SameNames.Lookalike.class)));
        assertEquals(Set.of(), reflectiveUses(fixture(ReflectionScanFixtures.Pair.class)));
        // A JDK class that reflects through Class.getConstructor, a member the first text scan did not list.
        Path jdkClass = java.nio.file.FileSystems.getFileSystem(java.net.URI.create("jrt:/")).getPath("modules/java.base/java/util/ServiceLoader.class");
        Set<String> jdk = reflectiveUses(Files.readAllBytes(jdkClass));
        assertTrue(jdk.stream().anyMatch(u -> u.startsWith("java/lang/Class.getConstructor(")), jdk.toString());
    }

    @Test
    void theEngines_reflectOnlyWherePermitted() throws Exception {
        Map<String, byte[]> classes = engineClasses();
        for (String r : REPRESENTATIVE) assertTrue(classes.containsKey(r), r + " is not among the scanned classes");
        var problems = new ArrayList<String>();
        var permittedSeen = new TreeSet<String>();
        for (var e : classes.entrySet()) {
            String name = e.getKey();
            Set<String> uses = reflectiveUses(e.getValue());
            if (uses.isEmpty() || RUNTIME_ONLY.contains(outer(name))) continue;
            Set<String> allowed = PERMITTED.get(name);
            if (allowed != null) {
                permittedSeen.add(name);
                var extra = new TreeSet<>(uses);
                extra.removeAll(allowed);
                if (!extra.isEmpty()) problems.add(name + ": " + extra + " (beyond its permitted uses)");
                continue;
            }
            problems.add(name + ": " + uses);
        }
        assertEquals(List.of(), problems, "reflective uses in the engines' classes (EngineReflectionScanTest)");
        // Each exception is still needed: its class is there and still reflects (else drop it).
        assertEquals(PERMITTED.keySet(), permittedSeen, "a permitted class that no longer reflects");
        for (String r : RUNTIME_ONLY) {
            assertTrue(classes.containsKey(r), r + " (RUNTIME_ONLY) is not among the scanned classes");
            boolean reflects = classes.entrySet().stream().anyMatch(e -> outer(e.getKey()).equals(r) && !reflectiveUses(e.getValue()).isEmpty());
            assertTrue(reflects, r + " (RUNTIME_ONLY) no longer reflects: drop it");
        }
    }

    /**
     * {@link #RUNTIME_ONLY}'s justification: from every class of the engines' directories outside the runtime, following
     * class references through the runtime's own classes, none of those classes is reached.
     */
    @Test
    void theRuntimesReflectiveClasses_areNotReferencedByTheEngines() throws Exception {
        Map<String, byte[]> classes = engineClasses();
        var reached = new TreeSet<String>();
        var todo = new ArrayDeque<String>();
        for (var e : classes.entrySet()) {
            if (e.getKey().startsWith(RUNTIME)) continue;
            for (String r : referencedClasses(e.getValue())) {
                if (r.startsWith(RUNTIME) && reached.add(r)) todo.add(r);
            }
        }
        while (!todo.isEmpty()) {
            byte[] b = classes.get(todo.pop());
            if (b == null) continue;
            for (String r : referencedClasses(b)) {
                if (r.startsWith(RUNTIME) && reached.add(r)) todo.add(r);
            }
        }
        assertTrue(reached.contains("org/julclang/state/runtime/PlutusBytes"), "the engines refer to PlutusBytes: " + reached);
        var bad = reached.stream().filter(r -> RUNTIME_ONLY.contains(outer(r))).toList();
        assertEquals(List.of(), bad, "runtime classes the engines reach (reached: " + reached + ")");
    }
}
