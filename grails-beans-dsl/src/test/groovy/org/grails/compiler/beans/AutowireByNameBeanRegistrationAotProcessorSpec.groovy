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

import java.nio.file.Files
import java.nio.file.Path

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration

import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.aot.generate.NameGenerator
import org.springframework.aot.hint.MemberCategory
import org.springframework.aot.hint.TypeReference
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates
import org.springframework.beans.factory.aot.BeanRegistrationCode
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragments
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.RegisteredBean
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.javapoet.ClassName
import org.springframework.javapoet.CodeBlock
import spock.lang.Specification

/**
 * Covers standalone Spring AOT preservation of {@code AUTOWIRE_BY_NAME} and setter reflection hints
 * for beans marked with {@link AutowireByName}, without requiring {@code grails-core}.
 */
class AutowireByNameBeanRegistrationAotProcessorSpec extends Specification {

    void 'emits setAutowireMode(AUTOWIRE_BY_NAME) and registers unannotated setter hints for @AutowireByName beans'() {
        given:
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.register(ByNameAotConfiguration)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('com.example', 'Aot')), files)

        when: 'Spring AOT processes the context'
        new ApplicationContextAotGenerator().processAheadOfTime(context, generation)
        generation.writeGeneratedContent()
        String generated = files.getGeneratedFiles(org.springframework.aot.generate.GeneratedFiles.Kind.SOURCE)
                .values().collect { it.inputStream.text }.join('\n')

        then: 'AUTOWIRE_BY_NAME is preserved once per @AutowireByName bean definition without duplication'
        generated.count('beanDefinition.setAutowireMode(1);') == 2

        and: 'unannotated setters on both concrete and interface-declared implementation types have reflection hints'
        RuntimeHintsPredicates.reflection().onMethodInvocation(ConcreteConsumer, 'setCollaborator').test(generation.runtimeHints)
        RuntimeHintsPredicates.reflection().onMethodInvocation(DefaultGreeter, 'setCollaborator').test(generation.runtimeHints)

        cleanup:
        context.close()
    }

    void 'ignores non-@AutowireByName beans even if autowired by name'() {
        given:
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        RootBeanDefinition plain = new RootBeanDefinition(ConcreteConsumer)
        plain.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
        context.registerBeanDefinition('plainByName', plain)

        expect:
        new AutowireByNameBeanRegistrationAotProcessor()
                .processAheadOfTime(RegisteredBean.of(context.beanFactory, 'plainByName')) == null

        cleanup:
        context.close()
    }

    void 'contributes setAutowireMode and reflection hints directly for a single registered bean'() {
        given:
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.register(ByNameAotConfiguration)
        context.refreshForAotProcessing(new org.springframework.aot.hint.RuntimeHints())
        RegisteredBean bean = RegisteredBean.of(context.beanFactory, 'greeter')
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('com.example', 'Single')), new InMemoryGeneratedFiles())

        when:
        def contribution = new AutowireByNameBeanRegistrationAotProcessor().processAheadOfTime(bean)
        def delegate = Stub(BeanRegistrationCodeFragments) {
            generateSetBeanDefinitionPropertiesCode(_, _, _, _) >> CodeBlock.builder().build()
        }
        def fragments = contribution.customizeBeanRegistrationCodeFragments(generation, delegate)
        String propertiesCode = fragments.generateSetBeanDefinitionPropertiesCode(
                generation, Mock(BeanRegistrationCode), bean.mergedBeanDefinition, { true }).toString()
        contribution.applyTo(generation, Mock(BeanRegistrationCode))

        then:
        propertiesCode.contains('beanDefinition.setAutowireMode(1);')
        RuntimeHintsPredicates.reflection().onMethodInvocation(DefaultGreeter, 'setCollaborator').test(generation.runtimeHints)

        cleanup:
        context.close()
    }

    void 'end-to-end @GrailsBeans autowireByName() preserves AUTOWIRE_BY_NAME and concrete setter hints under AOT'() {
        given:
        String source = '''
            package com.example.aot

            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class EndToEndByNameAotBeans {
                def beans = {
                    bean(DslCollaborator)
                    bean(DslGreeter, DslDefaultGreeter).autowireByName()
                    bean('anonymousGreeter').autowireByName() {
                        new DslGreeter() {
                            DslCollaborator dslCollaborator

                            @Override
                            String greet() { dslCollaborator != null ? 'anon' : 'missing' }
                        }
                    }
                }
            }

            class DslCollaborator { }

            interface DslGreeter {
                String greet()
            }

            class DslDefaultGreeter implements DslGreeter {
                DslCollaborator dslCollaborator

                @Override
                String greet() { dslCollaborator != null ? 'ok' : 'missing' }
            }
        '''
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> configClass = loader.parseClass(source)
        Class<?> defaultGreeterClass = loader.loadClass('com.example.aot.DslDefaultGreeter')
        Class<?> anonymousGreeterClass = configClass.getDeclaredConstructor().newInstance().anonymousGreeter().getClass()
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        context.register(configClass)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('com.example', 'DslAot')), files)

        when:
        new ApplicationContextAotGenerator().processAheadOfTime(context, generation)
        generation.writeGeneratedContent()
        String generated = files.getGeneratedFiles(org.springframework.aot.generate.GeneratedFiles.Kind.SOURCE)
                .values().collect { it.inputStream.text }.join('\n')

        then:
        generated.count('beanDefinition.setAutowireMode(1);') == 2
        RuntimeHintsPredicates.reflection().onMethodInvocation(defaultGreeterClass, 'setDslCollaborator').test(generation.runtimeHints)
        RuntimeHintsPredicates.reflection().onType(TypeReference.of(anonymousGreeterClass.name))
                .withMemberCategories(MemberCategory.INVOKE_PUBLIC_METHODS).test(generation.runtimeHints)

        cleanup:
        context.close()
    }

    void 'end-to-end @GrailsBeans autowireByName() registers concrete setter hints for static factory results'() {
        given:
        String source = '''
            package com.example.aotfactory

            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @GrailsBeans
            @AutoConfiguration
            class FactoryByNameAotBeans {
                def beans = {
                    bean(Dependency)
                    bean('service', Api).autowireByName() { Impl.create() }
                }
            }

            class Dependency { }

            interface Api {
                boolean isWired()
            }

            class Impl implements Api {
                Dependency dependency

                static Impl create() {
                    new Impl()
                }

                void setDependency(Dependency dependency) {
                    this.dependency = dependency
                }

                @Override
                boolean isWired() {
                    dependency != null
                }
            }
        '''
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> configClass = loader.parseClass(source)
        Class<?> implClass = loader.loadClass('com.example.aotfactory.Impl')
        AnnotationConfigApplicationContext runtimeContext = new AnnotationConfigApplicationContext()
        runtimeContext.classLoader = loader
        runtimeContext.register(configClass)
        runtimeContext.refresh()

        and:
        AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
        aotContext.classLoader = loader
        aotContext.register(configClass)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('com.example.aotfactory', 'FactoryAot')), files)

        when:
        new ApplicationContextAotGenerator().processAheadOfTime(aotContext, generation)
        generation.writeGeneratedContent()
        String generated = files.getGeneratedFiles(org.springframework.aot.generate.GeneratedFiles.Kind.SOURCE)
                .values().collect { it.inputStream.text }.join('\n')

        then:
        runtimeContext.getBean('service').isWired()
        generated.count('beanDefinition.setAutowireMode(1);') == 1
        RuntimeHintsPredicates.reflection().onMethodInvocation(implClass, 'setDependency').test(generation.runtimeHints)

        cleanup:
        runtimeContext.close()
        aotContext.close()
    }

    void 'end-to-end @GrailsBeans autowireByName() registers setter hints regardless of sibling declaration order, Groovy property getters, or generic List receivers (#caseName)'() {
        given:
        String source = """
            package com.example.aotorder.${caseName}

            import grails.compiler.beans.GrailsBeans
            import org.springframework.context.annotation.Configuration

            @GrailsBeans
            @Configuration
            class OrderAwareByNameAotBeans {
                def beans = {
                    ${beansBody}
                }
            }

            class Dependency { }

            interface Api {
                boolean isWired()
            }

            class Impl implements Api {
                Dependency dependency

                void setDependency(Dependency dependency) {
                    this.dependency = dependency
                }

                @Override
                boolean isWired() {
                    dependency != null
                }
            }

            class Maker {
                Impl create() {
                    new Impl()
                }
            }

            class Holder {
                Maker maker = new Maker()
            }
        """
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        Class<?> configClass = loader.parseClass(source)
        Class<?> implClass = loader.loadClass("com.example.aotorder.${caseName}.Impl")
        AnnotationConfigApplicationContext runtimeContext = new AnnotationConfigApplicationContext()
        runtimeContext.classLoader = loader
        runtimeContext.register(configClass)
        runtimeContext.refresh()

        and:
        AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
        aotContext.classLoader = loader
        aotContext.register(configClass)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get("com.example.aotorder.${caseName}", 'OrderAot')), files)

        when:
        new ApplicationContextAotGenerator().processAheadOfTime(aotContext, generation)
        generation.writeGeneratedContent()

        then:
        runtimeContext.getBean('service').isWired()
        RuntimeHintsPredicates.reflection().onMethodInvocation(implClass, 'setDependency').test(generation.runtimeHints)

        cleanup:
        runtimeContext.close()
        aotContext.close()

        where:
        caseName       | beansBody
        'siblingAfter' | '''bean(Dependency)
                            bean('service', Api).autowireByName() { maker().create() }
                            bean(Maker)'''
        'siblingBefore'| '''bean(Dependency)
                            bean(Maker)
                            bean('service', Api).autowireByName() { maker().create() }'''
        'groovyGetter' | '''bean(Dependency)
                            bean('service', Api).autowireByName() { new Holder().getMaker().create() }'''
        'genericList'  | '''bean(Dependency)
                            bean('service', Api).autowireByName() {
                                List<Maker> makers = [new Maker()]
                                makers.get(0).create()
                            }'''
    }

    def "an absent optional targetTypeName does not break by-name wiring or AOT hints for available implementations"() {
        given:
        def context = new AnnotationConfigApplicationContext()
        context.register(OptionalTargetNameConfiguration)
        context.refresh()

        and:
        def aotContext = new AnnotationConfigApplicationContext()
        aotContext.register(OptionalTargetNameConfiguration)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('com.example', 'OptionalAot')), files)
        new ApplicationContextAotGenerator().processAheadOfTime(aotContext, generation)
        generation.writeGeneratedContent()

        expect:
        context.getBean(Greeter).greet() == 'wired'
        RuntimeHintsPredicates.reflection().onMethodInvocation(DefaultGreeter, 'setCollaborator').test(generation.runtimeHints)

        cleanup:
        context.close()
        aotContext.close()
    }

    def "an optional nested subtype whose enclosing class has an unavailable dependency does not break standalone AOT hints"() {
        given:
        Path classesDir = Files.createTempDirectory('aot-dsl-enclosing-linkage')
        CompilerConfiguration compilerConfig = new CompilerConfiguration()
        compilerConfig.targetDirectory = classesDir.toFile()
        CompilationUnit unit = new CompilationUnit(compilerConfig, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource('EnclosingDslLinkage.groovy', '''
            package example.dslenclosing

            import grails.compiler.beans.GrailsBeans
            import org.springframework.boot.autoconfigure.AutoConfiguration

            class Unavailable {
            }

            class Collaborator {
            }

            interface ServiceApi {
                String greet()
            }

            class Outer extends Unavailable {
                static class OptionalService implements ServiceApi {
                    @Override
                    String greet() { 'optional' }
                }
            }

            class RealService implements ServiceApi {
                Collaborator collaborator
                void setCollaborator(Collaborator collaborator) { this.collaborator = collaborator }

                @Override
                String greet() { collaborator != null ? 'real-wired' : 'real-unwired' }
            }

            @GrailsBeans
            @AutoConfiguration
            class EnclosingDslLinkageBeans {
                def beans = {
                    bean(Collaborator)
                    bean('service', ServiceApi).autowireByName() {
                        if (Boolean.getBoolean('useOptionalDslEnclosingService')) {
                            return new Outer.OptionalService()
                        }
                        new RealService()
                    }
                }
            }
        ''')
        unit.compile()
        Files.delete(classesDir.resolve('example/dslenclosing/Unavailable.class'))
        URLClassLoader runtimeLoader = new URLClassLoader([classesDir.toUri().toURL()] as URL[], getClass().classLoader)
        Class<?> configClass = runtimeLoader.loadClass('example.dslenclosing.EnclosingDslLinkageBeans')
        Class<?> realServiceClass = runtimeLoader.loadClass('example.dslenclosing.RealService')
        AnnotationConfigApplicationContext runtimeContext = new AnnotationConfigApplicationContext()
        runtimeContext.classLoader = runtimeLoader
        runtimeContext.register(configClass)
        runtimeContext.refresh()

        and:
        AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
        aotContext.classLoader = runtimeLoader
        aotContext.register(configClass)
        InMemoryGeneratedFiles files = new InMemoryGeneratedFiles()
        DefaultGenerationContext generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('example.dslenclosing', 'Aot')), files)

        when:
        new ApplicationContextAotGenerator().processAheadOfTime(aotContext, generation)
        generation.writeGeneratedContent()

        then:
        runtimeContext.getBean('service').greet() == 'real-wired'
        RuntimeHintsPredicates.reflection().onMethodInvocation(realServiceClass, 'setCollaborator').test(generation.runtimeHints)

        cleanup:
        runtimeContext?.close()
        aotContext?.close()
        runtimeLoader?.close()
        classesDir?.toFile()?.deleteDir()
    }

    @Configuration(proxyBeanMethods = false)
    @Import(AutowireByNameRegistrar)
    static class OptionalTargetNameConfiguration {

        @Bean
        Collaborator collaborator() {
            new Collaborator()
        }

        @Bean
        @AutowireByName(targetTypeNames = ['optional.AbsentOptionalGreeter', 'org.grails.compiler.beans.AutowireByNameBeanRegistrationAotProcessorSpec$DefaultGreeter'])
        Greeter greeter() {
            new DefaultGreeter()
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(AutowireByNameRegistrar)
    static class ByNameAotConfiguration {

        @Bean
        Collaborator collaborator() {
            new Collaborator()
        }

        @Bean
        @AutowireByName
        ConcreteConsumer concreteConsumer() {
            new ConcreteConsumer()
        }

        @Bean
        @AutowireByName(targetTypeNames = 'org.grails.compiler.beans.AutowireByNameBeanRegistrationAotProcessorSpec$DefaultGreeter')
        Greeter greeter() {
            new DefaultGreeter()
        }
    }

    static class Collaborator {
    }

    static class ConcreteConsumer {

        Collaborator collaborator

        void setCollaborator(Collaborator collaborator) {
            this.collaborator = collaborator
        }
    }

    interface Greeter {
        String greet()
    }

    static class DefaultGreeter implements Greeter {

        Collaborator collaborator

        void setCollaborator(Collaborator collaborator) {
            this.collaborator = collaborator
        }

        @Override
        String greet() {
            collaborator != null ? 'wired' : 'missing'
        }
    }
}
