package ua.zentix.almighty.script;

import groovy.lang.GroovyObject;
import groovy.lang.GroovySystem;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import groovy.lang.MetaClassRegistry;
import groovy.lang.MetaMethod;
import groovy.lang.MetaProperty;
import groovy.lang.MissingMethodException;
import groovy.lang.MissingPropertyException;
import org.codehaus.groovy.reflection.CachedClass;
import org.codehaus.groovy.reflection.CachedMethod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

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

    static void install() {
        MetaClassRegistry registry = GroovySystem.getMetaClassRegistry();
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
        } catch (LinkageError | RuntimeException e) {
            return Partial.of(type, registry);
        }
    }

    /**
     * What can be read of a class Groovy cannot read whole: the methods of each superclass and interface Java lists, the
     * properties they make, and public fields. Anything else says which class cannot be listed, why, and the way to it.
     */
    private static final class Partial extends MetaClassImpl {
        private static final Object[] NONE = {};
        /** Why members are missing: the class Java cannot list and its error; null when every class was listed. */
        private String unlisted;

        /** With its constructors. */
        private Partial(MetaClassRegistry registry, Class<?> type) {
            super(registry, type);
        }

        /** Without: a constructor names a missing class. */
        private Partial(Class<?> type) {
            super(type);
        }

        static Partial of(Class<?> type, MetaClassRegistry registry) {
            try {
                return new Partial(registry, type);
            } catch (LinkageError | RuntimeException e) {
                return new Partial(type);
            }
        }

        @Override
        protected synchronized void reinitialize() {
            try {
                super.reinitialize();
            } catch (LinkageError | RuntimeException e) {
                // It stopped at the first class it could not read: index the others.
                List<CachedClass> classes = new ArrayList<>(theCachedClass.getInterfaces());
                classes.addAll(getSuperClasses());
                for (CachedClass c : classes) index(c);
                setInitialized(true);
            }
        }

        private void index(CachedClass c) {
            try {
                // Asked of Java itself: Groovy's own list is silently empty after a LinkageError.
                c.getTheClass().getDeclaredMethods();
                boolean contract = c.isInterface() && c != theCachedClass;
                for (CachedMethod m : c.getMethods()) {
                    if (contract ? m.isPublic() && !m.isStatic() : !m.isPrivate()) addMetaMethodToIndex(m, metaMethodIndex.getHeader(theClass));
                }
            } catch (LinkageError | RuntimeException e) {
                unlisted = "Java cannot list the methods of " + c.getName() + " on this server: one names a class missing here (" + e
                        + "). Inherited and interface methods and public fields work; call one of its own by its exact types:"
                        + " java.lang.invoke.MethodHandles.publicLookup().findVirtual(<class>, '<name>',"
                        + " java.lang.invoke.MethodType.methodType(<return class>, <argument classes>)).invokeWithArguments(object, <arguments>)";
            }
            for (MetaMethod m : c.getNewMetaMethods()) addMetaMethodToIndex(m, metaMethodIndex.getHeader(theClass));
        }

        private String missing(String text) {
            return unlisted == null ? text : text + ". " + unlisted;
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Object invokeMethod(Class sender, Object object, String name, Object[] arguments, boolean toSuper, boolean inside) {
            try {
                return super.invokeMethod(sender, object, name, arguments, toSuper, inside);
            } catch (LinkageError | RuntimeException e) {
                // A method that was found threw it; for one that was not, Groovy's last search lists the class again and fails.
                if (getMetaMethod(name, arguments) != null) throw e;
                throw new Missing(name, theClass, arguments, object instanceof Class);
            }
        }

        @Override
        public Object invokeStaticMethod(Object object, String name, Object[] arguments) {
            try {
                return super.invokeStaticMethod(object, name, arguments);
            } catch (MissingMethodException e) {
                if (e.getType() != theClass || !name.equals(e.getMethod())) throw e;
                throw new Missing(name, theClass, arguments, true);
            }
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Object getProperty(Class sender, Object object, String name, boolean useSuper, boolean inside) {
            if (!isMap && !(object instanceof Class)) {
                for (Class<?> kind : new Class<?>[]{Object.class, boolean.class}) {
                    MetaMethod getter = getMetaMethod(MetaProperty.getGetterName(name, kind), NONE);
                    if (getter != null) return getter.doMethodInvoke(object, NONE);
                }
            }
            Field field = field(object, name);
            try {
                return field != null ? field.get(object) : super.getProperty(sender, object, name, useSuper, inside);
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
                else super.setProperty(sender, object, name, value, useSuper, inside);
            } catch (IllegalAccessException | MissingPropertyException e) {
                throw noProperty(name);
            }
        }

        private MissingPropertyException noProperty(String name) {
            return new MissingPropertyException(missing("No such property: " + name + " for class: " + theClass.getName()), name, theClass);
        }

        /** A public field (a static one on the class itself), or null. */
        private Field field(Object object, String name) {
            if (isMap) return null;
            try {
                Field f = theClass.getField(name);
                return Modifier.isStatic(f.getModifiers()) || !(object instanceof Class) ? f : null;
            } catch (NoSuchFieldException | LinkageError | RuntimeException e) {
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
