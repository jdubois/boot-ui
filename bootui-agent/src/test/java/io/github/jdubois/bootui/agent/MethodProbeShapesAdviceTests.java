package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import io.github.jdubois.bootui.agent.bridge.MethodProbes;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * {@link AgentWeaving#methodProbe} with shapes woven into a class (PLAN-v2 M5-8, D44): an invocation its probe does
 * not record, as advice left behind by an ended probe sees, builds no argument array and boxes nothing, so it
 * allocates nothing.
 */
class MethodProbeShapesAdviceTests {

    @AfterEach
    void reset() throws Exception {
        Method reset = AgentBridge.class.getDeclaredMethod("reset");
        reset.setAccessible(true);
        reset.invoke(null);
    }

    /** An argument array and three boxes per call would be over 10 MB; a little is the measurement's own. */
    static final long LITTLE = 64 * 1024L;

    @Test
    void anUnrecordedInvocationAllocatesNothing() throws Exception {
        Calls calls = weave(AgentWeaving.methodProbe(0, 4242L, true));
        long before = (Long) MethodProbes.status().get("adviceCalls");

        long allocated = allocated(calls);

        assertThat((Long) MethodProbes.status().get("adviceCalls") - before).isEqualTo(220_000L);
        assertThat(allocated).isLessThan(LITTLE);
    }

    @Test
    void theMeasurementSeesAnAdviceThatReadsItsArgumentsEveryTime() throws Exception {
        AgentWeaving.MethodStep eager = (meta, method, downstream) -> new MethodVisitor(Opcodes.ASM9, downstream) {
            @Override
            public void visitCode() {
                super.visitCode();
                Type[] types = Type.getArgumentTypes(method.descriptor());
                int[] slots = AgentWeaving.computeArgSlots(method.isStatic(), method.descriptor());
                AgentWeaving.pushInt(mv, types.length);
                mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
                for (int i = 0; i < types.length; i++) {
                    mv.visitInsn(Opcodes.DUP);
                    AgentWeaving.pushInt(mv, i);
                    AgentWeaving.loadAndBox(mv, types[i], slots[i]);
                    mv.visitInsn(Opcodes.AASTORE);
                }
                mv.visitFieldInsn(Opcodes.PUTSTATIC, Type.getInternalName(Eager.class), "last", "[Ljava/lang/Object;");
                AgentWeaving.pushInt(mv, 0);
                AgentWeaving.pushLong(mv, 4242L);
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        "io/github/jdubois/bootui/agent/bridge/MethodProbes",
                        "enter",
                        "(IJ)J",
                        false);
                mv.visitInsn(Opcodes.POP2);
            }

            @Override
            public void visitMaxs(int maxStack, int maxLocals) {
                super.visitMaxs(Math.max(maxStack, 8), maxLocals);
            }
        };
        assertThat(allocated(weave(eager))).isGreaterThan(LITTLE * 10);
    }

    private Calls weave(AgentWeaving.MethodStep step) throws Exception {
        byte[] original = AgentTransformer.readClassBytes(getClass().getClassLoader(), Target.class.getName());
        AgentTransformer.ClassMetadata meta = AgentTransformer.ClassMetadata.read(original);
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(original)
                .accept(
                        AgentWeaving.onMethods(m -> "sum".equals(m.name()), step)
                                .apply(meta, writer),
                        ClassReader.EXPAND_FRAMES);
        byte[] wovenBytes = writer.toByteArray();
        ClassLoader child = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (Target.class.getName().equals(name)) {
                    Class<?> found = findLoadedClass(name);
                    if (found == null) {
                        found = defineClass(name, wovenBytes, 0, wovenBytes.length);
                    }
                    return found;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> woven = child.loadClass(Target.class.getName());
        assertThat(woven.getMethod("sum", long.class, double.class, int.class).getDeclaringClass())
                .isSameAs(woven);
        return (Calls) woven.getDeclaredConstructor().newInstance();
    }

    private static long allocated(Calls calls) {
        long checksum = calls.loop(20_000);
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        long allocated = threads.getThreadAllocatedBytes(id);
        checksum += calls.loop(200_000);
        allocated = threads.getThreadAllocatedBytes(id) - allocated;
        assertThat(checksum).isPositive();
        return allocated;
    }

    public static final class Eager {
        public static volatile Object[] last;
    }

    /** The woven class's calls, declared apart so the caller never loads the original class's copy of them. */
    public interface Calls {
        long loop(int times);
    }

    /** The woven class: primitive arguments and a primitive return, which the advice would box if it read them. */
    public static class Target implements Calls {

        public double sum(long a, double b, int c) {
            return a + b + c;
        }

        @Override
        public long loop(int times) {
            double total = 0;
            for (int i = 0; i < times; i++) {
                total += sum(i * 1_000_003L, i * 0.5d, i);
            }
            return (long) total;
        }
    }
}
