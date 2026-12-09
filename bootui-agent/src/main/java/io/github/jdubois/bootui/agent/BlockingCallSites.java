package io.github.jdubois.bootui.agent;

import java.util.concurrent.atomic.AtomicLong;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The blocking sensor's call-site visit (PLAN-v2 §5.16, M5-5c), applied by the application-methods transformer to the
 * claimed classes: rewrites, in every method with code, each call to {@code Thread.sleep(long)},
 * {@code Thread.sleep(long, int)}, {@code Thread.sleep(Duration)}, {@code TimeUnit.sleep(long)}, and
 * {@code Object.wait()}, {@code wait(long)}, and {@code wait(long, int)} into a static call to the bridge's substitute
 * of the same stack shape ({@code Blocking.sleep}, {@code Blocking.waitOn}, the receiver first), which calls the
 * original.
 */
final class BlockingCallSites {

    /** The bridge class holding the substitutes, by internal name. */
    static final String BRIDGE = "io/github/jdubois/bootui/agent/bridge/Blocking";

    /** Call sites rewritten since the JVM started, for status. */
    static final AtomicLong REWRITTEN = new AtomicLong();

    private BlockingCallSites() {}

    static ClassVisitor wrap(ClassVisitor delegate) {
        return new ClassVisitor(Opcodes.ASM9, delegate) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (mv == null || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    return mv;
                }
                return new Rewriter(mv);
            }
        };
    }

    /** The substitute's descriptor for a call, or {@code null} when the call is not rewritten. */
    static String substitute(int opcode, String owner, String name, String descriptor) {
        if ("sleep".equals(name)) {
            if (opcode == Opcodes.INVOKESTATIC
                    && "java/lang/Thread".equals(owner)
                    && ("(J)V".equals(descriptor)
                            || "(JI)V".equals(descriptor)
                            || "(Ljava/time/Duration;)V".equals(descriptor))) {
                return descriptor;
            }
            if (opcode == Opcodes.INVOKEVIRTUAL
                    && "java/util/concurrent/TimeUnit".equals(owner)
                    && "(J)V".equals(descriptor)) {
                return "(Ljava/util/concurrent/TimeUnit;J)V";
            }
            return null;
        }
        if ("wait".equals(name)
                && (opcode == Opcodes.INVOKEVIRTUAL
                        || opcode == Opcodes.INVOKEINTERFACE
                        || opcode == Opcodes.INVOKESPECIAL)
                && ("()V".equals(descriptor) || "(J)V".equals(descriptor) || "(JI)V".equals(descriptor))) {
            return "(Ljava/lang/Object;" + descriptor.substring(1);
        }
        return null;
    }

    /** The bridge method a rewritten call goes to. */
    static String substituteName(String name) {
        return "wait".equals(name) ? "waitOn" : "sleep";
    }

    static final class Rewriter extends MethodVisitor {

        Rewriter(MethodVisitor delegate) {
            super(Opcodes.ASM9, delegate);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            String replaced = substitute(opcode, owner, name, descriptor);
            if (replaced == null) {
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                return;
            }
            REWRITTEN.incrementAndGet();
            super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, substituteName(name), replaced, false);
        }
    }
}
