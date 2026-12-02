package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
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
            ClassReader reader = OpenedClassReader.of(Files.readAllBytes(file));
            String type = reader.getClassName();
            List<String> calls = new ArrayList<String>();
            reader.accept(new Calls(calls), ClassReader.SKIP_DEBUG);
            if (!calls.isEmpty()) {
                callers.computeIfAbsent(outer(type), key -> new TreeSet<String>())
                        .addAll(calls);
            }
        }
        return callers;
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
                    if (owner.equals("java/lang/instrument/Instrumentation")
                            && (method.equals("retransformClasses") || method.equals("redefineClasses"))) {
                        calls.add("Instrumentation." + method);
                    } else if (owner.startsWith("net/bytebuddy/agent/builder/AgentBuilder")
                            && method.startsWith("installOn")) {
                        calls.add("AgentBuilder." + method);
                    } else if (owner.startsWith("net/bytebuddy/agent/builder/ResettableClassFileTransformer")
                            && method.equals("reset")) {
                        calls.add("ResettableClassFileTransformer.reset");
                    }
                }
            };
        }
    }
}
