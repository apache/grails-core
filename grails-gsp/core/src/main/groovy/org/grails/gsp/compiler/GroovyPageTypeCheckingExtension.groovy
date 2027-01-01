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

package org.grails.gsp.compiler

import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassCodeExpressionTransformer
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.DynamicVariable
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.Variable
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.BinaryExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.DeclarationExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.PropertyExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.ForStatement
import org.codehaus.groovy.ast.stmt.Statement
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.syntax.Types
import org.codehaus.groovy.transform.stc.GroovyTypeCheckingExtensionSupport
import org.codehaus.groovy.transform.stc.StaticTypesMarker

import org.grails.gsp.GroovyPage
import org.grails.taglib.index.TagLibraryIndex

/**
 * CompileStatic type checking extension for GSPs
 *
 * This makes all unresolved property, variable and method calls dynamic
 *
 */
class GroovyPageTypeCheckingExtension extends GroovyTypeCheckingExtensionSupport.TypeCheckingDSL {

    /**
     * The operators the class writer emits directly, rather than leaving to a call site.
     *
     * <p>These are the ones that cannot be handed a receiver of no known type. Handing them one
     * reports the method the writer was about to call -- {@code remainder()}, {@code leftShift()} --
     * or, for {@code <=>}, fails inside the transformer with an index out of bounds, none of which
     * says anything a page can act on. An equality or logical operator is not among them: those
     * report a type error of their own, so the receiver of one is resolved the way anything else is.</p>
     *
     * <p>Listed by token rather than by symbol, which is not the same thing: {@code %} is
     * {@code REMAINDER} and {@code MOD} is emitted by nothing, so listing only the latter left
     * {@code %} uncovered.</p>
     */
    private static final Set<Integer> WRITTEN_INTO_THE_CLASS = [
            Types.LEFT_SQUARE_BRACKET,
            Types.PLUS, Types.MINUS, Types.MULTIPLY, Types.DIVIDE, Types.INTDIV, Types.MOD,
            Types.REMAINDER, Types.POWER, Types.COMPARE_TO,
            Types.LEFT_SHIFT, Types.RIGHT_SHIFT, Types.RIGHT_SHIFT_UNSIGNED,
            Types.BITWISE_AND, Types.BITWISE_OR, Types.BITWISE_XOR,
            Types.PLUS_EQUAL, Types.MINUS_EQUAL, Types.MULTIPLY_EQUAL, Types.DIVIDE_EQUAL,
            Types.INTDIV_EQUAL, Types.MOD_EQUAL, Types.REMAINDER_EQUAL, Types.POWER_EQUAL,
            Types.LEFT_SHIFT_EQUAL, Types.RIGHT_SHIFT_EQUAL, Types.RIGHT_SHIFT_UNSIGNED_EQUAL,
            Types.BITWISE_AND_EQUAL, Types.BITWISE_OR_EQUAL, Types.BITWISE_XOR_EQUAL] as Set

    /**
     * Names the framework binds into every page whose members are answered at runtime rather than
     * declared: {@code grailsApplication.controllerClasses} is matched against a name and answered
     * from the artefact handlers, an open set no interface enumerates, and what pages read from the
     * application context belongs to an implementation rather than to the interface. Every other name
     * the framework binds is declared on the page with the type it holds, and is checked normally.
     */
    private static final Set<String> FRAMEWORK_DYNAMIC_NAMES =
            ['grailsApplication', 'applicationContext'] as Set

    /**
     * Tag libraries compiled ahead of this page, discovered from their compile-time descriptors.
     * <p>
     * Where the {@code taglibs} directive only states which namespaces a page is permitted to use,
     * this states which tags actually exist. That removes the need to declare namespaces by hand for
     * tag libraries that were on the compile classpath, and turns a call to a misspelled tag from
     * something deferred to runtime dispatch into something reported when the page is compiled.
     * <p>
     * Read from the class loader compiling the page rather than from this extension's own, and cached
     * against that loader rather than in a field here, so that one project's tag libraries are not
     * carried into the next compilation in the same Gradle daemon.
     */
    private TagLibraryIndex getTagLibraryIndex() {
        TagLibraryIndex.forClassLoader(typeCheckingVisitor?.sourceUnit?.classLoader)
    }

    @Override
    Object run() {
        ClassNode configAnnotationClassNode = ClassHelper.make(GroovyPageTypeCheckingConfig)

        beforeVisitClass { ClassNode classNode ->
            newScope {
                allowedTagLibs = [] as Set
                pageScopeVariables = [] as Set
                dynamicProperties = [] as Set
                operatorReceivers = [] as Set
                implicitItVariables = [] as Set
                undeclaredDynamicVariables = [] as Set
                strict = false
            }
            AnnotationNode configAnnotation = classNode.getAnnotations(configAnnotationClassNode)?.find { it }
            if (configAnnotation) {
                currentScope.allowedTagLibs = namesFrom(configAnnotation, 'taglibs')
                currentScope.pageScopeVariables = namesFrom(configAnnotation, 'pageScopeVariables')
                currentScope.strict = configAnnotation.getMember('strict')?.text == 'true'
            }
            // What a page reads from these is answered at runtime rather than declared -- an artefact
            // property matched against a name, an implementation member behind an interface -- so they
            // are resolved the way a page that is not compiled statically resolves them.
            currentScope.allowedTagLibs.addAll(FRAMEWORK_DYNAMIC_NAMES)
            // Namespaces backed by a compiled tag library need no declaration: their tags are known.
            currentScope.allowedTagLibs.addAll(tagLibraryIndex.namespaces)
            currentScope.allowedTagLibs.addAll(tagLibraryIndex.dynamicNamespaces)
        }

        unresolvedProperty { PropertyExpression pe ->
            if (isOperatorReceiver(pe)) {
                return null
            }
            if (isThisTheReceiver(pe) && currentScope.allowedTagLibs.contains(pe.propertyAsString)) {
                currentScope.dynamicProperties << pe
                return makeDynamic(pe)
            }
            // A property read from something the page introduced is decided at render time along with
            // the value it is read from, so it follows that value rather than being reported here.
            if (currentScope.dynamicProperties.contains(pe.objectExpression) ||
                    isPageScopeVariable(pe.objectExpression) ||
                    isImplicitItVariable(pe.objectExpression)) {
                currentScope.dynamicProperties << pe
                return makeDynamic(pe)
            }
            if (!currentScope.strict && isUnknownReceiver(pe.objectExpression)) {
                currentScope.dynamicProperties << pe
                return makeDynamic(pe)
            }
        }

        unresolvedVariable { VariableExpression ve ->
            if (isOperatorReceiver(ve)) {
                return null
            }
            if (currentScope.allowedTagLibs.contains(ve.name) ||
                    currentScope.pageScopeVariables.contains(ve.name) ||
                    isImplicitItVariable(ve)) {
                currentScope.dynamicProperties << ve
                return makeDynamic(ve)
            }
            if (!currentScope.strict) {
                currentScope.dynamicProperties << ve
                return makeDynamic(ve)
            }
        }

        methodNotFound { receiver, name, argList, argTypes, call ->
            if (isOperatorReceiver(call)) {
                return null
            }
            if (isThisTheReceiver(call)) {
                // An unqualified call in a page is resolved against the model the page was rendered
                // with before it reaches a tag, and that model is not known here, so such a call is
                // left dynamic and never judged as a tag. A call that names its namespace, and one
                // written as markup, are checked where they are compiled.
                return makeDynamic(call)
            }
            def objectExpression = call.objectExpression
            if (objectExpression == null) {
                return null
            }
            // A call naming its namespace is reported where it is rewritten, by
            // CompiledTagCallRewriter, which sees every page rather than only a statically compiled
            // one. Reporting it here as well would report it twice.
            if (currentScope.dynamicProperties.contains(objectExpression)) {
                currentScope.dynamicProperties << call
                return makeDynamic(call)
            }
            // GROOVY-12041: Groovy 5 resolves receivers inherited through getProperty(String) as dynamic
            // before unresolvedVariable/unresolvedProperty can record them. Use the marker Groovy places on
            // those expressions, but still require the receiver name to be an allowed taglib namespace.
            if (isAllowedDynamicTaglibNamespace(objectExpression)) {
                currentScope.dynamicProperties << call
                return makeDynamic(call)
            }
            if (isImplicitItVariable(objectExpression)) {
                currentScope.dynamicProperties << call
                return makeDynamic(call)
            }
            // A call on a receiver that resolved to Object is a call on something this page never knew
            // the type of. Reporting it says nothing the page can act on, and the same call in a page
            // that is not compiled statically runs; it is only reported where strictness was asked for.
            if (!currentScope.strict &&
                    (isPageScopeVariable(objectExpression) || isUnknownReceiver(objectExpression))) {
                return makeDynamic(call)
            }
            if (objectExpression instanceof VariableExpression && isUndeclaredDynamicVariable(objectExpression)) {
                reportUndeclaredDynamicVariable(objectExpression)
                return makeDynamic(call)
            }
        }

        beforeVisitMethod { MethodNode methodNode ->
            currentScope.operatorReceivers = collectOperatorReceivers(methodNode)
            currentScope.implicitItVariables = collectImplicitItVariables(methodNode)
        }

        afterVisitMethod { MethodNode methodNode ->
            reportUndeclaredDynamicVariables(methodNode)
            reportOperatorsOnValuesOfNoKnownType(methodNode)
        }
    }

    /**
     * Reports an operator applied to a value of no known type, whatever gave it that type.
     *
     * <p>The receiver of one is held back from being resolved dynamically, which reports the names
     * that go through this extension. It does not reach a closure parameter: nothing declared it and
     * nothing resolved it, type checking simply inferred {@code Object} for it, so the operator
     * passes the check and fails in the class writer instead, which is the wrong place to hear about
     * it. Asking the type of every such receiver once the method has been visited catches those too,
     * and reports them the same way.</p>
     */
    private void reportOperatorsOnValuesOfNoKnownType(MethodNode methodNode) {
        methodNode.code?.visit(new CodeVisitorSupport() {
            @Override
            void visitBinaryExpression(BinaryExpression expression) {
                if (expression.operation.type in WRITTEN_INTO_THE_CLASS && isUnknownReceiver(expression.leftExpression)) {
                    reportOperatorOnUnknownType(expression)
                }
                super.visitBinaryExpression(expression)
            }
        })
    }

    private void reportOperatorOnUnknownType(BinaryExpression expression) {
        Expression receiver = expression.leftExpression
        String described = describe(receiver)
        // Keyed by where it is written rather than by the description: everything that is not a plain
        // name describes itself the same way, so keying on that reported the first such operator in a
        // page and swallowed the rest.
        String key = receiver instanceof VariableExpression ? "operator:$described" : "operator@${positionOf(receiver)}"
        if (currentScope.undeclaredDynamicVariables.add(key)) {
            typeCheckingVisitor.addStaticTypeError(
                    "The type of ${described} is not known here, and [${expression.operation.text}] cannot be " +
                            'applied to it. Declare it in the model directive, or give it a type where it is ' +
                            'introduced.', expression.leftExpression)
        }
    }

    private static String describe(Expression expression) {
        expression instanceof VariableExpression ? "[${((VariableExpression) expression).name}]" : 'this value'
    }

    private void reportUndeclaredDynamicVariables(MethodNode methodNode) {
        methodNode.code?.visit(new CodeVisitorSupport() {
            @Override
            void visitVariableExpression(VariableExpression expression) {
                if (isUndeclaredDynamicVariable(expression)) {
                    reportUndeclaredDynamicVariable(expression)
                }
                super.visitVariableExpression(expression)
            }
        })
    }

    private boolean isUndeclaredDynamicVariable(VariableExpression expression) {
        if (expression.thisExpression || expression.superExpression) {
            return false
        }
        if (expression.getNodeMetaData(StaticTypesMarker.DYNAMIC_RESOLUTION) == null) {
            return false
        }
        // An operator applied to something of no known type is reported whatever was asked for, and
        // before the exemptions below, which is the whole point of it being here: the receiver
        // resolves through the getProperty this page inherits, and the class writer fails with a
        // GroovyBugError rather than an error when it writes an operator against such a receiver.
        // Reporting it is what keeps the compilation from reaching that.
        if (isOperatorReceiver(expression)) {
            return true
        }
        if (!currentScope.strict) {
            // A page that has not declared its model reads the model it was rendered with, which is
            // how a page that is not compiled statically reads it. Only strictness asks for it back.
            return false
        }
        if (currentScope.allowedTagLibs.contains(expression.name)) {
            return false
        }
        if (currentScope.pageScopeVariables.contains(expression.name)) {
            return false
        }
        if (isImplicitItVariable(expression)) {
            return false
        }
        true
    }

    /**
     * The expressions an operator is applied to, which are what must not be resolved dynamically.
     *
     * <p>Resolving a name dynamically works where it is read from or called, because both go through
     * a call site the compiler can leave to the runtime. An operator does not: a subscript is written
     * as {@code getAt} straight into the class, and the writer that does it fails with a
     * {@code GroovyBugError} rather than an error a page can act on when it is handed a receiver whose
     * type was never established. Those are left alone, so that {@code rows[0]} on something the page
     * never declared is reported as the type error it is.</p>
     */
    private static Set<String> collectOperatorReceivers(MethodNode methodNode) {
        Set<String> receivers = [] as Set
        methodNode.code?.visit(new CodeVisitorSupport() {
            @Override
            void visitBinaryExpression(BinaryExpression expression) {
                if (expression.operation.type in WRITTEN_INTO_THE_CLASS) {
                    receivers.add(positionOf(expression.leftExpression))
                }
                super.visitBinaryExpression(expression)
            }
        })
        receivers
    }

    /**
     * Source positions of implicit {@code it} references lexically inside the body of a
     * GSP iteration tag ({@code <g:each>}, {@code <g:collect>}, {@code <g:findAll>}, {@code <g:grep>})
     * that omitted {@code var}, excluding closures or inner scopes that bind their own {@code it}.
     *
     * <p>When the page declares a model field or property named {@code it}, Groovy resolves
     * {@code it} to that class member before static type checking runs. Inside an implicit iteration
     * tag body, such references are rewritten to read the current loop element from the page binding
     * so the loop element shadows the model field while leaving references outside the tag bound to
     * the typed model field.</p>
     */
    private Set<String> collectImplicitItVariables(MethodNode methodNode) {
        Set<String> positions = [] as Set
        ClassNode declaringClass = methodNode.declaringClass
        boolean rebindModelFieldIt = hasDeclaredItMember(declaringClass)
        int implicitItDepth = 0
        ClassCodeExpressionTransformer transformer = new ClassCodeExpressionTransformer() {
            @Override
            protected SourceUnit getSourceUnit() {
                typeCheckingVisitor?.sourceUnit
            }

            @Override
            void visitForLoop(ForStatement forLoop) {
                if (isImplicitItForLoop(forLoop)) {
                    forLoop.setCollectionExpression(transform(forLoop.collectionExpression))
                    implicitItDepth++
                    try {
                        forLoop.loopBlock?.visit(this)
                    } finally {
                        implicitItDepth--
                    }
                    return
                }
                super.visitForLoop(forLoop)
            }

            @Override
            Expression transform(Expression exp) {
                if (exp == null) {
                    return null
                }
                if (exp instanceof ClosureExpression) {
                    ClosureExpression closure = (ClosureExpression) exp
                    if (closure.parameters != null) {
                        for (Parameter p : closure.parameters) {
                            if (p.hasInitialExpression()) {
                                p.setInitialExpression(transform(p.initialExpression))
                            }
                        }
                    }
                    visitClosureExpression(closure)
                    return closure
                }
                if (rebindModelFieldIt && implicitItDepth > 0 &&
                        exp instanceof BinaryExpression && !(exp instanceof DeclarationExpression)) {
                    BinaryExpression binary = (BinaryExpression) exp
                    if (Types.isAssignment(binary.operation.type) &&
                            isImplicitItReference(binary.leftExpression, declaringClass)) {
                        Expression transformedRight = transform(binary.rightExpression)
                        if (binary.operation.type == Types.ASSIGN) {
                            return createChangeItCall(transformedRight, binary)
                        }
                        reportOperatorOnUnknownType(binary)
                        binary.setRightExpression(transformedRight)
                        return binary
                    }
                }
                if (implicitItDepth > 0 && exp instanceof VariableExpression) {
                    VariableExpression ve = (VariableExpression) exp
                    if (isImplicitItReference(ve, declaringClass)) {
                        if (rebindModelFieldIt) {
                            return createBindingItCall(ve, positions)
                        }
                        positions.add(positionOf(ve))
                    }
                    return ve
                }
                exp.transformExpression(this)
            }
        }
        methodNode.code?.visit(transformer)
        positions
    }

    private static boolean hasDeclaredItMember(ClassNode declaringClass) {
        if (declaringClass == null) {
            return false
        }
        declaringClass.getDeclaredField('it') != null ||
                declaringClass.getProperty('it') != null ||
                declaringClass.getGetterMethod('getIt') != null
    }

    private static boolean isImplicitItReference(Expression expr, ClassNode declaringClass) {
        if (!(expr instanceof VariableExpression)) {
            return false
        }
        VariableExpression ve = (VariableExpression) expr
        if ('it' != ve.name) {
            return false
        }
        Variable accessed = ve.accessedVariable
        if (accessed instanceof DynamicVariable) {
            return true
        }
        if (declaringClass == null) {
            return false
        }
        if (accessed instanceof FieldNode) {
            return ((FieldNode) accessed).owner == declaringClass
        }
        if (accessed instanceof PropertyNode) {
            return ((PropertyNode) accessed).declaringClass == declaringClass
        }
        false
    }

    private static MethodCallExpression createBindingItCall(VariableExpression ve, Set<String> positions) {
        VariableExpression thisExpr = new VariableExpression('this')
        MethodCallExpression getBindingCall = new MethodCallExpression(
                thisExpr, 'getBinding', MethodCallExpression.NO_ARGUMENTS)
        getBindingCall.implicitThis = false
        MethodCallExpression getVariableCall = new MethodCallExpression(
                getBindingCall, 'getVariable', new ArgumentListExpression(new ConstantExpression('it')))
        getVariableCall.implicitThis = false
        getVariableCall.setSourcePosition(ve)
        positions.add(positionOf(getVariableCall))
        getVariableCall
    }

    private static MethodCallExpression createChangeItCall(Expression value, Expression source) {
        VariableExpression thisExpr = new VariableExpression('this')
        MethodCallExpression call = new MethodCallExpression(
                thisExpr, 'changeItVariable', new ArgumentListExpression(value))
        call.implicitThis = false
        call.setSourcePosition(source)
        call
    }

    private static boolean isImplicitItForLoop(ForStatement forLoop) {
        Parameter variable = forLoop.variable
        if (variable == null || !variable.name.startsWith('_it')) {
            return false
        }
        Statement loopBlock = forLoop.loopBlock
        if (!(loopBlock instanceof BlockStatement)) {
            return false
        }
        List<Statement> statements = ((BlockStatement) loopBlock).statements
        if (statements.isEmpty()) {
            return false
        }
        Statement first = statements.get(0)
        if (!(first instanceof ExpressionStatement)) {
            return false
        }
        Expression expr = ((ExpressionStatement) first).expression
        if (!(expr instanceof MethodCallExpression)) {
            return false
        }
        MethodCallExpression call = (MethodCallExpression) expr
        call.implicitThis && 'changeItVariable' == call.methodAsString
    }

    private boolean isImplicitItVariable(Expression expression) {
        if (expression instanceof VariableExpression) {
            return 'it' == ((VariableExpression) expression).name &&
                    currentScope.implicitItVariables?.contains(positionOf(expression))
        }
        expression instanceof MethodCallExpression &&
                'getVariable' == ((MethodCallExpression) expression).methodAsString &&
                currentScope.implicitItVariables?.contains(positionOf(expression))
    }

    /**
     * Where an expression is written, which is how one collected before the visit is recognised during
     * it: type checking does not hand back the node that was collected, so identity says nothing.
     */
    private static String positionOf(Expression expression) {
        "${expression.lineNumber}:${expression.columnNumber}:${expression.lastLineNumber}:${expression.lastColumnNumber}"
    }

    private boolean isOperatorReceiver(Expression expression) {
        expression != null && currentScope.operatorReceivers?.contains(positionOf(expression))
    }

    /**
     * Whether the type of what a member is read from is not known, which is what {@code Object} means
     * for an expression in a page: nothing said what it holds.
     *
     * <p>Asked of the visitor rather than read from the expression, because a closure parameter
     * carries its type there and not in its own metadata, and those are most of what a page reads
     * from.</p>
     */
    private boolean isUnknownReceiver(Expression expression) {
        expression != null && ClassHelper.OBJECT_TYPE == getType(expression)
    }

    private boolean isPageScopeVariable(Expression expression) {
        expression instanceof VariableExpression &&
                currentScope.pageScopeVariables.contains(((VariableExpression) expression).name)
    }

    private static Set<String> namesFrom(AnnotationNode annotation, String member) {
        Expression expression = annotation.getMember(member)
        expression instanceof ListExpression ?
                ListExpression.cast(expression).expressions.collect([] as Set) { it.text.trim() } : ([] as Set)
    }

    private void reportUndeclaredDynamicVariable(VariableExpression expression) {
        if (!currentScope.undeclaredDynamicVariables.add(expression.name)) {
            return
        }
        if (isOperatorReceiver(expression)) {
            typeCheckingVisitor.addStaticTypeError(
                    "The type of [${expression.name}] is not known here, and an operator cannot be applied to it. " +
                            'Declare it in the model directive, or give it a type where it is introduced.', expression)
            return
        }
        typeCheckingVisitor.addStaticTypeError("The variable [${expression.name}] is undeclared.", expression)
    }

    private boolean isAllowedDynamicTaglibNamespace(Expression objectExpression) {
        if (objectExpression.getNodeMetaData(StaticTypesMarker.DYNAMIC_RESOLUTION) == null) {
            return false
        }

        String namespaceName = null
        if (objectExpression instanceof VariableExpression) {
            namespaceName = ((VariableExpression) objectExpression).name
        } else if (objectExpression instanceof PropertyExpression && isThisTheReceiver(objectExpression)) {
            namespaceName = ((PropertyExpression) objectExpression).propertyAsString
        }

        // Same reasoning as GROOVY-12041 above for a name the page introduced: Groovy has already
        // resolved the receiver dynamically by the time the call is looked at, so the name is what
        // there is to go on.
        namespaceName != null &&
                (currentScope.allowedTagLibs.contains(namespaceName) ||
                        currentScope.pageScopeVariables.contains(namespaceName))
    }

    def isThisTheReceiver(expr) {
        expr.implicitThis || (expr.objectExpression instanceof VariableExpression && expr.objectExpression.thisExpression)
    }
}
