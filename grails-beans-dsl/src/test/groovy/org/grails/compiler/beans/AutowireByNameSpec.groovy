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

import java.lang.reflect.Method

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.Phases
import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.aot.generate.NameGenerator
import org.springframework.beans.factory.BeanCreationException
import org.springframework.beans.factory.BeanCurrentlyInCreationException
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.context.EnvironmentAware
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.Environment
import org.springframework.javapoet.ClassName
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import grails.compiler.beans.GrailsBeans
import grails.spring.BeanBuilder

/**
 * {@code .autowireByName()} gives a bean of a {@code beans} block the beans named after its properties, as
 * Spring gives a bean builder definition with {@code bean.autowire = 'byName'}. Each feature that compares the two
 * starts one context with the bean defined by a bean builder and one with the bean declared in a block, with the
 * same other beans.
 */
class AutowireByNameSpec extends Specification {

    @TempDir
    File tempDir

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
    }

    private static final String TARGET_BLOCK = '''
        import grails.compiler.beans.GrailsBeans
        import org.grails.compiler.beans.ByNameHelper
        import org.grails.compiler.beans.ByNameTarget
        import org.springframework.beans.factory.annotation.Qualifier
        import org.springframework.context.annotation.Configuration

        @GrailsBeans
        @Configuration(proxyBeanMethods = false)
        class TargetBeans {
            def beans = {
                bean('target', ByNameTarget).autowireByName() { @Qualifier('explicitValue') ByNameHelper explicitValue ->
                    new ByNameTarget(declared: explicitValue)
                }
            }
        }
    '''

    @Unroll
    void 'a #source bean is given the same beans as a bean builder definition that autowires by name'() {
        when:
        context = start(definition)
        ByNameTarget target = context.getBean('target', ByNameTarget)

        then: 'a property of any type that is not simple gets the bean of its name'
        target.collaborator.is(context.getBean('collaborator'))
        target.helper.is(context.getBean('helper'))

        and: 'a simple property does not, although a bean has its name'
        target.greeting == null

        and: 'a property no bean is named after keeps its value, and is no error'
        target.missing == null

        and: 'a value the class gave the property is replaced'
        target.initialized.is(context.getBean('initialized'))

        and: 'the property the definition sets keeps its value'
        target.declared.is(context.getBean('explicitValue'))

        and: 'a setter an Aware interface declares is left to the Aware callback'
        target.environmentCalls == 1
        target.environment.is(context.environment)

        and: "the bean's annotated members are injected once"
        target.autowiredCalls == 1

        and: 'the beans it is given are recorded as its dependencies, so they outlive it'
        context.beanFactory.getDependentBeans('helper') as List == ['target']
        context.beanFactory.getDependentBeans('collaborator') as List == ['target']

        where:
        source          | definition
        'bean builder'  | BEAN_BUILDER
        'beans block'   | compile(TARGET_BLOCK)
    }

    void "a property the block's body sets by a statement is given the bean of its name, as one a constructor sets is"() {
        given:
        Class<?> beans = compile('''
            import grails.compiler.beans.GrailsBeans
            import org.grails.compiler.beans.ByNameHelper
            import org.grails.compiler.beans.ByNameTarget
            import org.springframework.beans.factory.annotation.Qualifier
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class StatementBeans {
                def beans = {
                    bean('target', ByNameTarget).autowireByName() { @Qualifier('explicitValue') ByNameHelper explicitValue ->
                        ByNameTarget target = new ByNameTarget()
                        target.declared = explicitValue
                        target
                    }
                }
            }
        ''')

        when:
        context = start(beans)

        then:
        context.getBean('target', ByNameTarget).declared.is(context.getBean('declared'))
    }

    void 'the bean method takes the bean factory after the parameters of the closure'() {
        given:
        Class<?> beans = compile(TARGET_BLOCK)

        when:
        Method method = beans.getDeclaredMethod('target', ByNameHelper, BeanFactory)

        then:
        method.parameterTypes as List == [ByNameHelper, BeanFactory]
        method.parameterAnnotations[0]*.annotationType() == [Qualifier]
    }

    void 'it works with the other qualifiers'() {
        given:
        Class<?> beans = compile('''
            import grails.compiler.beans.GrailsBeans
            import org.grails.compiler.beans.ByNameTarget
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class QualifiedBeans {
                def beans = {
                    bean('lazyTarget', ByNameTarget).conditionalOnMissingBeanName().lazy().autowireByName()
                    bean('keptTarget', ByNameTarget).conditionalOnMissingBeanName().autowireByName()
                    bean('staticTarget', ByNameTarget).staticMethod().autowireByName()
                    bean('prototypeTarget', ByNameTarget).scope('prototype').autowireByName()
                    bean('aliasedTarget', ByNameTarget).aliases('otherName').primary().autowireByName()
                    group('grouped').conditionalOnProperty('byname.grouped', havingValue: 'true', matchIfMissing: true) {
                        bean('groupedTarget', ByNameTarget).autowireByName()
                    }
                }
            }
        ''')

        when:
        context = start(beans, [:]) {
            registerBean('keptTarget', ByNameTarget, { new ByNameTarget() })
        }

        then: 'a lazy bean is given them when it is created'
        !context.beanFactory.containsSingleton('lazyTarget')
        context.getBean('lazyTarget', ByNameTarget).helper.is(context.getBean('helper'))

        and: 'a bean that backs off is not created by the block'
        context.getBean('keptTarget', ByNameTarget).helper == null

        and:
        context.getBean('staticTarget', ByNameTarget).helper.is(context.getBean('helper'))
        context.getBean('groupedTarget', ByNameTarget).helper.is(context.getBean('helper'))
        context.getBean('otherName', ByNameTarget).helper.is(context.getBean('helper'))

        and: 'each instance of a prototype is given them'
        !context.getBean('prototypeTarget').is(context.getBean('prototypeTarget'))
        context.getBean('prototypeTarget', ByNameTarget).helper.is(context.getBean('helper'))
    }

    @Unroll
    void 'a block on a #host class compiles statically under @CompileStatic'() {
        given:
        File classes = compileToClassFiles(source, 'Static.groovy')

        expect:
        !usesInvokeDynamic(new File(classes, generatedClass + '.class'))

        when:
        context = new AnnotationConfigApplicationContext()
        registerCollaborators(context)
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.addClasspath(classes.absolutePath)
        context.register(loader.loadClass(generatedClass))
        context.refresh()

        then:
        context.getBean('target', ByNameTarget).helper.is(context.getBean('helper'))

        where:
        host                | generatedClass                   | source
        'configuration'     | 'StaticByNameBeans'              | '''
            import grails.compiler.beans.GrailsBeans
            import groovy.transform.CompileStatic
            import org.grails.compiler.beans.ByNameHelper
            import org.grails.compiler.beans.ByNameTarget
            import org.springframework.beans.factory.annotation.Qualifier
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @CompileStatic
            @Configuration(proxyBeanMethods = false)
            class StaticByNameBeans {
                def beans = {
                    bean('target', ByNameTarget).autowireByName() { @Qualifier('explicitValue') ByNameHelper explicitValue ->
                        if (explicitValue == null) {
                            return new ByNameTarget()
                        }
                        new ByNameTarget(declared: explicitValue)
                    }
                }
            }
        '''
        'plugin descriptor' | 'StaticByNameAutoConfiguration' | '''
            import grails.compiler.beans.GrailsBeans
            import grails.plugins.Plugin
            import groovy.transform.CompileStatic
            import org.grails.compiler.beans.ByNameTarget
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @CompileStatic
            @AutoConfiguration
            class StaticByNameGrailsPlugin extends Plugin {
                String version = '1.0'

                def beans = {
                    bean('target', ByNameTarget).autowireByName()
                }
            }
        '''
    }

    void 'every return of the body is given the beans, and a return inside a nested closure is not'() {
        given:
        Class<?> beans = compile('''
            import grails.compiler.beans.GrailsBeans
            import org.grails.compiler.beans.ByNameTarget
            import org.springframework.beans.factory.annotation.Value
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class ReturningBeans {
                def beans = {
                    bean('target', ByNameTarget).autowireByName() { @Value('${byname.early:false}') boolean early ->
                        if (early) {
                            return new ByNameTarget(greeting: 'early')
                        }
                        List<ByNameTarget> made = [1].collect { int ignored -> return new ByNameTarget(greeting: 'nested') }
                        made.first().greeting = 'late'
                        made.first()
                    }
                }
            }
        ''')

        when:
        context = start(beans, [('byname.early'): early])
        ByNameTarget target = context.getBean('target', ByNameTarget)

        then:
        target.greeting == greeting
        target.helper.is(context.getBean('helper'))

        where:
        early   || greeting
        'true'  || 'early'
        'false' || 'late'
    }

    void 'a bean the properties bring into being cannot be given the bean that is being created, where a bean builder definition can'() {
        given:
        Class<?> beans = compile('''
            import grails.compiler.beans.GrailsBeans
            import org.grails.compiler.beans.ByNameFirst
            import org.grails.compiler.beans.ByNameSecond
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class CycleBeans {
                def beans = {
                    bean('first', ByNameFirst).autowireByName()
                    bean('second', ByNameSecond).autowireByName()
                }
            }
        ''')

        when: 'the properties are set while the method runs, before Spring has the bean to give early'
        context = new AnnotationConfigApplicationContext()
        context.allowCircularReferences = true
        context.register(beans)
        context.refresh()

        then:
        BeanCreationException e = thrown()
        rootCause(e) instanceof BeanCurrentlyInCreationException

        when: 'bean builder definitions are populated after Spring holds an early reference'
        context = new AnnotationConfigApplicationContext()
        context.allowCircularReferences = true
        BeanBuilder builder = new BeanBuilder()
        builder.beans {
            first(ByNameFirst) { bean -> bean.autowire = 'byName' }
            second(ByNameSecond) { bean -> bean.autowire = 'byName' }
        }
        builder.registerBeans(context)
        context.refresh()

        then:
        context.getBean('first', ByNameFirst).second.first.is(context.getBean('first'))
    }

    void 'the ahead-of-time generator writes the bean factory argument out'() {
        given:
        GenericApplicationContext generic = new GenericApplicationContext()
        AnnotationConfigUtils.registerAnnotationConfigProcessors(generic)
        generic.registerBean(AotByNameBeans)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('org.grails.compiler.beans.aot', 'ByNameAotTest')), files)

        when:
        new ApplicationContextAotGenerator().processAheadOfTime(generic, generation)
        generation.writeGeneratedContent()
        String code = files.getGeneratedFiles(GeneratedFiles.Kind.SOURCE).values().collect { source ->
            source.inputStream.withStream { InputStream input -> input.getText('UTF-8') }
        }.join('\n')

        then: 'Spring resolves the parameter as it resolves any of a factory method, and calls the method'
        code.contains('forFactoryMethod(AotByNameBeans.class, "aotTarget", BeanFactory.class)')

        cleanup:
        generic.close()
    }

    void 'the definition of the bean is an ordinary @Bean definition, which Spring autowires by constructor'() {
        when:
        context = start(compile(TARGET_BLOCK))

        then:
        context.beanFactory.getBeanDefinition('target').autowireMode == AbstractBeanDefinition.AUTOWIRE_CONSTRUCTOR
    }

    @Unroll
    void 'rejects .autowireByName() #description'() {
        when:
        compile("""
            import grails.compiler.beans.GrailsBeans
            import org.grails.compiler.beans.ByNameTarget
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration(proxyBeanMethods = false)
            class BadBeans {
                def beans = {
                    ${declaration}
                }
            }
        """)

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains(message)

        where:
        description           | declaration                                                          || message
        'with arguments'      | "bean('target', ByNameTarget).autowireByName('helper')"             || '.autowireByName() takes no arguments'
        'on a field'          | "field('target', ByNameTarget).autowireByName()"                    || '.autowireByName(...) cannot be chained onto field(...)'
        'on a helper method'  | "method('target', ByNameTarget).autowireByName() { null }"          || '.autowireByName(...) cannot be chained onto method(...)'
        'on a group'          | "group('grouped').autowireByName() { bean('target', ByNameTarget) }" || '.autowireByName(...) cannot be chained onto group(...)'
        'twice'               | "bean('target', ByNameTarget).autowireByName().autowireByName()"    || '.autowireByName(...) may only be chained once'
    }

    private static final Object BEAN_BUILDER = new Object()

    private AnnotationConfigApplicationContext start(Object definition, Map<String, Object> properties = [:],
                                                     @DelegatesTo(AnnotationConfigApplicationContext) Closure extra = null) {
        AnnotationConfigApplicationContext started = new AnnotationConfigApplicationContext()
        started.environment.propertySources.addFirst(
                new org.springframework.core.env.MapPropertySource('byName', properties))
        registerCollaborators(started)
        if (definition.is(BEAN_BUILDER)) {
            BeanBuilder builder = new BeanBuilder()
            builder.beans {
                target(ByNameTarget) { bean ->
                    bean.autowire = 'byName'
                    declared = ref('explicitValue')
                }
            }
            builder.registerBeans(started)
        }
        else {
            started.register((Class<?>) definition)
        }
        if (extra != null) {
            started.with(extra)
        }
        started.refresh()
        started
    }

    private static void registerCollaborators(GenericApplicationContext target) {
        target.registerBean('collaborator', ByNameHelper, { new ByNameHelper('collaborator') })
        target.registerBean('helper', ByNameHelper, { new ByNameHelper('helper') })
        target.registerBean('greeting', String, { 'a greeting bean' })
        target.registerBean('initialized', ByNameHelper, { new ByNameHelper('initialized') })
        target.registerBean('declared', ByNameHelper, { new ByNameHelper('declared') })
        target.registerBean('explicitValue', ByNameHelper, { new ByNameHelper('explicit') })
        target.registerBean('counter', ByNameCounter, { new ByNameCounter() })
    }

    private static Class<?> compile(String source) {
        new GroovyClassLoader(AutowireByNameSpec.classLoader).parseClass(source)
    }

    private File compileToClassFiles(String source, String fileName) {
        File destination = new File(tempDir, UUID.randomUUID().toString())
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = destination
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource(fileName, source)
        unit.compile(Phases.OUTPUT)
        destination
    }

    private static boolean usesInvokeDynamic(File classFile) {
        String javap = "${System.getProperty('java.home')}/bin/javap"
        Process process = [javap, '-c', '-p', classFile.absolutePath].execute()
        String disassembled = process.text
        process.waitFor()
        disassembled.contains('invokedynamic')
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause.cause != null && !cause.cause.is(cause)) {
            cause = cause.cause
        }
        cause
    }
}

class ByNameHelper {

    final String name

    ByNameHelper(String name) {
        this.name = name
    }
}

class ByNameCounter {
}

class ByNameTarget implements EnvironmentAware {

    def collaborator
    ByNameHelper helper
    String greeting
    ByNameHelper missing
    ByNameHelper initialized = new ByNameHelper('field initializer')
    ByNameHelper declared

    Environment environment
    int environmentCalls
    int autowiredCalls

    @Override
    void setEnvironment(Environment environment) {
        environmentCalls++
        this.environment = environment
    }

    @Autowired
    void count(ByNameCounter counter) {
        autowiredCalls++
    }
}

class ByNameFirst {
    ByNameSecond second
}

class ByNameSecond {
    ByNameFirst first
}

@GrailsBeans
@Configuration(proxyBeanMethods = false)
class AotByNameBeans {

    def beans = {
        bean('aotTarget', ByNameTarget).autowireByName()
    }
}
