package org.julclang.state.processor;

import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.ClassNameFilter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * #244 r12 C171: this module's test inventory, from JUnit's own discovery (the launcher's discovery API, no filter), as CI's
 * check-processor-aiken.py reads it: each test with its class, method, the name Gradle's JUnit XML gives its testcase (the
 * legacy reporting name) and its unique id. A test the check cannot match one to one with a testcase (a dynamic test's
 * factory, a parameterized or other template, a nested class) is listed as refused: the check fails on it (fail closed).
 * <p>
 * {@code TestInventory <package> <excluded package> <out.json>} (the Gradle task {@code testInventory}).
 */
public final class TestInventory {

    /** The segment types of a unique id the check cannot match to one testcase each. */
    static final Set<String> REFUSED = Set.of("test-factory", "dynamic-test", "dynamic-container", "test-template",
            "test-template-invocation", "nested-class");

    record Entry(String className, String method, String name, String uniqueId) {}

    record Inventory(List<Entry> tests, List<String> refused) {}

    public static void main(String[] args) throws IOException {
        var request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectPackage(args[0]))
                .filters(ClassNameFilter.excludeClassNamePatterns(java.util.regex.Pattern.quote(args[1] + ".") + ".*"))
                .build();
        var inv = discover(request);
        Path out = Path.of(args[2]);
        Files.createDirectories(out.getParent());
        Files.writeString(out, json(inv));
        System.out.println("test inventory: " + inv.tests().size() + " tests, " + inv.refused().size() + " refused -> " + out);
    }

    /** The inventory of {@code classes} (the regressions' fixtures). */
    static Inventory discover(List<Class<?>> classes) {
        return discover(LauncherDiscoveryRequestBuilder.request()
                .selectors(classes.stream().map(DiscoverySelectors::selectClass).toList()).build());
    }

    static Inventory discover(LauncherDiscoveryRequest request) {
        TestPlan plan = LauncherFactory.create().discover(request);
        var tests = new ArrayList<Entry>();
        var refused = new ArrayList<String>();
        for (TestIdentifier root : plan.getRoots()) walk(plan, root, tests, refused);
        tests.sort(java.util.Comparator.comparing(Entry::uniqueId));
        refused.sort(null);
        return new Inventory(List.copyOf(tests), List.copyOf(refused));
    }

    private static void walk(TestPlan plan, TestIdentifier id, List<Entry> tests, List<String> refused) {
        var segments = UniqueId.parse(id.getUniqueId()).getSegments();
        String type = segments.get(segments.size() - 1).getType();
        if (REFUSED.contains(type)) {
            refused.add(id.getUniqueId() + " (" + type + ")");
            return;
        }
        if (id.isTest()) {
            TestSource s = id.getSource().orElse(null);
            if (!(s instanceof MethodSource m) || id.isContainer()) {
                refused.add(id.getUniqueId() + " (a test that is not one method)");
            } else {
                tests.add(new Entry(m.getClassName(), m.getMethodName(), id.getLegacyReportingName(), id.getUniqueId()));
            }
        }
        for (TestIdentifier c : plan.getChildren(id)) walk(plan, c, tests, refused);
    }

    static String json(Inventory inv) {
        var sb = new StringBuilder("{\n  \"tests\": [\n");
        for (int i = 0; i < inv.tests().size(); i++) {
            Entry e = inv.tests().get(i);
            sb.append("    {\"class\": ").append(q(e.className())).append(", \"method\": ").append(q(e.method()))
                    .append(", \"name\": ").append(q(e.name())).append(", \"uniqueId\": ").append(q(e.uniqueId())).append('}')
                    .append(i + 1 < inv.tests().size() ? ",\n" : "\n");
        }
        sb.append("  ],\n  \"refused\": [");
        for (int i = 0; i < inv.refused().size(); i++) sb.append(i == 0 ? "\n    " : ",\n    ").append(q(inv.refused().get(i)));
        sb.append(inv.refused().isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
        return sb.toString();
    }

    private static String q(String s) {
        var sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }
}
