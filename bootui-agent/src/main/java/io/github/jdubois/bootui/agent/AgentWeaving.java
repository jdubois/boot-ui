package io.github.jdubois.bootui.agent;

import io.github.jdubois.bootui.agent.AgentTransformer.ClassMetadata;
import io.github.jdubois.bootui.agent.AgentTransformer.MethodHeader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.LocalVariablesSorter;

/**
 * Zero-classloading ASM bytecode weavers for BootUI agent sensors. Never uses {@code ClassWriter.COMPUTE_FRAMES}.
 */
final class AgentWeaving {

    private static final Type THROWABLE_TYPE = Type.getObjectType("java/lang/Throwable");
    private static final String OBJECT_ARRAY_INTERNAL = "java/lang/Object";
    private static final String AGENT_BRIDGE = "io/github/jdubois/bootui/agent/bridge/AgentBridge";
    private static final String METHOD_PROBES = "io/github/jdubois/bootui/agent/bridge/MethodProbes";

    private AgentWeaving() {}

    @FunctionalInterface
    interface ClassStep {
        ClassVisitor apply(ClassMetadata meta, ClassVisitor downstream);
    }

    @FunctionalInterface
    interface MethodStep {
        MethodVisitor wrap(ClassMetadata meta, MethodHeader method, MethodVisitor downstream);
    }

    static final class Arg {
        static final int KIND_THIS = 1;
        static final int KIND_ARG = 2;
        static final int KIND_OPTIONAL_ARG = 3;
        static final int KIND_FIELD = 4;
        static final int KIND_INT_CONST = 5;
        static final int KIND_LONG_CONST = 6;
        static final int KIND_BOOL_CONST = 7;
        static final int KIND_NULL = 8;
        static final int KIND_ENTER_TOKEN = 9;
        static final int KIND_RETURN_VALUE = 10;
        static final int KIND_THROWN = 11;

        static final Arg THIS = new Arg(KIND_THIS, 0, 0L, null);
        static final Arg NULL = new Arg(KIND_NULL, 0, 0L, null);
        static final Arg ENTER_TOKEN = new Arg(KIND_ENTER_TOKEN, 0, 0L, null);
        static final Arg RETURN_VALUE = new Arg(KIND_RETURN_VALUE, 0, 0L, null);
        static final Arg THROWN = new Arg(KIND_THROWN, 0, 0L, null);

        final int kind;
        final int intValue;
        final long longValue;
        final String name;

        private Arg(int kind, int intValue, long longValue, String name) {
            this.kind = kind;
            this.intValue = intValue;
            this.longValue = longValue;
            this.name = name;
        }

        static Arg arg(int index) {
            return new Arg(KIND_ARG, index, 0L, null);
        }

        static Arg optionalArg(int index) {
            return new Arg(KIND_OPTIONAL_ARG, index, 0L, null);
        }

        static Arg field(String fieldName) {
            return new Arg(KIND_FIELD, 0, 0L, fieldName);
        }

        static Arg intConst(int value) {
            return new Arg(KIND_INT_CONST, value, 0L, null);
        }

        static Arg longConst(long value) {
            return new Arg(KIND_LONG_CONST, 0, value, null);
        }

        static Arg boolConst(boolean value) {
            return new Arg(KIND_BOOL_CONST, value ? 1 : 0, 0L, null);
        }
    }

    record BridgeCall(String owner, String name, String descriptor, Arg... args) {}

    static ClassStep onMethods(Predicate<MethodHeader> filter, MethodStep step) {
        return (meta, downstream) -> new ClassVisitor(Opcodes.ASM9, downstream) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (mv == null || "<clinit>".equals(name)) {
                    return mv;
                }
                MethodHeader header = new MethodHeader(access, name, descriptor);
                if (header.isAbstract() || header.isNative() || !filter.test(header)) {
                    return mv;
                }
                return step.wrap(meta, header, mv);
            }
        };
    }

    static MethodStep entryOnly(BridgeCall enter) {
        return (meta, method, downstream) -> {
            if (!fieldsPresent(meta, enter)) {
                return downstream;
            }
            int[] argSlots = computeArgSlots(method.isStatic(), method.descriptor());
            Type[] argTypes = Type.getArgumentTypes(method.descriptor());
            return new MethodVisitor(Opcodes.ASM9, downstream) {
                @Override
                public void visitCode() {
                    super.visitCode();
                    for (Arg arg : enter.args()) {
                        pushDirectArg(mv, meta, argTypes, argSlots, arg);
                    }
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, enter.owner(), enter.name(), enter.descriptor(), false);
                }

                @Override
                public void visitMaxs(int maxStack, int maxLocals) {
                    super.visitMaxs(Math.max(maxStack, 8), maxLocals);
                }
            };
        };
    }

    static MethodStep normalExitOnly(BridgeCall exit) {
        return (meta, method, downstream) -> {
            if (!fieldsPresent(meta, exit)) {
                return downstream;
            }
            int[] argSlots = computeArgSlots(method.isStatic(), method.descriptor());
            Type[] argTypes = Type.getArgumentTypes(method.descriptor());
            Type returnType = Type.getReturnType(method.descriptor());
            return new MethodVisitor(Opcodes.ASM9, downstream) {
                @Override
                public void visitInsn(int opcode) {
                    if (isReturnOpcode(opcode)) {
                        Arg[] args = exit.args();
                        int startIdx = 0;
                        if (args.length > 0 && args[0].kind == Arg.KIND_RETURN_VALUE) {
                            mv.visitInsn(returnType.getSize() == 2 ? Opcodes.DUP2 : Opcodes.DUP);
                            startIdx = 1;
                        }
                        for (int i = startIdx; i < args.length; i++) {
                            pushDirectArg(mv, meta, argTypes, argSlots, args[i]);
                        }
                        mv.visitMethodInsn(Opcodes.INVOKESTATIC, exit.owner(), exit.name(), exit.descriptor(), false);
                    }
                    super.visitInsn(opcode);
                }

                @Override
                public void visitMaxs(int maxStack, int maxLocals) {
                    super.visitMaxs(maxStack + 6, maxLocals);
                }
            };
        };
    }

    static MethodStep around(BridgeCall enter, BridgeCall exit) {
        return (meta, method, downstream) -> {
            if (!method.isMethod() || !fieldsPresent(meta, enter) || !fieldsPresent(meta, exit)) {
                return downstream;
            }
            return new AroundVisitor(meta, method, enter, exit, downstream);
        };
    }

    static MethodStep callSiteReplace(
            String targetOwner,
            String targetName,
            String targetDescriptor,
            String replacementOwner,
            String replacementName,
            String replacementDescriptor) {
        return (meta, method, downstream) -> new MethodVisitor(Opcodes.ASM9, downstream) {
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
                if ((opcode == Opcodes.INVOKEINTERFACE || opcode == Opcodes.INVOKEVIRTUAL)
                        && targetOwner.equals(owner)
                        && targetName.equals(name)
                        && targetDescriptor.equals(descriptor)) {
                    super.visitMethodInsn(
                            Opcodes.INVOKESTATIC, replacementOwner, replacementName, replacementDescriptor, false);
                } else {
                    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                }
            }
        };
    }

    static MethodStep diagnosticProbe(boolean throwing) {
        if (!throwing) {
            return entryOnly(new BridgeCall(AGENT_BRIDGE, "probe", "()V"));
        }
        return (meta, method, downstream) -> {
            if (!method.isMethod()) {
                return downstream;
            }
            return new MethodVisitor(Opcodes.ASM9, downstream) {
                private boolean sawFrame;
                private boolean sawJumpOrTry;

                @Override
                public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
                    sawFrame = true;
                    super.visitFrame(type, numLocal, local, numStack, stack);
                }

                @Override
                public void visitJumpInsn(int opcode, Label label) {
                    sawJumpOrTry = true;
                    super.visitJumpInsn(opcode, label);
                }

                @Override
                public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
                    sawJumpOrTry = true;
                    super.visitTryCatchBlock(start, end, handler, type);
                }

                @Override
                public void visitCode() {
                    super.visitCode();
                    boolean emitFrames = (meta.version & 0xFFFF) >= 50;
                    Label tryStart = new Label();
                    Label tryEnd = new Label();
                    Label catchLabel = new Label();
                    Label doneLabel = new Label();
                    mv.visitTryCatchBlock(tryStart, tryEnd, catchLabel, "java/lang/Throwable");
                    mv.visitLabel(tryStart);
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, AGENT_BRIDGE, "probe", "()V", false);
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, AGENT_BRIDGE, "recording", "()Z", false);
                    mv.visitJumpInsn(Opcodes.IFEQ, doneLabel);
                    mv.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException");
                    mv.visitInsn(Opcodes.DUP);
                    mv.visitLdcInsn("BootUI agent test: failing advice");
                    mv.visitMethodInsn(
                            Opcodes.INVOKESPECIAL,
                            "java/lang/IllegalStateException",
                            "<init>",
                            "(Ljava/lang/String;)V",
                            false);
                    mv.visitInsn(Opcodes.ATHROW);
                    mv.visitLabel(tryEnd);
                    mv.visitLabel(catchLabel);
                    Object[] entryLocals =
                            computeEntryFrameLocals(meta.internalName, method.isStatic(), method.descriptor());
                    if (emitFrames) {
                        mv.visitFrame(
                                Opcodes.F_NEW, entryLocals.length, entryLocals, 1, new Object[] {"java/lang/Throwable"
                                });
                    }
                    mv.visitInsn(Opcodes.POP);
                    mv.visitLabel(doneLabel);
                    if (emitFrames) {
                        mv.visitFrame(Opcodes.F_NEW, entryLocals.length, entryLocals, 0, new Object[0]);
                    }
                }

                @Override
                public void visitMaxs(int maxStack, int maxLocals) {
                    boolean unused = sawFrame || sawJumpOrTry;
                    if (unused) {
                        // Tracked for symmetry with AroundVisitor.
                    }
                    super.visitMaxs(Math.max(maxStack, 4), maxLocals);
                }
            };
        };
    }

    static MethodStep methodProbe(int slot, long id, boolean shapes) {
        if (!shapes) {
            return around(
                    new BridgeCall(METHOD_PROBES, "enter", "(IJ)J", Arg.intConst(slot), Arg.longConst(id)),
                    new BridgeCall(
                            METHOD_PROBES,
                            "exit",
                            "(IJJLjava/lang/Throwable;)V",
                            Arg.intConst(slot),
                            Arg.longConst(id),
                            Arg.ENTER_TOKEN,
                            Arg.THROWN));
        }
        return (meta, method, downstream) -> {
            if (!method.isMethod()) {
                return downstream;
            }
            return new ShapesProbeVisitor(meta, method, slot, id, downstream);
        };
    }

    private static boolean fieldsPresent(ClassMetadata meta, BridgeCall call) {
        if (call == null) {
            return true;
        }
        for (Arg arg : call.args()) {
            if (arg.kind == Arg.KIND_FIELD && !meta.fieldDescriptors.containsKey(arg.name)) {
                return false;
            }
        }
        return true;
    }

    static int[] computeArgSlots(boolean isStatic, String descriptor) {
        Type[] types = Type.getArgumentTypes(descriptor);
        int[] slots = new int[types.length];
        int current = isStatic ? 0 : 1;
        for (int i = 0; i < types.length; i++) {
            slots[i] = current;
            current += types[i].getSize();
        }
        return slots;
    }

    static Object[] computeEntryFrameLocals(String ownerInternalName, boolean isStatic, String descriptor) {
        Type[] types = Type.getArgumentTypes(descriptor);
        List<Object> locals = new ArrayList<>(types.length + 1);
        if (!isStatic) {
            locals.add(ownerInternalName);
        }
        for (Type type : types) {
            locals.add(frameVerificationType(type));
        }
        return locals.toArray();
    }

    static Object frameVerificationType(Type type) {
        return switch (type.getSort()) {
            case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> Opcodes.INTEGER;
            case Type.FLOAT -> Opcodes.FLOAT;
            case Type.LONG -> Opcodes.LONG;
            case Type.DOUBLE -> Opcodes.DOUBLE;
            case Type.ARRAY -> type.getDescriptor();
            case Type.OBJECT -> type.getInternalName();
            default -> throw new IllegalArgumentException("Unsupported local type: " + type);
        };
    }

    static boolean isReturnOpcode(int opcode) {
        return opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN;
    }

    static boolean shouldEmitFrames(int classVersion, boolean sawFrame, boolean sawJumpOrTry) {
        int major = classVersion & 0xFFFF;
        if (major >= 51) {
            return true;
        }
        if (major == 50) {
            return sawFrame || !sawJumpOrTry;
        }
        return false;
    }

    static void pushInt(MethodVisitor mv, int value) {
        if (value >= -1 && value <= 5) {
            mv.visitInsn(Opcodes.ICONST_0 + value);
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            mv.visitIntInsn(Opcodes.BIPUSH, value);
        } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
            mv.visitIntInsn(Opcodes.SIPUSH, value);
        } else {
            mv.visitLdcInsn(Integer.valueOf(value));
        }
    }

    static void pushLong(MethodVisitor mv, long value) {
        if (value == 0L) {
            mv.visitInsn(Opcodes.LCONST_0);
        } else if (value == 1L) {
            mv.visitInsn(Opcodes.LCONST_1);
        } else {
            mv.visitLdcInsn(Long.valueOf(value));
        }
    }

    static void pushDefault(MethodVisitor mv, Type type) {
        switch (type.getSort()) {
            case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> mv.visitInsn(Opcodes.ICONST_0);
            case Type.FLOAT -> mv.visitInsn(Opcodes.FCONST_0);
            case Type.LONG -> mv.visitInsn(Opcodes.LCONST_0);
            case Type.DOUBLE -> mv.visitInsn(Opcodes.DCONST_0);
            default -> mv.visitInsn(Opcodes.ACONST_NULL);
        }
    }

    static void pushDirectArg(MethodVisitor mv, ClassMetadata meta, Type[] argTypes, int[] argSlots, Arg arg) {
        switch (arg.kind) {
            case Arg.KIND_THIS -> mv.visitVarInsn(Opcodes.ALOAD, 0);
            case Arg.KIND_ARG ->
                mv.visitVarInsn(argTypes[arg.intValue].getOpcode(Opcodes.ILOAD), argSlots[arg.intValue]);
            case Arg.KIND_OPTIONAL_ARG -> {
                if (arg.intValue < argTypes.length && argTypes[arg.intValue].getSort() >= Type.ARRAY) {
                    mv.visitVarInsn(Opcodes.ALOAD, argSlots[arg.intValue]);
                } else {
                    mv.visitInsn(Opcodes.ACONST_NULL);
                }
            }
            case Arg.KIND_FIELD -> {
                String desc = meta.fieldDescriptors.get(arg.name);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, meta.internalName, arg.name, desc);
            }
            case Arg.KIND_INT_CONST -> pushInt(mv, arg.intValue);
            case Arg.KIND_LONG_CONST -> pushLong(mv, arg.longValue);
            case Arg.KIND_BOOL_CONST -> mv.visitInsn(arg.intValue != 0 ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            case Arg.KIND_NULL -> mv.visitInsn(Opcodes.ACONST_NULL);
            default -> throw new IllegalStateException("Unsupported direct arg kind: " + arg.kind);
        }
    }

    static void loadAndBox(MethodVisitor mv, Type type, int slot) {
        mv.visitVarInsn(type.getOpcode(Opcodes.ILOAD), slot);
        switch (type.getSort()) {
            case Type.BOOLEAN ->
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;", false);
            case Type.BYTE ->
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;", false);
            case Type.SHORT ->
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Short", "valueOf", "(S)Ljava/lang/Short;", false);
            case Type.CHAR ->
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC, "java/lang/Character", "valueOf", "(C)Ljava/lang/Character;", false);
            case Type.INT ->
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
            case Type.LONG ->
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;", false);
            case Type.FLOAT ->
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Float", "valueOf", "(F)Ljava/lang/Float;", false);
            case Type.DOUBLE ->
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Double", "valueOf", "(D)Ljava/lang/Double;", false);
            default -> {
                // Reference or array is already an Object.
            }
        }
    }

    private static final class AroundVisitor extends LocalVariablesSorter {

        private final ClassMetadata meta;
        private final MethodHeader method;
        private final BridgeCall enter;
        private final BridgeCall exit;
        private final Type[] argTypes;
        private final int[] argSlots;
        private final Type methodReturnType;

        private final Label tryStart = new Label();
        private final Label tryEnd = new Label();
        private final Label catchHandler = new Label();
        private final List<Object> savedFrameTypes = new ArrayList<>();

        private int savedThisSlot = -1;
        private final Map<Integer, Integer> savedArgSlots = new HashMap<>();
        private final Map<String, Integer> savedFieldSlots = new HashMap<>();
        private int enterTokenSlot = -1;
        private Type enterTokenType;
        private int returnValSlot = -1;
        private int thrownSlot = -1;

        private boolean sawFrame;
        private boolean sawJumpOrTry;

        AroundVisitor(
                ClassMetadata meta, MethodHeader method, BridgeCall enter, BridgeCall exit, MethodVisitor downstream) {
            super(Opcodes.ASM9, method.access(), method.descriptor(), downstream);
            this.meta = meta;
            this.method = method;
            this.enter = enter;
            this.exit = exit;
            this.argTypes = Type.getArgumentTypes(method.descriptor());
            this.argSlots = computeArgSlots(method.isStatic(), method.descriptor());
            this.methodReturnType = Type.getReturnType(method.descriptor());
        }

        private int allocateSaved(Type type) {
            int slot = newLocal(type);
            savedFrameTypes.add(frameVerificationType(type));
            return slot;
        }

        @Override
        public void visitCode() {
            super.visitCode();

            if (exit != null) {
                for (Arg arg : exit.args()) {
                    if (arg.kind == Arg.KIND_THIS && savedThisSlot < 0) {
                        savedThisSlot = allocateSaved(Type.getObjectType(meta.internalName));
                        mv.visitVarInsn(Opcodes.ALOAD, 0);
                        mv.visitVarInsn(Opcodes.ASTORE, savedThisSlot);
                    } else if (arg.kind == Arg.KIND_ARG && !savedArgSlots.containsKey(arg.intValue)) {
                        Type paramType = argTypes[arg.intValue];
                        int slot = allocateSaved(paramType);
                        mv.visitVarInsn(paramType.getOpcode(Opcodes.ILOAD), argSlots[arg.intValue]);
                        mv.visitVarInsn(paramType.getOpcode(Opcodes.ISTORE), slot);
                        savedArgSlots.put(arg.intValue, slot);
                    } else if (arg.kind == Arg.KIND_FIELD && !savedFieldSlots.containsKey(arg.name)) {
                        String fieldDesc = meta.fieldDescriptors.get(arg.name);
                        Type fieldType = Type.getType(fieldDesc);
                        int slot = allocateSaved(fieldType);
                        mv.visitVarInsn(Opcodes.ALOAD, 0);
                        mv.visitFieldInsn(Opcodes.GETFIELD, meta.internalName, arg.name, fieldDesc);
                        mv.visitVarInsn(fieldType.getOpcode(Opcodes.ISTORE), slot);
                        savedFieldSlots.put(arg.name, slot);
                    } else if (arg.kind == Arg.KIND_RETURN_VALUE && returnValSlot < 0) {
                        returnValSlot = allocateSaved(methodReturnType);
                        pushDefault(mv, methodReturnType);
                        mv.visitVarInsn(methodReturnType.getOpcode(Opcodes.ISTORE), returnValSlot);
                    } else if (arg.kind == Arg.KIND_THROWN && thrownSlot < 0) {
                        thrownSlot = allocateSaved(THROWABLE_TYPE);
                        mv.visitInsn(Opcodes.ACONST_NULL);
                        mv.visitVarInsn(Opcodes.ASTORE, thrownSlot);
                    }
                }
            }

            if (enter != null) {
                for (Arg arg : enter.args()) {
                    if (arg.kind == Arg.KIND_FIELD && savedFieldSlots.containsKey(arg.name)) {
                        Type fieldType = Type.getType(meta.fieldDescriptors.get(arg.name));
                        mv.visitVarInsn(fieldType.getOpcode(Opcodes.ILOAD), savedFieldSlots.get(arg.name));
                    } else {
                        pushDirectArg(mv, meta, argTypes, argSlots, arg);
                    }
                }
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, enter.owner(), enter.name(), enter.descriptor(), false);
                enterTokenType = Type.getReturnType(enter.descriptor());
                if (enterTokenType.getSort() != Type.VOID) {
                    enterTokenSlot = allocateSaved(enterTokenType);
                    mv.visitVarInsn(enterTokenType.getOpcode(Opcodes.ISTORE), enterTokenSlot);
                }
            }

            mv.visitLabel(tryStart);
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
            sawFrame = true;
            super.visitFrame(type, numLocal, local, numStack, stack);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            sawJumpOrTry = true;
            super.visitJumpInsn(opcode, label);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            sawJumpOrTry = true;
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            sawJumpOrTry = true;
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            sawJumpOrTry = true;
            super.visitTryCatchBlock(start, end, handler, type);
        }

        @Override
        public void visitInsn(int opcode) {
            if (exit != null && isReturnOpcode(opcode)) {
                if (returnValSlot >= 0) {
                    mv.visitInsn(methodReturnType.getSize() == 2 ? Opcodes.DUP2 : Opcodes.DUP);
                    mv.visitVarInsn(methodReturnType.getOpcode(Opcodes.ISTORE), returnValSlot);
                }
                emitExitArgs(false);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, exit.owner(), exit.name(), exit.descriptor(), false);
            }
            super.visitInsn(opcode);
        }

        private void emitExitArgs(boolean inCatch) {
            for (Arg arg : exit.args()) {
                switch (arg.kind) {
                    case Arg.KIND_THIS -> mv.visitVarInsn(Opcodes.ALOAD, savedThisSlot);
                    case Arg.KIND_ARG ->
                        mv.visitVarInsn(
                                argTypes[arg.intValue].getOpcode(Opcodes.ILOAD), savedArgSlots.get(arg.intValue));
                    case Arg.KIND_FIELD -> {
                        Type fieldType = Type.getType(meta.fieldDescriptors.get(arg.name));
                        mv.visitVarInsn(fieldType.getOpcode(Opcodes.ILOAD), savedFieldSlots.get(arg.name));
                    }
                    case Arg.KIND_INT_CONST -> pushInt(mv, arg.intValue);
                    case Arg.KIND_LONG_CONST -> pushLong(mv, arg.longValue);
                    case Arg.KIND_BOOL_CONST -> mv.visitInsn(arg.intValue != 0 ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                    case Arg.KIND_NULL -> mv.visitInsn(Opcodes.ACONST_NULL);
                    case Arg.KIND_ENTER_TOKEN ->
                        mv.visitVarInsn(enterTokenType.getOpcode(Opcodes.ILOAD), enterTokenSlot);
                    case Arg.KIND_RETURN_VALUE -> {
                        if (inCatch) {
                            pushDefault(mv, methodReturnType);
                        } else {
                            mv.visitVarInsn(methodReturnType.getOpcode(Opcodes.ILOAD), returnValSlot);
                        }
                    }
                    case Arg.KIND_THROWN -> {
                        if (inCatch) {
                            mv.visitVarInsn(Opcodes.ALOAD, thrownSlot);
                        } else {
                            mv.visitInsn(Opcodes.ACONST_NULL);
                        }
                    }
                    default -> throw new IllegalStateException("Unsupported exit arg kind: " + arg.kind);
                }
            }
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            if (exit != null) {
                mv.visitLabel(tryEnd);
                mv.visitTryCatchBlock(tryStart, tryEnd, catchHandler, null);
                mv.visitLabel(catchHandler);
                if (shouldEmitFrames(meta.version, sawFrame, sawJumpOrTry)) {
                    Object[] catchLocals = new Object[firstLocal + savedFrameTypes.size()];
                    for (int i = 0; i < firstLocal; i++) {
                        catchLocals[i] = Opcodes.TOP;
                    }
                    for (int i = 0; i < savedFrameTypes.size(); i++) {
                        catchLocals[firstLocal + i] = savedFrameTypes.get(i);
                    }
                    mv.visitFrame(
                            Opcodes.F_NEW, catchLocals.length, catchLocals, 1, new Object[] {"java/lang/Throwable"});
                }
                if (thrownSlot >= 0) {
                    mv.visitInsn(Opcodes.DUP);
                    mv.visitVarInsn(Opcodes.ASTORE, thrownSlot);
                }
                emitExitArgs(true);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, exit.owner(), exit.name(), exit.descriptor(), false);
                mv.visitInsn(Opcodes.ATHROW);
            }
            super.visitMaxs(maxStack + 10, maxLocals);
        }
    }

    private static final class ShapesProbeVisitor extends LocalVariablesSorter {

        private final ClassMetadata meta;
        private final MethodHeader method;
        private final int slot;
        private final long id;
        private final Type[] argTypes;
        private final int[] argSlots;
        private final Type returnType;

        private final Label tryStart = new Label();
        private final Label tryEnd = new Label();
        private final Label catchHandler = new Label();
        private int startedSlot = -1;
        private boolean sawFrame;
        private boolean sawJumpOrTry;

        ShapesProbeVisitor(ClassMetadata meta, MethodHeader method, int slot, long id, MethodVisitor downstream) {
            super(Opcodes.ASM9, method.access(), method.descriptor(), downstream);
            this.meta = meta;
            this.method = method;
            this.slot = slot;
            this.id = id;
            this.argTypes = Type.getArgumentTypes(method.descriptor());
            this.argSlots = computeArgSlots(method.isStatic(), method.descriptor());
            this.returnType = Type.getReturnType(method.descriptor());
        }

        @Override
        public void visitCode() {
            super.visitCode();
            startedSlot = newLocal(Type.LONG_TYPE);
            pushInt(mv, slot);
            pushLong(mv, id);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, METHOD_PROBES, "enter", "(IJ)J", false);
            mv.visitVarInsn(Opcodes.LSTORE, startedSlot);

            if (argTypes.length > 0) {
                Label afterArgs = new Label();
                mv.visitVarInsn(Opcodes.LLOAD, startedSlot);
                mv.visitInsn(Opcodes.LCONST_0);
                mv.visitInsn(Opcodes.LCMP);
                mv.visitJumpInsn(Opcodes.IFEQ, afterArgs);

                pushInt(mv, slot);
                pushLong(mv, id);
                mv.visitVarInsn(Opcodes.LLOAD, startedSlot);
                pushInt(mv, argTypes.length);
                mv.visitTypeInsn(Opcodes.ANEWARRAY, OBJECT_ARRAY_INTERNAL);
                for (int i = 0; i < argTypes.length; i++) {
                    mv.visitInsn(Opcodes.DUP);
                    pushInt(mv, i);
                    loadAndBox(mv, argTypes[i], argSlots[i]);
                    mv.visitInsn(Opcodes.AASTORE);
                }
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC, METHOD_PROBES, "arguments", "(IJJ[Ljava/lang/Object;)V", false);

                mv.visitLabel(afterArgs);
                if ((meta.version & 0xFFFF) >= 50) {
                    Object[] baseLocals =
                            computeEntryFrameLocals(meta.internalName, method.isStatic(), method.descriptor());
                    Object[] frameLocals = new Object[baseLocals.length + 1];
                    System.arraycopy(baseLocals, 0, frameLocals, 0, baseLocals.length);
                    frameLocals[baseLocals.length] = Opcodes.LONG;
                    mv.visitFrame(Opcodes.F_NEW, frameLocals.length, frameLocals, 0, new Object[0]);
                }
                sawFrame = true;
            }

            mv.visitLabel(tryStart);
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
            sawFrame = true;
            super.visitFrame(type, numLocal, local, numStack, stack);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            sawJumpOrTry = true;
            super.visitJumpInsn(opcode, label);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            sawJumpOrTry = true;
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            sawJumpOrTry = true;
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            sawJumpOrTry = true;
            super.visitTryCatchBlock(start, end, handler, type);
        }

        @Override
        public void visitInsn(int opcode) {
            if (isReturnOpcode(opcode)) {
                switch (returnType.getSort()) {
                    case Type.VOID -> {
                        pushInt(mv, slot);
                        pushLong(mv, id);
                        mv.visitVarInsn(Opcodes.LLOAD, startedSlot);
                        mv.visitMethodInsn(Opcodes.INVOKESTATIC, METHOD_PROBES, "exitVoid", "(IJJ)V", false);
                    }
                    case Type.BOOLEAN -> emitPrimitiveOrObjectExit("exitBoolean", "(ZIJJ)V", false);
                    case Type.BYTE -> emitPrimitiveOrObjectExit("exitByte", "(BIJJ)V", false);
                    case Type.SHORT -> emitPrimitiveOrObjectExit("exitShort", "(SIJJ)V", false);
                    case Type.CHAR -> emitPrimitiveOrObjectExit("exitChar", "(CIJJ)V", false);
                    case Type.INT -> emitPrimitiveOrObjectExit("exitInt", "(IIJJ)V", false);
                    case Type.LONG -> emitPrimitiveOrObjectExit("exitLong", "(JIJJ)V", true);
                    case Type.FLOAT -> emitPrimitiveOrObjectExit("exitFloat", "(FIJJ)V", false);
                    case Type.DOUBLE -> emitPrimitiveOrObjectExit("exitDouble", "(DIJJ)V", true);
                    default -> emitPrimitiveOrObjectExit("exitObject", "(Ljava/lang/Object;IJJ)V", false);
                }
            }
            super.visitInsn(opcode);
        }

        private void emitPrimitiveOrObjectExit(String exitMethod, String exitDesc, boolean twoSlots) {
            mv.visitInsn(twoSlots ? Opcodes.DUP2 : Opcodes.DUP);
            pushInt(mv, slot);
            pushLong(mv, id);
            mv.visitVarInsn(Opcodes.LLOAD, startedSlot);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, METHOD_PROBES, exitMethod, exitDesc, false);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            mv.visitLabel(tryEnd);
            mv.visitTryCatchBlock(tryStart, tryEnd, catchHandler, null);
            mv.visitLabel(catchHandler);
            if (shouldEmitFrames(meta.version, sawFrame, sawJumpOrTry)) {
                Object[] catchLocals = new Object[firstLocal + 1];
                for (int i = 0; i < firstLocal; i++) {
                    catchLocals[i] = Opcodes.TOP;
                }
                catchLocals[firstLocal] = Opcodes.LONG;
                mv.visitFrame(Opcodes.F_NEW, catchLocals.length, catchLocals, 1, new Object[] {"java/lang/Throwable"});
            }
            mv.visitInsn(Opcodes.DUP);
            pushInt(mv, slot);
            pushLong(mv, id);
            mv.visitVarInsn(Opcodes.LLOAD, startedSlot);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, METHOD_PROBES, "exitThrown", "(Ljava/lang/Throwable;IJJ)V", false);
            mv.visitInsn(Opcodes.ATHROW);
            super.visitMaxs(maxStack + 12, maxLocals);
        }
    }
}
