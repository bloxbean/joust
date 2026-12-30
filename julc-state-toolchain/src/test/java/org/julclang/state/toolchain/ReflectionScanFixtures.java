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

    /** #286 review F5: Class.arrayType and getSigners (registration-checked in the image) and loading a class by name. */
    static final class ArrayAndLoading {
        static Class<?> array(Class<?> c) {
            return c.arrayType();
        }

        static Object[] signers(Class<?> c) {
            return c.getSigners();
        }

        static Class<?> load(ClassLoader loader, String name) throws ClassNotFoundException {
            return loader.loadClass(name);
        }
    }

    /** #286 review F6: a permitted member (getRecordComponents) used in the permitted method and once more elsewhere. */
    static final class PermittedTwice {
        static int walk(Object o, String site) {
            return o.getClass().getRecordComponents().length + site.length();
        }

        static int other(Object o) {
            return o.getClass().getRecordComponents().length;
        }
    }

    /** #286 review F10: a reflective member as a method reference, its return type widened (an invokedynamic argument). */
    static final class MethodReference {
        static java.util.function.Supplier<Object[]> components(Class<?> c) {
            return c::getRecordComponents;
        }
    }

    /** #286 review F10: the permitted call in walk, and the same member as a method reference in another method. */
    static final class PermittedAndReferenced {
        static int walk(Object o, String site) {
            return o.getClass().getRecordComponents().length + site.length();
        }

        static java.util.function.Supplier<Object[]> other() {
            return Pair.class::getRecordComponents;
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

            int arrayType() {
                return 3;
            }

            int getSigners() {
                return 4;
            }

            int loadClass(String name) {
                return 5;
            }
        }

        static int count() {
            Lookalike l = Lookalike.forName("x");
            return l.getRecordComponents() + l.getFields() + l.getDeclaredMethods() + l.arrayType() + l.getSigners() + l.loadClass("x")
                    + Pair.class.getSimpleName().length();
        }
    }
}

/** #286 review F7: a type named only in descriptors (a field's type, the field reference reading it), never by a class entry. */
final class DescriptorTarget {
}

final class DescriptorDirect {
    DescriptorTarget target;

    Object get() {
        return target;
    }
}

/** Reaches DescriptorTarget only through DescriptorDirect, itself named only in descriptors here. */
final class DescriptorTransitive {
    DescriptorDirect direct;

    Object get() {
        return direct;
    }
}
