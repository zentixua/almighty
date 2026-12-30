package ua.zentix.almighty.script;

import groovy.lang.GroovyObject;
import groovy.lang.GroovyRuntimeException;
import groovy.lang.GroovySystem;
import groovy.lang.MetaBeanProperty;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import groovy.lang.MetaClassRegistry;
import groovy.lang.MetaMethod;
import groovy.lang.MetaProperty;
import groovy.lang.MissingMethodException;
import groovy.lang.MissingPropertyException;
import org.codehaus.groovy.reflection.CachedClass;
import org.codehaus.groovy.reflection.CachedMethod;
import org.codehaus.groovy.reflection.ReflectionCache;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * How scripts read Java classes: Groovy's own extension point ({@link MetaClassRegistry.MetaClassCreationHandle}), global
 * to the Groovy copy, so it only adds to what Groovy does. A class Groovy reads is left to it, except the classes that
 * write files ({@link LiveRegions}). One it cannot read gets {@link Partial}: on a server a mod's class may name a
 * client-only class in a signature (Java then lists none of its methods), and Mixin answers Groovy's lookup of
 * {@code <Interface>BeanInfo} with an error rather than "not found"; Groovy gives up on the whole class either way, and
 * the script saw that error instead of its own mistake.
 */
final class ScriptMetaClasses extends MetaClassRegistry.MetaClassCreationHandle {
    private final MetaClassRegistry.MetaClassCreationHandle before;

    private ScriptMetaClasses(MetaClassRegistry.MetaClassCreationHandle before) {
        this.before = before;
    }

    /**
     * With the first compile, not as a class is loaded: a logger that prints a stack trace loads the classes in it by name, from
     * whatever loader answers, and a second copy of ours would take the place of the one in use.
     */
    static synchronized void install() {
        MetaClassRegistry registry = GroovySystem.getMetaClassRegistry();
        if (registry.getMetaClassCreationHandler() instanceof ScriptMetaClasses) return;
        registry.setMetaClassCreationHandle(new ScriptMetaClasses(registry.getMetaClassCreationHandler()));
    }

    @Override
    @SuppressWarnings("rawtypes")
    protected MetaClass createNormalMetaClass(Class type, MetaClassRegistry registry) {
        MetaClass read = read(type, registry);
        return LiveRegions.writes(type) ? new LiveRegions(read) : read;
    }

    private MetaClass read(Class<?> type, MetaClassRegistry registry) {
        // A script's own classes: an error in reading one is the script's.
        if (GroovyObject.class.isAssignableFrom(type)) return before.create(type, registry);
        try {
            MetaClass normal = before.create(type, registry);
            normal.initialize();
            return normal;
        } catch (RuntimeException | Error e) {
            unread(e);
            return Partial.of(type, registry);
        }
    }

    /** A class loader refuses a class with an error of its own kind (Mixin's is a plain Error); only the JVM's trouble goes on. */
    private static void unread(Throwable e) {
        if (e instanceof VirtualMachineError trouble) throw trouble;
    }

    /**
     * What can be read of a class Groovy cannot read whole: the methods of each superclass and interface Java lists, the
     * properties they make, and public fields. Anything else says which class cannot be listed, why, and the way to it.
     */
    private static final class Partial extends MetaClassImpl {
        private static final Object[] NONE = {};
        /** The class read; {@link #theClass} is its nearest superclass Groovy can start from, itself as a rule. */
        private final Class<?> type;
        /** Why members are missing: the class Java cannot list and its error; null when every class was listed. */
        private String unlisted;

        /** With the constructors. */
        private Partial(Class<?> type, MetaClassRegistry registry) {
            super(registry, type);
            this.type = type;
        }

        /** Without: a constructor names a missing class, or {@code base} is not the class itself. */
        private Partial(Class<?> type, Class<?> base) {
            super(base);
            this.type = type;
        }

        static Partial of(Class<?> type, MetaClassRegistry registry) {
            try {
                return new Partial(type, registry);
            } catch (RuntimeException | Error e) {
                unread(e);
            }
            // Groovy lists an abstract class or interface already to know the class: one it cannot list leaves the classes above.
            for (Class<?> base = type; base != null; base = base.getSuperclass()) {
                try {
                    return new Partial(type, base);
                } catch (RuntimeException | Error e) {
                    unread(e);
                }
            }
            return new Partial(type, Object.class);
        }

        @Override
        protected synchronized void reinitialize() {
            boolean whole = theClass == type;
            try {
                super.reinitialize();
            } catch (RuntimeException | Error e) {
                unread(e);
                whole = false;
            }
            if (whole) return;
            // It stopped at the first class it could not read: index the others, a class after what it inherits.
            Set<Class<?>> classes = new LinkedHashSet<>();
            above(type, classes);
            for (Class<?> c : classes) index(c);
            setInitialized(true);
        }

        private static void above(Class<?> c, Set<Class<?>> out) {
            if (c.getSuperclass() != null) above(c.getSuperclass(), out);
            for (Class<?> i : c.getInterfaces()) above(i, out);
            out.add(c);
        }

        private void index(Class<?> c) {
            try {
                // Asked of Java itself: Groovy's own list is silently empty after a LinkageError.
                c.getDeclaredMethods();
            } catch (RuntimeException | Error e) {
                unread(e);
                unlisted = "Java cannot list the methods of " + c.getName() + " on this server: one names a class missing here (" + e
                        + "). Inherited and interface methods and public fields work; call one of its own by its exact types:"
                        + " java.lang.invoke.MethodHandles.publicLookup().findVirtual(<class>, '<name>',"
                        + " java.lang.invoke.MethodType.methodType(<return class>, <argument classes>)).invokeWithArguments(object, <arguments>)";
                return;
            }
            try {
                CachedClass read = ReflectionCache.getCachedClass(c);
                for (CachedMethod m : read.getMethods()) {
                    if (c.isInterface() ? m.isPublic() && !m.isStatic() : !m.isPrivate()) addMetaMethodToIndex(m, metaMethodIndex.getHeader(theClass));
                }
                for (MetaMethod m : read.getNewMetaMethods()) addMetaMethodToIndex(m, metaMethodIndex.getHeader(theClass));
            } catch (RuntimeException | Error e) {
                // Below a class Java cannot list, which says so.
                unread(e);
            }
        }

        /** The class it was made for: a call site asks which class its receivers have, and would look for another without end. */
        @Override
        @SuppressWarnings("rawtypes")
        public Class getTheClass() {
            return type;
        }

        /** Whether the class itself is asked while Groovy could only start above it: then only what every class has is known. */
        private boolean bare(Object object) {
            return theClass != type && object instanceof Class;
        }

        private MetaClass ofClasses() {
            return registry.getMetaClass(Class.class);
        }

        private String missing(String text) {
            return unlisted == null ? text : text + ". " + unlisted;
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Object invokeMethod(Class sender, Object object, String name, Object[] arguments, boolean toSuper, boolean inside) {
            try {
                return bare(object) ? ofClasses().invokeMethod(object, name, arguments)
                        : super.invokeMethod(sender, object, name, arguments, toSuper, inside);
            } catch (RuntimeException | Error e) {
                unread(e);
                // A method that was found threw it; for one that was not, Groovy's last search lists the class again and fails.
                if (getMetaMethod(name, arguments) != null) throw e;
                throw new Missing(name, type, arguments, object instanceof Class);
            }
        }

        @Override
        public Object invokeStaticMethod(Object object, String name, Object[] arguments) {
            try {
                return bare(object) ? ofClasses().invokeMethod(object, name, arguments) : super.invokeStaticMethod(object, name, arguments);
            } catch (MissingMethodException e) {
                if (!name.equals(e.getMethod())) throw e;
                throw new Missing(name, type, arguments, true);
            }
        }

        private MetaMethod getter(String name) {
            MetaMethod get = getMetaMethod(MetaProperty.getGetterName(name, Object.class), NONE);
            return get != null ? get : getMetaMethod(MetaProperty.getGetterName(name, boolean.class), NONE);
        }

        /** {@code hasProperty}. */
        @Override
        public MetaProperty getMetaProperty(String name) {
            MetaMethod getter = getter(name);
            return getter == null ? super.getMetaProperty(name) : new MetaBeanProperty(name, getter.getReturnType(), getter, null);
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Object getProperty(Class sender, Object object, String name, boolean useSuper, boolean inside) {
            if (!isMap && !(object instanceof Class)) {
                MetaMethod getter = getter(name);
                if (getter != null) return getter.doMethodInvoke(object, NONE);
            }
            Field field = field(object, name);
            try {
                if (field != null) return field.get(object);
                return bare(object) ? ofClasses().getProperty(object, name) : super.getProperty(sender, object, name, useSuper, inside);
            } catch (IllegalAccessException | MissingPropertyException e) {
                throw noProperty(name);
            }
        }

        @Override
        @SuppressWarnings("rawtypes")
        public void setProperty(Class sender, Object object, String name, Object value, boolean useSuper, boolean inside) {
            Object[] arguments = {value};
            MetaMethod setter = isMap || object instanceof Class ? null : getMetaMethod(MetaProperty.getSetterName(name), arguments);
            Field field = field(object, name);
            try {
                if (setter != null) setter.doMethodInvoke(object, arguments);
                else if (field != null) field.set(object, org.codehaus.groovy.runtime.typehandling.DefaultTypeTransformation.castToType(value, field.getType()));
                else if (bare(object)) throw noProperty(name);
                else super.setProperty(sender, object, name, value, useSuper, inside);
            } catch (IllegalAccessException | MissingPropertyException e) {
                throw noProperty(name);
            }
        }

        private MissingPropertyException noProperty(String name) {
            return new MissingPropertyException(missing("No such property: " + name + " for class: " + type.getName()), name, type);
        }

        @Override
        public Object invokeConstructor(Object[] arguments) {
            if (theClass == type) return super.invokeConstructor(arguments);
            throw new GroovyRuntimeException(missing("Could not find matching constructor for: " + type.getName()));
        }

        /** A public field (a static one on the class itself), or null. */
        private Field field(Object object, String name) {
            if (isMap) return null;
            try {
                Field f = type.getField(name);
                return Modifier.isStatic(f.getModifiers()) || !(object instanceof Class) ? f : null;
            } catch (NoSuchFieldException e) {
                return null;
            } catch (RuntimeException | Error e) {
                unread(e);
                return null;
            }
        }

        /** Groovy's exception (closures look for it), its text without the suggestions, which list the class again. */
        private final class Missing extends MissingMethodException {
            private static final long serialVersionUID = 1;

            Missing(String name, Class<?> type, Object[] arguments, boolean isStatic) {
                super(name, type, arguments, isStatic);
            }

            @Override
            public String getMessage() {
                return missing("No signature of method: " + (isStatic() ? "static " : "") + getType().getName() + "." + getMethod()
                        + "() is applicable for argument types: (" + org.codehaus.groovy.runtime.FormatHelper.toTypeString(getArguments(), 80) + ")");
            }
        }
    }
}
