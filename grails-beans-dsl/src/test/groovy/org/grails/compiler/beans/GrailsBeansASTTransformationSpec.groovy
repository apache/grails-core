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
package org.grails.compiler.beans

import java.lang.annotation.Annotation
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.Phases
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigureAfter
import org.springframework.boot.autoconfigure.AutoConfigureBefore
import org.springframework.boot.autoconfigure.AutoConfigureOrder
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.autoconfigure.condition.SearchStrategy
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DependsOn
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportResource
import org.springframework.context.annotation.Lazy
import org.springframework.context.annotation.Primary
import org.springframework.context.annotation.PropertySource
import org.springframework.context.annotation.PropertySources
import org.springframework.context.annotation.ScannedGenericBeanDefinition
import org.springframework.context.annotation.Scope
import org.springframework.context.annotation.ScopedProxyMode
import org.springframework.core.annotation.Order
import org.springframework.core.env.MapPropertySource
import org.springframework.context.annotation.Conditional
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.core.type.StandardAnnotationMetadata
import org.springframework.core.type.classreading.CachingMetadataReaderFactory
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.context.annotation.ConditionContext
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import grails.compiler.beans.ConditionalOnGrailsEnv
import grails.plugins.Plugin
import grails.util.Environment

class GrailsBeansASTTransformationSpec extends Specification {

    @TempDir
    File tempDir

    private static final String FIXTURE = '''
        import grails.compiler.beans.GrailsBeans
        import org.springframework.beans.factory.annotation.Value
        import org.springframework.boot.autoconfigure.AutoConfiguration
        import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
        import org.springframework.core.annotation.Order

        @GrailsBeans
        @AutoConfiguration
        class FixtureBeans {
            def beans = {
                bean('greeting', String) {
                    'hello'
                }

                bean('answer', Integer).conditionalOnMissingBean(Integer) {
                    42
                }

                bean('shout', String) { String input ->
                    input.toUpperCase()
                }

                bean('primaryGreeting', String).primary() {
                    'primary hello'
                }

                bean('lazyGreeting', String).lazy() {
                    'lazy hello'
                }

                bean('scopedGreeting', String).scope('prototype') {
                    'scoped hello'
                }

                bean('combinedGreeting', String).primary().lazy().scope('prototype').conditionalOnMissingBean(String) {
                    'combined hello'
                }

                bean('orderedGreeting', String).annotate(Order, value: 1) {
                    'ordered hello'
                }

                bean('webOnlyGreeting', String).annotate(ConditionalOnWebApplication) {
                    'web hello'
                }

                bean('multiAnnotatedGreeting', String).primary().annotate(Order, value: 2).annotate(ConditionalOnWebApplication) {
                    'multi hello'
                }

                field('suffix', String).annotate(Value, value: '${greeting.suffix:!!!}')

                method('yell', String) { String input ->
                    input.toUpperCase() + (suffix ?: '')
                }

                bean('yelledGreeting', String) {
                    yell('hello')
                }
            }
        }
    '''

    def "rejects a call to a sibling bean method when the host's bean methods are not proxied"() {
        given: "@AutoConfiguration is @Configuration(proxyBeanMethods = false), so the call builds a second Greeter"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UnproxiedSiblingBeans {
                def beans = {
                    bean('greeter', String) {
                        'hello'
                    }

                    bean('shout', String) {
                        greeter().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is another bean declared in this block')
        e.message.contains('constructs a second instance')
    }

    def "rejects a sibling bean call from a method(...) helper too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class HelperSiblingBeans {
                def beans = {
                    bean('greeter', String) {
                        'hello'
                    }

                    method('shouted', String) {
                        greeter().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is another bean declared in this block')
    }

    def "allows a sibling bean call on a full @Configuration class, where Spring does return the singleton"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration
            class ProxiedSiblingBeans {
                def beans = {
                    bean('greeter', StringBuilder) {
                        new StringBuilder('hello')
                    }

                    bean('shout', String) {
                        greeter().toString().toUpperCase()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        noExceptionThrown()
        compiled.getDeclaredMethod('shout') != null
    }

    def "rejects a sibling bean call on a @Configuration class that has switched proxying off"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class LiteConfigurationBeans {
                def beans = {
                    bean('greeter', StringBuilder) {
                        new StringBuilder('hello')
                    }

                    bean('shout', String) {
                        greeter().toString().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is not a proxied @Configuration class')
    }

    def "rejects a sibling bean call on a class carrying no Spring configuration annotation, as a Grails Application does"() {
        given: "the shape a Grails Application class has - a configuration source Spring never proxies"
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class UnannotatedHostBeans {
                def beans = {
                    bean('greeter', String) {
                        'hello'
                    }

                    bean('shout', String) {
                        greeter().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is another bean declared in this block')
    }

    def "rejects a sibling bean call on a plugin descriptor's generated sibling, which is always @AutoConfiguration"() {
        given: "the check runs on the sibling, so the annotations moved onto it must already be there"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class SiblingCallGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeter', String) {
                        'hello'
                    }

                    bean('shout', String) {
                        greeter().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is another bean declared in this block')
        e.message.contains('SiblingCallAutoConfiguration is not a proxied @Configuration class')
    }

    def "a static @Bean method really is uninterceptable on a proxied @Configuration class"() {
        given: "hand-written, not the DSL - this pins Spring's behaviour, which is the reason for the rule"
        String source = '''
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration

            class Leaf { }

            class Holder {
                Leaf leaf

                Holder(Leaf leaf) {
                    this.leaf = leaf
                }
            }

            @Configuration
            class HandWrittenStaticConfig {
                @Bean
                static Leaf leaf() {
                    new Leaf()
                }

                @Bean
                Holder holder() {
                    new Holder(leaf())
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('HandWrittenStaticConfig'))

        when:
        context.refresh()

        then: "CGLIB cannot override a static method, so the call was not intercepted"
        !context.getBean('holder').leaf.is(context.getBean('leaf'))

        cleanup:
        context.close()
    }

    def "rejects a call to a static sibling bean even on a proxied @Configuration class"() {
        given: "the DSL spelling of the shape above"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration
            class ProxiedStaticSiblingBeans {
                def beans = {
                    bean('greeter', StringBuilder).staticMethod() {
                        new StringBuilder('hello')
                    }

                    bean('shout', String) {
                        greeter().toString().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is declared .staticMethod()')
        e.message.contains('never intercepted by the container')
    }

    def "a proxying @Configuration written alongside a non-proxying composed annotation still counts as proxied"() {
        given: "@AutoConfiguration prunes @Configuration(proxyBeanMethods = false) on the way past it;\
               the author's own @Configuration must not then be skipped as already-seen"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @AutoConfiguration
            @Configuration
            class DoublyAnnotatedBeans {
                def beans = {
                    bean('greeter', StringBuilder) {
                        new StringBuilder('hello')
                    }

                    bean('shout', String) {
                        greeter().toString().toUpperCase()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then: "Spring reads the directly-declared @Configuration, so the sibling call is legitimate"
        noExceptionThrown()
        compiled.getDeclaredMethod('shout') != null
    }

    def "still allows a non-static sibling bean call on a proxied @Configuration class"() {
        given: "the narrowing must not have swallowed the exemption the proxied case earns"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration
            class ProxiedInstanceSiblingBeans {
                def beans = {
                    bean('greeter', StringBuilder) {
                        new StringBuilder('hello')
                    }

                    bean('shout', String) {
                        greeter().toString().toUpperCase()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        noExceptionThrown()
        compiled.getDeclaredMethod('shout') != null
    }

    def "leaves a call to a method(...) helper alone - only bean methods are singletons to miss"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class HelperCallBeans {
                def beans = {
                    method('salutation', String) {
                        'hello'
                    }

                    bean('greeter', String) {
                        salutation()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        noExceptionThrown()
        compiled.getDeclaredConstructor().newInstance().greeter() == 'hello'
    }

    def "leaves an unqualified call inside a nested closure alone, where a delegate may be answering it"() {
        given: "the shape DataBindingGrailsPlugin uses - tap { initialize() } calls the registry, not this"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class Registry {
                boolean ready

                void initialize() {
                    ready = true
                }
            }

            @GrailsBeans
            @AutoConfiguration
            class DelegateCallBeans {
                def beans = {
                    bean('initialize', String) {
                        'a bean that happens to share the name'
                    }

                    bean('registry', Registry) {
                        new Registry().tap {
                            initialize()
                        }
                    }
                }
            }
        '''

        and: "loaded by name - compile() hands back the first class in the source, which is Registry"
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        when:
        def fixture = loader.loadClass('DelegateCallBeans').getDeclaredConstructor().newInstance()

        then: "no error: tap resolves delegate-first, so the call reaches Registry, not this class"
        noExceptionThrown()
        fixture.registry().ready
    }

    def "leaves a same-named call on another receiver alone"() {
        given: "a call with a real receiver is somebody else's method that happens to share the name"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class OtherReceiverBeans {
                def beans = {
                    bean('trim', String) {
                        'hello'
                    }

                    bean('padded', String) { StringBuilder source ->
                        source.toString().trim()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        noExceptionThrown()
        compiled.getDeclaredMethod('padded', StringBuilder) != null
    }

    def "typeArguments declares a parameterized bean type, which is what Spring resolves an injection point against"() {
        given: "two handlers differing only in their type argument - raw beans could not tell them apart"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface Handler<T> { }
            class Order { }
            class Refund { }
            class OrderHandler implements Handler<Order> { }
            class RefundHandler implements Handler<Refund> { }

            class Dispatcher {
                Handler<Order> handler

                Dispatcher(Handler<Order> handler) {
                    this.handler = handler
                }
            }

            @GrailsBeans
            @AutoConfiguration
            class GenericBeansFixture {
                def beans = {
                    bean('orderHandler', Handler).typeArguments(Order) { new OrderHandler() }
                    bean('refundHandler', Handler).typeArguments(Refund) { new RefundHandler() }

                    bean('dispatcher', Dispatcher) { Handler<Order> handler ->
                        new Dispatcher(handler)
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('GenericBeansFixture'))

        when:
        context.refresh()

        then: "both are Handler beans, so the type argument is the only thing that can discriminate"
        context.getBeanNamesForType(loader.loadClass('Handler')).length == 2

        and: "and Spring picked the one whose declared type argument matches the injection point"
        loader.loadClass('OrderHandler').isInstance(context.getBean('dispatcher').handler)

        cleanup:
        context.close()
    }

    def "typeArguments reaches the generated method's signature, not just its erasure"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class GenericSignatureFixture {
                def beans = {
                    bean('names', ArrayList).typeArguments(String) {
                        new ArrayList<String>()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)
        def method = compiled.getDeclaredMethod('names')

        then:
        method.returnType == ArrayList
        method.genericReturnType.typeName == 'java.util.ArrayList<java.lang.String>'
    }

    def "typeArguments works on a bodyless bean, where the synthesized construction carries them too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BodylessGenericFixture {
                def beans = {
                    bean('names', ArrayList).typeArguments(String)
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)
        def method = compiled.getDeclaredMethod('names')

        then:
        method.genericReturnType.typeName == 'java.util.ArrayList<java.lang.String>'
        compiled.getDeclaredConstructor().newInstance().names() == []
    }

    def "typeArguments applies to field(...) and method(...) as well as bean(...)"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class GenericMemberFixture {
                def beans = {
                    field('cache', Map).typeArguments(String, Integer)

                    method('names', ArrayList).typeArguments(String) {
                        new ArrayList<String>()
                    }

                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        compiled.getDeclaredField('cache').genericType.typeName == 'java.util.Map<java.lang.String, java.lang.Integer>'
        compiled.getDeclaredMethod('names').genericReturnType.typeName == 'java.util.ArrayList<java.lang.String>'
    }

    @Unroll
    def "typeArguments rejects #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadGenericsFixture${fixture} {
                def beans = {
                    bean('value', ${type}).typeArguments(${arguments}) {
                        ${body}
                    }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(expected)

        where:
        description                          | fixture   | type        | arguments         | body                       | expected
        'too few type arguments'             | 'Few'     | 'Map'       | 'String'          | 'new HashMap<>()'          | 'declares 2 type parameters'
        'too many type arguments'            | 'Many'    | 'ArrayList' | 'String, Integer' | 'new ArrayList<>()'        | 'declares 1 type parameter,'
        'a type that is not generic'         | 'Plain'   | 'String'    | 'Integer'         | "'hello'"                  | 'is not a generic type'
        'something that is not a type'       | 'NotType' | 'ArrayList' | "'String'"        | 'new ArrayList<>()'        | '.typeArguments(...) takes types'
        'no type arguments at all'           | 'Empty'   | 'ArrayList' | ''                | 'new ArrayList<>()'        | 'requires at least one type'
    }

    @Unroll
    def "annotate carries an array-valued attribute written as #description"() {
        given: "@DependsOn.value() is a String[], the shape a single value has to widen into"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.DependsOn

            @GrailsBeans
            @AutoConfiguration
            class ArrayAttributeFixture${fixture} {
                def beans = {
                    bean('first', String) {
                        'first'
                    }

                    bean('second', String) {
                        'second'
                    }

                    bean('third', String).annotate(DependsOn, value: ${written}) {
                        'third'
                    }
                }
            }
        """

        when:
        Class<?> compiled = compile(source)
        def method = compiled.getDeclaredMethod('third')

        then: "the transform builds the annotation after Groovy's own verifier has run, so this is\
               worth pinning rather than assuming"
        method.getAnnotation(DependsOn).value() == expected as String[]

        where:
        description        | fixture  | written               | expected
        'a single value'   | 'Scalar' | "'first'"             | ['first']
        'a list'           | 'List'   | "['first', 'second']" | ['first', 'second']
    }

    def "dumps the generated members when grails.beans.dsl.dumpdir is set"() {
        given: "a block whose interesting parts are all declaration, not body"
        File dumpDir = new File(tempDir, 'beans-dump')
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Autowired
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.DependsOn

            @GrailsBeans
            @AutoConfiguration
            class DumpedBeans {
                def beans = {
                    field('encoding', String).value('app.encoding', 'UTF-8')

                    bean('names', ArrayList).typeArguments(String) {
                        new ArrayList<String>()
                    }

                    bean('greeter', String).primary().annotate(DependsOn, value: 'names') {
                        'hello'
                    }

                    bean('shout', String) { @Autowired(required = false) StringBuilder input ->
                        input?.toString() ?: 'none'
                    }
                }
            }
        '''

        when:
        System.setProperty('grails.beans.dsl.dumpdir', dumpDir.absolutePath)
        compile(source)
        String dumped = new File(dumpDir, 'DumpedBeans.beans.txt').text

        then: "the bean name Spring resolves by, and the annotations the qualifiers became"
        dumped.contains('@Bean(value = ["greeter"])')
        dumped.contains('@Primary')
        dumped.contains('@DependsOn(value = "names")')

        and: "the declared type, including type arguments it ended up carrying"
        dumped.contains('java.util.ArrayList<java.lang.String> names()')

        and: "a raw type is not dressed up in its own type parameters"
        !dumped.contains('ArrayList<E>')

        and: "parameter annotations, which is where optional and qualified live"
        dumped.contains('@Autowired(required = false) java.lang.StringBuilder input')

        and: "fields too, with the @Value the config key became"
        dumped.contains('private java.lang.String encoding')
        dumped.contains('@Value(value = "${app.encoding:UTF-8}")')

        and: "bodies are deliberately absent - they are the author's own closure bodies"
        !dumped.contains("'hello'")

        cleanup:
        System.clearProperty('grails.beans.dsl.dumpdir')
    }

    def "writes nothing when the dump directory is not set"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UndumpedBeans {
                def beans = {
                    bean('greeting', String) { 'hello' }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        System.getProperty('grails.beans.dsl.dumpdir') == null
        compiled.getDeclaredMethod('greeting') != null
    }

    def "rejects a generated bean calling a hand-written @Bean method on the same class"() {
        given: "the mixed shape a migration passes through, where the call was correct before the move"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean

            @GrailsBeans
            @AutoConfiguration
            class MixedHandWrittenBeans {
                @Bean
                StringBuilder greeter() {
                    new StringBuilder('hello')
                }

                def beans = {
                    bean('shout', String) {
                        greeter().toString().toUpperCase()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is another bean declared in this block')
    }

    def "leaves a call to a hand-written method that is not a bean alone"() {
        given: "only @Bean methods have a singleton to miss"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class MixedPlainMethodBeans {
                String salutation() {
                    'hello'
                }

                def beans = {
                    bean('greeting', String) {
                        salutation()
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then:
        noExceptionThrown()
        compiled.getDeclaredConstructor().newInstance().greeting() == 'hello'
    }

    def "a map construction settles type arguments the same way a named implementation does"() {
        given: "the one-expression form for an implementation configured by properties"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface Holder<T> { }

            class StringHolder implements Holder<String> {
                String label
            }

            @GrailsBeans
            @AutoConfiguration
            class MapConstructionBeans {
                def beans = {
                    bean('label', String) { 'hello' }

                    bean('holder', Holder) { String label ->
                        new StringHolder(label: label)
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def fixture = loader.loadClass('MapConstructionBeans')

        expect: "the construction is evidence, whether its arguments are positional or named"
        fixture.getDeclaredMethod('holder', String).genericReturnType.typeName == 'Holder<java.lang.String>'

        and: "and it really does configure the instance"
        fixture.getDeclaredConstructor().newInstance().holder('hi').label == 'hi'
    }

    def "conditionalOnBean registers a bean only when the bean it names is there"() {
        given: "the transport is supplied by a SEPARATE configuration, registered first"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration

            class Transport { }
            class Adapter { }

            @Configuration
            class TransportConfig${suffix} {
                @Bean
                Transport transport() { new Transport() }
            }

            @GrailsBeans
            @AutoConfiguration
            class ConditionalOnBeanFixture${suffix} {
                def beans = {
                    bean('adapter', Adapter).conditionalOnBean(Transport) {
                        new Adapter()
                    }
                }
            }
        """

        and: """@ConditionalOnBean matches only against definitions the context has ALREADY processed,
                which is why Spring restricts it to auto-configurations. Declaring the transport beside
                the adapter in one block would make this test depend on @Bean method order within a
                single class - which it did, and which passed locally and failed under an indy-off
                compile. Registering the supplier first is the ordering the annotation guarantees."""
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        if (transportSupplied) {
            context.register(loader.loadClass("TransportConfig${suffix}"))
        }
        context.register(loader.loadClass("ConditionalOnBeanFixture${suffix}"))

        when:
        context.refresh()

        then:
        context.containsBean('adapter') == registered

        cleanup:
        context.close()

        where:
        description                  | suffix     | transportSupplied | registered
        'the transport is present'   | 'Present'  | true              | true
        'the transport is absent'    | 'Absent'   | false             | false
    }

    def "conditionalOnBean rejects the zero-argument form, which would condition a bean on its own type"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BareConditionalOnBeanFixture {
                def beans = {
                    bean('greeting', String).conditionalOnBean() {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('needs at least one type or attribute')
    }

    def "conditionalOnBean takes the annotation's named attributes, like its opposite"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnBean

            @GrailsBeans
            @AutoConfiguration
            class NamedConditionalOnBeanFixture {
                def beans = {
                    bean('greeting', String).conditionalOnBean(name: 'transport') {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)
        def annotation = compiled.getDeclaredMethod('greeting').getAnnotation(ConditionalOnBean)

        then:
        annotation.name() == ['transport'] as String[]
    }

    def "conditionalOnClass takes a type, and registers the bean only when it is present"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class OnClassPresentBeans {
                def beans = {
                    bean('greeting', String).conditionalOnClass(StringBuilder) {
                        'hello'
                    }

                    bean('absent', String).conditionalOnClass(name: 'com.example.NotOnTheClasspath') {
                        'never'
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('OnClassPresentBeans'))

        when:
        context.refresh()

        then: 'the present type registers, the absent name does not'
        context.containsBean('greeting')
        !context.containsBean('absent')

        cleanup:
        context.close()
    }

    def "conditionalOnClass keeps types and String names in their own annotation members"() {
        given: "a literal is compiler-checked; a name is the only form that survives the class being absent"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnClass

            @GrailsBeans
            @AutoConfiguration
            class OnClassMembersBeans {
                def beans = {
                    bean('greeting', String).conditionalOnClass(StringBuilder, 'java.lang.Integer') {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)
        def annotation = compiled.getDeclaredMethod('greeting').getAnnotation(ConditionalOnClass)

        then:
        annotation.value() == [StringBuilder] as Class[]
        annotation.name() == ['java.lang.Integer'] as String[]
    }

    @Unroll
    def "conditionalOnClass rejects #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadOnClassFixture${fixture} {
                def beans = {
                    bean('greeting', String).conditionalOnClass(${arguments}) {
                        'hello'
                    }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(expected)

        where:
        description                       | fixture  | arguments                                | expected
        'no class at all'                 | 'Empty'  | ''                                       | 'needs at least one class'
        'a non-String, non-type argument' | 'Number' | '42'                                     | 'takes types or non-blank String class names'
        'a blank name'                    | 'Blank'  | "'  '"                                   | 'takes types or non-blank String class names'
        'types given both ways'           | 'Both'   | "StringBuilder, value: [StringBuilder]"  | 'both positionally and via'
    }

    def "a bean name may be a compile-time String constant, however it is written"() {
        given: "the shape that motivated it - a name something else has to look the bean up by"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class BeanNames {
                static final String QUALIFIED = 'qualifiedName'
            }

            @GrailsBeans
            @AutoConfiguration
            class ConstantNamedBeans {
                static final String BARE = 'bareName'

                def beans = {
                    bean(BARE, String) { 'from a bare constant' }
                    bean(BeanNames.QUALIFIED, String) { 'from a qualified constant' }
                    bean('literal' + 'Name', String) { 'from a concatenation' }
                    field(BARE + 'Field', String).value('app.thing', 'x')
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> compiled = loader.loadClass('ConstantNamedBeans')

        expect: "the @Bean value is the constant's value, not its identifier"
        compiled.getDeclaredMethod('bareName').getAnnotation(Bean).value() == ['bareName'] as String[]
        compiled.getDeclaredMethod('qualifiedName').getAnnotation(Bean).value() == ['qualifiedName'] as String[]
        compiled.getDeclaredMethod('literalName').getAnnotation(Bean).value() == ['literalName'] as String[]

        and: "field(...) takes one too, since its name is a member name like any other"
        compiled.getDeclaredField('bareNameField') != null
    }

    def "a bean name that is not a compile-time constant is still rejected"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class RuntimeNamedBeans {
                def beans = {
                    bean(System.getProperty('bean.name'), String) { 'nope' }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('String literal or a compile-time String constant')
    }

    def "group declares a nested configuration class holding its beans"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class GroupedBeans {
                def beans = {
                    bean('top', String) { 'top' }

                    group('imageServing').conditionalOnClass(StringBuilder) {
                        bean('inner', String) { 'inner' }
                        bean('other', String) { 'other' }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> nested = loader.loadClass('GroupedBeans$ImageServingConfiguration')

        expect: "a nested static @Configuration(proxyBeanMethods = false) carrying the condition"
        java.lang.reflect.Modifier.isStatic(nested.modifiers)
        !nested.getAnnotation(Configuration).proxyBeanMethods()
        nested.getAnnotation(ConditionalOnClass).value() == [StringBuilder] as Class[]

        and: "the group's beans are its methods, and are not on the host"
        nested.getDeclaredMethod('inner') != null
        nested.getDeclaredMethod('other') != null
        loader.loadClass('GroupedBeans').declaredMethods.every { it.name != 'inner' }
    }

    def "a group's condition gates its beans, and Spring finds the nested class unaided"() {
        given: "no @Import anywhere - ConfigurationClassParser processes member classes"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class GroupGatedBeans${fixture} {
                def beans = {
                    bean('always', String) { 'always' }

                    group('optional').conditionalOnClass(name: '${gated}') {
                        bean('sometimes', String) { 'sometimes' }
                    }
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass("GroupGatedBeans${fixture}"))

        when:
        context.refresh()

        then:
        context.containsBean('always')
        context.containsBean('sometimes') == registered

        cleanup:
        context.close()

        where:
        fixture   | gated                            | registered
        'Present' | 'java.lang.StringBuilder'        | true
        'Absent'  | 'com.example.NotOnTheClasspath'  | false
    }

    def "a group is how a bean whose own signature names an absent class stays declarable"() {
        given: "the case that motivated it - guarding the method would not have been safe"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class SignatureGuardedBeans {
                def beans = {
                    bean('safe', String) { 'safe' }

                    group('optional').conditionalOnClass(name: 'com.example.Missing') {
                        bean('needsMissing', StringBuilder) { StringBuilder collaborator ->
                            collaborator
                        }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('SignatureGuardedBeans'))

        when:
        context.refresh()

        then: "the nested class is never parsed, so nothing in its signatures is resolved"
        noExceptionThrown()
        context.containsBean('safe')
        !context.containsBean('needsMissing')

        cleanup:
        context.close()
    }

    @Unroll
    def "group rejects #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadGroupFixture${fixture} {
                def beans = {
                    ${declaration}
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(expected)

        where:
        description                    | fixture   | declaration                                                              | expected
        'an empty body'                | 'Empty'   | "group('a').conditionalOnClass(String) { }"                              | 'declares nothing'
        'nesting'                      | 'Nested'  | "group('a') { group('b') { bean('x', String) { 'x' } } }"                | 'cannot be nested'
        'closure parameters'           | 'Params'  | "group('a') { String s -> bean('x', String) { 'x' } }"                   | 'takes no closure parameters'
        'a bean-shaped qualifier'      | 'Primary' | "group('a').primary() { bean('x', String) { 'x' } }"                     | 'cannot be chained onto group'
        'a name that is not an ident'  | 'BadName' | "group('not an identifier') { bean('x', String) { 'x' } }"               | 'valid Java identifier'
    }

    def "an anonymous class inside a nested closure keeps that closure as its enclosing instance"() {
        given: "the lift moves the bean's own body; a nested closure survives it, and still homes what it contains"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface NestedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class NestedAnonymousBeans {
                def beans = {
                    bean('greeter', NestedGreeter) {
                        List<NestedGreeter> made = ['x'].collect { String tag ->
                            new NestedGreeter() { String greet() { 'hello ' + tag } }
                        }
                        made[0]
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def fixture = loader.loadClass('NestedAnonymousBeans').getDeclaredConstructor().newInstance()

        expect: "re-homing it would rewrite a correct `this` and fail with a GroovyCastException"
        fixture.greeter().greet() == 'hello x'
    }

    def "a staticMethod bean may construct an anonymous class inside a nested closure"() {
        given: "the nested closure supplies the enclosing instance the static method has not got"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.beans.factory.config.BeanFactoryPostProcessor
            import org.springframework.beans.factory.config.ConfigurableListableBeanFactory

            @GrailsBeans
            @AutoConfiguration
            class StaticNestedAnonymousBeans {
                def beans = {
                    bean('bfpp', BeanFactoryPostProcessor).staticMethod() {
                        List<BeanFactoryPostProcessor> made = ['x'].collect { String tag ->
                            new BeanFactoryPostProcessor() {
                                void postProcessBeanFactory(ConfigurableListableBeanFactory bf) { }
                            }
                        }
                        made[0]
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then: "rejected only when the anonymous class is written directly in the lifted body"
        noExceptionThrown()
        compiled.getDeclaredMethod('bfpp') != null
    }

    @Unroll
    def "group survives @CompileStatic on #hostKind"() {
        given: "every in-tree plugin descriptor is statically compiled, so this is the case that matters"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class StaticGroup${fixture} ${extendsClause} {
                def beans = {
                    group('extras').conditionalOnProperty('probe.enabled') {
                        bean('greeting', String) { 'hello'.toUpperCase() }
                    }
                }
            }
        """

        when:
        compile(source)

        then: """statically compiling the nested class before Groovy adds its inner-class MOP methods
                 fails class generation with a GroovyBugError, so the pass is deferred to
                 INSTRUCTION_SELECTION - after those methods exist"""
        noExceptionThrown()

        where:
        hostKind            | fixture  | extendsClause
        'a plain host'      | 'Plain'  | ''
        'a plugin descriptor' | 'GrailsPlugin' | 'extends Plugin'
    }

    def "a group's bodies really are statically compiled, not silently left dynamic"() {
        given: "a body that only type-checks dynamically"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class StaticGroupBodyBeans {
                def beans = {
                    group('extras') {
                        bean('greeting', String) { 'hello'.noSuchMethodAnywhere() }
                    }
                }
            }
        '''

        when:
        compile(source)

        then: "deferring the pass must not amount to skipping it"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('noSuchMethodAnywhere')
    }

    @Unroll
    def "duplicate bean names are rejected for #description too"() {
        given: "shared-name validation has to read the same head processBeanStatement does"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface DupIface { }
            class DupImplA implements DupIface { }
            class DupImplB implements DupIface { }

            @GrailsBeans
            @AutoConfiguration
            class DuplicateNameFixture${fixture} {
                static final String NAME = 'dup'
                def beans = {
                    ${declarations}
                }
            }
        """

        when:
        compile(source)

        then: "without a discriminating condition Spring keeps the first and drops the rest"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is already used as the Spring bean name of another bean(...) statement')

        where:
        description                     | fixture  | declarations
        'the implementation form'       | 'Impl'   | "bean('dup', DupIface, DupImplA)\n                    bean('dup', DupIface, DupImplB)"
        'a constant name'               | 'Const'  | "bean(NAME, String) { 'a' }\n                    bean(NAME, String) { 'b' }"
        'a literal name'                | 'Literal'| "bean('dup', String) { 'a' }\n                    bean('dup', String) { 'b' }"
    }

    def "an anonymous class on a plugin descriptor cannot reach a member that moved to the sibling"() {
        given: "the member compiles onto the sibling; the anonymous class stays homed on the descriptor"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface MovedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class MovedMemberGrailsPlugin extends Plugin {
                def beans = {
                    method('suffix', String) { '!' }

                    bean('greeter', MovedGreeter) {
                        new MovedGreeter() { String greet() { 'hello' + suffix() } }
                    }
                }
            }
        '''

        when:
        compile(source)

        then: "rejected here rather than as a NoSuchFieldError inside a running application"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('keeps the plugin descriptor as its outer class')
        e.message.contains('suffix()')
    }

    def "an anonymous class on a plugin descriptor that reaches nothing outside itself is fine"() {
        given: "the shape that works, and must not be caught by the check above"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface SelfContainedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class SelfContainedGrailsPlugin extends Plugin {
                def beans = {
                    method('suffix', String) { '!' }

                    bean('greeter', SelfContainedGreeter) {
                        new SelfContainedGreeter() {
                            String greet() { own() }
                            private String own() { 'hello' }
                        }
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)

        then: "its own methods, and anything it inherits, resolve on the anonymous class itself"
        noExceptionThrown()
        compiled != null
    }

    def "the same reference on a non-plugin host is left alone, because nothing moved"() {
        given: "members and the anonymous class share a home here, so the reference resolves"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface HomedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class HomedMemberBeans {
                def beans = {
                    method('suffix', String) { '!' }

                    bean('greeter', HomedGreeter) {
                        new HomedGreeter() { String greet() { 'hello' + suffix() } }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def fixture = loader.loadClass('HomedMemberBeans').getDeclaredConstructor().newInstance()

        expect:
        fixture.greeter().greet() == 'hello!'
    }

    def "an anonymous class on a plugin descriptor cannot reach a moved accessor read as a property either"() {
        given: "method('getSuffix') moves; 'suffix' in the body is the same reference by another spelling"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface MovedAccessorGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class MovedAccessorGrailsPlugin extends Plugin {
                def beans = {
                    method('getSuffix', String) { '!' }

                    bean('greeter', MovedAccessorGreeter) {
                        new MovedAccessorGreeter() { String greet() { 'hello' + suffix } }
                    }
                }
            }
        '''

        when:
        compile(source)

        then: "comparing raw names alone would let this through to a NoSuchFieldError"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('keeps the plugin descriptor as its outer class')
        e.message.contains('"suffix"')
    }

    @Unroll
    def "an anonymous class in a group(...) body cannot reach #description, on #hostKind"() {
        given: "a group compiles to a static nested class - there is no enclosing instance behind it at all"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${hostMember}
                    group('extras') {
                        ${groupMember}
                        bean('greeter', ${fixture}Greeter) {
                            new ${fixture}Greeter() { String greet() { 'hello' + suffix() } }
                        }
                    }
                }
            }
        """

        when:
        compile(source)

        then: "rejected here rather than as a NoSuchFieldError inside a running application"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('nothing outside the anonymous class is in reach')
        e.message.contains('suffix()')

        where:
        description                | hostKind             | fixture      | suffixClass   | extendsClause    | hostMember                        | groupMember
        'a group-level member'     | 'a plain host'       | 'GroupOwn'   | 'Beans'       | ''               | ''                                | "method('suffix', String) { '!' }"
        'a host-level member'      | 'a plain host'       | 'GroupHost'  | 'Beans'       | ''               | "method('suffix', String) { '!' }" | ''
        'a group-level member'     | 'a plugin descriptor'| 'GroupOwn'   | 'GrailsPlugin'| 'extends Plugin' | ''                                | "method('suffix', String) { '!' }"
        'a host-level member'      | 'a plugin descriptor'| 'GroupHost'  | 'GrailsPlugin'| 'extends Plugin' | "method('suffix', String) { '!' }" | ''
    }

    @Unroll
    def "an anonymous class cannot reach a moved member spelled #spelling either"() {
        given: "every spelling of the same unreachable reference, not just the bare implicit-this one"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        ${declaration}

                        bean('greeter', ${fixture}Greeter) {
                            new ${fixture}Greeter() { String greet() { 'hello' + ${reference} } }
                        }
                    ${close}
                }
            }
        """

        when:
        compile(source)

        then: "rejected here rather than as a NoSuchFieldError inside a running application"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('does not resolve on this anonymous')

        where:
        spelling                              | fixture    | suffixClass    | extendsClause    | open                | close | declaration                        | reference
        'this.suffix() on a descriptor'       | 'SpellA'   | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | "method('suffix', String) { '!' }" | 'this.suffix()'
        'this.suffix on a descriptor'         | 'SpellB'   | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | "method('getSuffix', String) { '!' }" | 'this.suffix'
        'this.suffix() in a group'            | 'SpellC'   | 'Beans'        | ''               | "group('extras') {" | '}'   | "method('suffix', String) { '!' }" | 'this.suffix()'
        'getSuffix() against a moved field'   | 'SpellD'   | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | "field('suffix', String)"          | 'getSuffix()'
        'suffix against a moved getSuffix'    | 'SpellE'   | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | "method('getSuffix', String) { '!' }" | 'suffix'
    }

    @Unroll
    def "a reference the anonymous class can resolve itself is left alone: #control"() {
        given: "the same names, reachable - none of these may be rejected"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }
            ${extraTypes}

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}GrailsPlugin extends Plugin {
                def beans = {
                    ${declaration}

                    bean('greeter', ${fixture}Greeter) {
                        ${prelude}
                        ${construction}
                    }
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect:
        loader.loadClass("${fixture}AutoConfiguration").getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where:
        control                                   | fixture   | extraTypes                                             | declaration                             | prelude                    | construction
        'this.own() is the class\'s own method'   | 'CtlA'    | ''                                                     | "method('own', String) { 'moved' }"     | ''                         | "new CtlAGreeter() { String greet() { this.own() }\n                                          private String own() { 'hello' } }"
        'this.name resolves to its own getName()' | 'CtlB'    | ''                                                     | "method('getName', String) { 'moved' }" | ''                         | "new CtlBGreeter() { String greet() { this.name }\n                                          String getName() { 'hello' } }"
        'the property belongs to another object'  | 'CtlC'    | "class CtlCHolder { String suffix = 'hello' }"          | "method('suffix', String) { 'moved' }"  | 'CtlCHolder h = new CtlCHolder()' | "new CtlCGreeter() { String greet() { h.suffix } }"
        'the accessor is inherited'               | 'CtlD'    | "abstract class CtlDBase implements CtlDGreeter { String getTag() { 'hello' } }" | "method('tag', String) { 'moved' }" | '' | "new CtlDBase() { String greet() { tag } }"
    }

    @Unroll
    def "an anonymous class cannot reach outward from a field initializer either, #hostKind"() {
        given: "the Verifier folds an initializer into the constructor at class generation, long after this"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        method('suffix', String) { '!' }

                        bean('greeter', ${fixture}Greeter) {
                            new ${fixture}Greeter() {
                                String s = suffix()
                                String greet() { 'hello' + s }
                            }
                        }
                    ${close}
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('does not resolve on this anonymous')

        where:
        hostKind               | fixture    | suffixClass    | extendsClause    | open                | close
        'on a descriptor'      | 'InitA'    | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''
        'in a group'           | 'InitB'    | 'Beans'        | ''               | "group('extras') {" | '}'
    }

    def "a field initializer that resolves on the anonymous class itself is left alone"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface InitOwnGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class InitOwnGrailsPlugin extends Plugin {
                def beans = {
                    method('suffix', String) { 'moved' }

                    bean('greeter', InitOwnGreeter) {
                        new InitOwnGreeter() {
                            String s = own()
                            String greet() { s }
                            private String own() { 'hello' }
                        }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect:
        loader.loadClass('InitOwnAutoConfiguration').getDeclaredConstructor().newInstance().greeter().greet() == 'hello'
    }

    @Unroll
    def "an anonymous class cannot reach #target either, #hostKind"() {
        given: "the lift retypes the enclosing-instance field, so nothing behind it survives"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                ${hostMember}
                def beans = {
                    bean('greeter', ${fixture}Greeter) {
                        new ${fixture}Greeter() { String greet() { 'hello' + ${reference} } }
                    }
                }
            }
        """

        when:
        compile(source)

        then: "a descriptor member is as unreachable as a moved one - this\$0 is typed as the sibling"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('does not resolve on this anonymous')

        where:
        target                                  | hostKind          | fixture   | suffixClass    | extendsClause    | hostMember                   | reference
        'a method the descriptor declares'      | 'a descriptor'    | 'ReachA'  | 'GrailsPlugin' | 'extends Plugin' | "String ownMethod() { '!' }" | 'ownMethod()'
        'a field the descriptor declares'       | 'a descriptor'    | 'ReachB'  | 'GrailsPlugin' | 'extends Plugin' | "String ownField = '!'"      | 'ownField'
        'a method inherited from Plugin'        | 'a descriptor'    | 'ReachC'  | 'GrailsPlugin' | 'extends Plugin' | ''                           | 'String.valueOf(getPluginManager())'
        'a property inherited from Plugin'      | 'a descriptor'    | 'ReachD'  | 'GrailsPlugin' | 'extends Plugin' | ''                           | 'String.valueOf(grailsApplication)'
    }

    @Unroll
    def "an anonymous class may still use #usable, #hostKind"() {
        given: "these resolve against the instance itself and never fetch the enclosing instance"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }
            ${extraTypes}

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        ${declaration}
                        bean('greeter', ${fixture}Greeter) {
                            ${prelude}
                            ${construction}
                        }
                    ${close}
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect: "none of these may be reported"
        loader.loadClass(owner).getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where:
        usable                             | hostKind        | fixture  | suffixClass    | extendsClause    | extraTypes | open              | close | declaration                            | prelude                   | construction | owner
        'a captured local'                 | 'in a group'    | 'UseA'   | 'Beans'        | ''               | ''         | "group('extras') {" | '}' | "method('suffix', String) { 'moved' }" | "String suffix = 'hello'" | "new UseAGreeter() { String greet() { suffix } }" | 'UseABeans$ExtrasConfiguration'
        'a captured local'                 | 'on a descriptor' | 'UseB' | 'GrailsPlugin' | 'extends Plugin' | ''         | ''                | ''    | "method('suffix', String) { 'moved' }" | "String suffix = 'hello'" | "new UseBGreeter() { String greet() { suffix } }" | 'UseBAutoConfiguration'
        'println and with'                 | 'on a descriptor' | 'UseC' | 'GrailsPlugin' | 'extends Plugin' | ''         | ''                | ''    | ''                                     | ''                        | "new UseCGreeter() { String greet() { println 'noise'; 'hello'.with { String s -> s } } }" | 'UseCAutoConfiguration'
        'identity'                         | 'in a group'    | 'UseD'   | 'Beans'        | ''               | ''         | "group('extras') {" | '}' | ''                                     | ''                        | "new UseDGreeter() { String greet() { identity { 'hello' } } }" | 'UseDBeans$ExtrasConfiguration'
        'its own methodMissing'            | 'on a descriptor' | 'UseE' | 'GrailsPlugin' | 'extends Plugin' | ''         | ''                | ''    | "method('suffix', String) { '!' }"     | ''                        | "new UseEGreeter() { String greet() { 'hello' + anythingAtAll() }\n                                          def methodMissing(String m, a) { '' } }" | 'UseEAutoConfiguration'
        'a property of another object'     | 'in a group'    | 'UseF'   | 'Beans'        | ''               | "class UseFHolder { String suffix = 'hello' }" | "group('extras') {" | '}' | "method('suffix', String) { 'moved' }" | 'UseFHolder h = new UseFHolder()' | "new UseFGreeter() { String greet() { h.suffix } }" | 'UseFBeans$ExtrasConfiguration'
    }

    @Unroll
    def "an anonymous class in a closure parameter default is repaired too, #hostKind"() {
        given: "a parameter default comes across with the parameter, so the lift has to reach it"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        ${declaration}
                        bean('greeter', ${fixture}Greeter) { ${beanParam} }
                    ${close}
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> generated = loader.loadClass(owner)

        expect: "class generation dies with a GroovyBugError when the default is never visited"
        generated.declaredMethods.find { it.name == 'greeter' && it.parameterCount == 0 }
                .invoke(generated.getDeclaredConstructor().newInstance()).greet() == 'defaulted'

        where:
        hostKind              | fixture      | suffixClass    | extendsClause    | open                | close | declaration | beanParam | owner
        'on a plain host'     | 'ParamDefA'  | 'Beans'        | ''               | ''                  | ''    | ''          | "ParamDefAGreeter f = new ParamDefAGreeter() { String greet() { 'defaulted' } } -> f" | 'ParamDefABeans'
        'on a descriptor'     | 'ParamDefB'  | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | ''          | "ParamDefBGreeter f = new ParamDefBGreeter() { String greet() { 'defaulted' } } -> f" | 'ParamDefBAutoConfiguration'
        'in a group'          | 'ParamDefC'  | 'Beans'        | ''               | "group('extras') {" | '}'   | ''          | "ParamDefCGreeter f = new ParamDefCGreeter() { String greet() { 'defaulted' } } -> f" | 'ParamDefCBeans\$ExtrasConfiguration'
    }

    @Unroll
    def "the reach check follows the lift: #shape"() {
        given: "wherever the lift repairs a class, this has to be able to see it"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        method('suffix', String) { '!' }
                        bean('greeter', ${fixture}Greeter) { ${declaration} }
                    ${close}
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('does not resolve on this anonymous')

        where:
        shape                                          | fixture   | suffixClass    | extendsClause    | open                | close | declaration
        'a class in a parameter default, descriptor'   | 'DeepA'   | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | "DeepAGreeter f = new DeepAGreeter() { String greet() { 'hello' + suffix() } } -> f"
        'a class nested in another, in a group'        | 'DeepB'   | 'Beans'        | ''               | "group('extras') {" | '}'   | "new DeepBGreeter() { String greet() { DeepBGreeter d = new DeepBGreeter() { String greet() { 'hello' + suffix() } }\n                                d.greet() } }"
        'a class nested in another, on a descriptor'   | 'DeepC'   | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | "new DeepCGreeter() { String greet() { DeepCGreeter d = new DeepCGreeter() { String greet() { 'hello' + suffix() } }\n                                d.greet() } }"
    }

    def "a nested anonymous class may still reach the one it is nested inside"() {
        given: "its own enclosing instance was never retyped - it holds the outer anonymous class"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface DeepOwnGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class DeepOwnBeans {
                def beans = {
                    group('extras') {
                        method('suffix', String) { 'moved' }

                        bean('greeter', DeepOwnGreeter) {
                            new DeepOwnGreeter() {
                                String greet() {
                                    DeepOwnGreeter deep = new DeepOwnGreeter() {
                                        String greet() { outerHelper() }
                                    }
                                    deep.greet()
                                }
                                String outerHelper() { 'hello' }
                            }
                        }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect:
        loader.loadClass('DeepOwnBeans$ExtrasConfiguration')
                .getDeclaredConstructor().newInstance().greeter().greet() == 'hello'
    }

    @Unroll
    def "the reach check does not descend into a closure in the class body: #shape"() {
        given: "a closure's resolve strategy and delegate are runtime facts - a delegate may answer this"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }
            ${extraTypes}

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        bean('greeter', ${fixture}Greeter) { ${construction} }
                    ${close}
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect: "rejecting these would break working code, the regression this check must not become"
        loader.loadClass(owner).getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where:
        shape                            | fixture  | suffixClass    | extendsClause    | extraTypes | open                | close | construction | owner
        'with { } in a group'            | 'DelA'   | 'Beans'        | ''               | ''         | "group('extras') {" | '}'   | "new DelAGreeter() { String greet() { 'hello'.with { toLowerCase() } } }" | 'DelABeans$ExtrasConfiguration'
        'tap { } on a descriptor'        | 'DelB'   | 'GrailsPlugin' | 'extends Plugin' | ''         | ''                  | ''    | "new DelBGreeter() { String greet() { new StringBuilder().tap { append('hello') }.toString() } }" | 'DelBAutoConfiguration'
    }

    def "this-qualified and bare spellings of an inherited field agree"() {
        given: "getFields() is declared fields only, so the inherited ones have to be added by hand"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface InheritedFieldGreeter { String greet() }
            abstract class InheritedFieldBase implements InheritedFieldGreeter {
                protected String tag = 'hello'
            }

            @GrailsBeans
            @AutoConfiguration
            class InheritedFieldGrailsPlugin extends Plugin {
                def beans = {
                    bean('qualified', InheritedFieldGreeter) {
                        new InheritedFieldBase() { String greet() { this.tag } }
                    }

                    bean('bare', InheritedFieldGreeter) {
                        new InheritedFieldBase() { String greet() { tag } }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def sibling = loader.loadClass('InheritedFieldAutoConfiguration').getDeclaredConstructor().newInstance()

        expect:
        sibling.qualified().greet() == 'hello'
        sibling.bare().greet() == 'hello'
    }

    @Unroll
    def "the reachable set follows what the runtime answers: #usable"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }
            ${extraTypes}

            @GrailsBeans
            ${staticAnnotation}
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                ${hostMembers}
                def beans = {
                    ${open}
                        bean('greeter', ${fixture}Greeter) { ${construction} }
                    ${close}
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect: "none of these ever reads the enclosing instance, so none may be reported"
        loader.loadClass(owner).getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where:
        usable                                           | fixture | suffixClass    | extendsClause    | staticAnnotation | hostMembers | extraTypes | open                | close | construction | owner
        'an extension method on a collection receiver'   | 'ExtA'  | 'Beans'        | ''               | ''               | ''          | 'abstract class ExtAList extends ArrayList<String> implements ExtAGreeter {}' | "group('extras') {" | '}' | "new ExtAList() { String greet() { add('hel'); add('lo'); join('') } }" | 'ExtABeans$ExtrasConfiguration'
        'a static member of a @CompileStatic descriptor' | 'ExtB'  | 'GrailsPlugin' | 'extends Plugin' | '@CompileStatic' | "static final String SUFFIX = ''\n                static String helper() { 'hello' }" | '' | '' | '' | "new ExtBGreeter() { String greet() { helper() + SUFFIX } }" | 'ExtBAutoConfiguration'
    }

    def "a static member of a DYNAMIC host is still out of reach, and the error says how to qualify it"() {
        given: "without @CompileStatic the same reference goes through the enclosing instance"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface DynStaticGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class DynStaticGrailsPlugin extends Plugin {
                static String helper() { 'hello' }

                def beans = {
                    bean('greeter', DynStaticGreeter) {
                        new DynStaticGreeter() { String greet() { helper() } }
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('static member of an enclosing class')
    }

    def "a precompiled superclass declaring getProperty does not exempt its subclass"() {
        given: "invokeMethod/getProperty became GroovyObject defaults in Groovy 3, so a class from a\n                library built before that declares both on every type"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface InheritedAnyGreeter { String greet() }
            abstract class InheritedAnyBase extends Properties implements InheritedAnyGreeter {}

            @GrailsBeans
            @AutoConfiguration
            class InheritedAnyGrailsPlugin extends Plugin {
                def beans = {
                    method('suffix', String) { '!' }

                    bean('greeter', InheritedAnyGreeter) {
                        new InheritedAnyBase() { String greet() { 'hello' + suffix() } }
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('does not resolve on this anonymous')
    }

    @Unroll
    def "a class that really does answer anything is exempt: #shape"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }
            ${extraTypes}

            @GrailsBeans
            @AutoConfiguration
            class ${fixture}GrailsPlugin extends Plugin {
                def beans = {
                    method('suffix', String) { '!' }

                    bean('greeter', ${fixture}Greeter) { ${construction} }
                }
            }
        """

        when:
        compile(source)

        then: "written here, in source this unit compiles - which is what getModule() tells apart"
        noExceptionThrown()

        where:
        shape                                             | fixture | extraTypes | construction
        'the anonymous class writes its own getProperty'  | 'AnyB'  | ''         | "new AnyBGreeter() { String greet() { 'hello' + suffix() }\n                            def getProperty(String n) { '' } }"
        'a same-unit superclass writes invokeMethod'       | 'AnyC'  | "abstract class AnyCBase implements AnyCGreeter { Object invokeMethod(String n, Object a) { '' } }" | "new AnyCBase() { String greet() { 'hello' + suffix() } }"
    }

    def "a @CompileStatic host reaches its statics from inside a group too"() {
        given: "a group's static compilation is deferred, so the two paths could drift"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface GroupStaticGreeter { String greet() }

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class GroupStaticBeans {
                static final String SUFFIX = ''
                static String helper() { 'hello' }

                def beans = {
                    group('extras') {
                        bean('greeter', GroupStaticGreeter) {
                            new GroupStaticGreeter() { String greet() { helper() + SUFFIX } }
                        }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect:
        loader.loadClass('GroupStaticBeans$ExtrasConfiguration')
                .getDeclaredConstructor().newInstance().greeter().greet() == 'hello'
    }

    def "@CompileStatic(TypeCheckingMode.SKIP) is a dynamic host, so its statics are out of reach"() {
        given: "what @CompileDynamic expands to - identical annotation, dynamic bytecode"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import groovy.transform.TypeCheckingMode
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface SkippedGreeter { String greet() }

            @GrailsBeans
            @CompileStatic(TypeCheckingMode.SKIP)
            @AutoConfiguration
            class SkippedGrailsPlugin extends Plugin {
                static String helper() { 'hello' }

                def beans = {
                    bean('greeter', SkippedGreeter) {
                        new SkippedGreeter() { String greet() { helper() } }
                    }
                }
            }
        '''

        when:
        compile(source)

        then: "uncaught it is the NoSuchFieldError this check exists to turn into a compile error"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('static member of an enclosing class')
    }

    def "an extension method of a receiver the anonymous class is not is still out of reach"() {
        given: "every DGM name regardless of receiver would let a moved getText through as text"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface UnrelatedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class UnrelatedGrailsPlugin extends Plugin {
                def beans = {
                    method('getText', String) { 'moved' }

                    bean('greeter', UnrelatedGreeter) {
                        new UnrelatedGreeter() { String greet() { text } }
                    }
                }
            }
        '''

        when:
        compile(source)

        then: "DGM declares getText on File/URL/Reader, none of which this class is"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('"text"')
    }

    @Unroll
    def "the static-compilation mode is read per body, so #shape reaches the enclosing statics"() {
        given: "Groovy reads @CompileStatic off the METHOD of an inner class whatever the class says"
        String source = perBodySource(fixture, hostAnnotation, methodAnnotation)

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect:
        loader.loadClass("${fixture}AutoConfiguration")
                .getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where:
        shape                                     | fixture    | hostAnnotation   | methodAnnotation
        'a @CompileStatic method of a dynamic host' | 'PerBodyB' | ''             | '@CompileStatic'
        'an unannotated method of a static host'    | 'PerBodyC' | '@CompileStatic' | ''
    }

    @Unroll
    def "the static-compilation mode is read per body, so #shape cannot reach them"() {
        given:
        String source = perBodySource(fixture, hostAnnotation, methodAnnotation)

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('static member of an enclosing class')

        where:
        shape                                        | fixture    | hostAnnotation   | methodAnnotation
        'a @CompileDynamic method of a static host'  | 'PerBodyA' | '@CompileStatic' | '@CompileDynamic'
        'an unannotated method of a dynamic host'    | 'PerBodyD' | ''               | ''
    }

    private static String perBodySource(String fixture, String hostAnnotation, String methodAnnotation) {
        """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileDynamic
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            ${hostAnnotation}
            @AutoConfiguration
            class ${fixture}GrailsPlugin extends Plugin {
                static String helper() { 'hello' }

                def beans = {
                    bean('greeter', ${fixture}Greeter) {
                        new ${fixture}Greeter() { ${methodAnnotation} String greet() { helper() } }
                    }
                }
            }
        """
    }

    @Unroll
    def "nested anonymous methods reach enclosing statics: #hostMode host, #methodModes, group=#grouped"() {
        given:
        String source = nestedPerBodySource(hostMode, methodModes, grouped)
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        MultipleCompilationErrorsException rejected = null
        String greeting = null

        when:
        try {
            loader.parseClass(source)
            String owner = 'NestedModesAutoConfiguration' + (grouped ? '$ExtrasConfiguration' : '')
            greeting = loader.loadClass(owner).getDeclaredConstructor().newInstance().greeter().greet()
        } catch (MultipleCompilationErrorsException e) {
            rejected = e
        }

        then:
        if (reachable) {
            assert rejected == null
            assert greeting == 'hello'
        } else {
            assert rejected != null
            assert rejected.message.contains('static member of an enclosing class')
        }

        cleanup:
        loader.close()

        where:
        hostMode | methodModes                     | grouped | reachable
        'plain'  | ['static', 'static']            | false   | false
        'plain'  | ['static', 'static']            | true    | false
        'skip'   | ['static', 'static']            | false   | false
        'plain'  | ['plain', 'static']             | false   | true
        'plain'  | ['plain', 'static']             | true    | true
        'skip'   | ['plain', 'static']             | false   | true
        'plain'  | ['plain', 'plain', 'static']    | false   | true
        'plain'  | ['static', 'plain', 'static']   | false   | false
        'plain'  | ['static', 'plain']             | false   | false
        'plain'  | ['static', 'dynamic']           | false   | false
        'static' | ['static', 'plain']             | false   | true
        'static' | ['static', 'static']            | false   | true
        'static' | ['static', 'dynamic']           | false   | false
        'static' | ['dynamic', 'plain']            | false   | false
        'static' | ['dynamic', 'plain']            | true    | false
        'static' | ['dynamic', 'static']           | false   | false
        'static' | ['skip', 'static']              | false   | false
        'static' | ['plain', 'dynamic']            | false   | false
        'static' | ['plain', 'plain']              | false   | true
        'plain'  | ['plain', 'plain']              | false   | false
        'static' | ['dynamic', 'static', 'static'] | false   | false
        'static' | ['plain', 'dynamic', 'static']  | false   | false
    }

    private static String nestedPerBodySource(String hostMode, List<String> methodModes, boolean grouped) {
        Map<String, String> annotations = [
                plain: '', static: '@CompileStatic', dynamic: '@CompileDynamic',
                skip: '@CompileStatic(TypeCheckingMode.SKIP)'
        ]
        String body = 'helper()'
        for (String mode : methodModes.reverse()) {
            body = "new NestedModesGreeter() { ${annotations[mode]} String greet() { ${body} } }.greet()"
        }
        // The outermost instance is the bean; only the nested instances are invoked by its body.
        body = body.substring(0, body.length() - '.greet()'.length())
        """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileDynamic
            import groovy.transform.CompileStatic
            import groovy.transform.TypeCheckingMode
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface NestedModesGreeter { String greet() }

            @GrailsBeans
            ${annotations[hostMode]}
            @AutoConfiguration
            class NestedModesGrailsPlugin extends Plugin {
                static String helper() { 'hello' }

                def beans = {
                    ${grouped ? "group('extras') {" : ''}
                    bean('greeter', NestedModesGreeter) { ${body} }
                    ${grouped ? '}' : ''}
                }
            }
        """
    }

    def "an anonymous class in a group(...) body that reaches nothing outside itself is fine"() {
        given: "the shape that works, and must not be caught by the check above"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface GroupSelfContainedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class GroupSelfContainedBeans {
                def beans = {
                    group('extras') {
                        method('suffix', String) { '!' }

                        bean('greeter', GroupSelfContainedGreeter) {
                            new GroupSelfContainedGreeter() {
                                String greet() { own() }
                                private String own() { 'hello' }
                            }
                        }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def group = loader.loadClass('GroupSelfContainedBeans$ExtrasConfiguration')

        expect:
        group.getDeclaredConstructor().newInstance().greeter().greet() == 'hello'
    }

    def "a captured local reaches an anonymous class in a group(...) body, which is what the error suggests"() {
        given: "the way out the message names - a local is copied into the class, not reached through an enclosing instance"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface GroupCapturedGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class GroupCapturedBeans {
                def beans = {
                    group('extras') {
                        bean('greeter', GroupCapturedGreeter) {
                            String suffix = '!'
                            new GroupCapturedGreeter() { String greet() { 'hello' + suffix } }
                        }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def group = loader.loadClass('GroupCapturedBeans$ExtrasConfiguration')

        expect:
        group.getDeclaredConstructor().newInstance().greeter().greet() == 'hello!'
    }

    private Class<?> compile() {
        compile(FIXTURE)
    }

    private Class<?> compile(String source) {
        new GroovyClassLoader(getClass().classLoader).parseClass(source)
    }

    def "compiles a plain bean() call into a public @Bean factory method"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('greeting')

        then:
        method.returnType == String
        method.isAnnotationPresent(Bean)
        method.getAnnotation(Bean).value() == ['greeting'] as String[]

        and: "the closure body became the real method body"
        fixtureBeans.getDeclaredConstructor().newInstance().greeting() == 'hello'
    }

    def "bean(Type) with no explicit name derives the JavaBeans-conventional property name, including for acronym-prefixed types"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class DecapitalizeFixtureBeans {
                def beans = {
                    bean(String) {
                        'unnamed'
                    }

                    bean(URLHelper) {
                        new URLHelper()
                    }
                }
            }

            class URLHelper { }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "an ordinary type name is decapitalized the usual way"
        fixtureBeans.getDeclaredMethod('string') != null

        and: "a type whose name starts with two-or-more uppercase letters (an acronym) is left as-is, " +
                "per java.beans.Introspector.decapitalize's convention - not naively lowercased to uRLHelper"
        fixtureBeans.getDeclaredMethod('URLHelper') != null
    }

    private static final String UNIT_TEST_TRAIT_STUB = '''
        package org.grails.testing

        interface GrailsUnitTest { }
    '''

    def "a unit test's beans compile onto a nested BeansConfiguration class, not the test"() {
        given: "a class implementing the testing support's trait, stood in for here"
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class ReportFixtureSpec implements org.grails.testing.GrailsUnitTest {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }

                    bean(ReportFixtureHelper)

                    bean('consumer', ReportFixtureConsumer) { ReportFixtureHelper helper ->
                    }
                }
            }

            class ReportFixtureHelper { }

            class ReportFixtureConsumer {
                final ReportFixtureHelper helper

                ReportFixtureConsumer(ReportFixtureHelper helper) {
                    this.helper = helper
                }
            }
        '''

        when:
        Class<?> test = loader.parseClass(source)
        Class<?> configuration = loader.loadClass('ReportFixtureSpec$BeansConfiguration')
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(configuration)
        context.refresh()

        then: "the test is left without the block and without bean methods"
        !test.declaredFields*.name.contains('beans')
        !test.declaredMethods.any { it.isAnnotationPresent(Bean) }

        and: "they are on a static nested configuration class Spring need not proxy"
        configuration.enclosingClass == test
        Modifier.isStatic(configuration.modifiers)
        !configuration.getAnnotation(Configuration).proxyBeanMethods()

        and: "which is an ordinary configuration source"
        context.getBean('greeting') == 'hello'
        context.getBean('consumer').helper.is(context.getBean('reportFixtureHelper'))

        cleanup:
        context?.close()
    }

    def "a test inheriting the unit test trait from a base class counts as a unit test"() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans

            abstract class BaseFixtureSpec implements org.grails.testing.GrailsUnitTest { }

            @GrailsBeans
            class InheritingFixtureSpec extends BaseFixtureSpec {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        loader.parseClass(source)

        then:
        loader.loadClass('InheritingFixtureSpec$BeansConfiguration').getDeclaredMethod('greeting') != null
    }

    def "a Spock specification's beans closure is taken back from the method Spock moved it into"() {
        given: "Spock compiles a spec's field initializers into a method before this transformation runs"
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class SpockFixtureSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                String other = 'kept'

                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> spec = loader.parseClass(source)
        Class<?> configuration = loader.loadClass('SpockFixtureSpec$BeansConfiguration')
        def instance = spec.getDeclaredConstructor().newInstance()
        instance.invokeMethod('$spock_initializeFields', null)

        then: "the beans were compiled"
        configuration.getDeclaredMethod('greeting').getAnnotation(Bean).value() == ['greeting'] as String[]

        and: "the field is gone, and the rest of Spock's initializer method still runs"
        !spec.declaredFields*.name.contains('beans')
        instance.other == 'kept'
    }

    def "a Spock specification's @Shared beans block is reported, not dropped"() {
        given: "Spock renames a shared field and removes its property before this transformation runs"
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import spock.lang.Shared

            @GrailsBeans
            class SharedFixtureSpec extends spock.lang.Specification implements org.grails.testing.GrailsUnitTest {
                @Shared
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        loader.parseClass(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains("A unit test's 'beans' block cannot be @Shared")
        !e.message.contains("requires a 'beans' property")
    }

    def "a unit test that already declares a BeansConfiguration class is reported"() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class CollidingFixtureSpec implements org.grails.testing.GrailsUnitTest {
                static class BeansConfiguration { }

                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        loader.parseClass(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('CollidingFixtureSpec already declares a nested class named BeansConfiguration')
    }

    def "bean(Type) of a nested type derives the name from its simple name, as Class.getSimpleName() gives it"() {
        given:
        String source = '''
            import java.util.concurrent.ThreadPoolExecutor

            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class NestedTypeFixtureBeans {
                def beans = {
                    bean(NestedTypeOuter.Helper)
                    bean(ThreadPoolExecutor.AbortPolicy)
                }
            }

            class NestedTypeOuter {
                static class Helper { }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: 'a nested type compiled with it is named helper, not nestedTypeOuter$Helper'
        fixtureBeans.getDeclaredMethod('helper').getAnnotation(Bean).value() == ['helper'] as String[]

        and: "so is a nested type from a class already compiled"
        fixtureBeans.getDeclaredMethod('abortPolicy').getAnnotation(Bean).value() == ['abortPolicy'] as String[]
    }

    def "bean(Type) with no factory closure compiles to a method that constructs the declared type"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BodylessFixtureBeans {
                def beans = {
                    bean(Greeter)
                    bean('otherGreeter', Greeter)
                }
            }

            class Greeter {
                String greet() { 'hi' }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def derived = fixtureBeans.getDeclaredMethod('greeter')
        def named = fixtureBeans.getDeclaredMethod('otherGreeter')

        then: "the name is derived from the type, or taken from the explicit name"
        derived.getAnnotation(Bean).value() == ['greeter'] as String[]
        named.getAnnotation(Bean).value() == ['otherGreeter'] as String[]

        and: "both take no parameters and return a new instance of the declared type"
        derived.parameterCount == 0
        named.parameterCount == 0

        and:
        def instance = fixtureBeans.getDeclaredConstructor().newInstance()
        derived.invoke(instance).greet() == 'hi'
        !derived.invoke(instance).is(derived.invoke(instance))
    }

    def "bean(Type) with no factory closure still accepts chained qualifiers"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BodylessQualifiedFixtureBeans {
                def beans = {
                    bean(Widget).primary().lazy().conditionalOnMissingBean()
                }
            }

            class Widget { }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def method = fixtureBeans.getDeclaredMethod('widget')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Primary)
        method.isAnnotationPresent(Lazy)
        method.isAnnotationPresent(ConditionalOnMissingBean)
        method.parameterCount == 0
    }

    def "bean(Type) with no factory closure is rejected for a type that cannot be constructed"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UninstantiableFixtureBeans {
                def beans = {
                    bean(Runnable)
                }
            }
        '''

        when:
        compile(source)

        then:
        def e = thrown(Exception)
        e.message.contains('cannot be done for an interface or abstract class')
    }

    def "compiles conditionalOnMissingBean(...) into a @ConditionalOnMissingBean annotation"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('answer')

        then:
        method.returnType == Integer
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(ConditionalOnMissingBean)
        method.getAnnotation(ConditionalOnMissingBean).value() as List == [Integer]

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().answer() == 42
    }

    def "conditionalOnMissingBean(...) accepts the annotation's named attributes"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.SearchStrategy

            @GrailsBeans
            @AutoConfiguration
            class NamedAttributesFixture {
                def beans = {
                    bean('greeting', String).conditionalOnMissingBean(name: 'greeting', search: SearchStrategy.CURRENT) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def annotation = fixtureBeans.getDeclaredMethod('greeting').getAnnotation(ConditionalOnMissingBean)

        then:
        annotation.name() == ['greeting'] as String[]
        annotation.search() == SearchStrategy.CURRENT
        annotation.value().length == 0
    }

    def "conditionalOnMissingBean(...) accepts positional types mixed with named attributes"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.SearchStrategy

            @GrailsBeans
            @AutoConfiguration
            class MixedAttributesFixture {
                def beans = {
                    bean('greeting', CharSequence).conditionalOnMissingBean(CharSequence, search: SearchStrategy.CURRENT) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def annotation = fixtureBeans.getDeclaredMethod('greeting').getAnnotation(ConditionalOnMissingBean)

        then:
        annotation.value() as List == [CharSequence]
        annotation.search() == SearchStrategy.CURRENT
    }

    def "conditionalOnMissingBeanName(...) backs off by the bean's convention-derived name, stated once"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.SearchStrategy
            import org.springframework.context.MessageSource
            import org.springframework.context.support.StaticMessageSource

            @GrailsBeans
            @AutoConfiguration
            class DerivedNameConditionFixture {
                def beans = {
                    bean(MessageSource).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                        new StaticMessageSource()
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def method = fixtureBeans.getDeclaredMethod('messageSource')
        def annotation = method.getAnnotation(ConditionalOnMissingBean)

        then: "the derived bean name feeds both @Bean and the condition - one statement of truth"
        method.getAnnotation(Bean).value() == ['messageSource'] as String[]
        annotation.name() == ['messageSource'] as String[]
        annotation.search() == SearchStrategy.CURRENT
        annotation.value().length == 0
    }

    def "conditionalOnMissingBeanName() uses an explicitly-supplied bean name, even a non-identifier one"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ExplicitNameConditionFixture {
                def beans = {
                    bean('my-source', String).conditionalOnMissingBeanName() {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def annotation = fixtureBeans.getDeclaredMethod('string$0').getAnnotation(ConditionalOnMissingBean)

        then:
        annotation.name() == ['my-source'] as String[]
    }

    def "zero-argument conditionalOnMissingBean() compiles to a bare annotation, letting Spring infer the return type"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BareConditionFixture {
                def beans = {
                    bean('greeting', String).conditionalOnMissingBean() {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def annotation = fixtureBeans.getDeclaredMethod('greeting').getAnnotation(ConditionalOnMissingBean)

        then: "no members set - identical to writing bare @ConditionalOnMissingBean by hand"
        annotation.value().length == 0
        annotation.name().length == 0
        annotation.type().length == 0
    }

    def "compiles primary() into a @Primary annotation"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('primaryGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Primary)

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().primaryGreeting() == 'primary hello'
    }

    def "compiles lazy() into a @Lazy annotation"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('lazyGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Lazy)
        method.getAnnotation(Lazy).value()

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().lazyGreeting() == 'lazy hello'
    }

    def "compiles scope(...) into a @Scope annotation"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('scopedGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Scope)
        method.getAnnotation(Scope).value() == 'prototype'

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().scopedGreeting() == 'scoped hello'
    }

    def "chains primary(), lazy(), scope(...), and conditionalOnMissingBean(...) together on one bean"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('combinedGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Primary)
        method.isAnnotationPresent(Lazy)
        method.isAnnotationPresent(Scope)
        method.getAnnotation(Scope).value() == 'prototype'
        method.isAnnotationPresent(ConditionalOnMissingBean)
        method.getAnnotation(ConditionalOnMissingBean).value() as List == [String]

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().combinedGreeting() == 'combined hello'
    }

    def "compiles annotate(Type, attr: value) into that annotation with its members set"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('orderedGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Order)
        method.getAnnotation(Order).value() == 1

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().orderedGreeting() == 'ordered hello'
    }

    def "compiles annotate(Type) with no members into a bare annotation"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('webOnlyGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(ConditionalOnWebApplication)

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().webOnlyGreeting() == 'web hello'
    }

    def "chains multiple different annotate(...) calls alongside a named qualifier"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('multiAnnotatedGreeting')

        then:
        method.isAnnotationPresent(Bean)
        method.isAnnotationPresent(Primary)
        method.isAnnotationPresent(Order)
        method.getAnnotation(Order).value() == 2
        method.isAnnotationPresent(ConditionalOnWebApplication)

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().multiAnnotatedGreeting() == 'multi hello'
    }

    def "a non-identifier bean name combines with other qualifiers on the same bean"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.core.annotation.Order

            @GrailsBeans
            @AutoConfiguration
            class CombinedNamedFixture {
                def beans = {
                    bean('my-service', String).primary().annotate(Order, value: 1) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def method = fixtureBeans.getDeclaredMethod('string$0')

        then:
        method.isAnnotationPresent(Bean)
        method.getAnnotation(Bean).value() == ['my-service'] as String[]
        method.isAnnotationPresent(Primary)
        method.isAnnotationPresent(Order)
        method.getAnnotation(Order).value() == 1
    }

    def "a reserved-keyword bean name is a legal Spring bean name and gets a synthesized method name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class KeywordBeanNameFixture {
                def beans = {
                    bean('int', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "'int' can't be a Java method name, but it's a perfectly legal Spring bean name"
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['int'] as String[]
    }

    def "bean(...) with a non-identifier name falls back to a synthesized <type>\$N method name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class SynthesizedNameFixture {
                def beans = {
                    bean('my-service', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def method = fixtureBeans.getDeclaredMethod('string$0')

        then: "the @Bean annotation still carries the real (hyphenated) Spring bean name"
        method.isAnnotationPresent(Bean)
        method.getAnnotation(Bean).value() == ['my-service'] as String[]

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().'string$0'() == 'hello'
    }

    def "multiple beans of the same type with non-identifier names get distinct synthesized method names"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class MultipleSynthesizedNamesFixture {
                def beans = {
                    bean('my-service', String) {
                        'a'
                    }
                    bean('my-other-service', String) {
                        'b'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then:
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['my-service'] as String[]
        fixtureBeans.getDeclaredMethod('string$1').getAnnotation(Bean).value() == ['my-other-service'] as String[]
    }

    def "an arbitrary, not-even-identifier-like bean name also falls back to a synthesized method name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class WeirdNameFixture {
                def beans = {
                    bean('123 not valid!', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then:
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['123 not valid!'] as String[]
    }

    def "field(name, Type).annotate(...) declares a private annotated field"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def field = fixtureBeans.getDeclaredField('suffix')

        then:
        field.type == String
        Modifier.isPrivate(field.modifiers)
        field.isAnnotationPresent(Value)
        field.getAnnotation(Value).value() == '${greeting.suffix:!!!}'
    }

    def "field(...).value(key, default) builds the @Value placeholder, accepting a bare constant key"() {
        given: "keys given as a String literal, a BARE static-final constant reference (the shape a " +
                "directly-written annotation value rejects), and an empty default"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class ConfigKeys {
                static final String ENCODING_KEY = 'app.encoding'
            }

            @GrailsBeans
            @AutoConfiguration
            class ValueSugarFixture {
                def beans = {
                    field('encoding', String).value(ConfigKeys.ENCODING_KEY, 'UTF-8')
                    field('cacheSeconds', int).value('app.cache.seconds', '5')
                    field('defaultLocale', String).value('app.default.locale', '')

                    bean('greeting', String) {
                        encoding
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixtureBeans = loader.loadClass('ValueSugarFixture')

        then:
        fixtureBeans.getDeclaredField('encoding').getAnnotation(Value).value() == '${app.encoding:UTF-8}'
        fixtureBeans.getDeclaredField('cacheSeconds').getAnnotation(Value).value() == '${app.cache.seconds:5}'
        fixtureBeans.getDeclaredField('defaultLocale').getAnnotation(Value).value() == '${app.default.locale:}'
    }

    def "field(...).value(...) with a bare constant key folds under @CompileStatic on a Plugin subclass"() {
        given: "the exact shape that used to fail: the static compiler rewrites '+' into .plus() calls " +
                "before Groovy's annotation folding runs, so the placeholder must be folded at transform time"
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class StaticConfigKeys {
                static final String ENCODING_KEY = 'app.encoding'
            }

            @CompileStatic
            @GrailsBeans
            @AutoConfiguration
            class StaticValuePlugin extends Plugin {
                def beans = {
                    field('encoding', String).value(StaticConfigKeys.ENCODING_KEY, 'UTF-8')

                    bean('greeting', String) {
                        encoding
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> autoConfigClass = loader.loadClass('StaticValuePluginAutoConfiguration')

        then:
        autoConfigClass.getDeclaredField('encoding').getAnnotation(Value).value() == '${app.encoding:UTF-8}'
    }

    def "field(...).value(...) resolves a constant inherited from an interface in the same compilation unit"() {
        given: "the shape every grails.config.Settings key has, in a source unit that is still compiling"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface BaseSameUnitKeys {
                String ENCODING_KEY = 'app.encoding'
            }

            interface SameUnitKeys extends BaseSameUnitKeys {
            }

            @GrailsBeans
            @AutoConfiguration
            class InterfaceConstantFixture {
                def beans = {
                    field('encoding', String).value(SameUnitKeys.ENCODING_KEY, 'UTF-8')
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixture = loader.loadClass('InterfaceConstantFixture')

        then:
        fixture.getDeclaredField('encoding').getAnnotation(Value).value() == '${app.encoding:UTF-8}'
    }

    def "an unresolvable .value(...) constant on a same-unit owner is a located error, not an internal compiler error"() {
        given: "a typo against a constant declared in the same file, for which no loaded Class exists yet"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class SameFileKeys {
                public static final String ENCODING_KEY = 'app.encoding'
            }

            @GrailsBeans
            @AutoConfiguration
            class UnresolvableConstantFixture {
                def beans = {
                    field('encoding', String).value(SameFileKeys.NO_SUCH_KEY, 'UTF-8')
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('.value(...) arguments must be compile-time String constants')
    }

    def "an .annotate(...) attribute written as a concatenation folds under @CompileStatic"() {
        given: "the same shape .value(...) folds, which the static compiler would otherwise rewrite into .plus() calls"
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ConcatKeys {
                String LOCALE_RESOLVER = 'grails.i18n.locale.resolver'
            }

            @CompileStatic
            @GrailsBeans
            @AutoConfiguration
            class ConcatAnnotatePlugin extends Plugin {
                def beans = {
                    field('localeResolverType', String).annotate(Value, value: '${' + ConcatKeys.LOCALE_RESOLVER + ':session}')
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> autoConfigClass = loader.loadClass('ConcatAnnotatePluginAutoConfiguration')

        then:
        autoConfigClass.getDeclaredField('localeResolverType').getAnnotation(Value).value() ==
                '${grails.i18n.locale.resolver:session}'
    }

    def "the consumed beans property leaves no field behind for another member to compile against"() {
        given: "a class whose own method still reads beans after the transform has taken it"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class LeftoverFieldFixture {
                def beans = {
                    bean('greeting', String) { 'hello' }
                }

                def peek() {
                    beans
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)

        then: 'the backing field is gone from the class, not merely from its field list'
        fixture.declaredFields.every { it.name != 'beans' }

        when: 'the stale member is reached'
        fixture.getDeclaredConstructor().newInstance().peek()

        then: 'it fails as a missing Groovy property rather than a NoSuchFieldError'
        thrown(MissingPropertyException)
    }

    def "@TypeChecked on a Plugin subclass reaches the bean bodies lifted onto the generated sibling"() {
        given: "a body that only a type checker would reject"
        String source = '''
            import groovy.transform.TypeChecked
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @TypeChecked
            @GrailsBeans
            @AutoConfiguration
            class TypeCheckedPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        Integer notAnInteger = 'definitely a String'
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('Cannot assign')
    }

    def "a parameter-only bean closure constructs the declared type from its own parameters"() {
        given: "the parameters say what is injected; the constructor call is generated"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Qualifier
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class Dependency {
            }

            class Wired {
                Wired(List<String> names, @Qualifier('ignored') Dependency dependency, Integer count) { }
            }

            @GrailsBeans
            @AutoConfiguration
            class ParameterOnlyFixture {
                def beans = {
                    bean('wired', Wired) { List<String> names, @Qualifier('special') Dependency dependency, Integer count ->
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixture = loader.loadClass('ParameterOnlyFixture')
        def method = fixture.declaredMethods.find { it.name == 'wired' }

        then: "the closure's parameters became the method's, in the order written"
        method.parameterTypes*.simpleName == ['List', 'Dependency', 'Integer']
        method.genericParameterTypes[0].typeName == 'java.util.List<java.lang.String>'

        and: "the qualifier is the one written here, not the constructor's"
        method.parameters[1].getAnnotation(Qualifier).value() == 'special'

        and: "it is a @Bean under the declared name"
        method.getAnnotation(Bean).value() == ['wired'] as String[]
    }

    def "a parameter-only closure lets the compiler pick the constructor, so a second one changes nothing"() {
        given: "the shape that broke a previous design: a type with both a no-arg and an argument-taking constructor"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class Overloaded {
                String via

                Overloaded() { via = 'no-arg' }

                Overloaded(String value) { via = value }
            }

            @GrailsBeans
            @AutoConfiguration
            class OverloadedCtorFixture {
                def beans = {
                    bean('picked', Overloaded) { String value ->
                    }

                    bean('defaulted', Overloaded) {
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixture = loader.loadClass('OverloadedCtorFixture')
        def instance = fixture.getDeclaredConstructor().newInstance()

        then: "the parameter list selects the String constructor"
        fixture.getDeclaredMethod('picked', String).parameterCount == 1
        instance.picked('chosen').via == 'chosen'

        and: "and an empty parameter list selects the no-argument one, exactly as bodyless bean(Type) does"
        fixture.getDeclaredMethod('defaulted').parameterCount == 0
        instance.defaulted().via == 'no-arg'
    }

    @Unroll
    def "a synthesized construction that matches no constructor is reported against the statement: #description"() {
        given: "the ordinary failure of the bodyless and empty-body forms"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class NeedsString {
                NeedsString(String required) { }
            }

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class ConstructorMismatchFixture {
                def beans = {
                    $statement
                }
            }
        """

        when:
        compile(source)

        then: "a located type-checking error, not an internal compiler error at line -1"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('Cannot find matching constructor')

        and:
        !e.message.contains('line -1')
        !e.message.contains('BUG!')

        where:
        description                   | statement
        'empty body with parameters'  | 'bean(NeedsString) { Integer n ->\n                    }'
        'no closure at all'           | 'bean(NeedsString)'
    }

    def "a parameter-only bean closure is rejected for a type that cannot be constructed"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AbstractParameterOnlyFixture {
                def beans = {
                    bean('runnable', Runnable) { String ignored ->
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('cannot be done for an interface or abstract class')
    }

    @Unroll
    def "a constant declared on a Groovy class folds under @CompileStatic: #description"() {
        given: "resolution happens while the DSL is compiled, before @CompileStatic could rewrite " +
                "the reference into a getter call, so a class constant is no different from an interface one"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class ClassHeldKeys {
                static final String KEY = 'probe.key'
            }

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class ClassConstantFixture {
                def beans = {
                    field('thing', String)$qualifier
                }
            }
        """

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixture = loader.loadClass('ClassConstantFixture')

        then:
        fixture.getDeclaredField('thing').getAnnotation(Value).value() == expected

        where:
        description                     | qualifier                                                             || expected
        '.value(key, default)'          | ".value(ClassHeldKeys.KEY, 'x')"                                      || '${probe.key:x}'
        '.annotate concatenation'       | ".annotate(Value, value: '\${' + ClassHeldKeys.KEY + ':y}')"          || '${probe.key:y}'
        '.annotate bare reference'      | '.annotate(Value, value: ClassHeldKeys.KEY)'                          || 'probe.key'
    }

    def "a bean body reading an inherited Plugin member is rejected under @CompileStatic"() {
        given: "the habit doWithSpring allows and the generated sibling cannot, since it extends Object"
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @CompileStatic
            @GrailsBeans
            @AutoConfiguration
            class PluginMemberPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        config.toString()
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('No such property: config')
    }

    def "the generated sibling holds no channel through which a Plugin instance could arrive"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class DetachedSiblingPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) { 'hello' }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> sibling = loader.loadClass('DetachedSiblingPluginAutoConfiguration')

        then: 'it extends Object and offers only a no-arg constructor'
        sibling.superclass == Object
        sibling.declaredConstructors.every { it.parameterCount == 0 }

        and: 'so it is not a Plugin and cannot hold one'
        !Plugin.isAssignableFrom(sibling)
        sibling.declaredFields*.type.every { !Plugin.isAssignableFrom(it) }
    }

    def "an error against a generated node reports the position of the DSL statement that produced it"() {
        given: "a typo in .annotate(...), which Groovy itself reports against the generated member"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.core.annotation.Order

            @GrailsBeans
            @AutoConfiguration
            class PositionedErrorFixture {
                def beans = {
                    bean('greeting', String).annotate(Order, valu: 1) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains("'valu' is not part of the annotation Order")

        and: 'located at the offending statement rather than nowhere'
        !e.message.contains('line -1')
    }

    def "field(...).value(placeholder) passes a string already carrying a placeholder or SpEL expression through verbatim"() {
        given: "a complete placeholder, a SpEL expression, and a mixed literal with an embedded placeholder"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class VerbatimValueFixture {
                def beans = {
                    field('encoding', String).value('${app.encoding:UTF-8}')
                    field('poolSize', int).value('#{T(java.lang.Runtime).getRuntime().availableProcessors()}')
                    field('endpoint', String).value('http://${app.host}/api')

                    bean('greeting', String) {
                        encoding
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then:
        fixtureBeans.getDeclaredField('encoding').getAnnotation(Value).value() == '${app.encoding:UTF-8}'
        fixtureBeans.getDeclaredField('poolSize').getAnnotation(Value).value() ==
                '#{T(java.lang.Runtime).getRuntime().availableProcessors()}'
        fixtureBeans.getDeclaredField('endpoint').getAnnotation(Value).value() == 'http://${app.host}/api'
    }

    def "field(...).value(key) auto-wraps a bare config key into a placeholder"() {
        given: "a bare key - which can only ever mean 'inject this property', never its literal text"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BareKeyValueFixture {
                def beans = {
                    field('cacheUrls', Boolean).value('grails.web.linkGenerator.useCache')

                    bean('greeting', String) {
                        String.valueOf(cacheUrls)
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then:
        fixtureBeans.getDeclaredField('cacheUrls').getAnnotation(Value).value() ==
                '${grails.web.linkGenerator.useCache}'
    }

    def "annotate(...) attribute values may reference a shared String constant, not just a literal"() {
        given: "an @Value placeholder built the same way the real I18nGrailsPlugin conversion builds " +
                "its property keys from grails.config.Settings, proving .annotate(...)'s member values " +
                "aren't restricted to literals the way bean(name, Type)'s own name is"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.config.Settings
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class SharedConstantFixture {
                def beans = {
                    field('localeResolverType', String).annotate(Value, value: '${' + Settings.I18N_LOCALE_RESOLVER + ':session}')
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)
        def field = fixture.getDeclaredField('localeResolverType')

        then:
        field.getAnnotation(Value).value() == '${grails.i18n.localeResolver:session}'
    }

    def "method(name, Type) declares a private helper method usable from bean(...) and field(...)"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def helperMethod = fixtureBeans.getDeclaredMethod('yell', String)

        then: "it is a plain private member, not itself a @Bean"
        helperMethod.returnType == String
        Modifier.isPrivate(helperMethod.modifiers)
        !helperMethod.isAnnotationPresent(Bean)

        when: "a bean() closure calls it, and it reads a sibling field(...)"
        def instance = fixtureBeans.getDeclaredConstructor().newInstance()
        def suffixField = fixtureBeans.getDeclaredField('suffix')
        suffixField.accessible = true
        suffixField.set(instance, '!!!')

        then:
        instance.yelledGreeting() == 'HELLO!!!'
    }

    def "closure parameters become method parameters for constructor-style injection"() {
        given:
        Class<?> fixtureBeans = compile()

        when:
        def method = fixtureBeans.getDeclaredMethod('shout', String)

        then:
        method.returnType == String

        and:
        fixtureBeans.getDeclaredConstructor().newInstance().shout('hi') == 'HI'
    }

    def "a @Qualifier on a closure parameter carries through to the generated method's parameter"() {
        given: "Groovy captures annotations on closure parameters at parse time, and the DSL " +
                "reuses the closure's own Parameter AST nodes directly on the generated method, " +
                "so no dedicated DSL syntax is needed for this - it already works"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Qualifier
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class QualifiedParamFixture {
                def beans = {
                    bean('special', String) {
                        'special value'
                    }

                    bean('shout', String) { @Qualifier('special') String input ->
                        input.toUpperCase()
                    }
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)
        def method = fixture.getDeclaredMethod('shout', String)
        Annotation[] paramAnnotations = method.parameterAnnotations[0]

        then:
        paramAnnotations.any { it instanceof Qualifier && it.value() == 'special' }
    }

    def "an @Autowired(required = false) closure parameter lets the context start when nothing supplies the dependency"() {
        given: "a bean depending on a type no one wires - the shape of an integration another module may or may not provide"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Autowired
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface Transport { }

            class Sender {
                Transport transport

                Sender(Transport transport) {
                    this.transport = transport
                }
            }

            @GrailsBeans
            @AutoConfiguration
            class OptionalDependencyFixture {
                def beans = {
                    bean('sender', Sender) { @Autowired(required = false) Transport transport ->
                        new Sender(transport)
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('OptionalDependencyFixture'))

        when:
        context.refresh()

        then: "Spring passes null rather than refusing to build the bean"
        noExceptionThrown()
        context.getBean('sender').transport == null

        cleanup:
        context.close()
    }

    def "the same parameter without it is required, which is what makes the annotation load-bearing rather than decorative"() {
        given: "identical to the fixture above but for the missing annotation"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface RequiredTransport { }

            class RequiredSender {
                RequiredTransport transport

                RequiredSender(RequiredTransport transport) {
                    this.transport = transport
                }
            }

            @GrailsBeans
            @AutoConfiguration
            class RequiredDependencyFixture {
                def beans = {
                    bean('sender', RequiredSender) { RequiredTransport transport ->
                        new RequiredSender(transport)
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('RequiredDependencyFixture'))

        when:
        context.refresh()

        then:
        thrown(Exception)

        cleanup:
        context.close()
    }

    def "an annotation on a closure parameter reaches the generated method as a real parameter annotation"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Autowired
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class OptionalParameterAnnotationFixture {
                def beans = {
                    bean('greeting', String) { @Autowired(required = false) StringBuilder input ->
                        input?.toString() ?: 'none'
                    }
                }
            }
        '''

        when:
        Class<?> compiled = compile(source)
        def method = compiled.getDeclaredMethod('greeting', StringBuilder)

        then: "not merely present, but carrying the attribute that makes the dependency optional"
        Autowired autowired = method.parameterAnnotations[0].find { it instanceof Autowired } as Autowired
        autowired != null
        !autowired.required()
    }

    def "a @Qualifier on a closure parameter selects the intended candidate when Spring injects it"() {
        given: "two beans of the dependency type, so the injection point is genuinely ambiguous " +
                "without the qualifier - refresh would fail outright if it were not honoured"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Qualifier
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class Dependency {
                String label

                Dependency(String label) {
                    this.label = label
                }
            }

            class Consumer {
                String from

                Consumer(Dependency dependency) {
                    from = dependency.label
                }
            }

            @GrailsBeans
            @AutoConfiguration
            class QualifiedInjectionFixture {
                def beans = {
                    bean('plain', Dependency) { new Dependency('plain') }
                    bean('special', Dependency) { new Dependency('special') }

                    bean('viaBody', Consumer) { @Qualifier('special') Dependency dependency ->
                        new Consumer(dependency)
                    }

                    bean('viaGeneratedCall', Consumer) { @Qualifier('special') Dependency dependency ->
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(loader.loadClass('QualifiedInjectionFixture'))

        when:
        context.refresh()

        then: 'both candidates are registered, so the qualifier is doing the work'
        context.getBeanNamesForType(loader.loadClass('Dependency')).length == 2

        and: 'and Spring injected the qualified one, through a closure body and a generated constructor call alike'
        context.getBean('viaBody').from == 'special'
        context.getBean('viaGeneratedCall').from == 'special'

        cleanup:
        context.close()
    }

    def "the beans closure property does not survive compilation"() {
        given:
        Class<?> fixtureBeans = compile()

        expect:
        fixtureBeans.declaredFields*.name == fixtureBeans.declaredFields*.name.findAll { it != 'beans' }
        fixtureBeans.declaredMethods*.name.every { !(it in ['getBeans', 'setBeans']) }
    }

    def "requires a beans property at all"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class NoBeansProperty {
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains("requires a 'beans' property initialised to a closure")
    }

    def "the beans property must be initialised to a closure"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BeansNotAClosure {
                def beans = 'not a closure'
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains("'beans' must be initialised to a closure")
    }

    @Unroll
    def "rejects a malformed beans statement: #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
            import org.springframework.boot.autoconfigure.condition.SearchStrategy
            import org.springframework.context.annotation.Primary
            import org.springframework.core.annotation.Order

            @GrailsBeans
            @AutoConfiguration
            class MalformedBeans {
                def beans = {
                    $statement
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(expectedMessage)

        where:
        description                                  | statement                                                          | expectedMessage
        'a statement that is not a method call'       | 'def notACall = 1'                                                 | "Each 'beans' statement must be a bean(...), field(...), method(...), or group(...) call"
        'a method call that is not bean(...)'         | "someOtherMethod(String) { 'x' }"                                  | 'Expected bean(["name", ] Type) { ... }'
        'bean(...) with a name but no type, and a body that constructs nothing' | "bean('NotAType') { 'x' }"              | 'bean("NotAType") { ... } names no type'
        'bean(...) with neither a type nor a constant name' | "bean(someVariable) { 'x' }"                                 | 'bean(...) requires a type'
        'bean(...) with the name and type in the old order' | "bean(String, 'x') { 'y' }"                                  | 'takes the name before the type'
        'bean(...) with no factory closure on an uninstantiable type' | "bean('x', Runnable)"                               | 'cannot be done for an interface or abstract class'
        'conditionalOnMissingBean(...) with a non-type argument' |
                "bean('x', String).conditionalOnMissingBean('not a type') { 'x' }" |
                'conditionalOnMissingBean(...) arguments must be types'
        'conditionalOnMissingBean(...) with types given both positionally and via value:' |
                "bean('x', String).conditionalOnMissingBean(String, value: Integer) { 'y' }" |
                'use one or the other'
        'bean(...) with a non-constant name argument'  | "bean(someVariable, String) { 'x' }"                              | 'requires the name to be a String literal'
        'bean(...) with a non-String constant name'    | 'bean(42, String) { \'x\' }'                                       | 'requires the name to be a String literal'
        'bean(...) with an unexpected third argument'  | "bean('x', String, 'unexpected') { 'y' }"                          | 'requires a type, optionally preceded by a name'
        'bean(...) with an empty explicit name'         | "bean('', String) { 'y' }"                                        | 'requires a non-blank name'
        'bean(...) with a whitespace-only explicit name' | "bean('   ', String) { 'y' }"                                    | 'requires a non-blank name'
        'field(...) with a reserved-keyword name'        | "field('class', String)"                                          | 'is not a valid name'
        'method(...) with a reserved-keyword name'        | "method('return', String) { 'y' }"                               | 'is not a valid name'
        'an unrecognised qualifier chained after bean(...)' | "bean('x', String).unknownQualifier() { 'y' }"                | 'Expected bean(["name", ] Type) { ... }'
        'the same qualifier chained twice'             | "bean('x', String).primary().primary() { 'y' }"                    | 'may only be chained once'
        'primary() given an argument'                  | "bean('x', String).primary('oops') { 'y' }"                        | '.primary() takes no arguments'
        'lazy() given an argument'                      | "bean('x', String).lazy(true) { 'y' }"                             | '.lazy() takes no arguments'
        'staticMethod() given an argument'              | "bean('x', String).staticMethod(true) { 'y' }"                     | '.staticMethod() takes no arguments'
        'staticMethod() chained twice'                  | "bean('x', String).staticMethod().staticMethod() { 'y' }"          | 'may only be chained once'
        'staticMethod() chained onto field(...)'         | "field('x', String).staticMethod()"                                | 'cannot be chained onto field(...)'
        'staticMethod() chained onto method(...)'        | "method('x', String).staticMethod() { 'y' }"                       | 'cannot be chained onto method(...)'
        'scope(...) with no argument'                   | "bean('x', String).scope() { 'y' }"                                | 'needs a scope name'
        'scope(...) with a non-String argument'         | "bean('x', String).scope(42) { 'y' }"                              | 'non-empty String scope name'
        'annotate(...) with no arguments'                | "bean('x', String).annotate() { 'y' }"                            | 'requires an annotation type'
        'annotate(...) with a non-type argument'         | "bean('x', String).annotate('NotAType') { 'y' }"                  | 'requires an annotation type'
        'annotate(...) with a non-annotation type'       | "bean('x', String).annotate(String) { 'y' }"                      | 'is not an annotation type'
        'the same annotation attached twice via annotate(...)' |
                "bean('x', String).annotate(Order, value: 1).annotate(Order, value: 2) { 'y' }" |
                'already attached'
        'annotate(...) colliding with a named qualifier' | "bean('x', String).primary().annotate(Primary) { 'y' }"          | 'already attached'
        'field(...) with a name but no type'             | "field('NotAType')"                                               | 'field(...) requires a type'
        'field(...) chained with a bean-only qualifier'   | "field('x', String).primary()"                                    | 'cannot be chained onto field(...)'
        '.value(...) chained onto bean(...)'               | "bean('x', String).value('k', 'd') { 'y' }"                      | 'cannot be chained onto bean(...)'
        '.value(...) chained onto method(...)'              | "method('x', String).value('k', 'd') { 'y' }"                    | 'cannot be chained onto method(...)'
        '.value(...) with no arguments'                     | "field('x', String).value()"                                     | 'requires a config key'
        '.value(...) with too many arguments'               | "field('x', String).value('k', 'd', 'extra')"                    | 'requires a config key'
        '.value(...) with an empty single-argument key'      | "field('x', String).value('')"                                  | 'requires a non-blank config key'
        '.value(...) with a whitespace-only single-argument key' | "field('x', String).value('   ')"                           | 'requires a non-blank config key'
        '.value(key, default) with a blank key'              | "field('x', String).value('', 'fallback')"                      | 'requires a non-blank config key'
        '.value(key, default) with a whitespace-only key'    | "field('x', String).value('   ', 'fallback')"                   | 'requires a non-blank config key'
        '.value(...) chained twice'                          | "field('x', String).value('a', 'b').value('c', 'd')"            | 'may only be chained once'
        '.value(...) combined with .annotate(Value, ...)'    | "field('x', String).value('k', 'd').annotate(Value, value: 'v')" | '"value" is already set here'
        'conditionalOnMissingBeanName(...) given a name: attribute' |
                "bean('x', String).conditionalOnMissingBeanName(name: 'other') { 'y' }" | 'sets name automatically'
        'conditionalOnMissingBeanName(...) given a value: attribute' |
                "bean('x', String).conditionalOnMissingBeanName(value: String) { 'y' }" | 'sets name automatically'
        'conditionalOnMissingBeanName(...) given a positional type' |
                "bean('x', String).conditionalOnMissingBeanName(String) { 'y' }" | 'takes only named attributes'
        'conditionalOnMissingBeanName(...) chained onto field(...)' |
                "field('x', String).conditionalOnMissingBeanName()" | 'cannot be chained onto field(...)'
        'conditionalOnMissingBeanName(...) combined with conditionalOnMissingBean(...)' |
                "bean('x', String).conditionalOnMissingBean(String).conditionalOnMissingBeanName() { 'y' }" | 'already attached'
        'method(...) without a body closure'              | "method('x', String)"                                             | 'method(...) must end with a body closure'
        'method(...) chained with a bean-only qualifier'  | "method('x', String).conditionalOnMissingBean(String) { 'y' }"    | 'cannot be chained onto method(...)'
        'two bean(...) statements sharing the same explicit name' |
                "bean('x', String) { 'a' }; bean('x', Integer) { 1 }" | 'is already used as the Spring bean name'
        'two bean(...) statements sharing the same non-identifier Spring bean name' |
                "bean('my-service', String) { 'x' }; bean('my-service', Integer) { 1 }" |
                'is already used as the Spring bean name'
        'same-named bean(...) statements where only one carries a discriminating condition' |
                "bean('x', String).annotate(ConditionalOnWebApplication) { 'a' }; bean('x', Integer) { 1 }" |
                'carries its own discriminating condition'
        'same-named bean(...) statements guarded only by the shared-name back-off' |
                "bean('x', String).conditionalOnMissingBeanName() { 'a' }; bean('x', Integer).conditionalOnMissingBeanName() { 1 }" |
                'carries its own discriminating condition'
        'same-named bean(...) statements guarded only by the bare return-type back-off' |
                "bean('x', String).conditionalOnMissingBean() { 'a' }; bean('x', Integer).conditionalOnMissingBean() { 1 }" |
                'carries its own discriminating condition'
        'same-named bean(...) statements guarded only by a name-based conditionalOnMissingBean(...)' |
                "bean('x', String).conditionalOnMissingBean(name: 'x') { 'a' }; bean('x', Integer).conditionalOnMissingBean(name: 'x') { 1 }" |
                'carries its own discriminating condition'
        'same-named bean(...) statements guarded only by a search-scoped conditionalOnMissingBean(...)' |
                "bean('x', String).conditionalOnMissingBean(name: 'x', search: SearchStrategy.CURRENT) { 'a' }; bean('x', Integer).conditionalOnMissingBean(name: 'x', search: SearchStrategy.CURRENT) { 1 }" |
                'carries its own discriminating condition'
        'a field(...) and a method(...) sharing the same name' |
                "field('x', String); method('x', Integer) { 1 }" | 'is already used by another'
        'the removed .methodName(...) qualifier'          | "bean('x', String).methodName('y') { 'z' }"                      | 'Expected bean(["name", ] Type) { ... }'
        'a qualifier chained after the body closure'      | "bean(String) { 'hi' }.lazy()"                                   | 'the body closure comes last'
        'a qualifier chained after a named bean body'     | "bean('greeting', String) { 'hi' }.lazy()"                       | 'the body closure comes last'
        'a qualifier chained after a method(...) body'    | "method('x', String) { 'y' }.annotate(Order, value: 1)"          | 'the body closure comes last'
        'a bean(...) chained onto a field(...)'            | "field('suffix', String).bean('greeter', String) { 'hi' }"       | 'is its own statement'
        'a field(...) chained onto a bean(...)'            | "bean('greeter', String) { 'hi' }.field('suffix', String)"       | 'is its own statement'
        'field(Type) whose derived name is a reserved keyword'  | 'field(Boolean)'                                            | 'derived from Boolean, is not a valid name'
        'method(Type) whose derived name is a reserved keyword' | "method(Long) { 1L }"                                       | 'derived from Long, is not a valid name'
    }

    def "a bean(...).staticMethod() compiles to a static @Bean factory method"() {
        given: "the shape Spring recommends for BeanFactoryPostProcessor/BeanPostProcessor beans, " +
                "which must be creatable without instantiating their declaring configuration class"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class StaticBeanFixture {
                def beans = {
                    bean('staticGreeting', String).staticMethod().conditionalOnMissingBean(String) {
                        'created without an instance'
                    }
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)
        def method = fixture.getDeclaredMethod('staticGreeting')

        then:
        Modifier.isStatic(method.modifiers)
        method.getAnnotation(Bean).value() == ['staticGreeting'] as String[]
        method.isAnnotationPresent(ConditionalOnMissingBean)

        and: "invocable with no instance, the way Spring invokes a static @Bean method"
        method.invoke(null) == 'created without an instance'
    }

    def "a static bean body cannot reference instance field(...) state under @CompileStatic"() {
        given: "field(...) members are instance members of the generated class, out of reach of a static method"
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @CompileStatic
            @GrailsBeans
            @AutoConfiguration
            class StaticBeanFieldFixture {
                def beans = {
                    field('suffix', String).value('app.suffix', '!')

                    bean('greeting', String).staticMethod() {
                        'hello' + suffix
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('suffix')
    }

    private static final String SHARED_NAME_FIXTURE = '''
        import grails.compiler.beans.GrailsBeans
        import org.springframework.boot.autoconfigure.AutoConfiguration
        import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

        @GrailsBeans
        @AutoConfiguration
        class SharedNameFixtureBeans {
            def beans = {
                bean('converter', String).conditionalOnMissingBeanName().annotate(ConditionalOnProperty, name: 'app.converter', havingValue: 'camelCase', matchIfMissing: true) {
                    'camel case converter'
                }

                bean('converter', String).conditionalOnMissingBeanName().annotate(ConditionalOnProperty, name: 'app.converter', havingValue: 'hyphenated') {
                    'hyphenated converter'
                }
            }
        }
    '''

    def "one bean name may be declared by several bean(...) statements when each carries its own discriminating condition"() {
        given: "the standard autoconfiguration pattern for mutually exclusive variants of one bean - " +
                "the exact shape of UrlMappingsAutoConfiguration's two grailsUrlConverter beans"
        Class<?> fixture = compile(SHARED_NAME_FIXTURE)

        when: "the first declaration claims the bean name as its method name and the second synthesizes"
        def first = fixture.getDeclaredMethod('converter')
        def second = fixture.getDeclaredMethod('string$0')

        then: "both register under the same Spring bean name"
        first.getAnnotation(Bean).value() == ['converter'] as String[]
        second.getAnnotation(Bean).value() == ['converter'] as String[]

        and: "each keeps its own guards"
        first.getAnnotation(ConditionalOnProperty).havingValue() == 'camelCase'
        first.getAnnotation(ConditionalOnProperty).matchIfMissing()
        second.getAnnotation(ConditionalOnProperty).havingValue() == 'hyphenated'
        !second.getAnnotation(ConditionalOnProperty).matchIfMissing()
        first.getAnnotation(ConditionalOnMissingBean).name() == ['converter'] as String[]
        second.getAnnotation(ConditionalOnMissingBean).name() == ['converter'] as String[]
    }

    @Unroll
    def "at runtime the discriminating conditions select which of the same-named beans registers: #description"() {
        given:
        Class<?> fixture = compile(SHARED_NAME_FIXTURE)
        def context = new AnnotationConfigApplicationContext()
        if (configuredValue != null) {
            context.environment.propertySources.addFirst(
                    new MapPropertySource('test', ['app.converter': configuredValue]))
        }
        context.register(fixture)

        when:
        context.refresh()

        then:
        context.getBean('converter') == expectedBean

        cleanup:
        context.close()

        where:
        description               | configuredValue | expectedBean
        'the matchIfMissing default' | null         | 'camel case converter'
        'an explicit property value' | 'hyphenated' | 'hyphenated converter'
    }

    def "the standalone form works on an application class: a GrailsAutoConfiguration subclass, with no @AutoConfiguration"() {
        given: "the shape of a Grails app's Application class, which needs no @AutoConfiguration and no " +
                "AutoConfiguration.imports registration - Spring Boot reads @Bean methods directly off " +
                "the application class it is launched with"
        String source = '''
            import grails.boot.config.GrailsAutoConfiguration
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class Application extends GrailsAutoConfiguration {
                def beans = {
                    bean('applicationGreeting', String) {
                        'hello from the application class'
                    }
                }
            }
        '''

        when:
        Class<?> application = compile(source)
        def method = application.getDeclaredMethod('applicationGreeting')

        then: "the @Bean factory method landed on the application class itself"
        method.getAnnotation(Bean).value() == ['applicationGreeting'] as String[]
        method.invoke(application.getDeclaredConstructor().newInstance()) == 'hello from the application class'

        and: "no beans closure survives into the compiled application class"
        application.declaredFields.every { it.name != 'beans' }
    }

    def "@Bean methods compiled onto an unannotated class register when the class is a configuration source"() {
        given: "no @AutoConfiguration and no @Configuration - just a class registered as a source, " +
                "the same way Spring Boot processes the application class (booting a full Grails " +
                "GrailsAutoConfiguration subclass needs the framework runtime, so the source-class " +
                "mechanism itself is exercised on a plain class here)"
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class PlainSourceBeans {
                def beans = {
                    bean('plainGreeting', String) {
                        'hello from a plain source class'
                    }
                }
            }
        '''
        Class<?> plainSource = compile(source)

        when:
        def context = new AnnotationConfigApplicationContext()
        context.register(plainSource)
        context.refresh()

        then:
        context.getBean('plainGreeting') == 'hello from a plain source class'

        cleanup:
        context?.close()
    }

    def "a synthesized method name that would collide with a pre-existing field(...) name skips forward to the next free slot"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class SyntheticSkipForwardFixture {
                def beans = {
                    field('string$0', String)

                    bean('my-service', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "string\$0 was already taken by the field, so the bean skips forward to string\$1"
        fixtureBeans.getDeclaredField('string$0') != null
        fixtureBeans.getDeclaredMethod('string$1').getAnnotation(Bean).value() == ['my-service'] as String[]
    }

    def "a bean whose valid-identifier name collides with a declared field gets a synthesized method name instead of an error"() {
        given: "a private field and a Spring bean legitimately sharing the name 'config'"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class FieldBeanNameOverlapFixture {
                def beans = {
                    field('config', String)

                    bean('config', Integer) {
                        42
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "the Java member namespace resolves via synthesis - method names are an implementation detail"
        fixtureBeans.getDeclaredField('config') != null
        fixtureBeans.getDeclaredMethod('integer$0').getAnnotation(Bean).value() == ['config'] as String[]
    }

    def "declaration order does not matter: a field declared after a same-named bean still wins the member name"() {
        given: "the same DSL as the field-first overlap test, with the statements reversed"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ReversedFieldBeanNameOverlapFixture {
                def beans = {
                    bean('config', Integer) {
                        42
                    }

                    field('config', String)
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "identical outcome to declaring the field first - reordering must never change validity"
        fixtureBeans.getDeclaredField('config') != null
        fixtureBeans.getDeclaredMethod('integer$0').getAnnotation(Bean).value() == ['config'] as String[]
    }

    def "declaration order does not matter: a helper method declared after a same-named bean still wins the member name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ReversedMethodBeanNameOverlapFixture {
                def beans = {
                    bean('helper', Integer) {
                        42
                    }

                    method('helper', String) {
                        'x'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then:
        fixtureBeans.getDeclaredMethod('helper').returnType == String
        fixtureBeans.getDeclaredMethod('integer$0').getAnnotation(Bean).value() == ['helper'] as String[]
    }

    def "a bean colliding with a method the standalone class already declares gets a synthesized method name"() {
        given: "a hand-written greeting() method outside the DSL, and a bean named 'greeting'"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ExistingMemberFixture {
                String greeting() { 'existing' }

                def beans = {
                    bean('greeting', String) {
                        'bean'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "the hand-written method is untouched"
        fixtureBeans.getDeclaredConstructor().newInstance().greeting() == 'existing'
        !fixtureBeans.getDeclaredMethod('greeting').isAnnotationPresent(Bean)

        and: "the bean method synthesized around it, keeping the Spring name"
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['greeting'] as String[]
        fixtureBeans.getDeclaredConstructor().newInstance().'string$0'() == 'bean'
    }

    def "a bean named after an inherited Object method does not override it"() {
        given: "a bean whose Spring name is 'toString' - legal for Spring, lethal as a method override"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ToStringBeanFixture {
                def beans = {
                    bean('toString', String) {
                        'the bean'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)

        then: "toString() still behaves as Object's, not as the bean factory"
        fixtureBeans.getDeclaredConstructor().newInstance().toString() != 'the bean'

        and: "the bean method synthesized instead"
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['toString'] as String[]
    }

    def "a bean named after an inherited Object method on the Plugin-subclass sibling does not override it either"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ToStringBeanPlugin extends Plugin {
                def beans = {
                    bean('toString', String) {
                        'the bean'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> autoConfigClass = loader.loadClass('ToStringBeanPluginAutoConfiguration')

        then:
        autoConfigClass.getDeclaredConstructor().newInstance().toString() != 'the bean'
        autoConfigClass.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['toString'] as String[]
    }

    def "a bean named after a default method from a directly implemented interface does not override it"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface Described {
                default String description() { 'interface behavior' }
            }

            @GrailsBeans
            @AutoConfiguration
            class InterfaceDefaultFixture implements Described {
                def beans = {
                    bean('description', String) {
                        'bean value'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixtureBeans = loader.loadClass('InterfaceDefaultFixture')

        then: "the interface's default behavior is preserved"
        fixtureBeans.getDeclaredConstructor().newInstance().description() == 'interface behavior'

        and: "the bean method synthesized around it, keeping the Spring name"
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['description'] as String[]
    }

    def "a bean named after a default method from a parent interface further up the graph does not override it either"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface Labeled {
                default String label() { 'parent interface behavior' }
            }

            interface ChildLabeled extends Labeled { }

            @GrailsBeans
            @AutoConfiguration
            class ParentInterfaceFixture implements ChildLabeled {
                def beans = {
                    bean('label', String) {
                        'bean value'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> fixtureBeans = loader.loadClass('ParentInterfaceFixture')

        then:
        fixtureBeans.getDeclaredConstructor().newInstance().label() == 'parent interface behavior'
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['label'] as String[]
    }

    def "beans named after a property's accessors do not become the accessors"() {
        given: "a Groovy property whose getter/setter are synthesized only at class generation, after this transform"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class PropertyAccessorFixture {
                String description

                def beans = {
                    bean('getDescription', String) {
                        'bean value'
                    }

                    bean('setDescription', String) { String value ->
                        value
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def instance = fixtureBeans.getDeclaredConstructor().newInstance()
        instance.description = 'set value'

        then: "the property reads and writes normally - neither accessor was displaced by a bean method"
        instance.description == 'set value'

        and: "both beans synthesized around the reserved accessor names, keeping their Spring names"
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['getDescription'] as String[]
        fixtureBeans.getDeclaredMethod('string$1', String).getAnnotation(Bean).value() == ['setDescription'] as String[]
    }

    def "a bean named after a boolean property's is-accessor does not become the accessor"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BooleanAccessorFixture {
                boolean enabled

                def beans = {
                    bean('isEnabled', String) {
                        'bean value'
                    }
                }
            }
        '''

        when:
        Class<?> fixtureBeans = compile(source)
        def instance = fixtureBeans.getDeclaredConstructor().newInstance()
        instance.enabled = true

        then:
        instance.isEnabled() == true
        fixtureBeans.getDeclaredMethod('string$0').getAnnotation(Bean).value() == ['isEnabled'] as String[]
    }

    def "an explicit method(...) name colliding with a method the standalone class already declares is a compile error"() {
        given: "method(...) declares a real private member, so unlike a bean it cannot silently adapt"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ExistingMemberClashFixture {
                String helper() { 'existing' }

                def beans = {
                    method('helper', String) {
                        'duplicate'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is already used by another')
    }

    private static final String FIXTURE_PLUGIN = '''
        import grails.compiler.beans.GrailsBeans
        import grails.plugins.Plugin
        import org.springframework.boot.autoconfigure.AutoConfiguration
        import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
        import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration
        import org.springframework.context.annotation.PropertySource

        @GrailsBeans
        @AutoConfiguration(before = [MessageSourceAutoConfiguration])
        @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
        @PropertySource('classpath:fixture-plugin.properties')
        class FixturePlugin extends Plugin {

            String version = '1.0'

            def beans = {
                bean('greeting', String) {
                    'hello from plugin'
                }
            }

            String stillHere() {
                'plugin lifecycle members are untouched'
            }
        }
    '''

    def "applying @GrailsBeans to a Plugin subclass generates a sibling AutoConfiguration class"() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(FIXTURE_PLUGIN)

        when:
        Class<?> pluginClass = loader.loadClass('FixturePlugin')
        Class<?> autoConfigClass = loader.loadClass('FixturePluginAutoConfiguration')

        then: "the plugin class keeps its own identity and members, minus the DSL"
        Plugin.isAssignableFrom(pluginClass)
        pluginClass.getDeclaredMethod('stillHere').invoke(pluginClass.getDeclaredConstructor().newInstance()) ==
                'plugin lifecycle members are untouched'
        pluginClass.declaredFields*.name.every { it != 'beans' }
        !pluginClass.isAnnotationPresent(AutoConfiguration)

        and: "@ConditionalOnWebApplication and @PropertySource are meaningless on a Plugin subclass " +
                "(Spring never processes it as a bean), so they move too, not just @AutoConfiguration"
        !pluginClass.isAnnotationPresent(ConditionalOnWebApplication)
        !pluginClass.isAnnotationPresent(PropertySource)

        and: "the generated sibling carries the compiled bean and every moved annotation"
        autoConfigClass.isAnnotationPresent(AutoConfiguration)
        autoConfigClass.getAnnotation(AutoConfiguration).before().toList() == [MessageSourceAutoConfiguration]
        autoConfigClass.isAnnotationPresent(ConditionalOnWebApplication)
        autoConfigClass.getAnnotation(ConditionalOnWebApplication).type() == ConditionalOnWebApplication.Type.SERVLET
        autoConfigClass.isAnnotationPresent(PropertySource)
        autoConfigClass.getAnnotation(PropertySource).value().toList() == ['classpath:fixture-plugin.properties']
        autoConfigClass.getDeclaredMethod('greeting').isAnnotationPresent(Bean)
        autoConfigClass.getDeclaredConstructor().newInstance().greeting() == 'hello from plugin'
    }

    def "AutoConfigureOrder, AutoConfigureBefore, AutoConfigureAfter, ImportAutoConfiguration, and EnableConfigurationProperties all move to the sibling"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.AutoConfigureAfter
            import org.springframework.boot.autoconfigure.AutoConfigureBefore
            import org.springframework.boot.autoconfigure.AutoConfigureOrder
            import org.springframework.boot.autoconfigure.ImportAutoConfiguration
            import org.springframework.boot.context.properties.EnableConfigurationProperties

            class BeforeTarget { }
            class AfterTarget { }
            class ImportedAutoConfig { }
            class SomeProperties { }

            @GrailsBeans
            @AutoConfiguration
            @AutoConfigureOrder(1)
            @AutoConfigureBefore(BeforeTarget)
            @AutoConfigureAfter(AfterTarget)
            @ImportAutoConfiguration(ImportedAutoConfig)
            @EnableConfigurationProperties(SomeProperties)
            class ManyAnnotationsPlugin extends Plugin {
                def beans = {
                    bean("greeting", String) {
                        "hello"
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> pluginClass = loader.loadClass('ManyAnnotationsPlugin')
        Class<?> autoConfigClass = loader.loadClass('ManyAnnotationsPluginAutoConfiguration')

        then: "none of them are left behind on the Plugin class Spring never processes as a bean"
        !pluginClass.isAnnotationPresent(AutoConfigureOrder)
        !pluginClass.isAnnotationPresent(AutoConfigureBefore)
        !pluginClass.isAnnotationPresent(AutoConfigureAfter)
        !pluginClass.isAnnotationPresent(ImportAutoConfiguration)
        !pluginClass.isAnnotationPresent(EnableConfigurationProperties)

        and: "all of them moved to the sibling"
        autoConfigClass.isAnnotationPresent(AutoConfigureOrder)
        autoConfigClass.getAnnotation(AutoConfigureOrder).value() == 1
        autoConfigClass.isAnnotationPresent(AutoConfigureBefore)
        autoConfigClass.isAnnotationPresent(AutoConfigureAfter)
        autoConfigClass.isAnnotationPresent(ImportAutoConfiguration)
        autoConfigClass.isAnnotationPresent(EnableConfigurationProperties)
    }

    def "a composed condition/import annotation - meta-annotated with an existing @ConditionalOnXxx or @Import, not directly - also moves to the sibling"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
            import org.springframework.context.annotation.Import
            import java.lang.annotation.ElementType
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            import java.lang.annotation.Target

            class ImportedConfig { }

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @ConditionalOnProperty(prefix = "feature", name = "enabled")
            @interface ConditionalOnFeature { }

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @Import(ImportedConfig)
            @interface EnableImportedConfig { }

            @GrailsBeans
            @AutoConfiguration
            @ConditionalOnFeature
            @EnableImportedConfig
            class ComposedAnnotationPlugin extends Plugin {
                def beans = {
                    bean("greeting", String) {
                        "hello"
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> pluginClass = loader.loadClass('ComposedAnnotationPlugin')
        Class<?> autoConfigClass = loader.loadClass('ComposedAnnotationPluginAutoConfiguration')
        Class<?> conditionalOnFeature = loader.loadClass('ConditionalOnFeature')
        Class<?> enableImportedConfig = loader.loadClass('EnableImportedConfig')

        then: "neither composed annotation is left behind on the Plugin class Spring never processes as a bean"
        !pluginClass.isAnnotationPresent(conditionalOnFeature)
        !pluginClass.isAnnotationPresent(enableImportedConfig)

        and: "both moved to the sibling, found via their meta-annotations rather than by exact name"
        autoConfigClass.isAnnotationPresent(conditionalOnFeature)
        autoConfigClass.isAnnotationPresent(enableImportedConfig)
    }

    def "@ImportResource on a Plugin subclass moves to the sibling, matching @Import's treatment"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.ImportResource

            @GrailsBeans
            @AutoConfiguration
            @ImportResource('classpath:foo.xml')
            class ImportResourcePlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> pluginClass = loader.loadClass('ImportResourcePlugin')
        Class<?> autoConfigClass = loader.loadClass('ImportResourcePluginAutoConfiguration')

        then: "not left behind on the Plugin class Spring never processes as a bean"
        !pluginClass.isAnnotationPresent(ImportResource)

        and: "moved to the sibling"
        autoConfigClass.isAnnotationPresent(ImportResource)
        autoConfigClass.getAnnotation(ImportResource).value() == ['classpath:foo.xml'] as String[]
    }

    def "@ComponentScan and an explicit @PropertySources container also move to the sibling"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.ComponentScan
            import org.springframework.context.annotation.PropertySource
            import org.springframework.context.annotation.PropertySources

            @GrailsBeans
            @AutoConfiguration
            @ComponentScan('com.example.scanned')
            @PropertySources([
                @PropertySource('classpath:one.properties'),
                @PropertySource('classpath:two.properties')
            ])
            class ScanningPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> pluginClass = loader.loadClass('ScanningPlugin')
        Class<?> autoConfigClass = loader.loadClass('ScanningPluginAutoConfiguration')

        then: "neither is left behind on the Plugin class Spring never processes as a bean"
        !pluginClass.isAnnotationPresent(ComponentScan)
        !pluginClass.isAnnotationPresent(PropertySources)

        and: "both moved to the sibling - @PropertySources matters because the repeatable-container " +
                "form would otherwise be treated differently from writing @PropertySource twice"
        autoConfigClass.isAnnotationPresent(ComponentScan)
        autoConfigClass.getAnnotation(ComponentScan).value() == ['com.example.scanned'] as String[]
        autoConfigClass.isAnnotationPresent(PropertySources)
        autoConfigClass.getAnnotation(PropertySources).value()*.value()*.toList().flatten() ==
                ['classpath:one.properties', 'classpath:two.properties']
    }

    def "moveAnnotations moves an annotation the transform has no automatic knowledge of; without it the annotation stays put"() {
        given: "a marker annotation meta-annotated with nothing the transform recognises"
        String sourceTemplate = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import java.lang.annotation.ElementType
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            import java.lang.annotation.Target

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @interface VendorMarker { }

            %s
            @AutoConfiguration
            @VendorMarker
            class VendorPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when: "compiled WITHOUT moveAnnotations"
        GroovyClassLoader strandedLoader = new GroovyClassLoader(getClass().classLoader)
        strandedLoader.parseClass(String.format(sourceTemplate, '@GrailsBeans'))

        then: "the marker stays on the plugin class - the automatic set can't know about it"
        strandedLoader.loadClass('VendorPlugin').annotations*.annotationType()*.simpleName.contains('VendorMarker')
        !strandedLoader.loadClass('VendorPluginAutoConfiguration').annotations*.annotationType()*.simpleName.contains('VendorMarker')

        when: "compiled WITH moveAnnotations naming it"
        GroovyClassLoader movedLoader = new GroovyClassLoader(getClass().classLoader)
        movedLoader.parseClass(String.format(sourceTemplate, '@GrailsBeans(moveAnnotations = [VendorMarker])'))

        then: "the marker moves to the sibling like the automatically-recognised annotations do"
        !movedLoader.loadClass('VendorPlugin').annotations*.annotationType()*.simpleName.contains('VendorMarker')
        movedLoader.loadClass('VendorPluginAutoConfiguration').annotations*.annotationType()*.simpleName.contains('VendorMarker')
    }

    def "moveAnnotations rejects a non-annotation class"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(moveAnnotations = [String])
            @AutoConfiguration
            class BadMoveAnnotationsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is not an annotation type')
    }

    def "moveAnnotations is rejected on a standalone (non-Plugin) class, where it can have no effect"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.ComponentScan

            @GrailsBeans(moveAnnotations = [ComponentScan])
            @AutoConfiguration
            class StandaloneWithMoveAnnotations {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('moveAnnotations has no effect here')
    }

    def "a *GrailsPlugin class derives its sibling name by replacing the suffix with AutoConfiguration"() {
        given: "the convention that made the real I18nGrailsPlugin regenerate I18nAutoConfiguration with no attribute"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class FooGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        then: "FooGrailsPlugin -> FooAutoConfiguration, not FooGrailsPluginAutoConfiguration"
        loader.loadClass('FooAutoConfiguration').getDeclaredMethod('greeting') != null

        when:
        loader.loadClass('FooGrailsPluginAutoConfiguration')

        then:
        thrown(ClassNotFoundException)
    }

    def "autoConfigurationName overrides the *GrailsPlugin suffix convention too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'CustomName')
            @AutoConfiguration
            class BarGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        then:
        loader.loadClass('CustomName').getDeclaredMethod('greeting') != null
    }

    def "GrailsBeans(autoConfigurationName = ...) names the generated sibling instead of the default <PluginClassName>AutoConfiguration"() {
        given:
        String source = '''
            package com.example.plugins

            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'LegacyName')
            @AutoConfiguration
            class RenamedSiblingPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect: "the sibling takes the given simple name, in the plugin's own package, not the default suffix form"
        loader.loadClass('com.example.plugins.LegacyName').getDeclaredMethod('greeting') != null

        when: "the default-suffix name is looked up instead"
        loader.loadClass('com.example.plugins.RenamedSiblingPluginAutoConfiguration')

        then: "it was never generated"
        thrown(ClassNotFoundException)
    }

    def "a qualified autoConfigurationName generates the sibling in the package it names"() {
        given: "a descriptor in the package its implementation classes sit beneath, which is where a plugin descriptor goes"
        String source = '''
            package com.example

            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'com.example.web.ExampleAutoConfiguration')
            @AutoConfiguration
            class ExampleGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect: "the class the conversion replaces keeps its qualified name, which is its identity"
        loader.loadClass('com.example.web.ExampleAutoConfiguration').getDeclaredMethod('greeting') != null

        when: "the plugin's own package is looked in instead"
        loader.loadClass('com.example.ExampleAutoConfiguration')

        then: "nothing was generated there"
        thrown(ClassNotFoundException)
    }

    def "a qualified autoConfigurationName carries the annotations that move to the sibling"() {
        given:
        String source = '''
            package com.example

            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication

            @GrailsBeans(autoConfigurationName = 'com.example.web.MovedAutoConfiguration')
            @AutoConfiguration(beforeName = 'com.example.OtherAutoConfiguration')
            @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
            class MovedGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> sibling = loader.loadClass('com.example.web.MovedAutoConfiguration')

        expect: "naming a package changes where the sibling lands and nothing else about it"
        sibling.getAnnotation(AutoConfiguration).beforeName().toList() == ['com.example.OtherAutoConfiguration']
        sibling.isAnnotationPresent(ConditionalOnWebApplication)
        !loader.loadClass('com.example.MovedGrailsPlugin').isAnnotationPresent(AutoConfiguration)
    }

    def "a bare autoConfigurationName still names the sibling in the plugin's own package"() {
        given:
        String source = '''
            package com.example

            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'BareNamed')
            @AutoConfiguration
            class BareNamedGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect:
        loader.loadClass('com.example.BareNamed').getDeclaredMethod('greeting') != null
    }

    @Unroll
    def "a qualified autoConfigurationName with #description is rejected"() {
        given:
        String source = """
            package com.example

            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = '$name')
            @AutoConfiguration
            class ${simpleName}GrailsPlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is not a valid name')

        where:
        description                  | name                         | simpleName
        'a keyword for a package'    | 'com.int.Example'            | 'KeywordPackage'
        'a trailing dot'             | 'com.example.'               | 'TrailingDot'
        'a leading dot'              | '.com.example.Example'       | 'LeadingDot'
        'an empty part'              | 'com..example.Example'       | 'EmptyPart'
        'a space in a part'          | 'com.exa mple.Example'       | 'SpacedPart'
    }

    def "autoConfigurationName is rejected on a standalone (non-Plugin) class, where it can have no effect"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'Ignored')
            @AutoConfiguration
            class StandaloneWithAutoConfigurationName {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('autoConfigurationName has no effect here')
    }

    def "autoConfigurationName that is not a valid Java identifier falls back to the default sibling name with an error"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'not a valid name!')
            @AutoConfiguration
            class InvalidAutoConfigurationNamePlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is not a valid name')
    }

    def "autoConfigurationName given explicitly as an empty string is rejected, not silently treated as unset"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = '')
            @AutoConfiguration
            class BlankAutoConfigurationNamePlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('must not be blank')
    }

    def "autoConfigurationName that is a reserved keyword is rejected"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans(autoConfigurationName = 'int')
            @AutoConfiguration
            class KeywordAutoConfigurationNamePlugin extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is not a valid name')
    }

    @Unroll
    def "autoConfigurationName colliding with #description is a plain Groovy duplicate-class compile error"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            $extraClass

            @GrailsBeans(autoConfigurationName = '$collidingName')
            @AutoConfiguration
            class $pluginName extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('duplicate class')

        where:
        description                        | extraClass               | collidingName    | pluginName
        "the plugin's own simple name"     | ''                       | 'SelfCollision'  | 'SelfCollision'
        'another class in the same source' | 'class Existing { }'     | 'Existing'       | 'OtherCollisionPlugin'
    }

    def "a Plugin subclass using @GrailsBeans without @AutoConfiguration fails to compile"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin

            @GrailsBeans
            class PluginWithoutAutoConfiguration extends Plugin {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('must also be annotated @AutoConfiguration')
    }

    def "compiles under @CompileStatic"() {
        given:
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class CompileStaticFixture {
                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)

        then:
        fixture.getDeclaredConstructor().newInstance().greeting() == 'hello'
    }

    def "annotate(...)'s named-argument syntax compiles under @CompileStatic"() {
        given: "the beans property is stripped before static type-checking ever runs, so the " +
                "DSL's Map-literal named-args never reach the type checker"
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.core.annotation.Order

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class AnnotateCompileStaticFixture {
                def beans = {
                    bean('greeting', String).annotate(Order, value: 1) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)

        then:
        fixture.getDeclaredMethod('greeting').getAnnotation(Order).value() == 1
        fixture.getDeclaredConstructor().newInstance().greeting() == 'hello'
    }

    def "compiles under @CompileStatic on a Plugin subclass"() {
        given:
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class CompileStaticPluginFixture extends Plugin {
                String version = '1.0'

                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }

                @Override
                void doWithApplicationContext() {
                    String x = 'statically typed local'
                }
            }
        '''

        when:
        Class<?> pluginClass = compile(source)
        Class<?> autoConfigClass = new GroovyClassLoader(pluginClass.classLoader).loadClass('CompileStaticPluginFixtureAutoConfiguration')

        then:
        autoConfigClass.getDeclaredConstructor().newInstance().greeting() == 'hello'
    }

    def "field(...) and method(...) resolve correctly from a bean() closure under @CompileStatic"() {
        given: "a field and a private helper method are relocated from the DSL closure into the " +
                "generated class's own members, and this proves a sibling bean() referencing them " +
                "by simple name still resolves once static type checking examines the final class"
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class CompileStaticMembersFixture {
                def beans = {
                    field('suffix', String).annotate(Value, value: '${greeting.suffix:!!!}')

                    method('yell', String) { String input ->
                        input.toUpperCase() + (suffix ?: '')
                    }

                    bean('yelledGreeting', String) {
                        yell('hello')
                    }
                }
            }
        '''

        when:
        Class<?> fixture = compile(source)
        def instance = fixture.getDeclaredConstructor().newInstance()
        def suffixField = fixture.getDeclaredField('suffix')
        suffixField.accessible = true
        suffixField.set(instance, '!!!')

        then:
        instance.yelledGreeting() == 'HELLO!!!'
    }

    def "field(...) and method(...) resolve correctly on the Plugin-subclass sibling under @CompileStatic"() {
        given:
        String source = '''
            import groovy.transform.CompileStatic
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class CompileStaticMembersPluginFixture extends Plugin {
                String version = '1.0'

                def beans = {
                    field('suffix', String).annotate(Value, value: '${greeting.suffix:!!!}')

                    method('yell', String) { String input ->
                        input.toUpperCase() + (suffix ?: '')
                    }

                    bean('yelledGreeting', String) {
                        yell('hello')
                    }
                }
            }
        '''

        when:
        Class<?> pluginClass = compile(source)
        Class<?> autoConfigClass = new GroovyClassLoader(pluginClass.classLoader)
                .loadClass('CompileStaticMembersPluginFixtureAutoConfiguration')
        def instance = autoConfigClass.getDeclaredConstructor().newInstance()
        def suffixField = autoConfigClass.getDeclaredField('suffix')
        suffixField.accessible = true
        suffixField.set(instance, '!!!')

        then:
        instance.yelledGreeting() == 'HELLO!!!'
    }

    def "a realistic i18n-plugin-shaped conversion compiles and behaves correctly"() {
        given: "field(...)/method(...)/bean(...) together, modelled on the real conversion now " +
                "live in org.grails.plugins.i18n.I18nGrailsPlugin - injected config fields feeding a " +
                "strategy-selecting helper method and a multi-field-dependent bean, each bean backing " +
                "off an existing same-named bean the way the real plugin does. LocaleResolver stands " +
                "in for org.springframework.web.servlet.LocaleResolver (spring-webmvc isn't a " +
                "dependency of this module) but the DSL usage is identical either way"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
            import org.springframework.boot.autoconfigure.condition.SearchStrategy
            import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration
            import org.springframework.context.support.ReloadableResourceBundleMessageSource

            interface LocaleResolver {
                String describe()
            }

            class CookieLocaleResolver implements LocaleResolver {
                String describe() { 'cookie' }
            }

            class SessionLocaleResolver implements LocaleResolver {
                String describe() { 'session' }
            }

            @GrailsBeans
            @AutoConfiguration(before = MessageSourceAutoConfiguration)
            class I18nStyleGrailsPlugin extends Plugin {

                String version = "1.0"

                def beans = {
                    field("encoding", String).value("grails.views.gsp.encoding", "UTF-8")
                    field("localeResolverType", String).value("grails.i18n.locale.resolver", "session")

                    method("buildLocaleResolver", LocaleResolver) {
                        localeResolverType?.toLowerCase() == "cookie" ? new CookieLocaleResolver() : new SessionLocaleResolver()
                    }

                    bean(LocaleResolver).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                        buildLocaleResolver()
                    }

                    method("buildMessageSource", ReloadableResourceBundleMessageSource) {
                        def source = new ReloadableResourceBundleMessageSource(basename: "WEB-INF/grails-app/i18n/messages")
                        source.defaultEncoding = encoding
                        source
                    }

                    bean("messageSource", ReloadableResourceBundleMessageSource)
                            .conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                        buildMessageSource()
                    }
                }

                @Override
                void doWithApplicationContext() {
                }
            }
        '''

        when: "the *GrailsPlugin suffix derives the sibling name, exactly as the real conversion relies on"
        Class<?> pluginClass = compile(source)
        Class<?> autoConfigClass = new GroovyClassLoader(pluginClass.classLoader).loadClass('I18nStyleAutoConfiguration')
        def instance = autoConfigClass.getDeclaredConstructor().newInstance()
        def localeResolverTypeField = autoConfigClass.getDeclaredField('localeResolverType')
        localeResolverTypeField.accessible = true
        localeResolverTypeField.set(instance, 'cookie')
        def encodingField = autoConfigClass.getDeclaredField('encoding')
        encodingField.accessible = true
        encodingField.set(instance, 'ISO-8859-1')

        then: "the strategy-selecting helper, driven by an injected field, picks the right resolver"
        instance.localeResolver().describe() == 'cookie'

        and: "the second bean, built from a different helper reading a different field, also works"
        instance.messageSource().defaultEncoding == 'ISO-8859-1'

        and: "every bean backs off an existing same-named bean, matching the real plugin's semantics"
        autoConfigClass.getDeclaredMethod('localeResolver')
                .getAnnotation(ConditionalOnMissingBean).search() == SearchStrategy.CURRENT
    }

    def "compiles under @GrailsCompileStatic on a Plugin subclass"() {
        given:
        String source = '''
            import grails.compiler.GrailsCompileStatic
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @GrailsCompileStatic
            @AutoConfiguration
            class GrailsCompileStaticPluginFixture extends Plugin {
                String version = '1.0'

                def beans = {
                    bean('greeting', String) {
                        'hello'
                    }
                }
            }
        '''

        when:
        Class<?> pluginClass = compile(source)
        Class<?> autoConfigClass = new GroovyClassLoader(pluginClass.classLoader).loadClass('GrailsCompileStaticPluginFixtureAutoConfiguration')

        then:
        autoConfigClass.getDeclaredConstructor().newInstance().greeting() == 'hello'
    }

    private static final String PLUGIN_FIXTURE_TEMPLATE = '''
        import grails.compiler.beans.GrailsBeans
        import grails.plugins.Plugin
        import org.springframework.boot.autoconfigure.AutoConfiguration
        %s

        @GrailsBeans
        %s
        @AutoConfiguration
        class DispatchFixturePlugin extends Plugin {
            String version = '1.0'

            def beans = {
                bean('greeting', String) {
                    'hello'.toUpperCase()
                }
            }
        }
    '''

    private static final String STANDALONE_FIXTURE_TEMPLATE = '''
        import grails.compiler.beans.GrailsBeans
        import org.springframework.boot.autoconfigure.AutoConfiguration
        %s

        @GrailsBeans
        %s
        @AutoConfiguration
        class DispatchFixtureStandalone {
            def beans = {
                bean('greeting', String) {
                    'hello'.toUpperCase()
                }
            }
        }
    '''

    private File compileToRealClassFiles(String template, String staticAnnotation, String fileName, String subDir) {
        String annotationImport = staticAnnotation == 'GrailsCompileStatic' ?
                'import grails.compiler.GrailsCompileStatic' : 'import groovy.transform.CompileStatic'
        String source = String.format(template,
                staticAnnotation ? annotationImport : '',
                staticAnnotation ? "@${staticAnnotation}" : '')
        File destDir = new File(tempDir, subDir)
        CompilerConfiguration config = new CompilerConfiguration()
        config.targetDirectory = destDir
        CompilationUnit unit = new CompilationUnit(config, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource(fileName, source)
        unit.compile(Phases.OUTPUT)
        destDir
    }

    private boolean usesInvokeDynamic(File classFile) {
        String javap = "${System.getProperty('java.home')}/bin/javap"
        Process process = [javap, '-c', '-p', classFile.absolutePath].execute()
        process.waitFor()
        process.text.contains('invokedynamic')
    }

    def "the standalone form's @Bean methods are statically dispatched when @CompileStatic is present"() {
        given: "the same DSL compiled with and without @CompileStatic on the annotated class"
        File staticDir = compileToRealClassFiles(STANDALONE_FIXTURE_TEMPLATE, 'CompileStatic', 'Static.groovy', 'standalone-static')
        File dynamicDir = compileToRealClassFiles(STANDALONE_FIXTURE_TEMPLATE, null, 'Dynamic.groovy', 'standalone-dynamic')

        expect: "the generated greeting() method is compiled the same way as everything else on the class"
        !usesInvokeDynamic(new File(staticDir, 'DispatchFixtureStandalone.class'))
        usesInvokeDynamic(new File(dynamicDir, 'DispatchFixtureStandalone.class'))
    }

    def "the Plugin-subclass sibling's @Bean methods are statically dispatched when @CompileStatic is present"() {
        given: "the same DSL compiled with and without @CompileStatic on the Plugin subclass"
        File staticDir = compileToRealClassFiles(PLUGIN_FIXTURE_TEMPLATE, 'CompileStatic', 'StaticPlugin.groovy', 'plugin-static')
        File dynamicDir = compileToRealClassFiles(PLUGIN_FIXTURE_TEMPLATE, null, 'DynamicPlugin.groovy', 'plugin-dynamic')

        expect: "the transform explicitly applies static compilation after generating the sibling"
        !usesInvokeDynamic(new File(staticDir, 'DispatchFixturePluginAutoConfiguration.class'))
        usesInvokeDynamic(new File(dynamicDir, 'DispatchFixturePluginAutoConfiguration.class'))
    }

    def "the Plugin-subclass sibling's @Bean methods are statically dispatched under @GrailsCompileStatic"() {
        given:
        File staticDir = compileToRealClassFiles(
                PLUGIN_FIXTURE_TEMPLATE, 'GrailsCompileStatic', 'GrailsStaticPlugin.groovy', 'plugin-grails-static')

        expect:
        !usesInvokeDynamic(new File(staticDir, 'DispatchFixturePluginAutoConfiguration.class'))
    }


    def "an empty beans block on a plugin generates no sibling and leaves the plugin's annotations alone"() {
        given: "a plugin whose beans block declares nothing"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication

            @GrailsBeans
            @AutoConfiguration
            @ConditionalOnWebApplication
            class EmptyBeansGrailsPlugin extends Plugin {
                def beans = { }
            }
        '''

        when: "it compiles without error"
        Class<?> plugin = compile(source)

        then: "the plugin keeps the annotations that would otherwise have been moved onto a sibling"
        plugin.annotations*.annotationType()*.simpleName.containsAll(['AutoConfiguration', 'ConditionalOnWebApplication'])

        and: "the DSL scaffolding is still stripped"
        !plugin.declaredFields*.name.contains('beans')

        when: "the sibling a non-empty block would have generated is looked up"
        plugin.classLoader.loadClass('EmptyBeansAutoConfiguration')

        then: "it was never generated, so nothing bean-less is registered as an auto-configuration"
        thrown(ClassNotFoundException)
    }

    def "bean(name, Type, Implementation) declares the interface and constructs the implementation"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ImplementationBeans {
                def beans = {
                    bean('greeter', Greeter, EnglishGreeter)
                }
            }

            interface Greeter { String greet() }
            class EnglishGreeter implements Greeter { String greet() { 'hello' } }
        '''

        when:
        Class<?> beans = compile(source)
        def method = beans.getDeclaredMethod('greeter')

        then: "the declared type is what consumers inject"
        method.returnType.simpleName == 'Greeter'
        method.getAnnotation(Bean).value() == ['greeter'] as String[]

        and: "the body constructs the implementation"
        method.invoke(beans.getDeclaredConstructor().newInstance()).greet() == 'hello'
    }

    def "bean(Type, Implementation) with no name derives the name from the declared type, not the implementation"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class DerivedNameImplementationBeans {
                def beans = {
                    bean(Greeter, EnglishGreeter)
                }
            }

            interface Greeter { String greet() }
            class EnglishGreeter implements Greeter { String greet() { 'hello' } }
        '''

        when:
        Class<?> beans = compile(source)

        then: "the bean is named after the contract it satisfies"
        beans.getDeclaredMethod('greeter').getAnnotation(Bean).value() == ['greeter'] as String[]
    }

    def "bean(name, Type, Implementation) takes its constructor arguments from the closure parameters"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class InjectedImplementationBeans {
                def beans = {
                    bean('suffix', String) { '!' }
                    bean('greeter', Greeter, EnglishGreeter) { String suffix -> }
                }
            }

            interface Greeter { String greet() }
            class EnglishGreeter implements Greeter {
                private final String suffix
                EnglishGreeter(String suffix) { this.suffix = suffix }
                String greet() { 'hello' + suffix }
            }
        '''

        when:
        Class<?> beans = compile(source)
        def method = beans.getDeclaredMethod('greeter', String)

        then: "the parameter is the injection point and the constructor argument"
        method.returnType.simpleName == 'Greeter'
        method.invoke(beans.getDeclaredConstructor().newInstance(), '!').greet() == 'hello!'
    }

    def "bean(name, Type, Implementation) chains with the qualifiers"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.core.annotation.Order

            @GrailsBeans
            @AutoConfiguration
            class QualifiedImplementationBeans {
                def beans = {
                    bean('greeter', Greeter, EnglishGreeter).primary().lazy().annotate(Order, value: 3)
                }
            }

            interface Greeter { String greet() }
            class EnglishGreeter implements Greeter { String greet() { 'hello' } }
        '''

        when:
        def method = compile(source).getDeclaredMethod('greeter')

        then:
        method.isAnnotationPresent(Primary)
        method.isAnnotationPresent(Lazy)
        method.getAnnotation(Order).value() == 3
    }

    def "rejects a factory closure body alongside an implementation type, which would answer the same question twice"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ContradictoryImplementationBeans {
                def beans = {
                    bean('greeter', Greeter, EnglishGreeter) { new FrenchGreeter() }
                }
            }

            interface Greeter { String greet() }
            class EnglishGreeter implements Greeter { String greet() { 'hello' } }
            class FrenchGreeter implements Greeter { String greet() { 'bonjour' } }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('already declares what to construct')
    }

    def "rejects an implementation that is not a subtype of the declared type"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UnrelatedImplementationBeans {
                def beans = {
                    bean('greeter', Greeter, Stranger)
                }
            }

            interface Greeter { String greet() }
            class Stranger { }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('Stranger is not a Greeter')
    }

    def "rejects an abstract implementation type"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AbstractImplementationBeans {
                def beans = {
                    bean('greeter', Greeter, AbstractGreeter)
                }
            }

            interface Greeter { String greet() }
            abstract class AbstractGreeter implements Greeter { }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('cannot be the implementation')
    }

    def "the bodyless-interface error points at the implementation form"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BodylessInterfaceBeans {
                def beans = {
                    bean('greeter', Greeter)
                }
            }

            interface Greeter { String greet() }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('name the implementation: bean(Greeter, SomeImplementation)')
    }

    def "field(...) and method(...) do not take an implementation type"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class FieldImplementationBeans {
                def beans = {
                    field('greeter', Greeter, EnglishGreeter)
                }
            }

            interface Greeter { String greet() }
            class EnglishGreeter implements Greeter { String greet() { 'hello' } }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('field(...) requires a type, optionally preceded by a name')
    }

    def "the implementation type settles the declared type's type arguments without restating them"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class InferredFromImplementationBeans {
                def beans = {
                    bean('auditor', Auditor, LongAuditor)
                }
            }

            interface Auditor<T> { T current() }
            class LongAuditor implements Auditor<Long> { Long current() { 1L } }
        '''

        when:
        def method = compile(source).getDeclaredMethod('auditor')

        then: "the generic signature Spring resolves against is there, unstated"
        method.genericReturnType.toString().contains('Auditor<java.lang.Long>')
    }

    def "a factory body that is just a construction settles them too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class InferredFromBodyBeans {
                def beans = {
                    bean('auditor', Auditor) { new LongAuditor() }
                }
            }

            interface Auditor<T> { T current() }
            class LongAuditor implements Auditor<Long> { Long current() { 1L } }
        '''

        when:
        def method = compile(source).getDeclaredMethod('auditor')

        then:
        method.genericReturnType.toString().contains('Auditor<java.lang.Long>')
    }

    def "an explicit typeArguments still wins over what the construction would prove"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ExplicitOverInferredBeans {
                def beans = {
                    bean('numbers', List).typeArguments(Number) { new ArrayList<Number>() }
                }
            }
        '''

        when:
        def method = compile(source).getDeclaredMethod('numbers')

        then:
        method.genericReturnType.toString().contains('List<java.lang.Number>')
    }

    def "infers nothing when the construction proves nothing: #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class NotInferredBeans {
                def beans = {
                    bean('holder', Holder) { $body }
                }
            }

            interface Holder<T> { T get() }
            class GenericBox<T> implements Holder<T> { T value; T get() { value } }
            class StringBox implements Holder<String> { String get() { 'x' } }
        """

        when:
        def method = compile(source).getDeclaredMethod('holder')

        then: "the raw type stands, exactly as it did before inference existed"
        method.genericReturnType.toString() == 'interface Holder'

        where:
        description                           | body
        'the construction is raw'             | 'new GenericBox()'
        'the body is not a bare construction' | 'def b = new StringBox(); b'
    }

    def "a parameterized construction proves the declared type's arguments as well as a bound implementation does"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class InferredFromParameterizedConstructionBeans {
                def beans = {
                    bean('holder', Holder) { new GenericBox<String>() }
                }
            }

            interface Holder<T> { T get() }
            class GenericBox<T> implements Holder<T> { T value; T get() { value } }
        '''

        when:
        def method = compile(source).getDeclaredMethod('holder')

        then:
        method.genericReturnType.toString().contains('Holder<java.lang.String>')
    }

    def "a bodyless bean on a generic type is left raw, since it proves only its own placeholders"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BodylessGenericBeans {
                def beans = {
                    bean('names', ArrayList)
                }
            }
        '''

        when:
        def method = compile(source).getDeclaredMethod('names')

        then:
        method.returnType == ArrayList
        method.genericReturnType.toString() == 'class java.util.ArrayList'
    }

    def "bean(name) takes its type from the construction its body ends in"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ConstructedTypeBeans {
                static final String CACHE_BEAN = 'namespaceCache'

                def beans = {
                    bean(CACHE_BEAN) { new NamespaceCache('TEST-', 3600) }

                    bean('cacheUser') { NamespaceCache cache ->
                        String prefix = cache.prefix
                        new CacheUser(cache, prefix)
                    }
                }
            }

            class NamespaceCache {
                final String prefix
                final int ttl
                NamespaceCache(String prefix, int ttl) { this.prefix = prefix; this.ttl = ttl }
            }

            class CacheUser {
                final NamespaceCache cache
                final String prefix
                CacheUser(NamespaceCache cache, String prefix) { this.cache = cache; this.prefix = prefix }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> beans = loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(beans)

        when:
        context.refresh()

        then: "each method is declared as the type its body constructs, under the name given"
        beans.getDeclaredMethod('namespaceCache').returnType.simpleName == 'NamespaceCache'
        beans.getDeclaredMethod('namespaceCache').getAnnotation(Bean).value() == ['namespaceCache'] as String[]
        beans.getDeclaredMethod('cacheUser', loader.loadClass('NamespaceCache')).returnType.simpleName == 'CacheUser'

        and: "so Spring finds them by that type, and injects one into the other"
        context.getBean(loader.loadClass('NamespaceCache')).prefix == 'TEST-'
        context.getBean('cacheUser').cache.is(context.getBean('namespaceCache'))
        context.getBean('cacheUser').prefix == 'TEST-'

        cleanup:
        context?.close()
    }

    def "bean(name) declares a parameterized construction's type arguments too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ConstructedGenericBeans {
                def beans = {
                    bean('topicService') { new EntityService<Topic>(Topic, false) }
                    bean('replyService') { new EntityService<Reply>(Reply, true) }

                    bean('forum') { EntityService<Reply> replies ->
                        new Forum(replies)
                    }
                }
            }

            class Topic { }
            class Reply { }

            class EntityService<T> {
                final Class<T> type
                final boolean readOnly
                EntityService(Class<T> type, boolean readOnly) { this.type = type; this.readOnly = readOnly }
            }

            class Forum {
                final EntityService<Reply> replies
                Forum(EntityService<Reply> replies) { this.replies = replies }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> beans = loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(beans)

        when:
        context.refresh()

        then: "the generic signature carries the arguments written in the construction"
        beans.getDeclaredMethod('topicService').genericReturnType.typeName == 'EntityService<Topic>'
        beans.getDeclaredMethod('replyService').genericReturnType.typeName == 'EntityService<Reply>'

        and: "which is what lets Spring pick between two beans of one raw type"
        context.getBean('forum').replies.is(context.getBean('replyService'))

        cleanup:
        context?.close()
    }

    def "bean { new Type() } with neither name nor type is named after the type it constructs"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UnnamedConstructedBeans {
                def beans = {
                    bean { new LocalCache('x') }
                    bean().primary() { new URLHelper() }
                }
            }

            class LocalCache {
                final String name
                LocalCache(String name) { this.name = name }
            }

            class URLHelper { }
        '''

        when:
        Class<?> beans = compile(source)

        then: "the name is the one bean(Type) would derive"
        beans.getDeclaredMethod('localCache').getAnnotation(Bean).value() == ['localCache'] as String[]
        beans.getDeclaredMethod('localCache').returnType.simpleName == 'LocalCache'
        beans.getDeclaredMethod('URLHelper').getAnnotation(Bean).value() == ['URLHelper'] as String[]

        and: "qualifiers chain onto it as onto any other bean"
        beans.getDeclaredMethod('URLHelper').isAnnotationPresent(Primary)
    }

    def "bean(name) with no type chains qualifiers"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class QualifiedConstructedBeans {
                def beans = {
                    bean('cache').primary().lazy().conditionalOnMissingBean() { new LocalCache() }
                    bean('names').typeArguments(String) { new Box() }
                }
            }

            class LocalCache { }
            class Box<T> { }
        '''

        when:
        Class<?> beans = compile(source)
        def cache = beans.getDeclaredMethod('cache')

        then:
        cache.returnType.simpleName == 'LocalCache'
        cache.isAnnotationPresent(Primary)
        cache.isAnnotationPresent(Lazy)
        cache.isAnnotationPresent(ConditionalOnMissingBean)

        and: ".typeArguments(...) parameterizes a raw construction's type, as it does a named one"
        beans.getDeclaredMethod('names').genericReturnType.typeName == 'Box<java.lang.String>'
    }

    def "bean(name) with an anonymous class declares the type it implements or extends"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AnonymousConstructedBeans {
                def beans = {
                    bean('greeter') {
                        new Greeter() {
                            String greet() { 'hello' }
                        }
                    }

                    bean('holder') {
                        new Holder<String>() {
                            String get() { 'held' }
                        }
                    }

                    bean('base') {
                        new BaseGreeter() {
                            String greet() { 'based' }
                        }
                    }
                }
            }

            interface Greeter { String greet() }
            interface Holder<T> { T get() }
            abstract class BaseGreeter { abstract String greet() }
        '''

        when:
        Class<?> beans = compile(source)
        def instance = beans.getDeclaredConstructor().newInstance()

        then:
        beans.getDeclaredMethod('greeter').returnType.simpleName == 'Greeter'
        beans.getDeclaredMethod('holder').genericReturnType.typeName == 'Holder<java.lang.String>'
        beans.getDeclaredMethod('base').returnType.simpleName == 'BaseGreeter'

        and:
        instance.greeter().greet() == 'hello'
        instance.holder().get() == 'held'
        instance.base().greet() == 'based'
    }

    def "bean(name) with a raw construction of a generic type declares it raw"() {
        given:
        String source = '''
            import java.util.function.Supplier
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class RawConstructedBeans {
                def beans = {
                    bean('box') { new Box() }
                    bean('provided') {
                        new Supplier() {
                            Object get() { 's' }
                        }
                    }
                    bean('consumer') { Supplier<String> provided -> new Consumer(provided.get()) }
                }
            }

            class Box<T> { }
            class Consumer {
                final String value
                Consumer(String value) { this.value = value }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> beans = loader.parseClass(source)

        when:
        def context = refreshed(loader, beans)

        then: "both ordinary and anonymous raw constructions stay raw so Spring injects them into parameterized targets"
        beans.getDeclaredMethod('box').genericReturnType.typeName == 'Box'
        beans.getDeclaredMethod('provided').genericReturnType.typeName == 'java.util.function.Supplier'
        context.getBean('consumer').value == 's'

        cleanup:
        context?.close()
    }

    def "bean(name) compiles under @CompileStatic"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @CompileStatic
            @GrailsBeans
            @AutoConfiguration
            class StaticConstructedBeans {
                def beans = {
                    bean('box') { new Box<String>('static') }
                    bean('boxUser') { Box<String> box -> new BoxUser(box.value.toUpperCase()) }
                }
            }

            @CompileStatic
            class Box<T> {
                final T value
                Box(T value) { this.value = value }
            }

            @CompileStatic
            class BoxUser {
                final String value
                BoxUser(String value) { this.value = value }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> beans = loader.parseClass(source)
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(beans)

        when:
        context.refresh()

        then:
        beans.getDeclaredMethod('box').genericReturnType.typeName == 'Box<java.lang.String>'
        context.getBean('boxUser').value == 'STATIC'

        cleanup:
        context?.close()
    }

    def "a bean that names no type is refused when #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UninferableBeans {
                def beans = {
                    $statement
                }
            }

            class Hierarchy {
                static Hierarchy fromString(String text) { new Hierarchy() }
            }
            class Box<T> { }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(message)

        where:
        description                               | statement                                                   | message
        'its body ends in a factory method call'  | "bean('roleHierarchy') { Hierarchy.fromString('a > b') }"   | 'bean("roleHierarchy") { ... } names no type, so its body has to end in the construction it declares'
        'the body is only a local'                | "bean('hierarchy') { def h = new Hierarchy(); h }"          | 'name the type: bean("hierarchy", SomeType) { ... }'
        'it has no body'                          | "bean('hierarchy')"                                         | 'bean("hierarchy") { ... } names no type'
        'its body is empty'                       | "bean('hierarchy') { }"                                     | 'bean("hierarchy") { ... } names no type'
        'neither name nor type, and no body'      | 'bean()'                                                    | 'name the type: bean(SomeType) { ... }'
        'neither name nor type, nor construction' | "bean { Hierarchy.fromString('a') }"                        | 'bean { ... } names no type'
        'its construction is a diamond'           | "bean('box') { new Box<>() }"                               | 'new Box<>() leaves the type arguments to be inferred from that type'
        'its anonymous construction is a diamond' | "bean('box') { new Box<>() { } }"                           | 'new Box<>() leaves the type arguments to be inferred from that type'
    }

    def "a name declared twice is caught when one declaration takes its type from the construction"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class DuplicateConstructedBeans {
                def beans = {
                    $first
                    $second
                }
            }

            class LocalCache { }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('"localCache" is already used as the Spring bean name of another bean(...) statement')

        where:
        first                                       | second
        "bean('localCache') { new LocalCache() }"   | "bean('localCache', LocalCache)"
        'bean { new LocalCache() }'                 | 'bean(LocalCache)'
    }

    def "a unit test's beans may take their type from the construction"() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class ConstructedTypeFixtureSpec implements org.grails.testing.GrailsUnitTest {
                def beans = {
                    bean('reportCache') { new ConstructedReportCache('TEST-') }
                }
            }

            class ConstructedReportCache {
                final String prefix
                ConstructedReportCache(String prefix) { this.prefix = prefix }
            }
        '''

        when:
        loader.parseClass(source)
        Class<?> configuration = loader.loadClass('ConstructedTypeFixtureSpec$BeansConfiguration')
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(configuration)
        context.refresh()

        then:
        configuration.getDeclaredMethod('reportCache').returnType.simpleName == 'ConstructedReportCache'
        context.getBean(loader.loadClass('ConstructedReportCache')).prefix == 'TEST-'

        cleanup:
        context?.close()
    }

    private static final String BY_NAME_TYPES = '''
        class PermissionService { }

        class AuditService { }

        class PatientService {
            PermissionService permissionService
            def auditService
            def missingService
            String greeting
        }
    '''

    private static AnnotationConfigApplicationContext refreshed(ClassLoader loader, Class<?>... classes) {
        def context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(classes)
        context.refresh()
        context
    }

    def "autowireByName() fills the bean's properties from the beans of the same names, as a Grails service's are"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ByNameBeans {
                def beans = {
                    bean(PermissionService)
                    bean(AuditService)
                    bean('greeting', String) { 'hello' }

                    bean(PatientService).autowireByName()
                    bean('unwiredPatientService', PatientService)
                }
            }
        ''' + BY_NAME_TYPES

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)

        when:
        def context = refreshed(loader, loader.parseClass(source))
        def patientService = context.getBean('patientService')

        then: "typed and untyped properties alike are filled by their names"
        patientService.permissionService.is(context.getBean('permissionService'))
        patientService.auditService.is(context.getBean('auditService'))

        and: "a property no bean is named after is left alone, and a simple-typed one is never autowired"
        patientService.missingService == null
        patientService.greeting == null

        and: "without the qualifier nothing is filled"
        context.getBean('unwiredPatientService').permissionService == null
        context.getBean('unwiredPatientService').auditService == null

        cleanup:
        context?.close()
    }

    def "autowireByName() applies after a factory body, and to the bean the body returns"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ByNameBodyBeans {
                def beans = {
                    bean(PermissionService)
                    bean(AuditService)

                    bean('special').autowireByName().primary() { new PatientService(greeting: 'set in the body') }
                    bean('subtype', Object).autowireByName() { new PatientService() }
                    bean('static', PatientService).staticMethod().autowireByName()
                }
            }
        ''' + BY_NAME_TYPES

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)

        when:
        def context = refreshed(loader, loader.parseClass(source))

        then: "what the body set is kept, and the rest is filled"
        context.getBean('special').greeting == 'set in the body'
        context.getBean('special').permissionService.is(context.getBean('permissionService'))

        and: "the properties are the constructed object's, not the declared type's"
        context.getBean('subtype').auditService.is(context.getBean('auditService'))

        and: "a static factory method's bean is filled too"
        context.getBean('static').permissionService.is(context.getBean('permissionService'))

        cleanup:
        context?.close()
    }

    def "autowireByName() resolves beans that refer to each other, as Grails services may"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class CircularByNameBeans {
                def beans = {
                    bean(OrderService).autowireByName()
                    bean(InvoiceService).autowireByName()
                }
            }

            class OrderService { def invoiceService }
            class InvoiceService { def orderService }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)

        when:
        def context = refreshed(loader, loader.parseClass(source))

        then:
        context.getBean('orderService').invoiceService.is(context.getBean('invoiceService'))
        context.getBean('invoiceService').orderService.is(context.getBean('orderService'))

        cleanup:
        context?.close()
    }

    def "autowireByName() keeps an @Import the class already declares"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration
            import org.springframework.context.annotation.Import

            @GrailsBeans
            @AutoConfiguration
            @Import(PermissionConfiguration)
            class ImportingByNameBeans {
                def beans = {
                    bean(AuditService)
                    bean(PatientService).autowireByName()
                }
            }

            @Configuration(proxyBeanMethods = false)
            class PermissionConfiguration {
                @Bean
                PermissionService permissionService() { new PermissionService() }
            }
        ''' + BY_NAME_TYPES

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)

        when:
        def context = refreshed(loader, loader.parseClass(source))
        def patientService = context.getBean('patientService')

        then: "the class imported before is still imported, and its bean is found by name like any other"
        patientService.permissionService.is(context.getBean('permissionService'))
        patientService.auditService.is(context.getBean('auditService'))

        cleanup:
        context?.close()
    }

    def "autowireByName() preserves composed @Import annotations using @AliasFor on @Configuration(proxyBeanMethods = #proxyBeanMethods)"() {
        given:
        String source = """
            import java.lang.annotation.ElementType
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            import java.lang.annotation.Target

            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration
            import org.springframework.context.annotation.Import
            import org.springframework.core.annotation.AliasFor

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @Import([])
            @interface UseConfig {
                @AliasFor(annotation = Import, attribute = 'value')
                Class<?>[] value()
            }

            class ComposedHelper { }

            class ComposedService {
                ComposedHelper helper
            }

            @Configuration(proxyBeanMethods = false)
            class DependencyConfig {
                @Bean
                ComposedHelper helper() { new ComposedHelper() }
            }

            @UseConfig(DependencyConfig)
            @GrailsBeans
            @Configuration(proxyBeanMethods = ${proxyBeanMethods})
            class ComposedImportByNameHost {
                def beans = {
                    bean('service', ComposedService).autowireByName()
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        Class<?> hostClass = loader.loadClass('ComposedImportByNameHost')

        when:
        def context = refreshed(loader, hostClass)

        then: "the composed @Import is not shadowed, so helper stays in the context and wires into service"
        context.containsBean('helper')
        context.getBean('service').helper.is(context.getBean('helper'))
        hostClass.getDeclaredAnnotation(Import) == null

        cleanup:
        context?.close()

        where:
        proxyBeanMethods << [false, true]
    }

    def "autowireByName() preserves multi-level composed @AliasFor imports when loaded from compiled bytecode via @Import"() {
        given:
        Path classesDir = Files.createTempDirectory('beans-dsl-composed-import-bytecode')
        CompilerConfiguration compilerConfig = new CompilerConfiguration()
        compilerConfig.targetDirectory = classesDir.toFile()
        CompilationUnit unit = new CompilationUnit(compilerConfig, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource('ComposedImportBytecode.groovy', '''
            package example.composedimport

            import java.lang.annotation.ElementType
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            import java.lang.annotation.Target

            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration
            import org.springframework.context.annotation.Import
            import org.springframework.core.annotation.AliasFor

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @Import([])
            @interface UseConfigLevel1 {
                @AliasFor(annotation = Import, attribute = 'value')
                Class<?>[] value()
            }

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @UseConfigLevel1([])
            @interface UseConfigLevel2 {
                @AliasFor(annotation = UseConfigLevel1, attribute = 'value')
                Class<?>[] value()
            }

            class BytecodeHelper { }

            class BytecodeService {
                BytecodeHelper helper
            }

            @Configuration(proxyBeanMethods = false)
            class BytecodeDependencyConfig {
                @Bean
                BytecodeHelper helper() { new BytecodeHelper() }
            }

            @UseConfigLevel2(BytecodeDependencyConfig)
            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class BytecodeByNameHost {
                def beans = {
                    bean('service', BytecodeService).autowireByName()
                }
            }

            @Configuration(proxyBeanMethods = false)
            @Import(BytecodeByNameHost)
            class BytecodeImporter {
            }
        ''')
        unit.compile()
        URLClassLoader runtimeLoader = new URLClassLoader([classesDir.toUri().toURL()] as URL[], getClass().classLoader)

        when: 'registered via ScannedGenericBeanDefinition so Spring parses bytecode metadata rather than reflection'
        MetadataReader reader = new CachingMetadataReaderFactory(runtimeLoader)
                .getMetadataReader('example.composedimport.BytecodeImporter')
        ScannedGenericBeanDefinition definition = new ScannedGenericBeanDefinition(reader)
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.classLoader = runtimeLoader
        context.registerBeanDefinition('bytecodeImporter', definition)
        context.refresh()

        then:
        definition.metadata != null
        !(definition.metadata instanceof StandardAnnotationMetadata)
        context.containsBean('helper')
        context.getBean('service').helper.is(context.getBean('helper'))

        cleanup:
        context?.close()
        runtimeLoader?.close()
        classesDir?.toFile()?.deleteDir()
    }

    def "autowireByName() preserves composed @Import annotations on a plugin descriptor's sibling auto-configuration"() {
        given:
        String source = '''
            import java.lang.annotation.ElementType
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            import java.lang.annotation.Target

            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration
            import org.springframework.context.annotation.Import
            import org.springframework.core.annotation.AliasFor

            @Target(ElementType.TYPE)
            @Retention(RetentionPolicy.RUNTIME)
            @Import([])
            @interface UsePluginConfig {
                @AliasFor(annotation = Import, attribute = 'value')
                Class<?>[] value()
            }

            class PluginHelper { }

            class PluginService {
                PluginHelper helper
            }

            @Configuration(proxyBeanMethods = false)
            class PluginDependencyConfig {
                @Bean
                PluginHelper helper() { new PluginHelper() }
            }

            @UsePluginConfig(PluginDependencyConfig)
            @GrailsBeans
            @AutoConfiguration
            class ComposedImportByNameGrailsPlugin extends Plugin {
                def beans = {
                    bean('service', PluginService).autowireByName()
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        when:
        def context = refreshed(loader, loader.loadClass('ComposedImportByNameAutoConfiguration'))

        then:
        context.containsBean('helper')
        context.getBean('service').helper.is(context.getBean('helper'))

        cleanup:
        context?.close()
    }

    def "autowireByName() works on a plugin descriptor's sibling and inside a group"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ByNameGrailsPlugin extends Plugin {
                def beans = {
                    bean(PermissionService)
                    bean(AuditService)
                    bean(PatientService).autowireByName()

                    group('grouped').conditionalOnProperty('grouped.enabled', matchIfMissing: true) {
                        bean('groupedPatientService', PatientService).autowireByName()
                    }
                }
            }
        ''' + BY_NAME_TYPES

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        when:
        def context = refreshed(loader, loader.loadClass('ByNameAutoConfiguration'))

        then:
        context.getBean('patientService').permissionService.is(context.getBean('permissionService'))
        context.getBean('groupedPatientService').auditService.is(context.getBean('auditService'))

        cleanup:
        context?.close()
    }

    def "a unit test's beans may be autowired by name"() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(UNIT_TEST_TRAIT_STUB)
        String source = '''
            import grails.compiler.beans.GrailsBeans

            @GrailsBeans
            class ByNameFixtureSpec implements org.grails.testing.GrailsUnitTest {
                def beans = {
                    bean(PermissionService)
                    bean(PatientService).autowireByName()
                }
            }
        ''' + BY_NAME_TYPES

        when:
        loader.parseClass(source)
        def context = refreshed(loader, loader.loadClass('ByNameFixtureSpec$BeansConfiguration'))

        then:
        context.getBean('patientService').permissionService.is(context.getBean('permissionService'))

        cleanup:
        context?.close()
    }

    def "autowireByName() is refused #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class RefusedByNameBeans {
                def beans = {
                    $statement
                }
            }

            class PermissionService { }
            class PatientService {
                PatientService() { }
                PatientService(PermissionService permissionService) { }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(message)

        where:
        description                       | statement                                                                                           | message
        'with arguments'                  | 'bean(PatientService).autowireByName(true)'                                                         | '.autowireByName() takes no arguments'
        'with a factory method parameter' | 'bean(PatientService).autowireByName() { PermissionService permissionService -> new PatientService(permissionService) }' | 'make permissionService a property of the bean'
        'on a constructor-injected bean'  | 'bean(PatientService).autowireByName() { PermissionService permissionService -> }'                  | 'Spring resolves no factory method parameters for a bean autowired by name'
        'twice'                           | 'bean(PatientService).autowireByName().autowireByName()'                                            | '.autowireByName(...) may only be chained once'
        'via annotate() with parameters'  | 'bean(PatientService).annotate(org.grails.compiler.beans.AutowireByName) { PermissionService p -> new PatientService(p) }' | 'use .autowireByName() instead of .annotate(AutowireByName)'
        'via annotate() without params'   | 'bean(PatientService).annotate(org.grails.compiler.beans.AutowireByName)'                           | 'use .autowireByName() instead of .annotate(AutowireByName)'
    }

    def "autowireByName() records concrete implementation targetTypeNames when the declared bean type is an interface or supertype"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class InterfaceByNameBeans {
                def beans = {
                    bean(Greeter, DefaultGreeter).autowireByName()
                    bean('bodyGreeter', Greeter).autowireByName() { new DefaultGreeter() }
                    bean('localGreeter', Greeter).autowireByName() {
                        def g = new DefaultGreeter()
                        g
                    }
                    bean('reassignedGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        g = new AlternateGreeter()
                        g
                    }
                    bean('branchGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        if (Boolean.getBoolean('use.alternate')) {
                            g = new AlternateGreeter()
                        }
                        g
                    }
                    bean('earlyReturnGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        if (Boolean.getBoolean('early')) {
                            return g
                        }
                        g = new AlternateGreeter()
                        g
                    }
                    bean('implicitIfGreeter', Greeter).autowireByName() {
                        if (Boolean.getBoolean('early')) {
                            new DefaultGreeter()
                        } else {
                            new AlternateGreeter()
                        }
                    }
                    bean('ternaryReassignGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        g = Boolean.getBoolean('swap') ? new AlternateGreeter() : g
                        g
                    }
                    bean('loopReassignGreeter', Greeter).autowireByName() {
                        def helper = new ArrayList<String>()
                        Greeter g = new DefaultGreeter()
                        for (int i = 0; i < 2; i++) {
                            if (i == 1) {
                                return g
                            }
                            g = new AlternateGreeter()
                        }
                        new DefaultGreeter()
                    }
                    bean('breakGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        for (int i = 0; i < 2; i++) {
                            if (Boolean.getBoolean('stop')) {
                                g = new AlternateGreeter()
                                break
                            }
                        }
                        g
                    }
                    bean('switchFallthroughGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        switch (Integer.getInteger('mode', 0)) {
                            case 0:
                                g = new AlternateGreeter()
                            case 1:
                                return g
                        }
                        new DefaultGreeter()
                    }
                    bean('tryCatchGreeter', Greeter).autowireByName() {
                        Greeter g = new DefaultGreeter()
                        try {
                            g = new AlternateGreeter()
                            if (Boolean.getBoolean('fail')) {
                                throw new IllegalStateException('boom')
                            }
                            g = new DefaultGreeter()
                        } catch (IllegalStateException ignored) {
                            return g
                        }
                        g
                    }
                    bean('anonymousGreeter').autowireByName() {
                        new Greeter() {
                            String collaborator
                            String greet() { collaborator }
                        }
                    }
                    bean('concrete', DefaultGreeter).autowireByName()
                }
            }

            interface Greeter { String greet() }
            class DefaultGreeter implements Greeter {
                String greet() { 'hi' }
            }
            class AlternateGreeter implements Greeter {
                String greet() { 'alt' }
            }
        '''

        when:
        Class<?> beans = compile(source)
        Class<?> defaultGreeter = beans.classLoader.loadClass('DefaultGreeter')
        Class<?> alternateGreeter = beans.classLoader.loadClass('AlternateGreeter')
        def instance = beans.getDeclaredConstructor().newInstance()
        Class<?> anonymousClass = instance.anonymousGreeter().getClass()

        then:
        beans.getDeclaredMethod('greeter').getAnnotation(AutowireByName).targetTypeNames() == [defaultGreeter.name] as String[]
        beans.getDeclaredMethod('bodyGreeter').getAnnotation(AutowireByName).targetTypeNames() == [defaultGreeter.name] as String[]
        beans.getDeclaredMethod('localGreeter').getAnnotation(AutowireByName).targetTypeNames() == [defaultGreeter.name] as String[]
        beans.getDeclaredMethod('reassignedGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('branchGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('earlyReturnGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('implicitIfGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('ternaryReassignGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('loopReassignGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('breakGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('switchFallthroughGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('tryCatchGreeter').getAnnotation(AutowireByName).targetTypeNames() as Set == [defaultGreeter.name, alternateGreeter.name] as Set
        beans.getDeclaredMethod('anonymousGreeter').getAnnotation(AutowireByName).targetTypeNames() == [anonymousClass.name] as String[]
        beans.getDeclaredMethod('concrete').getAnnotation(AutowireByName).targetTypeNames() == [] as String[]
    }

    def "autowireByName() records statically known concrete implementation targetTypeNames from factory methods, properties, typed locals, and casts"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import static StaticFactoryGreeter.createStatic

            @GrailsBeans
            @AutoConfiguration
            class FactoryTargetTypesBeans {
                def beans = {
                    field('greeterFactory', GreeterFactory)
                    method('localHelper', HelperGreeter) { new HelperGreeter() }

                    bean('staticFactory', Greeter).autowireByName() { FactoryGreeter.create() }
                    bean('staticImportFactory', Greeter).autowireByName() { createStatic() }
                    bean('helperMethod', Greeter).autowireByName() { localHelper() }
                    bean('fieldFactory', Greeter).autowireByName() { greeterFactory.build() }
                    bean('localFactory', Greeter).autowireByName() {
                        def factory = new GreeterFactory()
                        factory.build()
                    }
                    bean('propertyFactory', Greeter).autowireByName() { GreeterFactory.DEFAULT.build() }
                    bean('directFieldAccess', Greeter).autowireByName() { new GreeterHolder().@greeter }
                    bean('inheritedInterfaceFactory', Greeter).autowireByName() { new ChildGreeterFactory().buildFromInterface() }
                    bean('getterOnlyProperty', Greeter).autowireByName() { selectedGreeter }
                    bean('implicitNullArgFactory', Greeter).autowireByName() { new GreeterFactory().buildWithOptions() }
                    bean('elvisAssignedFactory', Greeter).autowireByName() {
                        def maker
                        maker ?= new GreeterFactory()
                        maker.build()
                    }
                    bean('arrayFactorySubscript', Greeter).autowireByName() {
                        GreeterFactory[] factories = [new GreeterFactory()] as GreeterFactory[]
                        factories[0].build()
                    }
                    bean('arrayBeanSubscript', Greeter).autowireByName() {
                        FieldGreeter[] greeters = [new FieldGreeter()] as FieldGreeter[]
                        greeters[0]
                    }
                    bean('castResult', Greeter).autowireByName() { opaqueFactory() as CastGreeter }
                    bean('typedLocal', Greeter).autowireByName() {
                        TypedLocalGreeter g = (TypedLocalGreeter) opaqueFactory()
                        g
                    }
                    bean('opaqueOnly', Greeter).autowireByName() { opaqueFactory() }
                }

                HelperGreeter getSelectedGreeter() {
                    new HelperGreeter()
                }

                static Greeter opaqueFactory() {
                    new FactoryGreeter()
                }
            }

            interface Greeter { String greet() }

            class FactoryGreeter implements Greeter {
                static FactoryGreeter create() { new FactoryGreeter() }
                String greet() { 'factory' }
            }

            class StaticFactoryGreeter implements Greeter {
                static StaticFactoryGreeter createStatic() { new StaticFactoryGreeter() }
                String greet() { 'static-import' }
            }

            class HelperGreeter implements Greeter {
                String greet() { 'helper' }
            }

            class BuiltGreeter implements Greeter {
                String greet() { 'built' }
            }

            class FieldGreeter implements Greeter {
                String greet() { 'field' }
            }

            class InterfaceBuiltGreeter implements Greeter {
                String greet() { 'interface-built' }
            }

            class GreeterHolder {
                FieldGreeter greeter = new FieldGreeter()
            }

            interface InterfaceGreeterFactory {
                default InterfaceBuiltGreeter buildFromInterface() { new InterfaceBuiltGreeter() }
            }

            class ParentGreeterFactory implements InterfaceGreeterFactory {
            }

            class ChildGreeterFactory extends ParentGreeterFactory {
            }

            class CastGreeter implements Greeter {
                String greet() { 'cast' }
            }

            class TypedLocalGreeter implements Greeter {
                String greet() { 'typed-local' }
            }

            class GreeterFactory {
                static final GreeterFactory DEFAULT = new GreeterFactory()
                BuiltGreeter build() { new BuiltGreeter() }
                BuiltGreeter buildWithOptions(Object options) { new BuiltGreeter() }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.getDeclaredMethod('staticFactory').getAnnotation(AutowireByName).targetTypeNames() == ['FactoryGreeter'] as String[]
        beans.getDeclaredMethod('staticImportFactory').getAnnotation(AutowireByName).targetTypeNames() == ['StaticFactoryGreeter'] as String[]
        beans.getDeclaredMethod('helperMethod').getAnnotation(AutowireByName).targetTypeNames() == ['HelperGreeter'] as String[]
        beans.getDeclaredMethod('fieldFactory').getAnnotation(AutowireByName).targetTypeNames() == ['BuiltGreeter'] as String[]
        beans.getDeclaredMethod('localFactory').getAnnotation(AutowireByName).targetTypeNames() == ['BuiltGreeter'] as String[]
        beans.getDeclaredMethod('propertyFactory').getAnnotation(AutowireByName).targetTypeNames() == ['BuiltGreeter'] as String[]
        beans.getDeclaredMethod('directFieldAccess').getAnnotation(AutowireByName).targetTypeNames() == ['FieldGreeter'] as String[]
        beans.getDeclaredMethod('inheritedInterfaceFactory').getAnnotation(AutowireByName).targetTypeNames() == ['InterfaceBuiltGreeter'] as String[]
        beans.getDeclaredMethod('getterOnlyProperty').getAnnotation(AutowireByName).targetTypeNames() == ['HelperGreeter'] as String[]
        beans.getDeclaredMethod('implicitNullArgFactory').getAnnotation(AutowireByName).targetTypeNames() == ['BuiltGreeter'] as String[]
        beans.getDeclaredMethod('elvisAssignedFactory').getAnnotation(AutowireByName).targetTypeNames() == ['BuiltGreeter'] as String[]
        beans.getDeclaredMethod('arrayFactorySubscript').getAnnotation(AutowireByName).targetTypeNames() == ['BuiltGreeter'] as String[]
        beans.getDeclaredMethod('arrayBeanSubscript').getAnnotation(AutowireByName).targetTypeNames() == ['FieldGreeter'] as String[]
        beans.getDeclaredMethod('castResult').getAnnotation(AutowireByName).targetTypeNames() == ['CastGreeter'] as String[]
        beans.getDeclaredMethod('typedLocal').getAnnotation(AutowireByName).targetTypeNames() == ['TypedLocalGreeter'] as String[]
        beans.getDeclaredMethod('opaqueOnly').getAnnotation(AutowireByName).targetTypeNames() == [] as String[]
    }

    def "autowireByName() resolves sibling beans regardless of declaration order, synthesized Groovy property getters, and generic receivers"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration
            class OrderAndGenericReceiverBeans {
                def beans = {
                    bean('serviceBeforeSibling', ServiceApi).autowireByName() { maker().create() }
                    bean('propertyGetterCall', ServiceApi).autowireByName() { new MakerHolder().getMaker().create() }
                    bean('inheritedPropertyGetterCall', ServiceApi).autowireByName() { new SubMakerHolder().getMaker().create() }
                    bean('genericHolderGetterCall', ServiceApi).autowireByName() { new GenericMakerHolder<ServiceMaker>().getMaker().create() }
                    bean('genericHolderProperty', ServiceApi).autowireByName() { new GenericMakerHolder<ServiceMaker>().maker.create() }
                    bean('typedListGet', ServiceApi).autowireByName() {
                        List<ServiceMaker> makers = [new ServiceMaker()]
                        makers.get(0).create()
                    }
                    bean('typedListSubscript', ServiceApi).autowireByName() {
                        List<ServiceMaker> makers = [new ServiceMaker()]
                        makers[0].create()
                    }
                    bean('inferredListGet', ServiceApi).autowireByName() {
                        def makers = [new ServiceMaker()]
                        makers.get(0).create()
                    }
                    bean('wildcardListGet', ServiceApi).autowireByName() {
                        List<? extends ServiceMaker> makers = [new ServiceMaker()]
                        makers.get(0).create()
                    }
                    bean('typedMapGet', ServiceApi).autowireByName() {
                        Map<String, ServiceMaker> makers = [primary: new ServiceMaker()]
                        makers.get('primary').create()
                    }
                    bean('typedMapProperty', ServiceApi).autowireByName() {
                        Map<String, ServiceMaker> makers = [primary: new ServiceMaker()]
                        makers.primary.create()
                    }
                    bean('optionalGet', ServiceApi).autowireByName() {
                        Optional<ServiceMaker> opt = Optional.of(new ServiceMaker())
                        opt.get().create()
                    }
                    bean('longReverseChain', ServiceApi).autowireByName() {
                        def v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10
                        for (int i = 0; i < 12; i++) {
                            v0 = v1
                            v1 = v2
                            v2 = v3
                            v3 = v4
                            v4 = v5
                            v5 = v6
                            v6 = v7
                            v7 = v8
                            v8 = v9
                            v9 = v10
                            v10 = new ServiceMaker()
                        }
                        v0.create()
                    }
                    bean('recursiveLocalAssignment', ServiceApi).autowireByName() {
                        def x = new ServiceMaker()
                        x = [x]
                        new ServiceMaker().create()
                    }
                    bean('recursiveArrayWrapping', ServiceApi).autowireByName() {
                        def box = new ArrayWrappingBox<String>()
                        box = box.wrap()
                        new ServiceMaker().create()
                    }
                    bean('boundedMethodGeneric', ServiceApi).autowireByName() {
                        new GenericMethodRepo<String>().makeConcrete()
                    }
                    bean('shadowedMethodGeneric', ServiceApi).autowireByName() {
                        new GenericMethodRepo<String>().makeShadowed()
                    }
                    bean('unboundedShadowedMethodGeneric', ServiceApi).autowireByName() {
                        new GenericMethodRepo<ConcreteServiceImpl>().identity(new OtherServiceImpl())
                    }
                    bean('methodGenericBoundByClassParam', ServiceApi).autowireByName() {
                        new GenericMethodRepo<ServiceMaker>().makeMaker().create()
                    }
                    bean('declaredListHelperGet', ServiceApi).autowireByName() {
                        List<ServiceMaker> makers = opaqueMakers()
                        makers.get(0).create()
                    }
                    bean('declaredWildcardListHelperGet', ServiceApi).autowireByName() {
                        List<? extends ServiceMaker> makers = opaqueWildcardMakers()
                        makers.get(0).create()
                    }
                    bean('declaredMapHelperProperty', ServiceApi).autowireByName() {
                        Map<String, ServiceMaker> makers = opaqueMakerMap()
                        makers.primary.create()
                    }
                    bean('rawBoundedHoldersTernary', ServiceApi).autowireByName() {
                        (System.currentTimeMillis() > 0 ? new RawHolderA() : new RawHolderB()).maker.create()
                    }
                    bean('rawRepoGenericMethod', ServiceApi).autowireByName() {
                        new RawBoundedMethodRepo().find('key').create()
                    }
                    bean('fBoundedGenericMethod', ServiceApi).autowireByName() {
                        new FBoundedRepo().selfBound().self().create()
                    }
                    bean('fBoundedPairPreservesConcreteArg', ServiceApi).autowireByName() {
                        new FBoundedPairRepo().selfPair().first.create()
                    }
                    bean('rawClassLevelFBound', ServiceApi).autowireByName() {
                        new RawSelfMakerHolder().maker.self().create()
                    }
                    bean('rawChainedTypeParamBound', ServiceApi).autowireByName() {
                        new RawChainedMakerBox().maker.create()
                    }
                    bean('staticNestedInGenericOuter', ServiceApi).autowireByName() {
                        new GenericOuterWithStaticInner.Inner().maker.create()
                    }
                    bean('explicitGenericMethodArg', ServiceApi).autowireByName() {
                        new GenericServiceFactory().<ConcreteServiceImpl>create()
                    }
                    bean('explicitGenericStaticMethodArg', ServiceApi).autowireByName() {
                        GenericServiceFactory.<ConcreteServiceImpl>createStatic()
                    }
                    bean('explicitGenericNestedHolderArg', ServiceApi).autowireByName() {
                        new GenericServiceFactory().<GenericMakerHolder<ServiceMaker>>wrap().maker.create()
                    }
                    bean('explicitGenericSelfMethodArg', ServiceApi).autowireByName() {
                        this.<ConcreteServiceImpl>createLocal()
                    }
                    bean('explicitGenericOverloadBoundFilter', ServiceApi).autowireByName() {
                        new GenericServiceFactory().<OtherServiceImpl>createByBound('key')
                    }
                    bean('explicitGenericCountMismatchFilter', ServiceApi).autowireByName() {
                        new GenericServiceFactory().<ConcreteServiceImpl>createByCount('key')
                    }
                    bean('explicitGenericForwardBoundFilter', ServiceApi).autowireByName() {
                        new GenericServiceFactory().<OtherServiceImpl, ConcreteServiceImpl>createByForwardBound('key')
                    }
                    bean('inferredListOfFactoryChain', ServiceApi).autowireByName() {
                        List.of(new ServiceMaker()).get(0).create()
                    }
                    bean('inferredOptionalOfFactoryChain', ServiceApi).autowireByName() {
                        Optional.of(new ServiceMaker()).orElseThrow().create()
                    }
                    bean('inferredVarargsArraysAsListChain', ServiceApi).autowireByName() {
                        Arrays.asList(new ServiceMaker(), new OtherServiceMaker()).get(0).create()
                    }
                    bean('inferredNestedGenericArgChain', ServiceApi).autowireByName() {
                        GenericServiceFactory.unwrap(Optional.of(new ServiceMaker())).create()
                    }
                    bean('inferredWildcardCollectionArgChain', ServiceApi).autowireByName() {
                        GenericServiceFactory.firstOf(List.of(new ServiceMaker())).create()
                    }
                    bean('lowerBoundedWildcardConcreteReturn', ServiceApi).autowireByName() {
                        List<Object> sink = []
                        GenericServiceFactory.makeWithLowerBoundSink(sink)
                    }
                    bean('lowerBoundedWildcardBoundedReturn', ServiceApi).autowireByName() {
                        List<Object> sink = []
                        GenericServiceFactory.makerFromLowerBoundSink(sink).create()
                    }
                    bean('manyGenericParamsRetainsReturnCandidates', ServiceApi).autowireByName() {
                        def flag = System.currentTimeMillis() > 0
                        GenericServiceFactory.pickFirst(
                                flag ? new ServiceMaker() : new OtherServiceMaker(),
                                flag ? 'a' : 1,
                                flag ? 'b' : 2,
                                flag ? 'c' : 3,
                                flag ? 'd' : 4
                        ).create()
                    }
                    bean('dependentBoundOverflowRetainsAllReturnCandidates', ServiceApi).autowireByName() {
                        def n = (int) (System.currentTimeMillis() % 5)
                        def first = n == 0 ? new ServiceMaker() :
                                (n == 1 ? new OtherServiceMaker() :
                                (n == 2 ? new ThirdServiceMaker() :
                                (n == 3 ? new FourthServiceMaker() : new FifthServiceMaker())))
                        def second = n == 0 ? new FifthServiceMaker() :
                                (n == 1 ? new FourthServiceMaker() :
                                (n == 2 ? new ThirdServiceMaker() :
                                (n == 3 ? new OtherServiceMaker() : new ServiceMaker())))
                        GenericServiceFactory.pickDependent(first, second).create()
                    }
                    group('groupedService') {
                        bean('groupCallingLaterOuterStatic', ServiceApi).autowireByName() {
                            staticMaker().create()
                        }
                    }
                    bean('staticMaker', ServiceMaker).staticMethod()
                    bean('maker', ServiceMaker)
                    bean('serviceAfterSibling', ServiceApi).autowireByName() { maker().create() }
                }

                List<ServiceMaker> opaqueMakers() { Collections.emptyList() }
                List<? extends ServiceMaker> opaqueWildcardMakers() { Collections.emptyList() }
                Map<String, ServiceMaker> opaqueMakerMap() { Collections.emptyMap() }
                <T extends ServiceApi> T createLocal() { new ConcreteServiceImpl() as T }
            }

            interface ServiceApi { }

            class ConcreteServiceImpl implements ServiceApi { }

            class ServiceMaker implements MakerApi {
                ConcreteServiceImpl create() { new ConcreteServiceImpl() }
            }

            class MakerHolder {
                ServiceMaker maker = new ServiceMaker()
            }

            class SubMakerHolder extends MakerHolder {
            }

            class GenericMakerHolder<T> {
                T maker
            }

            class ArrayWrappingBox<T> {
                ArrayWrappingBox<T[]> wrap() { new ArrayWrappingBox<T[]>() }
            }

            class OtherServiceImpl implements ServiceApi { }

            class ThirdServiceImpl implements ServiceApi { }

            class FourthServiceImpl implements ServiceApi { }

            class FifthServiceImpl implements ServiceApi { }

            interface MakerApi {
                ServiceApi create()
            }

            class GenericMethodRepo<T> {
                <R extends ConcreteServiceImpl> R makeConcrete() { new ConcreteServiceImpl() as R }
                <T extends ConcreteServiceImpl> T makeShadowed() { new ConcreteServiceImpl() as T }
                <T> T identity(T value) { value }
                <R extends T> R makeMaker() { new ServiceMaker() as R }
            }

            class OtherServiceMaker implements MakerApi {
                OtherServiceImpl create() { new OtherServiceImpl() }
            }

            class ThirdServiceMaker implements MakerApi {
                ThirdServiceImpl create() { new ThirdServiceImpl() }
            }

            class FourthServiceMaker implements MakerApi {
                FourthServiceImpl create() { new FourthServiceImpl() }
            }

            class FifthServiceMaker implements MakerApi {
                FifthServiceImpl create() { new FifthServiceImpl() }
            }

            class RawHolderA<T extends ServiceMaker> {
                T maker
            }

            class RawHolderB<T extends OtherServiceMaker> {
                T maker
            }

            class RawBoundedMethodRepo<T extends ServiceMaker> {
                <R> T find(R key) { new ServiceMaker() as T }
            }

            class SelfMaker<S extends SelfMaker<S>> {
                S self() { (S) this }
                ConcreteServiceImpl create() { new ConcreteServiceImpl() }
            }

            class FBoundedRepo {
                <U extends SelfMaker<U>> U selfBound() { null }
            }

            class RawSelfMakerHolder<T extends SelfMaker<T>> {
                T maker
            }

            class RawChainedMakerBox<T extends ServiceMaker, U extends T> {
                U maker
            }

            class MakerPair<A, B> {
                A first
                B second
            }

            class FBoundedPairRepo {
                <U extends MakerPair<ServiceMaker, U>> U selfPair() { null }
            }

            class BaseMakerBox<T> {
                T maker
            }

            class GenericOuterWithStaticInner<T extends OtherServiceMaker> {
                static class Inner extends BaseMakerBox<ServiceMaker> { }
            }

            class GenericServiceFactory {
                <T extends ServiceApi> T create() { new ConcreteServiceImpl() as T }
                static <T extends ServiceApi> T createStatic() { new ConcreteServiceImpl() as T }
                <T> T wrap() { new GenericMakerHolder<ServiceMaker>(maker: new ServiceMaker()) as T }
                <T extends ServiceApi> ConcreteServiceImpl createByBound(String key) { new ConcreteServiceImpl() }
                <T extends Number> T createByBound(Integer key) { null }
                <T extends ServiceApi> T createByCount(String key) { new ConcreteServiceImpl() as T }
                <A, B> OtherServiceImpl createByCount(Integer key) { new OtherServiceImpl() }
                <A extends ServiceApi, B extends ServiceApi> ConcreteServiceImpl createByForwardBound(String key) { new ConcreteServiceImpl() }
                <T extends U, U extends ServiceApi> T createByForwardBound(Integer key) { null }
                static <T> T unwrap(Optional<T> opt) { opt.orElseThrow() }
                static <T> T firstOf(Collection<? extends T> items) { items.iterator().next() }
                static <T extends Number> ConcreteServiceImpl makeWithLowerBoundSink(List<? super T> sink) { new ConcreteServiceImpl() }
                static <T extends ServiceMaker> T makerFromLowerBoundSink(List<? super T> sink) { new ServiceMaker() as T }
                static <A, B, C, D, E> A pickFirst(A a, B b, C c, D d, E e) { a }
                static <U extends MakerApi, T extends U> T pickDependent(U first, T second) { second }
            }
        '''

        when:
        Class<?> beans = compile(source)
        Class<?> groupClass = beans.classLoader.loadClass('OrderAndGenericReceiverBeans$GroupedServiceConfiguration')

        then:
        beans.getDeclaredMethod('serviceBeforeSibling').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('serviceAfterSibling').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('propertyGetterCall').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('inheritedPropertyGetterCall').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('genericHolderGetterCall').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('genericHolderProperty').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('typedListGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('typedListSubscript').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('inferredListGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('wildcardListGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('typedMapGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('typedMapProperty').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('optionalGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('longReverseChain').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('recursiveLocalAssignment').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('recursiveArrayWrapping').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('boundedMethodGeneric').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('shadowedMethodGeneric').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('unboundedShadowedMethodGeneric').getAnnotation(AutowireByName).targetTypeNames() == ['OtherServiceImpl'] as String[]
        beans.getDeclaredMethod('methodGenericBoundByClassParam').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('declaredListHelperGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('declaredWildcardListHelperGet').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('declaredMapHelperProperty').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('rawBoundedHoldersTernary').getAnnotation(AutowireByName).targetTypeNames() as Set == ['ConcreteServiceImpl', 'OtherServiceImpl'] as Set
        beans.getDeclaredMethod('rawRepoGenericMethod').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('fBoundedGenericMethod').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('fBoundedPairPreservesConcreteArg').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('rawClassLevelFBound').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('rawChainedTypeParamBound').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('staticNestedInGenericOuter').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericMethodArg').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericStaticMethodArg').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericNestedHolderArg').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericSelfMethodArg').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericOverloadBoundFilter').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericCountMismatchFilter').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('explicitGenericForwardBoundFilter').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('inferredListOfFactoryChain').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('inferredOptionalOfFactoryChain').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('inferredVarargsArraysAsListChain').getAnnotation(AutowireByName).targetTypeNames() as Set == ['ConcreteServiceImpl', 'OtherServiceImpl'] as Set
        beans.getDeclaredMethod('inferredNestedGenericArgChain').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('inferredWildcardCollectionArgChain').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('lowerBoundedWildcardConcreteReturn').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('lowerBoundedWildcardBoundedReturn').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
        beans.getDeclaredMethod('manyGenericParamsRetainsReturnCandidates').getAnnotation(AutowireByName).targetTypeNames() as Set == ['ConcreteServiceImpl', 'OtherServiceImpl'] as Set
        beans.getDeclaredMethod('dependentBoundOverflowRetainsAllReturnCandidates').getAnnotation(AutowireByName).targetTypeNames() as Set == ['ConcreteServiceImpl', 'OtherServiceImpl', 'ThirdServiceImpl', 'FourthServiceImpl', 'FifthServiceImpl'] as Set
        groupClass.getDeclaredMethod('groupCallingLaterOuterStatic').getAnnotation(AutowireByName).targetTypeNames() == ['ConcreteServiceImpl'] as String[]
    }

    def "annotate(Bean, ...) merges into the synthesized @Bean, reaching its own attributes"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean

            @GrailsBeans
            @AutoConfiguration
            class BeanAttributeBeans {
                def beans = {
                    bean('sharedClient', String).annotate(Bean, destroyMethod: '') { 'client' }
                    bean('managed', String).annotate(Bean, initMethod: 'trim', autowireCandidate: false) { 'managed' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then: "the name bean(...) states survives the merge"
        beans.getDeclaredMethod('sharedClient').getAnnotation(Bean).value() == ['sharedClient'] as String[]

        and: "and the attribute that was previously unreachable is set"
        beans.getDeclaredMethod('sharedClient').getAnnotation(Bean).destroyMethod() == ''

        and:
        beans.getDeclaredMethod('managed').getAnnotation(Bean).initMethod() == 'trim'
        !beans.getDeclaredMethod('managed').getAnnotation(Bean).autowireCandidate()
    }

    def "rejects setting the bean's name through annotate(Bean, #attribute:), which bean(...) already states"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean

            @GrailsBeans
            @AutoConfiguration
            class RenamedBeans {
                def beans = {
                    bean('greeting', String).annotate(Bean, $attribute: 'other') { 'hello' }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('would state it twice')

        where:
        attribute << ['value', 'name']
    }

    def "rejects a bare annotate(Bean), which adds nothing"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean

            @GrailsBeans
            @AutoConfiguration
            class BareBeanAnnotationBeans {
                def beans = {
                    bean('greeting', String).annotate(Bean) { 'hello' }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('adds nothing')
    }

    def "rejects setting the same @Bean attribute twice"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean

            @GrailsBeans
            @AutoConfiguration
            class DuplicateBeanAttributeBeans {
                def beans = {
                    bean('greeting', String).annotate(Bean, initMethod: 'a').annotate(Bean, initMethod: 'b') { 'hello' }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is already set here')
    }

    def "rejects annotate(Bean, ...) on a method(...) helper, which Spring never reads as a bean"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Bean

            @GrailsBeans
            @AutoConfiguration
            class BeanOnHelperBeans {
                def beans = {
                    method('helper', String).annotate(Bean, initMethod: 'start') { 'hello' }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('applies to bean(...) declarations')
    }

    def "rejects a #description bean declared without staticMethod()"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import $type

            @GrailsBeans
            @AutoConfiguration
            class NonStaticPostProcessorBeans {
                def beans = {
                    bean('postProcessor', ${type.tokenize('.').last()}) { $body }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains("a $description bean must be declared .staticMethod()")

        where:
        description                | type                                                             | body
        'BeanFactoryPostProcessor' | 'org.springframework.beans.factory.config.BeanFactoryPostProcessor' | '{ factory -> } as BeanFactoryPostProcessor'
        'BeanPostProcessor'        | 'org.springframework.beans.factory.config.BeanPostProcessor'        | 'new BeanPostProcessor() { }'
    }

    def "accepts a post-processor bean declared staticMethod()"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.beans.factory.config.BeanFactoryPostProcessor

            @GrailsBeans
            @AutoConfiguration
            class StaticPostProcessorBeans {
                def beans = {
                    bean('postProcessor', BeanFactoryPostProcessor).staticMethod() {
                        { factory -> } as BeanFactoryPostProcessor
                    }
                }
            }
        '''

        when:
        def method = compile(source).getDeclaredMethod('postProcessor')

        then:
        Modifier.isStatic(method.modifiers)
    }

    def "rejects a subtype of a post-processor too, not just the interface itself"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.beans.factory.config.BeanFactoryPostProcessor
            import org.springframework.beans.factory.config.ConfigurableListableBeanFactory

            @GrailsBeans
            @AutoConfiguration
            class SubtypePostProcessorBeans {
                def beans = {
                    bean('postProcessor', MarkPrimary)
                }
            }

            class MarkPrimary implements BeanFactoryPostProcessor {
                void postProcessBeanFactory(ConfigurableListableBeanFactory factory) { }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('must be declared .staticMethod()')
    }

    def "leaves an ordinary bean alone"() {
        given:
        Class<?> beans = compile()

        expect: "nothing in the standard fixture is a post-processor, so nothing is forced static"
        !Modifier.isStatic(beans.getDeclaredMethod('greeting').modifiers)
    }

    def "conditionalOnGrailsEnv(...) compiles to @ConditionalOnGrailsEnv, not a grails.env property condition"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class EnvironmentBeans {
                def beans = {
                    bean('devOnly', String).conditionalOnGrailsEnv('development') { 'dev' }
                    bean('nonProduction', String).conditionalOnGrailsEnv('development', 'test') { 'not prod' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.getDeclaredMethod('devOnly').getAnnotation(ConditionalOnGrailsEnv).value() == ['development'] as String[]
        beans.getDeclaredMethod('nonProduction').getAnnotation(ConditionalOnGrailsEnv).value() == ['development', 'test'] as String[]

        and: "it is a real Spring condition, so Spring evaluates it like any other"
        ConditionalOnGrailsEnv.isAnnotationPresent(Conditional)
        ConditionalOnGrailsEnv.getAnnotation(Conditional).value() == [OnGrailsEnvCondition] as Class[]
    }

    def "the condition matches the environment Grails reports, including one nobody set as a property"() {
        given: "an environment inferred by Grails, with no grails.env property anywhere"
        def context = new AnnotationConfigApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('empty', [:]))
        def condition = new OnGrailsEnvCondition()
        def metadata = Mock(AnnotatedTypeMetadata)
        metadata.getAnnotationAttributes(ConditionalOnGrailsEnv.name) >> [value: names as String[]]
        def conditionContext = Mock(ConditionContext)
        conditionContext.getClassLoader() >> getClass().classLoader
        conditionContext.getEnvironment() >> context.environment

        expect:
        condition.matches(conditionContext, metadata) == matches

        cleanup:
        context.close()

        where:
        names                       | matches
        [Environment.current.name]  | true
        ['no-such-environment']     | false
        ['no-such-environment', Environment.current.name] | true
    }

    def "rejects conditionalOnGrailsEnv(...) #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadEnvironmentBeans {
                def beans = {
                    bean('greeting', String).conditionalOnGrailsEnv($arguments) { 'hello' }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(message)

        where:
        description                  | arguments   | message
        'with no environment'        | ''          | 'requires at least one environment name'
        'with a blank environment'   | "'  '"      | 'non-blank environment names'
        'with something not a String'| 'String'    | 'non-blank environment names'
    }

    def "conditionalOnGrailsEnv(...) tells two same-named beans apart, as any other condition does"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class PerEnvironmentBeans {
                def beans = {
                    bean('store', String).conditionalOnGrailsEnv('development') { 'in-memory' }
                    bean('store', String).conditionalOnGrailsEnv('production') { 'redis' }
                }
            }
        '''

        when: "both declare the same bean name under mutually exclusive conditions"
        Class<?> beans = compile(source)

        then: "the shared-name check accepts them, and both methods carry their own condition"
        beans.declaredMethods.count { it.isAnnotationPresent(ConditionalOnGrailsEnv) } == 2
    }

    def "conditionalOnBean tells two same-named beans apart, as any other condition does"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class PerBeanConditionBeans {
                def beans = {
                    bean('sender', String).conditionalOnBean(Integer) { 'with transport' }
                    bean('sender', String).conditionalOnBean(Long) { 'with other transport' }
                }
            }
        '''

        when: "both declare one bean name under mutually exclusive conditions"
        Class<?> beans = compile(source)

        then: "the shared-name check accepts them"
        beans.declaredMethods.count { it.isAnnotationPresent(ConditionalOnBean) } == 2
    }

    def "the shared-name error points at a first-class condition qualifier, not only the escape hatch"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class UnconditionedDuplicateBeans {
                def beans = {
                    bean('store', String) { 'one' }
                    bean('store', String) { 'two' }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(".conditionalOnProperty(...)")
        e.message.contains('.conditionalOnGrailsEnv(...)')
    }

    def "conditionalOnProperty takes property names positionally and attributes by name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class PropertyConditionBeans {
                def beans = {
                    bean('offlineOnly', String).conditionalOnProperty('app.offline', havingValue: 'true') { 'offline' }
                    bean('onlineOnly', String).conditionalOnProperty('app.offline', havingValue: 'false', matchIfMissing: true) { 'online' }
                    bean('bothSet', String).conditionalOnProperty('a.one', 'a.two') { 'both' }
                    bean('prefixed', String).conditionalOnProperty(prefix: 'app', name: 'offline', havingValue: 'false') { 'prefixed' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.getDeclaredMethod('offlineOnly').getAnnotation(ConditionalOnProperty).name() == ['app.offline'] as String[]
        beans.getDeclaredMethod('offlineOnly').getAnnotation(ConditionalOnProperty).havingValue() == 'true'

        and: "matchIfMissing rides along as an ordinary attribute"
        beans.getDeclaredMethod('onlineOnly').getAnnotation(ConditionalOnProperty).matchIfMissing()

        and: "several names are all required, as the annotation defines"
        beans.getDeclaredMethod('bothSet').getAnnotation(ConditionalOnProperty).name() == ['a.one', 'a.two'] as String[]

        and: "the fully-named form still works, prefix included"
        beans.getDeclaredMethod('prefixed').getAnnotation(ConditionalOnProperty).prefix() == 'app'
        beans.getDeclaredMethod('prefixed').getAnnotation(ConditionalOnProperty).name() == ['offline'] as String[]
    }

    def "rejects conditionalOnProperty #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadPropertyConditionBeans {
                def beans = {
                    bean('greeting', String).conditionalOnProperty($arguments) { 'hello' }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(message)

        where:
        description                              | arguments                 | message
        'naming no property at all'              | ''                        | 'needs at least one property name'
        'with only attributes, no name'          | "havingValue: 'true'"     | 'needs at least one property name'
        'naming properties both ways'            | "'a.one', name: 'a.two'"  | 'both positionally and via'
        'naming properties both ways via value:' | "'a.one', value: 'a.two'" | 'both positionally and via'
        'with a blank name'                      | "'  '"                    | 'non-blank property names'
        'with a name that is not a String'       | 'String'                  | 'non-blank property names'
    }

    def "conditionalOnProperty tells two same-named beans apart"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class PerPropertyBeans {
                def beans = {
                    bean('store', String).conditionalOnProperty('app.offline', havingValue: 'true') { 'memory' }
                    bean('store', String).conditionalOnProperty('app.offline', havingValue: 'false') { 'redis' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.declaredMethods.count { it.isAnnotationPresent(ConditionalOnProperty) } == 2
    }

    def "conditionalOnExpression carries the expression through verbatim, placeholders and all"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class ExpressionConditionBeans {
                def beans = {
                    bean('fallbackTransport', String)
                            .conditionalOnExpression('!${aws.ses.enabled:false} or ${app.offline:false}') { 'logging' }
                }
            }
        '''

        when:
        def method = compile(source).getDeclaredMethod('fallbackTransport')

        then: "the placeholder syntax is Spring's, and must reach the annotation untouched"
        method.getAnnotation(ConditionalOnExpression).value() ==
                '!${aws.ses.enabled:false} or ${app.offline:false}'
    }

    def "rejects conditionalOnExpression #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadExpressionConditionBeans {
                def beans = {
                    bean('greeting', String).conditionalOnExpression($arguments) { 'hello' }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('exactly one non-blank String expression')

        where:
        description             | arguments
        'with no expression'    | ''
        'with a blank one'      | "'   '"
        'with more than one'    | "'a', 'b'"
        'with something else'   | 'String'
    }

    def "conditionalOnExpression tells two same-named beans apart"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class PerExpressionBeans {
                def beans = {
                    bean('transport', String).conditionalOnExpression('${app.offline:false}') { 'logging' }
                    bean('transport', String).conditionalOnExpression('!${app.offline:false}') { 'ses' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.declaredMethods.count { it.isAnnotationPresent(ConditionalOnExpression) } == 2
    }

    def "annotate(Scope, ...) completes the @Scope that .scope(...) attached"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Scope
            import org.springframework.context.annotation.ScopedProxyMode

            @GrailsBeans
            @AutoConfiguration
            class ScopedBeans {
                def beans = {
                    bean('cart', String).scope('session').annotate(Scope, proxyMode: ScopedProxyMode.TARGET_CLASS) { 'cart' }
                }
            }
        '''

        when:
        def method = compile(source).getDeclaredMethod('cart')

        then: "the scope the qualifier set survives"
        method.getAnnotation(Scope).value() == 'session'

        and: "and proxyMode, which no qualifier sets and a scoped bean needs, is reachable"
        method.getAnnotation(Scope).proxyMode() == ScopedProxyMode.TARGET_CLASS
    }

    def "rejects restating through annotate(...) what the qualifier already set"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.Scope

            @GrailsBeans
            @AutoConfiguration
            class RestatedScopeBeans {
                def beans = {
                    bean('cart', String).scope('session').annotate(Scope, value: 'request') { 'cart' }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('@Scope\'s "value" is already set here')
    }

    def "annotate(...) is still once per annotation type when it attached the annotation itself"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

            @GrailsBeans
            @AutoConfiguration
            class TwiceAnnotatedBeans {
                def beans = {
                    bean('x', String).annotate(ConditionalOnProperty, name: 'a')
                            .annotate(ConditionalOnProperty, havingValue: 'b') { 'x' }
                }
            }
        '''

        when: "the two calls set different attributes, so a merge would have accepted them"
        compile(source)

        then: "but .annotate(...) already takes every attribute at once, so twice is a mistake"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('already attached')
    }

    def "aliases(...) gives a bean additional names, the canonical one staying first"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.AnnotationConfigApplicationContext

            @GrailsBeans
            @AutoConfiguration
            class AliasedBeans {
                def beans = {
                    bean('recipientResolver', String).aliases('legacyResolver', 'oldResolver') { 'resolver' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)
        def method = beans.getDeclaredMethod('recipientResolver')

        then: "Spring reads the first as the bean name and the rest as aliases"
        method.getAnnotation(Bean).value() == ['recipientResolver', 'legacyResolver', 'oldResolver'] as String[]
    }

    def "an aliased bean really is resolvable under every name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration
            class AliasResolutionBeans {
                def beans = {
                    bean('canonical', String).aliases('legacy') { 'one instance' }
                }
            }
        '''
        Class<?> config = compile(source)
        def context = new AnnotationConfigApplicationContext()
        context.register(config)
        context.refresh()

        expect: "both names reach it, and reach the same singleton"
        context.getBean('canonical') == 'one instance'
        context.getBean('legacy') == 'one instance'
        context.getBean('canonical').is(context.getBean('legacy'))

        cleanup:
        context.close()
    }

    def "rejects aliases(...) #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class BadAliasBeans {
                def beans = {
                    bean('greeting', String).aliases($arguments) { 'hello' }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(message)

        where:
        description                        | arguments               | message
        'with no name'                     | ''                      | 'requires at least one additional name'
        'with a blank name'                | "'  '"                  | 'non-blank names'
        'with something that is not a name'| 'String'                | 'non-blank names'
        "with the bean's own name"         | "'greeting'"            | 'own name, so it is not an alias'
        'with the same alias twice'        | "'other', 'other'"      | 'given as an alias twice'
    }

    def "aliases(...) is not valid on a field(...) or method(...)"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AliasedHelperBeans {
                def beans = {
                    method('helper', String).aliases('other') { 'hello' }
                }
            }
        '''

        when:
        compile(source)

        then:
        thrown(MultipleCompilationErrorsException)
    }

    def "scope(...) takes the annotation's other attributes by name"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.ScopedProxyMode

            @GrailsBeans
            @AutoConfiguration
            class ScopeAttributeBeans {
                def beans = {
                    bean('cart', String).scope('session', proxyMode: ScopedProxyMode.TARGET_CLASS) { 'cart' }
                    bean('plain', String).scope('prototype') { 'plain' }
                    bean('named', String).scope(scopeName: 'request') { 'named' }
                }
            }
        '''

        when:
        Class<?> beans = compile(source)

        then: "one call now says what a scoped bean needs to work"
        beans.getDeclaredMethod('cart').getAnnotation(Scope).value() == 'session'
        beans.getDeclaredMethod('cart').getAnnotation(Scope).proxyMode() == ScopedProxyMode.TARGET_CLASS

        and: "the bare positional form is unchanged"
        beans.getDeclaredMethod('plain').getAnnotation(Scope).value() == 'prototype'
        beans.getDeclaredMethod('plain').getAnnotation(Scope).proxyMode() == ScopedProxyMode.DEFAULT

        and: "and the scope may be named instead, as the annotation allows"
        beans.getDeclaredMethod('named').getAnnotation(Scope).scopeName() == 'request'
    }

    def "rejects scope(...) #description"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.context.annotation.ScopedProxyMode

            @GrailsBeans
            @AutoConfiguration
            class BadScopeBeans {
                def beans = {
                    bean('greeting', String).scope($arguments) { 'hello' }
                }
            }
        """

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains(message)

        where:
        description                       | arguments                              | message
        'naming no scope at all'          | ''                                     | 'needs a scope name'
        'with only attributes, no scope'  | 'proxyMode: ScopedProxyMode.TARGET_CLASS' | 'needs a scope name'
        'naming the scope both ways'      | "'session', value: 'request'"          | 'both positionally and via'
        'naming the scope both ways via scopeName:' | "'session', scopeName: 'request'" | 'both positionally and via'
        'with more than one scope name'   | "'session', 'request'"                 | 'takes one scope name'
        'with an empty scope name'        | "''"                                   | 'non-empty String scope name'
    }

    def "a bean body may construct an anonymous inner class"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AnonymousInnerBeans {
                def beans = {
                    bean('greeter', Greeter) {
                        new Greeter() {
                            String greet() { 'hello' }
                        }
                    }
                }
            }

            interface Greeter { String greet() }
        '''

        when:
        Class<?> beans = compile(source)
        def instance = beans.getDeclaredConstructor().newInstance()

        then: "the lifted body still constructs it against the generated method, not the closure"
        instance.greeter().greet() == 'hello'
    }

    def "an anonymous subclass in a bean body keeps working, overrides and all"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AnonymousSubclassBeans {
                def beans = {
                    bean('greeter', Greeter) {
                        new Greeter() {
                            @Override
                            String greet() { 'overridden ' + super.greet() }
                        }
                    }
                }
            }

            class Greeter { String greet() { 'base' } }
        '''

        when:
        Class<?> beans = compile(source)
        def instance = beans.getDeclaredConstructor().newInstance()

        then:
        instance.greeter().greet() == 'overridden base'
    }

    def "a method(...) helper body may construct an anonymous inner class too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class AnonymousInHelperBeans {
                def beans = {
                    method('build', Greeter) {
                        new Greeter() {
                            String greet() { 'from helper' }
                        }
                    }

                    bean('greeting', String) { build().greet() }
                }
            }

            interface Greeter { String greet() }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.getDeclaredConstructor().newInstance().greeting() == 'from helper'
    }

    def "rejects an anonymous inner class in a staticMethod() bean, which has no enclosing instance"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.beans.factory.config.BeanFactoryPostProcessor
            import org.springframework.beans.factory.config.ConfigurableListableBeanFactory

            @GrailsBeans
            @AutoConfiguration
            class StaticAnonymousBeans {
                def beans = {
                    bean('pp', BeanFactoryPostProcessor).staticMethod() {
                        new BeanFactoryPostProcessor() {
                            void postProcessBeanFactory(ConfigurableListableBeanFactory f) { }
                        }
                    }
                }
            }
        '''

        when:
        compile(source)

        then:
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('needs an enclosing instance the static method has not got')
    }

    def "a bean body may coerce a closure to a functional interface under @CompileStatic"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class SamCoercionBeans {
                def beans = {
                    bean('greeter', Greeter).typeArguments(String) {
                        BaseGreeter delegate = new BaseGreeter()
                        return { String name -> delegate.greet(name).toUpperCase() } as Greeter<String>
                    }
                }
            }

            interface Greeter<T> { String greet(T name) }
            class BaseGreeter { String greet(String name) { "hello $name" } }
        '''

        when:
        Class<?> beans = compile(source)
        def greeter = beans.getDeclaredConstructor().newInstance().greeter()

        then: "no anonymous inner class is involved, so nothing needs re-homing"
        greeter.greet('world') == 'HELLO WORLD'

        and: "and the declared type still carries its type argument"
        beans.getDeclaredMethod('greeter').genericReturnType.toString().contains('Greeter<java.lang.String>')
    }

    def "Groovy itself statically compiles an anonymous inner class in an ordinary method"() {
        given: "no beans DSL anywhere - this is the control for the lifted-body case"
        String source = '''
            import groovy.transform.CompileStatic

            @CompileStatic
            class PlainStaticHost {
                Greeter make() {
                    new Greeter() {
                        String greet() { 'hello' }
                    }
                }
            }

            interface Greeter { String greet() }
        '''

        when:
        Class<?> host = compile(source)

        then: "it compiles and runs, so @CompileStatic is not the limitation"
        host.getDeclaredConstructor().newInstance().make().greet() == 'hello'
    }

    def "an anonymous inner class works under @CompileStatic too"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class StaticAnonymousInnerBeans {
                def beans = {
                    bean('greeter', Greeter) {
                        new Greeter() {
                            String greet() { 'hello' }
                        }
                    }
                }
            }

            interface Greeter { String greet() }
        '''

        when:
        Class<?> beans = compile(source)

        then:
        beans.getDeclaredConstructor().newInstance().greeter().greet() == 'hello'
    }

    def "an anonymous inner class works under @CompileStatic on a plugin descriptor too"() {
        given: "the descriptor's own static-compilation pass runs first and visits the lifted class"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface StaticPluginGreeter { String greet() }

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class StaticAnonymousGrailsPlugin extends Plugin {
                def beans = {
                    bean('greeter', StaticPluginGreeter) {
                        new StaticPluginGreeter() { String greet() { 'hello' } }
                    }
                }
            }
        '''

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def sibling = loader.loadClass('StaticAnonymousAutoConfiguration')

        expect: "a lifted class has no enclosing method from the parser, and static compilation reads one"
        sibling.getDeclaredConstructor().newInstance().greeter().greet() == 'hello'
    }

    @Unroll
    def "a group(...) bean body may construct an anonymous inner class on #hostKind#staticness"() {
        given:
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            ${staticAnnotation}
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    group('extras') {
                        bean('greeter', ${fixture}Greeter) {
                            new ${fixture}Greeter() { String greet() { 'hello' } }
                        }
                    }
                }
            }
        """

        and: "the group is visited as an inner class of the host before its own bean method is"
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)
        def group = loader.loadClass("${owner}\$ExtrasConfiguration")

        expect:
        group.getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where: "the group nests under whatever the beans landed on - the host, or its generated sibling"
        hostKind              | staticness               | fixture           | suffixClass    | extendsClause    | staticAnnotation | owner
        'a plain host'        | ''                       | 'GroupAnon'       | 'Beans'        | ''               | ''               | 'GroupAnonBeans'
        'a plugin descriptor' | ''                       | 'GroupAnon'       | 'GrailsPlugin' | 'extends Plugin' | ''               | 'GroupAnonAutoConfiguration'
        'a plain host'        | ', under @CompileStatic' | 'StaticGroupAnon' | 'Beans'        | ''               | '@CompileStatic' | 'StaticGroupAnonBeans'
        'a plugin descriptor' | ', under @CompileStatic' | 'StaticGroupAnon' | 'GrailsPlugin' | 'extends Plugin' | '@CompileStatic' | 'StaticGroupAnonAutoConfiguration'
    }

    @Unroll
    def "an anonymous class inside a nested closure compiles under @CompileStatic #scenario"() {
        given: "the parser sets enclosingMethod per enclosing method, closures in between included"
        String source = """
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface ${fixture}Greeter { String greet() }

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class ${fixture}${suffixClass} ${extendsClause} {
                def beans = {
                    ${open}
                        bean('greeter', ${fixture}Greeter) {
                            ['x'].collect { String t ->
                                new ${fixture}Greeter() { String greet() { 'hello' } }
                            }[0]
                        }
                    ${close}
                }
            }
        """

        and:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(source)

        expect: "class generation dies with a GroovyBugError when the enclosing method is not set"
        loader.loadClass(owner).getDeclaredConstructor().newInstance().greeter().greet() == 'hello'

        where:
        scenario                      | fixture    | suffixClass    | extendsClause    | open                | close | owner
        'on a plugin descriptor'      | 'NcPlugin' | 'GrailsPlugin' | 'extends Plugin' | ''                  | ''    | 'NcPluginAutoConfiguration'
        'in a group on a plain host'  | 'NcGroup'  | 'Beans'        | ''               | "group('extras') {" | '}'   | 'NcGroupBeans$ExtrasConfiguration'
        'in a group on a descriptor'  | 'NcBoth'   | 'GrailsPlugin' | 'extends Plugin' | "group('extras') {" | '}'   | 'NcBothAutoConfiguration$ExtrasConfiguration'
    }

    def "an anonymous class inside a nested closure in a group cannot reach outward either"() {
        given: "the lift leaves the closure as its enclosing instance, so the group is never behind it"
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            interface NestedGroupGreeter { String greet() }

            @GrailsBeans
            @AutoConfiguration
            class NestedGroupBeans {
                def beans = {
                    group('extras') {
                        method('suffix', String) { '!' }

                        bean('greeter', NestedGroupGreeter) {
                            ['x'].collect { String t ->
                                new NestedGroupGreeter() { String greet() { 'hello' + suffix() } }
                            }[0]
                        }
                    }
                }
            }
        '''

        when:
        compile(source)

        then: "uncaught it is a ClassCastException naming the group and the host, at runtime"
        MultipleCompilationErrorsException e = thrown(MultipleCompilationErrorsException)
        e.message.contains('nothing outside the anonymous class is in reach')
    }

    def "an empty beans block on a plain configuration class is a no-op"() {
        given:
        String source = '''
            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class EmptyBeansConfiguration {
                def beans = { }
            }
        '''

        when:
        Class<?> configuration = compile(source)

        then: "it compiles, contributes no @Bean methods, and keeps its own annotations"
        configuration.declaredMethods.every { !it.isAnnotationPresent(Bean) }
        configuration.annotations*.annotationType()*.simpleName.contains('AutoConfiguration')
        !configuration.declaredFields*.name.contains('beans')
    }
}
