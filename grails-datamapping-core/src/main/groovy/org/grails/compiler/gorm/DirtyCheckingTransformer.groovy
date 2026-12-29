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

import groovy.transform.CompilationUnitAware
import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.GenericsType
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.Variable
import org.codehaus.groovy.ast.expr.CastExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.classgen.GeneratorContext
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.transform.sc.StaticCompilationVisitor
import org.codehaus.groovy.transform.trait.TraitComposer

import org.springframework.validation.annotation.Validated

import grails.gorm.dirty.checking.DirtyCheck
import grails.gorm.dirty.checking.DirtyCheckedProperty
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.grails.datastore.mapping.dirty.checking.DirtyCheckingSupport
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.reflect.ClassUtils
import org.grails.datastore.mapping.reflect.NameUtils
import org.grails.datastore.mapping.reflect.ReflectionUtils

import static java.lang.reflect.Modifier.PUBLIC
import static java.lang.reflect.Modifier.isFinal
import static java.lang.reflect.Modifier.isTransient
import static org.apache.groovy.ast.tools.AnnotatedNodeUtils.markAsGenerated
import static org.codehaus.groovy.ast.tools.GeneralUtils.args
import static org.codehaus.groovy.ast.tools.GeneralUtils.assignS
import static org.codehaus.groovy.ast.tools.GeneralUtils.block
import static org.codehaus.groovy.ast.tools.GeneralUtils.callX
import static org.codehaus.groovy.ast.tools.GeneralUtils.classX
import static org.codehaus.groovy.ast.tools.GeneralUtils.constX
import static org.codehaus.groovy.ast.tools.GeneralUtils.param
import static org.codehaus.groovy.ast.tools.GeneralUtils.params
import static org.codehaus.groovy.ast.tools.GeneralUtils.propX
import static org.codehaus.groovy.ast.tools.GeneralUtils.returnS
import static org.codehaus.groovy.ast.tools.GeneralUtils.stmt
import static org.codehaus.groovy.ast.tools.GeneralUtils.varX
import static org.grails.datastore.mapping.reflect.AstUtils.OBJECT_CLASS_NODE
import static org.grails.datastore.mapping.reflect.AstUtils.addAnnotationIfNecessary
import static org.grails.datastore.mapping.reflect.AstUtils.hasAnnotation
import static org.grails.datastore.mapping.reflect.AstUtils.isDomainClass
import static org.grails.datastore.mapping.reflect.AstUtils.isDomainClassUncached

/**
 *
 * Transforms a domain class making it possible for the domain class to take responsibility of tracking changes to itself, thus removing the responsibility from the ORM system which would have to maintain parallel state
 * and compare the state of the domain class to the stored state. With this transformation the storage of the state is not necessary as the state is kept in the domain class itself
 *
 * @author Graeme Rocher
 * @since 2.0
 */
@CompileStatic
class DirtyCheckingTransformer implements CompilationUnitAware {

    private static final String VOID = 'void'
    private static final Class<?>[] EMPTY_JAVA_CLASS_ARRAY = []
    private static final Class<?>[] OBJECT_CLASS_ARG = [Object]

    private static final ClassNode VALIDATION_CONSTRAINT_NODE
    public static final String METHOD_NAME_MARK_DIRTY = 'markDirty'
    private static final String METHOD_NAME_REWRAP = 'rewrap'
    public static final ConstantExpression CONSTANT_NULL = new ConstantExpression(null)
    public static final ClassNode DIRTY_CHECKED_PROPERTY_CLASS_NODE = ClassHelper.make(DirtyCheckedProperty)
    public static final ClassNode DIRTY_CHECK_CLASS_NODE = ClassHelper.make(DirtyCheck)
    public static final AnnotationNode DIRTY_CHECKED_PROPERTY_ANNOTATION_NODE = new AnnotationNode(DIRTY_CHECKED_PROPERTY_CLASS_NODE)
    private static final ClassNode DIRTY_CHECKING_SUPPORT_CLASS_NODE = ClassHelper.make(DirtyCheckingSupport)
    // Interface-typed collection properties whose generated setter re-establishes change
    // tracking via DirtyCheckingSupport.rewrap. Restricted to the exact interfaces the
    // DirtyChecking* wrappers implement so the cast in the generated setter is always valid.
    private static final Set<String> REWRAPPABLE_TYPE_NAMES = [
            Collection.name, List.name, Set.name, SortedSet.name, Map.name
    ] as Set<String>

    static {
        if (ClassUtils.isPresent('jakarta.validation.Constraint')) {
            try {
                VALIDATION_CONSTRAINT_NODE = ClassHelper.make(Class.forName('jakarta.validation.Constraint'))
            } catch (Throwable ignored) {
                VALIDATION_CONSTRAINT_NODE = null
            }
        }
        else {
            VALIDATION_CONSTRAINT_NODE = null
        }
    }

    protected CompilationUnit compilationUnit

    void setCompilationUnit(CompilationUnit compilationUnit) {
        this.compilationUnit = compilationUnit
    }

    void performInjectionOnAnnotatedClass(SourceUnit source, ClassNode classNode, Class traitToInject = DirtyCheckable) {
        // First add a local field that will store the change tracking state. The field is a simple list of property names that have changed
        // the field is only added to root clauses that extend from java.lang.Object
        final ClassNode changeTrackableClassNode = new ClassNode(traitToInject).getPlainNodeReference()
        if (traitToInject != DirtyCheckable) {
            changeTrackableClassNode.setSuperClass(new ClassNode(DirtyCheckable).getPlainNodeReference())
        }
        final MethodNode markDirtyMethodNode = changeTrackableClassNode.getMethod(METHOD_NAME_MARK_DIRTY, new Parameter(ClassHelper.STRING_TYPE, 'propertyName'), new Parameter(ClassHelper.OBJECT_TYPE, 'newValue'))

        ClassNode superClass = classNode.getSuperClass()
        boolean shouldWeave = superClass == OBJECT_CLASS_NODE

        ClassNode dirtyCheckableTrait = ClassHelper.make(traitToInject).getPlainNodeReference()
        if (traitToInject != DirtyCheckable) {
            dirtyCheckableTrait.setSuperClass(new ClassNode(DirtyCheckable).getPlainNodeReference())
        }

        while (!shouldWeave) {
            if (isDomainClassUncached(superClass) || !superClass.getAnnotations(DIRTY_CHECK_CLASS_NODE).isEmpty()) {
                break
            }
            superClass = superClass.getSuperClass()
            if (superClass == null || superClass == OBJECT_CLASS_NODE) {
                shouldWeave = true
                break
            }
        }

        if (shouldWeave) {

            classNode.addInterface(dirtyCheckableTrait)
            if (compilationUnit != null) {
                TraitComposer.doExtendTraits(classNode, source, compilationUnit)
            }

        }

        PropertyNode transientPropertyNode = classNode.getProperty('transients')

        // Now we go through all the properties, if the property is a persistent property and change tracking has been initiated then we add to the setter of the property
        // code that will mark the property as dirty. Note that if the property has no getter we have to add one, since only adding the setter results in a read-only property
        final propertyNodes = classNode.getProperties()
        def staticCompilationVisitor = new StaticCompilationVisitor(source, classNode)
        LinkedHashMap<String, GetterAndSetter> gettersAndSetters = [:]
        boolean isJavaValidateable = false

        for (MethodNode mn in classNode.methods) {
            final methodName = mn.name
            if (!mn.isPublic() || mn.isStatic() || mn.isSynthetic() || mn.isAbstract()) continue

            if (isSetter(methodName, mn)) {
                String propertyName = NameUtils.getPropertyNameForGetterOrSetter(methodName)
                GetterAndSetter getterAndSetter = getGetterAndSetterForPropertyName(gettersAndSetters, propertyName)
                getterAndSetter.setter = mn
            } else if (isGetter(methodName, mn)) {
                String propertyName = NameUtils.getPropertyNameForGetterOrSetter(methodName)

                // if there are any jakarta.validation constraints present
                def annotationNodes = mn.annotations
                if (!isJavaValidateable && isAnnotatedWithJavaValidationApi(annotationNodes)) {
                    addAnnotationIfNecessary(classNode, Validated)
                    isJavaValidateable = true
                }

                GetterAndSetter getterAndSetter = getGetterAndSetterForPropertyName(gettersAndSetters, propertyName)
                getterAndSetter.getter = mn
            }
        }

        // several JPA @Id properties make a composite id, which has no single value to return, and a getId() for each of them would
        // declare the method more than once
        boolean compositeJpaId = propertyNodes.findAll { PropertyNode pn -> isNamedJpaId(pn, gettersAndSetters, transientPropertyNode) }.size() > 1

        boolean hasVersion = false
        for (PropertyNode pn in propertyNodes) {
            final propertyName = pn.name
            if (!pn.isStatic() && pn.isPublic() && !NameUtils.isConfigurational(propertyName)) {
                if (isTransient(pn.modifiers) || isDefinedInTransientsNode(propertyName, transientPropertyNode) || isFinal(pn.modifiers)) continue

                // don't dirty check id or version
                if (propertyName == GormProperties.IDENTITY) {
                    continue
                }
                else if (propertyName == GormProperties.VERSION) {
                    hasVersion = true
                    continue
                }

                final GetterAndSetter getterAndSetter = gettersAndSetters[propertyName]
                final FieldNode propertyField = pn.getField()
                final List<AnnotationNode> allAnnotationNodes = pn.annotations + propertyField.annotations
                if (getterAndSetter?.getter != null) {
                    allAnnotationNodes.addAll(getterAndSetter.getter.annotations)
                }

                if (hasAnnotation(allAnnotationNodes, GormEntityTransformation.JPA_ID_ANNOTATION_NODE)) {
                    if (propertyName != GormProperties.IDENTITY) {
                        // if the property is a JPA @Id but the property name is not id add a transient getter to retrieve the id called getId
                        if (!compositeJpaId && classNode.getField(GormProperties.IDENTITY) == null && gettersAndSetters[GormProperties.IDENTITY] == null) {
                            def getIdMethod = new MethodNode(
                                    'getId',
                                    PUBLIC,
                                    pn.type.plainNodeReference,
                                    Parameter.EMPTY_ARRAY,
                                    ClassNode.EMPTY_ARRAY,
                                    returnS(varX(propertyField))
                            )
                            markAsGenerated(classNode, getIdMethod)
                            classNode.addMethod(getIdMethod)
                            getIdMethod.addAnnotation(GormEntityTransformation.JPA_TRANSIENT_ANNOTATION_NODE)
                        }
                    }

                    // skip dirty checking for JPA @Id
                    continue
                }
                if (hasAnnotation(allAnnotationNodes, GormEntityTransformation.JPA_VERSION_ANNOTATION_NODE)) {
                    hasVersion = true
                    // if the property is a JPA @Version but the property name is not version add a transient getter to retrieve the version called getVersion
                    if (classNode.getField(GormProperties.VERSION) == null && gettersAndSetters[GormProperties.VERSION] == null) {
                        def getVersionMethod = new MethodNode(
                                'getVersion',
                                PUBLIC,
                                pn.type.plainNodeReference,
                                Parameter.EMPTY_ARRAY,
                                ClassNode.EMPTY_ARRAY,
                                returnS(varX(propertyField))
                        )
                        markAsGenerated(classNode, getVersionMethod)
                        classNode.addMethod(getVersionMethod)
                        getVersionMethod.addAnnotation(GormEntityTransformation.JPA_TRANSIENT_ANNOTATION_NODE)
                    }
                    // skip dirty checking for JPA @Version
                    continue
                }

                // if there is no explicit getter and setter then one will be generated by Groovy, so we must add these to track changes
                if (getterAndSetter == null) {

                    if (!isJavaValidateable && isAnnotatedWithJavaValidationApi(allAnnotationNodes)) {
                        addAnnotationIfNecessary(classNode, Validated)
                        isJavaValidateable = true
                    }

                    // first add the getter
                    ClassNode returnType = resolvePropertyReturnType(pn, classNode)
                    boolean booleanProperty = ClassHelper.boolean_TYPE.getName() == returnType.getName() || ClassHelper.Boolean_TYPE.getName() == returnType.getName()
                    String fieldName = propertyField.getName()
                    String getterName = NameUtils.getGetterName(propertyName, false)

                    MethodNode getter = classNode.getMethod(getterName, Parameter.EMPTY_ARRAY)
                    if (getter == null) {

                        getter = classNode.addMethod(getterName, PUBLIC, returnType, Parameter.EMPTY_ARRAY, ClassNode.EMPTY_ARRAY, returnS(varX(fieldName)))
                        markAsGenerated(classNode, getter)

                        getter.addAnnotation(DIRTY_CHECKED_PROPERTY_ANNOTATION_NODE)
                        staticCompilationVisitor.visitMethod(
                                getter
                        )
                        if (booleanProperty) {
                            MethodNode methodNode = classNode.addMethod(NameUtils.getGetterName(propertyName, true), PUBLIC, returnType, Parameter.EMPTY_ARRAY, ClassNode.EMPTY_ARRAY, returnS(varX(fieldName)))
                            markAsGenerated(classNode, methodNode)
                        }
                    }

                    // now add the setter that tracks changes. Each setters becomes:
                    // void setFoo(String foo) { markDirty("foo", foo); this.foo = foo }
                    addDirtyCheckingSetter(classNode, propertyName, fieldName, returnType, markDirtyMethodNode, staticCompilationVisitor)
                }
                else if (getterAndSetter.hasBoth()) {
                    // if both a setter and getter are present, we get hold of the setter and weave the markDirty method call into it
                    weaveIntoExistingSetter(propertyName, getterAndSetter, markDirtyMethodNode)
                    gettersAndSetters.remove(propertyName)
                }
                else {
                    if (getterAndSetter.setter != null) {
                        weaveIntoExistingSetter(propertyName, getterAndSetter, markDirtyMethodNode)
                        // there isn't both a getter and a setter then this is not a candidate for persistence, so we eliminate it from change tracking
                        gettersAndSetters.remove(propertyName)
                    }
                    else if (getterAndSetter.getter != null) {
                        String fieldName = propertyField.getName()
                        ClassNode returnType = resolvePropertyReturnType(pn, classNode)
                        addDirtyCheckingSetter(classNode, propertyName, fieldName, returnType, markDirtyMethodNode, staticCompilationVisitor)
                    }
                    else {
                        gettersAndSetters.remove(propertyName)
                    }
                }
            }
        }

        if (!hasVersion && ClassUtils.isPresent('grails.artefact.Artefact') && !classNode.getAnnotations(GormEntityTransformation.JPA_ENTITY_CLASS_NODE).isEmpty()) {
            // if the entity is a JPA and has no version property then add a transient one as a stub, this is more to satisfy Grails
            def getVersionMethod = new MethodNode(
                    'getVersion',
                    PUBLIC,
                    ClassHelper.make(Long),
                    Parameter.EMPTY_ARRAY,
                    ClassNode.EMPTY_ARRAY,
                    returnS(constX(0))
            )
            markAsGenerated(classNode, getVersionMethod)
            classNode.addMethod(getVersionMethod)
            getVersionMethod.addAnnotation(GormEntityTransformation.JPA_TRANSIENT_ANNOTATION_NODE)
        }

        // We also need to search properties that are represented as getters with setters. This requires going through all the methods and finding getter/setter pairs that are public
        gettersAndSetters.each { String propertyName, GetterAndSetter getterAndSetter ->
            if (!NameUtils.isConfigurational(propertyName) && getterAndSetter.hasBoth()) {
                weaveIntoExistingSetter(propertyName, getterAndSetter, markDirtyMethodNode)
            }
        }
    }

    /**
     * Check if the property is defined in static transients block.
     *
     * @param propertyName The given name of property
     * @param transientPropertyNode The property node representing static transients
     * @return If the property is transient
     */
    private static boolean isDefinedInTransientsNode(String propertyName, PropertyNode transientPropertyNode) {
        if (transientPropertyNode) {
            return transientPropertyNode.isStatic() &&
                    transientPropertyNode.initialExpression instanceof ListExpression &&
                    ((ListExpression) transientPropertyNode.initialExpression).expressions.find { it instanceof ConstantExpression && it.value == propertyName }
        }
        return false
    }

    private static ClassNode resolvePropertyReturnType(PropertyNode pn, ClassNode classNode) {
        ClassNode originalReturnType = pn.getType()
        ClassNode returnType
        if (originalReturnType.getNameWithoutPackage() != VOID) {
            if (ClassHelper.isPrimitiveType(originalReturnType.redirect())) {
                returnType = originalReturnType.getPlainNodeReference()
            } else {
                returnType = alignReturnType(classNode, originalReturnType)
            }
        } else {
            returnType = originalReturnType
        }
        returnType
    }

    private void addDirtyCheckingSetter(ClassNode classNode, String propertyName, String fieldName, ClassNode returnType, MethodNode markDirtyMethodNode, StaticCompilationVisitor staticCompilationVisitor) {
        final String setterName = NameUtils.getSetterName(propertyName)
        final Parameter setterParameter = param(returnType, propertyName)
        MethodNode setter = classNode.getMethod(setterName, setterParameter)
        if (setter == null) {
            final BlockStatement setterBody = new BlockStatement()
            MethodCallExpression markDirtyMethodCall = createMarkDirtyMethodCall(markDirtyMethodNode, propertyName, setterParameter)
            setterBody.addStatement(stmt(markDirtyMethodCall))
            // Collection/Map-typed properties assign through DirtyCheckingSupport.rewrap so a
            // value that replaces a tracked wrapper (installed by an interception-based store's
            // decoder) stays tracked. Without this, `entity.items = []` over a tracked list
            // stored a plain untracked collection and every later in-place mutation was
            // invisible to change tracking. rewrap is a no-op when the old value was untracked,
            // so stores with their own dirty checking (Hibernate) are unaffected.
            Expression assignedValue
            if (REWRAPPABLE_TYPE_NAMES.contains(returnType.name)) {
                assignedValue = createRewrapCall(returnType.plainNodeReference, propertyName, fieldName, setterParameter)
            } else {
                assignedValue = varX(setterParameter)
            }
            setterBody.addStatement(assignS(propX(varX('this'), fieldName), assignedValue))

            setter = classNode.addMethod(setterName, PUBLIC, ClassHelper.VOID_TYPE, params(setterParameter), ClassNode.EMPTY_ARRAY, setterBody)
            markAsGenerated(classNode, setter)
            setter.addAnnotation(DIRTY_CHECKED_PROPERTY_ANNOTATION_NODE)
            staticCompilationVisitor.visitMethod(
                    setter
            )
        }
    }

    protected boolean isAnnotatedWithJavaValidationApi(List<AnnotationNode> annotationNodes) {
        VALIDATION_CONSTRAINT_NODE != null && annotationNodes.any { AnnotationNode an -> an.classNode.getAnnotations(VALIDATION_CONSTRAINT_NODE) }
    }

    void performInjection(SourceUnit source, GeneratorContext context, ClassNode classNode) {
        if (classNode.annotations.any { AnnotationNode an -> an.classNode.name == 'grails.artefact.Artefact' }) return

        performInjectionOnAnnotatedClass(source, classNode)
    }

    void performInjection(SourceUnit source, ClassNode classNode) {
        performInjection(source, null, classNode)
    }

    boolean shouldInject(URL url) {
        return isDomainClass(url)
    }

    void performInjectionOnAnnotatedEntity(ClassNode classNode) {
        performInjectionOnAnnotatedClass(null, classNode)
    }

    private static ClassNode alignReturnType(final ClassNode receiver, final ClassNode originalReturnType) {
        ClassNode copiedReturnType
        if (originalReturnType.isGenericsPlaceHolder()) {
            copiedReturnType = originalReturnType.getPlainNodeReference()
            copiedReturnType.setName(originalReturnType.getName())
            copiedReturnType.setGenericsPlaceHolder(true)
        }
        else {
            copiedReturnType = originalReturnType.getPlainNodeReference()
        }

        final genericTypes = originalReturnType.getGenericsTypes()
        if (genericTypes) {
            List<GenericsType> newGenericTypes = []

            for (GenericsType gt in genericTypes) {
                ClassNode[] upperBounds = null
                if (gt.upperBounds) {
                    upperBounds = gt.upperBounds.collect { ClassNode cn -> cn.plainNodeReference } as ClassNode[]
                }
                newGenericTypes << new GenericsType(gt.type.plainNodeReference, upperBounds, gt.lowerBound?.plainNodeReference)
            }
            copiedReturnType.setGenericsTypes(newGenericTypes as GenericsType[])
        }
        return copiedReturnType
    }
    protected void weaveIntoExistingSetter(String propertyName, GetterAndSetter getterAndSetter, MethodNode markDirtyMethodNode) {
        final MethodNode setterMethod = getterAndSetter.setter
        if (setterMethod.annotations.any { AnnotationNode an -> an.classNode.name == 'grails.persistence.PersistenceMethod' }) return

        if (!setterMethod.getAnnotations(DIRTY_CHECKED_PROPERTY_CLASS_NODE)) {
            setterMethod.addAnnotation(DIRTY_CHECKED_PROPERTY_ANNOTATION_NODE)
        }
        else {
            // already woven
            return
        }
        MethodNode getter = getterAndSetter.getter
        if (getter != null && !getter.getAnnotations(DIRTY_CHECKED_PROPERTY_CLASS_NODE)) {
            getter.addAnnotation(DIRTY_CHECKED_PROPERTY_ANNOTATION_NODE)
        }
        final currentBody = setterMethod.code
        final setterParameter = setterMethod.getParameters()[0]
        MethodCallExpression markDirtyMethodCall = createMarkDirtyMethodCall(markDirtyMethodNode, propertyName, setterParameter)
        final newBody = block(
            stmt(markDirtyMethodCall),
            currentBody
        )
        setterMethod.code = newBody
    }

    protected MethodCallExpression createMarkDirtyMethodCall(MethodNode markDirtyMethodNode, String propertyName, Variable value) {
        def args = args(constX(propertyName), varX(value))
        final markDirtyMethodCall = callX(varX('this'), markDirtyMethodNode.name, args)
        markDirtyMethodCall.methodTarget = markDirtyMethodNode
        return markDirtyMethodCall
    }

    /**
     * The call to {@link DirtyCheckingSupport#rewrap}, cast to the type of the property. The setter of a domain class
     * that is not statically compiled would otherwise make both the call and the cast through invokedynamic, whose call
     * site is guarded by the runtime types of its arguments and is linked again whenever they change, as they do between
     * a null, a plain and a persistent collection. With the target known the call is a direct one, and the strict cast
     * is a plain checked cast, which is enough because rewrap returns a value of the type it is given.
     */
    private static CastExpression createRewrapCall(ClassNode propertyType, String propertyName, String fieldName, Parameter newValue) {
        MethodCallExpression rewrapCall = callX(
                classX(DIRTY_CHECKING_SUPPORT_CLASS_NODE), METHOD_NAME_REWRAP,
                args(varX('this'), constX(propertyName), propX(varX('this'), fieldName), varX(newValue)))
        rewrapCall.implicitThis = false
        rewrapCall.methodTarget = DIRTY_CHECKING_SUPPORT_CLASS_NODE.getMethods(METHOD_NAME_REWRAP).first()
        CastExpression cast = new CastExpression(propertyType, rewrapCall)
        cast.strict = true
        return cast
    }

    protected GetterAndSetter getGetterAndSetterForPropertyName(LinkedHashMap<String, GetterAndSetter> gettersAndSetters, String propertyName) {
        def getterAndSetter = gettersAndSetters[propertyName]
        if (getterAndSetter == null) {
            getterAndSetter = new GetterAndSetter()
            gettersAndSetters[propertyName] = getterAndSetter
        }
        return getterAndSetter
    }

    private static boolean isSetter(String methodName, MethodNode declaredMethod) {
        return declaredMethod.getParameters().length == 1 && ReflectionUtils.isSetter(methodName, OBJECT_CLASS_ARG)
    }

    private static boolean isGetter(String methodName, MethodNode declaredMethod) {
        return declaredMethod.getParameters().length == 0 && ReflectionUtils.isGetter(methodName, EMPTY_JAVA_CLASS_ARRAY)
    }

    String[] getArtefactTypes() {
        return ['Domain'] as String[]
    }

    /**
     * Whether a persistent property is a JPA {@code @Id} with a name other than {@code id}, one that gets a {@code getId()}.
     */
    private boolean isNamedJpaId(PropertyNode pn, Map<String, GetterAndSetter> gettersAndSetters, PropertyNode transientPropertyNode) {
        String name = pn.name
        if (pn.isStatic() || !pn.isPublic() || NameUtils.isConfigurational(name) || name == GormProperties.IDENTITY || name == GormProperties.VERSION ||
                isTransient(pn.modifiers) || isDefinedInTransientsNode(name, transientPropertyNode) || isFinal(pn.modifiers)) {
            return false
        }
        List<AnnotationNode> annotations = new ArrayList<>(pn.annotations)
        annotations.addAll(pn.field.annotations)
        MethodNode getter = gettersAndSetters[name]?.getter
        if (getter != null) {
            annotations.addAll(getter.annotations)
        }
        hasAnnotation(annotations, GormEntityTransformation.JPA_ID_ANNOTATION_NODE)
    }

    @CompileStatic
    class GetterAndSetter {
        MethodNode getter
        MethodNode setter

        boolean hasBoth() {
            getter && setter
        }

        boolean hasNeither() {
            !getter && !setter
        }
    }
}
