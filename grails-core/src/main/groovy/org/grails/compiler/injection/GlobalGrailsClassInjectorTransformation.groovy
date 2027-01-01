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
package org.grails.compiler.injection

import java.beans.Introspector
import java.lang.reflect.Modifier
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

import javax.xml.parsers.ParserConfigurationException

import groovy.namespace.QName
import groovy.transform.CompilationUnitAware
import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import groovy.xml.MarkupBuilder
import groovy.xml.StreamingMarkupBuilder
import groovy.xml.XmlParser
import groovy.xml.slurpersupport.GPathResult
import org.apache.groovy.util.BeanUtils
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.FieldNode
import org.codehaus.groovy.ast.ImportNode
import org.codehaus.groovy.ast.InnerClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.ModuleNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.PropertyNode
import org.codehaus.groovy.ast.expr.ArrayExpression
import org.codehaus.groovy.ast.expr.BinaryExpression
import org.codehaus.groovy.ast.expr.CastExpression
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.ConstructorCallExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.FieldExpression
import org.codehaus.groovy.ast.expr.GStringExpression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MapExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.MethodPointerExpression
import org.codehaus.groovy.ast.expr.SpreadExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.Statement
import org.codehaus.groovy.ast.tools.GenericsUtils
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.ResolveVisitor
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.syntax.Types
import org.codehaus.groovy.transform.ASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation
import org.codehaus.groovy.transform.TransformWithPriority
import org.codehaus.groovy.transform.stc.ExtensionMethodNode
import org.codehaus.groovy.transform.stc.StaticTypeCheckingSupport

import org.jspecify.annotations.Nullable
import org.springframework.asm.Opcodes
import org.xml.sax.SAXException

import grails.artefact.Artefact
import grails.compiler.ast.ClassInjector
import grails.core.ArtefactHandler
import grails.io.IOUtils
import grails.plugins.metadata.GrailsPlugin
import grails.util.GrailsNameUtils
import org.apache.grails.common.compiler.GroovyTransformOrder
import org.grails.compiler.beans.AutoConfigurationImportsWriter
import org.grails.compiler.beans.GrailsBeansASTTransformation
import org.grails.core.io.support.GrailsFactoriesLoader
import org.grails.io.support.AntPathMatcher
import org.grails.io.support.GrailsResourceUtils
import org.grails.io.support.UrlResource

/**
 * Global AST transformation that applies Grails compiler injection to Grails project sources,
 * including applications and plugins.
 *
 * <p>It identifies Grails artefacts, applies the relevant {@link ClassInjector} and
 * {@link grails.compiler.traits.TraitInjector} implementations, and registers artefact handlers
 * and injector implementations. When compiling a plugin descriptor, it also creates or updates
 * the {@code META-INF/grails-plugin.xml} descriptor and records transformed plugin resources.</p>
 *
 * <p>A unit test's {@code beans} block is the one thing it compiles in any source, project source
 * or not, so a test outside {@code src/test} gets its beans too.</p>
 *
 * @since 3.0
 */
@Slf4j
@CompileStatic
@GroovyASTTransformation
class GlobalGrailsClassInjectorTransformation implements ASTTransformation, CompilationUnitAware, TransformWithPriority {

    /**
     * The system property signalling that a multi-project build compiles each project into its own
     * isolated output directory. When set, the transform must never fall back to a shared or guessed
     * location, which could leak one module's generated metadata into another.
     */
    public static final String ISOLATED_BUILD_PROPERTY = 'grails.isolated.build'

    public static final ClassNode ARTEFACT_CLASS_NODE = new ClassNode(Artefact)
    public static final ClassNode ARTEFACT_HANDLER_CLASS = ClassHelper.make('grails.core.ArtefactHandler')
    public static final ClassNode TRAIT_INJECTOR_CLASS = ClassHelper.make('grails.compiler.traits.TraitInjector')

    private static final String GRAILS_AUTO_CONFIGURATION_CLASS_NAME = 'grails.boot.config.GrailsAutoConfiguration'
    private static final String BEANS_PROPERTY = 'beans'
    private static final String SPOCK_SHARED_FIELD_PREFIX = '$spock_sharedField_'
    private static final String SPOCK_FINAL_FIELD_PREFIX = '$spock_finalField_'
    private static final ClassNode GRAILS_BEANS_ANNOTATION = ClassHelper.make('grails.compiler.beans.GrailsBeans')
    private static final Set<String> BEANS_DSL_ROOT_CALLS = ['bean', 'field', 'method', 'group'].toSet()
    private static final String BEAN_BUILDER_REFERENCE_CALL = 'ref'
    private static final Pattern TYPE_REFERENCE_PATTERN =
            Pattern.compile('[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*')
    private static final Map<String, String> DEFAULT_IMPORTED_CLASSES = [
            BigDecimal: 'java.math.BigDecimal',
            BigInteger: 'java.math.BigInteger'
    ]

    private static final AntPathMatcher ANT_PATH_MATCHER = new AntPathMatcher()

    private final LinkedHashSet<String> pendingPluginClassNames = []
    private final Collection<String> pluginExcludePatterns = []

    CompilationUnit compilationUnit

    /**
     * Returns the ordering position used to run this transformation relative to other global
     * transformations.
     *
     * @return the global Grails transformation order
     */
    @Override
    int priority() {
        GroovyTransformOrder.GLOBAL_GRAILS_TRANSFORM_ORDER
    }

    /**
     * Applies Grails artefact and class injection to a project source and updates the generated
     * plugin metadata for the compiled classes.
     *
     * @param nodes AST nodes supplied by Groovy
     * @param source the source unit being compiled
     */
    @Override
    void visit(ASTNode[] nodes, SourceUnit source) {
        def url = GrailsASTUtils.getSourceUrl(source)
        if (!shouldVisit(url)) {
            compileUnitTestBeansDsl(source)
            return
        }

        ClassNode pluginClassNode = null
        String pluginVersion = null
        def transformedClassNames = new LinkedHashSet<String>()
        def compilationTargetDirectory = resolveCompilationTargetDirectory(source)
        def pluginXmlFile = new File(compilationTargetDirectory, 'META-INF/grails-plugin.xml')
        def artefactHandlers = GrailsFactoriesLoader.loadFactories(ArtefactHandler)
        def classInjectorCache = new LinkedHashMap<String, List<ClassInjector>>().withDefault { String key ->
            ArtefactTypeAstTransformation.findInjectors(
                    key,
                    GrailsAwareInjectionOperation.classInjectors
            )
        }

        // Seeded before anything is transformed: an explicitly annotated descriptor is compiled by
        // the local transform after this runs, and the directory resolved here is the only one that
        // is right under Groovy-Eclipse.
        for (def classNode : source.AST.classes) {
            classNode.putNodeMetaData(
                    GrailsBeansASTTransformation.RESOLVED_TARGET_DIRECTORY_METADATA, compilationTargetDirectory)
        }

        for (def classNode : source.AST.classes.toList()) { // toList() to avoid concurrent modification exception
            def projectName = resolveProjectName(classNode)
            def projectVersion = resolveProjectVersion(classNode)
            if (isGrailsPluginDescriptorClass(classNode)) {
                pluginClassNode = classNode
                pluginVersion = resolvePluginVersion(classNode, projectVersion?.toString())
                addPluginVersionProperty(classNode, pluginVersion)
                compileBeansDsl(classNode, source)
                continue
            }
            if (GrailsASTUtils.isSubclassOfOrImplementsInterface(classNode, GRAILS_AUTO_CONFIGURATION_CLASS_NAME)) {
                compileBeansDsl(classNode, source)
            }
            // A unit test's beans compile onto a nested configuration class the testing support registers
            if (GrailsBeansASTTransformation.isUnitTest(classNode)) {
                compileBeansDsl(classNode, source)
            }
            if (updateGrailsFactoriesWithTypes(classNode, [ARTEFACT_HANDLER_CLASS, TRAIT_INJECTOR_CLASS], compilationTargetDirectory)) {
                continue
            }
            if (!GrailsResourceUtils.isGrailsResource(new UrlResource(url))) {
                continue
            }
            if (projectName && projectVersion) {
                addPluginAnnotation(classNode, projectName, projectVersion)
            }

            addImport(classNode, 'org.springframework.beans.factory.annotation.Autowired')

            for (def handler : artefactHandlers) {
                if (handler.isArtefact(classNode)) {
                    if (!classNode.getAnnotations(ARTEFACT_CLASS_NODE)) {
                        transformedClassNames.add(classNode.name)
                        addArtefactAnnotation(classNode, handler.type)
                        def classInjectors = classInjectorCache[handler.type]
                        for (def classInjector : classInjectors) {
                            if (classInjector instanceof CompilationUnitAware) {
                                ((CompilationUnitAware) classInjector).compilationUnit = compilationUnit
                            }
                        }
                        ArtefactTypeAstTransformation.performInjection(source, classNode, classInjectors)
                        TraitInjectionUtils.processTraitsForNode(source, classNode, handler.type, compilationUnit)
                    }
                }
            }

            if (!transformedClassNames.contains(classNode.name)) {
                def globalClassInjectors = GrailsAwareInjectionOperation.globalClassInjectors
                for (def classInjector : globalClassInjectors) {
                    classInjector.performInjection(source, classNode)
                }
            }
        }

        if (validatePluginVersionDefined(pluginClassNode, pluginVersion, pluginXmlFile, source)) {
            // create or update grails-plugin.xml
            generatePluginXml(pluginClassNode, pluginVersion, transformedClassNames, pluginXmlFile)
        }

        // The generated auto-configurations register themselves as they are created, but a descriptor
        // that was deleted, or that no longer has a beans closure, creates nothing and so says nothing
        // about the entry it used to leave behind. This runs for every source unit of a Grails
        // project, which is what makes the entry go when the class it names does.
        AutoConfigurationImportsWriter.reconcile(compilationTargetDirectory, compilationUnit, source)
    }

    /**
     * Resolves the project version recorded in compiler metadata, falling back to the Grails
     * implementation version when no project version is available.
     *
     * @param classNode the class whose compiler metadata is inspected
     * @return the resolved project version, or {@code null} when neither compiler metadata nor
     *         the Grails implementation provides a version
     */
    private static @Nullable String resolveProjectVersion(ClassNode classNode) {
        def projectVersion = classNode.getNodeMetaData('projectVersion')?.toString()
        if (projectVersion == null) {
            // fallback to the version of the grails-core jar if no project version is available
            projectVersion = GlobalGrailsClassInjectorTransformation.package.implementationVersion
        }
        projectVersion
    }

    /**
     * Resolves the project name recorded in compiler metadata.
     *
     * @param classNode the class whose compiler metadata is inspected
     * @return the project name, or {@code null} when it is not present
     */
    private static @Nullable String resolveProjectName(ClassNode classNode) {
        classNode.getNodeMetaData('projectName')?.toString()
    }

    /**
     * Determines whether a source belongs to a project that should be processed by this
     * transformation.
     *
     * @param url the source URL
     * @return {@code true} when the URL identifies project source
     */
    private static boolean shouldVisit(@Nullable URL url) {
        url != null && GrailsResourceUtils.isProjectSource(new UrlResource(url))
    }

    /**
     * Compiles the {@code beans} block of each unit test in a source that is not project source.
     *
     * <p>A unit test is not limited to {@code src/test}: a base specification shared through a
     * test-fixtures source set, a test under {@code src/integration-test} or under any other
     * source set the build declares is compiled from outside the project-source patterns. Its
     * {@code beans} block is the test's own convention, independent of the artefact and plugin
     * processing those patterns gate, so it compiles wherever the test does - as an explicit
     * {@code @GrailsBeans} would. Nothing else this transformation does is applied here. A unit
     * test's beans compile onto a nested class of the test and write no generated metadata, so the
     * compilation's output directory is not resolved either: an isolated build refuses to resolve
     * one for a source compiled without it, and that would fail a compilation that never needed it.</p>
     *
     * @param source the source unit being compiled
     */
    private void compileUnitTestBeansDsl(SourceUnit source) {
        List<ClassNode> classes = source.AST?.classes
        if (!classes) {
            return
        }
        for (ClassNode classNode : classes.toList()) { // toList(): the nested configuration class is added to the AST
            if (GrailsBeansASTTransformation.isUnitTest(classNode)) {
                compileBeansDsl(classNode, source)
            }
        }
    }

    /**
     * Determines whether a class is a concrete Grails plugin descriptor class.
     *
     * @param classNode the class to inspect
     * @return {@code true} when the class name ends with {@code GrailsPlugin} and is not abstract
     */
    private static boolean isGrailsPluginDescriptorClass(ClassNode classNode) {
        classNode.name.endsWith('GrailsPlugin') && !classNode.abstract
    }

    /**
     * Resolves the plugin version from compiler metadata or from the plugin class's declared
     * version property.
     *
     * @param classNode the plugin descriptor class
     * @param projectVersion the version recorded in compiler metadata
     * @return the resolved plugin version, or {@code null} when neither source defines one
     */
    private static @Nullable String resolvePluginVersion(ClassNode classNode, @Nullable String projectVersion) {
        if (projectVersion) {
            return projectVersion
        }
        def versionField = classNode.getDeclaredField('version')
        def initialExpression = versionField?.initialExpression
        initialExpression instanceof ConstantExpression ? initialExpression.text : null
    }

    /**
     * Adds the generated version property to a plugin descriptor class when it does not already
     * declare one.
     *
     * @param classNode the plugin descriptor class
     * @param pluginVersion the plugin version
     */
    private static void addPluginVersionProperty(ClassNode classNode, String pluginVersion) {
        if (!classNode.hasProperty('version')) {
            classNode.addProperty(
                    new PropertyNode(
                            'version',
                            Modifier.PUBLIC,
                            ClassHelper.make(Object),
                            classNode,
                            new ConstantExpression(pluginVersion),
                            null,
                            null
                    )
            )
        }
    }

    /**
     * Adds the Grails plugin annotation containing the project name and version to a class.
     *
     * @param classNode the class to annotate
     * @param projectName the project name
     * @param projectVersion the project version
     */
    private static void addPluginAnnotation(ClassNode classNode, String projectName, String projectVersion) {
        GrailsASTUtils.addAnnotationOrGetExisting(
                classNode,
                GrailsPlugin,
                [
                        name: GrailsNameUtils.getPropertyNameForLowerCaseHyphenSeparatedName(projectName),
                        version: projectVersion
                ] as Map<String, Object>
        )
    }

    /**
     * Adds an import to the module containing the class.
     *
     * @param classNode the class whose module should receive the import
     * @param className the fully qualified class name to import
     */
    private static void addImport(ClassNode classNode, String className) {
        classNode.module.addImport(
                className.tokenize('.')[-1],
                ClassHelper.make(className)
        )
    }

    /**
     * Adds an {@link Artefact} annotation identifying the artefact handler type.
     *
     * @param classNode the artefact class
     * @param handlerType the artefact handler type
     */
    private static void addArtefactAnnotation(ClassNode classNode, String handlerType) {
        def annotationNode = new AnnotationNode(new ClassNode(Artefact))
        annotationNode.addMember('value', new ConstantExpression(handlerType))
        classNode.addAnnotation(annotationNode)
    }

    private static boolean validatePluginVersionDefined(
            @Nullable ClassNode pluginClassNode,
            @Nullable String pluginVersion,
            File pluginXmlFile,
            SourceUnit sourceUnit
    ) {
        if (pluginClassNode && !pluginVersion) {
            GrailsASTUtils.error(sourceUnit, pluginClassNode,
                    "Unable to generate '$pluginXmlFile' because plugin class " +
                    "'$pluginClassNode.name' does not define a plugin version."
            )
            return false
        }
        true
    }

    /**
     * Compiles a plugin descriptor's, application class's or unit test's {@code beans} closure
     * into {@code @Bean} factory methods, so {@code @GrailsBeans} does not have to be written out -
     * the {@code beans} property is a convention here in the same way {@code doWithSpring} and
     * {@code watchedResources} already are.
     *
     * <p>The transformation is invoked directly rather than by adding the annotation: annotation-driven
     * transformations are collected during semantic analysis, so an annotation added at
     * {@code CANONICALIZATION} would never fire. A class that already declares {@code @GrailsBeans}
     * is skipped, since its own transformation has run; a class without a {@code beans} property is
     * skipped too, which is every plugin that does not use the DSL.</p>
     *
     * <p>Because the annotation is implicit here, the property has to look like the DSL before it is
     * claimed. A pre-existing descriptor may already declare an unrelated {@code beans} property -
     * a Map, or a closure of something else entirely - and compiling that would fail it with a DSL
     * error it never asked for, which would be a source-incompatible change for third-party plugins.
     * Only a closure whose every top-level statement is a {@code bean}/{@code field}/{@code method}/
     * {@code group} call is taken; anything else is left alone. Writing {@code @GrailsBeans} explicitly opts back
     * in to the strict errors, which is the right behaviour when the author has said what they mean.</p>
     *
     * <p>A block that is <i>partly</i> DSL-shaped is neither, and is reported rather than dropped -
     * see {@link #reportStrayBeansStatement}. So is a unit test's block written in the bean builder
     * syntax of {@code doWithSpring} - see {@link #reportBeanBuilderStatements}.</p>
     */
    private void compileBeansDsl(ClassNode classNode, SourceUnit source) {
        PropertyNode beansProperty = classNode.getProperty(BEANS_PROPERTY)
        if (!classNode.getAnnotations(GRAILS_BEANS_ANNOTATION).isEmpty()) {
            return
        }
        if (beansProperty == null) {
            GrailsBeansASTTransformation.reportSharedBeans(classNode, source)
            return
        }
        List<Statement> statements = beansDslStatements(classNode, beansProperty)
        if (statements == null) {
            return
        }
        Statement stray = statements.find { Statement statement -> !isBeansDslStatement(statement) }
        if (stray != null) {
            if (!GrailsBeansASTTransformation.isUnitTest(classNode) || !reportBeanBuilderStatements(statements, classNode, source)) {
                reportStrayBeansStatement(statements, stray, source)
            }
            return
        }
        // Claimed: a Spock specification's closure is moved back onto the field only now, so an
        // unrelated beans property is left exactly as Spock compiled it
        GrailsBeansASTTransformation.reclaimMovedInitializer(classNode, beansProperty)

        // Referenced directly, as the registering below already does. grails-core declares
        // grails-beans-dsl api (see grails-core/build.gradle), so it reaches every project that has
        // grails-core at all; loading it reflectively described a class path this cannot be compiled
        // against, and guarded against something that would now fail on the next line regardless.
        GrailsBeansASTTransformation transformation = new GrailsBeansASTTransformation()
        transformation.compilationUnit = compilationUnit
        transformation.visit([new AnnotationNode(GRAILS_BEANS_ANNOTATION), classNode] as ASTNode[], source)
    }

    /**
     * The top-level statements of a {@code beans} closure, or {@code null} when the property could
     * never be the DSL - a Map, a String, a closure whose body is not a block. An empty block yields
     * an empty list rather than null: it is a no-op either way, and claiming it keeps the implicit
     * and explicit spellings agreeing.
     */
    private static List<Statement> beansDslStatements(ClassNode classNode, PropertyNode beansProperty) {
        // A Spock specification's field initializer has been moved into a method by now
        Expression initial = beansProperty.field?.initialExpression ?:
                GrailsBeansASTTransformation.movedInitializer(classNode, beansProperty.field)
        if (!(initial instanceof ClosureExpression)) {
            return null
        }
        Statement code = ((ClosureExpression) initial).code
        code instanceof BlockStatement ? ((BlockStatement) code).statements : null
    }

    /**
     * Whether one top-level statement is a {@code bean}/{@code field}/{@code method}/{@code group} declaration,
     * looking through any chained qualifiers to the call at the root of the chain.
     */
    private static boolean isBeansDslStatement(Statement statement) {
        if (!(statement instanceof ExpressionStatement)) {
            return false
        }
        Expression expression = ((ExpressionStatement) statement).expression
        while (expression instanceof MethodCallExpression) {
            MethodCallExpression call = (MethodCallExpression) expression
            if (call.methodAsString in BEANS_DSL_ROOT_CALLS) {
                return true
            }
            expression = call.objectExpression
        }
        false
    }

    /**
     * Fails a top-level statement that is not a {@code bean}/{@code field}/{@code method}/{@code group}
     * declaration when others in the same block are.
     *
     * <p>Silence is the wrong answer here. The all-or-nothing claim above exists to leave an
     * unrelated {@code beans} property alone, and a block with no declarations in it at all is
     * exactly that - so it stays silent. But one stray statement among real declarations is not an
     * unrelated property by any reading: it is the DSL with a mistake in it, most often a typo in a
     * call name or an {@code if} wrapped around beans that belong under a {@code @Conditional*}
     * qualifier instead. Dropping the whole block for that registers <i>nothing</i>, and the failure
     * surfaces far away, as beans that are simply absent at runtime.</p>
     *
     * <p>The rule is the same wherever the block is written: a {@code beans} closure containing any
     * top-level {@code bean}/{@code field}/{@code method}/{@code group} call is the DSL and must be entirely the
     * DSL; one containing none is not the DSL and is left alone. A plugin descriptor is not treated
     * more leniently than an application class, for two reasons. No Grails version has ever read a
     * {@code beans} <i>property</i> off a descriptor - the properties plugin loading reads are
     * {@code doWithSpring}, {@code watchedResources}, {@code onChange} and friends - so the
     * pre-8.0 descriptor this would protect has to be dead code that also happens to contain a
     * top-level {@code bean(...)} call. And a descriptor is compiled by the plugin's author but its
     * beans are missed by every downstream application, whose developers never see the plugin's
     * build output - so loudness matters more there, not less. The way out for a {@code beans}
     * property that genuinely is not the DSL is to rename it, which the message says.</p>
     */
    private static void reportStrayBeansStatement(List<Statement> statements, Statement stray, SourceUnit source) {
        if (!statements.any { Statement statement -> isBeansDslStatement(statement) }) {
            return
        }
        GrailsASTUtils.error(source, stray, 'this statement is not a bean(...), field(...), method(...) or group(...) ' +
                "declaration, and every top-level statement in a 'beans' block must be one of those four. " +
                'To declare a bean conditionally, put the condition on the bean itself - ' +
                '.annotate(ConditionalOnProperty, ...) or .conditionalOnMissingBean() - rather than wrapping ' +
                'it in an if; for state or logic shared between beans, use field(...) or method(...). ' +
                "If this 'beans' property is not the beans DSL at all, rename it.")
    }

    /**
     * Fails each top-level statement of a unit test's {@code beans} block that is a bean builder
     * definition - the syntax of {@code doWithSpring} and {@code resources.groovy} - naming the beans
     * DSL declaration to write in its place.
     *
     * <p>Moving a test from the deprecated {@code doWithSpring} to a {@code beans} block invites
     * pasting its definitions across unchanged. A block made only of those declares nothing the DSL
     * reads, so it would be taken for an unrelated property and left alone: the test compiles, and
     * its beans are missing at runtime. A unit test's {@code beans} block is a convention with no
     * earlier meaning to keep, so a statement that can only be a bean definition is reported there.
     * An application class or plugin descriptor is not checked: a {@code beans} property on one may
     * predate the DSL and be handed to a bean builder by the class itself.</p>
     *
     * @return whether any statement was reported
     */
    private static boolean reportBeanBuilderStatements(List<Statement> statements, ClassNode classNode, SourceUnit source) {
        boolean reported = false
        for (Statement statement : statements) {
            MethodCallExpression definition = beanBuilderDefinition(statement, classNode, source)
            if (definition != null) {
                GrailsASTUtils.error(source, statement, beanBuilderMessage(definition, classNode, source), false)
                reported = true
            }
        }
        reported
    }

    /**
     * The call a statement makes when it can only be a bean builder definition: an unqualified call,
     * not one of the DSL's own and not an existing method, declared {@link Closure} callable, or
     * Groovy extension method on the enclosing class hierarchy, whose first positional argument is
     * a class literal - {@code name(Type, args...)} - or whose closure looks up another bean with
     * {@code ref(...)}.
     *
     * @return the call, or {@code null} when the statement is anything else
     */
    private static @Nullable MethodCallExpression beanBuilderDefinition(Statement statement, ClassNode classNode,
            SourceUnit source) {
        if (!(statement instanceof ExpressionStatement) ||
                !(((ExpressionStatement) statement).expression instanceof MethodCallExpression)) {
            return null
        }
        MethodCallExpression call = (MethodCallExpression) ((ExpressionStatement) statement).expression
        if (!call.implicitThis || call.methodAsString == null || call.methodAsString in BEANS_DSL_ROOT_CALLS) {
            return null
        }
        List<Expression> arguments = positionalArguments(call)
        Expression last = arguments ? arguments[-1] : null
        boolean beanBuilderShape = beanType(arguments) != null ||
                (last instanceof ClosureExpression && looksUpBean((ClosureExpression) last))
        if (!beanBuilderShape || hasEnclosingMethod(classNode, call, source)) {
            return null
        }
        call
    }

    private static boolean hasEnclosingMethod(ClassNode classNode, MethodCallExpression call, SourceUnit source) {
        List<Expression> rawArgs = call.arguments instanceof TupleExpression ?
                ((TupleExpression) call.arguments).expressions : [call.arguments]
        List<Expression> expandedArgs = expandKnownSpreads(rawArgs)
        boolean hasSpread = expandedArgs.any { Expression arg -> arg instanceof SpreadExpression }
        if (hasMethodInHierarchy(classNode, call.methodAsString, expandedArgs.size(), hasSpread, new HashSet<ClassNode>())) {
            return true
        }
        if (hasClosureCallableInHierarchy(classNode, classNode, call.methodAsString, new HashSet<ClassNode>())) {
            return true
        }
        hasExtensionMethod(classNode, call.methodAsString, expandedArgs, hasSpread, source)
    }

    private static boolean hasClosureCallableInHierarchy(@Nullable ClassNode type, ClassNode originClass,
            String name, Set<ClassNode> visited) {
        if (type == null || !name || !visited.add(type)) {
            return false
        }
        boolean shadowed = false
        PropertyNode property = type.getProperty(name)
        if (property != null) {
            if (isClosureCallable(type, property.type, property.field, property.initialExpression)) {
                return true
            }
            shadowed = true
        }
        FieldNode field = type.getDeclaredField(name)
        if (field != null && (!field.isPrivate() || type.equals(originClass))) {
            if (isClosureCallable(type, field.type, field, field.initialExpression)) {
                return true
            }
            shadowed = true
        }
        FieldNode spockBackingField = type.getDeclaredField(SPOCK_SHARED_FIELD_PREFIX + name) ?:
                type.getDeclaredField(SPOCK_FINAL_FIELD_PREFIX + name)
        String getterName = 'get' + BeanUtils.capitalize(name)
        for (MethodNode method : type.getDeclaredMethods(getterName)) {
            if (method.parameters.length == 0 && (!method.isPrivate() || type.equals(originClass))) {
                boolean syntheticGetter = method.isSynthetic() || (method.modifiers & Opcodes.ACC_SYNTHETIC) != 0
                if (isClosureType(method.returnType) ||
                        (syntheticGetter && spockBackingField != null &&
                                isClosureCallable(type, spockBackingField.type, spockBackingField, spockBackingField.initialExpression))) {
                    return true
                }
                shadowed = true
            }
        }
        if (shadowed) {
            return false
        }
        for (ClassNode iface : type.interfaces) {
            if (hasClosureCallableInHierarchy(iface, originClass, name, visited)) {
                return true
            }
        }
        hasClosureCallableInHierarchy(type.superClass, originClass, name, visited)
    }

    private static boolean isClosureCallable(ClassNode owner, @Nullable ClassNode type,
            @Nullable FieldNode field, @Nullable Expression initialExpression) {
        if (isClosureType(type)) {
            return true
        }
        if (type != null && !ClassHelper.isObjectType(type)) {
            return false
        }
        Expression effectiveInitializer = initialExpression ?: movedFieldInitializer(owner, field)
        effectiveInitializer instanceof ClosureExpression || effectiveInitializer instanceof MethodPointerExpression
    }

    private static @Nullable Expression movedFieldInitializer(ClassNode owner, @Nullable FieldNode field) {
        if (field == null) {
            return null
        }
        for (MethodNode method : owner.methods) {
            if (method.code instanceof BlockStatement) {
                Expression moved = findMovedFieldInitializer((BlockStatement) method.code, field)
                if (moved != null) {
                    return moved
                }
            }
        }
        null
    }

    private static @Nullable Expression findMovedFieldInitializer(BlockStatement block, FieldNode field) {
        for (Statement statement : block.statements) {
            if (statement instanceof BlockStatement) {
                Expression nested = findMovedFieldInitializer((BlockStatement) statement, field)
                if (nested != null) {
                    return nested
                }
            }
            if (statement instanceof ExpressionStatement &&
                    ((ExpressionStatement) statement).expression instanceof BinaryExpression) {
                BinaryExpression assignment = (BinaryExpression) ((ExpressionStatement) statement).expression
                if (assignment.operation.type == Types.ASSIGN &&
                        assignment.leftExpression instanceof FieldExpression &&
                        ((FieldExpression) assignment.leftExpression).field.is(field)) {
                    return assignment.rightExpression
                }
            }
        }
        null
    }

    private static boolean isClosureType(@Nullable ClassNode type) {
        if (type == null) {
            return false
        }
        ClassNode resolved = type.redirect()
        ClassHelper.CLOSURE_TYPE.equals(resolved) || resolved.isDerivedFrom(ClassHelper.CLOSURE_TYPE)
    }

    private static List<Expression> expandKnownSpreads(List<Expression> rawArgs) {
        List<Expression> expanded = []
        for (Expression arg : rawArgs) {
            if (arg instanceof SpreadExpression && ((SpreadExpression) arg).expression instanceof ListExpression) {
                expanded.addAll(expandKnownSpreads(((ListExpression) ((SpreadExpression) arg).expression).expressions))
            } else {
                expanded.add(arg)
            }
        }
        expanded
    }

    private static boolean hasExtensionMethod(ClassNode classNode, String methodName, List<Expression> rawArgs,
            boolean hasSpread, SourceUnit source) {
        ClassLoader loader = source?.classLoader ?: GlobalGrailsClassInjectorTransformation.classLoader
        for (MethodNode method : StaticTypeCheckingSupport.findDGMMethodsForClassNode(loader, classNode, methodName)) {
            if (method instanceof ExtensionMethodNode && ((ExtensionMethodNode) method).staticExtension) {
                continue
            }
            if (hasSpread) {
                if (matchesExtensionArgumentsWithSpread(method, rawArgs)) {
                    return true
                }
            } else if (matchesArity(method, rawArgs.size()) && matchesExtensionArguments(method, rawArgs)) {
                return true
            }
        }
        false
    }

    private static boolean matchesExtensionArguments(MethodNode method, List<Expression> rawArgs) {
        Parameter[] params = method.parameters
        boolean varargs = params.length > 0 && params[params.length - 1].type.isArray()
        for (int i = 0; i < rawArgs.size(); i++) {
            ClassNode paramType = varargs && i >= params.length - 1 ?
                    params[params.length - 1].type : params[i].type
            boolean allowVarargsComponent = varargs && i >= params.length - 1
            boolean allowDirectParam = !varargs || i < params.length - 1 ||
                    (i == params.length - 1 && rawArgs.size() == params.length)
            if (!matchesExtensionArgument(paramType, rawArgs[i], allowDirectParam, allowVarargsComponent)) {
                return false
            }
        }
        true
    }

    private static boolean matchesExtensionArgumentsWithSpread(MethodNode method, List<Expression> rawArgs) {
        Parameter[] params = method.parameters
        boolean varargs = params.length > 0 && params[params.length - 1].type.isArray()
        Boolean[][] memo = new Boolean[rawArgs.size() + 1][params.length + 1]
        matchesSpreadState(params, varargs, rawArgs, 0, 0, memo)
    }

    private static boolean matchesSpreadState(Parameter[] params, boolean varargs, List<Expression> rawArgs,
            int argIndex, int paramIndex, Boolean[][] memo) {
        Boolean cached = memo[argIndex][paramIndex]
        if (cached != null) {
            return cached
        }
        boolean result = false
        if (argIndex == rawArgs.size()) {
            result = true
            for (int p = paramIndex; p < params.length; p++) {
                if (!params[p].hasInitialExpression() && !(varargs && p == params.length - 1)) {
                    result = false
                    break
                }
            }
        } else {
            Expression arg = rawArgs[argIndex]
            if (arg instanceof SpreadExpression) {
                for (int nextParam = paramIndex; nextParam <= params.length; nextParam++) {
                    if (matchesSpreadState(params, varargs, rawArgs, argIndex + 1, nextParam, memo)) {
                        result = true
                        break
                    }
                }
            } else if (paramIndex < params.length) {
                if (varargs && paramIndex == params.length - 1) {
                    ClassNode varargsType = params[paramIndex].type
                    if (matchesExtensionArgument(varargsType.componentType, arg, true, false) &&
                            matchesSpreadState(params, varargs, rawArgs, argIndex + 1, params.length, memo)) {
                        result = true
                    } else if (allRemainingAreSpreads(rawArgs, argIndex + 1) &&
                            matchesExtensionArgument(varargsType, arg, true, false)) {
                        result = true
                    }
                } else if (matchesExtensionArgument(params[paramIndex].type, arg, true, false) &&
                        matchesSpreadState(params, varargs, rawArgs, argIndex + 1, paramIndex + 1, memo)) {
                    result = true
                }
            } else if (varargs) {
                ClassNode componentType = params[params.length - 1].type.componentType
                result = matchesExtensionArgument(componentType, arg, true, false) &&
                        matchesSpreadState(params, varargs, rawArgs, argIndex + 1, params.length, memo)
            }
        }
        memo[argIndex][paramIndex] = result
        result
    }

    private static boolean allRemainingAreSpreads(List<Expression> rawArgs, int startIndex) {
        for (int i = startIndex; i < rawArgs.size(); i++) {
            if (!(rawArgs[i] instanceof SpreadExpression)) {
                return false
            }
        }
        true
    }

    private static boolean matchesExtensionArgument(ClassNode paramType, Expression arg,
            boolean allowDirectParam, boolean allowVarargsComponent) {
        if (arg instanceof ClosureExpression) {
            return (allowDirectParam && acceptsClosure(paramType)) ||
                    (allowVarargsComponent && paramType.isArray() && acceptsClosure(paramType.componentType))
        }
        if (arg instanceof ConstantExpression && ((ConstantExpression) arg).nullExpression) {
            return (allowDirectParam && !ClassHelper.isPrimitiveType(paramType)) ||
                    (allowVarargsComponent && paramType.isArray() && !ClassHelper.isPrimitiveType(paramType.componentType))
        }
        ClassNode argType = knownArgumentType(arg)
        if (argType == null) {
            return true
        }
        (allowDirectParam && acceptsArgument(paramType, argType)) ||
                (allowVarargsComponent && paramType.isArray() && acceptsArgument(paramType.componentType, argType))
    }

    private static @Nullable ClassNode knownArgumentType(Expression arg) {
        if (arg instanceof ClassExpression) {
            return ClassHelper.CLASS_Type
        }
        if (arg instanceof MapExpression) {
            return ClassHelper.make(LinkedHashMap)
        }
        if (arg instanceof ListExpression) {
            return ClassHelper.make(ArrayList)
        }
        if (arg instanceof GStringExpression) {
            return ClassHelper.GSTRING_TYPE
        }
        if (arg instanceof ConstantExpression) {
            return arg.type
        }
        if (arg instanceof ConstructorCallExpression) {
            return arg.type
        }
        if (arg instanceof CastExpression) {
            return arg.type
        }
        if (arg instanceof ArrayExpression) {
            return arg.type
        }
        null
    }

    private static boolean acceptsArgument(ClassNode paramType, ClassNode argType) {
        ClassNode resolved = paramType.redirect()
        if (ClassHelper.isObjectType(resolved) || resolved.isGenericsPlaceHolder()) {
            return true
        }
        StaticTypeCheckingSupport.isAssignableTo(argType, GenericsUtils.nonGeneric(resolved))
    }

    private static boolean acceptsClosure(ClassNode paramType) {
        ClassNode resolved = paramType.redirect()
        ClassHelper.isObjectType(resolved) ||
                resolved.isGenericsPlaceHolder() ||
                ClassHelper.CLOSURE_TYPE.equals(resolved) ||
                ClassHelper.CLOSURE_TYPE.isDerivedFrom(resolved) ||
                ClassHelper.CLOSURE_TYPE.implementsInterface(resolved) ||
                ClassHelper.isSAMType(resolved)
    }

    private static boolean hasMethodInHierarchy(@Nullable ClassNode type, String methodName, int argCount,
            boolean hasSpread, Set<ClassNode> visited) {
        if (type == null || !visited.add(type)) {
            return false
        }
        for (MethodNode method : type.getMethods(methodName)) {
            if (hasSpread || matchesArity(method, argCount)) {
                return true
            }
        }
        for (ClassNode iface : type.interfaces) {
            if (hasMethodInHierarchy(iface, methodName, argCount, hasSpread, visited)) {
                return true
            }
        }
        hasMethodInHierarchy(type.superClass, methodName, argCount, hasSpread, visited)
    }

    private static boolean matchesArity(MethodNode method, int argCount) {
        Parameter[] params = method.parameters
        boolean varargs = params.length > 0 && params[params.length - 1].type.isArray()
        int minArgs = 0
        for (int i = 0; i < params.length; i++) {
            if (!params[i].hasInitialExpression() && !(varargs && i == params.length - 1)) {
                minArgs++
            }
        }
        argCount >= minArgs && (varargs || argCount <= params.length)
    }

    /** The leading named-argument map Groovy gathers for named properties, or {@code null} when absent/empty. */
    private static @Nullable MapExpression namedArguments(MethodCallExpression call) {
        if (!(call.arguments instanceof TupleExpression)) {
            return null
        }
        List<Expression> arguments = ((TupleExpression) call.arguments).expressions
        arguments && arguments[0] instanceof MapExpression && !((MapExpression) arguments[0]).mapEntryExpressions.isEmpty() ?
                (MapExpression) arguments[0] : null
    }

    /** A call's arguments, less the map Groovy gathers named arguments into. */
    private static List<Expression> positionalArguments(MethodCallExpression call) {
        if (!(call.arguments instanceof TupleExpression)) {
            return []
        }
        List<Expression> arguments = ((TupleExpression) call.arguments).expressions
        arguments && arguments[0] instanceof MapExpression ? arguments.drop(1) : arguments
    }

    private static @Nullable ClassExpression beanTypeExpression(List<Expression> arguments) {
        arguments && arguments[0] instanceof ClassExpression ? (ClassExpression) arguments[0] : null
    }

    private static @Nullable ClassNode beanType(List<Expression> arguments) {
        beanTypeExpression(arguments)?.type
    }

    private static boolean looksUpBean(ClosureExpression closure) {
        BeanReferenceFinder finder = new BeanReferenceFinder()
        closure.code.visit(finder)
        finder.found
    }

    /**
     * The error for one bean builder definition, with the declaration to write in its place: exact
     * for a type with no constructor arguments or with constant ones, and with a body to fill in otherwise.
     * The type is left out where the beans DSL infers it: from the name, for {@code bean(Type)}, and from
     * the construction a body ends in.
     */
    private static String beanBuilderMessage(MethodCallExpression definition, ClassNode classNode, SourceUnit source) {
        String name = definition.methodAsString
        MapExpression named = namedArguments(definition)
        List<Expression> arguments = positionalArguments(definition)
        ClassExpression typeExpression = beanTypeExpression(arguments)
        ClassNode type = typeExpression?.type
        String simpleName = type == null ? '<type>' : simpleTypeName(type)
        String typeName = typeExpression == null ? '<type>' : resolveTypeName(typeExpression, classNode, source)
        List<Expression> constructorArguments = type == null ? [] : arguments.drop(1)
        String declaration
        List<String> renderedArguments = constructorArguments.collect { Expression argument ->
            argument instanceof ConstantExpression ? renderConstant((ConstantExpression) argument) : null
        }
        String quotedName = name.inspect()
        if (named != null) {
            declaration = "bean(${quotedName}, ${typeName}) { ... }"
        } else if (!constructorArguments.isEmpty() && !type.isArray() &&
                renderedArguments.every { String rendered -> rendered != null }) {
            declaration = "bean(${quotedName}) { new ${typeName}(${renderedArguments.join(', ')}) }"
        } else if (type != null && !type.isArray() && constructorArguments.isEmpty()) {
            declaration = Introspector.decapitalize(simpleName) == name ? "bean(${typeName})" : "bean(${quotedName}, ${typeName})"
        } else {
            declaration = "bean(${quotedName}, ${typeName}) { ... }"
        }
        "${name}(...) is a bean builder definition, the syntax of doWithSpring and resources.groovy, which a " +
                "unit test's 'beans' block does not read, so the bean would never be registered. Declare it with " +
                "the beans DSL instead: ${declaration}. A bean's closure returns the bean, and takes each bean " +
                'it needs as a typed closure parameter in place of ref(...); .autowireByName() fills its properties ' +
                'by name instead, as a Grails service is wired. ' +
                "If this 'beans' property is not the beans DSL at all, rename it."
    }

    private static String simpleTypeName(ClassNode type) {
        ClassNode resolved = type.redirect()
        if (resolved.isArray()) {
            return simpleTypeName(resolved.componentType) + '[]'
        }
        String name = resolved.nameWithoutPackage
        ClassNode outer = outerClassOf(resolved)
        if (outer != null && name.startsWith(outer.nameWithoutPackage + '$')) {
            return name.substring(outer.nameWithoutPackage.length() + 1)
        }
        name.tokenize('$').last()
    }

    private static boolean isNestedClass(ClassNode type) {
        if (type.outerClass != null) {
            return true
        }
        if (type.isResolved()) {
            try {
                return type.typeClass.enclosingClass != null
            }
            catch (LinkageError ignored) {
                return type.nameWithoutPackage.contains('$')
            }
        }
        type.nameWithoutPackage.contains('$')
    }

    private static @Nullable ClassNode outerClassOf(ClassNode type) {
        if (type.outerClass != null) {
            return type.outerClass.redirect()
        }
        if (type.isResolved()) {
            try {
                Class<?> enclosing = type.typeClass.enclosingClass
                if (enclosing != null) {
                    return ClassHelper.make(enclosing).redirect()
                }
            }
            catch (LinkageError ignored) {
                // Ignore optional unresolvable enclosing types
            }
        }
        null
    }

    private static String resolveTypeName(ClassExpression typeExpression, ClassNode classNode, SourceUnit source) {
        ClassNode resolved = typeExpression.type.redirect()
        if (resolved.isArray()) {
            return resolveTypeNameFromAst(resolved, classNode, source)
        }
        String written = writtenTypeReference(typeExpression, source)
        if (written != null) {
            String canonicalName = resolved.name.replace('$', '.')
            if (written.contains('.')) {
                if (canonicalName == written || canonicalName.endsWith('.' + written)) {
                    return written
                }
            } else if (explicitImportResolvesTo(written, resolved, source?.AST) ||
                    (written == simpleTypeName(resolved) && shortNameResolvesTo(resolved, classNode, source))) {
                return written
            }
        }
        resolveTypeNameFromAst(resolved, classNode, source)
    }

    private static @Nullable String writtenTypeReference(ClassExpression typeExpression, SourceUnit source) {
        if (source?.source == null || typeExpression.lineNumber <= 0 || typeExpression.columnNumber <= 0 ||
                typeExpression.lastLineNumber != typeExpression.lineNumber ||
                typeExpression.lastColumnNumber <= typeExpression.columnNumber) {
            return null
        }
        String line = source.source.getLine(typeExpression.lineNumber, null)
        if (line == null) {
            return null
        }
        int start = typeExpression.columnNumber - 1
        int end = Math.min(typeExpression.lastColumnNumber - 1, line.length())
        if (start < 0 || start >= end) {
            return null
        }
        String snippet = line.substring(start, end).trim()
        if (snippet.endsWith('.class')) {
            snippet = snippet.substring(0, snippet.length() - '.class'.length()).trim()
        }
        TYPE_REFERENCE_PATTERN.matcher(snippet).matches() ? snippet : null
    }

    private static boolean explicitImportResolvesTo(String name, ClassNode target, @Nullable ModuleNode module) {
        if (module == null) {
            return false
        }
        ImportNode imported = module.getImport(name)
        if (imported != null) {
            return imported.type?.name == target.name
        }
        ImportNode staticImported = module.staticImports[name]
        if (staticImported != null && isNestedClass(target)) {
            return staticImported.type?.name + '$' + staticImported.fieldName == target.name
        }
        false
    }

    private static String resolveTypeNameFromAst(ClassNode resolved, ClassNode classNode, SourceUnit source) {
        if (resolved.isArray()) {
            return resolveTypeNameFromAst(resolved.componentType.redirect(), classNode, source) + '[]'
        }
        String simpleName = simpleTypeName(resolved)
        if (shortNameResolvesTo(resolved, classNode, source)) {
            return simpleName
        }
        ModuleNode module = source?.AST
        if (module != null) {
            ImportNode aliasImport = module.imports.find { ImportNode imp -> imp.type?.name == resolved.name }
            if (aliasImport != null) {
                return aliasImport.alias
            }
            if (isNestedClass(resolved)) {
                ImportNode staticAlias = module.staticImports.values().find { ImportNode imp ->
                    imp.type?.name + '$' + imp.fieldName == resolved.name
                }
                if (staticAlias != null) {
                    return staticAlias.alias
                }
            }
        }
        ClassNode outer = outerClassOf(resolved)
        if (outer != null) {
            return resolveTypeNameFromAst(outer, classNode, source) + '.' + simpleName
        }
        resolved.name.replace('$', '.')
    }

    private static boolean shortNameResolvesTo(ClassNode target, ClassNode classNode, SourceUnit source) {
        String simpleName = simpleTypeName(target)
        ClassNode visibleInner = findVisibleInnerClass(classNode, simpleName)
        if (visibleInner != null) {
            return visibleInner.name == target.name
        }
        ModuleNode module = source?.AST
        if (module != null) {
            ImportNode explicit = module.getImport(simpleName)
            if (explicit != null) {
                return explicit.type?.name == target.name
            }
            ImportNode staticExplicit = module.staticImports[simpleName]
            if (staticExplicit != null) {
                return isNestedClass(target) &&
                        staticExplicit.type?.name + '$' + staticExplicit.fieldName == target.name
            }
        }
        if (isNestedClass(target)) {
            return false
        }
        if (module != null) {
            ClassNode sameUnitTopLevel = module.classes.find { ClassNode declared ->
                declared.outerClass == null && declared.nameWithoutPackage == simpleName
            }
            if (sameUnitTopLevel != null) {
                return sameUnitTopLevel.name == target.name
            }
        }
        String currentPackage = module?.packageName
                ? module.packageName.substring(0, module.packageName.length() - 1) : ''
        String targetPackage = target.packageName ?: ''
        if (targetPackage == currentPackage) {
            return true
        }
        ClassLoader loader = source?.classLoader ?: GlobalGrailsClassInjectorTransformation.classLoader
        String samePackageName = currentPackage ? currentPackage + '.' + simpleName : simpleName
        if (classExists(samePackageName, module, loader)) {
            return false
        }
        if (module != null && !module.starImports.isEmpty()) {
            List<String> starMatches = []
            for (ImportNode star : module.starImports) {
                String candidate = star.packageName + simpleName
                if (candidate == target.name || classExists(candidate, module, loader)) {
                    starMatches.add(candidate)
                }
            }
            if (!starMatches.isEmpty()) {
                return starMatches.size() == 1 && starMatches[0] == target.name
            }
        }
        String defaultClass = DEFAULT_IMPORTED_CLASSES[simpleName]
        if (defaultClass != null) {
            return defaultClass == target.name
        }
        for (String defaultPrefix : ResolveVisitor.DEFAULT_IMPORTS) {
            String candidate = defaultPrefix + simpleName
            if (candidate == target.name || classExists(candidate, module, loader)) {
                return candidate == target.name
            }
        }
        false
    }

    private static boolean classExists(String className, @Nullable ModuleNode module, @Nullable ClassLoader loader) {
        module?.unit?.getClass(className) != null || canLoadClass(className, loader)
    }

    private static @Nullable ClassNode findVisibleInnerClass(ClassNode classNode, String simpleName) {
        Set<String> visited = new HashSet<>()
        for (ClassNode outer = classNode; outer != null; outer = outer.outerClass) {
            ClassNode found = findInnerClassInHierarchy(outer, simpleName, visited)
            if (found != null) {
                return found
            }
        }
        null
    }

    private static @Nullable ClassNode findInnerClassInHierarchy(
            ClassNode current, String simpleName, Set<String> visited) {
        current = current?.redirect()
        if (current == null || !visited.add(current.name)) {
            return null
        }
        Iterator<InnerClassNode> innerIterator = current.innerClasses
        while (innerIterator.hasNext()) {
            InnerClassNode inner = innerIterator.next()
            if (simpleTypeName(inner) == simpleName) {
                return inner
            }
        }
        if (current.isResolved()) {
            try {
                for (Class<?> declared : current.typeClass.declaredClasses) {
                    if (declared.simpleName == simpleName) {
                        return ClassHelper.make(declared)
                    }
                }
            }
            catch (LinkageError ignored) {
                // Ignore optional unresolvable nested types
            }
        }
        ClassNode fromSuper = findInnerClassInHierarchy(current.superClass, simpleName, visited)
        if (fromSuper != null) {
            return fromSuper
        }
        for (ClassNode iface : current.interfaces) {
            ClassNode fromIface = findInnerClassInHierarchy(iface, simpleName, visited)
            if (fromIface != null) {
                return fromIface
            }
        }
        null
    }

    private static boolean canLoadClass(String className, @Nullable ClassLoader loader) {
        if (loader == null) {
            return false
        }
        try {
            Class.forName(className, false, loader)
            return true
        }
        catch (ClassNotFoundException | LinkageError | CompilationFailedException ignored) {
            return false
        }
    }

    private static @Nullable String renderConstant(ConstantExpression constant) {
        if (constant.nullExpression || constant.value == null) {
            return 'null'
        }
        Object value = constant.value
        if (value instanceof CharSequence) {
            return value.toString().inspect()
        }
        if (value instanceof Boolean || value instanceof Integer) {
            return value.toString()
        }
        if (value instanceof Long) {
            return value.toString() + 'L'
        }
        if (value instanceof BigInteger) {
            return value.toString() + 'G'
        }
        if (value instanceof Float) {
            return Float.isFinite((Float) value) ? value.toString() + 'F' : null
        }
        if (value instanceof Double) {
            return Double.isFinite((Double) value) ? value.toString() + 'D' : null
        }
        if (value instanceof BigDecimal) {
            String text = value.toString()
            return (text.indexOf('.') >= 0 || text.indexOf('e') >= 0 || text.indexOf('E') >= 0) ? text : null
        }
        null
    }

    /** Finds an unqualified {@code ref(...)} call, the bean builder's lookup of another bean. */
    private static final class BeanReferenceFinder extends CodeVisitorSupport {

        boolean found

        @Override
        void visitMethodCallExpression(MethodCallExpression call) {
            if (call.implicitThis && call.methodAsString == BEAN_BUILDER_REFERENCE_CALL) {
                found = true
            }
            super.visitMethodCallExpression(call)
        }
    }

    /**
     * Determines whether compilation is configured to use isolated project output directories.
     *
     * @return {@code true} when the {@code grails.isolated.build} system property is {@code true}
     */
    static boolean isIsolatedBuild() {
        System.getProperty(ISOLATED_BUILD_PROPERTY, 'false').toBoolean()
    }

    /**
     * Resolves the output directory to which compiler-generated Grails metadata should be written.
     *
     * @param source the source unit being compiled
     * @return the compilation target directory
     */
    static File resolveCompilationTargetDirectory(SourceUnit source) {
        resolveCompilationTargetDirectory(source, isolatedBuild)
    }

    /**
     * Resolves the compilation target directory, using the Eclipse-specific resolution when
     * compiling with Groovy-Eclipse and otherwise using the compiler configuration.
     *
     * @param source the source unit being compiled
     * @param isolatedBuild whether falling back to the shared legacy directory is prohibited
     * @return the compilation target directory
     * @throws IllegalStateException if no target directory is available during an isolated build
     */
    static File resolveCompilationTargetDirectory(SourceUnit source, boolean isolatedBuild) {
        File targetDirectory
        if (source.class.name == 'org.codehaus.jdt.groovy.control.EclipseSourceUnit') {
            targetDirectory = GroovyEclipseCompilationHelper.resolveEclipseCompilationTargetDirectory(source)
        } else {
            targetDirectory = source.configuration.targetDirectory
        }
        if (targetDirectory == null) {
            // The relative fallback is resolved against the compiler's working directory, which is shared
            // across every module of a multi-project build (e.g. the reused Gradle compiler worker). That
            // makes it a single path for all modules, so one module's generated grails.factories /
            // grails-plugin.xml can leak into another. In an isolated build, fail loudly instead.
            if (isolatedBuild) {
                throw new IllegalStateException(
                        "Unable to resolve the compilation target directory for '${source?.name}' while the " +
                        "'${ISOLATED_BUILD_PROPERTY}' system property is set. Refusing to fall back to the shared " +
                        "relative 'build/classes/main' path, which would leak generated metadata between modules. " +
                        'Ensure the Groovy compiler supplies CompilerConfiguration.targetDirectory.')
            }
            targetDirectory = new File('build/classes/main')
        }
        return targetDirectory
    }

    /**
     * Adds the compiled class to the {@code META-INF/grails.factories} entry for the supplied type
     * when it is a concrete subtype of that type, and otherwise drops it from that entry. Existing
     * generated entries and matching project-source entries are preserved, and the resulting
     * factory file is written to the compilation target directory.
     *
     * @param classNode the class being compiled
     * @param superType the factory interface or superclass whose implementations are registered
     * @param compilationTargetDirectory the compilation output directory containing the factory file
     * @return {@code true} when {@code classNode} is a non-abstract subtype of {@code superType} and
     *         was registered; {@code false} otherwise
     */
    static boolean updateGrailsFactoriesWithType(ClassNode classNode, ClassNode superType, File compilationTargetDirectory) {
        FactoriesFileWriter.updateFactoriesWithType(
                classNode,
                superType,
                compilationTargetDirectory,
                'META-INF/grails.factories',
                ['src/main/resources/META-INF/grails.factories']
        )
    }

    private static boolean updateGrailsFactoriesWithTypes(ClassNode classNode, Collection<ClassNode> superTypes, File compilationTargetDirectory) {
        // every type is visited rather than stopping at the first that registers the class: one it
        // is no longer a subtype of has to drop it
        boolean registered = false
        for (ClassNode superType : superTypes) {
            registered = updateGrailsFactoriesWithType(classNode, superType, compilationTargetDirectory) || registered
        }
        registered
    }

    /**
     * Creates or updates the generated {@code META-INF/grails-plugin.xml} descriptor and carries
     * forward artefact classes collected during compilation.
     *
     * @param pluginClassNode the compiled plugin descriptor class, or {@code null} when none was found
     * @param pluginVersion the plugin version, or {@code null} when no concrete plugin descriptor
     *                        is being generated
     * @param transformedClassNames the artefact classes transformed in the current source unit
     * @param pluginXmlFile the generated plugin descriptor file
     */
    protected void generatePluginXml(
            @Nullable ClassNode pluginClassNode,
            @Nullable String pluginVersion,
            Set<String> transformedClassNames,
            File pluginXmlFile
    ) {
        // first check if plugin.xml exists
        pluginXmlFile.parentFile.mkdirs()
        def pluginXmlExists = pluginXmlFile.exists()
        def pluginClasses = [] as LinkedHashSet<String>
        pluginClasses.addAll(transformedClassNames)
        pluginClasses.addAll(pendingPluginClassNames)

        // Create or update grails-plugin.xml when a concrete plugin class is present; otherwise,
        // update an existing descriptor or defer resource names until the descriptor is compiled.
        if (pluginClassNode && !pluginClassNode.abstract) {
            if (!pluginXmlExists) {
                // The plugin descriptor is being compiled for the first time.
                writePluginXml(pluginClassNode, pluginVersion, pluginXmlFile, pluginClasses)
            } else {
                // Refresh the existing descriptor with the current plugin metadata and resources.
                updatePluginXml(pluginClassNode, pluginVersion, pluginXmlFile, pluginClasses)
            }
        } else if (pluginXmlExists) {
            // Add resources from this source unit to the existing descriptor.
            updatePluginXml(null, pluginVersion, pluginXmlFile, pluginClasses)
        } else {
            // Defer these resource names until a source unit compiles the plugin descriptor.
            pendingPluginClassNames.addAll(transformedClassNames)
        }
    }

    /**
     * Writes a new plugin descriptor from the plugin class metadata and supplied artefact classes.
     *
     * @param pluginClassNode the plugin descriptor class
     * @param pluginVersion the required plugin version when {@code pluginClassNode} is present, or
     *                      {@code null} when writing a resources-only descriptor
     * @param pluginXml the output descriptor file
     * @param artefactClassNames artefact class names to include as resources
     */
    void writePluginXml(
            @Nullable ClassNode pluginClassNode,
            @Nullable String pluginVersion,
            File pluginXml,
            Collection<String> artefactClassNames
    ) {
        pluginXml.parentFile.mkdirs()
        if (pluginClassNode) {
            writePluginXmlWithDescriptor(pluginClassNode, pluginVersion, pluginXml, artefactClassNames)
        } else {
            writePluginXmlWithoutDescriptor(pluginXml, artefactClassNames)
        }
        pendingPluginClassNames.clear()
    }

    private void writePluginXmlWithDescriptor(
            ClassNode pluginClassNode,
            String pluginVersion,
            File pluginXml,
            Collection<String> artefactClassNames
    ) {
        def pluginInfo = new PluginAstReader().readPluginInfo(pluginClassNode)
        pluginXml.withWriter(StandardCharsets.UTF_8.name()) { Writer writer ->
            PluginXmlMarkupBuilder markupBuilder = new PluginXmlMarkupBuilder(writer)
            String pluginName = GrailsNameUtils.getLogicalPropertyName(pluginClassNode.name, 'GrailsPlugin')
            Map<?, ?> pluginProperties = pluginInfo.properties
            updatePluginExcludePatterns(pluginProperties)

            String grailsVersion = resolveGrailsVersion(pluginProperties)
            Map<String, Object> pluginAttributes = new LinkedHashMap<>()
            pluginAttributes.put('name', pluginName)
            pluginAttributes.put('version', pluginVersion)
            if (grailsVersion) {
                pluginAttributes.put('grailsVersion', grailsVersion)
            }

            markupBuilder.emitElement('plugin', pluginAttributes) {
                markupBuilder.emitElement('type', Collections.emptyMap(), pluginClassNode.name)

                for (Map.Entry<?, ?> entry : pluginProperties.entrySet()) {
                    emitPluginProperty(markupBuilder, entry.key.toString(), entry.value)
                }

                // if there are pending class names to add to the plugin.xml - add them as resources
                if (artefactClassNames) {
                    markupBuilder.emitElement('resources', Collections.emptyMap()) {
                        for (String artefactClassName : artefactClassNames) {
                            if (!isResourceExcludedByPlugin(artefactClassName)) {
                                markupBuilder.emitElement('resource', Collections.emptyMap(), artefactClassName)
                            }
                        }
                    }
                }
            }
        }
    }

    private void writePluginXmlWithoutDescriptor(File pluginXml, Collection<String> artefactClassNames) {
        pluginXml.withWriter(StandardCharsets.UTF_8.name()) { Writer writer ->
            PluginXmlMarkupBuilder markupBuilder = new PluginXmlMarkupBuilder(writer)
            markupBuilder.emitElement('plugin', Collections.emptyMap()) {
                markupBuilder.emitElement('resources', Collections.emptyMap()) {
                    for (String artefactClassName : artefactClassNames) {
                        if (!isResourceExcludedByPlugin(artefactClassName)) {
                            markupBuilder.emitElement('resource', Collections.emptyMap(), artefactClassName)
                        }
                    }
                }
            }
        }
    }

    /**
     * Updates an existing plugin descriptor with plugin metadata and newly discovered artefact
     * resources. Existing {@code <resources>} blocks, their attributes, and non-resource children
     * are preserved in place, and subclass overrides of {@link #handleExcludes(GPathResult)} are
     * honoured. If the descriptor cannot be parsed or written, it is recreated; other failures
     * propagate to abort compilation.
     *
     * @param pluginClassNode the plugin descriptor class, or {@code null} when only resources are updated
     * @param pluginVersion the plugin version, or {@code null} when only resources are updated
     * @param pluginXmlFile the existing plugin descriptor file
     * @param artefactClassNames artefact class names to add as resources
     */
    void updatePluginXml(
            @Nullable ClassNode pluginClassNode,
            @Nullable String pluginVersion,
            File pluginXmlFile,
            Collection<String> artefactClassNames
    ) {
        if (!pluginClassNode && !artefactClassNames) return
        try {
            Node pluginXml = createPluginXmlParser().parse(pluginXmlFile)
            boolean customHandleExcludes = isHandleExcludesOverridden()
            boolean modified = false
            if (pluginClassNode) {
                updatePluginXmlProperties(pluginClassNode, pluginVersion, pluginXml)
                modified = true
            }
            if (updatePluginXmlResources(pluginXml, artefactClassNames, !customHandleExcludes)) {
                modified = true
            }
            if (customHandleExcludes) {
                Node updatedByOverride = applyOverriddenHandleExcludes(pluginXml)
                if (updatedByOverride != null) {
                    pluginXml = updatedByOverride
                    modified = true
                }
            }
            if (modified) {
                writeFormattedPluginXml(pluginXml, pluginXmlFile)
            }

            pendingPluginClassNames.clear()

        } catch (IOException | ParserConfigurationException | SAXException e) {
            // Invalid or unreadable descriptor; recreate it
            log.warn('Failed to update existing file {}. Recreating it instead...', pluginXmlFile.absolutePath, e)
            if (pluginClassNode) {
                writePluginXml(pluginClassNode, pluginVersion, pluginXmlFile, artefactClassNames)
            } else {
                pluginXmlFile.delete()
                pendingPluginClassNames.addAll(artefactClassNames)
            }
        }
    }

    /**
     * Removes resources matching the configured plugin exclusion patterns from a parsed descriptor.
     *
     * @param pluginXml the parsed plugin descriptor
     */
    @CompileDynamic
    protected void handleExcludes(GPathResult pluginXml) {
        if (pluginExcludePatterns) {
            pluginXml.resources.resource.each { resourceNode ->
                if (isResourceExcludedByPlugin((resourceNode as GPathResult).text())) {
                    resourceNode.replaceNode {}
                }
            }
        }
    }

    /**
     * Determines whether a resource name matches any configured plugin exclusion pattern.
     *
     * @param resourceName the resource name to test
     * @return {@code true} when the resource should be excluded
     */
    private boolean isResourceExcludedByPlugin(String resourceName) {
        if (!pluginExcludePatterns) {
            return false
        }
        String resourcePath = resourceName.replace('.', '/')
        pluginExcludePatterns.any { String pattern ->
            ANT_PATH_MATCHER.match(pattern, resourcePath)
        }
    }

    private void updatePluginExcludePatterns(Map<?, ?> pluginProperties) {
        pluginExcludePatterns.clear()
        Object pluginExcludes = pluginProperties.get('pluginExcludes')
        if (pluginExcludes instanceof List) {
            for (Object pattern : (List<?>) pluginExcludes) {
                if (pattern != null) {
                    pluginExcludePatterns.add(pattern.toString())
                }
            }
        }
    }

    private void updatePluginXmlProperties(
            ClassNode pluginClassNode,
            @Nullable String pluginVersion,
            Node pluginXml
    ) {
        Map<?, ?> pluginProperties = new PluginAstReader().readPluginInfo(pluginClassNode).properties
        updatePluginExcludePatterns(pluginProperties)

        String pluginName = GrailsNameUtils.getLogicalPropertyName(pluginClassNode.name, 'GrailsPlugin')
        String grailsVersion = resolveGrailsVersion(pluginProperties)
        Map<Object, Object> updatedAttributes = new LinkedHashMap<>()
        updatedAttributes.put('name', pluginName)
        updatedAttributes.put('version', pluginVersion)
        if (grailsVersion) {
            updatedAttributes.put('grailsVersion', grailsVersion)
        } else {
            Object existingGrailsVersion = pluginXml.attributes().get('grailsVersion')
            if (existingGrailsVersion != null) {
                updatedAttributes.put('grailsVersion', existingGrailsVersion)
            }
        }
        for (Map.Entry<?, ?> entry : pluginXml.attributes().entrySet()) {
            String attrName = formatXmlName(entry.key)
            if (attrName != 'name' && attrName != 'version' && attrName != 'grailsVersion') {
                updatedAttributes.put(entry.key, entry.value)
            }
        }
        pluginXml.attributes().clear()
        pluginXml.attributes().putAll(updatedAttributes)

        upsertChildElement(pluginXml, 'type', pluginClassNode.name, true)
        for (Map.Entry<?, ?> entry : pluginProperties.entrySet()) {
            upsertChildElement(pluginXml, entry.key.toString(), entry.value, false)
        }
    }

    private static Node createPropertyNode(String name, @Nullable Object value) {
        createPropertyNode(name, value, Collections.emptyMap())
    }

    /**
     * Creates the element for a plugin property, keeping attributes of the element it replaces.
     * A Map value owns the element's attributes, so only namespace declarations are kept for it;
     * any other value keeps every existing attribute and replaces only the content.
     *
     * @param name the qualified element name
     * @param value the property value
     * @param existingAttributes the attributes of the element being replaced
     * @return the property element
     */
    private static Node createPropertyNode(String name, @Nullable Object value, Map<?, ?> existingAttributes) {
        Map<Object, Object> attributes = new LinkedHashMap<>()
        for (Map.Entry<?, ?> entry : existingAttributes.entrySet()) {
            if (!(value instanceof Map) || isNamespaceDeclaration(entry.key)) {
                attributes.put(entry.key, entry.value)
            }
        }
        if (value instanceof Map) {
            attributes.putAll((Map<?, ?>) value)
            return new Node(null, name, attributes)
        }
        if (value == null || value == '') {
            return new Node(null, name, attributes)
        }
        new Node(null, name, attributes, value.toString())
    }

    private static boolean isNamespaceDeclaration(Object attributeName) {
        String name = formatXmlName(attributeName)
        name == 'xmlns' || name.startsWith('xmlns:')
    }

    private static void upsertChildElement(Node parent, String localName, @Nullable Object value, boolean insertFirst) {
        List<Object> children = parent.children()
        boolean matched = false
        for (int i = 0; i < children.size(); i++) {
            Object child = children.get(i)
            if (child instanceof Node && localXmlName(((Node) child).name()) == localName) {
                // Every element with the property's name is updated, as a GPath assignment does,
                // so a second element (such as one per xml:lang) is kept rather than left stale.
                Node existing = (Node) child
                children.set(i, createPropertyNode(formatXmlName(existing.name()), value, existing.attributes()))
                matched = true
            }
        }
        if (matched) {
            return
        }
        Node created = createPropertyNode(localName, value)
        if (insertFirst) {
            children.add(0, created)
            return
        }
        int firstResourcesIndex = -1
        for (int i = 0; i < children.size(); i++) {
            Object child = children.get(i)
            if (child instanceof Node && localXmlName(((Node) child).name()) == 'resources') {
                firstResourcesIndex = i
                break
            }
        }
        if (firstResourcesIndex >= 0) {
            children.add(firstResourcesIndex, created)
        } else {
            children.add(created)
        }
    }

    private boolean isHandleExcludesOverridden() {
        Class<?> current = getClass()
        while (current != null && current != GlobalGrailsClassInjectorTransformation) {
            try {
                current.getDeclaredMethod('handleExcludes', GPathResult)
                return true
            } catch (NoSuchMethodException ignored) {
                current = current.superclass
            }
        }
        false
    }

    private @Nullable Node applyOverriddenHandleExcludes(Node pluginXml)
            throws IOException, ParserConfigurationException, SAXException {
        String beforeXml = renderPluginXml(pluginXml)
        GPathResult slurped = IOUtils.createXmlSlurper().parseText(beforeXml)
        handleExcludes(slurped)
        StringWriter buffer = new StringWriter()
        createMarkup(slurped).writeTo(buffer)
        Node afterNode = createPluginXmlParser().parseText(buffer.toString())
        for (Node resourcesNode : findChildElements(afterNode, 'resources')) {
            collapseWhitespaceOnlyChildren(resourcesNode)
        }
        String afterXml = renderPluginXml(afterNode)
        beforeXml != afterXml ? afterNode : null
    }

    private static Writable createMarkup(GPathResult node) {
        (Writable) new StreamingMarkupBuilder().bindNode(node)
    }

    /**
     * Creates a hardened {@link XmlParser} that rejects {@code DOCTYPE} declarations while
     * preserving lexical attribute order, qualified attribute/element names, namespace bindings,
     * and whitespace-only leaf text values.
     *
     * @return a configured XML parser
     */
    private static XmlParser createPluginXmlParser() throws ParserConfigurationException, SAXException {
        new PluginXmlParser()
    }

    /**
     * Writes a parsed plugin descriptor node tree to {@code pluginXmlFile} using
     * {@link MarkupBuilder} formatting matching a freshly generated descriptor.
     *
     * @param pluginXml the parsed plugin descriptor root node
     * @param pluginXmlFile the target descriptor file
     */
    private static void writeFormattedPluginXml(Node pluginXml, File pluginXmlFile) throws IOException {
        pluginXmlFile.withWriter(StandardCharsets.UTF_8.name()) { Writer writer ->
            writeXmlNode(pluginXml, new PluginXmlMarkupBuilder(writer))
        }
    }

    private static String renderPluginXml(Node pluginXml) {
        StringWriter writer = new StringWriter()
        writeXmlNode(pluginXml, new PluginXmlMarkupBuilder(writer))
        writer.toString()
    }

    private static void emitPluginProperty(PluginXmlMarkupBuilder builder, String name, @Nullable Object value) {
        if (value instanceof Map) {
            builder.emitElement(name, formatXmlAttributes((Map<?, ?>) value))
        } else if (value == null || value == '') {
            builder.emitElement(name, Collections.emptyMap())
        } else {
            builder.emitElement(name, Collections.emptyMap(), value.toString())
        }
    }

    private static String formatXmlName(Object name) {
        name instanceof QName ? ((QName) name).qualifiedName : name.toString()
    }

    private static String localXmlName(Object name) {
        if (name instanceof QName) {
            return ((QName) name).localPart
        }
        String qualified = name.toString()
        int colon = qualified.indexOf(':')
        colon >= 0 ? qualified.substring(colon + 1) : qualified
    }

    private static @Nullable String xmlPrefix(Object name) {
        if (name instanceof QName) {
            String prefix = ((QName) name).prefix
            return prefix ?: null
        }
        String qualified = name.toString()
        int colon = qualified.indexOf(':')
        colon > 0 ? qualified.substring(0, colon) : null
    }

    private static void collapseWhitespaceOnlyChildren(Node node) {
        if (node.children().every { Object child -> !(child instanceof Node) && (child == null || child.toString().trim().isEmpty()) }) {
            node.children().clear()
        }
    }

    private static Map<String, Object> formatXmlAttributes(Map<?, ?> attributes) {
        Map<String, Object> formatted = new LinkedHashMap<>(attributes.size())
        for (Map.Entry<?, ?> entry : attributes.entrySet()) {
            formatted.put(formatXmlName(entry.key), entry.value)
        }
        formatted
    }

    /**
     * Recursively emits an XML {@link Node} and its children through the supplied
     * {@link PluginXmlMarkupBuilder}, ignoring inter-element indentation text nodes while
     * preserving mixed content and leaf element text verbatim.
     *
     * @param node the XML node to emit
     * @param builder the target markup builder
     */
    private static void writeXmlNode(Node node, PluginXmlMarkupBuilder builder) {
        String elementName = formatXmlName(node.name())
        Map<String, Object> attributes = formatXmlAttributes(node.attributes())
        List<?> children = node.children()
        List<Node> elementChildren = []
        boolean hasMixedText = false
        for (Object child : children) {
            if (child instanceof Node) {
                elementChildren.add((Node) child)
            } else if (child instanceof String && !((String) child).trim().isEmpty()) {
                hasMixedText = true
            }
        }

        if (elementChildren) {
            if (hasMixedText) {
                String inlineContent = renderInlineChildren(children)
                builder.emitElement(elementName, attributes) {
                    builder.mkp.yieldUnescaped(inlineContent)
                }
            } else {
                builder.emitElement(elementName, attributes) {
                    for (Node child : elementChildren) {
                        writeXmlNode(child, builder)
                    }
                }
            }
        } else {
            String text = node.text()
            if (text) {
                builder.emitElement(elementName, attributes, text)
            } else {
                builder.emitElement(elementName, attributes)
            }
        }
    }

    private static String renderInlineChildren(List<?> children) {
        StringWriter writer = new StringWriter()
        IndentPrinter printer = new IndentPrinter(new PrintWriter(writer), '', false)
        PluginXmlMarkupBuilder inlineBuilder = new PluginXmlMarkupBuilder(printer)
        writeInlineChildren(children, inlineBuilder)
        printer.flush()
        writer.toString()
    }

    private static void writeInlineChildren(List<?> children, PluginXmlMarkupBuilder builder) {
        for (Object child : children) {
            if (child instanceof Node) {
                writeInlineXmlNode((Node) child, builder)
            } else if (child instanceof String) {
                builder.mkp.yield((String) child)
            }
        }
    }

    private static void writeInlineXmlNode(Node node, PluginXmlMarkupBuilder builder) {
        String elementName = formatXmlName(node.name())
        Map<String, Object> attributes = formatXmlAttributes(node.attributes())
        List<?> children = node.children()
        boolean hasElementChild = children.any { it instanceof Node }
        if (hasElementChild) {
            builder.emitElement(elementName, attributes) {
                writeInlineChildren(children, builder)
            }
        } else {
            String text = node.text()
            if (text) {
                builder.emitElement(elementName, attributes, text)
            } else {
                builder.emitElement(elementName, attributes)
            }
        }
    }

    /**
     * Finds all direct child elements with the given local name in declaration order.
     *
     * @param parent the parent XML node
     * @param localName the child element local name to match
     * @return the matching child nodes in declaration order
     */
    private static List<Node> findChildElements(Node parent, String localName) {
        List<Node> matches = []
        for (Object child : parent.children()) {
            if (child instanceof Node && localXmlName(((Node) child).name()) == localName) {
                matches.add((Node) child)
            }
        }
        matches
    }

    private static @Nullable String resolveGrailsVersion(Map pluginProperties) {
        resolveGrailsVersionWithFrameworkVersion(
                pluginProperties,
                GlobalGrailsClassInjectorTransformation.package.implementationVersion
        )
    }

    static @Nullable String resolveGrailsVersionWithFrameworkVersion(
            Map pluginProperties,
            @Nullable String frameworkVersion
    ) {
        def declaredVersion = pluginProperties['grailsVersion']?.toString()
        if (declaredVersion) {
            return declaredVersion
        }
        frameworkVersion ? "${frameworkVersion} > *" : null
    }

    /**
     * Updates every {@code <resources>} section of a parsed plugin descriptor by removing any
     * excluded entries (when default excludes apply) and appending artefact classes not already
     * present in any {@code <resources>} block.
     *
     * @param pluginXml the parsed plugin descriptor root node
     * @param artefactClassNames artefact class names to add
     * @param applyDefaultExcludes whether to apply {@link #pluginExcludePatterns} here rather than
     *                             deferring filtering to an overridden {@link #handleExcludes(GPathResult)}
     * @return {@code true} if any resource was added or removed
     */
    private boolean updatePluginXmlResources(
            Node pluginXml,
            Collection<String> artefactClassNames,
            boolean applyDefaultExcludes
    ) {
        boolean modified = false
        List<Node> resourcesNodes = findChildElements(pluginXml, 'resources')
        Set<String> existingNames = new LinkedHashSet<>()

        for (Node resourcesNode : resourcesNodes) {
            List<Node> toRemove = []
            for (Object child : resourcesNode.children()) {
                if (child instanceof Node && localXmlName(((Node) child).name()) == 'resource') {
                    String resourceName = ((Node) child).text()
                    if (applyDefaultExcludes && isResourceExcludedByPlugin(resourceName)) {
                        toRemove.add((Node) child)
                    } else if (resourceName) {
                        existingNames.add(resourceName)
                    }
                }
            }
            if (toRemove) {
                for (Node excluded : toRemove) {
                    resourcesNode.remove(excluded)
                }
                collapseWhitespaceOnlyChildren(resourcesNode)
                modified = true
            }
        }

        List<String> missingNames = []
        for (String className : artefactClassNames) {
            if ((!applyDefaultExcludes || !isResourceExcludedByPlugin(className)) && existingNames.add(className)) {
                missingNames.add(className)
            }
        }

        if (missingNames) {
            Node targetResources = resourcesNodes ? resourcesNodes.first() : pluginXml.appendNode('resources')
            String prefix = xmlPrefix(targetResources.name())
            String resourceName = prefix ? prefix + ':resource' : 'resource'
            for (String className : missingNames) {
                targetResources.appendNode(resourceName, className)
            }
            modified = true
        }

        modified
    }

    /**
     * Hardened {@link XmlParser} subclass that preserves qualified names (such as {@code xml:lang})
     * and namespace declarations reported via SAX prefix mappings so descriptors round-trip as
     * valid XML.
     */
    @CompileStatic
    private static final class PluginXmlParser extends XmlParser {

        private final Map<String, String> pendingNamespaces = new LinkedHashMap<>()

        PluginXmlParser() throws ParserConfigurationException, SAXException {
            super(IOUtils.newSAXParser())
            keepIgnorableWhitespace = true
            trimWhitespace = false
        }

        @Override
        void startPrefixMapping(String prefix, String uri) throws SAXException {
            if (!prefix) {
                // A default-namespace reset (xmlns="") arrives with an empty URI and must be kept,
                // or the element would move into the default namespace of its ancestor.
                pendingNamespaces.put('xmlns', uri ?: '')
            } else if (uri) {
                pendingNamespaces.put('xmlns:' + prefix, uri)
            }
            super.startPrefixMapping(prefix, uri)
        }

        @Override
        protected Node createNode(Node parent, Object name, Map attributes) {
            if (!pendingNamespaces.isEmpty()) {
                Map<Object, Object> merged = new LinkedHashMap<Object, Object>(pendingNamespaces)
                merged.putAll(attributes)
                pendingNamespaces.clear()
                return super.createNode(parent, name, merged)
            }
            super.createNode(parent, name, attributes)
        }

        @Override
        protected Object getElementName(String namespaceURI, String localName, String qName) {
            qName ?: super.getElementName(namespaceURI, localName, qName)
        }
    }

    /**
     * {@link MarkupBuilder} subclass that emits elements directly through {@link #doInvokeMethod}
     * so element names colliding with {@link Object} or {@link MarkupBuilder} methods (such as
     * {@code equals}) are written as XML tags rather than dispatched as Java/Groovy method calls.
     */
    @CompileStatic
    private static class PluginXmlMarkupBuilder extends MarkupBuilder {

        PluginXmlMarkupBuilder(Writer writer) {
            super(writer)
        }

        PluginXmlMarkupBuilder(IndentPrinter printer) {
            super(printer)
        }

        void emitElement(String name, Map<?, ?> attributes) {
            doInvokeMethod(name, name, [attributes] as Object[])
        }

        void emitElement(String name, Map<?, ?> attributes, String text) {
            doInvokeMethod(name, name, [attributes, text] as Object[])
        }

        void emitElement(String name, Map<?, ?> attributes, Closure<?> body) {
            doInvokeMethod(name, name, [attributes, body] as Object[])
        }
    }
}
