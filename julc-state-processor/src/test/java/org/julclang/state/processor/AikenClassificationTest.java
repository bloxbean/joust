package org.julclang.state.processor;

import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;
import org.julclang.state.processor.ir.TransitionIR;
import org.junit.jupiter.api.Test;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 D3a: every record component of {@link ContractIR}, {@link TransitionIR} and the State IR records nested in
 * them is named by {@link AikenValidatorGenerator#COMPONENTS} as supported or refused, so that a property added for JuLC
 * later cannot pass through the Aiken backend unnoticed.
 */
class AikenClassificationTest {

    /** The State IR records reachable from ContractIR and TransitionIR through record components (and lists of them). */
    static Set<Class<?>> irRecords() {
        var found = new LinkedHashSet<Class<?>>();
        var todo = new ArrayDeque<Class<?>>(List.of(ContractIR.class, TransitionIR.class));
        while (!todo.isEmpty()) {
            Class<?> r = todo.pop();
            if (!found.add(r)) continue;
            for (RecordComponent rc : r.getRecordComponents()) {
                for (Class<?> t : classesIn(rc.getGenericType())) {
                    if (t.isRecord() && t.getPackageName().equals(ContractIR.class.getPackageName())) todo.add(t);
                }
            }
        }
        return found;
    }

    private static List<Class<?>> classesIn(Type t) {
        var out = new ArrayList<Class<?>>();
        if (t instanceof Class<?> c) {
            out.add(c);
        } else if (t instanceof ParameterizedType p) {
            out.addAll(classesIn(p.getRawType()));
            for (Type a : p.getActualTypeArguments()) out.addAll(classesIn(a));
        }
        return out;
    }

    @Test
    void everyComponentOfTheStateIr_isClassified() {
        Set<Class<?>> records = irRecords();
        assertTrue(records.size() >= 10, records.toString());
        var problems = new ArrayList<String>();
        for (Class<?> r : records) {
            var rules = AikenValidatorGenerator.COMPONENTS.get(r);
            if (rules == null) {
                problems.add(r.getSimpleName() + ": not classified at all");
                continue;
            }
            var components = Arrays.stream(r.getRecordComponents()).map(RecordComponent::getName).toList();
            for (String c : components) if (!rules.containsKey(c)) problems.add(r.getSimpleName() + "." + c + ": not classified");
            for (String c : rules.keySet()) if (!components.contains(c)) problems.add(r.getSimpleName() + "." + c + ": no such component");
        }
        for (Class<?> r : AikenValidatorGenerator.COMPONENTS.keySet()) {
            if (!records.contains(r)) problems.add(r.getSimpleName() + ": classified but not part of the State IR");
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void keyedComponents_areSupported_sinceM3() {
        // KeyedIR used to occur only under a refused component (OwnedIR.keyed); M3 supports keyed objects (ADR-0016), so
        // OwnedIR.keyed is classified in turn and every KeyedIR component is supported.
        assertTrue(AikenValidatorGenerator.COMPONENTS.get(ContractIR.OwnedIR.class).get("keyed") instanceof AikenValidatorGenerator.Nested);
        for (var rule : AikenValidatorGenerator.COMPONENTS.get(ContractIR.KeyedIR.class).values()) {
            assertTrue(rule instanceof AikenValidatorGenerator.Supported, "KeyedIR: " + rule);
        }
    }
}
