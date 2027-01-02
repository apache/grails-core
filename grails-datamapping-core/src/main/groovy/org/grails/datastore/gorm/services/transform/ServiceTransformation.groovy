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
package org.grails.datastore.gorm.services.transform

import java.beans.Introspector
import java.lang.reflect.Modifier

import groovy.transform.CompilationUnitAware
import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.ConstructorNode
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.tools.GenericsUtils
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.control.io.FileReaderSource
import org.codehaus.groovy.control.io.ReaderSource
import org.codehaus.groovy.control.io.URLReaderSource
import org.codehaus.groovy.transform.ASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation
import org.codehaus.groovy.transform.trait.TraitComposer

import groovyjarjarasm.asm.Opcodes

import org.springframework.transaction.PlatformTransactionManager

import grails.gorm.services.Service
import grails.gorm.transactions.NotTransactional
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional
import org.apache.grails.common.compiler.GroovyTransformOrder
import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.gorm.services.Implemented
import org.grails.datastore.gorm.services.ServiceEnhancer
import org.grails.datastore.gorm.services.ServiceImplementer
import org.grails.datastore.gorm.services.ServiceImplementerAdapter
import org.grails.datastore.gorm.services.implementers.AdaptedImplementer
import org.grails.datastore.gorm.services.implementers.CountByImplementer
import org.grails.datastore.gorm.services.implementers.CountImplementer
import org.grails.datastore.gorm.services.implementers.CountWhereImplementer
import org.grails.datastore.gorm.services.implementers.DeleteImplementer
import org.grails.datastore.gorm.services.implementers.DeleteWhereImplementer
import org.grails.datastore.gorm.services.implementers.FindAllByImplementer
import org.grails.datastore.gorm.services.implementers.FindAllByInterfaceProjectionImplementer
import org.grails.datastore.gorm.services.implementers.FindAllImplementer
import org.grails.datastore.gorm.services.implementers.FindAllInterfaceProjectionImplementer
import org.grails.datastore.gorm.services.implementers.FindAllPropertyProjectionImplementer
import org.grails.datastore.gorm.services.implementers.FindAllStringQueryImplementer
import org.grails.datastore.gorm.services.implementers.FindAllWhereImplementer
import org.grails.datastore.gorm.services.implementers.FindAndDeleteImplementer
import org.grails.datastore.gorm.services.implementers.FindOneByImplementer
import org.grails.datastore.gorm.services.implementers.FindOneByInterfaceProjectionImplementer
import org.grails.datastore.gorm.services.implementers.FindOneImplementer
import org.grails.datastore.gorm.services.implementers.FindOneInterfaceProjectionImplementer
import org.grails.datastore.gorm.services.implementers.FindOneInterfaceProjectionStringQueryImplementer
import org.grails.datastore.gorm.services.implementers.FindOneInterfaceProjectionWhereImplementer
import org.grails.datastore.gorm.services.implementers.FindOnePropertyProjectionImplementer
import org.grails.datastore.gorm.services.implementers.FindOneStringQueryImplementer
import org.grails.datastore.gorm.services.implementers.FindOneWhereImplementer
import org.grails.datastore.gorm.services.implementers.SaveImplementer
import org.grails.datastore.gorm.services.implementers.UpdateOneImplementer
import org.grails.datastore.gorm.services.implementers.UpdateStringQueryImplementer
import org.grails.datastore.gorm.transactions.transform.TransactionalTransform
import org.grails.datastore.gorm.transform.AbstractTraitApplyingGormASTTransformation
import org.grails.datastore.gorm.validation.jakarta.services.implementers.MethodValidationImplementer
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore
import org.grails.datastore.mapping.core.order.OrderedComparator
import org.grails.datastore.mapping.transactions.TransactionCapableDatastore

import static org.apache.groovy.ast.tools.AnnotatedNodeUtils.markAsGenerated
import static org.codehaus.groovy.ast.tools.GeneralUtils.args
import static org.codehaus.groovy.ast.tools.GeneralUtils.assignS
import static org.codehaus.groovy.ast.tools.GeneralUtils.block
import static org.codehaus.groovy.ast.tools.GeneralUtils.callX
import static org.codehaus.groovy.ast.tools.GeneralUtils.castX
import static org.codehaus.groovy.ast.tools.GeneralUtils.classX
import static org.codehaus.groovy.ast.tools.GeneralUtils.ifElseS
import static org.codehaus.groovy.ast.tools.GeneralUtils.notNullX
import static org.codehaus.groovy.ast.tools.GeneralUtils.param
import static org.codehaus.groovy.ast.tools.GeneralUtils.params
import static org.codehaus.groovy.ast.tools.GeneralUtils.propX
import static org.codehaus.groovy.ast.tools.GeneralUtils.returnS
import static org.codehaus.groovy.ast.tools.GeneralUtils.varX
import static org.grails.datastore.gorm.transform.AstMethodDispatchUtils.callD
import static org.grails.datastore.mapping.reflect.AstUtils.COMPILE_STATIC_TYPE
import static org.grails.datastore.mapping.reflect.AstUtils.ZERO_PARAMETERS
import static org.grails.datastore.mapping.reflect.AstUtils.addAnnotationIfNecessary
import static org.grails.datastore.mapping.reflect.AstUtils.copyAnnotations
import static org.grails.datastore.mapping.reflect.AstUtils.copyParameters
import static org.grails.datastore.mapping.reflect.AstUtils.error
import static org.grails.datastore.mapping.reflect.AstUtils.findAllUnimplementedAbstractMethods
import static org.grails.datastore.mapping.reflect.AstUtils.findAnnotation
import static org.grails.datastore.mapping.reflect.AstUtils.hasAnnotation
import static org.grails.datastore.mapping.reflect.AstUtils.warning

/**
 * Makes a class implement the {@link org.grails.datastore.mapping.services.Service} trait and generates the necessary
 * service loader META-INF/services file.
 *
 * @author Graeme Rocher
 * @since 6.1
 */
@CompileStatic
@GroovyASTTransformation(phase = CompilePhase.SEMANTIC_ANALYSIS)
class ServiceTransformation extends AbstractTraitApplyingGormASTTransformation implements CompilationUnitAware, ASTTransformation {

    private static final ClassNode MY_TYPE = new ClassNode(Service)
    private static final Object APPLIED_MARKER = new Object()
    private static final List<ServiceImplementer> DEFAULT_IMPLEMENTORS = [
            new FindAllImplementer(),
            new FindOneImplementer(),
            new FindAllByImplementer(),
            new FindAllByInterfaceProjectionImplementer(),
            new FindOneByImplementer(),
            new FindOneByInterfaceProjectionImplementer(),
            new FindOneInterfaceProjectionImplementer(),
            new FindAllInterfaceProjectionImplementer(),
            new FindAndDeleteImplementer(),
            new DeleteImplementer(),
            new DeleteWhereImplementer(),
            new SaveImplementer(),
            new UpdateOneImplementer(),
            new FindOnePropertyProjectionImplementer(),
            new FindAllPropertyProjectionImplementer(),
            new FindOneWhereImplementer(),
            new FindOneInterfaceProjectionWhereImplementer(),
            new FindAllWhereImplementer(),
            new FindOneStringQueryImplementer(),
            new FindOneInterfaceProjectionStringQueryImplementer(),
            new FindAllStringQueryImplementer(),
            new UpdateStringQueryImplementer(),
            new CountImplementer(),
            new CountByImplementer(),
            new CountWhereImplementer(),
            new MethodValidationImplementer()] as List<ServiceImplementer>

    private static Iterable<ServiceImplementer> LOADED_IMPLEMENTORS = null
    public static
    final String NO_IMPLEMENTATIONS_MESSAGE = 'No implementations possible for method. Please use an abstract class instead and provide an implementation.'

    @Override
    protected Class getTraitClass() {
        org.grails.datastore.mapping.services.Service
    }

    @Override
    protected ClassNode getAnnotationType() {
        return MY_TYPE
    }

    @Override
    protected Object getAppliedMarker() {
        return APPLIED_MARKER
    }

    @Override
    boolean shouldWeave(AnnotationNode annotationNode, ClassNode classNode) {
        return !Modifier.isAbstract(classNode.modifiers)
    }

    @Override
    void visitAfterTraitApplied(SourceUnit sourceUnit, AnnotationNode annotationNode, ClassNode classNode) {
        // if the class node is an interface we are going to try and generate an implementation
        // and add the implementation as an inner class. If any method of the interface cannot be implemented
        // a compilation error occurs
        boolean isInterface = classNode.isInterface()
        boolean isAbstractClass = !isInterface && Modifier.isAbstract(classNode.modifiers)

        List<FieldNode> propertiesFields = []
        if (isAbstractClass) {
            List<PropertyNode> properties = classNode.getProperties().sort { it.name }
            for (PropertyNode pn in properties) {
                ClassNode propertyType = pn.type
                if (hasAnnotation(propertyType, Service) && propertyType != classNode && Modifier.isPublic(pn.modifiers) && pn.getterBlock == null && pn.setterBlock == null) {
                    FieldNode field = pn.field
                    propertiesFields.add(field)
                    // NOTE:
                    // We intentionally do NOT set a getter block on the abstract class's
                    // PropertyNode here. The previous approach of setting a lazy getter that
                    // referenced varX('datastore') caused two problems under @CompileStatic:
                    //
                    // 1. The 'datastore' field only exists on the generated impl class
                    // 2. StaticTypeCheckingVisitor.visitProperty() throws "Unexpected return
                    //    statement" when encountering ReturnStatement in a property getter block
                    //
                    // Instead, service properties are eagerly populated in the generated
                    // setDatastore() method on the impl class (below).
                }
            }

            List<ConstructorNode> constructors = classNode.getDeclaredConstructors()
            if (!constructors.isEmpty()) {
                error(sourceUnit, classNode, 'Abstract data Services should not define constructors')
            }

        }

        propertiesFields.sort(true) { it.name } // ensure a consistent order of processing fields

        if (isInterface || isAbstractClass) {
            // create a new class to represent the implementation
            String packageName = classNode.packageName ? "${classNode.packageName}." : ''
            ClassNode[] interfaces = isInterface ? ([classNode.plainNodeReference] as ClassNode[]) : new ClassNode[0]
            ClassNode superClass = isInterface ? ClassHelper.OBJECT_TYPE : classNode.plainNodeReference
            String serviceClassName = classNode.nameWithoutPackage
            ClassNode impl = new ClassNode("${packageName}\$${serviceClassName}Implementation", // class name
                    Opcodes.ACC_PUBLIC, // public
                    superClass,
                    interfaces)

            if (!propertiesFields.isEmpty()) {

                ClassNode datastoreType = ClassHelper.make(Datastore)
                FieldNode datastoreField = impl.addField('datastore', Modifier.PRIVATE, datastoreType, null)
                VariableExpression datastoreFieldVar = varX(datastoreField)

                BlockStatement body = block()
                Parameter datastoreParam = param(datastoreType, 'd')
                MethodNode datastoreSetterNode = impl.addMethod('setDatastore', Modifier.PUBLIC, ClassHelper.VOID_TYPE, params(
                        datastoreParam
                ), null, body)
                markAsGenerated(impl, datastoreSetterNode)
                body.addStatement(
                        assignS(datastoreFieldVar, varX(datastoreParam))
                )
                MethodNode datastoreGetterNode = impl.addMethod('getDatastore', Modifier.PUBLIC, datastoreType.plainNodeReference, ZERO_PARAMETERS, null,
                        returnS(datastoreFieldVar)
                )
                markAsGenerated(impl, datastoreGetterNode)
                for (FieldNode fn in propertiesFields) {
                    body.addStatement(
                            assignS(varX(fn), callX(datastoreFieldVar, 'getService', classX(fn.type.plainNodeReference)))
                    )
                }
            }

            copyAnnotations(classNode, impl)
            AnnotationNode serviceAnnotation = findAnnotation(impl, Service)
            if (serviceAnnotation.getMember('name') == null) {
                serviceAnnotation
                        .setMember('name', new ConstantExpression(Introspector.decapitalize(serviceClassName)))
            }
            // add compile static by default
            impl.addAnnotation(new AnnotationNode(COMPILE_STATIC_TYPE))
            // weave the trait class
            ClassExpression ce = (ClassExpression) annotationNode.getMember('value')
            ClassNode targetDomainClass = ce != null ? ce.type : ClassHelper.OBJECT_TYPE
            // weave with generic argument
            weaveTraitWithGenerics(impl, getTraitClass(), targetDomainClass)

            // Auto-inherit datasource from domain class's mapping if the service
            // does not name a connection itself with @Transactional or @ReadOnly
            if (targetDomainClass != ClassHelper.OBJECT_TYPE) {
                def domainConnection = resolveDomainDatasource(targetDomainClass)
                if (domainConnection != null
                        && ConnectionSource.DEFAULT != domainConnection
                        && ConnectionSource.ALL != domainConnection) {
                    final namedConnection = findNamedConnection(classNode)
                    if (namedConnection == null) {
                        applyDomainConnectionToService(classNode, impl, domainConnection)
                    } else if (isAbstractClass) {
                        // the implementation inherits a transaction manager that Spring sets to the default one
                        generateConnectionAwareTransactionManager(impl, namedConnection)
                    }
                }
            }

            List<MethodNode> abstractMethods = findAllUnimplementedAbstractMethods(classNode)
            abstractMethods.sort(true) { it.name } // ensure a consistent order of processing methods

            Iterable<ServiceImplementer> implementers = findServiceImplementors(annotationNode)

            // first go through the existing implemented methods and just enhance them
            if (!isInterface) {
                def sortedMethods = classNode.methods.sort(true) { it.name }
                for (MethodNode existing in (sortedMethods)) {
                    int modifiers = existing.modifiers
                    if (!Modifier.isAbstract(modifiers) && Modifier.isPublic(modifiers) && !existing.isStatic()) {
                        for (ServiceImplementer implementer in implementers) {
                            if (implementer instanceof ServiceEnhancer) {
                                ServiceEnhancer enhancer = (ServiceEnhancer) implementer
                                if (enhancer.doesEnhance(targetDomainClass, existing)) {
                                    enhancer.enhance(targetDomainClass, existing, existing, impl)
                                }
                            }
                        }
                    }
                }
            }

            // go through the abstract methods and implement them
            for (MethodNode method in abstractMethods) {
                // find an implementer that implements the method
                MethodNode methodImpl = null
                for (ServiceImplementer implementer in implementers) {
                    if (implementer.doesImplement(targetDomainClass, method)) {
                        methodImpl = new MethodNode(
                                method.name,
                                Modifier.PUBLIC,
                                GenericsUtils.makeClassSafeWithGenerics(method.returnType, method.returnType.genericsTypes),
                                copyParameters(method.parameters),
                                method.exceptions,
                                new BlockStatement())
                        methodImpl.setDeclaringClass(impl)
                        if (Modifier.isProtected(method.modifiers)) {
                            if (!TransactionalTransform.hasTransactionalAnnotation(methodImpl)) {
                                addAnnotationIfNecessary(methodImpl, NotTransactional)
                            }
                        }
                        implementer.implement(targetDomainClass, method, methodImpl, impl)
                        def implementedAnn = new AnnotationNode(ClassHelper.make(Implemented))
                        Class implementedClass = implementer.getClass()
                        if (implementer instanceof AdaptedImplementer) {
                            implementedClass = ((AdaptedImplementer) implementer).getAdapted().getClass()
                        }
                        implementedAnn.setMember('by', classX(implementedClass))
                        methodImpl.addAnnotation(implementedAnn)
                        markAsGenerated(impl, methodImpl)
                        impl.addMethod(methodImpl)
                        break
                    }
                }

                // the method couldn't be implemented so error
                if (methodImpl == null) {
                    error(sourceUnit, classNode.isPrimaryClassNode() ? method : classNode, "No implementations possible for method '${method.typeDescriptor}'. Please use an abstract class instead and provide an implementation.")
                    break
                } else {
                    for (ServiceImplementer implementer in implementers) {
                        if (implementer instanceof ServiceEnhancer) {
                            ServiceEnhancer enhancer = ((ServiceEnhancer) implementer)
                            if (enhancer.doesEnhance(targetDomainClass, method)) {
                                enhancer.enhance(targetDomainClass, method, methodImpl, impl)
                            }
                        }
                    }
                }
            }

            if (compilationUnit != null) {
                TraitComposer.doExtendTraits(impl, sourceUnit, compilationUnit)
            }

            Expression exposeExpr = annotationNode.getMember('expose')
            if (exposeExpr == null || (exposeExpr instanceof ConstantExpression && exposeExpr == ConstantExpression.TRUE)) {
                generateServiceDescriptor(sourceUnit, impl)
            }

            sourceUnit.getAST().addClass(impl)
        } else {
            Expression exposeExpr = annotationNode.getMember('expose')
            if (exposeExpr == null || (exposeExpr instanceof ConstantExpression && exposeExpr == ConstantExpression.TRUE)) {
                generateServiceDescriptor(sourceUnit, classNode)
            }
        }
    }

    private Iterable<ServiceImplementer> addClassExpressionToImplementers(Expression exp, List implementers, Class type) {
        if (exp instanceof ClassExpression) {
            ClassNode cn = ((ClassExpression) exp).type
            if (!cn.isPrimaryClassNode()) {
                Class cls = cn.typeClass
                if (cls != null && type.isAssignableFrom(cls)) {
                    implementers.add(cls.newInstance())
                }
            }
        }
        return implementers
    }

    protected Iterable<ServiceImplementer> findServiceImplementors(AnnotationNode annotationNode) {
        if (LOADED_IMPLEMENTORS == null) {
            Iterable<ServiceImplementer> implementers = load(ServiceImplementer)
            implementers = (implementers + DEFAULT_IMPLEMENTORS).unique { ServiceImplementer o1 ->
                o1.class.name
            }

            List<ServiceImplementer> finalImplementers = []
            finalImplementers.addAll(implementers)

            loadAnnotationDefined(annotationNode, 'implementers', finalImplementers, ServiceImplementer)

            Iterable<ServiceImplementerAdapter> adapters = load(ServiceImplementerAdapter)
            List<ServiceImplementerAdapter> finalAdapters = adapters.toList().sort { it.class.name }
            loadAnnotationDefined(annotationNode, 'adapters', finalAdapters, ServiceImplementerAdapter)

            if (!finalAdapters.isEmpty()) {
                finalAdapters = finalAdapters.unique { ServiceImplementerAdapter o1 ->
                    o1.class.name
                }
                for (implementer in implementers) {
                    for (ServiceImplementerAdapter adapter in finalAdapters) {
                        ServiceImplementer adapted = adapter.adapt(implementer)
                        if (adapted != null) {
                            finalImplementers.add(adapted)
                        }
                    }
                }
            }

            LOADED_IMPLEMENTORS = finalImplementers.sort(true, new OrderedComparator<ServiceImplementer>())
        }
        return LOADED_IMPLEMENTORS
    }

    protected void loadAnnotationDefined(AnnotationNode annotationNode, String member, List finalList, Class type) {
        Expression additionalImplementers = annotationNode.getMember(member)
        if (additionalImplementers instanceof ListExpression) {
            for (Expression exp in ((ListExpression) additionalImplementers).expressions) {
                addClassExpressionToImplementers(exp, finalList, type)
            }
        } else if (additionalImplementers instanceof ClassExpression) {
            addClassExpressionToImplementers(additionalImplementers, finalList, type)
        }
    }

    protected <T> Iterable<T> load(Class<T> type) {
        Iterable<T> implementers = ServiceLoader.load(type, getClass().classLoader)
        if (!implementers.iterator().hasNext()) {
            implementers = ServiceLoader.load(type, Thread.currentThread().contextClassLoader)
        }
        return implementers
    }

    protected void generateServiceDescriptor(SourceUnit sourceUnit, ClassNode classNode) {
        ReaderSource readerSource = sourceUnit.getSource()
        // Don't generate for runtime compiled scripts
        if (readerSource instanceof FileReaderSource || readerSource instanceof URLReaderSource) {

            File targetDirectory = sourceUnit.configuration.targetDirectory
            if (targetDirectory == null) {
                targetDirectory = new File('build/resources/main')
            }

            File servicesDir = new File(targetDirectory, 'META-INF/services')
            servicesDir.mkdirs()

            String className = classNode.name
            try {
                def descriptor = new File(servicesDir, org.grails.datastore.mapping.services.Service.name)
                if (descriptor.exists()) {
                    String ls = System.getProperty('line.separator')
                    String contents = descriptor.text
                    def entries = contents.split('\\n')
                    if (!entries.contains(className)) {
                        descriptor.append("${ls}${className}")
                    }
                } else {
                    descriptor.text = className
                }
            } catch (Throwable e) {
                warning(sourceUnit, classNode, "Error generating service loader descriptor for class [${className}]: $e.message")
            }
        }
    }

    private static String resolveDomainDatasource(ClassNode domainClass) {
        def mappingField = domainClass.getDeclaredField('mapping')
        if (mappingField == null) {
            def mappingProp = domainClass.getProperty('mapping')
            if (mappingProp != null) {
                mappingField = mappingProp.field
            }
        }
        if (mappingField != null) {
            return extractDatasourceFromExpression(mappingField.initialValueExpression)
        }
        return null
    }

    private static String extractDatasourceFromExpression(Expression expr) {
        if (!(expr instanceof ClosureExpression)) {
            return null
        }
        def code = ((ClosureExpression) expr).getCode()
        if (!(code instanceof BlockStatement)) {
            return null
        }
        for (def stmt : ((BlockStatement) code).statements) {
            if (!(stmt instanceof ExpressionStatement)) {
                continue
            }
            def stmtExpr = ((ExpressionStatement) stmt).expression
            if (!(stmtExpr instanceof MethodCallExpression)) {
                continue
            }
            def call = (MethodCallExpression) stmtExpr
            def methodName = call.methodAsString
            if (methodName in ['datasource', 'datasources', 'connection', 'connections']) {
                def args = call.arguments
                if (args instanceof ArgumentListExpression) {
                    def argExprs = ((ArgumentListExpression) args).expressions
                    if (!argExprs.isEmpty() && argExprs[0] instanceof ConstantExpression) {
                        return ((ConstantExpression) argExprs[0]).value?.toString()
                    }
                    if (!argExprs.isEmpty() && argExprs[0] instanceof ListExpression) {
                        return extractDatasourceFromList((ListExpression) argExprs[0])
                    }
                }
            }
        }
        return null
    }

    /**
     * Finds the data source that GORM methods called without a connection use for a domain class
     * that lists its data sources: the default one when it is in the list, otherwise the first one.
     *
     * @param list The data sources of the domain class
     * @return The data source, or {@code null} when the list is empty or not all names are constants
     */
    private static String extractDatasourceFromList(ListExpression list) {
        if (!list.expressions || !list.expressions.every { it instanceof ConstantExpression }) {
            return null
        }
        final names = list.expressions.collect { ((ConstantExpression) it).value?.toString() }
        if (ConnectionSource.DEFAULT in names || ConnectionSource.ALL in names) {
            return ConnectionSource.DEFAULT
        }
        return names.first()
    }

    /**
     * Finds the connection that a service names, as the {@code connection} or the {@code value} of
     * {@code @Transactional} or {@code @ReadOnly}. When a service has both annotations,
     * {@code @Transactional} decides, as in {@link TransactionalTransform#findTransactionalAnnotation}.
     *
     * @param classNode The service
     * @return The name of the connection, or {@code null} when the service does not name one
     */
    private static Expression findNamedConnection(ClassNode classNode) {
        final ann = findAnnotation(classNode, Transactional) ?: findAnnotation(classNode, ReadOnly)
        [ann?.getMember('connection'), ann?.getMember('value')].find { it?.text }
    }

    private static void applyDomainConnectionToService(ClassNode classNode, ClassNode implClass, String connectionName) {
        def connectionExpr = new ConstantExpression(connectionName)
        applyDomainConnection(classNode, connectionExpr)
        applyDomainConnection(implClass, connectionExpr)

        // TransactionalTransform runs before ServiceTransformation creates the impl class, so it never
        // gets a chance to weave getTransactionManager() with the correct connection-aware logic.
        // We generate it here directly to ensure the right transaction manager is used at runtime.
        generateConnectionAwareTransactionManager(implClass, connectionExpr)
    }

    private static void applyDomainConnection(ClassNode node, ConstantExpression connectionExpr) {
        def ann = findAnnotation(node, Transactional)
        if (ann) {
            ann.setMember('connection', connectionExpr)
        }
        else {
            def newAnn = new AnnotationNode(ClassHelper.make(Transactional))
            newAnn.setMember('connection', connectionExpr)
            node.addAnnotation(newAnn)
        }
    }

    /**
     * Generates a {@code getTransactionManager()} method on the impl class that resolves the
     * transaction manager for the connection that the service inherits or names. This mirrors the logic in
     * {@link org.grails.datastore.gorm.transactions.transform.TransactionalTransform#weaveTransactionManagerAware}
     * for classes implementing the {@link org.grails.datastore.mapping.services.Service} trait.
     */
    private static void generateConnectionAwareTransactionManager(ClassNode implClass, Expression connectionExpr) {
        // Remove any existing getTransactionManager() that was added without connection awareness
        implClass.getMethods('getTransactionManager').each {
            implClass.removeMethod(it)
        }

        def transactionManagerClassNode = ClassHelper.make(PlatformTransactionManager)
        def transactionCapableDatastore = ClassHelper.make(TransactionCapableDatastore)
        def multipleConnectionDatastore = ClassHelper.make(MultipleConnectionSourceCapableDatastore)
        def gormEnhancerExpr = classX(GormEnhancer)

        // datastore variable (field from Service trait)
        def datastoreVar = varX('datastore')
        // ((MultipleConnectionSourceCapableDatastore) datastore).getDatastoreForConnection(connectionName)
        def datastoreForConnection = callD(
                castX(multipleConnectionDatastore, datastoreVar),
                'getDatastoreForConnection',
                connectionExpr
        )
        // .getTransactionManager()
        def datastoreTxManager = propX(
                castX(transactionCapableDatastore, datastoreForConnection),
                'transactionManager'
        )
        // GormEnhancer.findSingleTransactionManager(connectionName)
        def fallbackTxManager = callX(
                gormEnhancerExpr,
                'findSingleTransactionManager',
                args(connectionExpr)
        )

        // if (datastore != null) { return <datastoreTxManager> } else { return <fallbackTxManager> }
        def body = ifElseS(
                notNullX(datastoreVar),
                returnS(datastoreTxManager),
                returnS(fallbackTxManager)
        )

        def methodNode = implClass.addMethod(
                'getTransactionManager',
                Modifier.PUBLIC,
                transactionManagerClassNode,
                ZERO_PARAMETERS, null,
                body
        )
        markAsGenerated(implClass, methodNode)
    }

    @Override
    int priority() {
        GroovyTransformOrder.DATA_SERVICE_ORDER
    }
}
