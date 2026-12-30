package org.julclang.state.toolchain;

/**
 * Fixtures for {@link EngineReflectionScanTest}'s class-file scan: what it must find (the reflective IR walk that once failed
 * every contract with params in the Aiken engine, a {@code getFields} whose only trace beside the call is a
 * {@code [Ljava/lang/reflect/Field;} descriptor) and what it must not (methods of the same names on another owner).
 */
final class ReflectionScanFixtures {

    private ReflectionScanFixtures() {
    }

    record Pair(int a, int b) {}

    /** The original regression (AikenEmitter.paramsFields before #286): a record's components read by reflection. */
    static final class RecordWalk {
        static int count(Record r) {
            return r.getClass().getRecordComponents().length;
        }
    }

    /** A reflective call the first scan missed: Class.getFields, used only for its length. */
    static final class FieldCount {
        static int count() {
            return Pair.class.getFields().length;
        }
    }

    /** No reflection: methods named as Class's reflective ones, on another owner, with no reflective type in sight. */
    static final class SameNames {
        static final class Lookalike {
            static Lookalike forName(String name) {
                return new Lookalike();
            }

            int getRecordComponents() {
                return 0;
            }

            int getFields() {
                return 1;
            }

            int getDeclaredMethods() {
                return 2;
            }
        }

        static int count() {
            Lookalike l = Lookalike.forName("x");
            return l.getRecordComponents() + l.getFields() + l.getDeclaredMethods() + Pair.class.getSimpleName().length();
        }
    }
}
