package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.BootstrapMethodEntry;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.InvokeDynamicEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.NameAndTypeEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Wasm engines (GraalVM Web Images) reflect over nothing they have no metadata for: a reflective walk over the .jsc IR
 * (AikenEmitter.paramsFields) once failed every contract with params in the Node-only Aiken engine (JSC0005), while the
 * JVM built it (#286). This test reads, with the JDK's Class-File API, every class file of the image's JOUST class
 * directories (the ones {@code checkWasmUnreachable} checks: julc-state-processor, -dsl, -aiken, -runtime, -api, and this
 * module's main, wasm and wasmAiken outputs, {@code joust.engine.classDirs}) and fails on any reflective use: a member of
 * a {@code java.lang.reflect} type, a reflective member of {@code java.lang.Class} or {@code MethodHandles.Lookup}, or a
 * {@code java.lang.reflect} type in any class entry, descriptor or member reference, by owner and name (never by text);
 * {@code Class.arrayType} and {@code getSigners} (registration-checked in GraalVM's DynamicHub) and dynamic class loading
 * ({@code ClassLoader.loadClass} and the like) too. The only exceptions are named below: one method of one class, with its
 * exact calls, and the runtime's client classes, which the engines provably do not refer to.
 */
class EngineReflectionScanTest {

    /** Class's members that need reflection metadata in a native image. */
    static final Set<String> CLASS_REFLECTIVE = Set.of("forName", "newInstance", "getRecordComponents", "getFields", "getField",
            "getMethods", "getMethod", "getConstructors", "getConstructor", "getDeclaredFields", "getDeclaredField", "getDeclaredMethods",
            "getDeclaredMethod", "getDeclaredConstructors", "getDeclaredConstructor", "getPermittedSubclasses", "getClasses",
            "getDeclaredClasses", "getEnclosingMethod", "getEnclosingConstructor", "getEnumConstants", "getNestMembers", "getAnnotation",
            "getAnnotations", "getDeclaredAnnotation", "getDeclaredAnnotations", "getAnnotationsByType", "getDeclaredAnnotationsByType",
            "isAnnotationPresent", "arrayType", "getSigners");
    /** A class loader's members that load or define a class by name (any owner whose simple name ends in ClassLoader). */
    static final Set<String> CLASS_LOADING = Set.of("loadClass", "findClass", "defineClass", "findLoadedClass", "findSystemClass",
            "findBootstrapClassOrNull");
    static final String REFLECT = "java/lang/reflect/";

    /** Whether a member reference is reflective (or loads a class dynamically): by owner and name, or a reflective descriptor. */
    static boolean reflectiveMember(String owner, String name, String type) {
        String simple = owner.substring(Math.max(owner.lastIndexOf('/'), owner.lastIndexOf('$')) + 1);
        return owner.startsWith(REFLECT) || owner.startsWith("[L" + REFLECT)
                || owner.equals("java/lang/Class") && CLASS_REFLECTIVE.contains(name)
                || owner.equals("java/lang/invoke/MethodHandles$Lookup") && (name.startsWith("find") || name.startsWith("unreflect") || name.startsWith("define"))
                || simple.endsWith("ClassLoader") && CLASS_LOADING.contains(name)
                || type.contains("L" + REFLECT);
    }

    /**
     * A class's permitted reflection (#286 review F6): its constant pool's findings exactly ({@link #reflectiveUses}), and
     * per method the reflective instructions exactly, duplicates kept ({@link #instructionUses}); every other method none.
     */
    record Permit(Set<String> pool, Map<String, List<String>> methods) {}

    /**
     * The State IR's classification (AikenValidatorGenerator.classify, ADR-0026 D3a) walks the processor's IR records by
     * reflection in {@code walk(Object, String)}, in the Aiken engine too: those records are registered in the image's
     * metadata, which {@code AikenEngineTest.theAikenImageRegistersEveryClassifiedRecord} keeps complete. Exactly these
     * uses, in that method only, each once.
     */
    static final Map<String, Permit> PERMITTED = Map.of(
            "org/julclang/state/processor/gen/AikenValidatorGenerator", new Permit(Set.of(
                    "java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;",
                    "java/lang/reflect/RecordComponent.getName()Ljava/lang/String;",
                    "java/lang/reflect/RecordComponent.getAccessor()Ljava/lang/reflect/Method;",
                    "java/lang/reflect/Method.invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;",
                    "type getRecordComponents()[Ljava/lang/reflect/RecordComponent;",
                    "type getAccessor()Ljava/lang/reflect/Method;",
                    "class java/lang/reflect/RecordComponent",
                    "class [Ljava/lang/reflect/RecordComponent;",
                    "class java/lang/reflect/Method",
                    "class java/lang/reflect/InvocationTargetException"),
                    // walk's own calls, in order: the components, each one's name (the rule, the unclassified error, the
                    // refusal's message), its accessor and the accessor's call.
                    Map.of("walk(Ljava/lang/Object;Ljava/lang/String;)V", List.of(
                            "java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;",
                            "java/lang/reflect/RecordComponent.getName()Ljava/lang/String;",
                            "java/lang/reflect/RecordComponent.getName()Ljava/lang/String;",
                            "java/lang/reflect/RecordComponent.getAccessor()Ljava/lang/reflect/Method;",
                            "java/lang/reflect/Method.invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;",
                            "java/lang/reflect/RecordComponent.getName()Ljava/lang/String;"))));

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
            "org/julclang/state/runtime/PlutusBytes", "org/julclang/state/api/Ctx");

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
                    if (reflectiveMember(owner, name, type)) out.add(owner + "." + name + type);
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

    /**
     * Per method ({@code name + descriptor}), the reflective instructions of its code, in order, duplicates kept: calls and
     * field accesses by {@link #reflectiveMember}, and casts, instanceof, allocations, constants and invokedynamic naming a
     * {@code java.lang.reflect} type; and every reflective method handle a call site or constant carries (an invokedynamic's
     * or a dynamic constant's bootstrap method and arguments, as a method reference {@code Output.class::getRecordComponents}
     * compiles, #286 review F10), attributed to the method holding the call site. Methods without any are absent.
     */
    static Map<String, List<String>> instructionUses(byte[] classFile) {
        var out = new TreeMap<String, List<String>>();
        for (MethodModel m : ClassFile.of().parse(classFile).methods()) {
            var uses = new ArrayList<String>();
            m.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    switch (el) {
                        case InvokeInstruction i -> {
                            String owner = i.owner().asInternalName(), name = i.name().stringValue(), type = i.type().stringValue();
                            if (reflectiveMember(owner, name, type)) uses.add(owner + "." + name + type);
                        }
                        case FieldInstruction f -> {
                            String owner = f.owner().asInternalName(), type = f.type().stringValue();
                            if (owner.startsWith(REFLECT) || type.contains("L" + REFLECT)) uses.add("field " + owner + "." + f.name().stringValue() + " " + type);
                        }
                        case TypeCheckInstruction t -> {
                            if (t.type().asInternalName().contains(REFLECT)) uses.add(t.opcode() + " " + t.type().asInternalName());
                        }
                        case NewObjectInstruction n -> {
                            if (n.className().asInternalName().contains(REFLECT)) uses.add("new " + n.className().asInternalName());
                        }
                        case NewReferenceArrayInstruction n -> {
                            if (n.componentType().asInternalName().contains(REFLECT)) uses.add("anewarray " + n.componentType().asInternalName());
                        }
                        case NewMultiArrayInstruction n -> {
                            if (n.arrayType().asInternalName().contains(REFLECT)) uses.add("multianewarray " + n.arrayType().asInternalName());
                        }
                        case InvokeDynamicInstruction d -> {
                            if (d.typeSymbol().descriptorString().contains("L" + REFLECT)) uses.add("indy " + d.name().stringValue() + d.typeSymbol().descriptorString());
                            bootstrapUses(d.invokedynamic().bootstrap(), uses);
                        }
                        case LoadConstantInstruction c -> loadableUses(c.constantEntry(), uses);
                        case ConstantInstruction c -> { }
                        default -> { }
                    }
                }
            });
            if (!uses.isEmpty()) out.put(m.methodName().stringValue() + m.methodType().stringValue(), uses);
        }
        return out;
    }

    /** A bootstrap method's reflective handles: the method itself and each static argument (recursively through condy). */
    private static void bootstrapUses(BootstrapMethodEntry b, List<String> uses) {
        loadableUses(b.bootstrapMethod(), uses);
        for (LoadableConstantEntry a : b.arguments()) loadableUses(a, uses);
    }

    /** A loadable constant's reflective uses: a reflective method handle, a reflective type or method type, a dynamic constant's. */
    private static void loadableUses(LoadableConstantEntry e, List<String> uses) {
        switch (e) {
            case MethodHandleEntry mh -> {
                MemberRefEntry r = mh.reference();
                String owner = r.owner().asInternalName(), name = r.name().stringValue(), type = r.type().stringValue();
                if (reflectiveMember(owner, name, type)) uses.add("handle " + owner + "." + name + type);
            }
            case MethodTypeEntry t -> {
                if (t.descriptor().stringValue().contains("L" + REFLECT)) uses.add("method type " + t.descriptor().stringValue());
            }
            case ClassEntry c -> {
                if (c.asInternalName().contains(REFLECT)) uses.add("ldc " + c.asInternalName());
            }
            case ConstantDynamicEntry d -> {
                if (d.type().stringValue().contains("L" + REFLECT)) uses.add("condy " + d.name().stringValue() + " " + d.type().stringValue());
                bootstrapUses(d.bootstrap(), uses);
            }
            default -> { }
        }
    }

    /** What a permitted class does beyond its {@link Permit}, exactly: empty when it matches. */
    static List<String> permitProblems(String name, byte[] classFile, Permit permit) {
        var problems = new ArrayList<String>();
        Set<String> pool = reflectiveUses(classFile);
        if (!pool.equals(permit.pool())) {
            var extra = new TreeSet<>(pool);
            extra.removeAll(permit.pool());
            var gone = new TreeSet<>(permit.pool());
            gone.removeAll(pool);
            problems.add(name + ": its reflective constants are not the permitted ones (more: " + extra + ", no longer: " + gone + ")");
        }
        Map<String, List<String>> methods = instructionUses(classFile);
        var all = new TreeSet<>(methods.keySet());
        all.addAll(permit.methods().keySet());
        for (String m : all) {
            List<String> got = methods.getOrDefault(m, List.of()), want = permit.methods().getOrDefault(m, List.of());
            if (!got.equals(want)) problems.add(name + "." + m + ": reflects by " + got + ", permitted " + want);
        }
        return problems;
    }

    private static final Pattern DESCRIPTOR_CLASS = Pattern.compile("L([^;<>]+);");

    private static void descriptorClasses(String descriptor, Set<String> into) {
        Matcher m = DESCRIPTOR_CLASS.matcher(descriptor);
        while (m.find()) into.add(m.group(1));
    }

    /**
     * The class names a class file refers to: its class entries (array element types included) and every type in a
     * descriptor (fields, methods, member references, name-and-type, method-type and dynamic-call entries), so a type named
     * only in a descriptor counts (#286 review F7).
     */
    static Set<String> referencedClasses(byte[] classFile) {
        ClassModel cm = ClassFile.of().parse(classFile);
        var out = new TreeSet<String>();
        for (PoolEntry e : cm.constantPool()) {
            switch (e) {
                case ClassEntry c -> {
                    String n = c.asInternalName();
                    if (n.startsWith("[")) descriptorClasses(n, out);
                    else out.add(n);
                }
                case MemberRefEntry m -> descriptorClasses(m.type().stringValue(), out);
                case NameAndTypeEntry n -> descriptorClasses(n.type().stringValue(), out);
                case MethodTypeEntry t -> descriptorClasses(t.descriptor().stringValue(), out);
                case InvokeDynamicEntry d -> descriptorClasses(d.type().stringValue(), out);
                case ConstantDynamicEntry d -> descriptorClasses(d.type().stringValue(), out);
                default -> { }
            }
        }
        for (FieldModel f : cm.fields()) descriptorClasses(f.fieldType().stringValue(), out);
        for (MethodModel m : cm.methods()) descriptorClasses(m.methodType().stringValue(), out);
        return out;
    }

    /** The classes of {@code classes} in {@code scope} that {@code roots} reach, following {@link #referencedClasses}. */
    static Set<String> reached(Map<String, byte[]> classes, Collection<String> roots, Predicate<String> scope) {
        var reached = new TreeSet<String>();
        var todo = new ArrayDeque<String>();
        for (String root : roots) {
            for (String r : referencedClasses(classes.get(root))) {
                if (scope.test(r) && reached.add(r)) todo.add(r);
            }
        }
        while (!todo.isEmpty()) {
            byte[] b = classes.get(todo.pop());
            if (b == null) continue;
            for (String r : referencedClasses(b)) {
                if (scope.test(r) && reached.add(r)) todo.add(r);
            }
        }
        return reached;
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
        // #286 review F5: arrayType and getSigners (registration-checked in the image), and loading a class by name.
        Set<String> misc = reflectiveUses(fixture(ReflectionScanFixtures.ArrayAndLoading.class));
        for (String u : List.of("java/lang/Class.arrayType()Ljava/lang/Class;", "java/lang/Class.getSigners()[Ljava/lang/Object;",
                "java/lang/ClassLoader.loadClass(Ljava/lang/String;)Ljava/lang/Class;")) {
            assertTrue(misc.contains(u), u + " in " + misc);
        }
        assertEquals(3, instructionUses(fixture(ReflectionScanFixtures.ArrayAndLoading.class)).values().stream().mapToInt(List::size).sum());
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
            Permit permit = PERMITTED.get(name);
            if (permit != null) {
                permittedSeen.add(name);
                problems.addAll(permitProblems(name, e.getValue(), permit));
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

    /** #286 review F6: a permit is one method's exact calls; a second use elsewhere, or another count, is refused. */
    @Test
    void aPermit_coversOneMethodsExactCalls() throws Exception {
        byte[] b = fixture(ReflectionScanFixtures.PermittedTwice.class);
        String call = "java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;";
        Set<String> pool = reflectiveUses(b);
        String walk = "walk(Ljava/lang/Object;Ljava/lang/String;)I";
        String other = "other(Ljava/lang/Object;)I";
        assertEquals(Map.of(walk, List.of(call), other, List.of(call)), instructionUses(b));
        // Both methods permitted: clean. Only walk: the other method's use is refused, though the constants are the same.
        assertEquals(List.of(), permitProblems("PermittedTwice", b, new Permit(pool, Map.of(walk, List.of(call), other, List.of(call)))));
        List<String> onlyWalk = permitProblems("PermittedTwice", b, new Permit(pool, Map.of(walk, List.of(call))));
        assertEquals(1, onlyWalk.size(), onlyWalk.toString());
        assertTrue(onlyWalk.get(0).contains(other), onlyWalk.toString());
        // Another count in the permitted method, and a constant the permit no longer names, are refused too.
        assertFalse(permitProblems("PermittedTwice", b, new Permit(pool, Map.of(walk, List.of(call, call), other, List.of(call)))).isEmpty());
        var fewer = new TreeSet<>(pool);
        fewer.remove(call);
        assertFalse(permitProblems("PermittedTwice", b, new Permit(fewer, Map.of(walk, List.of(call), other, List.of(call)))).isEmpty());
        var more = new TreeSet<>(pool);
        more.add("class java/lang/reflect/Field");
        assertFalse(permitProblems("PermittedTwice", b, new Permit(more, Map.of(walk, List.of(call), other, List.of(call)))).isEmpty());
    }

    /**
     * #286 review F10: a reflective member taken as a method reference (an invokedynamic's bootstrap argument, here with a
     * widened return type) counts in the method that holds it, so a permit for another method refuses it.
     */
    @Test
    void aMethodReference_countsInItsMethod() throws Exception {
        String handle = "handle java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;";
        String call = "java/lang/Class.getRecordComponents()[Ljava/lang/reflect/RecordComponent;";
        Map<String, List<String>> refs = instructionUses(fixture(ReflectionScanFixtures.MethodReference.class));
        assertEquals(Map.of("components(Ljava/lang/Class;)Ljava/util/function/Supplier;", List.of(handle)), refs);
        byte[] b = fixture(ReflectionScanFixtures.PermittedAndReferenced.class);
        String walk = "walk(Ljava/lang/Object;Ljava/lang/String;)I";
        String other = "other()Ljava/util/function/Supplier;";
        assertEquals(Map.of(walk, List.of(call), other, List.of(handle)), instructionUses(b));
        List<String> onlyWalk = permitProblems("PermittedAndReferenced", b, new Permit(reflectiveUses(b), Map.of(walk, List.of(call))));
        assertEquals(1, onlyWalk.size(), onlyWalk.toString());
        assertTrue(onlyWalk.get(0).contains(other) && onlyWalk.get(0).contains(handle), onlyWalk.toString());
    }

    /** #286 review F7: a type named only in a descriptor is a reference, directly and through another class. */
    @Test
    void references_includeDescriptorOnlyTypes() throws Exception {
        String target = "org/julclang/state/toolchain/DescriptorTarget";
        String direct = "org/julclang/state/toolchain/DescriptorDirect";
        String transitive = "org/julclang/state/toolchain/DescriptorTransitive";
        var classes = Map.of(target, fixture(DescriptorTarget.class), direct, fixture(DescriptorDirect.class), transitive,
                fixture(DescriptorTransitive.class));
        // The fixtures are descriptor-only: no class entry names the target in DescriptorDirect, nor DescriptorDirect in
        // DescriptorTransitive.
        for (var pair : List.of(List.of(direct, target), List.of(transitive, direct))) {
            boolean classEntry = false;
            for (PoolEntry e : ClassFile.of().parse(classes.get(pair.get(0))).constantPool()) {
                if (e instanceof ClassEntry c && c.asInternalName().equals(pair.get(1))) classEntry = true;
            }
            assertFalse(classEntry, pair + ": the fixture has a class entry");
        }
        assertTrue(referencedClasses(classes.get(direct)).contains(target));
        // (DescriptorTransitive names itself: its own class entry.)
        assertEquals(Set.of(transitive, direct, target), reached(classes, List.of(transitive), n -> n.startsWith("org/julclang/state/toolchain/Descriptor")));
    }

    /**
     * {@link #RUNTIME_ONLY}'s justification: from every class of the engines' directories outside the runtime, following
     * class references through the runtime's own classes, none of those classes is reached.
     */
    @Test
    void theRuntimesReflectiveClasses_areNotReferencedByTheEngines() throws Exception {
        Map<String, byte[]> classes = engineClasses();
        Set<String> reached = reached(classes, classes.keySet().stream().filter(n -> !n.startsWith(RUNTIME)).toList(), n -> n.startsWith(RUNTIME));
        assertTrue(reached.contains("org/julclang/state/runtime/PlutusBytes"), "the engines refer to PlutusBytes: " + reached);
        var bad = reached.stream().filter(r -> RUNTIME_ONLY.contains(outer(r))).toList();
        assertEquals(List.of(), bad, "runtime classes the engines reach (reached: " + reached + ")");
    }
}
