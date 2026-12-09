package io.github.jdubois.bootui.agent;

import io.github.jdubois.bootui.agent.bridge.SideEffects;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.RecordComponentVisitor;

/**
 * Resettable ASM {@link ClassFileTransformer} replacing Byte Buddy's {@code AgentBuilder} and
 * {@code ResettableClassFileTransformer} (PLAN-v2 D32): ignores classes by binary name before parsing bytes, reads
 * lightweight header metadata without loading any class, never uses {@code ClassWriter.COMPUTE_FRAMES}, grants JPMS
 * read edges to the bootstrap bridge, and retransforms in batches of 64 split down to one class on failure.
 */
class AgentTransformer implements ClassFileTransformer {

    static final int BATCH_SIZE = 64;

    @FunctionalInterface
    interface TypeMatcher {
        boolean matches(
                ClassMetadata meta,
                ClassLoader loader,
                Module module,
                Class<?> classBeingRedefined,
                ProtectionDomain domain);
    }

    @FunctionalInterface
    interface BytecodeTransform {
        ClassVisitor wrap(
                ClassMetadata meta, ClassLoader loader, Module module, ProtectionDomain domain, ClassVisitor writer);
    }

    interface TransformListener {
        default void onDiscovery(String binaryName, ClassLoader loader, Module module, boolean loaded) {}

        default void onTransformed(ClassMetadata meta, ClassLoader loader, Module module, boolean loaded) {}

        default void onIgnored(ClassMetadata meta, ClassLoader loader, Module module, boolean loaded) {}

        default void onError(String binaryName, ClassLoader loader, Module module, boolean loaded, Throwable error) {}

        default void onComplete(String binaryName, ClassLoader loader, Module module, boolean loaded) {}
    }

    @FunctionalInterface
    interface RedefinitionListener {
        void onSingleClassError(Class<?> type, Throwable error);
    }

    record MethodHeader(int access, String name, String descriptor) {
        boolean isMethod() {
            return !"<init>".equals(name) && !"<clinit>".equals(name);
        }

        boolean isConstructor() {
            return "<init>".equals(name);
        }

        boolean isAbstract() {
            return (access & Opcodes.ACC_ABSTRACT) != 0;
        }

        boolean isNative() {
            return (access & Opcodes.ACC_NATIVE) != 0;
        }

        boolean isStatic() {
            return (access & Opcodes.ACC_STATIC) != 0;
        }

        boolean isSynthetic() {
            return (access & Opcodes.ACC_SYNTHETIC) != 0;
        }

        boolean isBridge() {
            return (access & Opcodes.ACC_BRIDGE) != 0;
        }

        boolean isPublic() {
            return (access & Opcodes.ACC_PUBLIC) != 0;
        }

        boolean isProtected() {
            return (access & Opcodes.ACC_PROTECTED) != 0;
        }

        boolean isPrivate() {
            return (access & Opcodes.ACC_PRIVATE) != 0;
        }
    }

    static final class ClassMetadata {
        final int version;
        final int access;
        final String internalName;
        final String binaryName;
        final String superInternalName;
        final String[] interfaces;
        final Set<String> annotations;
        final Set<String> recordComponents;
        final Map<String, String> fieldDescriptors;
        final List<MethodHeader> methods;

        private ClassMetadata(
                int version,
                int access,
                String internalName,
                String superInternalName,
                String[] interfaces,
                Set<String> annotations,
                Set<String> recordComponents,
                Map<String, String> fieldDescriptors,
                List<MethodHeader> methods) {
            this.version = version;
            this.access = access;
            this.internalName = internalName;
            this.binaryName = internalName.replace('/', '.');
            this.superInternalName = superInternalName;
            this.interfaces = interfaces == null ? new String[0] : interfaces;
            this.annotations = annotations;
            this.recordComponents = recordComponents;
            this.fieldDescriptors = fieldDescriptors;
            this.methods = methods;
        }

        boolean isInterface() {
            return (access & Opcodes.ACC_INTERFACE) != 0;
        }

        boolean isSynthetic() {
            return (access & Opcodes.ACC_SYNTHETIC) != 0;
        }

        boolean isRecord() {
            return (access & Opcodes.ACC_RECORD) != 0;
        }

        static ClassMetadata fromLoadedClass(Class<?> type) {
            int access = type.getModifiers();
            if (type.isRecord()) {
                access |= Opcodes.ACC_RECORD;
            }
            Class<?> superclass = type.getSuperclass();
            return new ClassMetadata(
                    Opcodes.V17,
                    access,
                    type.getName().replace('.', '/'),
                    superclass == null ? null : superclass.getName().replace('.', '/'),
                    new String[0],
                    Collections.emptySet(),
                    Collections.emptySet(),
                    Collections.emptyMap(),
                    Collections.emptyList());
        }

        static ClassMetadata read(byte[] bytes) {
            int[] header = new int[2];
            String[] names = new String[2];
            String[][] ifaces = new String[1][];
            Set<String> annotations = new HashSet<>();
            Set<String> recordComponents = new HashSet<>();
            Map<String, String> fields = new HashMap<>();
            List<MethodHeader> methods = new ArrayList<>();

            ClassReader reader = new ClassReader(bytes);
            reader.accept(
                    new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(
                                int version,
                                int access,
                                String name,
                                String signature,
                                String superName,
                                String[] interfaces) {
                            header[0] = version;
                            header[1] = access;
                            names[0] = name;
                            names[1] = superName;
                            ifaces[0] = interfaces;
                        }

                        @Override
                        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                            if (descriptor != null && descriptor.startsWith("L") && descriptor.endsWith(";")) {
                                annotations.add(descriptor
                                        .substring(1, descriptor.length() - 1)
                                        .replace('/', '.'));
                            }
                            return null;
                        }

                        @Override
                        public RecordComponentVisitor visitRecordComponent(
                                String name, String descriptor, String signature) {
                            recordComponents.add(name);
                            return null;
                        }

                        @Override
                        public FieldVisitor visitField(
                                int access, String name, String descriptor, String signature, Object value) {
                            fields.put(name, descriptor);
                            return null;
                        }

                        @Override
                        public MethodVisitor visitMethod(
                                int access, String name, String descriptor, String signature, String[] exceptions) {
                            methods.add(new MethodHeader(access, name, descriptor));
                            return null;
                        }
                    },
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return new ClassMetadata(
                    header[0],
                    header[1],
                    names[0],
                    names[1],
                    ifaces[0],
                    annotations,
                    recordComponents,
                    fields,
                    methods);
        }
    }

    static final class Builder {
        private final TransformStats stats;
        private Predicate<String> ignoreByName = name -> false;
        private TypeMatcher typeMatcher = (meta, loader, module, redefined, domain) -> true;
        private BytecodeTransform transform = (meta, loader, module, domain, writer) -> writer;
        private Instrumentation instrumentation;
        private Class<?> readEdgeTarget;
        private final List<String> preloadPlatformTypes = new ArrayList<>();
        private final List<TransformListener> listeners = new ArrayList<>();
        private final List<RedefinitionListener> redefinitionListeners = new ArrayList<>();

        Builder(TransformStats stats) {
            this.stats = stats;
        }

        Builder ignoreByName(Predicate<String> predicate) {
            this.ignoreByName = predicate;
            return this;
        }

        Builder type(TypeMatcher matcher) {
            this.typeMatcher = matcher;
            return this;
        }

        Builder transform(BytecodeTransform bytecodeTransform) {
            this.transform = bytecodeTransform;
            return this;
        }

        Builder assureReadEdgeTo(Instrumentation inst, Class<?> target) {
            this.instrumentation = inst;
            this.readEdgeTarget = target;
            return this;
        }

        /**
         * Ensures known JDK/platform hook types finish defining before {@code getAllLoadedClasses()} snapshots loaded
         * classes: if another thread started loading one just before {@code addTransformer}, {@code Class.forName}
         * waits on HotSpot's {@code SystemDictionary} placeholder until definition finishes, so {@code
         * selectLoadedClasses} retransforms it; if not yet loaded, loading it now runs through {@code transform} once.
         */
        Builder ensurePlatformTypesLoaded(Iterable<String> binaryNames) {
            if (binaryNames != null) {
                for (String binaryName : binaryNames) {
                    if (binaryName != null && isPlatformOrBootType(binaryName)) {
                        this.preloadPlatformTypes.add(binaryName);
                    }
                }
            }
            return this;
        }

        private static boolean isPlatformOrBootType(String binaryName) {
            return binaryName.startsWith("java.")
                    || binaryName.startsWith("javax.")
                    || binaryName.startsWith("sun.")
                    || binaryName.startsWith("com.sun.")
                    || binaryName.startsWith("jdk.");
        }

        Builder listener(TransformListener listener) {
            if (listener != null) {
                this.listeners.add(listener);
            }
            return this;
        }

        Builder redefinitionListener(RedefinitionListener listener) {
            if (listener != null) {
                this.redefinitionListeners.add(listener);
            }
            return this;
        }

        AgentTransformer make() {
            return new AgentTransformer(
                    stats,
                    ignoreByName,
                    typeMatcher,
                    transform,
                    instrumentation,
                    readEdgeTarget,
                    preloadPlatformTypes,
                    listeners,
                    redefinitionListeners);
        }
    }

    private final TransformStats stats;
    private final Predicate<String> ignoreByName;
    private final TypeMatcher typeMatcher;
    private final BytecodeTransform transform;
    private volatile Instrumentation instrumentation;
    private final Class<?> readEdgeTarget;
    private final List<String> preloadPlatformTypes;
    private final List<TransformListener> listeners;
    private final List<RedefinitionListener> redefinitionListeners;
    private final Set<String> touchedTypes = ConcurrentHashMap.newKeySet();

    private AgentTransformer(
            TransformStats stats,
            Predicate<String> ignoreByName,
            TypeMatcher typeMatcher,
            BytecodeTransform transform,
            Instrumentation instrumentation,
            Class<?> readEdgeTarget,
            List<String> preloadPlatformTypes,
            List<TransformListener> listeners,
            List<RedefinitionListener> redefinitionListeners) {
        this.stats = stats;
        this.ignoreByName = ignoreByName;
        this.typeMatcher = typeMatcher;
        this.transform = transform;
        this.instrumentation = instrumentation;
        this.readEdgeTarget = readEdgeTarget;
        this.preloadPlatformTypes = List.copyOf(preloadPlatformTypes);
        this.listeners = List.copyOf(listeners);
        this.redefinitionListeners = List.copyOf(redefinitionListeners);
    }

    @Override
    public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
        Module module = classBeingRedefined != null
                ? classBeingRedefined.getModule()
                : (loader != null ? loader.getUnnamedModule() : null);
        return transform(module, loader, className, classBeingRedefined, protectionDomain, classfileBuffer);
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
        if (className == null && classBeingRedefined == null) {
            return null;
        }
        String binaryName = className != null ? className.replace('/', '.') : classBeingRedefined.getName();
        boolean loaded = classBeingRedefined != null;
        SideEffects.agentWork(true);
        try {
            for (TransformListener listener : listeners) {
                listener.onDiscovery(binaryName, loader, module, loaded);
            }
            if (ignoreByName.test(binaryName)) {
                return null;
            }
            ClassMetadata meta = ClassMetadata.read(classfileBuffer);
            if (!typeMatcher.matches(meta, loader, module, classBeingRedefined, protectionDomain)) {
                for (TransformListener listener : listeners) {
                    listener.onIgnored(meta, loader, module, loaded);
                }
                return null;
            }
            Instrumentation inst = this.instrumentation;
            if (inst != null && readEdgeTarget != null) {
                assureReadEdge(inst, module, readEdgeTarget);
            }
            ClassWriter writer = new ClassWriter(0);
            ClassVisitor visitor = transform.wrap(meta, loader, module, protectionDomain, writer);
            if (visitor == null) {
                return null;
            }
            new ClassReader(classfileBuffer).accept(visitor, ClassReader.EXPAND_FRAMES);
            byte[] result = writer.toByteArray();
            touchedTypes.add(binaryName);
            stats.recordTransformed(binaryName, loaded);
            for (TransformListener listener : listeners) {
                listener.onTransformed(meta, loader, module, loaded);
            }
            return result;
        } catch (Throwable error) {
            stats.recordError(binaryName, error);
            for (TransformListener listener : listeners) {
                listener.onError(binaryName, loader, module, loaded, error);
            }
            return null;
        } finally {
            try {
                for (TransformListener listener : listeners) {
                    listener.onComplete(binaryName, loader, module, loaded);
                }
            } finally {
                SideEffects.agentWork(false);
            }
        }
    }

    AgentTransformer installOn(Instrumentation inst) {
        this.instrumentation = inst;
        try {
            inst.addTransformer(this, true);
        } catch (Throwable ex) {
            throw new IllegalStateException("Could not install class file transformer", ex);
        }
        ensurePlatformTypesLoaded();
        List<Class<?>> candidates = selectLoadedClasses(inst, false);
        Retransformations.retransformBatches(inst, candidates, redefinitionListeners);
        return this;
    }

    private void ensurePlatformTypesLoaded() {
        if (preloadPlatformTypes.isEmpty()) {
            return;
        }
        ClassLoader platform = ClassLoader.getPlatformClassLoader();
        for (String name : preloadPlatformTypes) {
            try {
                Class.forName(name, false, platform);
            } catch (Throwable ignored) {
                try {
                    Class.forName(name, false, null);
                } catch (Throwable alsoIgnored) {
                    // Optional or version-specific JDK type not present on this release.
                }
            }
        }
    }

    boolean reset(Instrumentation inst, boolean retransform, RedefinitionListener... extraListeners) {
        boolean removed = inst.removeTransformer(this);
        if (!removed || !retransform) {
            return removed;
        }
        List<RedefinitionListener> allListeners = new ArrayList<>(redefinitionListeners);
        if (extraListeners != null) {
            Collections.addAll(allListeners, extraListeners);
        }
        List<Class<?>> candidates = selectLoadedClasses(inst, true);
        Retransformations.retransformBatches(inst, candidates, allListeners);
        return true;
    }

    private List<Class<?>> selectLoadedClasses(Instrumentation inst, boolean forReset) {
        List<Class<?>> selected = new ArrayList<>();
        Class<?>[] loaded = inst.getAllLoadedClasses();
        if (loaded == null) {
            return selected;
        }
        for (Class<?> type : loaded) {
            if (type == null || type.isArray() || type.isPrimitive()) {
                continue;
            }
            String binaryName = type.getName();
            if (binaryName.indexOf('/') >= 0) {
                continue;
            }
            if (touchedTypes.contains(binaryName)) {
                if (forReset && inst.isModifiableClass(type)) {
                    selected.add(type);
                }
                continue;
            }
            if (ignoreByName.test(binaryName)) {
                continue;
            }
            if (!inst.isModifiableClass(type)) {
                continue;
            }
            ClassMetadata meta = ClassMetadata.fromLoadedClass(type);
            ProtectionDomain domain;
            try {
                domain = type.getProtectionDomain();
            } catch (Throwable ignored) {
                domain = null;
            }
            if (typeMatcher.matches(meta, type.getClassLoader(), type.getModule(), type, domain)) {
                selected.add(type);
            } else if (!forReset) {
                for (TransformListener listener : listeners) {
                    listener.onIgnored(meta, type.getClassLoader(), type.getModule(), true);
                }
            }
        }
        return selected;
    }

    private static void assureReadEdge(Instrumentation inst, Module module, Class<?> target) {
        if (module == null || !module.isNamed()) {
            return;
        }
        Module targetModule = target.getModule();
        if (!module.canRead(targetModule)) {
            try {
                inst.redefineModule(
                        module,
                        Collections.singleton(targetModule),
                        Collections.emptyMap(),
                        Collections.emptyMap(),
                        Collections.emptySet(),
                        Collections.emptyMap());
            } catch (Throwable ignored) {
                // Best effort when a mocked Instrumentation or restricted module rejects redefineModule.
            }
        }
    }

    static byte[] readClassBytes(ClassLoader loader, String binaryName) {
        String resource = binaryName.replace('.', '/') + ".class";
        try (InputStream stream = loader != null
                ? loader.getResourceAsStream(resource)
                : ClassLoader.getSystemResourceAsStream(resource)) {
            return stream == null ? null : stream.readAllBytes();
        } catch (IOException unreadable) {
            return null;
        }
    }
}
