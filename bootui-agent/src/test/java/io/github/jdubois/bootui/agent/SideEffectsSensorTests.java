package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.agent.bridge.SecuritySinks;
import io.github.jdubois.bootui.agent.bridge.SideEffects;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The side-effect sensors' self-test reports never carry the temporary directory (PLAN-v2 M5-5d). */
class SideEffectsSensorTests {

    @Test
    void aSelfTestResultNamesTheTemporaryDirectoryAsTmpdir() {
        String windows = "C:\\Users\\bob\\AppData\\Local\\Temp\\";
        String text =
                "error: [FileInputStream: java.io.IOException: C:\\Users\\bob\\AppData\\Local\\Temp\\bootui-x\\file,"
                        + " C:/Users/bob/AppData/Local/Temp/bootui-x was created]";

        assertThat(SideEffectsSensor.withoutTemporaryDirectory(text, windows))
                .doesNotContain("bob")
                .contains("$TMPDIR\\bootui-x\\file")
                .contains("$TMPDIR/bootui-x was created");
        assertThat(SideEffectsSensor.withoutTemporaryDirectory("/var/folders/ab/T/x failed", "/var/folders/ab/T/"))
                .isEqualTo("$TMPDIR/x failed");
        assertThat(SideEffectsSensor.withoutTemporaryDirectory("ok", "/tmp")).isEqualTo("ok");
    }

    @Test
    void theFilesSelfTestReportsOkAndNeverItsPath() {
        String result = SideEffectsSensor.filesStep();

        assertThat(result).isEqualTo("ok");
        assertThat(result).doesNotContain(System.getProperty("java.io.tmpdir"));
    }

    /**
     * Thread-activity and security-sinks each have a transformer group of their own, so switching one never touches the
     * shared group's sensors (M5-14).
     */
    @Test
    void securitySinksAndThreadActivityHaveTransformerGroupsOfTheirOwn() {
        int rest = SideEffectsSensor.GROUP_MASKS[SideEffectsSensor.REST];
        assertThat(SideEffectsSensor.groups(SideEffects.MASK_SECURITY_SINKS))
                .isEqualTo(SideEffects.MASK_SECURITY_SINKS);
        assertThat(SideEffectsSensor.groups(SideEffects.MASK_FILES | SideEffects.MASK_NETWORK))
                .isEqualTo(rest);
        assertThat(rest & SideEffects.MASK_SECURITY_SINKS).isZero();
        assertThat(rest & SideEffects.MASK_THREADS).isZero();
        assertThat(SideEffectsSensor.group(SideEffects.MASK_SECURITY_SINKS)).isEqualTo(SideEffectsSensor.SINKS);
        assertThat(SideEffectsSensor.group(SideEffects.MASK_THREADS)).isEqualTo(SideEffectsSensor.THREADS);
        assertThat(SideEffectsSensor.group(SideEffects.MASK_BLOCKING)).isEqualTo(SideEffectsSensor.REST);
        // Every hook's sensor in exactly one group.
        for (String[] hook : SideEffectsSensor.HOOKS) {
            int bit = SideEffects.bit(hook[3]);
            int groups = 0;
            for (int group : SideEffectsSensor.GROUP_MASKS) {
                groups += (bit & group) != 0 ? 1 : 0;
            }
            assertThat(groups).as(hook[0]).isEqualTo(1);
        }
    }

    /** A failed core hook switches its own security-sinks check group off, with its reason, never another (M5-6b2). */
    @Test
    void aFailedCoreHookSwitchesItsCheckGroupOffAlone() {
        Map<String, String> results = new LinkedHashMap<>();
        for (String[] hook : SideEffectsSensor.HOOKS) {
            results.put(hook[0], "passed");
        }
        results.put("ObjectInputStream.readObject", "failed");
        Map<String, String> errors =
                Map.of("ObjectInputStream.readObject", "failed (not-exercised: no jdk.unsupported)");
        String[] reasons = new String[SecuritySinks.GROUP_IDS.length];

        int on = SideEffectsSensor.checkGroups(results, Set.of(), errors, reasons);

        assertThat(on).isEqualTo(SecuritySinks.GROUP_ALGORITHMS | SecuritySinks.GROUP_TRUST);
        assertThat(reasons[0])
                .isEqualTo("self-test failed for [ObjectInputStream.readObject: failed (not-exercised:"
                        + " no jdk.unsupported)]");
        assertThat(reasons[1]).isNull();
        assertThat(reasons[2]).isNull();

        // Left out after an earlier round, the hook still keeps its group off; an optional hook never does.
        results.put("ObjectInputStream.readObject", "passed");
        results.put("ObjectInputStream.resolveClass", "failed");
        results.put("HttpsURLConnection.setDefaultHostnameVerifier", "failed");
        String[] again = new String[SecuritySinks.GROUP_IDS.length];
        assertThat(SideEffectsSensor.checkGroups(
                        results, Set.of("SSLContext.init", "ObjectInputStream.resolveClass"), Map.of(), again))
                .isEqualTo(SecuritySinks.GROUP_DESERIALIZATION | SecuritySinks.GROUP_ALGORITHMS);
        assertThat(again[2]).isEqualTo("self-test failed for [SSLContext.init: passed]");
    }

    @Test
    void quteEngineImplThreeArgParseWeavesTemplateEvaluatedCall() {
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(
                org.objectweb.asm.Opcodes.V17,
                org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "io/quarkus/qute/EngineImpl",
                null,
                "java/lang/Object",
                null);
        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "parse",
                "(Ljava/lang/String;Lio/quarkus/qute/Variant;Ljava/lang/String;)Lio/quarkus/qute/Template;",
                null,
                null);
        mv.visitCode();
        mv.visitInsn(org.objectweb.asm.Opcodes.ACONST_NULL);
        mv.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
        mv.visitMaxs(1, 4);
        mv.visitEnd();
        cw.visitEnd();
        byte[] raw = cw.toByteArray();

        Map<String, ExecutorSensor.Visit> visits = new LinkedHashMap<>();
        SideEffectsSensor.securitySinksVisits(visits, Set.of());
        AgentTransformer transformer = new TransformStats()
                .newBuilder()
                .ignoreByName(name -> !visits.containsKey(name))
                .type((meta, loader, module, redefined, domain) -> visits.containsKey(meta.binaryName))
                .transform((meta, loader, module, domain, writer) ->
                        visits.get(meta.binaryName).apply(meta, writer))
                .make();

        byte[] woven = transformer.transform(null, "io/quarkus/qute/EngineImpl", null, null, raw);
        assertThat(woven).isNotNull();

        boolean[] sawBridgeCall = {false};
        new org.objectweb.asm.ClassReader(woven)
                .accept(
                        new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                            @Override
                            public org.objectweb.asm.MethodVisitor visitMethod(
                                    int access, String name, String desc, String sig, String[] ex) {
                                return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                    @Override
                                    public void visitMethodInsn(
                                            int op, String owner, String mName, String mDesc, boolean itf) {
                                        if ("io/github/jdubois/bootui/agent/bridge/RequestValues".equals(owner)
                                                && "templateEvaluated".equals(mName)
                                                && "(Ljava/lang/String;)V".equals(mDesc)) {
                                            sawBridgeCall[0] = true;
                                        }
                                    }
                                };
                            }
                        },
                        0);
        assertThat(sawBridgeCall[0]).isTrue();
    }

    @Test
    void installSkipsRetransformingTypesAlreadyTouchedDuringInitialLoadAndRestoresThemOnReset() throws Exception {
        java.lang.instrument.Instrumentation inst =
                org.mockito.Mockito.mock(java.lang.instrument.Instrumentation.class);
        org.mockito.Mockito.when(inst.getAllLoadedClasses()).thenReturn(new Class<?>[] {String.class});
        org.mockito.Mockito.when(inst.isModifiableClass(String.class)).thenReturn(true);

        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(
                org.objectweb.asm.Opcodes.V17,
                org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "java/lang/String",
                null,
                "java/lang/Object",
                null);
        cw.visitEnd();

        AgentTransformer.Builder builder = new TransformStats()
                .newBuilder()
                .ensurePlatformTypesLoaded(java.util.List.of("java.lang.String", "com.example.NonPlatformIgnored"))
                .ignoreByName(name -> !"java.lang.String".equals(name))
                .type((meta, loader, module, redefined, domain) -> "java.lang.String".equals(meta.binaryName));

        // Simulate initial-load transformation arriving between addTransformer and getAllLoadedClasses().
        org.mockito.Mockito.doAnswer(inv -> {
                    AgentTransformer registered = inv.getArgument(0);
                    registered.transform(null, "java/lang/String", null, null, cw.toByteArray());
                    return null;
                })
                .when(inst)
                .addTransformer(org.mockito.Mockito.any(), org.mockito.Mockito.eq(true));
        org.mockito.Mockito.when(inst.removeTransformer(org.mockito.Mockito.any()))
                .thenReturn(true);

        AgentTransformer installed = Retransformations.install(builder, inst);
        org.mockito.Mockito.verify(inst, org.mockito.Mockito.never()).retransformClasses(org.mockito.Mockito.any());

        assertThat(Retransformations.restore(installed, inst)).isTrue();
        org.mockito.Mockito.verify(inst).retransformClasses(String.class);
    }
}
