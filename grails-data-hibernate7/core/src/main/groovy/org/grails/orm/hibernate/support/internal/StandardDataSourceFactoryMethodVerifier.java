/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.orm.hibernate.support.internal;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.Handle;
import org.springframework.asm.Label;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;
import org.springframework.asm.Type;
import org.springframework.util.ClassUtils;

import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory;
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory;

/**
 * Package-private bytecode verifier that distinguishes Spring factory methods (such as {@code @Bean} methods)
 * guaranteed to return a freshly constructed standard {@link DataSourceConnectionSourceFactory} or
 * {@link CachedDataSourceConnectionSourceFactory} from polymorphic factory methods that may return a custom
 * subclass, without initializing the declaring class or invoking the factory method.
 *
 * <p>Direct JVM {@code new} allocations as well as standard Groovy constructor calls ({@code CallSite.callConstructor}
 * and Groovy {@code invokedynamic} {@code init}) targeting the exact standard classes are accepted under the standard
 * assumption that runtime constructor metaprogramming is not used to substitute a custom subclass.</p>
 */
final class StandardDataSourceFactoryMethodVerifier {

    private static final String STANDARD_FACTORY_INTERNAL_NAME =
            DataSourceConnectionSourceFactory.class.getName().replace('.', '/');
    private static final String CACHED_FACTORY_INTERNAL_NAME =
            CachedDataSourceConnectionSourceFactory.class.getName().replace('.', '/');
    private static final String GROOVY_CALL_SITE_INTERNAL_NAME =
            "org/codehaus/groovy/runtime/callsite/CallSite";
    private static final String GROOVY_SCRIPT_BYTECODE_ADAPTER_INTERNAL_NAME =
            "org/codehaus/groovy/runtime/ScriptBytecodeAdapter";
    private static final String GROOVY_TYPE_TRANSFORMATION_INTERNAL_NAME =
            "org/codehaus/groovy/runtime/typehandling/DefaultTypeTransformation";
    private static final String OBJECT_INTERNAL_NAME = "java/lang/Object";

    private StandardDataSourceFactoryMethodVerifier() {
    }

    static boolean returnsGuaranteedStandardFactory(
            @Nullable ClassLoader classLoader,
            String declaringClassName,
            String methodName,
            @Nullable String exactMethodDescriptor,
            String declaredReturnTypeName) {
        if (!isStandardClassName(declaredReturnTypeName)) {
            return false;
        }
        String exactParameterDescriptor = exactMethodDescriptor != null ?
                extractParameterDescriptor(exactMethodDescriptor) :
                null;
        String currentInternalName = stripCglibSuffix(declaringClassName).replace('.', '/');
        Set<String> visitedClasses = new HashSet<>();
        Set<String> overriddenParameterDescriptors = new HashSet<>();
        int totalMatched = 0;
        while (currentInternalName != null &&
                !OBJECT_INTERNAL_NAME.equals(currentInternalName) &&
                visitedClasses.add(currentInternalName)) {
            ClassInspectionResult result = inspectClass(
                    classLoader,
                    currentInternalName,
                    methodName,
                    exactParameterDescriptor,
                    overriddenParameterDescriptors);
            if (result == null || !result.allMatchedStandard) {
                return false;
            }
            totalMatched += result.matchedMethods;
            if (exactParameterDescriptor != null && result.matchedMethods > 0) {
                return true;
            }
            currentInternalName = result.superInternalName;
        }
        return totalMatched > 0;
    }

    @Nullable
    private static String extractParameterDescriptor(String methodDescriptor) {
        int closeParen = methodDescriptor.indexOf(')');
        return closeParen > 0 ? methodDescriptor.substring(0, closeParen + 1) : null;
    }

    @Nullable
    private static ClassInspectionResult inspectClass(
            @Nullable ClassLoader classLoader,
            String internalClassName,
            String methodName,
            @Nullable String exactParameterDescriptor,
            Set<String> overriddenParameterDescriptors) {
        String resourcePath = internalClassName + ".class";
        try (InputStream stream = openClassResource(classLoader, resourcePath)) {
            if (stream == null) {
                return null;
            }
            ClassReader reader = new ClassReader(stream);
            FactoryMethodClassVisitor visitor = new FactoryMethodClassVisitor(
                    methodName, exactParameterDescriptor, overriddenParameterDescriptors);
            reader.accept(visitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return new ClassInspectionResult(
                    visitor.superInternalName,
                    visitor.matchedMethods,
                    visitor.allMatchedStandard);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static InputStream openClassResource(@Nullable ClassLoader primary, String resourcePath) {
        if (primary != null) {
            InputStream stream = primary.getResourceAsStream(resourcePath);
            if (stream != null) {
                return stream;
            }
        }
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null && contextLoader != primary) {
            InputStream stream = contextLoader.getResourceAsStream(resourcePath);
            if (stream != null) {
                return stream;
            }
        }
        ClassLoader fallback = StandardDataSourceFactoryMethodVerifier.class.getClassLoader();
        if (fallback != null && fallback != primary && fallback != contextLoader) {
            return fallback.getResourceAsStream(resourcePath);
        }
        return null;
    }

    private static String stripCglibSuffix(String className) {
        int separatorIndex = className.indexOf(ClassUtils.CGLIB_CLASS_SEPARATOR);
        return separatorIndex > 0 ? className.substring(0, separatorIndex) : className;
    }

    private static boolean isStandardClassName(@Nullable String className) {
        return DataSourceConnectionSourceFactory.class.getName().equals(className) ||
                CachedDataSourceConnectionSourceFactory.class.getName().equals(className);
    }

    private static boolean isStandardInternalName(@Nullable String internalName) {
        return STANDARD_FACTORY_INTERNAL_NAME.equals(internalName) ||
                CACHED_FACTORY_INTERNAL_NAME.equals(internalName);
    }

    private static final class ClassInspectionResult {

        @Nullable
        private final String superInternalName;
        private final int matchedMethods;
        private final boolean allMatchedStandard;

        private ClassInspectionResult(
                @Nullable String superInternalName,
                int matchedMethods,
                boolean allMatchedStandard) {
            this.superInternalName = superInternalName;
            this.matchedMethods = matchedMethods;
            this.allMatchedStandard = allMatchedStandard;
        }
    }

    private static final class FactoryMethodClassVisitor extends ClassVisitor {

        private final String targetMethodName;
        @Nullable
        private final String exactParameterDescriptor;
        private final Set<String> overriddenParameterDescriptors;
        @Nullable
        private String superInternalName;
        private int matchedMethods;
        private boolean allMatchedStandard = true;

        private FactoryMethodClassVisitor(
                String targetMethodName,
                @Nullable String exactParameterDescriptor,
                Set<String> overriddenParameterDescriptors) {
            super(Opcodes.ASM9);
            this.targetMethodName = targetMethodName;
            this.exactParameterDescriptor = exactParameterDescriptor;
            this.overriddenParameterDescriptors = overriddenParameterDescriptors;
        }

        @Override
        public void visit(
                int version,
                int access,
                String name,
                @Nullable String signature,
                @Nullable String superName,
                @Nullable String[] interfaces) {
            this.superInternalName = superName;
        }

        @Override
        @Nullable
        public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                @Nullable String signature,
                @Nullable String[] exceptions) {
            if (!this.targetMethodName.equals(name)) {
                return null;
            }
            if ((access & (Opcodes.ACC_BRIDGE | Opcodes.ACC_SYNTHETIC)) != 0) {
                return null;
            }
            String parameterDescriptor = extractParameterDescriptor(descriptor);
            if (parameterDescriptor == null) {
                this.allMatchedStandard = false;
                return null;
            }
            if (this.exactParameterDescriptor != null && !this.exactParameterDescriptor.equals(parameterDescriptor)) {
                return null;
            }
            if (!this.overriddenParameterDescriptors.add(parameterDescriptor)) {
                return null;
            }
            this.matchedMethods++;
            if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0 ||
                    !isStandardClassName(Type.getReturnType(descriptor).getClassName())) {
                this.allMatchedStandard = false;
                return null;
            }
            return new FactoryMethodBodyVerifier(this);
        }

        private void recordMethodResult(boolean guaranteedStandard) {
            if (!guaranteedStandard) {
                this.allMatchedStandard = false;
            }
        }
    }

    private static final class Value {

        private static final Value UNKNOWN = new Value(false);
        private static final Value STANDARD_CLASS_LITERAL = new Value(false);
        private static final Value STANDARD_INSTANCE = new Value(false);
        private static final Value CAT2 = new Value(false);

        private final boolean standardUninit;

        private Value(boolean standardUninit) {
            this.standardUninit = standardUninit;
        }

        private static Value newStandardUninit() {
            return new Value(true);
        }
    }

    private static final class Frame {

        private final List<Value> stack;
        private final List<Value> locals;

        private Frame(List<Value> stack, List<Value> locals) {
            this.stack = new ArrayList<>(stack);
            this.locals = new ArrayList<>(locals);
        }
    }

    private static final class FactoryMethodBodyVerifier extends MethodVisitor {

        private final FactoryMethodClassVisitor owner;
        private final Set<Label> visitedLabels = new HashSet<>();
        private final Map<Label, Frame> pendingFrames = new HashMap<>();
        private List<Value> stack = new ArrayList<>();
        private List<Value> locals = new ArrayList<>();
        private boolean reachable = true;
        private boolean aborted;
        private boolean sawReturn;
        private boolean allReturnsStandard = true;

        private FactoryMethodBodyVerifier(FactoryMethodClassVisitor owner) {
            super(Opcodes.ASM9);
            this.owner = owner;
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, @Nullable String type) {
            this.aborted = true;
        }

        @Override
        public void visitLabel(Label label) {
            if (this.aborted) {
                return;
            }
            this.visitedLabels.add(label);
            Frame incoming = this.pendingFrames.remove(label);
            if (incoming == null) {
                return;
            }
            if (!this.reachable) {
                this.stack = new ArrayList<>(incoming.stack);
                this.locals = new ArrayList<>(incoming.locals);
                this.reachable = true;
            }
            else {
                mergeIntoCurrent(incoming);
            }
        }

        @Override
        public void visitInsn(int opcode) {
            if (skipInstruction()) {
                return;
            }
            switch (opcode) {
                case Opcodes.NOP:
                    break;
                case Opcodes.ACONST_NULL:
                case Opcodes.ICONST_M1:
                case Opcodes.ICONST_0:
                case Opcodes.ICONST_1:
                case Opcodes.ICONST_2:
                case Opcodes.ICONST_3:
                case Opcodes.ICONST_4:
                case Opcodes.ICONST_5:
                case Opcodes.FCONST_0:
                case Opcodes.FCONST_1:
                case Opcodes.FCONST_2:
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.LCONST_0:
                case Opcodes.LCONST_1:
                case Opcodes.DCONST_0:
                case Opcodes.DCONST_1:
                    pushCat2();
                    break;
                case Opcodes.IALOAD:
                case Opcodes.FALOAD:
                case Opcodes.AALOAD:
                case Opcodes.BALOAD:
                case Opcodes.CALOAD:
                case Opcodes.SALOAD:
                case Opcodes.IADD:
                case Opcodes.FADD:
                case Opcodes.ISUB:
                case Opcodes.FSUB:
                case Opcodes.IMUL:
                case Opcodes.FMUL:
                case Opcodes.IDIV:
                case Opcodes.FDIV:
                case Opcodes.IREM:
                case Opcodes.FREM:
                case Opcodes.ISHL:
                case Opcodes.ISHR:
                case Opcodes.IUSHR:
                case Opcodes.IAND:
                case Opcodes.IOR:
                case Opcodes.IXOR:
                case Opcodes.FCMPL:
                case Opcodes.FCMPG:
                    pop(2);
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.LALOAD:
                case Opcodes.DALOAD:
                    pop(2);
                    pushCat2();
                    break;
                case Opcodes.IASTORE:
                case Opcodes.FASTORE:
                case Opcodes.AASTORE:
                case Opcodes.BASTORE:
                case Opcodes.CASTORE:
                case Opcodes.SASTORE:
                    pop(3);
                    break;
                case Opcodes.LASTORE:
                case Opcodes.DASTORE:
                    pop(4);
                    break;
                case Opcodes.POP:
                case Opcodes.MONITORENTER:
                case Opcodes.MONITOREXIT:
                    pop(1);
                    break;
                case Opcodes.POP2:
                    pop(2);
                    break;
                case Opcodes.DUP:
                    dup();
                    break;
                case Opcodes.DUP_X1:
                    dupX1();
                    break;
                case Opcodes.DUP_X2:
                    dupX2();
                    break;
                case Opcodes.DUP2:
                    dup2();
                    break;
                case Opcodes.DUP2_X1:
                    dup2X1();
                    break;
                case Opcodes.DUP2_X2:
                    dup2X2();
                    break;
                case Opcodes.SWAP:
                    swap();
                    break;
                case Opcodes.LADD:
                case Opcodes.DADD:
                case Opcodes.LSUB:
                case Opcodes.DSUB:
                case Opcodes.LMUL:
                case Opcodes.DMUL:
                case Opcodes.LDIV:
                case Opcodes.DDIV:
                case Opcodes.LREM:
                case Opcodes.DREM:
                case Opcodes.LAND:
                case Opcodes.LOR:
                case Opcodes.LXOR:
                    pop(4);
                    pushCat2();
                    break;
                case Opcodes.LSHL:
                case Opcodes.LSHR:
                case Opcodes.LUSHR:
                    pop(3);
                    pushCat2();
                    break;
                case Opcodes.INEG:
                case Opcodes.FNEG:
                case Opcodes.I2F:
                case Opcodes.F2I:
                case Opcodes.I2B:
                case Opcodes.I2C:
                case Opcodes.I2S:
                case Opcodes.ARRAYLENGTH:
                    pop(1);
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.LNEG:
                case Opcodes.DNEG:
                case Opcodes.L2D:
                case Opcodes.D2L:
                    pop(2);
                    pushCat2();
                    break;
                case Opcodes.I2L:
                case Opcodes.I2D:
                case Opcodes.F2L:
                case Opcodes.F2D:
                    pop(1);
                    pushCat2();
                    break;
                case Opcodes.L2I:
                case Opcodes.L2F:
                case Opcodes.D2I:
                case Opcodes.D2F:
                    pop(2);
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.LCMP:
                case Opcodes.DCMPL:
                case Opcodes.DCMPG:
                    pop(4);
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.ARETURN:
                    Value returned = popValue();
                    this.sawReturn = true;
                    if (returned != Value.STANDARD_INSTANCE) {
                        this.allReturnsStandard = false;
                    }
                    this.reachable = false;
                    break;
                case Opcodes.ATHROW:
                    pop(1);
                    this.reachable = false;
                    break;
                default:
                    this.aborted = true;
                    break;
            }
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            if (skipInstruction()) {
                return;
            }
            if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) {
                push(Value.UNKNOWN);
            }
            else if (opcode == Opcodes.NEWARRAY) {
                pop(1);
                push(Value.UNKNOWN);
            }
            else {
                this.aborted = true;
            }
        }

        @Override
        public void visitVarInsn(int opcode, int varIndex) {
            if (skipInstruction()) {
                return;
            }
            switch (opcode) {
                case Opcodes.ILOAD:
                case Opcodes.FLOAD:
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.LLOAD:
                case Opcodes.DLOAD:
                    pushCat2();
                    break;
                case Opcodes.ALOAD:
                    push(getLocal(varIndex));
                    break;
                case Opcodes.ISTORE:
                case Opcodes.FSTORE:
                    pop(1);
                    setLocal(varIndex, Value.UNKNOWN);
                    break;
                case Opcodes.LSTORE:
                case Opcodes.DSTORE:
                    pop(2);
                    setLocal(varIndex, Value.UNKNOWN);
                    setLocal(varIndex + 1, Value.UNKNOWN);
                    break;
                case Opcodes.ASTORE:
                    setLocal(varIndex, popValue());
                    break;
                default:
                    this.aborted = true;
                    break;
            }
        }

        @Override
        public void visitIincInsn(int varIndex, int increment) {
            if (skipInstruction()) {
                return;
            }
            setLocal(varIndex, Value.UNKNOWN);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            if (skipInstruction()) {
                return;
            }
            switch (opcode) {
                case Opcodes.NEW:
                    push(isStandardInternalName(type) ? Value.newStandardUninit() : Value.UNKNOWN);
                    break;
                case Opcodes.ANEWARRAY:
                case Opcodes.INSTANCEOF:
                    pop(1);
                    push(Value.UNKNOWN);
                    break;
                case Opcodes.CHECKCAST:
                    Value value = popValue();
                    push(value == Value.STANDARD_INSTANCE && isStandardInternalName(type) ?
                            Value.STANDARD_INSTANCE :
                            Value.UNKNOWN);
                    break;
                default:
                    this.aborted = true;
                    break;
            }
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            if (skipInstruction()) {
                return;
            }
            boolean cat2 = isCategory2(Type.getType(descriptor));
            switch (opcode) {
                case Opcodes.GETSTATIC:
                    if (cat2) {
                        pushCat2();
                    }
                    else {
                        push(Value.UNKNOWN);
                    }
                    break;
                case Opcodes.PUTSTATIC:
                    pop(cat2 ? 2 : 1);
                    break;
                case Opcodes.GETFIELD:
                    pop(1);
                    if (cat2) {
                        pushCat2();
                    }
                    else {
                        push(Value.UNKNOWN);
                    }
                    break;
                case Opcodes.PUTFIELD:
                    pop(cat2 ? 3 : 2);
                    break;
                default:
                    this.aborted = true;
                    break;
            }
        }

        @Override
        public void visitMethodInsn(
                int opcode,
                String owner,
                String name,
                String descriptor,
                boolean isInterface) {
            if (skipInstruction()) {
                return;
            }
            Type[] argTypes = Type.getArgumentTypes(descriptor);
            Value[] argValues = popArguments(argTypes);
            Value receiver = opcode == Opcodes.INVOKESTATIC ? null : popValue();
            if (this.aborted) {
                return;
            }

            if (opcode == Opcodes.INVOKESPECIAL &&
                    "<init>".equals(name) &&
                    "()V".equals(descriptor) &&
                    isStandardInternalName(owner) &&
                    receiver != null &&
                    receiver.standardUninit) {
                promoteUninitialized(receiver);
                return;
            }
            if (isGroovyCallSiteConstructor(opcode, owner, name, descriptor, argValues)) {
                push(Value.STANDARD_INSTANCE);
                return;
            }
            if (isGroovyCastToStandard(opcode, owner, name, descriptor, argValues)) {
                push(Value.STANDARD_INSTANCE);
                return;
            }
            pushReturnType(Type.getReturnType(descriptor));
        }

        @Override
        public void visitInvokeDynamicInsn(
                String name,
                String descriptor,
                Handle bootstrapMethodHandle,
                Object... bootstrapMethodArguments) {
            if (skipInstruction()) {
                return;
            }
            Type[] argTypes = Type.getArgumentTypes(descriptor);
            Value[] argValues = popArguments(argTypes);
            if (this.aborted) {
                return;
            }
            Type returnType = Type.getReturnType(descriptor);
            if (isGroovyIndyStandardConstructor(name, argTypes, returnType, bootstrapMethodHandle, argValues)) {
                push(Value.STANDARD_INSTANCE);
                return;
            }
            if (isGroovyIndyCastToStandard(name, returnType, bootstrapMethodHandle, argValues)) {
                push(Value.STANDARD_INSTANCE);
                return;
            }
            pushReturnType(returnType);
        }

        @Override
        public void visitLdcInsn(Object value) {
            if (skipInstruction()) {
                return;
            }
            if (value instanceof Type type &&
                    type.getSort() == Type.OBJECT &&
                    isStandardInternalName(type.getInternalName())) {
                push(Value.STANDARD_CLASS_LITERAL);
            }
            else if (value instanceof Long || value instanceof Double) {
                pushCat2();
            }
            else {
                push(Value.UNKNOWN);
            }
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            if (skipInstruction()) {
                return;
            }
            pop(numDimensions);
            push(Value.UNKNOWN);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            if (skipInstruction()) {
                return;
            }
            if (this.visitedLabels.contains(label)) {
                this.aborted = true;
                return;
            }
            switch (opcode) {
                case Opcodes.GOTO:
                    mergeToLabel(label);
                    this.reachable = false;
                    break;
                case Opcodes.IFEQ:
                case Opcodes.IFNE:
                case Opcodes.IFLT:
                case Opcodes.IFGE:
                case Opcodes.IFGT:
                case Opcodes.IFLE:
                case Opcodes.IFNULL:
                case Opcodes.IFNONNULL:
                    pop(1);
                    mergeToLabel(label);
                    break;
                case Opcodes.IF_ICMPEQ:
                case Opcodes.IF_ICMPNE:
                case Opcodes.IF_ICMPLT:
                case Opcodes.IF_ICMPGE:
                case Opcodes.IF_ICMPGT:
                case Opcodes.IF_ICMPLE:
                case Opcodes.IF_ACMPEQ:
                case Opcodes.IF_ACMPNE:
                    pop(2);
                    mergeToLabel(label);
                    break;
                default:
                    this.aborted = true;
                    break;
            }
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            if (skipInstruction()) {
                return;
            }
            pop(1);
            mergeSwitchTargets(dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            if (skipInstruction()) {
                return;
            }
            pop(1);
            mergeSwitchTargets(dflt, labels);
        }

        @Override
        public void visitEnd() {
            boolean guaranteedStandard = !this.aborted && this.sawReturn && this.allReturnsStandard;
            this.owner.recordMethodResult(guaranteedStandard);
        }

        private boolean skipInstruction() {
            return this.aborted || !this.reachable;
        }

        private void mergeSwitchTargets(Label dflt, Label[] labels) {
            if (this.visitedLabels.contains(dflt)) {
                this.aborted = true;
                return;
            }
            mergeToLabel(dflt);
            for (Label label : labels) {
                if (this.visitedLabels.contains(label)) {
                    this.aborted = true;
                    return;
                }
                mergeToLabel(label);
            }
            this.reachable = false;
        }

        private void mergeToLabel(Label label) {
            if (this.aborted) {
                return;
            }
            Frame existing = this.pendingFrames.get(label);
            if (existing == null) {
                this.pendingFrames.put(label, new Frame(this.stack, this.locals));
                return;
            }
            if (existing.stack.size() != this.stack.size()) {
                this.aborted = true;
                return;
            }
            for (int i = 0; i < existing.stack.size(); i++) {
                if (existing.stack.get(i) != this.stack.get(i)) {
                    existing.stack.set(i, Value.UNKNOWN);
                }
            }
            int maxLocals = Math.max(existing.locals.size(), this.locals.size());
            while (existing.locals.size() < maxLocals) {
                existing.locals.add(Value.UNKNOWN);
            }
            for (int i = 0; i < maxLocals; i++) {
                Value current = i < this.locals.size() ? this.locals.get(i) : Value.UNKNOWN;
                if (existing.locals.get(i) != current) {
                    existing.locals.set(i, Value.UNKNOWN);
                }
            }
        }

        private void mergeIntoCurrent(Frame incoming) {
            if (incoming.stack.size() != this.stack.size()) {
                this.aborted = true;
                return;
            }
            for (int i = 0; i < this.stack.size(); i++) {
                if (this.stack.get(i) != incoming.stack.get(i)) {
                    this.stack.set(i, Value.UNKNOWN);
                }
            }
            int maxLocals = Math.max(this.locals.size(), incoming.locals.size());
            while (this.locals.size() < maxLocals) {
                this.locals.add(Value.UNKNOWN);
            }
            for (int i = 0; i < maxLocals; i++) {
                Value other = i < incoming.locals.size() ? incoming.locals.get(i) : Value.UNKNOWN;
                if (this.locals.get(i) != other) {
                    this.locals.set(i, Value.UNKNOWN);
                }
            }
        }

        private Value[] popArguments(Type[] argTypes) {
            Value[] values = new Value[argTypes.length];
            for (int i = argTypes.length - 1; i >= 0; i--) {
                if (isCategory2(argTypes[i])) {
                    pop(2);
                    values[i] = Value.UNKNOWN;
                }
                else {
                    values[i] = popValue();
                }
            }
            return values;
        }

        private void promoteUninitialized(Value uninit) {
            for (int i = 0; i < this.stack.size(); i++) {
                if (this.stack.get(i) == uninit) {
                    this.stack.set(i, Value.STANDARD_INSTANCE);
                }
            }
            for (int i = 0; i < this.locals.size(); i++) {
                if (this.locals.get(i) == uninit) {
                    this.locals.set(i, Value.STANDARD_INSTANCE);
                }
            }
        }

        private void pushReturnType(Type returnType) {
            if (returnType.getSort() == Type.VOID) {
                return;
            }
            if (isCategory2(returnType)) {
                pushCat2();
            }
            else {
                push(Value.UNKNOWN);
            }
        }

        private void push(Value value) {
            this.stack.add(value);
        }

        private void pushCat2() {
            this.stack.add(Value.UNKNOWN);
            this.stack.add(Value.CAT2);
        }

        private Value popValue() {
            if (this.stack.isEmpty()) {
                this.aborted = true;
                return Value.UNKNOWN;
            }
            return this.stack.remove(this.stack.size() - 1);
        }

        private void pop(int count) {
            if (this.stack.size() < count) {
                this.aborted = true;
                this.stack.clear();
                return;
            }
            for (int i = 0; i < count; i++) {
                this.stack.remove(this.stack.size() - 1);
            }
        }

        private void dup() {
            if (this.stack.isEmpty()) {
                this.aborted = true;
                return;
            }
            this.stack.add(this.stack.get(this.stack.size() - 1));
        }

        private void dupX1() {
            if (this.stack.size() < 2) {
                this.aborted = true;
                return;
            }
            Value a = popValue();
            Value b = popValue();
            push(a);
            push(b);
            push(a);
        }

        private void dupX2() {
            if (this.stack.size() < 3) {
                this.aborted = true;
                return;
            }
            Value a = popValue();
            Value b = popValue();
            Value c = popValue();
            push(a);
            push(c);
            push(b);
            push(a);
        }

        private void dup2() {
            if (this.stack.size() < 2) {
                this.aborted = true;
                return;
            }
            Value a = this.stack.get(this.stack.size() - 1);
            Value b = this.stack.get(this.stack.size() - 2);
            push(b);
            push(a);
        }

        private void dup2X1() {
            if (this.stack.size() < 3) {
                this.aborted = true;
                return;
            }
            Value a = popValue();
            Value b = popValue();
            Value c = popValue();
            push(b);
            push(a);
            push(c);
            push(b);
            push(a);
        }

        private void dup2X2() {
            if (this.stack.size() < 4) {
                this.aborted = true;
                return;
            }
            Value a = popValue();
            Value b = popValue();
            Value c = popValue();
            Value d = popValue();
            push(b);
            push(a);
            push(d);
            push(c);
            push(b);
            push(a);
        }

        private void swap() {
            if (this.stack.size() < 2) {
                this.aborted = true;
                return;
            }
            Value a = popValue();
            Value b = popValue();
            push(a);
            push(b);
        }

        private Value getLocal(int index) {
            return index >= 0 && index < this.locals.size() ? this.locals.get(index) : Value.UNKNOWN;
        }

        private void setLocal(int index, Value value) {
            while (this.locals.size() <= index) {
                this.locals.add(Value.UNKNOWN);
            }
            this.locals.set(index, value);
        }

        private static boolean isCategory2(Type type) {
            return type.getSort() == Type.LONG || type.getSort() == Type.DOUBLE;
        }

        private static boolean isGroovyCallSiteConstructor(
                int opcode,
                String owner,
                String name,
                String descriptor,
                Value[] argValues) {
            return opcode == Opcodes.INVOKEINTERFACE &&
                    GROOVY_CALL_SITE_INTERNAL_NAME.equals(owner) &&
                    "callConstructor".equals(name) &&
                    "(Ljava/lang/Object;)Ljava/lang/Object;".equals(descriptor) &&
                    argValues.length == 1 &&
                    argValues[0] == Value.STANDARD_CLASS_LITERAL;
        }

        private static boolean isGroovyCastToStandard(
                int opcode,
                String owner,
                String name,
                String descriptor,
                Value[] argValues) {
            return opcode == Opcodes.INVOKESTATIC &&
                    (GROOVY_SCRIPT_BYTECODE_ADAPTER_INTERNAL_NAME.equals(owner) ||
                            GROOVY_TYPE_TRANSFORMATION_INTERNAL_NAME.equals(owner)) &&
                    "castToType".equals(name) &&
                    "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;".equals(descriptor) &&
                    argValues.length == 2 &&
                    argValues[0] == Value.STANDARD_INSTANCE &&
                    argValues[1] == Value.STANDARD_CLASS_LITERAL;
        }

        private static boolean isGroovyIndyBootstrap(Handle bootstrapMethodHandle) {
            String owner = bootstrapMethodHandle.getOwner();
            return owner.startsWith("org/codehaus/groovy/vmplugin/") && owner.endsWith("/IndyInterface");
        }

        private static boolean isGroovyIndyStandardConstructor(
                String name,
                Type[] argTypes,
                Type returnType,
                Handle bootstrapMethodHandle,
                Value[] argValues) {
            return isGroovyIndyBootstrap(bootstrapMethodHandle) &&
                    "init".equals(name) &&
                    argTypes.length == 1 &&
                    argValues.length == 1 &&
                    argValues[0] == Value.STANDARD_CLASS_LITERAL &&
                    returnType.getSort() == Type.OBJECT &&
                    (OBJECT_INTERNAL_NAME.equals(returnType.getInternalName()) ||
                            isStandardInternalName(returnType.getInternalName()));
        }

        private static boolean isGroovyIndyCastToStandard(
                String name,
                Type returnType,
                Handle bootstrapMethodHandle,
                Value[] argValues) {
            return isGroovyIndyBootstrap(bootstrapMethodHandle) &&
                    "cast".equals(name) &&
                    argValues.length == 1 &&
                    argValues[0] == Value.STANDARD_INSTANCE &&
                    returnType.getSort() == Type.OBJECT &&
                    isStandardInternalName(returnType.getInternalName());
        }
    }
}
