package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.Handle;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.utility.OpenedClassReader;
import org.junit.jupiter.api.Test;

/** Every retransformation of the agent goes through {@link Retransformations}, and so waits for the others. */
class RetransformationsTests {

    private static final String HELPER = "io/github/jdubois/bootui/agent/Retransformations";

    @Test
    void onlyTheHelperRetransformsClasses() throws IOException, URISyntaxException {
        Map<String, TreeSet<String>> callers = retransformingCalls();

        // The scan finds the helper's own calls: an empty result would prove nothing.
        assertThat(callers.get(HELPER))
                .contains(
                        "AgentBuilder.installOn",
                        "Instrumentation.retransformClasses",
                        "ResettableClassFileTransformer.reset");
        assertThat(callers.keySet()).containsExactly(HELPER);
    }

    @Test
    void aMethodReferenceCountsAsACall() throws IOException {
        String fixture = MethodReference.class.getName().replace('.', '/') + ".class";
        byte[] bytes;
        try (InputStream in = RetransformationsTests.class.getClassLoader().getResourceAsStream(fixture)) {
            assertThat(in).as(fixture).isNotNull();
            bytes = in.readAllBytes();
        }

        // No invokeinterface: the method handle in the invokedynamic's bootstrap arguments is the only trace.
        assertThat(calls(bytes)).containsExactly("Instrumentation.retransformClasses");
    }

    /** Class name to the retransforming methods it calls, for every class the agent compiles. */
    private static Map<String, TreeSet<String>> retransformingCalls() throws IOException, URISyntaxException {
        Path classes = Paths.get(Retransformations.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        List<Path> files;
        try (Stream<Path> walk = Files.walk(classes)) {
            files = walk.filter(file -> file.toString().endsWith(".class")).collect(Collectors.toList());
        }
        Map<String, TreeSet<String>> callers = new TreeMap<String, TreeSet<String>>();
        for (Path file : files) {
            byte[] bytes = Files.readAllBytes(file);
            List<String> calls = calls(bytes);
            if (!calls.isEmpty()) {
                callers.computeIfAbsent(outer(OpenedClassReader.of(bytes).getClassName()), key -> new TreeSet<String>())
                        .addAll(calls);
            }
        }
        return callers;
    }

    /** The retransforming methods a class file calls or references. */
    private static List<String> calls(byte[] bytes) {
        List<String> calls = new ArrayList<String>();
        OpenedClassReader.of(bytes).accept(new Calls(calls), ClassReader.SKIP_DEBUG);
        return calls;
    }

    private static String outer(String type) {
        int nested = type.indexOf('$');
        return nested < 0 ? type : type.substring(0, nested);
    }

    private static final class Calls extends ClassVisitor {

        private final List<String> calls;

        Calls(List<String> calls) {
            super(OpenedClassReader.ASM_API);
            this.calls = calls;
        }

        @Override
        public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
            return new MethodVisitor(OpenedClassReader.ASM_API) {
                @Override
                public void visitMethodInsn(
                        int opcode, String owner, String method, String methodDescriptor, boolean isInterface) {
                    record(owner, method);
                }

                // A method reference leaves no call instruction: its target is a handle among the bootstrap arguments.
                @Override
                public void visitInvokeDynamicInsn(
                        String method, String methodDescriptor, Handle bootstrap, Object... arguments) {
                    record(bootstrap);
                    for (Object argument : arguments) {
                        record(argument);
                    }
                }

                @Override
                public void visitLdcInsn(Object value) {
                    record(value);
                }
            };
        }

        private void record(Object constant) {
            if (constant instanceof Handle) {
                Handle handle = (Handle) constant;
                record(handle.getOwner(), handle.getName());
            }
        }

        private void record(String owner, String method) {
            if (owner.equals("java/lang/instrument/Instrumentation")
                    && (method.equals("retransformClasses") || method.equals("redefineClasses"))) {
                calls.add("Instrumentation." + method);
            } else if (owner.startsWith("net/bytebuddy/agent/builder/AgentBuilder") && method.startsWith("installOn")) {
                calls.add("AgentBuilder." + method);
            } else if (owner.startsWith("net/bytebuddy/agent/builder/ResettableClassFileTransformer")
                    && method.equals("reset")) {
                calls.add("ResettableClassFileTransformer.reset");
            }
        }
    }

    /** A retransformation the scan must see though no instruction calls it. */
    private interface Retransformer {

        void retransform(Class<?>... types) throws UnmodifiableClassException;
    }

    private static final class MethodReference {

        static Retransformer of(Instrumentation instrumentation) {
            return instrumentation::retransformClasses;
        }
    }
}
