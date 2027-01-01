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
package org.grails.compiler.gorm

import java.lang.annotation.Annotation
import java.lang.reflect.Modifier

import groovy.transform.CompilationUnitAware
import groovy.transform.CompileStatic
import groovy.transform.Memoized
import groovy.transform.ToString
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.GenericsType
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.BooleanExpression
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.GStringExpression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MapEntryExpression
import org.codehaus.groovy.ast.expr.MapExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.TernaryExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.ReturnStatement
import org.codehaus.groovy.ast.stmt.Statement
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.transform.ASTTransformation
import org.codehaus.groovy.transform.AbstractASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation
import org.codehaus.groovy.transform.TransformWithPriority
import org.codehaus.groovy.transform.trait.TraitComposer

import jakarta.persistence.Embeddable
import jakarta.persistence.Id
import jakarta.persistence.ManyToMany
import jakarta.persistence.OneToMany
import jakarta.persistence.Transient
import jakarta.persistence.Version

import grails.gorm.annotation.Entity
import org.apache.grails.common.compiler.GroovyTransformOrder
import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.GormEntityDirtyCheckable
import org.grails.datastore.gorm.query.GormQueryOperations
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.reflect.AstUtils
import org.grails.datastore.mapping.reflect.ClassUtils
import org.grails.datastore.mapping.reflect.NameUtils

import static org.apache.groovy.ast.tools.AnnotatedNodeUtils.markAsGenerated
import static org.codehaus.groovy.ast.tools.GeneralUtils.args
import static org.codehaus.groovy.ast.tools.GeneralUtils.callX
import static org.codehaus.groovy.ast.tools.GeneralUtils.classX
import static org.codehaus.groovy.ast.tools.GeneralUtils.constX
import static org.codehaus.groovy.ast.tools.GeneralUtils.returnS

/**
 * An AST transformation that adds the following features:<br><br>
 *
 * - An id and version (if not already present)<br>
 * - A toString() method (if not already present)
 * - Associations and association methods (addTo*, removeFrom*) etc.<br>
 * - Association id getter methods ('userId' for 'user' association)<br>
 * - Adds the GormEntity and GormValidateable traits<br>
 * - Named query methods<br>
 *
 * @author Graeme Rocher
 * @since 5.0
 */
@CompileStatic
@GroovyASTTransformation(phase = CompilePhase.CANONICALIZATION)
class GormEntityTransformation extends AbstractASTTransformation implements CompilationUnitAware, ASTTransformation, TransformWithPriority {

    private static final ClassNode MY_TYPE = new ClassNode(Entity)
    protected static final ClassNode JPA_ENTITY_CLASS_NODE = ClassHelper.make(jakarta.persistence.Entity)
    public static final AnnotationNode JPA_ENTITY_ANNOTATION_NODE = new AnnotationNode(JPA_ENTITY_CLASS_NODE)
    public static final AnnotationNode JPA_VERSION_ANNOTATION_NODE = new AnnotationNode(ClassHelper.make(Version))
    public static final AnnotationNode JPA_ID_ANNOTATION_NODE = new AnnotationNode(ClassHelper.make(Id))
    public static final AnnotationNode JPA_TRANSIENT_ANNOTATION_NODE = new AnnotationNode(ClassHelper.make(Transient))

    private static final String CREATE_NAMED_QUERY = 'createNamedQuery'

    /**
     * The system property, published by the Grails Gradle plugin from
     * {@code grails { gorm { defaultIdType = '...' } }}, that selects the type of the {@code id}
     * property injected into an entity that declares none of its own.
     *
     * <p>{@link #DEFAULT_ID_TYPE_LONG}, the default, injects {@code Long} for every entity as every
     * earlier release did. {@link #DEFAULT_ID_TYPE_NATIVE} asks the GORM implementation the entity is
     * mapped with for its own default, through
     * {@link GormEntityTraitProvider#getDefaultIdentityType()}, so a Mongo entity is given a
     * {@code String} id while a Hibernate entity keeps {@code Long}.</p>
     *
     * <p>An entity that declares an {@code id} keeps the type it declares either way.</p>
     *
     * @since 8.0
     */
    public static final String DEFAULT_ID_TYPE_PROPERTY = 'grails.gorm.defaultIdType'

    /**
     * The {@link #DEFAULT_ID_TYPE_PROPERTY} value that gives every entity a {@code Long} id. The
     * default where the property is unset.
     *
     * @since 8.0
     */
    public static final String DEFAULT_ID_TYPE_LONG = 'long'

    /**
     * The {@link #DEFAULT_ID_TYPE_PROPERTY} value that defers to the GORM implementation the entity is
     * mapped with.
     *
     * @since 8.0
     */
    public static final String DEFAULT_ID_TYPE_NATIVE = 'native'
    private static ClassNode GORM_ENTITY_CLASS_NODE = ClassHelper.make(GormEntity)
    private static MethodNode ADD_TO_METHOD_NODE = GORM_ENTITY_CLASS_NODE.getMethods('addTo').get(0)
    private static MethodNode REMOVE_FROM_METHOD_NODE = GORM_ENTITY_CLASS_NODE.getMethods('removeFrom').get(0)
    private static MethodNode GET_ASSOCIATION_ID_METHOD_NODE = GORM_ENTITY_CLASS_NODE.getMethods('getAssociationId').get(0)
    public static final Parameter[] ADD_TO_PARAMETERS = [new Parameter(AstUtils.OBJECT_CLASS_NODE, 'obj')] as Parameter[]
    public static final ClassNode SERIALIZABLE_CLASS_NODE = ClassHelper.make(Serializable).getPlainNodeReference()
    private static final Object APPLIED_MARKER = new Object()
    private static final ListExpression IGNORED_PROPERTIES = new ListExpression()

    static {
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.DIRTY_PROPERTY_NAMES))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.ERRORS))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.DIRTY))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.ATTACHED))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.VERSION))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.PROPERTIES))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.META_CLASS))
        IGNORED_PROPERTIES.addExpression(constX(GormProperties.TENANT_IDENTITY))
        // GORM for mongodb ignores
        IGNORED_PROPERTIES.addExpression(constX('dbo'))
    }

    protected CompilationUnit compilationUnit

    void setCompilationUnit(CompilationUnit compilationUnit) {
        this.compilationUnit = compilationUnit
    }

    @Override
    void visit(ASTNode[] astNodes, SourceUnit sourceUnit) {
        ClassNode cNode = LocalTransformationSupport.resolveAnnotatedClassOrNull(astNodes, MY_TYPE)
        if (cNode == null) {
            return
        }

        visit(cNode, sourceUnit)
    }

    void visit(ClassNode classNode, SourceUnit sourceUnit) {
        if (classNode.getNodeMetaData(AstUtils.TRANSFORM_APPLIED_MARKER) == APPLIED_MARKER) {
            return
        }

        if (classNode.getOuterClass() != null || classNode.isEnum()) {
            // do not apply transform to enums or inner/nested classes
            return
        }

        if (hasAnnotation(classNode, ClassHelper.make(Embeddable))) {
            // do not apply transform to embeddedable JPA classes
            return
        }

        final boolean isJpaEntity = hasAnnotation(classNode, JPA_ENTITY_CLASS_NODE)

        AstUtils.addTransformedEntityName(classNode.name)
        // Add the entity annotation and enable generic replacement
        classNode.setUsingGenerics(true)

        if (!isJpaEntity) {
            AstUtils.addAnnotationIfNecessary(classNode, Entity)
            try {
                AstUtils.addAnnotationIfNecessary(classNode, (Class<? extends Annotation>) getClass().classLoader.loadClass('grails.persistence.Entity'))
            } catch (Throwable pluginClassLoaderFailure) {
                try {
                    def cl = Thread.currentThread().contextClassLoader
                    AstUtils.addAnnotationIfNecessary(classNode, (Class<? extends Annotation>) Class.forName('grails.persistence.Entity', true, cl))
                } catch (Throwable ignored) {
                    // Only GORM classes on the classpath continue
                }
            }
        }

        // Add the Jackson @JsonIgnoreProperties if Jackson is present
        // Add @JsonIgnoreProperties(['dirtyPropertyNames', 'errors', 'dirty', 'attached', 'version'])
        if (ClassUtils.isPresent('com.fasterxml.jackson.annotation.JsonIgnoreProperties')) {
            AnnotationNode ignorePropertiesAnn = AstUtils.addAnnotationOrGetExisting(classNode, (Class<? extends Annotation>) getClass().classLoader.loadClass('com.fasterxml.jackson.annotation.JsonIgnoreProperties'))
            Expression existing = ignorePropertiesAnn.getMember('value')
            if (existing == null) {
                ignorePropertiesAnn.setMember('value', IGNORED_PROPERTIES)
            } else {
                if (existing instanceof ListExpression) {
                    ListExpression listExpression = (ListExpression) existing
                    for (exp in IGNORED_PROPERTIES.expressions) {
                        listExpression.addExpression(exp)
                    }
                }
            }
        }

        def rxEntityClassNode = AstUtils.findInterface(classNode, 'grails.gorm.rx.RxEntity')
        boolean isRxEntity = rxEntityClassNode != null

        // Resolved once, and only where it was already being resolved: the same provider decides both
        // the injected identity type and the entity trait, so the two cannot disagree. An RX entity
        // picks no trait, so it resolves nothing and keeps the Long id it has always been given.
        GormEntityTraitProvider traitProvider = isRxEntity ? null : resolveTraitProvider(classNode, sourceUnit)

        if (!isJpaEntity) {
            // Add default id
            injectIdProperty(classNode, sourceUnit, traitProvider)
        }

        if (!isRxEntity && !isJpaEntity) {
            // Add version
            injectVersionProperty(classNode)
        }

        // inject toString()
        if (!isJpaEntity) {
            injectToStringMethod(classNode)
        }

        // inject the GORM entity trait unless it is an RX entity
        MethodNode addToMethodNode = ADD_TO_METHOD_NODE
        MethodNode removeFromMethodNode = REMOVE_FROM_METHOD_NODE
        MethodNode getAssociationMethodNode = GET_ASSOCIATION_ID_METHOD_NODE

        if (!isRxEntity) {
            Class<?> classGormEntityTrait = traitProvider?.entityTrait ?: GormEntity
            AstUtils.injectTrait(classNode, classGormEntityTrait)
        } else {
            addToMethodNode = rxEntityClassNode.getMethods('addTo').get(0)
            removeFromMethodNode = rxEntityClassNode.getMethods('removeFrom').get(0)
            getAssociationMethodNode = rxEntityClassNode.getMethods('getAssociationId').get(0)
        }

        // inject associations
        if (isJpaEntity) {
            injectAssociationsForJpaEntity(classNode, addToMethodNode, removeFromMethodNode)
        } else {
            injectAssociations(classNode, addToMethodNode, removeFromMethodNode, getAssociationMethodNode)
        }

        // now apply dirty checking behavior
        def dirtyCheckTransformer = new DirtyCheckingTransformer()
        dirtyCheckTransformer.performInjectionOnAnnotatedClass(sourceUnit, classNode, GormEntityDirtyCheckable)

        // convert the methodMissing and propertyMissing implementations to $static_methodMissing and $static_propertyMissing for the static versions
        def methodMissingBody = new BlockStatement()
        def methodNameParam = new Parameter(ClassHelper.make(String), 'name')
        def methodArgsParam = new Parameter(AstUtils.OBJECT_CLASS_NODE, 'args')
        def methodMissingArgs = new ArgumentListExpression(methodNameParam, methodArgsParam)
        def methodMissingMethodCall = new MethodCallExpression(new VariableExpression('this'), 'staticMethodMissing', methodMissingArgs)
        methodMissingBody.addStatement(
                new ExpressionStatement(methodMissingMethodCall)
        )

        def methodMissingParameters = [methodNameParam, methodArgsParam] as Parameter[]
        MethodNode methodMissingNode =
                classNode.addMethod('$static_methodMissing', Modifier.PUBLIC | Modifier.STATIC, AstUtils.OBJECT_CLASS_NODE, methodMissingParameters, ClassNode.EMPTY_ARRAY, methodMissingBody)
        markAsGenerated(classNode, methodMissingNode)

        // $static_propertyMissing setter
        def propertyMissingSetBody = new BlockStatement()
        def propertyMissingSetNameParam = new Parameter(ClassHelper.make(String), 'name')
        def propertyMissingSetValueParam = new Parameter(AstUtils.OBJECT_CLASS_NODE, 'value')
        def propertyMissingSetArgs = new ArgumentListExpression(propertyMissingSetNameParam, propertyMissingSetValueParam)
        def propertyMissingSetMethodCall = new MethodCallExpression(new VariableExpression('this'), 'staticPropertyMissing', propertyMissingSetArgs)
        propertyMissingSetBody.addStatement(
                new ExpressionStatement(propertyMissingSetMethodCall)
        )
        def propertyMissingSetParameters = [propertyMissingSetNameParam, propertyMissingSetValueParam] as Parameter[]
        MethodNode propertyMissingNodeSetter =
                classNode.addMethod('$static_propertyMissing', Modifier.PUBLIC | Modifier.STATIC, AstUtils.OBJECT_CLASS_NODE, propertyMissingSetParameters, ClassNode.EMPTY_ARRAY, propertyMissingSetBody)
        markAsGenerated(classNode, propertyMissingNodeSetter)

        // $static_propertyMissing getter
        def propertyMissingGetBody = new BlockStatement()
        def propertyMissingGetNameParam = new Parameter(ClassHelper.make(String), 'name')
        def propertyMissingGetArgs = new ArgumentListExpression(propertyMissingGetNameParam)
        def propertyMissingGetMethodCall = new MethodCallExpression(new VariableExpression('this'), 'staticPropertyMissing', propertyMissingGetArgs)
        propertyMissingGetBody.addStatement(
                new ExpressionStatement(propertyMissingGetMethodCall)
        )
        def propertyMissingGetParameters = [propertyMissingGetNameParam] as Parameter[]
        MethodNode propertyMissingNodeGetter =
                classNode.addMethod('$static_propertyMissing', Modifier.PUBLIC | Modifier.STATIC, AstUtils.OBJECT_CLASS_NODE, propertyMissingGetParameters, ClassNode.EMPTY_ARRAY, propertyMissingGetBody)
        markAsGenerated(classNode, propertyMissingNodeGetter)

        // now process named query associations
        // see https://grails.apache.org/docs/latest/ref/Domain%20Classes/namedQueries.html

        // for each method call create a named query proxy lookup
        def thisClassNode = classNode
        def namedQueriesProp = thisClassNode.getProperty(GormProperties.NAMED_QUERIES)
        def currentClassNode = classNode
        while (namedQueriesProp != null) {
            def expression = namedQueriesProp.getInitialExpression()
            if (expression instanceof ClosureExpression) {
                ClosureExpression ce = (ClosureExpression) expression
                def statement = ce.code
                if (statement instanceof BlockStatement) {
                    BlockStatement body = (BlockStatement) statement
                    def allStatements = body.statements
                    for (s in allStatements) {
                        if (s instanceof ExpressionStatement) {
                            ExpressionStatement es = (ExpressionStatement) s
                            if (es.expression instanceof MethodCallExpression) {
                                MethodCallExpression mce = (MethodCallExpression) es.expression
                                String methodName = mce.getMethodAsString()

                                Expression argsX = mce.arguments

                                if (argsX instanceof ArgumentListExpression) {
                                    ArgumentListExpression ale = (ArgumentListExpression) argsX
                                    Expression first = ale.expressions.size() == 1 ? ale.getExpression(0) : null
                                    if (first instanceof ClosureExpression) {
                                        ClosureExpression closureX = (ClosureExpression) first
                                        Parameter[] closureParams = closureX.parameters
                                        boolean hasParameters = closureParams != null && closureParams.length > 0
                                        Parameter[] newParams = hasParameters ? AstUtils.copyParameters(closureParams) : Parameter.EMPTY_ARRAY
                                        MethodNode existing = thisClassNode.getMethod(methodName, newParams)

                                        if (existing == null || existing.getDeclaringClass() != thisClassNode) {
                                            def queryOperationsClassNode = AstUtils.nonGeneric(ClassHelper.make(GormQueryOperations))
                                            final GenericsType[] genericsTypes = queryOperationsClassNode.getGenericsTypes()
                                            final Map<String, ClassNode> parameterNameToParameterValue = new LinkedHashMap<String, ClassNode>()
                                            if (genericsTypes != null) {
                                                for (GenericsType gt : genericsTypes) {
                                                    parameterNameToParameterValue.put(gt.getName(), thisClassNode.getPlainNodeReference())
                                                }
                                            }
                                            AstUtils.replaceGenericsPlaceholders(queryOperationsClassNode, parameterNameToParameterValue)

                                            def methodBody = new BlockStatement()
                                            ArgumentListExpression createNamedQueryArgs = args(classX(thisClassNode), constX(methodName))
                                            for (arg in args(newParams)) {
                                                createNamedQueryArgs.addExpression(arg)
                                            }
                                            MethodCallExpression createNamedQueryCall = callX(classX(GormEnhancer), CREATE_NAMED_QUERY, createNamedQueryArgs)
                                            List<MethodNode> createNamedQueryMethods = ClassHelper.makeCached(GormEnhancer).getMethods(CREATE_NAMED_QUERY)
                                            if (!createNamedQueryMethods.isEmpty()) {
                                                createNamedQueryCall.setMethodTarget(createNamedQueryMethods.find() { MethodNode mn -> hasParameters ? mn.parameters.length == 3 : mn.parameters.length == 2 })
                                            }
                                            methodBody.addStatement(returnS(createNamedQueryCall))
                                            MethodNode newMethod = new MethodNode(methodName, Modifier.PUBLIC | Modifier.STATIC, queryOperationsClassNode, newParams, ClassNode.EMPTY_ARRAY, methodBody)
                                            markAsGenerated(thisClassNode, newMethod)
                                            thisClassNode.addMethod(newMethod)

                                            if (!hasParameters) {

                                                String namedQueryGetter = NameUtils.getGetterName(methodName)
                                                existing = thisClassNode.getMethod(namedQueryGetter, Parameter.EMPTY_ARRAY)
                                                if (existing == null || existing.getDeclaringClass() != thisClassNode) {
                                                    newMethod = new MethodNode(namedQueryGetter, Modifier.PUBLIC | Modifier.STATIC, queryOperationsClassNode, Parameter.EMPTY_ARRAY, ClassNode.EMPTY_ARRAY, methodBody)
                                                    markAsGenerated(thisClassNode, newMethod)
                                                    thisClassNode.addMethod(newMethod)
                                                }
                                            }
                                        }
                                    }
                                }

                            }
                        }
                    }
                }
                currentClassNode = currentClassNode.getSuperClass()
                namedQueriesProp = currentClassNode.getProperty(GormProperties.NAMED_QUERIES)
            }

        }
        def additionalTransforms = ServiceLoader.load(AdditionalGormEntityTransformation, getClass().classLoader)
        for (additionalTransform in additionalTransforms) {
            if (additionalTransform.isAvailable()) {
                additionalTransform.visit(classNode, sourceUnit)
            }
        }

        if (compilationUnit != null && !isRxEntity) {
            TraitComposer.doExtendTraits(classNode, sourceUnit, compilationUnit)
        }
        classNode.putNodeMetaData(AstUtils.TRANSFORM_APPLIED_MARKER, APPLIED_MARKER)
    }

    /**
     * Resolves, at compile time, the GORM implementation an entity is mapped with, from the entity's
     * {@code mapWith} property and the {@link GormEntityTraitProvider}s on the compilation classpath.
     *
     * <p>The result decides both the entity trait the class is given and, where the build has opted
     * into native identity types, the type of the injected {@code id}.</p>
     *
     * @param classNode the entity
     * @param source the source unit, warned against where the implementation is ambiguous
     * @return the provider for the implementation, or {@code null} where none applies and the entity
     *         falls back to the datastore-neutral {@link GormEntity} trait and a {@code Long} id
     * @since 8.0
     */
    protected GormEntityTraitProvider resolveTraitProvider(ClassNode classNode, SourceUnit source) {
        def classLoader = getClass().classLoader

        // first try the `mapWithValue`
        def mapWith = AstUtils.getPropertyFromHierarchy(classNode, GormProperties.MAPPING_STRATEGY)
        String mapWithValue = mapWith?.initialExpression?.text
        boolean isHibernatePresent = isHibernatePresent(classLoader)
        if (isHibernatePresent && mapWithValue == null) {
            return null
        }

        List<GormEntityTraitProvider> allTraitProviders = findTraitProviders(GormEntityTraitProvider, classLoader)
        if (allTraitProviders.isEmpty()) {
            return null
        }

        if (mapWithValue == null) {
            if (allTraitProviders.size() > 1) {
                AstUtils.warning(source, classNode, 'There are multiple GORM implementations on the classpath. GORM cannot choose automatically which implementation to use. Please use \'mapWith\' on your entity to avoid this conflict and warning.')
                return null
            }
            return allTraitProviders.get(0)
        }

        String mapWithDatastore = NameUtils.capitalize(mapWithValue)
        allTraitProviders.find { GormEntityTraitProvider provider -> provider.entityTrait?.simpleName?.startsWith(mapWithDatastore) }
    }

    @Memoized
    private List<GormEntityTraitProvider> findTraitProviders(Class<GormEntityTraitProvider> traitProviderInterface, ClassLoader classLoader) {
        def traitProviders = ServiceLoader.load(traitProviderInterface, classLoader)
        List<GormEntityTraitProvider> allTraitProviders = []
        for (provider in traitProviders) {
            if (provider.isAvailable()) {
                allTraitProviders.add(provider)
            }
        }
        if (allTraitProviders.isEmpty()) {
            traitProviders = ServiceLoader.load(traitProviderInterface, Thread.currentThread().contextClassLoader)
            for (provider in traitProviders) {
                if (provider.isAvailable()) {
                    allTraitProviders.add(provider)
                }
            }
        }
        return allTraitProviders
    }

    @Memoized
    private boolean isHibernatePresent(ClassLoader classLoader) {
        try {
            return Class.forName('org.hibernate.Hibernate', false, classLoader) != null
        } catch (Throwable ignored) {
            return false
        }
    }

    protected void injectVersionProperty(ClassNode classNode) {
        final boolean hasVersion = AstUtils.hasOrInheritsProperty(classNode, GormProperties.VERSION)

        if (!hasVersion) {
            ClassNode parent = AstUtils.getFurthestUnresolvedDomainParent(classNode)
            parent.addProperty(GormProperties.VERSION, Modifier.PUBLIC, injectedPropertyType(Long), null, null, null)
        }
    }

    /**
     * The type of an injected id or version property: a reference to the node the compiler has for the class, as a
     * declared property gets. A node of its own would load the members of the class once more for every entity, and
     * statically compiled code would not take a Long property for a number, so it would type the sum or product of
     * it and an int as an int.
     */
    private static ClassNode injectedPropertyType(Class<?> type) {
        ClassHelper.make(type).getPlainNodeReference()
    }

    protected void injectIdProperty(ClassNode classNode, SourceUnit sourceUnit, GormEntityTraitProvider traitProvider) {
        final boolean hasId = AstUtils.hasOrInheritsProperty(classNode, GormProperties.IDENTITY)

        if (!hasId) {
            ClassNode parent = AstUtils.getFurthestUnresolvedDomainParent(classNode)

            Class<?> identityType = resolveIdentityType(classNode, sourceUnit, traitProvider)
            parent.addProperty(GormProperties.IDENTITY, Modifier.PUBLIC, injectedPropertyType(identityType), null, null, null)
        }
    }

    /**
     * The type of the {@code id} injected into an entity that declares none.
     *
     * <p>{@code Long} unless the build opted into native identity types through
     * {@link #DEFAULT_ID_TYPE_PROPERTY}, in which case the GORM implementation the entity is mapped
     * with supplies its own default. An entity that resolved to no implementation - because several
     * are on the classpath and it does not say which it means, or because it is mapped with Hibernate
     * - keeps {@code Long}.</p>
     *
     * @param classNode the entity
     * @param sourceUnit the source unit, warned against where the property states a value that is not
     *        recognised
     * @param traitProvider the resolved implementation, or {@code null} where none applies
     * @return the identity type, never {@code null}
     * @since 8.0
     */
    protected Class<?> resolveIdentityType(ClassNode classNode, SourceUnit sourceUnit, GormEntityTraitProvider traitProvider) {
        String configured = System.getProperty(DEFAULT_ID_TYPE_PROPERTY, DEFAULT_ID_TYPE_LONG)
        if (DEFAULT_ID_TYPE_LONG.equalsIgnoreCase(configured)) {
            return Long
        }
        if (!DEFAULT_ID_TYPE_NATIVE.equalsIgnoreCase(configured)) {
            AstUtils.warning(sourceUnit, classNode, "Unrecognised value [$configured] for $DEFAULT_ID_TYPE_PROPERTY. " +
                    "Expected '$DEFAULT_ID_TYPE_LONG' or '$DEFAULT_ID_TYPE_NATIVE'. Injecting a Long id.")
            return Long
        }
        traitProvider?.defaultIdentityType ?: Long
    }

    private static void injectAssociationsForJpaEntity(ClassNode classNode, MethodNode addToMethodNode, MethodNode removeFromMethodNode) {
        ClassNode oneToManyClassNode = ClassHelper.make(OneToMany)
        ClassNode manyToManyClassNode = ClassHelper.make(ManyToMany)
        def filter = { AnnotationNode an -> an.classNode == oneToManyClassNode || an.classNode == manyToManyClassNode }
        for (PropertyNode propertyNode in classNode.getProperties()) {
            if (propertyNode.annotations.any(filter)) {
                addRelationshipManagementMethods(propertyNode.name, classNode, addToMethodNode, removeFromMethodNode)
            } else if (propertyNode.field?.annotations?.any(filter)) {
                addRelationshipManagementMethods(propertyNode.name, classNode, addToMethodNode, removeFromMethodNode)
            }
        }
    }

    private void injectAssociations(ClassNode classNode, MethodNode addToMethodNode, MethodNode removeFromMethodNode, MethodNode getAssociationMethodNode) {

        List<PropertyNode> propertiesToAdd = []
        for (PropertyNode propertyNode in classNode.getProperties()) {
            final String name = propertyNode.name
            final boolean isHasManyProperty = name == GormProperties.HAS_MANY
            if (isHasManyProperty) {
                Expression e = propertyNode.initialExpression
                propertiesToAdd.addAll(createPropertiesForHasManyExpression(e, classNode))
            }
            final boolean isBelongsToOrHasOne = name == GormProperties.BELONGS_TO || name == GormProperties.HAS_ONE
            if (isBelongsToOrHasOne) {
                Expression initialExpression = propertyNode.getInitialExpression()
                if ((!(initialExpression instanceof MapExpression)) &&
                        (!(initialExpression instanceof ClassExpression))) {
                    if (name == GormProperties.HAS_ONE) {
                        final String message = 'WARNING: The hasOne property in class [' + classNode.getName() + '] should have an initial expression of type Map or Class.'
                        System.err.println(message)
                    } else if (!(initialExpression instanceof ListExpression)) {
                        final String message = 'WARNING: The belongsTo property in class [' + classNode.getName() + '] should have an initial expression of type List, Map or Class.'
                        System.err.println(message)
                    }
                }
                propertiesToAdd.addAll(createPropertiesForBelongsToOrHasOneExpression(initialExpression, classNode))
            }
        }
        injectAssociationProperties(classNode, propertiesToAdd)

        ListExpression listExpression = getOrCreateListProperty(classNode, GormProperties.TRANSIENT)
        for (PropertyNode pn in classNode.getProperties()) {
            def type = pn.getType()
            if (!Modifier.isPublic(pn.getModifiers()) || Modifier.isStatic(pn.getModifiers())) {
                continue
            }
            if (AstUtils.isDomainClass(type)) {
                addToOneIdProperty(pn.getName(), classNode, listExpression, getAssociationMethodNode)
            } else if (AstUtils.isSubclassOfOrImplementsInterface(type, Iterable.name)) {
                addRelationshipManagementMethods(pn.name, classNode, addToMethodNode, removeFromMethodNode)
            }
        }
    }

    ListExpression getOrCreateListProperty(ClassNode classNode, String name) {
        def transientProperty = classNode.getProperty(name)
        ListExpression listExpression = null
        if (transientProperty != null && Modifier.isStatic(transientProperty.modifiers)) {
            def expression = transientProperty.getInitialExpression()
            if (expression instanceof ListExpression) {
                listExpression = (ListExpression) expression
            } else {
                listExpression = new ListExpression()
                listExpression.addExpression(expression)
                transientProperty.getField().setInitialValueExpression(listExpression)
            }
        } else if (transientProperty == null) {
            listExpression = new ListExpression()
            classNode.addProperty(GormProperties.TRANSIENT, Modifier.PUBLIC | Modifier.STATIC, AstUtils.OBJECT_CLASS_NODE, listExpression, null, null)
        }

        if (listExpression == null) {
            listExpression = new ListExpression()
        }
        return listExpression
    }

    private static Collection<PropertyNode> createPropertiesForBelongsToOrHasOneExpression(Expression e, ClassNode classNode) {
        List<PropertyNode> properties = []
        if (e instanceof MapExpression) {
            MapExpression me = (MapExpression) e
            for (MapEntryExpression mme in me.mapEntryExpressions) {
                String propertyName = mme.keyExpression.text
                final Expression expression = mme.valueExpression
                ClassNode type
                if (expression instanceof ClassExpression) {
                    type = expression.type
                } else {
                    type = ClassHelper.make(expression.text)
                }

                properties.add(new PropertyNode(propertyName, Modifier.PUBLIC, type.getPlainNodeReference(), classNode, null, null, null))
            }
        }
        return properties
    }

    private static void addToOneIdProperty(String propertyName, ClassNode classNode, ListExpression listExpression, MethodNode getAssociationMethodNode) {
        String idProperty = "get${NameUtils.capitalize(propertyName)}Id"
        String idPropertyName = "${propertyName}Id"
        if (!AstUtils.hasOrInheritsProperty(classNode, idPropertyName)) {
            def methodBody = new BlockStatement()
            listExpression.addExpression(new ConstantExpression(idPropertyName))
            def args = new ArgumentListExpression()
            args.addExpression(new ConstantExpression(propertyName))

            def methodCall = new MethodCallExpression(new VariableExpression('this'), 'getAssociationId', args)
            methodCall.setMethodTarget(
                    getAssociationMethodNode
            )
            methodBody.addStatement(
                    new ExpressionStatement(methodCall)
            )

            def mn = new MethodNode(idProperty, Modifier.PUBLIC, AstUtils.OBJECT_CLASS_NODE, Parameter.EMPTY_ARRAY, ClassNode.EMPTY_ARRAY, methodBody)
            markAsGenerated(classNode, mn)
            classNode.addMethod(mn)
        }
    }

    private static void injectAssociationProperties(ClassNode classNode, List<PropertyNode> propertiesToAdd) {
        for (PropertyNode pn : propertiesToAdd) {
            if (!AstUtils.hasProperty(classNode, pn.getName())) {
                classNode.addProperty(pn)
            }

        }
    }

    private static List<PropertyNode> createPropertiesForHasManyExpression(Expression e, ClassNode classNode) {
        List<PropertyNode> properties = []
        if (e instanceof MapExpression) {
            MapExpression me = (MapExpression) e
            for (MapEntryExpression mee in me.mapEntryExpressions) {
                String propertyName = mee.keyExpression.text
                addAssociationForKey(propertyName, properties, classNode, findPropertyType(mee.valueExpression))
            }

        }
        return properties
    }

    private static void addRelationshipManagementMethods(String propertyName, ClassNode classNode, MethodNode addToMethodNode, MethodNode removeFromMethodNode) {
        def addToMethod = "addTo${NameUtils.capitalize(propertyName)}"
        def existing = classNode.getMethod(addToMethod, ADD_TO_PARAMETERS)
        if (existing == null) {
            def methodBody = new BlockStatement()

            def args = new ArgumentListExpression()
            args.addExpression(new ConstantExpression(propertyName))
            args.addExpression(new VariableExpression('obj'))

            def methodCall = new MethodCallExpression(new VariableExpression('this'), 'addTo', args)
            methodCall.setMethodTarget(
                    addToMethodNode
            )
            methodBody.addStatement(
                    new ExpressionStatement(methodCall)
            )

            def mn = new MethodNode(addToMethod, Modifier.PUBLIC, classNode.getPlainNodeReference(), ADD_TO_PARAMETERS, ClassNode.EMPTY_ARRAY, methodBody)
            markAsGenerated(classNode, mn)
            classNode.addMethod(mn)
        }

        def removeFromMethod = "removeFrom${NameUtils.capitalize(propertyName)}"
        existing = classNode.getMethod(removeFromMethod, ADD_TO_PARAMETERS)
        if (existing == null) {
            def methodBody = new BlockStatement()

            def args = new ArgumentListExpression()
            args.addExpression(new ConstantExpression(propertyName))
            args.addExpression(new VariableExpression('obj'))

            def methodCall = new MethodCallExpression(new VariableExpression('this'), 'removeFrom', args)
            methodCall.setMethodTarget(
                    removeFromMethodNode
            )
            methodBody.addStatement(
                    new ExpressionStatement(methodCall)
            )

            def mn = new MethodNode(removeFromMethod, Modifier.PUBLIC, classNode.getPlainNodeReference(), ADD_TO_PARAMETERS, ClassNode.EMPTY_ARRAY, methodBody)
            markAsGenerated(classNode, mn)
            classNode.addMethod(mn)
        }
    }

    /**
     * Finds the type of the generated property.  The type will be a {@link Set} that is parameterized
     * by the type of the expression passed in.
     * @param expression the expression used to parameterize the {@link Set}.  Only used if a {@link ClassExpression}.  Otherwise ignored.
     * @return A {@link ClassNode} of type {@link Set} that is possibly parameterized by the expression that is passed in.
     */
    private static ClassNode findPropertyType(Expression expression) {
        ClassNode setNode = ClassHelper.make(Set).getPlainNodeReference()
        if (expression instanceof ClassExpression) {
            setNode.setGenericsTypes([new GenericsType(AstUtils.nonGeneric(expression.type))] as GenericsType[])
        }
        return setNode
    }

    private static void addAssociationForKey(String key, List<PropertyNode> properties, ClassNode declaringType, ClassNode propertyType) {
        properties.add(new PropertyNode(key, Modifier.PUBLIC, propertyType, declaringType, null, null, null))
    }

    private static void injectToStringMethod(ClassNode classNode) {
        final boolean hasToString = AstUtils.implementsOrInheritsZeroArgMethod(classNode, 'toString')
        final boolean hasToStringAnnotation = AstUtils.findAnnotation(classNode, ToString) != null
        final boolean isEnum = AstUtils.isEnum(classNode)

        if (!hasToString && !hasToStringAnnotation && !isEnum) {
            GStringExpression ge = new GStringExpression(classNode.getName() + ' : ${id != null ? id : \'(unsaved)\'}')
            ge.addString(new ConstantExpression(classNode.getName() + ' : '))
            VariableExpression idVariable = new VariableExpression('id')
            ge.addValue(new TernaryExpression(new BooleanExpression(idVariable), idVariable, new ConstantExpression('(unsaved)')))
            Statement s = new ReturnStatement(ge)
            MethodNode mn = new MethodNode('toString', Modifier.PUBLIC, new ClassNode(String), Parameter.EMPTY_ARRAY, ClassNode.EMPTY_ARRAY, s)
            markAsGenerated(classNode, mn)
            classNode.addMethod(mn)
        }
    }

    @Override
    int priority() {
        GroovyTransformOrder.GORM_ENTITY_ORDER
    }
}
