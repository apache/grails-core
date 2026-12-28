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
package org.apache.grails.core.aot

import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Function

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration

import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.aot.generate.NameGenerator
import org.springframework.aot.hint.MemberCategory
import org.springframework.aot.hint.RuntimeHints
import org.springframework.aot.hint.TypeReference
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.beans.factory.aot.BeanFactoryInitializationCode
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.support.GenericApplicationContext
import org.springframework.scheduling.annotation.ProxyAsyncConfiguration
import org.springframework.core.env.Environment
import org.springframework.javapoet.ClassName
import org.springframework.util.StopWatch
import spock.lang.Specification

import org.grails.compiler.beans.AutowireByName
import org.grails.compiler.beans.AutowireByNameRegistrar

/**
 * Covers the beans the framework declares being creatable and wirable in an image.
 *
 * <p>The plugins declare their beans as the application starts -- a registrar's are left out of the
 * generated code and declared again, and the bean DSL's are declared again at run time -- so Spring creates
 * and wires them reflectively, and an image built without these stopped at the first plugin bean declared
 * by class, and then at the first with an autowired setter.</p>
 */
class BeanReflectionBeanFactoryInitializationAotProcessorSpec extends Specification {

    GenericApplicationContext context = new GenericApplicationContext()

    void cleanup() {
        context.close()
    }

    private void register(BeanRegistrar registrar) {
        new BeanRegistryAdapter(context, context.beanFactory, context.environment, registrar.getClass()).register(registrar)
    }

    private RuntimeHints hints() {
        def contribution = new BeanReflectionBeanFactoryInitializationAotProcessor().processAheadOfTime(context.beanFactory)
        def generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('com.example', 'Hints')), new InMemoryGeneratedFiles())
        contribution.applyTo(generation, Mock(BeanFactoryInitializationCode))
        generation.runtimeHints
    }

    private static boolean registered(RuntimeHints hints, Class<?> type, MemberCategory... categories) {
        RuntimeHintsPredicates.reflection().onType(type).withMemberCategories(categories).test(hints)
    }

    void 'a bean a registrar declares by class can be created and given its properties'() {
        given:
            register(new FixtureRegistrar())

        when:
            def hints = hints()

        then: 'it is created through its constructor and given its properties through its setters'
            registered(hints, DeclaredByClassFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS)
    }

    void 'a bean a registrar declares with a supplier is wired but not created reflectively'() {
        given:
            register(new FixtureRegistrar())

        when:
            def hints = hints()

        then: 'the supplier creates it, and Spring still sets its properties afterwards'
            registered(hints, DeclaredWithSupplierFixture, MemberCategory.INVOKE_PUBLIC_METHODS)
            !registered(hints, DeclaredWithSupplierFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)
    }

    void 'a bean declared at run time by other means is covered as well'() {
        given: 'a bean declared by class outside any registrar, as the bean DSL declares one'
            context.registerBean('declaredByDsl', DeclaredByClassFixture)

        when:
            def hints = hints()

        then:
            registered(hints, DeclaredByClassFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS)
    }

    void 'a bean declared by the name of its class is covered too'() {
        given: 'a definition holding only the class name, as the bean DSL often declares one'
            context.registerBeanDefinition('byName', new GenericBeanDefinition(beanClassName: DeclaredByClassFixture.name))

        when:
            def hints = hints()

        then:
            registered(hints, DeclaredByClassFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS)
    }

    void 'the members Spring injects through an annotation can be reached, however visible they are'() {
        given:
            context.registerBean('injected', InjectedFixture)

        when:
            def hints = hints()

        then: 'the post-processor that injects them does so reflectively'
            RuntimeHintsPredicates.reflection().onMethodInvocation(InjectedFixture, 'setEnvironment').test(hints)
            RuntimeHintsPredicates.reflection().onFieldAccess(InjectedFixture, 'context').test(hints)
            RuntimeHintsPredicates.reflection().onFieldAccess(InjectedFixture, 'name').test(hints)
    }

    void 'a Spring bean has only its injection points reached'() {
        given: 'a Spring bean with an autowired method, which the processors registered again under AOT inject too'
            context.registerBean('async', ProxyAsyncConfiguration)
            context.registerBean('ordinary', DeclaredByClassFixture)

        when:
            def hints = hints()

        then: 'the generated code creates it, so its constructors are not registered'
            RuntimeHintsPredicates.reflection().onMethodInvocation(ProxyAsyncConfiguration, 'setConfigurers').test(hints)
            !registered(hints, ProxyAsyncConfiguration, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)
    }

    void 'a Spring class a registrar declares by class can be created'() {
        given: 'a registrar bean is left out of the generated code, so Spring creates it as the registrar declared it'
            register(new SpringClassRegistrar())

        when:
            def hints = hints()

        then:
            registered(hints, StopWatch, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS)
    }

    void 'the product of a factory method has its injection points reached'() {
        given: 'a bean a factory method creates'
            context.registerBeanDefinition('produced', new RootBeanDefinition(FactoryFixture).tap {
                factoryMethodName = 'create'
            })

        when:
            def hints = hints()

        then: 'it is injected after the method returns it'
            RuntimeHintsPredicates.reflection().onFieldAccess(InjectedFixture, 'context').test(hints)
            !registered(hints, InjectedFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)
    }

    void 'a factory-method product autowired by name gets setter reflection hints for concrete and interface-backed beans'() {
        given:
            AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
            aotContext.register(ByNameFactoryConfiguration)
            aotContext.refreshForAotProcessing(new RuntimeHints())

        when:
            def contribution = new BeanReflectionBeanFactoryInitializationAotProcessor()
                    .processAheadOfTime(aotContext.beanFactory)
            def generation = new DefaultGenerationContext(
                    new NameGenerator(ClassName.get('com.example', 'ByNameHints')), new InMemoryGeneratedFiles())
            contribution.applyTo(generation, Mock(BeanFactoryInitializationCode))
            def hints = generation.runtimeHints

        then: 'unannotated setters on both concrete and interface-declared @AutowireByName factory products are registered'
            RuntimeHintsPredicates.reflection().onMethodInvocation(UnannotatedSetterFixture, 'setCollaborator').test(hints)
            RuntimeHintsPredicates.reflection().onMethodInvocation(DefaultInterfaceFixture, 'setCollaborator').test(hints)

        cleanup:
            aotContext.close()
    }

    void 'a plain factory-method definition with AUTOWIRE_BY_NAME gets setter reflection hints'() {
        given:
            context.registerBeanDefinition('byNameProduced', new RootBeanDefinition(ByNameFactoryFixture).tap {
                factoryMethodName = 'create'
                autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
            })

        when:
            def hints = hints()

        then:
            RuntimeHintsPredicates.reflection().onMethodInvocation(UnannotatedSetterFixture, 'setCollaborator').test(hints)
            !registered(hints, UnannotatedSetterFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS)
    }

    void 'an anonymous by-name class registers both public setters and annotated members via binary-name TypeReference'() {
        given:
            InterfaceFixture anonymous = new InterfaceFixture() {
                String dep

                @Autowired
                private String secondary

                @Autowired
                void injectExtra(String extra) {
                }
            }
            Class<?> anonymousClass = anonymous.getClass()
            RootBeanDefinition definition = new RootBeanDefinition(anonymousClass)
            definition.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
            definition.instanceSupplier = { anonymous }
            context.registerBeanDefinition('anonymousByName', definition)

        when:
            def hints = hints()

        then: 'binary-name TypeReference is used without throwing on null canonicalName'
            anonymousClass.canonicalName == null
            RuntimeHintsPredicates.reflection().onType(TypeReference.of(anonymousClass.name))
                    .withMemberCategories(MemberCategory.INVOKE_PUBLIC_METHODS).test(hints)
            hints.reflection().getTypeHint(TypeReference.of(anonymousClass.name))?.fields()?.any { it.name == 'secondary' }
            hints.reflection().getTypeHint(TypeReference.of(anonymousClass.name))?.methods()?.any { it.name == 'injectExtra' }
    }

    void 'a hidden lambda bean class is skipped without throwing during reflection hint registration'() {
        given:
            Function<Object, Object> lambda = Function.identity()
            Class<?> hiddenClass = lambda.getClass()
            RootBeanDefinition definition = new RootBeanDefinition(hiddenClass)
            definition.instanceSupplier = { lambda }
            definition.setAttribute(BeanRegistrationAotProcessor.IGNORE_REGISTRATION_ATTRIBUTE, Boolean.TRUE)
            context.registerBeanDefinition('hiddenLambda', definition)
            context.registerBean('ordinary', DeclaredByClassFixture)

        when:
            def hints = hints()

        then:
            hiddenClass.isHidden()
            registered(hints, DeclaredByClassFixture, MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS)
    }

    void 'a context with no beans contributes nothing'() {
        expect:
            new BeanReflectionBeanFactoryInitializationAotProcessor().processAheadOfTime(context.beanFactory) == null
    }

    void 'an optional target subtype with a missing method signature dependency does not break AOT reflection hints'() {
        given:
            Path classesDir = Files.createTempDirectory('aot-optional-linkage')
            CompilerConfiguration compilerConfig = new CompilerConfiguration()
            compilerConfig.targetDirectory = classesDir.toFile()
            CompilationUnit unit = new CompilationUnit(compilerConfig, null, new GroovyClassLoader(getClass().classLoader))
            unit.addSource('OptionalLinkage.groovy', '''
                package example.optional

                import org.grails.compiler.beans.AutowireByName
                import org.grails.compiler.beans.AutowireByNameRegistrar
                import org.springframework.context.annotation.Bean
                import org.springframework.context.annotation.Configuration
                import org.springframework.context.annotation.Import

                class Unavailable {
                }

                interface ServiceApi {
                }

                class OptionalService implements ServiceApi {
                    Unavailable read() { null }
                }

                class RealService implements ServiceApi {
                    String collaborator
                    void setCollaborator(String collaborator) { this.collaborator = collaborator }
                }

                @Configuration(proxyBeanMethods = false)
                @Import(AutowireByNameRegistrar)
                class OptionalLinkageConfig {
                    @Bean
                    @AutowireByName(targetTypeNames = ['example.optional.OptionalService', 'example.optional.RealService'])
                    ServiceApi service() {
                        new RealService()
                    }
                }
            ''')
            unit.compile()
            Files.delete(classesDir.resolve('example/optional/Unavailable.class'))
            URLClassLoader runtimeLoader = new URLClassLoader([classesDir.toUri().toURL()] as URL[], getClass().classLoader)
            Class<?> configClass = runtimeLoader.loadClass('example.optional.OptionalLinkageConfig')
            Class<?> realServiceClass = runtimeLoader.loadClass('example.optional.RealService')
            AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
            aotContext.classLoader = runtimeLoader
            aotContext.register(configClass)
            aotContext.refresh()

        when:
            def contribution = new BeanReflectionBeanFactoryInitializationAotProcessor()
                    .processAheadOfTime(aotContext.beanFactory)
            def generation = new DefaultGenerationContext(
                    new NameGenerator(ClassName.get('example.optional', 'Test')), new InMemoryGeneratedFiles())
            contribution.applyTo(generation, Mock(BeanFactoryInitializationCode))
            RuntimeHints hints = generation.runtimeHints

        then:
            RuntimeHintsPredicates.reflection().onMethodInvocation(realServiceClass, 'setCollaborator').test(hints)

        cleanup:
            aotContext?.close()
            runtimeLoader?.close()
            classesDir?.toFile()?.deleteDir()
    }

    void 'an optional nested subtype whose enclosing class has an unavailable dependency does not break AOT reflection hints'() {
        given:
            Path classesDir = Files.createTempDirectory('aot-enclosing-linkage')
            CompilerConfiguration compilerConfig = new CompilerConfiguration()
            compilerConfig.targetDirectory = classesDir.toFile()
            CompilationUnit unit = new CompilationUnit(compilerConfig, null, new GroovyClassLoader(getClass().classLoader))
            unit.addSource('EnclosingLinkage.groovy', '''
                package example.enclosing

                import grails.compiler.beans.GrailsBeans
                import org.springframework.boot.autoconfigure.AutoConfiguration

                class Unavailable {
                }

                interface ServiceApi {
                }

                class Outer extends Unavailable {
                    static class OptionalService implements ServiceApi {
                    }
                }

                class RealService implements ServiceApi {
                    String collaborator
                    void setCollaborator(String collaborator) { this.collaborator = collaborator }
                }

                @GrailsBeans
                @AutoConfiguration
                class EnclosingLinkageBeans {
                    def beans = {
                        bean('service', ServiceApi).autowireByName() {
                            if (Boolean.getBoolean('useOptionalEnclosingService')) {
                                return new Outer.OptionalService()
                            }
                            new RealService()
                        }
                    }
                }
            ''')
            unit.compile()
            Files.delete(classesDir.resolve('example/enclosing/Unavailable.class'))
            URLClassLoader runtimeLoader = new URLClassLoader([classesDir.toUri().toURL()] as URL[], getClass().classLoader)
            Class<?> configClass = runtimeLoader.loadClass('example.enclosing.EnclosingLinkageBeans')
            Class<?> realServiceClass = runtimeLoader.loadClass('example.enclosing.RealService')
            AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
            aotContext.classLoader = runtimeLoader
            aotContext.register(configClass)
            aotContext.refresh()

        when:
            def contribution = new BeanReflectionBeanFactoryInitializationAotProcessor()
                    .processAheadOfTime(aotContext.beanFactory)
            def generation = new DefaultGenerationContext(
                    new NameGenerator(ClassName.get('example.enclosing', 'Test')), new InMemoryGeneratedFiles())
            contribution.applyTo(generation, Mock(BeanFactoryInitializationCode))
            RuntimeHints hints = generation.runtimeHints

        then:
            RuntimeHintsPredicates.reflection().onMethodInvocation(realServiceClass, 'setCollaborator').test(hints)

        cleanup:
            aotContext?.close()
            runtimeLoader?.close()
            classesDir?.toFile()?.deleteDir()
    }

    void 'a @GrailsBeans autowireByName() factory-method call returning a concrete implementation registers its setter hint'() {
        given:
            String source = '''
                package example.factoryhint

                import grails.compiler.beans.GrailsBeans
                import org.springframework.boot.autoconfigure.AutoConfiguration

                class Dependency {
                }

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

                @GrailsBeans
                @AutoConfiguration
                class FactoryHintBeans {
                    def beans = {
                        bean(Dependency)
                        bean('service', Api).autowireByName() { Impl.create() }
                    }
                }
            '''
            GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
            loader.parseClass(source)
            Class<?> configClass = loader.loadClass('example.factoryhint.FactoryHintBeans')
            Class<?> implClass = loader.loadClass('example.factoryhint.Impl')
            AnnotationConfigApplicationContext runtimeContext = new AnnotationConfigApplicationContext()
            runtimeContext.classLoader = loader
            runtimeContext.register(configClass)
            runtimeContext.refresh()

            AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
            aotContext.classLoader = loader
            aotContext.register(configClass)
            aotContext.refreshForAotProcessing(new RuntimeHints())

        when:
            boolean instantiatedBeforeAot = aotContext.beanFactory.containsSingleton('service')
            def contribution = new BeanReflectionBeanFactoryInitializationAotProcessor()
                    .processAheadOfTime(aotContext.beanFactory)
            def generation = new DefaultGenerationContext(
                    new NameGenerator(ClassName.get('example.factoryhint', 'Hints')), new InMemoryGeneratedFiles())
            contribution.applyTo(generation, Mock(BeanFactoryInitializationCode))
            RuntimeHints hints = generation.runtimeHints

        then:
            !instantiatedBeforeAot
            runtimeContext.getBean('service').isWired()
            RuntimeHintsPredicates.reflection().onMethodInvocation(implClass, 'setDependency').test(hints)

        cleanup:
            runtimeContext?.close()
            aotContext?.close()
            loader?.close()
    }

    void 'a @GrailsBeans autowireByName() registers setter hints regardless of sibling declaration order, Groovy property getters, or generic List receivers (#caseName)'() {
        given:
            String source = """
                package example.orderhint.${caseName}

                import grails.compiler.beans.GrailsBeans
                import org.springframework.context.annotation.Configuration

                class Dependency {
                }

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

                @GrailsBeans
                @Configuration
                class OrderHintBeans {
                    def beans = {
                        ${beansBody}
                    }
                }
            """
            GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
            loader.parseClass(source)
            Class<?> configClass = loader.loadClass("example.orderhint.${caseName}.OrderHintBeans")
            Class<?> implClass = loader.loadClass("example.orderhint.${caseName}.Impl")
            AnnotationConfigApplicationContext runtimeContext = new AnnotationConfigApplicationContext()
            runtimeContext.classLoader = loader
            runtimeContext.register(configClass)
            runtimeContext.refresh()

            AnnotationConfigApplicationContext aotContext = new AnnotationConfigApplicationContext()
            aotContext.classLoader = loader
            aotContext.register(configClass)
            aotContext.refreshForAotProcessing(new RuntimeHints())

        when:
            boolean instantiatedBeforeAot = aotContext.beanFactory.containsSingleton('service')
            def contribution = new BeanReflectionBeanFactoryInitializationAotProcessor()
                    .processAheadOfTime(aotContext.beanFactory)
            def generation = new DefaultGenerationContext(
                    new NameGenerator(ClassName.get("example.orderhint.${caseName}", 'Hints')), new InMemoryGeneratedFiles())
            contribution.applyTo(generation, Mock(BeanFactoryInitializationCode))
            RuntimeHints hints = generation.runtimeHints

        then:
            !instantiatedBeforeAot
            runtimeContext.getBean('service').isWired()
            RuntimeHintsPredicates.reflection().onMethodInvocation(implClass, 'setDependency').test(hints)

        cleanup:
            runtimeContext?.close()
            aotContext?.close()
            loader?.close()

        where:
            caseName        | beansBody
            'siblingAfter'  | '''bean(Dependency)
                                bean('service', Api).autowireByName() { maker().create() }
                                bean(Maker)'''
            'siblingBefore' | '''bean(Dependency)
                                bean(Maker)
                                bean('service', Api).autowireByName() { maker().create() }'''
            'groovyGetter'  | '''bean(Dependency)
                                bean('service', Api).autowireByName() { new Holder().getMaker().create() }'''
            'genericList'   | '''bean(Dependency)
                                bean('service', Api).autowireByName() {
                                    List<Maker> makers = [new Maker()]
                                    makers.get(0).create()
                                }'''
    }

    static class FixtureRegistrar implements BeanRegistrar {

        @Override
        void register(BeanRegistry registry, Environment environment) {
            registry.registerBean('byClass', DeclaredByClassFixture)
            registry.registerBean('withSupplier', DeclaredWithSupplierFixture) { BeanRegistry.Spec<DeclaredWithSupplierFixture> spec ->
                spec.supplier { new DeclaredWithSupplierFixture() }
            }
        }
    }

    static class SpringClassRegistrar implements BeanRegistrar {

        @Override
        void register(BeanRegistry registry, Environment environment) {
            registry.registerBean('watch', StopWatch)
        }
    }

    static class DeclaredByClassFixture {

        String name
    }

    static class DeclaredWithSupplierFixture {

        String name
    }

    static class FactoryFixture {

        static InjectedFixture create() {
            new InjectedFixture()
        }
    }

    static class InjectedFixture {

        @Autowired
        private GenericApplicationContext context

        @Value('${fixture.name:fixture}')
        private String name

        private Environment environment

        @Autowired
        protected void setEnvironment(Environment environment) {
            this.environment = environment
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(AutowireByNameRegistrar)
    static class ByNameFactoryConfiguration {

        @Bean
        @AutowireByName
        UnannotatedSetterFixture concreteProduct() {
            new UnannotatedSetterFixture()
        }

        @Bean
        @AutowireByName(targetTypeNames = 'org.apache.grails.core.aot.BeanReflectionBeanFactoryInitializationAotProcessorSpec$DefaultInterfaceFixture')
        InterfaceFixture interfaceProduct() {
            new DefaultInterfaceFixture()
        }
    }

    static class ByNameFactoryFixture {

        static UnannotatedSetterFixture create() {
            new UnannotatedSetterFixture()
        }
    }

    static class UnannotatedSetterFixture {

        String collaborator

        void setCollaborator(String collaborator) {
            this.collaborator = collaborator
        }
    }

    interface InterfaceFixture {
    }

    static class DefaultInterfaceFixture implements InterfaceFixture {

        String collaborator

        void setCollaborator(String collaborator) {
            this.collaborator = collaborator
        }
    }
}
