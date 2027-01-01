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

import groovy.xml.XmlSlurper
import groovy.xml.slurpersupport.GPathResult
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.classgen.GeneratorContext
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.Phases
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.control.customizers.CompilationCustomizer
import org.codehaus.groovy.transform.stc.StaticTypeCheckingSupport

import ch.qos.logback.classic.Level
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import grails.artefact.Artefact
import grails.plugins.metadata.GrailsPlugin
import grails.util.GrailsNameUtils
import org.apache.grails.common.compiler.GroovyTransformOrder
import org.apache.grails.core.testing.support.LogCapture

class GlobalGrailsClassInjectorTransformationSpec extends Specification {

    @TempDir
    File tempDir

    @Subject
    def transformation = new GlobalGrailsClassInjectorTransformation()

    def setup() {
        // Set zero trait injectors before each test to avoid cross-test contamination
        TraitInjectionUtils.@traitInjectors = []
    }

    def cleanup() {
        // Reset the trait injectors after each test to avoid cross-test contamination
        TraitInjectionUtils.@traitInjectors = null
    }

    void "a correct plugin xml file is generated when the plugin xml doesn't exist"() {
        given: "a file that doesn't yet exist"
            def pluginXml = new File(tempDir, 'plugin-xml-gen-test.test.xml')

        and: "the class node for a plugin descriptor"
            def classNode = compilePlugin('class FooGrailsPlugin {}')

        expect: "the file doesn't exist"
            !pluginXml.exists()

        when: "the transformation generates the xml file"
            transformation.generatePluginXml(
                    classNode,
                    '1.0',
                    ['Foo'] as Set,
                    pluginXml
            )

        then: "the file exists"
            pluginXml.exists()

        when: "the xml is parsed"
            def xml = new XmlSlurper().parse(pluginXml)

        then: "the generated xml is valid"
            xml.@name.text() == 'foo'
            xml.type.text() == 'FooGrailsPlugin'
            xml.resources.size() == 1
            xml.resources.resource.text() == 'Foo'
    }

    void "a correct plugin xml file is updated when the plugin xml does exist"() {
        given: "an existing file"
            def pluginXml = File.createTempFile('plugin-xml-gen-test', '.test.xml', tempDir)
            def classNode = compilePlugin('class BarGrailsPlugin {}')
            pluginXml.text = '''
                <plugin name="foo">
                    <type>FooGrailsPlugin</type>
                    <resources>
                        <resource>Foo</resource>
                        <resource>Bar</resource>
                        <resource>Baz</resource>
                    </resources>
                </plugin>
            '''

        when: "the transformation generates the xml"
            transformation.generatePluginXml(
                    classNode,
                    '1.0',
                    ['Foo', 'Bar'] as Set,
                    pluginXml
            )

        then: "the file still exists"
            pluginXml.exists()

        when: "the xml is parsed"
            def xml = new XmlSlurper().parse(pluginXml)

        then: "the generated plugin.xml is valid"
            xml.@name.text() == 'bar'
            xml.type.text() == 'BarGrailsPlugin'
            xml.resources.resource.size() == 3
            xml.resources.resource.text() == 'FooBarBaz'
    }

    def "resolveGrailsVersionWithFrameworkVersion prefers declared plugin metadata"() {
        expect:
            GlobalGrailsClassInjectorTransformation.resolveGrailsVersionWithFrameworkVersion(
                    [grailsVersion: '3.0 > *'],
                    '8.0.0'
            ) == '3.0 > *'
    }

    def "resolveGrailsVersionWithFrameworkVersion formats the framework version when plugin metadata is absent"() {
        expect:
            GlobalGrailsClassInjectorTransformation.resolveGrailsVersionWithFrameworkVersion([:], '8.0.0') == '8.0.0 > *'
    }

    def "resolveGrailsVersionWithFrameworkVersion returns null when both plugin and framework metadata are absent"() {
        expect:
            GlobalGrailsClassInjectorTransformation.resolveGrailsVersionWithFrameworkVersion([:], null) == null
    }

    @RestoreSystemProperties
    void "isIsolatedBuild reflects the 'grails.isolated.build' system property"() {
        when:
            System.setProperty('grails.isolated.build', value)

        then:
            GlobalGrailsClassInjectorTransformation.isIsolatedBuild() == expected

        where:
            value   || expected
            'true'  || true
            'false' || false
            'TRUE'  || true
            'y'     || true
            'null'  || false
            '1'     || true
            '0'     || false
            '-1'    || false
            ''      || false
    }

    void "resolveCompilationTargetDirectory returns the configured target directory"() {
        given:
            def targetDir = new File(tempDir, 'isolated-target/build/classes/groovy/main')
            def source = sourceUnitWithTarget(targetDir)

        expect: "the configured directory is used regardless of build isolation"
            GlobalGrailsClassInjectorTransformation.resolveCompilationTargetDirectory(source, false) == targetDir
            GlobalGrailsClassInjectorTransformation.resolveCompilationTargetDirectory(source, true) == targetDir
    }

    void "resolveCompilationTargetDirectory falls back to the shared relative path for a non-isolated build"() {
        given: "a source unit without a configured target directory"
            def source = sourceUnitWithTarget(null)

        when:
            def resolvedDir = GlobalGrailsClassInjectorTransformation.resolveCompilationTargetDirectory(source, false)

        then: "the legacy relative fallback is used"
            resolvedDir == new File('build/classes/main')
    }

    void "resolveCompilationTargetDirectory fails fast instead of falling back for an isolated build"() {
        given: "a source unit without a configured target directory"
            def source = sourceUnitWithTarget(null)

        when: "the target directory cannot be resolved in an isolated build"
            GlobalGrailsClassInjectorTransformation.resolveCompilationTargetDirectory(source, true)

        then: "the build fails loudly rather than writing to a shared location"
            def e = thrown(IllegalStateException)
            e.message.contains('grails.isolated.build')
    }

    @RestoreSystemProperties
    void "findSourceDirectory prefers the per-project base.dir system property when set"() {
        given: "base.dir points at an existing directory"
            System.setProperty('base.dir', tempDir.absolutePath)
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def resolvedDir = FactoriesFileWriter.findSourceDirectory(targetDir)

        then: "the build-tool supplied base.dir wins"
            resolvedDir == tempDir
    }

    @RestoreSystemProperties
    void "findSourceDirectory walks up to the project directory when base.dir is not set"() {
        given: "no base.dir and a standard per-project compile target"
            System.clearProperty('base.dir')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def resolvedDir = FactoriesFileWriter.findSourceDirectory(targetDir)

        then: "it resolves to the parent of the build directory"
            resolvedDir == tempDir
    }

    void "priority returns the global grails transform order"() {
        expect:
            new GlobalGrailsClassInjectorTransformation().priority() == GroovyTransformOrder.GLOBAL_GRAILS_TRANSFORM_ORDER
    }

    void "the global transform ignores a source without a resolvable URL"() {
        when:
            new GlobalGrailsClassInjectorTransformation().visit([] as ASTNode[], Stub(SourceUnit) {
                getName() >> null
            })

        then:
            noExceptionThrown()
    }

    void "the global transform stamps a GrailsPlugin descriptor class with a version property"() {
        given: "a *GrailsPlugin class with no explicit version property, and nowhere for plugin.xml to exist yet"
            def sourceFile = new File(tempDir, 'PlainGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when: "the source is compiled, exercising the registered global transform"
            def classNode = compileToFile(
                    sourceFile,
                    'class PlainGrailsPlugin {}',
                    targetDir, [projectVersion: '1.5']
            )

        then: "the plugin class is stamped with the resolved version"
            classNode.getProperty('version') != null

        and: "the plugin.xml describing it is generated as a side effect"
            new File(targetDir, 'META-INF/grails-plugin.xml').exists()
    }

    void "the global transform resolves a plugin version declared on the plugin class"() {
        given: "a plugin descriptor with a declared version and no compiler project metadata"
            def sourceFile = new File(tempDir, 'DeclaredGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        class DeclaredGrailsPlugin {
                            def version = '3.0'
                        }
                    ''',
                    targetDir
            )

        then:
            classNode.getProperty('version').initialExpression.text == '3.0'
            new File(targetDir, 'META-INF/grails-plugin.xml').exists()
    }

    void "the implicit beans convention leaves a plugin descriptor's unrelated beans property alone"() {
        given: "a descriptor whose beans property is not the DSL, as a pre-8.0 plugin's may well be"
            def sourceFile = new File(tempDir, 'UnrelatedBeansGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when: "it is compiled with the beans DSL on the classpath"
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        class UnrelatedBeansGrailsPlugin {
                            def version = '1.0'
                            def beans = [someKey: 'someValue']
                        }
                    ''',
                    targetDir
            )

        then: "the property survives, rather than being claimed and failed as a malformed DSL block"
            classNode.getProperty('beans') != null
    }

    void "the implicit beans convention leaves a closure that is not DSL-shaped alone"() {
        given: "a descriptor with a beans closure of ordinary Groovy"
            def sourceFile = new File(tempDir, 'OtherClosureGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        class OtherClosureGrailsPlugin {
                            def version = '1.0'
                            def beans = {
                                println 'not the DSL'
                            }
                        }
                    ''',
                    targetDir
            )

        then:
            classNode.getProperty('beans') != null
    }

    void "the implicit beans convention claims a DSL-shaped beans closure"() {
        given: "a descriptor whose beans closure is the DSL, chained qualifiers included"
            def sourceFile = new File(tempDir, 'DslBeansGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        @org.springframework.boot.autoconfigure.AutoConfiguration
                        class DslBeansGrailsPlugin extends grails.plugins.Plugin {
                            def version = '1.0'
                            def beans = {
                                bean('greeting', String) { 'hello' }
                                bean('lazyGreeting', String).lazy() { 'later' }
                            }
                        }
                    ''',
                    targetDir
            )

        then: "the property is consumed by the transform, unlike the two cases above"
            classNode.getProperty('beans') == null

        and: "the name settled by the local transform is registered at the global transform's target"
            new File(targetDir,
                    'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').text.trim() ==
                    'DslBeansAutoConfiguration'
    }

    void "an explicitly annotated descriptor registers its sibling too"() {
        given: "the entry path the convention does not take: the local transform runs after this one"
            def sourceFile = new File(tempDir, 'AnnotatedBeansGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        @grails.compiler.beans.GrailsBeans
                        @org.springframework.boot.autoconfigure.AutoConfiguration
                        class AnnotatedBeansGrailsPlugin extends grails.plugins.Plugin {
                            def version = '1.0'
                            def beans = {
                                bean('greeting', String) { 'hello' }
                            }
                        }
                    ''',
                    targetDir
            )

        then: "the annotation's own transform consumed the closure"
            classNode.getProperty('beans') == null

        and: "and registered the sibling, which is what silently did not happen before"
            new File(targetDir,
                    'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').text.trim() ==
                    'AnnotatedBeansAutoConfiguration'
    }

    void "the implicit beans convention claims the closure of a descriptor that is not a Plugin"() {
        given: "the descriptor names itself *GrailsPlugin but does not extend Plugin, so nothing is generated"
            def sourceFile = new File(tempDir, 'PlainDslBeansGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        @org.springframework.boot.autoconfigure.AutoConfiguration
                        class PlainDslBeansGrailsPlugin {
                            def version = '1.0'
                            def beans = {
                                bean('greeting', String) { 'hello' }
                                bean('lazyGreeting', String).lazy() { 'later' }
                            }
                        }
                    ''',
                    targetDir
            )

        then: "the closure is still compiled, onto the class itself rather than onto a sibling"
            classNode.getProperty('beans') == null

        and: "only the sibling generated for a plugin descriptor is registered, and there is none here"
            !new File(targetDir,
                    'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').exists()
    }

    void "the implicit beans convention compiles a unit test's beans closure onto a nested configuration class"() {
        given: "a Spock spec implementing the testing support's trait, stood in for here, in a test source directory"
            def testSources = new File(tempDir, 'src/test/groovy')
            def trait = new File(testSources, 'org/grails/testing/GrailsUnitTest.groovy')
            trait.parentFile.mkdirs()
            trait.text = 'package org.grails.testing\ninterface GrailsUnitTest { }\n'
            def spec = new File(testSources, 'ReportServiceSpec.groovy')
            spec.text = '''
                class ReportServiceSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        bean('greeting', String) { 'hello' }
                    }
                }
            '''
            def targetDir = new File(tempDir, 'build/classes/groovy/test')

        when:
            def cu = new CompilationUnit(new CompilerConfiguration(targetDirectory: targetDir))
            cu.addSource(trait)
            cu.addSource(spec)
            cu.compile(Phases.CANONICALIZATION)
            ClassNode test = cu.AST.getClass('ReportServiceSpec')
            ClassNode configuration = cu.AST.getClass('ReportServiceSpec$BeansConfiguration')

        then: "the property is consumed with no @GrailsBeans written"
            test.getProperty('beans') == null

        and: "the beans are on the nested class the testing support registers"
            configuration != null
            configuration.getMethod('greeting', [] as Parameter[]) != null

        and: "nothing is registered as an auto-configuration"
            !new File(targetDir,
                    'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').exists()
    }

    void "the implicit beans convention reports a unit test's @Shared beans block rather than dropping it"() {
        given: "Spock renames a shared field and removes its property before this transform runs"
            def testSources = new File(tempDir, 'src/test/groovy')
            def trait = new File(testSources, 'org/grails/testing/GrailsUnitTest.groovy')
            trait.parentFile.mkdirs()
            trait.text = 'package org.grails.testing\ninterface GrailsUnitTest { }\n'
            def spec = new File(testSources, 'SharedBeansSpec.groovy')
            spec.text = '''
                class SharedBeansSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    @spock.lang.Shared
                    def beans = {
                        bean('greeting', String) { 'hello' }
                    }
                }
            '''

        when:
            def cu = new CompilationUnit(new CompilerConfiguration(targetDirectory: new File(tempDir, 'build/classes/groovy/test')))
            cu.addSource(trait)
            cu.addSource(spec)
            cu.compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains("A unit test's 'beans' block cannot be @Shared")
    }

    void "a unit test's unrelated @Shared beans field is left alone"() {
        given: "a shared beans field that is not the DSL"
            def testSources = new File(tempDir, 'src/test/groovy')
            def spec = new File(testSources, 'SharedMapSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class SharedMapSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    @spock.lang.Shared
                    def beans = [someKey: 'someValue']
                }
            '''

        when: "it compiles"
            def cu = unitTestCompilation(spec)
            cu.compile(Phases.CANONICALIZATION)

        then: "nothing is reported or generated"
            cu.AST.getClass('SharedMapSpec$BeansConfiguration') == null
    }

    void "a unit test's unrelated beans closure stays where Spock put it"() {
        given: "a beans closure that declares nothing, which Spock moves into its initializer method"
            def testSources = new File(tempDir, 'src/test/groovy')
            def spec = new File(testSources, 'UnrelatedClosureSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class UnrelatedClosureSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = { 'not the DSL' }
                }
            '''

        when:
            def cu = unitTestCompilation(spec)
            cu.compile(Phases.CANONICALIZATION)
            ClassNode unrelatedSpec = cu.AST.getClass('UnrelatedClosureSpec')

        then: "it is not moved back onto the field, and nothing is generated"
            unrelatedSpec.getProperty('beans').field.initialExpression == null
            cu.AST.getClass('UnrelatedClosureSpec$BeansConfiguration') == null
    }

    void "a unit test's beans closure compiles outside the project-source directories (#sourceDirectory)"() {
        given: "an abstract base spec shared through a source set other than src/test"
            def spec = new File(tempDir, "${sourceDirectory}/BaseBeansSpec.groovy")
            spec.parentFile.mkdirs()
            spec.text = '''
                abstract class BaseBeansSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        bean('greeting', String) { 'hello' }
                    }
                }
            '''

        when:
            def cu = unitTestCompilation(spec)
            cu.compile(Phases.CANONICALIZATION)
            ClassNode configuration = cu.AST.getClass('BaseBeansSpec$BeansConfiguration')

        then: "the property is consumed with no @GrailsBeans written"
            cu.AST.getClass('BaseBeansSpec').getProperty('beans') == null

        and: "the beans are on the nested class the testing support registers"
            configuration != null
            configuration.getMethod('greeting', [] as Parameter[]) != null

        where:
            sourceDirectory << ['src/testFixtures/groovy', 'src/integration-test/groovy', 'src/acceptanceTest/groovy']
    }

    @RestoreSystemProperties
    void "a unit test compiled from a source with no file behind it compiles its beans closure"() {
        given: "a source added as text, as an in-memory compilation does, in an isolated build"
            System.setProperty(GlobalGrailsClassInjectorTransformation.ISOLATED_BUILD_PROPERTY, 'true')
            def cu = new CompilationUnit(new CompilerConfiguration())
            cu.addSource('GrailsUnitTest.groovy', 'package org.grails.testing\ninterface GrailsUnitTest { }\n')
            cu.addSource('InMemoryBeansSpec.groovy', '''
                class InMemoryBeansSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        bean('greeting', String) { 'hello' }
                    }
                }
            ''')

        when: "it compiles with no output directory"
            cu.compile(Phases.CANONICALIZATION)
            ClassNode configuration = cu.AST.getClass('InMemoryBeansSpec$BeansConfiguration')

        then: "the beans are compiled, and no output directory was asked for"
            noExceptionThrown()
            configuration != null
            configuration.getMethod('greeting', [] as Parameter[]) != null
    }

    void "outside the project-source directories only a unit test's beans closure is compiled"() {
        given: "an application class and an artefact handler in a test-fixtures source set"
            def sources = new File(tempDir, 'src/testFixtures/groovy')
            def application = new File(sources, 'FixtureApplication.groovy')
            application.parentFile.mkdirs()
            application.text = '''
                class FixtureApplication extends grails.boot.config.GrailsAutoConfiguration {
                    def beans = {
                        bean('greeting', String) { 'hello' }
                    }
                }
            '''
            def handler = new File(sources, 'FixtureArtefactHandler.groovy')
            handler.text = artefactHandlerSource('FixtureArtefactHandler')
            def targetDir = new File(tempDir, 'build/classes/groovy/testFixtures')

        when:
            def cu = new CompilationUnit(new CompilerConfiguration(targetDirectory: targetDir))
            cu.addSource(application)
            cu.addSource(handler)
            cu.compile(Phases.CANONICALIZATION)

        then: "the application class's beans property is left as it is, as before"
            cu.AST.getClass('FixtureApplication').getProperty('beans') != null

        and: "the artefact handler is not registered"
            !new File(targetDir, 'META-INF/grails.factories').exists()
    }

    void "a unit test's beans block written in doWithSpring's bean builder syntax fails, showing the beans DSL form"() {
        given: "the definitions of a doWithSpring closure, pasted into a beans block"
            def spec = new File(tempDir, 'src/test/groovy/PastedSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class NamespaceCache {
                    NamespaceCache(String prefix, int ttl) { }
                }
                class PlaceService { }
                class ReportService { }
                class PatientService {
                    def patientPermissionService
                }
                class PastedSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        namespaceCache(NamespaceCache, 'TEST-MONGO-', 3600)
                        placeService(PlaceService)
                        reports(ReportService)
                        patientService(PatientService) {
                            patientPermissionService = ref('patientPermissionService')
                        }
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then: "each definition is reported, rather than the block registering nothing"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.errorCollector.errorCount == 4

        and: "with the beans DSL declaration to write in its place, the type left out where the DSL infers it"
            e.message.contains("bean('namespaceCache') { new NamespaceCache('TEST-MONGO-', 3600) }")
            e.message.contains('Declare it with the beans DSL instead: bean(PlaceService).')
            e.message.contains("bean('reports', ReportService).")
            e.message.contains("bean('patientService', PatientService) { ... }")
            e.message.contains('in place of ref(...)')
            e.message.contains('.autowireByName() fills its properties by name')
    }

    void "a bean builder definition with named properties or escaped string constants renders a safe migration hint"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/NamedAndEscapedSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class Office {
                    String code
                    Office() { }
                    Office(String region) { }
                }
                class Cache {
                    Cache(String path) { }
                }
                class NamedAndEscapedSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        office(Office, code: 'HQ')
                        regionalOffice(Office, 'west', code: 'W1')
                        cache(Cache, 'C:\\\\temp')
                        multiline(Cache, "line1\\nline2")
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then: "named properties keep a factory-body placeholder instead of dropping them, and escaped strings round-trip safely"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.errorCollector.errorCount == 4
            e.message.contains("Declare it with the beans DSL instead: bean('office', Office) { ... }.")
            e.message.contains("Declare it with the beans DSL instead: bean('regionalOffice', Office) { ... }.")
            e.message.contains("bean('cache') { new Cache('C:\\\\temp') }")
            e.message.contains("bean('multiline') { new Cache('line1\\nline2') }")
    }

    void "a bean builder definition with typed numeric constants preserves literal suffixes so constructor overload selection is unchanged"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/NumericConstantsSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class Counter {
                    Counter(int value) { }
                    Counter(long value) { }
                    Counter(float value) { }
                    Counter(double value) { }
                    Counter(BigInteger value) { }
                    Counter(BigDecimal value) { }
                }
                class NumericConstantsSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        intCounter(Counter, 1)
                        longCounter(Counter, 1L)
                        negLongCounter(Counter, -5L)
                        floatCounter(Counter, 1.5F)
                        doubleCounter(Counter, 1.5D)
                        bigIntCounter(Counter, 42G)
                        bigDecCounter(Counter, 1.5)
                        expZeroCounter(Counter, 1e0)
                        boolAndNull(Counter, true, null)
                        byteCounter(Counter, (byte) 1)
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.errorCollector.errorCount == 10
            e.message.contains("bean('intCounter') { new Counter(1) }")
            e.message.contains("bean('longCounter') { new Counter(1L) }")
            e.message.contains("bean('negLongCounter') { new Counter(-5L) }")
            e.message.contains("bean('floatCounter') { new Counter(1.5F) }")
            e.message.contains("bean('doubleCounter') { new Counter(1.5D) }")
            e.message.contains("bean('bigIntCounter') { new Counter(42G) }")
            e.message.contains("bean('bigDecCounter') { new Counter(1.5) }")
            e.message.contains("bean('expZeroCounter', Counter) { ... }")
            e.message.contains("bean('boolAndNull') { new Counter(true, null) }")
            e.message.contains("bean('byteCounter', Counter) { ... }")
    }

    void "a bean builder definition retains qualified, aliased, nested, and array type references so compiling the suggestions keeps the exact bean types"() {
        given:
            def otherDate = new File(tempDir, 'src/test/groovy/otherpkg/Date.groovy')
            otherDate.parentFile.mkdirs()
            otherDate.text = '''
                package otherpkg
                class Date { }
            '''
            def spec = new File(tempDir, 'src/test/groovy/QualifiedTypesSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                import java.sql.Time as SqlTime
                import otherpkg.Date as CustomDate

                class OuterHolder {
                    static class NestedTarget {
                        final String label
                        NestedTarget(String label) { this.label = label }
                    }
                }

                class QualifiedTypesSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        cutoff(java.sql.Date, 1L)
                        customDate(otherpkg.Date)
                        date(otherpkg.Date)
                        scheduled(SqlTime, 2L)
                        aliasedDate(CustomDate)
                        nested(OuterHolder.NestedTarget, 'ok')
                        multilineCutoff(
                            java.sql.
                                Date,
                            3L
                        )
                        names(String[])
                        sqlDates(java.sql.Date[][])
                    }
                }
            '''

        when:
            def failingCu = unitTestCompilation(spec)
            failingCu.addSource(otherDate)
            failingCu.compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.errorCollector.errorCount == 9
            e.message.contains("Declare it with the beans DSL instead: bean('cutoff') { new java.sql.Date(1L) }.")
            e.message.contains("Declare it with the beans DSL instead: bean('customDate', otherpkg.Date).")
            e.message.contains("Declare it with the beans DSL instead: bean(otherpkg.Date).")
            e.message.contains("Declare it with the beans DSL instead: bean('scheduled') { new SqlTime(2L) }.")
            e.message.contains("Declare it with the beans DSL instead: bean('aliasedDate', CustomDate).")
            e.message.contains("Declare it with the beans DSL instead: bean('nested') { new OuterHolder.NestedTarget('ok') }.")
            e.message.contains("Declare it with the beans DSL instead: bean('multilineCutoff') { new java.sql.Date(3L) }.")
            e.message.contains("Declare it with the beans DSL instead: bean('names', String[]) { ... }.")
            e.message.contains("Declare it with the beans DSL instead: bean('sqlDates', java.sql.Date[][]) { ... }.")

        when: "extracting the exact suggested declarations from the compiler errors and compiling them in the same scope"
            List<String> extracted = (e.message =~ /Declare it with the beans DSL instead: ([^\n]+?)\. A bean's closure/)
                    .collect { List<String> groups -> groups[1] }
                    .findAll { String declaration -> !declaration.endsWith('{ ... }') }
            def migrated = new File(tempDir, 'src/test/groovy/MigratedQualifiedTypesSpec.groovy')
            migrated.text = """
                import java.sql.Time as SqlTime
                import otherpkg.Date as CustomDate

                class OuterHolder {
                    static class NestedTarget {
                        final String label
                        NestedTarget(String label) { this.label = label }
                    }
                }

                class MigratedQualifiedTypesSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        ${extracted.join('\n                        ')}
                    }
                }
            """
            def cu = unitTestCompilation(migrated)
            cu.addSource(otherDate)
            cu.compile(Phases.CANONICALIZATION)
            ClassNode config = cu.AST.getClass('MigratedQualifiedTypesSpec$BeansConfiguration')

        then: "every compiled bean method keeps the exact declared type rather than falling back to java.util.Date"
            extracted.size() == 7
            config != null
            config.getMethod('cutoff', [] as Parameter[]).returnType.name == 'java.sql.Date'
            config.getMethod('customDate', [] as Parameter[]).returnType.name == 'otherpkg.Date'
            config.getMethod('date', [] as Parameter[]).returnType.name == 'otherpkg.Date'
            config.getMethod('scheduled', [] as Parameter[]).returnType.name == 'java.sql.Time'
            config.getMethod('aliasedDate', [] as Parameter[]).returnType.name == 'otherpkg.Date'
            config.getMethod('nested', [] as Parameter[]).returnType.name == 'OuterHolder$NestedTarget'
            config.getMethod('multilineCutoff', [] as Parameter[]).returnType.name == 'java.sql.Date'
    }

    void "a bean builder definition with an explicit import of a shadowed name keeps the short type name"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/ExplicitDateImportSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                import java.sql.Date

                class ExplicitDateImportSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        cutoff(Date, 1L)
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.errorCollector.errorCount == 1
            e.message.contains("Declare it with the beans DSL instead: bean('cutoff') { new Date(1L) }.")
    }

    void "a bean builder definition referencing precompiled same-package and JDK nested types preserves enclosing qualifiers"() {
        given: "a nested type compiled beforehand into bytecode so ClassNode.outerClass is null"
            def precompiledDir = new File(tempDir, 'build/classes/groovy/precompiled')
            def precompiledSource = new File(tempDir, 'src/precompiled/groovy/samepkg/PrecompiledOuter.groovy')
            precompiledSource.parentFile.mkdirs()
            precompiledSource.text = '''
                package samepkg
                class PrecompiledOuter {
                    static class Nested {
                        final String label
                        Nested(String label) { this.label = label }
                    }
                    static class AliasedTarget {
                        final String label
                        AliasedTarget(String label) { this.label = label }
                    }
                }
            '''
            def precompileCu = new CompilationUnit(new CompilerConfiguration(targetDirectory: precompiledDir))
            precompileCu.addSource(precompiledSource)
            precompileCu.compile(Phases.OUTPUT)

            def trait = new File(tempDir, 'src/test/groovy/org/grails/testing/GrailsUnitTest.groovy')
            trait.parentFile.mkdirs()
            trait.text = 'package org.grails.testing\ninterface GrailsUnitTest { }\n'
            def spec = new File(tempDir, 'src/test/groovy/samepkg/PrecompiledNestedSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                package samepkg
                import static samepkg.PrecompiledOuter.AliasedTarget as AliasedNested

                class PrecompiledNestedSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        entries(java.util.Map.Entry[])
                        nestedArray(PrecompiledOuter.Nested[])
                        multilineNested(
                            PrecompiledOuter.
                                Nested,
                            'ok'
                        )
                        aliasedNested(AliasedNested, 'hi')
                        aliasedNestedArray(AliasedNested[])
                    }
                }
            '''
            def config = new CompilerConfiguration(targetDirectory: new File(tempDir, 'build/classes/groovy/test'))
            config.classpathList = [precompiledDir.absolutePath]

        when:
            def failingCu = new CompilationUnit(config)
            failingCu.addSource(trait)
            failingCu.addSource(spec)
            failingCu.compile(Phases.CANONICALIZATION)

        then: "precompiled nested types never collapse to an uncompilable bare Nested name"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.errorCollector.errorCount == 5
            e.message.contains("Declare it with the beans DSL instead: bean('entries', Map.Entry[]) { ... }.")
            e.message.contains("Declare it with the beans DSL instead: bean('nestedArray', PrecompiledOuter.Nested[]) { ... }.")
            e.message.contains("Declare it with the beans DSL instead: bean('multilineNested') { new PrecompiledOuter.Nested('ok') }.")
            e.message.contains("Declare it with the beans DSL instead: bean('aliasedNested') { new AliasedNested('hi') }.")
            e.message.contains("Declare it with the beans DSL instead: bean('aliasedNestedArray', AliasedNested[]) { ... }.")

        when: "compiling the exact extracted suggestions against the same precompiled classpath"
            List<String> extracted = (e.message =~ /Declare it with the beans DSL instead: ([^\n]+?)\. A bean's closure/)
                    .collect { List<String> groups -> groups[1] }
                    .findAll { String declaration -> !declaration.endsWith('{ ... }') }
            def migrated = new File(tempDir, 'src/test/groovy/samepkg/MigratedPrecompiledNestedSpec.groovy')
            migrated.text = """
                package samepkg
                import static samepkg.PrecompiledOuter.AliasedTarget as AliasedNested

                class MigratedPrecompiledNestedSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        ${extracted.join('\n                        ')}
                    }
                }
            """
            def migratedCu = new CompilationUnit(config)
            migratedCu.addSource(trait)
            migratedCu.addSource(migrated)
            migratedCu.compile(Phases.CANONICALIZATION)
            ClassNode generated = migratedCu.AST.getClass('samepkg.MigratedPrecompiledNestedSpec$BeansConfiguration')

        then:
            extracted.size() == 2
            generated != null
            generated.getMethod('multilineNested', [] as Parameter[]).returnType.name == 'samepkg.PrecompiledOuter$Nested'
            generated.getMethod('aliasedNested', [] as Parameter[]).returnType.name == 'samepkg.PrecompiledOuter$AliasedTarget'
    }

    void "a bean builder definition detects shadowing classes and interface nested types across other sources in the same compilation unit"() {
        given: "shadowing Date classes and an interface with a nested type compiled in the same CompilationUnit"
            def otherDate = new File(tempDir, 'src/test/groovy/otherpkg/Date.groovy')
            otherDate.parentFile.mkdirs()
            otherDate.text = '''
                package otherpkg
                class Date { }
            '''
            def samePkgDate = new File(tempDir, 'src/test/groovy/samepkg/Date.groovy')
            samePkgDate.parentFile.mkdirs()
            samePkgDate.text = '''
                package samepkg
                class Date { }
            '''
            def nestedIface = new File(tempDir, 'src/test/groovy/samepkg/HasNestedTarget.groovy')
            nestedIface.text = '''
                package samepkg
                interface HasNestedTarget {
                    static class SharedNested { }
                }
            '''
            def starImportSpec = new File(tempDir, 'src/test/groovy/StarShadowSpec.groovy')
            starImportSpec.text = '''
                import otherpkg.*

                class StarShadowSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        dates(java.util.Date[])
                        multilineDate(
                            java.util.
                                Date,
                            1L
                        )
                    }
                }
            '''
            def samePkgSpec = new File(tempDir, 'src/test/groovy/samepkg/SamePkgShadowSpec.groovy')
            samePkgSpec.text = '''
                package samepkg

                class SamePkgShadowSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest, HasNestedTarget {
                    def beans = {
                        dates(java.util.Date[])
                        multilineDate(
                            java.util.
                                Date,
                            1L
                        )
                        inheritedNested(SharedNested[])
                    }
                }
            '''

        when:
            def starCu = unitTestCompilation(starImportSpec)
            starCu.addSource(otherDate)
            starCu.compile(Phases.CANONICALIZATION)

        then: "star-imported sibling source Date prevents shortening java.util.Date"
            MultipleCompilationErrorsException starError = thrown(MultipleCompilationErrorsException)
            starError.errorCollector.errorCount == 2
            starError.message.contains("Declare it with the beans DSL instead: bean('dates', java.util.Date[]) { ... }.")
            starError.message.contains("Declare it with the beans DSL instead: bean('multilineDate') { new java.util.Date(1L) }.")

        when:
            def samePkgCu = unitTestCompilation(samePkgSpec)
            samePkgCu.addSource(samePkgDate)
            samePkgCu.addSource(nestedIface)
            samePkgCu.compile(Phases.CANONICALIZATION)

        then: "same-package sibling source Date prevents shortening java.util.Date, while same-unit interface nested type resolves cleanly"
            MultipleCompilationErrorsException samePkgError = thrown(MultipleCompilationErrorsException)
            samePkgError.errorCollector.errorCount == 3
            samePkgError.message.contains("Declare it with the beans DSL instead: bean('dates', java.util.Date[]) { ... }.")
            samePkgError.message.contains("Declare it with the beans DSL instead: bean('multilineDate') { new java.util.Date(1L) }.")
            samePkgError.message.contains("Declare it with the beans DSL instead: bean('inheritedNested', SharedNested[]) { ... }.")

        when: "a default-package sibling Date source exists in the same compilation unit"
            def defaultPkgDate = new File(tempDir, 'src/test/groovy/Date.groovy')
            defaultPkgDate.text = 'class Date { }\n'
            def defaultPkgSpec = new File(tempDir, 'src/test/groovy/DefaultPkgShadowSpec.groovy')
            defaultPkgSpec.text = '''
                class DefaultPkgShadowSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        dates(java.util.Date[])
                        multilineDate(
                            java.util.
                                Date,
                            1L
                        )
                    }
                }
            '''
            def defaultPkgCu = unitTestCompilation(defaultPkgSpec)
            defaultPkgCu.addSource(defaultPkgDate)
            defaultPkgCu.compile(Phases.CANONICALIZATION)

        then: "default-package sibling Date prevents shortening java.util.Date"
            MultipleCompilationErrorsException defaultPkgError = thrown(MultipleCompilationErrorsException)
            defaultPkgError.errorCollector.errorCount == 2
            defaultPkgError.message.contains("Declare it with the beans DSL instead: bean('dates', java.util.Date[]) { ... }.")
            defaultPkgError.message.contains("Declare it with the beans DSL instead: bean('multilineDate') { new java.util.Date(1L) }.")
    }

    void "a bean builder definition with no type is recognised by the ref(...) in its body"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/RefOnlySpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class RefOnlySpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        abstractService {
                            dataSource = ref('dataSource')
                        }
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('abstractService(...) is a bean builder definition')
            e.message.contains("bean('abstractService', <type>) { ... }")
    }

    void "a bean builder definition among beans DSL declarations in a unit test is reported as one"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/HalfConvertedSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class HalfConvertedSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        bean('greeting', String) { 'hello' }
                        farewell(String)
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then: "the message names the conversion, not only that the statement is not a declaration"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('farewell(...) is a bean builder definition')
            e.message.contains("bean('farewell', String)")
    }

    void "a unit test's stray statement that is not a bean builder definition is reported as a stray"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/StraySpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class StraySpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        bean('greeting', String) { 'hello' }
                        println 'not a declaration'
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('not a bean(...), field(...), method(...) or group(...) declaration')
            !e.message.contains('bean builder definition')
    }

    void "a unit test's unrelated beans closure that calls methods is left alone (#body)"() {
        given: "calls that are not shaped like a bean builder definition, or that target an existing method"
            def spec = new File(tempDir, 'src/test/groovy/UnrelatedCallsSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = """
                abstract class BaseHelperSpec extends spock.lang.Specification {
                    Object inheritedLookup(Class<?> type) { null }
                    Closure inheritedClosureLookup = { Class type -> type.name }
                    def inheritedDefClosureLookup = { Class type -> type.name }
                    Object inheritedObjectClosureLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    def inheritedSharedDefClosureLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    private def inheritedPrivateSharedDefClosureLookup = { Class type -> type.name }
                }

                class UnrelatedCallsSpec extends BaseHelperSpec implements org.grails.testing.GrailsUnitTest {
                    Closure closureLookup = { Class type -> type.name }
                    Closure<String> typedClosureLookup = { Class type -> type.name }
                    def defClosureLookup = { Class type -> type.name }
                    Object objectClosureLookup = { Class type -> type.name }
                    private def privateDefClosureLookup = { Class type -> type.name }
                    private Object privateObjectClosureLookup = { Class type -> type.name }
                    final def finalDefClosureLookup = { Class type -> type.name }
                    private final def privateFinalDefClosureLookup = { Class type -> type.name }
                    private final def aLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    Closure sharedClosureLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    def sharedDefClosureLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    Object sharedObjectClosureLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    private def privateSharedDefClosureLookup = { Class type -> type.name }
                    @spock.lang.Shared
                    private def aSharedLookup = { Class type -> type.name }
                    private Closure privateClosureLookup = { Class type -> type.name }
                    static def staticDefClosureLookup = { Class type -> type.name }
                    static Object staticObjectClosureLookup = { Class type -> type.name }
                    def methodPointerLookup = this.&lookup
                    static def staticMethodPointerLookup = String.&valueOf
                    def methodReferenceLookup = String::valueOf
                    def beans = { ${body} }
                    void register(Object... values) { }
                    void configure(Closure body) { }
                    Object lookup(Class<?> type) { null }
                    Object lookupWithDefault(Class<?> type, String label = 'default') { null }
                    Closure getGetterClosureLookup() { { Class type -> type.name } }
                    Closure getaGetterLookup() { { Class type -> type.name } }
                }
            """

        when:
            def cu = unitTestCompilation(spec)
            cu.compile(Phases.CANONICALIZATION)

        then: "nothing is reported or generated"
            noExceptionThrown()
            cu.AST.getClass('UnrelatedCallsSpec$BeansConfiguration') == null

        where:
            body << [
                    "register('greeting', 3600)",
                    "register(String)",
                    "configure { 'no reference to another bean' }",
                    "lookup(String)",
                    "lookupWithDefault(String)",
                    "inheritedLookup(String)",
                    "closureLookup(String)",
                    "typedClosureLookup(String)",
                    "defClosureLookup(String)",
                    "objectClosureLookup(String)",
                    "privateDefClosureLookup(String)",
                    "privateObjectClosureLookup(String)",
                    "finalDefClosureLookup(String)",
                    "privateFinalDefClosureLookup(String)",
                    "aLookup(String)",
                    "sharedClosureLookup(String)",
                    "sharedDefClosureLookup(String)",
                    "sharedObjectClosureLookup(String)",
                    "privateSharedDefClosureLookup(String)",
                    "aSharedLookup(String)",
                    "privateClosureLookup(String)",
                    "staticDefClosureLookup(String)",
                    "staticObjectClosureLookup(String)",
                    "methodPointerLookup(String)",
                    "staticMethodPointerLookup(String)",
                    "methodReferenceLookup(String)",
                    "inheritedClosureLookup(String)",
                    "inheritedDefClosureLookup(String)",
                    "inheritedObjectClosureLookup(String)",
                    "inheritedSharedDefClosureLookup(String)",
                    "inheritedPrivateSharedDefClosureLookup(String)",
                    "getterClosureLookup(String)",
                    "aGetterLookup(String)",
                    "Mock(Runnable)",
                    "use(String) { 'category block' }",
                    "asType(String)",
                    "String.valueOf(3600)",
                    "println 'not the DSL'"
            ]
    }

    void "a non-Closure field or property does not suppress a bean builder migration error (#fieldDecl)"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/NonClosureFieldSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = """
                class NonClosureFieldSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    ${fieldDecl}
                    def beans = {
                        greeting(String)
                    }
                }
            """

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('greeting(...) is a bean builder definition')

        where:
            fieldDecl << [
                    "String greeting = 'hello'",
                    "Object greeting = 'hello'",
                    "def greeting = 'hello'",
                    "final def greeting = 'hello'",
                    "@spock.lang.Shared def greeting = 'hello'",
                    "java.util.function.Supplier<String> greeting = { 'hello' }",
                    "static java.util.function.Supplier<String> greeting = { 'hello' }"
            ]
    }

    void "a subclass non-Closure member shadowing an inherited Closure does not suppress a bean builder migration error (#subDecl)"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/ShadowedClosureSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = """
                abstract class BaseClosureSpec extends spock.lang.Specification {
                    ${baseDecl}
                }
                class ShadowedClosureSpec extends BaseClosureSpec implements org.grails.testing.GrailsUnitTest {
                    ${subDecl}
                    def beans = {
                        greeting(String)
                    }
                }
            """

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('greeting(...) is a bean builder definition')

        where:
            baseDecl                                                            | subDecl
            'Object greeting = { Class type -> type.name }'                     | "String greeting = 'hello'"
            'def greeting = { Class type -> type.name }'                        | "def greeting = 'hello'"
            'def greeting = { Class type -> type.name }'                        | "@spock.lang.Shared def greeting = 'hello'"
            'protected Closure greeting = { Class type -> type.name }'          | "private String greeting = 'hello'"
            'private def greeting = { Class type -> type.name }'                | ''
            'private final def greeting = { Class type -> type.name }'          | ''
            'Object greeting = { Class type -> type.name }'                     | "String getGreeting() { 'hello' }"
    }

    void "an incompatible Groovy extension method does not suppress a bean builder migration error (#callText)"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/IncompatibleExtensionMethodSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = """
                class IncompatibleExtensionMethodSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        ${callText}
                    }
                }
            """

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains("${expectedName}(...) is a bean builder definition")

        where:
            callText                                     | expectedName
            'sleep(String)'                              | 'sleep'
            'with(String)'                               | 'with'
            'each(String)'                               | 'each'
            'hasProperty(String)'                        | 'hasProperty'
            'respondsTo(String)'                         | 'respondsTo'
            "sleep('invalid') { dependency = ref('a') }" | 'sleep'
            "sleep(null) { dependency = ref('a') }"      | 'sleep'
    }

    void "custom Groovy extension method compatibility checks SAM interfaces, String params, spreads, and LinkedHashMap literals"() {
        given: "an extension module defining SAM, non-SAM, String, and LinkedHashMap extension methods on Object"
            File extDir = new File(tempDir, 'ext-classes')
            extDir.mkdirs()
            CompilerConfiguration extConfig = new CompilerConfiguration()
            extConfig.targetDirectory = extDir
            CompilationUnit extUnit = new CompilationUnit(extConfig)
            extUnit.addSource('CustomTestExtensions.groovy', '''
                package testing.ext
                class CustomTestExtensions {
                    static void extSam(Object self, Class<?> type, Runnable action) { }
                    static void extNonSam(Object self, Class<?> type, List<?> items) { }
                    static void extText(Object self, String value) { }
                    static void extLinkedMap(Object self, LinkedHashMap<?, ?> options, Class<?> type) { }
                    static void extVarargs(Object self, Class<?> type, String... names) { }
                }
            ''')
            extUnit.compile()
            File descriptor = new File(extDir, 'META-INF/groovy/org.codehaus.groovy.runtime.ExtensionModule')
            descriptor.parentFile.mkdirs()
            descriptor.text = '''moduleName=custom-test-extensions
moduleVersion=1.0
extensionClasses=testing.ext.CustomTestExtensions
'''
            GroovyClassLoader extLoader = new GroovyClassLoader(getClass().classLoader)
            extLoader.addURL(extDir.toURI().toURL())

        when: "an unrelated beans closure calls SAM, valid spread, and LinkedHashMap extension methods"
            File allowedSpec = new File(tempDir, 'src/test/groovy/AllowedExtensionSpec.groovy')
            allowedSpec.parentFile.mkdirs()
            allowedSpec.text = '''
                class AllowedExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    List args = []
                    def beans = {
                        extSam(String) { dependency = ref('other') }
                        extSam(*args) { dependency = ref('other') }
                        extLinkedMap(a: 1, String)
                        extVarargs(String)
                        extVarargs(String, 'one')
                        extVarargs(String, 'one', 'two')
                    }
                }
            '''
            CompilationUnit allowedUnit = unitTestCompilation(allowedSpec, extLoader)
            allowedUnit.compile(Phases.CANONICALIZATION)

        then: "all calls are recognized as valid extension methods"
            noExceptionThrown()
            allowedUnit.AST.getClass('AllowedExtensionSpec$BeansConfiguration') == null

        when: "a beans closure passes a class literal to an extension method expecting String"
            File textSpec = new File(tempDir, 'src/test/groovy/RejectedTextExtensionSpec.groovy')
            textSpec.text = '''
                class RejectedTextExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extText(String)
                    }
                }
            '''
            CompilationUnit textUnit = unitTestCompilation(textSpec, extLoader)
            textUnit.compile(Phases.CANONICALIZATION)

        then: "String parameter does not accept a class literal under method-dispatch rules"
            MultipleCompilationErrorsException textErr = thrown(MultipleCompilationErrorsException)
            textErr.message.contains('extText(...) is a bean builder definition')

        when: "a beans closure passes a closure to an extension method whose parameter is a non-functional interface"
            File rejectedSpec = new File(tempDir, 'src/test/groovy/RejectedNonSamExtensionSpec.groovy')
            rejectedSpec.text = '''
                class RejectedNonSamExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extNonSam(String) { dependency = ref('other') }
                    }
                }
            '''
            CompilationUnit rejectedUnit = unitTestCompilation(rejectedSpec, extLoader)
            rejectedUnit.compile(Phases.CANONICALIZATION)

        then: "the non-SAM extension method does not suppress the bean builder diagnostic"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('extNonSam(...) is a bean builder definition')

        when: "a beans closure has a spread followed by an incompatible trailing closure"
            File spreadSpec = new File(tempDir, 'src/test/groovy/RejectedSpreadNonSamExtensionSpec.groovy')
            spreadSpec.text = '''
                class RejectedSpreadNonSamExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    List items = []
                    def beans = {
                        extNonSam(String, *items) { dependency = ref('other') }
                    }
                }
            '''
            CompilationUnit spreadUnit = unitTestCompilation(spreadSpec, extLoader)
            spreadUnit.compile(Phases.CANONICALIZATION)

        then: "the trailing closure is still validated against possible parameter positions"
            MultipleCompilationErrorsException spreadErr = thrown(MultipleCompilationErrorsException)
            spreadErr.message.contains('extNonSam(...) is a bean builder definition')

        when: "a beans closure expands a statically known list-literal spread to incompatible arguments"
            File literalSpreadSpec = new File(tempDir, 'src/test/groovy/RejectedLiteralSpreadExtensionSpec.groovy')
            literalSpreadSpec.text = '''
                class RejectedLiteralSpreadExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extSam(String, *[123]) { dependency = ref('other') }
                    }
                }
            '''
            CompilationUnit literalSpreadUnit = unitTestCompilation(literalSpreadSpec, extLoader)
            literalSpreadUnit.compile(Phases.CANONICALIZATION)

        then: "the expanded list-literal spread fails arity/type matching and does not suppress the diagnostic"
            MultipleCompilationErrorsException literalSpreadErr = thrown(MultipleCompilationErrorsException)
            literalSpreadErr.message.contains('extSam(...) is a bean builder definition')

        when: "a beans closure passes an incompatible varargs element after a fixed Class parameter"
            File badVarargsSpec = new File(tempDir, 'src/test/groovy/RejectedVarargsExtensionSpec.groovy')
            badVarargsSpec.text = '''
                class RejectedVarargsExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extVarargs(String, 123)
                    }
                }
            '''
            CompilationUnit badVarargsUnit = unitTestCompilation(badVarargsSpec, extLoader)
            badVarargsUnit.compile(Phases.CANONICALIZATION)

        then: "the incompatible varargs argument does not suppress the bean builder diagnostic"
            MultipleCompilationErrorsException badVarargsErr = thrown(MultipleCompilationErrorsException)
            badVarargsErr.message.contains('extVarargs(...) is a bean builder definition')

        when: "a beans closure passes incompatible CastExpression arguments in fixed and varargs positions"
            File castFixedSpec = new File(tempDir, 'src/test/groovy/RejectedCastFixedExtensionSpec.groovy')
            castFixedSpec.text = '''
                class RejectedCastFixedExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extSam((Integer) 1, { dependency = ref('other') })
                    }
                }
            '''
            CompilationUnit castFixedUnit = unitTestCompilation(castFixedSpec, extLoader)
            castFixedUnit.compile(Phases.CANONICALIZATION)

        then: "the incompatible cast in a fixed position does not suppress the bean builder diagnostic"
            MultipleCompilationErrorsException castFixedErr = thrown(MultipleCompilationErrorsException)
            castFixedErr.message.contains('extSam(...) is a bean builder definition')

        when: "a beans closure passes an incompatible CastExpression in a varargs position"
            File castVarargsSpec = new File(tempDir, 'src/test/groovy/RejectedCastVarargsExtensionSpec.groovy')
            castVarargsSpec.text = '''
                class RejectedCastVarargsExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extVarargs(String, (Integer) 123)
                    }
                }
            '''
            CompilationUnit castVarargsUnit = unitTestCompilation(castVarargsSpec, extLoader)
            castVarargsUnit.compile(Phases.CANONICALIZATION)

        then: "the incompatible cast in a varargs position does not suppress the bean builder diagnostic"
            MultipleCompilationErrorsException castVarargsErr = thrown(MultipleCompilationErrorsException)
            castVarargsErr.message.contains('extVarargs(...) is a bean builder definition')

        when: "a beans closure passes an incompatible ArrayExpression in a fixed position"
            File arrayFixedSpec = new File(tempDir, 'src/test/groovy/RejectedArrayFixedExtensionSpec.groovy')
            arrayFixedSpec.text = '''
                class RejectedArrayFixedExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extSam(String, new int[1])
                    }
                }
            '''
            CompilationUnit arrayFixedUnit = unitTestCompilation(arrayFixedSpec, extLoader)
            arrayFixedUnit.compile(Phases.CANONICALIZATION)

        then: "the incompatible array in a fixed position does not suppress the bean builder diagnostic"
            MultipleCompilationErrorsException arrayFixedErr = thrown(MultipleCompilationErrorsException)
            arrayFixedErr.message.contains('extSam(...) is a bean builder definition')

        when: "a beans closure passes an incompatible ArrayExpression in a varargs position"
            File arrayVarargsSpec = new File(tempDir, 'src/test/groovy/RejectedArrayVarargsExtensionSpec.groovy')
            arrayVarargsSpec.text = '''
                class RejectedArrayVarargsExtensionSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        extVarargs(String, new int[1])
                    }
                }
            '''
            CompilationUnit arrayVarargsUnit = unitTestCompilation(arrayVarargsSpec, extLoader)
            arrayVarargsUnit.compile(Phases.CANONICALIZATION)

        then: "the incompatible array in a varargs position does not suppress the bean builder diagnostic"
            MultipleCompilationErrorsException arrayVarargsErr = thrown(MultipleCompilationErrorsException)
            arrayVarargsErr.message.contains('extVarargs(...) is a bean builder definition')

        cleanup:
            StaticTypeCheckingSupport.clearExtensionMethodCache(extLoader)
            extLoader?.close()
    }

    void "an incompatible same-name method on the spec does not suppress a bean builder migration error (#methodDecl)"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/SameNameIncompatibleAritySpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = """
                class SameNameIncompatibleAritySpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    ${methodDecl}
                    def beans = {
                        greeting(String)
                    }
                }
            """

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('greeting(...) is a bean builder definition')
            e.message.contains("bean('greeting', String)")

        where:
            methodDecl << [
                    'void greeting() { }',
                    'void greeting(Class<?> type, String label) { }'
            ]
    }

    void "a quoted bean builder name with special characters is escaped cleanly in the migration suggestion"() {
        given:
            def spec = new File(tempDir, 'src/test/groovy/QuotedBeanNameSpec.groovy')
            spec.parentFile.mkdirs()
            spec.text = '''
                class QuotedBeanNameSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                    def beans = {
                        "customer's"(String)
                        "owner's"(String, 'arg')
                    }
                }
            '''

        when:
            unitTestCompilation(spec).compile(Phases.CANONICALIZATION)

        then:
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains("bean('customer\\'s', String)")
            e.message.contains("bean('owner\\'s') { new String('arg') }")
    }

    void "an application class's beans closure in bean builder syntax is still left alone"() {
        given: "a beans property on an application class that predates the beans DSL"
            def sourceFile = new File(tempDir, 'grails-app/init/Application.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        class Application extends grails.boot.config.GrailsAutoConfiguration {
                            def beans = {
                                greeting(String)
                            }
                        }
                    ''',
                    targetDir
            )

        then: "it may be handed to a bean builder of its own, so it is not claimed or reported"
            noExceptionThrown()
            classNode.getProperty('beans') != null
    }

    /** A compilation of a test source alongside a stand-in for the testing support's trait. */
    private CompilationUnit unitTestCompilation(File spec, GroovyClassLoader loader = null) {
        def trait = new File(tempDir, 'src/test/groovy/org/grails/testing/GrailsUnitTest.groovy')
        trait.parentFile.mkdirs()
        trait.text = 'package org.grails.testing\ninterface GrailsUnitTest { }\n'
        def cu = new CompilationUnit(
                new CompilerConfiguration(targetDirectory: new File(tempDir, 'build/classes/groovy/test')),
                null,
                loader
        )
        cu.addSource(trait)
        cu.addSource(spec)
        cu
    }

    void "a generated class missing from a hand-authored imports file is reported"() {
        given: "a hand-authored file listing something else, and a descriptor whose sibling is not in it"
            def targetDir = new File(tempDir, 'build/classes/groovy/main')
            def handAuthored = new File(tempDir,
                    'src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
            handAuthored.parentFile.mkdirs()
            handAuthored.text = 'com.elsewhere.FromAnotherJar\n'

        when: "it compiles"
            def warnings = compileCollectingWarnings(
                    new File(tempDir, 'WarnOnceGrailsPlugin.groovy'),
                    '''
                        @org.springframework.boot.autoconfigure.AutoConfiguration
                        class WarnOnceGrailsPlugin extends grails.plugins.Plugin {
                            def version = '1.0'
                            def beans = {
                                bean('greeting', String) { 'hello' }
                            }
                        }
                    ''',
                    targetDir
            )

        then: "the entry that has to be added by hand is named"
            warnings.any { it.contains('WarnOnceAutoConfiguration') && it.contains('AutoConfiguration.imports') }

        and: "and the module's own file is left as the only one"
            !new File(targetDir,
                    'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').exists()
    }

    void "the implicit beans convention claims an application class's DSL-shaped beans closure"() {
        given: "an application class where a generated project puts it, carrying no @GrailsBeans"
            def sourceFile = new File(tempDir, 'grails-app/init/Application.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        class Application extends grails.boot.config.GrailsAutoConfiguration {
                            def beans = {
                                bean('greeting', String) { 'hello' }
                            }
                        }
                    ''',
                    targetDir
            )

        then: "the property is consumed, so an application declares beans without annotating anything"
            classNode.getProperty('beans') == null
    }

    void "a stray statement among real declarations fails an application class rather than silently registering nothing"() {
        given: "an application whose beans block has one statement that is not a declaration - a typo, here"
            def sourceFile = new File(tempDir, 'grails-app/init/Application.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            compileToFile(
                    sourceFile,
                    """
                        class Application extends grails.boot.config.GrailsAutoConfiguration {
                            def beans = {
                                bean('greeting', String) { 'hello' }
                                bea('typo', String) { 'oops' }
                                bean('farewell', String) { 'bye' }
                            }
                        }
                    """,
                    targetDir
            )

        then: "the build fails, naming what to do, instead of dropping all three declarations"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('not a bean(...), field(...), method(...) or group(...) declaration')
            e.message.contains('must be one of those four')
    }

    void "an if wrapped around beans is reported, since the beans inside it would register nothing"() {
        given: "the shape a conditional-registration attempt takes"
            def sourceFile = new File(tempDir, 'grails-app/init/Application.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            compileToFile(
                    sourceFile,
                    """
                        class Application extends grails.boot.config.GrailsAutoConfiguration {
                            def beans = {
                                bean('greeting', String) { 'hello' }
                                if (System.getProperty('dev')) {
                                    bean('devOnly', String) { 'dev' }
                                }
                            }
                        }
                    """,
                    targetDir
            )

        then: "it points at the qualifier that does express a condition"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('ConditionalOnProperty')
    }

    void "a plugin descriptor with a stray statement fails the same way an application class does"() {
        given: "a descriptor is compiled by the plugin author, but its missing beans are felt downstream"
            def sourceFile = new File(tempDir, 'StrayBeansGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            compileToFile(
                    sourceFile,
                    """
                        class StrayBeansGrailsPlugin {
                            def version = '1.0'
                            def beans = {
                                bean('greeting', String) { 'hello' }
                                println 'not a declaration'
                            }
                        }
                    """,
                    targetDir
            )

        then: "no leniency for being a descriptor - the severity must not depend on the class name"
            MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
            e.message.contains('not a bean(...), field(...), method(...) or group(...) declaration')

        and: "and the message names the way out for a beans property that genuinely is not the DSL"
            e.message.contains('rename it')
    }

    void "a beans closure with no declarations at all stays silent, being an unrelated property"() {
        given: "the case the all-or-nothing claim exists to protect"
            def sourceFile = new File(tempDir, 'grails-app/init/Application.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    """
                        class Application extends grails.boot.config.GrailsAutoConfiguration {
                            def beans = {
                                println 'not the DSL'
                                System.currentTimeMillis()
                            }
                        }
                    """,
                    targetDir
            )

        then: "no diagnostic - nothing here claims to be a declaration"
            noExceptionThrown()
            classNode.getProperty('beans') != null
    }

    void "the global transform fails when a plugin descriptor class has no version"() {
        given: "a plugin descriptor class without a declared or compiler-provided version"
            def sourceFile = new File(tempDir, 'UnversionedGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            compileToFile(sourceFile, 'class UnversionedGrailsPlugin {}', targetDir)

        then: "the compilation fails with a clear message and no xml file is generated"
            def exception = thrown(MultipleCompilationErrorsException)
            exception.message.contains('does not define a plugin version')
            !new File(targetDir, 'META-INF/grails-plugin.xml').exists()
    }

    void "the global transform annotates a plain Grails resource class with @GrailsPlugin metadata"() {
        given: "a class under grails-app that isn't matched by any registered ArtefactHandler"
            def sourceFile = new File(tempDir, 'grails-app/services/FooWidget.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when: "the source is compiled, exercising the registered global transform"
            def classNode = compileToFile(
                    sourceFile,
                    'class FooWidget {}',
                    targetDir,
                    [projectName: 'foowidget', projectVersion: '2.0']
            )

        then: "the class is stamped with the project's @GrailsPlugin metadata"
            def annotations = classNode.getAnnotations(ClassHelper.make(GrailsPlugin))
            annotations.size() == 1
            with(annotations.first()) {
                getMember('name').text == GrailsNameUtils.getPropertyNameForLowerCaseHyphenSeparatedName('foowidget')
                getMember('version').text == '2.0'
            }
    }

    void "the global transform processes a Grails service as an artefact"() {
        given: "a service source under grails-app"
            def sourceFile = new File(tempDir, 'grails-app/services/FooService.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    'class FooService {}',
                    targetDir
            )

        then:
            with(classNode.getAnnotations(ClassHelper.make(Artefact))) {
                size() == 1
                first().getMember('value').text == 'Service'
            }
    }

    void "the global transform registers a concrete artefact handler in grails.factories"() {
        given: "an artefact handler source"
            def sourceFile = new File(tempDir, 'src/main/groovy/TestHandler.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            compileToFile(
                    sourceFile,
                    '''
                        class TestHandler extends grails.core.ArtefactHandlerAdapter {
                            TestHandler() {
                                super('Test', null, null, 'Handler')
                            }
                        }
                    ''',
                    targetDir
            )

        then:
            def factories = new File(targetDir, 'META-INF/grails.factories')
            factories.exists()
            factories.text.contains('TestHandler')
    }

    void "an artefact handler compiled again as a plain class leaves grails.factories"() {
        given: "two artefact handlers compiled into the same output"
            def sourceFile = new File(tempDir, 'src/main/groovy/TestHandler.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')
            compileToFile(sourceFile, artefactHandlerSource('TestHandler'), targetDir)
            compileToFile(new File(tempDir, 'src/main/groovy/OtherHandler.groovy'), artefactHandlerSource('OtherHandler'), targetDir)

        when: "incremental compilation recompiles only the edited one, which is no longer a handler"
            compileToFile(sourceFile, 'class TestHandler {}', targetDir)

        then:
            factoriesIn(targetDir).getProperty('grails.core.ArtefactHandler') == 'OtherHandler'
    }

    void "a class that changes which factory type it implements is registered under the new one only"() {
        given: "a trait injector"
            def sourceFile = new File(tempDir, 'src/main/groovy/SwitchingType.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')
            compileToFile(sourceFile, '''
                class SwitchingType implements grails.compiler.traits.TraitInjector {
                    Class getTrait() { null }
                    String[] getArtefactTypes() { [] as String[] }
                }
            ''', targetDir)

        when: "it is compiled again as an artefact handler"
            compileToFile(sourceFile, artefactHandlerSource('SwitchingType'), targetDir)

        then:
            def factories = factoriesIn(targetDir)
            factories.getProperty('grails.core.ArtefactHandler') == 'SwitchingType'
            factories.getProperty('grails.compiler.traits.TraitInjector') == null
    }

    void "a class that is both an artefact handler and a trait injector is registered under both types"() {
        given:
            def sourceFile = new File(tempDir, 'src/main/groovy/BothTypes.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            compileToFile(sourceFile, '''
                class BothTypes extends grails.core.ArtefactHandlerAdapter implements grails.compiler.traits.TraitInjector {
                    BothTypes() {
                        super('BothTypes', null, null, 'Handler')
                    }
                    Class getTrait() { null }
                    String[] getArtefactTypes() { [] as String[] }
                }
            ''', targetDir)

        then: "every type is checked, not only until one registers the class"
            def factories = factoriesIn(targetDir)
            factories.getProperty('grails.core.ArtefactHandler') == 'BothTypes'
            factories.getProperty('grails.compiler.traits.TraitInjector') == 'BothTypes'
    }

    void "the global transform skips classes whose source falls outside the Grails resource patterns"() {
        given: "a plain source under src/main/groovy, which is project source but not a Grails resource"
            def sourceFile = new File(tempDir, 'src/main/groovy/PlainClass.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when: "the source is compiled, exercising the registered global transform"
            def classNode = compileToFile(
                    sourceFile,
                    'class PlainClass {}',
                    targetDir,
                    [projectName: 'plain', projectVersion: '1.0']
            )

        then: "no @GrailsPlugin metadata is stamped on the class"
            classNode.getAnnotations(ClassHelper.make(GrailsPlugin)).empty
    }

    void "plugin xml excludes are honoured and metadata refreshed when updating an existing file"() {
        given: "an existing plugin.xml with a resource that the plugin now wants excluded"
            def pluginXml = File.createTempFile('plugin-xml-excludes', 'test.xml', tempDir)
            def classNode = null
            def cu = new CompilationUnit(new GroovyClassLoader())
            cu.addSource('BazGrailsPlugin', '''
                class BazGrailsPlugin {
                    def pluginExcludes = ['Excluded*']
                    def grailsVersion = '3.0 > *'
                }
            ''')
            cu.addPhaseOperation({ SourceUnit source, GeneratorContext context, ClassNode cn ->
                if (cn.name.endsWith('GrailsPlugin')) {
                    classNode = cn
                }
            } as CompilationUnit.IPrimaryClassNodeOperation, Phases.CONVERSION)
            cu.compile(Phases.CONVERSION)
            pluginXml.text = '''
                <plugin name="baz" version="1.0" grailsVersion="1.0 > *">
                    <type>BazGrailsPlugin</type>
                    <resources>
                        <resource>ExcludedThing</resource>
                        <resource>ExistingThing</resource>
                    </resources>
                </plugin>
            '''

        when: "the transformation updates the plugin.xml"
            transformation.generatePluginXml(
                    classNode,
                    '2.0',
                    ['ExcludedThing', 'NewThing'] as Set,
                    pluginXml
            )

        then: "the file exists"
            pluginXml.exists()

        when: "the xml is parsed"
            def xml = new XmlSlurper().parse(pluginXml)

        then: "the excluded resource was removed, the kept resource was added, and metadata was refreshed"
            xml.@version.text() == '2.0'
            xml.@grailsVersion.text() == '3.0 > *'
            xml.resources.resource*.text() == ['ExistingThing', 'NewThing']
    }

    void "plugin xml excludes are applied when writing a new descriptor"() {
        given:
            def pluginXml = new File(tempDir, 'plugin-xml-write-excludes.xml')
            def classNode = compilePlugin('''
                class WrittenExcludesGrailsPlugin {
                    def pluginExcludes = ['Excluded*']
                    def grailsVersion = '4.0 > *'
                }
            ''')

        when:
            transformation.generatePluginXml(
                    classNode,
                    '1.0',
                    ['ExcludedThing', 'KeptThing'] as Set,
                    pluginXml
            )

        then:
            new XmlSlurper().parse(pluginXml).resources.resource*.text() == ['KeptThing']
    }

    void "excludes recorded by the descriptor still apply to a later source unit"() {
        given: "an existing descriptor listing a resource the plugin excludes"
            def pluginXml = new File(tempDir, 'carry-over-plugin.xml')
            def seed = '''
                <plugin name="carryOver" version="1.0" grailsVersion="1.0 > *">
                    <type>CarryOverGrailsPlugin</type>
                    <resources>
                        <resource>ExcludedThing</resource>
                        <resource>KeptThing</resource>
                    </resources>
                </plugin>
            '''
            pluginXml.text = seed
            def classNode = compilePlugin('''
                class CarryOverGrailsPlugin {
                    def pluginExcludes = ['Excluded*']
                }
            ''')

        when: "source unit 1 is the plugin descriptor"
        transformation.generatePluginXml(classNode, '1.0', ['KeptThing'] as Set, pluginXml)

        then: "the excludes are honoured and the kept resource is recorded"
        new XmlSlurper().parse(pluginXml).resources.resource*.text() == ['KeptThing']

        when: "source unit 2 is an ordinary artefact source"
        pluginXml.text = seed
        transformation.generatePluginXml(null, null, ['AnotherThing'] as Set, pluginXml)

        then: "the excludes recorded in source unit 1 are still honoured"
        new XmlSlurper().parse(pluginXml).resources.resource*.text() == ['KeptThing', 'AnotherThing']
    }

    void "plugin xml resources are updated when an existing descriptor has no plugin class"() {
        given:
            def pluginXml = new File(tempDir, 'existing-plugin.xml')
            pluginXml.text = '''
                <plugin>
                    <resources>
                        <resource>ExistingThing</resource>
                    </resources>
                </plugin>
            '''

        when:
            transformation.generatePluginXml(
                    null,
                    null,
                    ['NewThing'] as Set,
                    pluginXml
            )

        then:
            new XmlSlurper().parse(pluginXml).resources.resource*.text() == ['ExistingThing', 'NewThing']
    }

    void "plugin xml metadata and excludes are updated when no new artefacts are discovered"() {
        given:
            def pluginXml = new File(tempDir, 'metadata-only-plugin.xml')
            pluginXml.text = '''
                <plugin name="oldName" version="1.0" grailsVersion="1.0 > *">
                    <type>OldGrailsPlugin</type>
                    <resources>
                        <resource>ExcludedThing</resource>
                        <resource>KeptThing</resource>
                    </resources>
                </plugin>
            '''
            def classNode = compilePlugin('''
                class UpdatedGrailsPlugin {
                    def grailsVersion = '3.0 > *'
                    def pluginExcludes = ['Excluded*']
                }
            ''')

        when:
            transformation.updatePluginXml(classNode, '2.0', pluginXml, [])

        then:
            def xml = new XmlSlurper().parse(pluginXml)
            xml.@name.text() == 'updated'
            xml.@version.text() == '2.0'
            xml.@grailsVersion.text() == '3.0 > *'
            xml.type.text() == 'UpdatedGrailsPlugin'
            xml.resources.resource*.text() == ['KeptThing']
    }

    void "incremental plugin xml updates preserve list values, map attributes, and multi-line formatting"() {
        given: 'a plugin descriptor with list, multi-key map, empty, and whitespace-only properties'
            def pluginXml = new File(tempDir, 'incremental-plugin.xml')
            def classNode = compilePlugin('''
                class CommonGrailsPlugin {
                    def grailsVersion = '8.0.0 > *'
                    def loadAfter = ['services', 'dataSource', 'hibernate']
                    def watchedResources = ['file:./grails-app/services/**/*Service.groovy', 'file:./grails-app/domain/**/*.groovy']
                    def dependsOn = [zeta: '1.0', alpha: '2.0']
                    def authorEmail = ''
                    def author = '   '
                }
            ''')

        when: 'the descriptor is generated on a clean compile'
            transformation.generatePluginXml(classNode, '1.0', ['com.example.Book'] as Set, pluginXml)
            String initialXml = pluginXml.text

        then: 'initial output is multi-line and preserves list syntax and attribute declaration order'
            initialXml.readLines().size() > 1
            initialXml.contains("<dependsOn zeta='1.0' alpha='2.0' />")
            initialXml.contains('<authorEmail />')
            initialXml.contains('<author>   </author>')
            def initialParsed = new XmlSlurper().parse(pluginXml)
            initialParsed.loadAfter.text() == '[services, dataSource, hibernate]'
            initialParsed.watchedResources.text() == '[file:./grails-app/services/**/*Service.groovy, file:./grails-app/domain/**/*.groovy]'
            initialParsed.dependsOn.@zeta.text() == '1.0'
            initialParsed.dependsOn.@alpha.text() == '2.0'

        when: 'the plugin descriptor is updated incrementally with the same class node'
            transformation.generatePluginXml(classNode, '1.0', ['com.example.Book'] as Set, pluginXml)

        then: 'output matches the clean compile byte-for-byte with list values intact'
            pluginXml.text == initialXml

        when: 'an incremental compile updates only an existing artefact resource without recompiling the plugin class'
            transformation.generatePluginXml(null, null, ['com.example.Book'] as Set, pluginXml)

        then: 'output still matches the clean compile byte-for-byte'
            pluginXml.text == initialXml

        when: 'an incremental compile adds two new artefact resources in one call without recompiling the plugin class'
            transformation.generatePluginXml(null, null, ['com.example.Author', 'com.example.Publisher'] as LinkedHashSet, pluginXml)
            def cleanWithThree = new File(tempDir, 'clean-three-plugin.xml')
            transformation.generatePluginXml(
                    classNode,
                    '1.0',
                    ['com.example.Book', 'com.example.Author', 'com.example.Publisher'] as LinkedHashSet,
                    cleanWithThree
            )

        then: 'multi-line formatting, attribute declaration order, whitespace, empty tags, and both new resources match a clean compile byte-for-byte'
            pluginXml.text == cleanWithThree.text
            def updatedParsed = new XmlSlurper().parse(pluginXml)
            updatedParsed.loadAfter.text() == '[services, dataSource, hibernate]'
            updatedParsed.watchedResources.text() == '[file:./grails-app/services/**/*Service.groovy, file:./grails-app/domain/**/*.groovy]'
            updatedParsed.resources.resource*.text() == ['com.example.Book', 'com.example.Author', 'com.example.Publisher']
    }

    void "incremental artefact update creates resources element and applies excludes when existing descriptor has none"() {
        given: 'a generated descriptor with excludes that initially had no artefacts'
            def pluginXml = new File(tempDir, 'no-resources-plugin.xml')
            def classNode = compilePlugin('''
                class EmptyResourcesGrailsPlugin {
                    def loadAfter = ['services', 'controllers']
                    def pluginExcludes = ['**/Excluded*']
                }
            ''')
            transformation.generatePluginXml(classNode, '1.0', [] as Set, pluginXml)

        when: 'a later source unit adds an excluded artefact and a kept artefact'
            transformation.generatePluginXml(
                    null,
                    null,
                    ['com.example.ExcludedService', 'com.example.KeptService'] as LinkedHashSet,
                    pluginXml
            )

        then: 'the resources block is created with only the non-excluded artefact and existing list metadata is preserved'
            pluginXml.text.readLines().size() > 1
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.loadAfter.text() == '[services, controllers]'
            parsed.resources.resource*.text() == ['com.example.KeptService']
    }

    void "dropping pluginExcludes and compiling an artefact before the descriptor keeps the artefact"() {
        given: 'an existing descriptor generated when the plugin excluded ExcludedService'
            def pluginXml = new File(tempDir, 'dropped-excludes-plugin.xml')
            def originalClass = compilePlugin('''
                class DroppingExcludesGrailsPlugin {
                    def pluginExcludes = ['**/Excluded*']
                }
            ''')
            transformation.generatePluginXml(originalClass, '1.0', ['com.example.Book'] as Set, pluginXml)

        when: 'a fresh incremental compilation compiles ExcludedService before recompiling the descriptor without pluginExcludes'
            def incrementalTransform = new GlobalGrailsClassInjectorTransformation()
            incrementalTransform.generatePluginXml(null, null, ['com.example.ExcludedService'] as Set, pluginXml)
            def updatedClass = compilePlugin('''
                class DroppingExcludesGrailsPlugin {
                }
            ''')
            incrementalTransform.generatePluginXml(updatedClass, '1.0', [] as Set, pluginXml)

        then: 'both Book and ExcludedService are listed, matching a clean build'
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.resources.resource*.text() == ['com.example.Book', 'com.example.ExcludedService']
    }

    void "excluding every resource collapses the resources block to an empty element"() {
        given: 'an existing descriptor listing a single resource'
            def pluginXml = new File(tempDir, 'all-excluded-plugin.xml')
            def originalClass = compilePlugin('class AllExcludedGrailsPlugin {}')
            transformation.generatePluginXml(originalClass, '1.0', ['com.example.Book'] as Set, pluginXml)

        when: 'the plugin class is recompiled with pluginExcludes matching every existing resource'
            def updatedClass = compilePlugin('''
                class AllExcludedGrailsPlugin {
                    def pluginExcludes = ['**/Book*']
                }
            ''')
            transformation.generatePluginXml(updatedClass, '1.0', [] as Set, pluginXml)

        then: 'leftover indentation is cleared so <resources /> matches a clean build'
            pluginXml.text.contains('<resources />')
            !pluginXml.text.contains('</resources>')
            new XmlSlurper().parse(pluginXml).resources.resource.isEmpty()
    }

    void "incremental artefact update preserves mixed content, namespaced attributes, and builder-colliding tags"() {
        given: 'an existing descriptor with mixed text/element content, xml:lang attribute, and an <equals> element'
            def pluginXml = new File(tempDir, 'special-xml-plugin.xml')
            pluginXml.text = '''
                <plugin name="special" version="1.0">
                    <type>SpecialGrailsPlugin</type>
                    <description xml:lang="en">Use <b>this</b> now</description>
                    <equals label="preserve"/>
                    <resources>
                        <resource>AService</resource>
                    </resources>
                </plugin>
            '''

        when: 'an artefact-only incremental update adds BService'
            transformation.generatePluginXml(null, null, ['BService'] as Set, pluginXml)

        then: 'the updated descriptor remains valid XML and preserves mixed content, xml:lang, and <equals>'
            pluginXml.text.contains("<description xml:lang='en'>Use <b>this</b> now</description>")
            pluginXml.text.contains("<equals label='preserve' />")
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.description.text() == 'Use this now'
            parsed.description.b.text() == 'this'
            parsed.description.'@xml:lang'.text() == 'en'
            parsed.equals.size() == 1
            parsed.equals.@label.text() == 'preserve'
            parsed.resources.resource*.text() == ['AService', 'BService']
    }

    void "incremental updates inspect and preserve all resources blocks"() {
        given: 'an existing descriptor with two resources blocks'
            def pluginXml = new File(tempDir, 'multi-resources-plugin.xml')
            pluginXml.text = '''
                <plugin name="multi" version="1.0">
                    <type>MultiGrailsPlugin</type>
                    <resources>
                        <resource>AService</resource>
                    </resources>
                    <resources origin="extra">
                        <resource>BService</resource>
                    </resources>
                </plugin>
            '''

        when: 'an artefact-only update compiles BService which is already in the second resources block'
            transformation.generatePluginXml(null, null, ['BService'] as Set, pluginXml)

        then: 'BService is not duplicated into the first resources block'
            def afterArtefact = new XmlSlurper().parse(pluginXml)
            afterArtefact.resources.size() == 2
            afterArtefact.resources[0].resource*.text() == ['AService']
            afterArtefact.resources[1].@origin.text() == 'extra'
            afterArtefact.resources[1].resource*.text() == ['BService']

        when: 'the plugin descriptor class is recompiled without new artefacts'
            def classNode = compilePlugin('class MultiGrailsPlugin {}')
            transformation.generatePluginXml(classNode, '1.1', [] as Set, pluginXml)

        then: 'both resources blocks and BService are preserved'
            def afterPlugin = new XmlSlurper().parse(pluginXml)
            afterPlugin.@version.text() == '1.1'
            afterPlugin.resources.size() == 2
            afterPlugin.resources[0].resource*.text() == ['AService']
            afterPlugin.resources[1].@origin.text() == 'extra'
            afterPlugin.resources[1].resource*.text() == ['BService']
    }

    void "recompiling a plugin class preserves resources attributes, extra children, and subclass handleExcludes overrides"() {
        given: 'an existing descriptor with attributed resources, extra child elements, and an InternalService'
            def pluginXml = new File(tempDir, 'packager-plugin.xml')
            pluginXml.text = '''
                <plugin name="packager" version="1.0">
                    <type>PackagerGrailsPlugin</type>
                    <resources origin="packager">
                        <resource source="manual">AService</resource>
                        <resource>InternalService</resource>
                        <detail>keep me</detail>
                    </resources>
                </plugin>
            '''
            def classNode = compilePlugin('''
                class PackagerGrailsPlugin {
                    def loadAfter = ['services']
                }
            ''')
            def customTransformation = new GlobalGrailsClassInjectorTransformation() {
                @Override
                protected void handleExcludes(GPathResult xml) {
                    super.handleExcludes(xml)
                    xml.resources.resource.each { resourceNode ->
                        if (resourceNode.text() == 'InternalService') {
                            resourceNode.replaceNode {}
                        }
                    }
                }
            }

        when: 'the plugin class is recompiled through the subclass'
            customTransformation.generatePluginXml(classNode, '2.0', [] as Set, pluginXml)

        then: 'the subclass handleExcludes removes InternalService while attributes and <detail> survive'
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.@version.text() == '2.0'
            parsed.loadAfter.text() == '[services]'
            parsed.resources.size() == 1
            parsed.resources[0].@origin.text() == 'packager'
            parsed.resources[0].resource.size() == 1
            parsed.resources[0].resource[0].@source.text() == 'manual'
            parsed.resources[0].resource[0].text() == 'AService'
            parsed.resources[0].detail.text() == 'keep me'
    }

    void "recompiling a plugin descriptor preserves unowned top-level elements while updating declared properties in place"() {
        given: 'an existing descriptor with hand-added top-level elements alongside generated properties'
            def pluginXml = new File(tempDir, 'unowned-elements-plugin.xml')
            pluginXml.text = '''
                <plugin name="changing" version="1.0">
                    <type>ChangingGrailsPlugin</type>
                    <customNote>keep me between</customNote>
                    <loadAfter>[services]</loadAfter>
                    <resources>
                        <resource>com.example.Book</resource>
                    </resources>
                    <trailingNote>keep me at end</trailingNote>
                </plugin>
            '''

        when: 'the plugin class is recompiled with updated and newly added properties'
            def updatedClass = compilePlugin('''
                class ChangingGrailsPlugin {
                    def loadAfter = ['services', 'controllers']
                    def dependsOn = [core: '1.0']
                }
            ''')
            transformation.generatePluginXml(updatedClass, '1.1', [] as Set, pluginXml)

        then: 'declared properties are updated in place while hand-added top-level elements and resources stay in place'
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.@version.text() == '1.1'
            parsed.customNote.text() == 'keep me between'
            parsed.loadAfter.text() == '[services, controllers]'
            parsed.dependsOn.@core.text() == '1.0'
            parsed.resources.resource*.text() == ['com.example.Book']
            parsed.trailingNote.text() == 'keep me at end'
            def childNames = parsed.children()*.name()
            childNames.indexOf('type') < childNames.indexOf('customNote')
            childNames.indexOf('customNote') < childNames.indexOf('loadAfter')
            childNames.indexOf('dependsOn') < childNames.indexOf('resources')
            childNames.indexOf('resources') < childNames.indexOf('trailingNote')
    }

    void "prefixed descriptor elements are matched by local name while preserving prefixes"() {
        given: 'an existing descriptor using a namespace prefix on type and resources elements'
            def pluginXml = new File(tempDir, 'prefixed-plugin.xml')
            pluginXml.text = '''
                <plugin xmlns:p="urn:example" name="prefixed" version="1.0">
                    <p:type>OldPrefixedGrailsPlugin</p:type>
                    <p:resources>
                        <p:resource>com.example.ExcludedService</p:resource>
                        <p:resource>com.example.Book</p:resource>
                    </p:resources>
                </plugin>
            '''
            def classNode = compilePlugin('''
                class PrefixedGrailsPlugin {
                    def pluginExcludes = ['**/Excluded*']
                }
            ''')

        when: 'the descriptor class is recompiled with pluginExcludes and Book'
            transformation.generatePluginXml(classNode, '1.1', ['com.example.Book'] as Set, pluginXml)

        then: 'prefixed type and resources are updated in place without duplicates and ExcludedService is removed'
            pluginXml.text.contains('<p:type>PrefixedGrailsPlugin</p:type>')
            pluginXml.text.contains('<p:resources>')
            pluginXml.text.contains('<p:resource>com.example.Book</p:resource>')
            !pluginXml.text.contains('<type>')
            !pluginXml.text.contains('<resources>')
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.type.size() == 1
            parsed.type.text() == 'PrefixedGrailsPlugin'
            parsed.resources.size() == 1
            parsed.resources.resource*.text() == ['com.example.Book']

        when: 'an artefact-only update adds Author'
            transformation.generatePluginXml(null, null, ['com.example.Author'] as Set, pluginXml)

        then: 'Author is appended to the existing prefixed resources block'
            pluginXml.text.contains('<p:resource>com.example.Author</p:resource>')
            def afterAppend = new XmlSlurper().parse(pluginXml)
            afterAppend.resources.size() == 1
            afterAppend.resources.resource*.text() == ['com.example.Book', 'com.example.Author']
    }

    void "recompiling a plugin class keeps the attributes and namespace declarations of updated property elements"() {
        given: 'a descriptor whose generated elements carry hand-added attributes and their own namespace declarations'
            def pluginXml = new File(tempDir, 'attributed-plugin.xml')
            pluginXml.text = '''
                <plugin name="attributed" version="1.0">
                    <p:type xmlns:p="urn:plugin" label="custom">OldAttributedGrailsPlugin</p:type>
                    <loadAfter note="hand">[x]</loadAfter>
                    <dependsOn xmlns:q="urn:q" old="1" />
                    <author note="kept">Someone</author>
                    <resources>
                        <resource>com.example.Book</resource>
                    </resources>
                </plugin>
            '''
            def classNode = compilePlugin('''
                class AttributedGrailsPlugin {
                    def loadAfter = ['services']
                    def dependsOn = [core: '1.0']
                    def author = ''
                }
            ''')

        when: 'the plugin class is recompiled'
            transformation.generatePluginXml(classNode, '1.1', [] as Set, pluginXml)

        then: 'text properties keep every attribute, and the map property keeps only its namespace declarations'
            pluginXml.text.contains("<p:type xmlns:p='urn:plugin' label='custom'>AttributedGrailsPlugin</p:type>")
            pluginXml.text.contains("<loadAfter note='hand'>[services]</loadAfter>")
            pluginXml.text.contains("<dependsOn xmlns:q='urn:q' core='1.0' />")
            pluginXml.text.contains("<author note='kept' />")

        and: 'the descriptor is still namespace-well-formed'
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.type.text() == 'AttributedGrailsPlugin'
            parsed.type[0].namespaceURI() == 'urn:plugin'
            parsed.type.@label.text() == 'custom'
            parsed.loadAfter.text() == '[services]'
            parsed.loadAfter.@note.text() == 'hand'
            parsed.dependsOn.@core.text() == '1.0'
            parsed.dependsOn.@old.size() == 0
            parsed.author.text() == ''
            parsed.author.@note.text() == 'kept'
            parsed.resources.resource*.text() == ['com.example.Book']

        when: 'an artefact-only update follows'
            transformation.generatePluginXml(null, null, ['com.example.Author'] as Set, pluginXml)

        then: 'the descriptor is updated rather than discarded as unreadable'
            pluginXml.exists()
            new XmlSlurper().parse(pluginXml).resources.resource*.text() == ['com.example.Book', 'com.example.Author']
    }

    void "recompiling a plugin class updates every element with a property's name and keeps each one"() {
        given: 'a descriptor with a description per language and repeated type and dependsOn elements'
            def pluginXml = new File(tempDir, 'repeated-elements-plugin.xml')
            pluginXml.text = '''
                <plugin name="repeated" version="1.0">
                    <type>OldRepeatedGrailsPlugin</type>
                    <description xml:lang="en">Old</description>
                    <description xml:lang="de">Alt</description>
                    <p:type xmlns:p="urn:plugin">StaleRepeatedGrailsPlugin</p:type>
                    <dependsOn old="1" />
                    <dependsOn xmlns:q="urn:q" />
                    <resources>
                        <resource>com.example.Book</resource>
                    </resources>
                </plugin>
            '''
            def classNode = compilePlugin('''
                class RepeatedGrailsPlugin {
                    def description = 'New text'
                    def dependsOn = [core: '1.0']
                }
            ''')

        when: 'the plugin class is recompiled'
            transformation.generatePluginXml(classNode, '1.1', [] as Set, pluginXml)

        then: 'each element stays in place with its own attributes and gets the new value'
            pluginXml.text.contains("<description xml:lang='en'>New text</description>")
            pluginXml.text.contains("<description xml:lang='de'>New text</description>")
            pluginXml.text.contains('<type>RepeatedGrailsPlugin</type>')
            pluginXml.text.contains("<p:type xmlns:p='urn:plugin'>RepeatedGrailsPlugin</p:type>")
            pluginXml.text.contains("<dependsOn core='1.0' />")
            pluginXml.text.contains("<dependsOn xmlns:q='urn:q' core='1.0' />")
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.description.size() == 2
            parsed.description*.text() == ['New text', 'New text']
            parsed.description.collect { it.'@xml:lang'.text() } == ['en', 'de']
            parsed.type*.text() == ['RepeatedGrailsPlugin', 'RepeatedGrailsPlugin']
            parsed.dependsOn.size() == 2
            parsed.resources.resource*.text() == ['com.example.Book']
            parsed.children()*.name().findAll { it in ['type', 'description', 'dependsOn', 'resources'] } ==
                    ['type', 'description', 'description', 'type', 'dependsOn', 'dependsOn', 'resources']
    }

    void "a handleExcludes override can replace the default exclusion policy and retain excluded resources"() {
        given: 'an existing descriptor with a resource matching pluginExcludes'
            def pluginXml = new File(tempDir, 'override-retain-plugin.xml')
            pluginXml.text = '''
                <plugin name="overrideRetain" version="1.0">
                    <type>OverrideRetainGrailsPlugin</type>
                    <resources>
                        <resource>com.example.ExcludedService</resource>
                        <resource>com.example.Book</resource>
                    </resources>
                </plugin>
            '''
            def classNode = compilePlugin('''
                class OverrideRetainGrailsPlugin {
                    def pluginExcludes = ['**/Excluded*']
                }
            ''')
            def retainingTransformation = new GlobalGrailsClassInjectorTransformation() {
                @Override
                protected void handleExcludes(GPathResult xml) {
                    // Deliberately replace the default policy and keep all resources
                }
            }

        when: 'the plugin class is recompiled through the subclass that replaces handleExcludes'
            retainingTransformation.generatePluginXml(classNode, '1.1', ['com.example.ExcludedNewService'] as Set, pluginXml)

        then: 'both the existing and newly added excluded resources are retained'
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.resources.resource*.text() == [
                    'com.example.ExcludedService',
                    'com.example.Book',
                    'com.example.ExcludedNewService',
            ]
    }

    void "an artefact-only update keeps a default-namespace reset on a hand-added element"() {
        given: 'a descriptor in a default namespace with an element that resets it'
            def pluginXml = new File(tempDir, "${descriptorName}-plugin.xml")
            pluginXml.text = '''
                <plugin xmlns="urn:plugin" name="ns" version="1.0">
                    <type>NsGrailsPlugin</type>
                    <detail xmlns="">keep me</detail>
                    <resources>
                        <resource>AService</resource>
                    </resources>
                </plugin>
            '''

        when: 'an artefact is added'
            updater.generatePluginXml(null, null, ['BService'] as Set, pluginXml)

        then: 'detail is still outside the plugin namespace and both resources are listed'
            pluginXml.text.contains(detailXml)
            def parsed = new XmlSlurper().parse(pluginXml)
            parsed.namespaceURI() == 'urn:plugin'
            parsed.detail.size() == 1
            parsed.detail[0].namespaceURI() == ''
            parsed.detail.text() == 'keep me'
            parsed.resources[0].namespaceURI() == 'urn:plugin'
            parsed.resources.resource*.text() == ['AService', 'BService']

        where: 'a handleExcludes override re-serialises through StreamingMarkupBuilder, which writes the default namespace as a generated prefix'
            descriptorName      | detailXml                            | updater
            'default-ns-reset'  | "<detail xmlns=''>keep me</detail>"  | new GlobalGrailsClassInjectorTransformation()
            'override-ns-reset' | '<detail>keep me</detail>'           | new GlobalGrailsClassInjectorTransformation() {
                @Override
                protected void handleExcludes(GPathResult xml) {
                    // Replace the default policy; keep every resource
                }
            }
    }

    void "plugin xml update recreates a descriptor that declares a doctype"() {
        given:
            def logCapture = new LogCapture(GlobalGrailsClassInjectorTransformation, Level.WARN)

        and: 'an existing descriptor declaring a doctype, which Grails never generates'
            def pluginXml = new File(tempDir, 'doctype-plugin.xml')
            pluginXml.text = '''
                <!DOCTYPE plugin>
                <plugin>
                    <resources>
                        <resource>ExistingThing</resource>
                    </resources>
                </plugin>
            '''

        when: 'the transformation attempts to update the descriptor'
            transformation.updatePluginXml(null, null, pluginXml, ['NewThing'])

        then: 'the declaration is refused, so the descriptor is discarded and a warning is logged'
            !pluginXml.exists()
            logCapture.events.size() == 1
            with(logCapture.events[0]) {
                level == Level.WARN
                formattedMessage == "Failed to update existing file ${pluginXml.absolutePath}. Recreating it instead..."
            }

        and: 'the deferred names are written out when the descriptor is next generated'
            transformation.generatePluginXml(
                    compilePlugin('class DoctypeRecoveredGrailsPlugin {}'),
                    '1.0',
                    [] as Set,
                    pluginXml
            )
            new XmlSlurper().parse(pluginXml).resources.resource*.text() == ['NewThing']

        cleanup:
            logCapture.close()
    }

    void "plugin xml update recreates safely when the existing descriptor is malformed"() {
        given:
            def logCapture = new LogCapture(GlobalGrailsClassInjectorTransformation, Level.WARN)

        and: 'a malformed plugin.xml that cannot be parsed'
            def pluginXml = new File(tempDir, 'malformed-plugin.xml')
            pluginXml.text = '<plugin><resources>'

        when: 'the transformation attempts to update the malformed plugin.xml'
            transformation.updatePluginXml(null, null, pluginXml, ['Foo'])

        then: 'the corrupt descriptor is removed, names are deferred, and a warning is logged'
            noExceptionThrown()
            !pluginXml.exists()
            transformation.generatePluginXml(
                    compilePlugin('class RecoveredGrailsPlugin {}'),
                    '1.0',
                    [] as Set,
                    pluginXml
            )
            def recoveredXml = new XmlSlurper().parse(pluginXml)
            recoveredXml.resources.resource*.text() == ['Foo']
            logCapture.events.size() == 1
            with(logCapture.events[0]) {
                level == Level.WARN
                formattedMessage == "Failed to update existing file ${pluginXml.absolutePath}. Recreating it instead..."
            }

        cleanup:
            logCapture.close()
    }

    void "plugin xml update recreates malformed descriptors with available plugin metadata"() {
        given:
            def logCapture = new LogCapture(GlobalGrailsClassInjectorTransformation, Level.WARN)
            def pluginXml = new File(tempDir, 'malformed-plugin-with-metadata.xml')
            pluginXml.text = '<plugin><resources>'
            def classNode = compilePlugin('''
                class RecoveryGrailsPlugin {
                    def grailsVersion = '3.0 > *'
                }
            ''')

        when: 'the transformation updates the malformed descriptor with plugin metadata'
            transformation.updatePluginXml(classNode, '2.0', pluginXml, ['RecoveryService'])

        then: 'a warning is logged and the descriptor is recreated from the plugin class'
            logCapture.events.size() == 1
            with(logCapture.events[0]) {
                level == Level.WARN
                formattedMessage == "Failed to update existing file ${pluginXml.absolutePath}. Recreating it instead..."
            }
            def xml = new XmlSlurper().parse(pluginXml)
            xml.@name.text() == 'recovery'
            xml.@version.text() == '2.0'
            xml.@grailsVersion.text() == '3.0 > *'
            xml.type.text() == 'RecoveryGrailsPlugin'
            xml.resources.resource*.text() == ['RecoveryService']

        cleanup:
            logCapture.close()
    }

    void "artefact class names are deferred and then included when the plugin descriptor is compiled later"() {
        given: 'a plugin.xml file that does not exist yet'
            def pluginXml = new File(tempDir, 'deferred-plugin.xml')

        and: 'no plugin descriptor class has been compiled yet'
            def classNode = compilePlugin('class DeferredGrailsPlugin {}')

        when: 'generatePluginXml is called with artefact classes but no plugin class or existing xml'
            transformation.generatePluginXml(
                    null,
                    null,
                    ['FirstDeferredClass'] as Set,
                    pluginXml
            )

        then: 'no xml file is written because there is no plugin descriptor'
            !pluginXml.exists()

        when: 'the plugin descriptor is compiled and generatePluginXml is called again'
            transformation.generatePluginXml(
                    classNode,
                    '1.0',
                    ['SecondClass'] as Set,
                    pluginXml
            )

        then: 'the xml now includes both the deferred class and the new class'
            pluginXml.exists()
            def xml = new XmlSlurper().parse(pluginXml)
            xml.@name.text() == 'deferred'
            xml.resources.resource*.text() as Set == ['FirstDeferredClass', 'SecondClass'] as Set
    }

    void "updatePluginXml returns early and leaves the file unchanged when artefact list is empty"() {
        given:
            def pluginXml = new File(tempDir, 'empty-artefacts-plugin.xml')
            pluginXml.text = '<plugin name="test" version="1.0"/>'

        when:
            transformation.updatePluginXml(null, null, pluginXml, [])

        then:
            def xml = new XmlSlurper().parse(pluginXml)
            xml.@name.text() == 'test'
            xml.@version.text() == '1.0'
    }

    void "abstract GrailsPlugin class is not treated as a plugin descriptor so artefact names are deferred"() {
        given:
            def classNode = compilePlugin('abstract class AbstractGrailsPlugin {}')
            def pluginXml = new File(tempDir, 'abstract-grails-plugin.xml')
            String version = null

        when: 'called with an abstract plugin class'
            transformation.generatePluginXml(classNode, version, ['DeferredArtefact'] as Set, pluginXml)

        then: 'no xml is written because the abstract class is skipped'
            !pluginXml.exists()

        when: 'a concrete plugin descriptor is compiled and generatePluginXml is called again'
            def concreteClass = compilePlugin('class ConcreteGrailsPlugin {}')
            transformation.generatePluginXml(concreteClass, '1.0', ['NewArtefact'] as Set, pluginXml)

        then: 'both deferred and new artefacts appear in the generated xml'
            pluginXml.exists()
            def xml = new XmlSlurper().parse(pluginXml)
            xml.resources.resource*.text() as Set == ['DeferredArtefact', 'NewArtefact'] as Set
    }

    void "artefact class that already has @Artefact annotation is not re-annotated or double-registered"() {
        given: 'a service source under grails-app that already carries @Artefact'
            def sourceFile = new File(tempDir, 'grails-app/services/AnnotatedService.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when:
            def classNode = compileToFile(
                    sourceFile,
                    '''
                        import grails.artefact.Artefact
                        @Artefact('Service')
                        class AnnotatedService {}
                    ''',
                    targetDir
            )

        then: 'the class still has exactly one @Artefact annotation'
            classNode.getAnnotations(ClassHelper.make(Artefact)).size() == 1
    }

    void "abstract GrailsPlugin class is not identified as a plugin descriptor by the visit method"() {
        given: 'an abstract GrailsPlugin class under grails-app'
            def sourceFile = new File(tempDir, 'grails-app/AbstractPluginGrailsPlugin.groovy')
            def targetDir = new File(tempDir, 'build/classes/groovy/main')

        when: 'the source is compiled, exercising the registered global transform'
            compileToFile(
                    sourceFile,
                    'abstract class AbstractPluginGrailsPlugin {}',
                    targetDir,
                    [projectName: 'abstractPlugin', projectVersion: '1.0']
            )

        then: 'no plugin.xml file is generated because the class was not treated as a plugin descriptor'
            !new File(targetDir, 'META-INF/grails-plugin.xml').exists()
    }

    private SourceUnit sourceUnitWithTarget(File targetDirectory) {
        def cc = new CompilerConfiguration()
        cc.setTargetDirectory((File) targetDirectory)
        Stub(SourceUnit) {
            getConfiguration() >> cc
            getName() >> 'TestSource'
        }
    }

    private static ClassNode compilePlugin(String pluginSource) {
        def classNode = null
        def cu = new CompilationUnit(new GroovyClassLoader())
        cu.addSource('GrailsPlugin', pluginSource)
        cu.addPhaseOperation({ SourceUnit source, GeneratorContext context, ClassNode cn ->
            if (cn.name.endsWith('GrailsPlugin')) {
                classNode = cn
            }
        } as CompilationUnit.IPrimaryClassNodeOperation, Phases.CONVERSION)
        cu.compile(Phases.CONVERSION)
        classNode
    }

    /**
     * Compiles the given source to a real file on disk (required so {@code GrailsASTUtils.getSourceUrl}
     * resolves a URL). Because {@code GlobalGrailsClassInjectorTransformation} is itself registered as a
     * global AST transformation (via {@code META-INF/services}) and grails-core's own compiled classes are
     * on this test's classpath, compiling all the way through {@code CANONICALIZATION} exercises the real
     * transformation exactly as production Grails builds do - no manual {@code visit()} call is needed.
     * {@code nodeMetaData} is stamped onto the class during {@code CONVERSION}, before the transformation's
     * own {@code CANONICALIZATION} pass runs, mirroring how the Grails Gradle plugin stamps project
     * name/version metadata via its own compiler customizer.
     */
    private static List<String> compileCollectingWarnings(File sourceFile, String source, File targetDirectory) {
        sourceFile.parentFile.mkdirs()
        sourceFile.text = source
        def cu = new CompilationUnit(new CompilerConfiguration(targetDirectory: targetDirectory))
        cu.addSource(sourceFile)
        cu.compile(Phases.CANONICALIZATION)
        (cu.errorCollector.warnings ?: []).collect { it.message?.toString() ?: it.toString() }
    }

    private static String artefactHandlerSource(String className) {
        """
            class ${className} extends grails.core.ArtefactHandlerAdapter {
                ${className}() {
                    super('${className}', null, null, 'Handler')
                }
            }
        """
    }

    private static Properties factoriesIn(File targetDirectory) {
        Properties properties = new Properties()
        new File(targetDirectory, 'META-INF/grails.factories').withInputStream { properties.load(it) }
        properties
    }

    private static ClassNode compileToFile(File sourceFile, String source, File targetDirectory, Map<String, String> nodeMetaData = [:]) {
        sourceFile.parentFile.mkdirs()
        sourceFile.text = source
        def configuration = new CompilerConfiguration(targetDirectory: targetDirectory)
        if (nodeMetaData) {
            configuration.addCompilationCustomizers(new CompilationCustomizer(CompilePhase.CONVERSION) {
                @Override
                void call(SourceUnit source1, GeneratorContext context, ClassNode cn) throws CompilationFailedException {
                    nodeMetaData.each {
                        cn.putNodeMetaData(it.key, it.value)
                    }
                }
            })
        }
        def cu = new CompilationUnit(configuration)
        cu.addSource(sourceFile)
        def capturedClassNode = null
        cu.addPhaseOperation({ SourceUnit source1, GeneratorContext context, ClassNode cn ->
            capturedClassNode = cn
        } as CompilationUnit.IPrimaryClassNodeOperation, Phases.CANONICALIZATION)
        cu.compile(Phases.CANONICALIZATION)
        capturedClassNode
    }
}
