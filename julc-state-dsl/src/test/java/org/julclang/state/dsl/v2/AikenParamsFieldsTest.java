package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.Test;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #286 (review F50): {@link AikenEmitter#paramsFields} walks the IR explicitly (the Aiken engine, a Web Image, has no record
 * metadata for it). Its switches are exhaustive, so a new node kind does not compile until it is walked; this test covers
 * what the compiler cannot: a new expression-, block- or list-bearing component of an existing node. For every permitted
 * subclass of {@link Ir.Stmt} and {@link Ir.Expr} (found by reflection, which is fine on the JVM), it builds the node with
 * every component that can hold an expression filled by distinct {@link Ir.ParamsRef}s (nested {@link Ir.Block},
 * {@link Ir.Branch} and {@link Ir.Arm} records filled the same way), and checks that the walk collects exactly those
 * fields. A component of a type the filler does not know fails the test, so it cannot pass by leaving one empty: a params
 * field read only in a skipped component would lose its entry decode in the emitted validator.
 */
class AikenParamsFieldsTest {

    /** Fills one node: each reference it holds is a fresh field, recorded in {@code expected}. */
    private static final class Filler {
        final Set<String> expected = new TreeSet<>();
        int next;

        Ir.ParamsRef ref() {
            String f = "p" + next++;
            expected.add(f);
            return new Ir.ParamsRef(f, Ty.INT, null);
        }

        Object build(Class<?> record) throws Exception {
            assertTrue(record.isRecord(), record + " is not a record");
            if (record == Ir.ParamsRef.class) return ref();
            RecordComponent[] cs = record.getRecordComponents();
            var types = new Class<?>[cs.length];
            var args = new Object[cs.length];
            for (int i = 0; i < cs.length; i++) {
                types[i] = cs[i].getType();
                args[i] = value(cs[i].getType(), cs[i].getGenericType(), record.getSimpleName() + "." + cs[i].getName());
            }
            var ctor = record.getDeclaredConstructor(types);
            ctor.setAccessible(true);
            return ctor.newInstance(args);
        }

        Object value(Class<?> t, Type generic, String where) throws Exception {
            // What can hold an expression: filled.
            if (t == Ir.Expr.class) return ref();
            if (t == Ir.Stmt.class) return build(Ir.Require.class);
            if (t == Ir.Block.class || t == Ir.Branch.class || t == Ir.Arm.class) return build(t);
            if (t == List.class) {
                if (!(generic instanceof ParameterizedType p) || !(p.getActualTypeArguments()[0] instanceof Class<?> e)) {
                    throw new AssertionError(where + ": a list of " + generic + " (teach the filler and the walk this type)");
                }
                if (e == String.class || e == Ir.Local.class || Ty.class.isAssignableFrom(e)) return List.of();
                return List.of(value(e, e, where + "[0]"), value(e, e, where + "[1]"));
            }
            // What holds no expression (none of these can reach a ParamsRef): a placeholder.
            if (t == boolean.class) return false;
            if (t == int.class) return 0;
            if (t == long.class) return 0L;
            if (t == String.class) return "x";
            if (t == Object.class) return BigInteger.ONE;   // Lit.value: an Int, a Bool or bytes
            if (t == Ir.Local.class || t == Syntax.Pos.class || t == Std.Binding.class || Ty.class.isAssignableFrom(t)) return null;
            throw new AssertionError(where + ": a component of type " + generic + " (teach the filler and the walk this type)");
        }
    }

    @Test
    void everyExpressionHoldingComponent_ofEveryNode_isWalked() throws Exception {
        var kinds = new ArrayList<Class<?>>();
        kinds.addAll(List.of(Ir.Stmt.class.getPermittedSubclasses()));
        kinds.addAll(List.of(Ir.Expr.class.getPermittedSubclasses()));
        assertTrue(Ir.Stmt.class.getPermittedSubclasses().length >= 11 && Ir.Expr.class.getPermittedSubclasses().length >= 44, kinds.toString());
        var problems = new ArrayList<String>();
        int withChildren = 0;
        for (Class<?> k : kinds) {
            var f = new Filler();
            Object node = f.build(k);
            Ir.Block root = node instanceof Ir.Stmt s ? new Ir.Block(List.of(s), null, null) : new Ir.Block(List.of(), (Ir.Expr) node, null);
            var got = new TreeSet<String>();
            AikenEmitter.paramsFields(root, got);
            if (!got.equals(f.expected)) problems.add(k.getSimpleName() + ": walked " + got + ", holds " + f.expected);
            if (!f.expected.isEmpty()) withChildren++;
        }
        assertEquals(List.of(), problems);
        // Not vacuous: all but the leaves hold references (Lit, LocalRef, StateRef, StateField, CtxRef, NoneLit, MapEmpty,
        // BigEmpty and FundsRef hold none; ParamsRef is one).
        assertEquals(kinds.size() - 9, withChildren, "nodes holding references");
    }

    @Test
    void theFiller_refusesAComponentItDoesNotKnow() {
        record Unknown(java.util.Map<String, Ir.Expr> fields) {}
        var f = new Filler();
        AssertionError e = assertThrows(AssertionError.class, () -> f.build(Unknown.class));
        assertTrue(e.getMessage().contains("Unknown.fields"), e.getMessage());
    }
}
