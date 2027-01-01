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
package org.grails.testing

import java.lang.annotation.ElementType
import java.lang.annotation.Inherited
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target
import java.nio.file.Files
import java.nio.file.Path

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.springframework.aop.scope.ScopedProxyUtils
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.ListableBeanFactory
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanDefinitionHolder
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanNameGenerator
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationBeanNameGenerator
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.FilterType
import org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.Profile
import org.springframework.context.annotation.Scope
import org.springframework.context.annotation.ScopedProxyMode
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.config.TaskManagementConfigUtils
import org.springframework.stereotype.Component

import grails.compiler.beans.GrailsBeans
import grails.config.Settings
import grails.core.support.proxy.DefaultProxyHandler
import grails.testing.services.ServiceUnitTest
import grails.util.Holders
import org.grails.encoder.CodecLookup
import org.grails.plugins.codecs.CodecsConfiguration
import org.grails.plugins.codecs.DefaultCodecLookup
import spock.lang.Specification

class ImportedMessageSource extends StaticMessageSource {
}

class ImportedProxyHandler extends DefaultProxyHandler {
}

class ImportedCodecLookup extends DefaultCodecLookup {
}

/** Shared beans, declared with the beans DSL on a configuration class of their own. */
@GrailsBeans
@Configuration
class ImportedGreetings {

    def beans = {
        bean('importedGreeting', StringBuilder) { new StringBuilder('imported') }
        bean('sharedWithInheritedImport', StringBuilder) { new StringBuilder('test class') }
        bean('sharedWithTraitImport', StringBuilder) { new StringBuilder('test class') }
        bean('sharedWithBeansBlock', StringBuilder) { new StringBuilder('imported') }
        bean('sharedWithNestedClass', StringBuilder) { new StringBuilder('imported') }
        bean('messageSource', ImportedMessageSource)
        bean('proxyHandler', ImportedProxyHandler)
        bean('codecLookup', CodecLookup) { new ImportedCodecLookup() }
        bean('importedHelper', GreetingHelper)
    }
}

@Configuration
class TraitImportedConfiguration {

    @Bean
    StringBuilder traitGreeting() { new StringBuilder('trait') }

    @Bean
    StringBuilder sharedBetweenTraits() { new StringBuilder('trait') }

    @Bean
    StringBuilder sharedWithTraitImport() { new StringBuilder('trait') }
}

@Configuration
class ExtendingTraitImportedConfiguration {

    @Bean
    StringBuilder extendingTraitGreeting() { new StringBuilder('extending trait') }

    @Bean
    StringBuilder sharedBetweenTraits() { new StringBuilder('extending trait') }

    @Bean
    StringBuilder sharedWithTraitImport() { new StringBuilder('extending trait') }
}

@Configuration
class BaseImportedConfiguration {

    @Bean
    StringBuilder baseGreeting() { new StringBuilder('base') }

    @Bean
    StringBuilder sharedWithInheritedImport() { new StringBuilder('base') }
}

@Configuration
class BaseTraitImportedConfiguration {

    @Bean
    StringBuilder baseTraitGreeting() { new StringBuilder('base trait') }
}

class RegistrarMarker {
}

/** Registers a bean of a new name each time it runs, so running twice shows. */
class CountingRegistrar implements ImportBeanDefinitionRegistrar {

    private static int runs

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("registrarMarker${++runs}".toString(), new RootBeanDefinition(RegistrarMarker))
    }
}

class ImportedBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment environment) {
        registry.registerBean('fromImportedBeanRegistrar', StringBuilder) { BeanRegistry.Spec<StringBuilder> spec ->
            spec.supplier { new StringBuilder('bean-registrar') }
        }
    }
}

@Configuration
class SelectedConfiguration {

    @Bean
    StringBuilder selectedGreeting() { new StringBuilder('selected') }
}

class GreetingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        [SelectedConfiguration.name] as String[]
    }
}

@Configuration
class MetaImportedConfiguration {

    @Bean
    StringBuilder metaGreeting() { new StringBuilder('meta') }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(MetaImportedConfiguration)
@interface EnableMetaGreeting {
}

@Import([TraitImportedConfiguration, CountingRegistrar])
trait ImportingTrait {
}

@EnableMetaGreeting
@Import(ExtendingTraitImportedConfiguration)
trait ExtendingImportingTrait extends ImportingTrait {
}

@Import(BaseTraitImportedConfiguration)
trait BaseImportingTrait {
}

@Import(BaseImportedConfiguration)
abstract class ImportingBaseSpec extends Specification implements GrailsUnitTest, BaseImportingTrait {
}

@Import([ImportedGreetings, CountingRegistrar, GreetingSelector, ImportedBeanRegistrar])
class ImportedConfigurationSpec extends ImportingBaseSpec implements ExtendingImportingTrait {

    def beans = {
        bean('sharedWithBeansBlock', StringBuilder) { new StringBuilder('beans block') }
    }

    @Configuration
    static class NestedConfiguration {

        @Bean
        StringBuilder sharedWithNestedClass() { new StringBuilder('nested class') }
    }

    void "a class the test imports is registered"() {
        expect:
        applicationContext.getBean('importedGreeting').toString() == 'imported'
    }

    void "so is one a test it extends imports, or a trait implemented by the test or by a test it extends"() {
        expect:
        applicationContext.getBean('baseGreeting').toString() == 'base'
        applicationContext.getBean('traitGreeting').toString() == 'trait'
        applicationContext.getBean('extendingTraitGreeting').toString() == 'extending trait'
        applicationContext.getBean('baseTraitGreeting').toString() == 'base trait'
    }

    void "an annotation meta-annotated with @Import imports too"() {
        expect:
        applicationContext.getBean('metaGreeting').toString() == 'meta'
    }

    void "an ImportSelector, BeanRegistrar and ImportBeanDefinitionRegistrar work as they do on a configuration class"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBean('fromImportedBeanRegistrar').toString() == 'bean-registrar'
        applicationContext.getBeanNamesForType(RegistrarMarker).length > 0
    }

    void "a class imported twice, by the test and by its trait, is applied once"() {
        expect: 'the registrar ran once'
        applicationContext.getBeanNamesForType(RegistrarMarker).length == 1
    }

    void "imported configuration precedence follows Spring's configuration-class rules"() {
        expect: 'an extending trait wins over its super-trait, and the test class wins over its traits'
        applicationContext.getBean('sharedBetweenTraits').toString() == 'extending trait'
        applicationContext.getBean('sharedWithTraitImport').toString() == 'test class'

        and: 'a base test class import runs after the subclass import, as for a Spring @Configuration and its superclass'
        applicationContext.getBean('sharedWithInheritedImport').toString() == 'base'
    }

    void "a nested configuration class and the beans block win a name they share with an imported class"() {
        expect:
        applicationContext.getBean('sharedWithNestedClass').toString() == 'nested class'
        applicationContext.getBean('sharedWithBeansBlock').toString() == 'beans block'
    }

    void "an imported bean replaces a harness stand-in but not an unconditional framework or plugin bean"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ImportedMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')

        and: 'plugin and unconditional framework beans still win and are not marked test-declared'
        applicationContext.getBean('proxyHandler').getClass() == DefaultProxyHandler
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'proxyHandler')
        applicationContext.getBean('codecLookup').getClass() == DefaultCodecLookup
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'codecLookup')
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'grailsApplication')
    }

    void "imported classes are not among the configuration classes, and neither the test class nor TestImports stays registered"() {
        expect:
        configurationClasses*.simpleName == ['NestedConfiguration', 'BeansConfiguration']
        !applicationContext.beanFactory.containsBeanDefinition(ImportedConfigurationSpec.name)
        !applicationContext.beanFactory.containsBeanDefinition(GrailsApplicationBuilder.TestImports.name)
        !applicationContext.beanFactory.containsBeanDefinition(GrailsApplicationBuilder.BeforeTestImports.name)
    }
}

@Import(TraitImportedConfiguration)
class ImportWithConfigurationClassesOverriddenSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class UnlistedConfiguration {

        @Bean
        StringBuilder unlistedGreeting() { new StringBuilder('unlisted') }
    }

    Set<Class<?>> getConfigurationClasses() {
        [] as Set<Class<?>>
    }

    void "overriding getConfigurationClasses() replaces the nested classes, not what the test imports"() {
        expect:
        applicationContext.getBean('traitGreeting').toString() == 'trait'
        !applicationContext.containsBean('unlistedGreeting')
    }
}

class ImportedGreetingService {
    GreetingHelper importedHelper
}

@Import(ImportedGreetings)
trait ImportedGreetingsTrait {
}

class ImportViaTraitServiceSpec extends Specification implements ServiceUnitTest<ImportedGreetingService>, ImportedGreetingsTrait {

    void "a testing trait and a trait importing shared beans combine"() {
        expect: 'the service under test is wired with the imported bean'
        service.importedHelper.text == 'hello'
    }
}

@EnableAsync
class EnableAsyncOnSpecSpec extends Specification implements GrailsUnitTest {

    void "@EnableAsync on a test class gives AsyncConfigurationSelector and ProxyAsyncConfiguration the test's metadata"() {
        expect:
        applicationContext.containsBean(TaskManagementConfigUtils.ASYNC_ANNOTATION_PROCESSOR_BEAN_NAME)
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([
        MetadataCapturingSelector,
        MetadataCapturingRegistrar,
        MetadataCapturingBeanRegistrar,
        MetadataCapturingImportAwareConfiguration
])
@interface EnableMetadataCapture {
    String label()
}

class MetadataCapturingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        Map<String, Object> attributes = importingClassMetadata.getAnnotationAttributes(EnableMetadataCapture.name)
        assert attributes != null
        assert attributes['label'] == 'from-spec'
        assert importingClassMetadata.className == OriginatingImportMetadataSpec.name
        [SelectedByMetadataConfiguration.name] as String[]
    }
}

@Configuration
class SelectedByMetadataConfiguration {

    @Bean
    StringBuilder selectedByMetadataGreeting() {
        new StringBuilder('selected-with-metadata')
    }
}

class MetadataCapturingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Map<String, Object> attributes = importingClassMetadata.getAnnotationAttributes(EnableMetadataCapture.name)
        RootBeanDefinition definition = new RootBeanDefinition(StringBuilder)
        definition.constructorArgumentValues.addGenericArgumentValue(
                "${importingClassMetadata.className}:${attributes['label']}".toString()
        )
        registry.registerBeanDefinition('capturedByRegistrar', definition)
    }
}

class MetadataCapturingBeanRegistrar implements BeanRegistrar, ImportAware {

    private String captured

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        Map<String, Object> attributes = importMetadata.getAnnotationAttributes(EnableMetadataCapture.name)
        this.captured = "${importMetadata.className}:${attributes['label']}"
    }

    @Override
    void register(BeanRegistry registry, Environment environment) {
        String value = this.captured
        registry.registerBean('capturedByBeanRegistrar', StringBuilder) { BeanRegistry.Spec<StringBuilder> spec ->
            spec.supplier { new StringBuilder(value) }
        }
    }
}

@Configuration
class MetadataCapturingImportAwareConfiguration implements ImportAware {

    private String capturedLabel
    private String capturedClassName

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        Map<String, Object> attributes = importMetadata.getAnnotationAttributes(EnableMetadataCapture.name)
        this.capturedLabel = attributes['label'] as String
        this.capturedClassName = importMetadata.className
    }

    @Bean
    StringBuilder capturedByImportAware() {
        new StringBuilder("${capturedClassName}:${capturedLabel}")
    }
}

@EnableMetadataCapture(label = 'from-spec')
class OriginatingImportMetadataSpec extends Specification implements GrailsUnitTest {

    void "ImportSelector, ImportBeanDefinitionRegistrar, BeanRegistrar and ImportAware receive the test class's metadata"() {
        expect:
        applicationContext.getBean('selectedByMetadataGreeting').toString() == 'selected-with-metadata'
        applicationContext.getBean('capturedByRegistrar').toString() == "${OriginatingImportMetadataSpec.name}:from-spec"
        applicationContext.getBean('capturedByBeanRegistrar').toString() == "${OriginatingImportMetadataSpec.name}:from-spec"
        applicationContext.getBean('capturedByImportAware').toString() == "${OriginatingImportMetadataSpec.name}:from-spec"
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([BaseMetadataCapturingRegistrar, BaseMetadataCapturingBeanRegistrar, BaseMetadataCapturingImportAwareConfiguration])
@interface EnableBaseMetadataCapture {
    String label()
}

class BaseMetadataCapturingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Map<String, Object> attributes = importingClassMetadata.getAnnotationAttributes(EnableBaseMetadataCapture.name)
        RootBeanDefinition definition = new RootBeanDefinition(StringBuilder)
        definition.constructorArgumentValues.addGenericArgumentValue(
                "${importingClassMetadata.className}:${attributes['label']}".toString()
        )
        registry.registerBeanDefinition('baseCapturedByRegistrar', definition)
    }
}

class BaseMetadataCapturingBeanRegistrar implements BeanRegistrar, ImportAware {

    private String captured

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        Map<String, Object> attributes = importMetadata.getAnnotationAttributes(EnableBaseMetadataCapture.name)
        this.captured = "${importMetadata.className}:${attributes['label']}"
    }

    @Override
    void register(BeanRegistry registry, Environment environment) {
        String value = this.captured
        registry.registerBean('baseCapturedByBeanRegistrar', StringBuilder) { BeanRegistry.Spec<StringBuilder> spec ->
            spec.supplier { new StringBuilder(value) }
        }
    }
}

@Configuration
class BaseMetadataCapturingImportAwareConfiguration implements ImportAware {

    private String captured

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        Map<String, Object> attributes = importMetadata.getAnnotationAttributes(EnableBaseMetadataCapture.name)
        this.captured = "${importMetadata.className}:${attributes['label']}"
    }

    @Bean
    StringBuilder baseCapturedByImportAware() {
        new StringBuilder(captured)
    }
}

@EnableBaseMetadataCapture(label = 'from-base')
abstract class BaseOriginatingMetadataBaseSpec extends Specification implements GrailsUnitTest {
}

class BaseOriginatingImportMetadataSpec extends BaseOriginatingMetadataBaseSpec {

    void "import callbacks declared on a base test class receive the base class's metadata"() {
        expect:
        applicationContext.getBean('baseCapturedByRegistrar').toString() == "${BaseOriginatingMetadataBaseSpec.name}:from-base"
        applicationContext.getBean('baseCapturedByBeanRegistrar').toString() == "${BaseOriginatingMetadataBaseSpec.name}:from-base"
        applicationContext.getBean('baseCapturedByImportAware').toString() == "${BaseOriginatingMetadataBaseSpec.name}:from-base"
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([])
@interface UseImportedConfig {
    @AliasFor(annotation = Import, attribute = 'value')
    Class<?>[] value()
}

@UseImportedConfig([SelectedConfiguration])
class AliasForComposedImportSpec extends Specification implements GrailsUnitTest {

    void "a composed annotation using @AliasFor(annotation = Import, attribute = 'value') imports its target"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
    }
}

class SelectorMessageSource extends StaticMessageSource {
}

@Configuration
class TransitivelyImportedMessageSourceConfiguration {

    @Bean
    SelectorMessageSource messageSource() {
        new SelectorMessageSource()
    }
}

@Configuration
@Import(TransitivelyImportedMessageSourceConfiguration)
class SelectedWrapperConfiguration {
}

class MessageSourceSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [SelectedWrapperConfiguration.name] as String[]
    }
}

@Import(MessageSourceSelector)
class ImportSelectorStandInOverrideSpec extends Specification implements GrailsUnitTest {

    void "a bean from a transitively imported configuration selected by an ImportSelector replaces a stand-in"() {
        expect:
        applicationContext.getBean('messageSource') instanceof SelectorMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'grailsApplication')
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'proxyHandler')
    }
}

class RegistrarMessageSource extends StaticMessageSource {
}

class StandInOverridingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('messageSource', new RootBeanDefinition(RegistrarMessageSource))
        registry.registerBeanDefinition('grailsLinkGenerator', new RootBeanDefinition(StringBuilder))
    }
}

@Import(StandInOverridingRegistrar)
class ImportRegistrarStandInOverrideSpec extends Specification implements GrailsUnitTest {

    void "RootBeanDefinitions from an imported ImportBeanDefinitionRegistrar replace stand-ins and are marked test-declared"() {
        expect:
        applicationContext.getBean('messageSource') instanceof RegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'grailsLinkGenerator')
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'proxyHandler')
    }
}

class BeanRegistrarMessageSource extends StaticMessageSource {
}

class StandInOverridingBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment environment) {
        registry.registerBean('messageSource', BeanRegistrarMessageSource)
    }
}

@Import(StandInOverridingBeanRegistrar)
class ImportBeanRegistrarStandInOverrideSpec extends Specification implements GrailsUnitTest {

    void "beans from an imported BeanRegistrar replace stand-ins and are marked test-declared"() {
        expect:
        applicationContext.getBean('messageSource') instanceof BeanRegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class DeferredMessageSource extends StaticMessageSource {
}

@Configuration
class DeferredSelectedConfiguration {

    @Bean
    DeferredMessageSource messageSource() {
        new DeferredMessageSource()
    }

    @Bean
    StringBuilder deferredShared() {
        new StringBuilder('deferred-imported')
    }
}

class DeferredConfigurationSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeferredSelectedConfiguration.name] as String[]
    }
}

@Import(DeferredConfigurationSelector)
class DeferredImportSelectorBehaviorSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class OrdinaryNestedConfiguration {

        @Bean
        StringBuilder deferredShared() {
            new StringBuilder('nested')
        }
    }

    void "a DeferredImportSelector runs last after ordinary configurations and auto-configurations, and its beans replace harness stand-ins"() {
        expect:
        applicationContext.getBean('deferredShared').toString() == 'deferred-imported'
        applicationContext.getBean('messageSource') instanceof DeferredMessageSource
    }
}

@Configuration
class UnorderedImportedOverrideCandidate {

    @Bean
    StringBuilder orderedShared() {
        new StringBuilder('imported')
    }
}

@Import(UnorderedImportedOverrideCandidate)
class OrderedNestedConfigurationPrecedenceSpec extends Specification implements GrailsUnitTest {

    @Order(1)
    @Configuration
    static class OrderedNestedConfiguration {

        @Bean
        StringBuilder orderedShared() {
            new StringBuilder('ordered-nested')
        }
    }

    void "an @Order-annotated nested @Configuration still wins over an imported configuration"() {
        expect:
        applicationContext.getBean('orderedShared').toString() == 'ordered-nested'
    }
}

@Order(-1)
@Configuration
class OrderedFlagNestedConfiguration {

    @Bean
    String orderedFlag() {
        'present'
    }
}

@Configuration
class ObservingNestedConfiguration {

    @Bean
    @ConditionalOnBean(name = 'orderedFlag')
    String observedFlag() {
        'observed'
    }
}

@Import(SelectedConfiguration)
class NestedConfigurationOrderPreservationSpec extends Specification implements GrailsUnitTest {

    @Override
    Set<Class<?>> getConfigurationClasses() {
        new LinkedHashSet<Class<?>>([ObservingNestedConfiguration, OrderedFlagNestedConfiguration])
    }

    void "nested configuration classes preserve @Order sorting when the spec also has @Import"() {
        expect:
        applicationContext.getBean('observedFlag') == 'observed'
    }
}

interface SpecCollaborator {
}

@Configuration
class CollaboratorObservingConfiguration {

    @Bean
    @ConditionalOnBean(SpecCollaborator)
    String usesCollaborator(SpecCollaborator collaborator) {
        collaborator.class.name
    }

    @Bean
    @ConditionalOnMissingBean(SpecCollaborator)
    String importedFallback() {
        'imported-fallback'
    }
}

@Import(CollaboratorObservingConfiguration)
class TestClassRemovedBeforeConditionsSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    @Configuration
    static class NestedCollaboratorCheckConfiguration {

        @Bean
        @ConditionalOnBean(SpecCollaborator)
        String nestedUsesCollaborator(SpecCollaborator collaborator) {
            collaborator.class.name
        }

        @Bean
        @ConditionalOnMissingBean(SpecCollaborator)
        String nestedFallback() {
            'nested-fallback'
        }
    }

    void "the test class itself is not exposed to @ConditionalOnBean or @ConditionalOnMissingBean in imported or nested configurations"() {
        expect:
        !applicationContext.containsBean('usesCollaborator')
        !applicationContext.containsBean('nestedUsesCollaborator')
        applicationContext.getBean('importedFallback') == 'imported-fallback'
        applicationContext.getBean('nestedFallback') == 'nested-fallback'
    }
}

@Import(CodecsConfiguration)
class DuplicateFrameworkAutoConfigurationImportSpec extends Specification implements GrailsUnitTest {

    void "explicitly importing a framework auto-configuration does not create a duplicate configuration bean"() {
        expect:
        applicationContext.getBeansOfType(CodecsConfiguration).size() == 1
        applicationContext.getBean(CodecsConfiguration) != null
    }
}

@Component('namedImportedSpec')
@Import(SelectedConfiguration)
class NamedStereotypeSpecRemovedSpec extends Specification implements GrailsUnitTest {

    void "a test class with an explicit stereotype bean name is still removed from the registry"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.beanFactory.containsBeanDefinition('namedImportedSpec')
        !applicationContext.beanFactory.containsBeanDefinition(NamedStereotypeSpecRemovedSpec.name)
    }
}

class OrderInspectingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Map<String, Object> attrs = importingClassMetadata.getAnnotationAttributes(Order.name)
        String recorded = importingClassMetadata.hasAnnotation(Order.name) ? "present:${attrs?.get('value')}" : 'absent'
        RootBeanDefinition definition = new RootBeanDefinition(StringBuilder)
        definition.constructorArgumentValues.addGenericArgumentValue(recorded)
        registry.registerBeanDefinition('recordedOrderMetadata', definition)
    }
}

@Import(OrderInspectingRegistrar)
class UnorderedSpecOrderMetadataSpec extends Specification implements GrailsUnitTest {

    void "an unordered spec exposes no fabricated @Order attribute to import callbacks"() {
        expect:
        applicationContext.getBean('recordedOrderMetadata').toString() == 'absent'
    }
}

@Order(42)
@Import([OrderInspectingRegistrar, UnorderedImportedOverrideCandidate])
class ExplicitOrderSpecOrderMetadataSpec extends Specification implements GrailsUnitTest {

    @Order(1)
    @Configuration
    static class OrderedNestedConfiguration {

        @Bean
        StringBuilder orderedShared() {
            new StringBuilder('ordered-nested')
        }
    }

    void "a spec with an explicit @Order exposes its real order value to import callbacks and still yields to ordered nested configs"() {
        expect:
        applicationContext.getBean('recordedOrderMetadata').toString() == 'present:42'
        applicationContext.getBean('orderedShared').toString() == 'ordered-nested'
    }
}

@Configuration
class CompetingNestedImportConfiguration {

    @Bean
    StringBuilder sharedWithAwareNested() {
        new StringBuilder('from-other-import')
    }
}

@Import([NestedConfigAlsoImportedSpec.AwareNestedConfiguration, CompetingNestedImportConfiguration])
class NestedConfigAlsoImportedSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class AwareNestedConfiguration implements ImportAware {

        private String importerName

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.importerName = importMetadata.className
        }

        @Bean
        StringBuilder awareNestedImporter() {
            new StringBuilder(importerName ?: 'none')
        }

        @Bean
        StringBuilder sharedWithAwareNested() {
            new StringBuilder('from-nested')
        }
    }

    void "a nested @Configuration that is also imported keeps ImportAware metadata, nested precedence and a single configuration bean"() {
        expect:
        applicationContext.getBeansOfType(AwareNestedConfiguration).size() == 1
        applicationContext.getBean('awareNestedImporter').toString() == NestedConfigAlsoImportedSpec.name
        applicationContext.getBean('sharedWithAwareNested').toString() == 'from-nested'
    }
}

@Component('messageSource')
class ScannedMessageSource extends StaticMessageSource {
}

@Import(SelectedConfiguration)
class NestedComponentWithImportSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class ComponentsConfiguration {

        @Component('messageSource')
        static class NestedMessageSource extends StaticMessageSource {
        }
    }

    void "a component class nested in a configuration class replaces a harness stand-in when the spec has @Import"() {
        expect:
        applicationContext.getBean('messageSource') instanceof NestedComponentWithImportSpec.ComponentsConfiguration.NestedMessageSource
    }
}

@Import(SelectedConfiguration)
class NestedComponentScanWithImportSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @ComponentScan(
            basePackageClasses = ScannedMessageSource,
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ScannedMessageSource)
    )
    static class ScanningNestedConfiguration {
    }

    void "a @ComponentScan on a nested configuration replaces a harness stand-in without being marked as an @Import bean"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ScannedMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Configuration
@ComponentScan(
        basePackageClasses = ScannedMessageSource,
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ScannedMessageSource)
)
class ImportedScanningConfiguration {
}

@Import(ImportedScanningConfiguration)
class ImportedComponentScanStandInOverrideSpec extends Specification implements GrailsUnitTest {

    void "a @ComponentScan on an imported configuration replaces a harness stand-in, matching Spring Boot"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ScannedMessageSource
    }
}

@Import(ScannedMessageSource)
class ImportedComponentClassStandInOverrideSpec extends Specification implements GrailsUnitTest {

    void "a plain @Component class imported directly on the test replaces a harness stand-in, matching Spring Boot"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ScannedMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Profile('inactive-profile-for-import-spec')
@Configuration
class InactiveProfileImportedConfiguration {

    @Bean
    StringBuilder inactiveProfileBean() {
        new StringBuilder('inactive')
    }
}

@Import(InactiveProfileImportedConfiguration)
class InactiveImportedConfigurationSpec extends Specification implements GrailsUnitTest {

    void "an inactive imported configuration is skipped without affecting framework auto-configurations"() {
        expect:
        !applicationContext.containsBean('inactiveProfileBean')
        applicationContext.containsBean('codecLookup')
    }
}

class RolePrecedenceRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition appDef = new RootBeanDefinition(StringBuilder)
        appDef.constructorArgumentValues.addGenericArgumentValue('from-app-registrar')
        appDef.role = BeanDefinition.ROLE_APPLICATION
        registry.registerBeanDefinition('appRoleBean', appDef)

        RootBeanDefinition supportDef = new RootBeanDefinition(StringBuilder)
        supportDef.constructorArgumentValues.addGenericArgumentValue('from-support-registrar')
        supportDef.role = BeanDefinition.ROLE_SUPPORT
        registry.registerBeanDefinition('supportRoleBean', supportDef)
    }
}

class RolePrecedenceBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment environment) {
        registry.registerBean('appRoleBeanRegistrarBean', StringBuilder) { BeanRegistry.Spec<StringBuilder> spec ->
            spec.supplier { new StringBuilder('from-app-bean-registrar') }
        }
        registry.registerBean('infraRoleBeanRegistrarBean', StringBuilder) { BeanRegistry.Spec<StringBuilder> spec ->
            spec.infrastructure()
            spec.supplier { new StringBuilder('from-infra-bean-registrar') }
        }
    }
}

@Import([RolePrecedenceRegistrar, RolePrecedenceBeanRegistrar])
class RegistrarRolePrecedenceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class OverrideAttemptConfiguration {

        @Bean
        StringBuilder appRoleBean() {
            new StringBuilder('from-nested-bean')
        }

        @Bean
        StringBuilder supportRoleBean() {
            new StringBuilder('from-nested-bean')
        }

        @Bean
        StringBuilder appRoleBeanRegistrarBean() {
            new StringBuilder('from-nested-bean')
        }

        @Bean
        StringBuilder infraRoleBeanRegistrarBean() {
            new StringBuilder('from-nested-bean')
        }
    }

    void "a ROLE_APPLICATION registrar definition keeps Spring override rules over @Bean while ROLE_SUPPORT and ROLE_INFRASTRUCTURE can be replaced"() {
        expect:
        applicationContext.getBean('appRoleBean').toString() == 'from-app-registrar'
        applicationContext.getBean('supportRoleBean').toString() == 'from-nested-bean'
        applicationContext.getBean('appRoleBeanRegistrarBean').toString() == 'from-app-bean-registrar'
        applicationContext.getBean('infraRoleBeanRegistrarBean').toString() == 'from-nested-bean'
    }
}

class LaterRoundRegistrarMessageSource extends StaticMessageSource {
}

@Configuration
class LaterRoundRegistrarConfiguration {

    @Bean
    StringBuilder laterRoundGreeting() {
        new StringBuilder('from-later-round')
    }

    @Bean
    LaterRoundRegistrarMessageSource messageSource() {
        new LaterRoundRegistrarMessageSource()
    }
}

class LaterRoundConfigurationRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('laterRoundConfig', new RootBeanDefinition(LaterRoundRegistrarConfiguration))
    }
}

@Import(LaterRoundConfigurationRegistrar)
class RegistrarRegisteredConfigurationLaterRoundSpec extends Specification implements GrailsUnitTest {

    void "a @Configuration registered dynamically by an imported registrar loads in a later round and replaces a harness stand-in"() {
        expect:
        applicationContext.getBean('laterRoundGreeting').toString() == 'from-later-round'
        applicationContext.getBean('messageSource') instanceof LaterRoundRegistrarMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Import(LaterRoundConfigurationRegistrar)
class RegistrarRegisteredConfigurationWithBeanRegistrarOverrideSpec extends Specification implements GrailsUnitTest {

    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            registry.registerBean('messageSource', LaterRoundRegistrarMessageSource)
        } as BeanRegistrar
    }

    void "beanRegistrar() replaces a harness stand-in alongside a dynamically registered configuration"() {
        expect:
        applicationContext.getBean('laterRoundGreeting').toString() == 'from-later-round'
        applicationContext.getBean('messageSource') instanceof LaterRoundRegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Configuration
class DelayedBatchNamedConfig {

    @Bean
    StringBuilder delayedBatchNamed() {
        new StringBuilder('from-delayed')
    }
}

class DelayedBatchNamedSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DelayedBatchNamedConfig.name] as String[]
    }
}

class NoopSharedBatchRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    }
}

@Configuration
class LaterOrdinaryBatchConfig {

    @Bean
    StringBuffer delayedBatchNamed() {
        new StringBuffer('from-later-ordinary')
    }
}

@ConditionalOnMissingBean(name = 'absentForBatchDeferred')
@Import(NoopSharedBatchRegistrar)
trait ConditionalSharedBatchRegistrarTrait {
}

@Import(DelayedBatchNamedSelector)
abstract class BaseWithDeferredSelectorSpec extends Specification implements GrailsUnitTest {
}

@Import([NoopSharedBatchRegistrar, LaterOrdinaryBatchConfig])
class BaseDeferredSelectorWithConditionalTraitOverlapSpec extends BaseWithDeferredSelectorSpec
        implements ConditionalSharedBatchRegistrarTrait {

    @Configuration
    static class Consumer {

        @Bean
        String checkDelayedWins(StringBuilder delayedBatchNamed) {
            delayedBatchNamed.toString()
        }
    }

    void "a base spec's DeferredImportSelector runs after a subclass's ordinary imports across a conditional trait overlap"() {
        expect:
        applicationContext.getBean('checkDelayedWins') == 'from-delayed'
    }
}

@Configuration
class CrossBatchOrder1Config {

    @Bean
    StringBuilder crossBatchGroupedWinner() {
        new StringBuilder('spec-order-1')
    }
}

@Configuration
class CrossBatchOrder2Config {

    @Bean
    StringBuilder crossBatchGroupedWinner() {
        new StringBuilder('base-order-2')
    }

    @Bean
    StringBuilder crossBatchBaseOnly() {
        new StringBuilder('should-be-filtered')
    }
}

class SharedCrossBatchGroup implements DeferredImportSelector.Group {

    private final List<DeferredImportSelector.Group.Entry> entries = []

    @Override
    void process(AnnotationMetadata metadata, DeferredImportSelector selector) {
        if (entries.isEmpty()) {
            for (String name : selector.selectImports(metadata)) {
                entries.add(new DeferredImportSelector.Group.Entry(metadata, name))
            }
        }
    }

    @Override
    Iterable<DeferredImportSelector.Group.Entry> selectImports() {
        entries
    }
}

@Order(2)
class BaseOrder2GroupedDeferred implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [CrossBatchOrder2Config.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        SharedCrossBatchGroup
    }
}

@Order(1)
class SpecOrder1GroupedDeferred implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [CrossBatchOrder1Config.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        SharedCrossBatchGroup
    }
}

@Import(BaseOrder2GroupedDeferred)
abstract class BaseWithGroupedDeferredSpec extends Specification implements GrailsUnitTest {
}

@Import([NoopSharedBatchRegistrar, SpecOrder1GroupedDeferred])
class BaseGroupedDeferredSelectorSharesGroupWithSpecSpec extends BaseWithGroupedDeferredSpec
        implements ConditionalSharedBatchRegistrarTrait {

    void "ordered DeferredImportSelectors across base and subclass participate in one shared Group cycle"() {
        expect:
        applicationContext.getBean('crossBatchGroupedWinner').toString() == 'spec-order-1'
        !applicationContext.containsBean('crossBatchBaseOnly')
    }
}

class DeferredRegistrarMessageSource extends StaticMessageSource {
}

class DeferredSelectedMessageSourceRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('messageSource', new RootBeanDefinition(DeferredRegistrarMessageSource))
    }
}

class DeferredRegistrarSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeferredSelectedMessageSourceRegistrar.name] as String[]
    }
}

@Import(DeferredRegistrarSelector)
class DeferredImportSelectorRegistrarStandInSpec extends Specification implements GrailsUnitTest {

    void "a DeferredImportSelector returning an ImportBeanDefinitionRegistrar runs on the importing configuration and replaces a harness stand-in"() {
        expect:
        applicationContext.getBean('messageSource') instanceof DeferredRegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

interface SharedDefaultBeanInterface {

    @Bean
    default String sharedInterfaceBean() {
        'from-shared-interface'
    }
}

interface AbstractBeanMethodInterface {

    @Bean
    String abstractInterfaceBean()
}

interface StaticBeanMethodInterface {

    @Bean
    static String staticInterfaceBean() {
        'from-static-interface'
    }
}

interface InheritedStaticBeanMethodInterface extends StaticBeanMethodInterface {
}

trait BeanMethodTrait {

    @Bean
    String traitDeclaredBean() {
        'from-trait'
    }
}

@Configuration
class ImportedConfigImplementingSharedInterface implements SharedDefaultBeanInterface {
}

@Import(ImportedConfigImplementingSharedInterface)
class ImportedConfigImplementingDefaultBeanInterfaceSpec extends Specification implements GrailsUnitTest {

    void "an imported configuration implementing an interface with a default @Bean method registers its bean"() {
        expect:
        applicationContext.getBean('sharedInterfaceBean') == 'from-shared-interface'
    }
}

@Import(SelectedConfiguration)
class ImportingTestWithInstanceBeanMethod implements GrailsUnitTest {

    @Bean
    String localValue() {
        'local'
    }
}

@Import(SelectedConfiguration)
class ImportingTestWithStaticBeanMethod implements GrailsUnitTest {

    @Bean
    static String staticLocalValue() {
        'static-local'
    }
}

@Import(SelectedConfiguration)
abstract class ImportingBaseTestWithBeanMethod implements GrailsUnitTest {

    @Bean
    String baseLocalValue() {
        'base-local'
    }
}

class ImportingSubclassInheritingBeanMethod extends ImportingBaseTestWithBeanMethod {
}

@Import(SelectedConfiguration)
class ImportingTestWithDefaultBeanInterface implements GrailsUnitTest, SharedDefaultBeanInterface {
}

@Import(SelectedConfiguration)
class ImportingTestWithAbstractBeanInterface implements GrailsUnitTest, AbstractBeanMethodInterface {

    @Override
    String abstractInterfaceBean() {
        'overridden-without-annotation'
    }
}

@Import(SelectedConfiguration)
class ImportingTestWithStaticBeanInterface implements GrailsUnitTest, StaticBeanMethodInterface {
}

@Import(SelectedConfiguration)
class ImportingTestWithInheritedStaticBeanInterface implements GrailsUnitTest, InheritedStaticBeanMethodInterface {
}

@Import(SelectedConfiguration)
class ImportingTestWithBeanTrait implements GrailsUnitTest, BeanMethodTrait {
}

class ImportingTestWithBeanMethodRefusedSpec extends Specification {

    void "an importing test declaring a @Bean method (#description) is refused at startup"() {
        given:
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: invalidTestClass,
                configurationClasses: [] as Set<Class<?>>
        )

        when:
        builder.build()

        then:
        IllegalStateException e = thrown()
        e.message.contains('@Bean')
        e.message.contains('nested configuration class or the beans block')

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()

        where:
        description                                 | invalidTestClass
        'instance method on the test'               | ImportingTestWithInstanceBeanMethod
        'static method on the test'                 | ImportingTestWithStaticBeanMethod
        'inherited method on a base test'           | ImportingSubclassInheritingBeanMethod
        'default method on an interface'            | ImportingTestWithDefaultBeanInterface
        'overridden abstract method on an interface'| ImportingTestWithAbstractBeanInterface
        'static method on an interface'             | ImportingTestWithStaticBeanInterface
        'static method on a super-interface'        | ImportingTestWithInheritedStaticBeanInterface
        'method on an implemented trait'            | ImportingTestWithBeanTrait
    }
}

@Configuration
@ComponentScan(
        basePackageClasses = GrailsApplicationBuilder,
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.REGEX,
                pattern = 'org\\.grails\\.testing\\.(?!GrailsApplicationBuilder).*'
        )
)
class ScanningGrailsApplicationBuilderPackageConfiguration {
}

class TestImportsNotDiscoveredByComponentScanSpec extends Specification {

    void "component scanning org.grails.testing outside the harness does not pick up TestImports or BeforeTestImports"() {
        given:
        AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(ScanningGrailsApplicationBuilderPackageConfiguration)

        expect:
        context.active
        !context.containsBeanDefinition(GrailsApplicationBuilder.TestImports.name)
        !context.containsBeanDefinition(GrailsApplicationBuilder.BeforeTestImports.name)
        context.getBeanNamesForType(GrailsApplicationBuilder.TestImports).length == 0
        context.getBeanNamesForType(GrailsApplicationBuilder.BeforeTestImports).length == 0

        cleanup:
        context.close()
    }
}

class NonImportingSpecWithBeanMethodAllowedSpec extends Specification implements GrailsUnitTest {

    @Bean
    String ignoredLocalBean() {
        'local'
    }

    void "a test without @Import is not refused for having a @Bean method"() {
        expect:
        !applicationContext.containsBean('ignoredLocalBean')
    }
}

class InMemoryImportingTestRefusedSpec extends Specification {

    void "an in-memory GroovyClassLoader test class with @Import is refused with a clear IllegalStateException"() {
        given:
        GroovyClassLoader childLoader = new GroovyClassLoader(SelectedConfiguration.classLoader)
        Class<?> specClass = childLoader.parseClass('''
            package org.grails.testing.inmemory
            import org.grails.testing.GrailsUnitTest
            import org.grails.testing.SelectedConfiguration
            import org.springframework.context.annotation.Import
            import spock.lang.Specification

            @Import(SelectedConfiguration)
            class InMemoryImportingSpec extends Specification implements GrailsUnitTest {
            }
        ''')
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: specClass,
                configurationClasses: [] as Set<Class<?>>
        )

        when:
        builder.build()

        then:
        IllegalStateException e = thrown()
        e.message.contains('@Import')
        e.message.contains('.class')
        e.message.contains(specClass.name)

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
        childLoader.close()
    }

    void "an in-memory GroovyClassLoader test class without @Import still builds normally"() {
        given:
        GroovyClassLoader childLoader = new GroovyClassLoader(SelectedConfiguration.classLoader)
        Class<?> specClass = childLoader.parseClass('''
            package org.grails.testing.inmemory
            import org.grails.testing.GrailsUnitTest
            import spock.lang.Specification

            class InMemoryPlainSpec extends Specification implements GrailsUnitTest {
            }
        ''')
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: specClass,
                configurationClasses: [] as Set<Class<?>>
        )

        when:
        builder.build()

        then:
        builder.grailsApplication != null

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
        childLoader.close()
    }

    void "a compiled test class implementing an in-memory @Import interface without a .class resource is refused"() {
        given:
        GroovyClassLoader childLoader = new GroovyClassLoader(SelectedConfiguration.classLoader)
        Class<?> inMemoryInterface = childLoader.parseClass('''
            package org.grails.testing.inmemory
            import org.grails.testing.SelectedConfiguration
            import org.springframework.context.annotation.Import

            @Import(SelectedConfiguration)
            interface InMemoryImportingInterface {
            }
        ''')
        Path classesDir = Files.createTempDirectory('compiled-spec-inmemory-iface')
        CompilerConfiguration compilerConfig = new CompilerConfiguration()
        compilerConfig.targetDirectory = classesDir.toFile()
        CompilationUnit unit = new CompilationUnit(compilerConfig, null, childLoader)
        unit.addSource('CompiledSpecWithInMemoryInterface.groovy', '''
            package org.grails.testing.inmemory
            import org.grails.testing.GrailsUnitTest
            import spock.lang.Specification

            class CompiledSpecWithInMemoryInterface extends Specification
                    implements GrailsUnitTest, InMemoryImportingInterface {
            }
        ''')
        unit.compile()
        URLClassLoader runtimeLoader = new URLClassLoader([classesDir.toUri().toURL()] as URL[], childLoader)
        Class<?> compiledSpec = runtimeLoader.loadClass('org.grails.testing.inmemory.CompiledSpecWithInMemoryInterface')
        ClassLoader previousTccl = Thread.currentThread().contextClassLoader
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: compiledSpec,
                configurationClasses: [] as Set<Class<?>>
        )

        when: 'the compiled spec itself has a .class resource on the context class loader, while its interface does not'
        Thread.currentThread().contextClassLoader = runtimeLoader
        assert runtimeLoader.getResource(compiledSpec.name.replace('.', '/') + '.class') != null
        builder.build()

        then:
        IllegalStateException e = thrown()
        e.message.contains('@Import')
        e.message.contains('.class')
        e.message.contains(inMemoryInterface.name)

        cleanup:
        Thread.currentThread().contextClassLoader = previousTccl
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
        runtimeLoader.close()
        childLoader.close()
        classesDir.toFile().deleteDir()
    }
}

@Component
@Import(SelectedConfiguration)
class ComponentAnnotatedImportingSpecLoadsNestedConfigurationSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class MemberNestedConfiguration {

        @Bean
        String fromMemberNestedConfiguration() {
            'discovered-by-spring'
        }
    }

    @Override
    Set<Class<?>> getConfigurationClasses() {
        [] as Set<Class<?>>
    }

    void "annotating an importing spec with @Component lets Spring discover its nested @Configuration even when getConfigurationClasses() is empty"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBean('fromMemberNestedConfiguration') == 'discovered-by-spring'
    }
}

class InheritedRegistrarMarker {
}

class InheritedCountingRegistrar implements ImportBeanDefinitionRegistrar {

    private static int runs

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition definition = new RootBeanDefinition(InheritedRegistrarMarker)
        definition.setAttribute('declaringClass', metadata.className)
        registry.registerBeanDefinition("inheritedRegistrarMarker${++runs}".toString(), definition)
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Import(InheritedCountingRegistrar)
@interface EnableInheritedCountingRegistrar {

    String label() default 'default'
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Import([])
@interface EnableInheritedAliasedImport {

    @AliasFor(annotation = Import, attribute = 'value')
    Class<?>[] value()
}

@EnableInheritedCountingRegistrar(label = 'from-base')
abstract class BaseWithInheritedRegistrarSpec extends Specification implements GrailsUnitTest {
}

@EnableInheritedCountingRegistrar(label = 'from-base')
abstract class ControlInheritedBaseConfiguration {
}

@Import(SelectedConfiguration)
class ControlInheritedChildConfiguration extends ControlInheritedBaseConfiguration {
}

@Import(SelectedConfiguration)
class InheritedRegistrarRunsOnceSpec extends BaseWithInheritedRegistrarSpec {

    void "a single @Inherited import annotation on a base spec runs its registrar once, matching Spring"() {
        given:
        AnnotationConfigApplicationContext control = new AnnotationConfigApplicationContext(ControlInheritedChildConfiguration)

        expect:
        applicationContext.getBeanNamesForType(InheritedRegistrarMarker).length == 1
        applicationContext.getBean(InheritedRegistrarMarker) != null
        control.getBeanNamesForType(InheritedRegistrarMarker).length == 1
        applicationContext.getBean('selectedGreeting').toString() == 'selected'

        cleanup:
        control.close()
    }
}

class InheritedRegistrarWithoutChildImportSpec extends BaseWithInheritedRegistrarSpec {

    void "a single @Inherited import annotation on a base spec runs its registrar once when the child spec declares no @Import"() {
        expect:
        applicationContext.getBeanNamesForType(InheritedRegistrarMarker).length == 1
        applicationContext.getBean(InheritedRegistrarMarker) != null
    }
}

@EnableInheritedCountingRegistrar(label = 'from-child')
class ExplicitInheritedRegistrarOnBothClassesSpec extends BaseWithInheritedRegistrarSpec {

    void "explicit @Inherited import declarations on both base and child specs each run their registrar independently"() {
        expect:
        applicationContext.getBeanNamesForType(InheritedRegistrarMarker).length == 2
    }
}

@EnableInheritedAliasedImport(InheritedCountingRegistrar)
abstract class BaseWithInheritedAliasedImportSpec extends Specification implements GrailsUnitTest {
}

@Import(SelectedConfiguration)
class InheritedAliasedImportRunsOnceSpec extends BaseWithInheritedAliasedImportSpec {

    void "an @Inherited composed annotation using @AliasFor on a base spec runs its registrar once"() {
        expect:
        applicationContext.getBeanNamesForType(InheritedRegistrarMarker).length == 1
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
    }
}

class SharedNestedCustomMessageSource extends StaticMessageSource {
}

@Configuration
class SharedNestedMessageSourceConfiguration {

    @Bean
    SharedNestedCustomMessageSource messageSource() {
        new SharedNestedCustomMessageSource()
    }
}

@Configuration
class OnlyViaDisabledTestImportConfiguration {

    @Bean
    String onlyViaDisabledTestImport() {
        'only-via-test'
    }
}

@Configuration
@ConditionalOnBean(name = 'absentMarkerForDisabledImport')
@Import([SharedNestedMessageSourceConfiguration, OnlyViaDisabledTestImportConfiguration])
class DisabledSharedImportWrapperConfiguration {
}

class NestedImportingSharedMessageSourceControlSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a static nested @Configuration importing a custom messageSource replaces the harness StaticMessageSource without claiming test-import ownership"() {
        expect:
        applicationContext.getBean('messageSource') instanceof SharedNestedCustomMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@ConditionalOnBean(name = 'absentMarkerForDisabledImport')
@Import([SharedNestedMessageSourceConfiguration, OnlyViaDisabledTestImportConfiguration])
class DisabledSpecImportSharedWithNestedConfigurationSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a configuration imported by both a conditionally skipped spec and a nested class still counts as the test's import while skipped-only imports stay absent"() {
        expect:
        !applicationContext.containsBean('onlyViaDisabledTestImport')
        applicationContext.getBean('messageSource') instanceof SharedNestedCustomMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@ConditionalOnMissingBean(name = 'absentMarkerForDisabledImport')
@Import([SharedNestedMessageSourceConfiguration, OnlyViaDisabledTestImportConfiguration])
class ActiveSpecImportClaimsNestedSharedMessageSourceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "an active conditional spec @Import still claims a shared configuration's messageSource over the harness stand-in"() {
        expect:
        applicationContext.getBean('onlyViaDisabledTestImport') == 'only-via-test'
        applicationContext.getBean('messageSource') instanceof SharedNestedCustomMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Import([DisabledSharedImportWrapperConfiguration, SelectedConfiguration])
class SkippedWrapperImportSharedWithNestedConfigurationSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a configuration imported by both a skipped wrapper and a nested class counts as the test's import while active sibling imports apply"() {
        expect:
        !applicationContext.containsBean('onlyViaDisabledTestImport')
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource') instanceof SharedNestedCustomMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class ComposedDefaultMessageSource extends StaticMessageSource {
}

@Configuration
class ComposedDefaultImportConfiguration {

    @Bean
    ComposedDefaultMessageSource messageSource() {
        new ComposedDefaultMessageSource()
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(ComposedDefaultImportConfiguration)
@interface EnableComposedWithNonEmptyDefaultImport {

    @AliasFor(annotation = Import, attribute = 'value')
    Class<?>[] value()
}

@EnableComposedWithNonEmptyDefaultImport(SelectedConfiguration)
class ComposedAliasForWithNonEmptyDefaultImportSpec extends Specification implements GrailsUnitTest {

    void "a composed @AliasFor annotation with a non-empty default @Import marks both the default and overridden configurations as test-declared"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource') instanceof ComposedDefaultMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class MultiLevelIntermediateMessageSource extends StaticMessageSource {
}

@Configuration
class MultiLevelIntermediateImportConfiguration {

    @Bean
    MultiLevelIntermediateMessageSource messageSource() {
        new MultiLevelIntermediateMessageSource()
    }
}

@Configuration
class MultiLevelBaseImportConfiguration {

    @Bean
    String multiLevelBaseBean() {
        'from-level-1'
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(MultiLevelBaseImportConfiguration)
@interface EnableMultiLevelImportLevel1 {

    @AliasFor(annotation = Import, attribute = 'value')
    Class<?>[] value() default []
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@EnableMultiLevelImportLevel1(MultiLevelIntermediateImportConfiguration)
@interface EnableMultiLevelImportLevel2 {

    @AliasFor(annotation = EnableMultiLevelImportLevel1, attribute = 'value')
    Class<?>[] value() default []
}

@EnableMultiLevelImportLevel2(SelectedConfiguration)
class MultiLevelComposedAliasForImportSpec extends Specification implements GrailsUnitTest {

    void "a three-level composed @AliasFor import chain marks base, intermediate, and root imported configurations as test-declared"() {
        expect:
        applicationContext.getBean('multiLevelBaseBean') == 'from-level-1'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'multiLevelBaseBean')
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource') instanceof MultiLevelIntermediateMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class ScopedProxyActiveMessageSource extends StaticMessageSource {
}

@Configuration
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
class ScopedProxyConfigClassImportConfiguration {

    @Bean
    String scopedConfigClassBean() {
        'from-scoped-config-class'
    }
}

@Configuration
class ScopedProxyBeanMethodImportConfiguration {

    @Bean
    @Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
    ScopedProxyActiveMessageSource messageSource() {
        new ScopedProxyActiveMessageSource()
    }
}

@Import([ScopedProxyConfigClassImportConfiguration, ScopedProxyBeanMethodImportConfiguration, DisabledSharedImportWrapperConfiguration])
class ActiveScopedProxyImportSpec extends Specification implements GrailsUnitTest {

    void "scoped-proxy @Configuration and @Bean imports are marked test-declared alongside a skipped wrapper"() {
        expect:
        applicationContext.getBean('scopedConfigClassBean') == 'from-scoped-config-class'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'scopedConfigClassBean')
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, ScopedProxyConfigClassImportConfiguration.name)
        applicationContext.getBean('messageSource') instanceof ScopedProxyActiveMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class DynamicallySelectedMessageSource extends StaticMessageSource {
}

@Configuration
class DynamicallySelectedMessageSourceConfiguration {

    @Bean
    DynamicallySelectedMessageSource messageSource() {
        new DynamicallySelectedMessageSource()
    }
}

class ActiveMessageSourceImportSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DynamicallySelectedMessageSourceConfiguration.name] as String[]
    }
}

@Import([ActiveMessageSourceImportSelector, DisabledSharedImportWrapperConfiguration])
class ActiveImportSelectorFallbackWithSkippedWrapperSpec extends Specification implements GrailsUnitTest {

    void "an active ImportSelector alongside a skipped wrapper still marks its dynamically selected beans as test-declared"() {
        expect:
        applicationContext.getBean('messageSource') instanceof DynamicallySelectedMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Import(SelectedConfiguration)
@EnableInheritedAliasedImport(SharedNestedMessageSourceConfiguration)
class DirectImportPrecedenceOverAliasedImportSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a direct @Import shadowing a composed @AliasFor import does not claim ownership of a shared configuration loaded only through a nested @Configuration"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource') instanceof SharedNestedCustomMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class ProgrammaticAnnotatedFactoryMessageSource extends StaticMessageSource {
}

class ProgrammaticAnnotatedFactoryHost {

    @Bean
    static ProgrammaticAnnotatedFactoryMessageSource messageSource() {
        new ProgrammaticAnnotatedFactoryMessageSource()
    }
}

class AnnotatedFactoryMetadataRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        AnnotationMetadata hostMetadata = AnnotationMetadata.introspect(ProgrammaticAnnotatedFactoryHost)
        MethodMetadata factoryMethod = hostMetadata.getAnnotatedMethods(Bean.name).iterator().next()
        AnnotatedGenericBeanDefinition definition = new AnnotatedGenericBeanDefinition(hostMetadata, factoryMethod)
        definition.setBeanClass(ProgrammaticAnnotatedFactoryHost)
        definition.factoryMethodName = 'messageSource'
        registry.registerBeanDefinition('messageSource', definition)
    }
}

@Import([AnnotatedFactoryMetadataRegistrar, DisabledSharedImportWrapperConfiguration])
class ProgrammaticAnnotatedFactoryRegistrarBeanSpec extends Specification implements GrailsUnitTest {

    void "an active registrar's programmatic AnnotatedGenericBeanDefinition with factoryMethodMetadata keeps test ownership alongside a skipped wrapper"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ProgrammaticAnnotatedFactoryMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class InheritedComposedFromConfigBaseMessageSource extends StaticMessageSource {
}

@Configuration
class InheritedComposedFromConfigBaseConfiguration {

    @Bean
    InheritedComposedFromConfigBaseMessageSource messageSource() {
        new InheritedComposedFromConfigBaseMessageSource()
    }
}

@Import(SelectedConfiguration)
@EnableInheritedAliasedImport(InheritedComposedFromConfigBaseConfiguration)
abstract class BaseConfigWithDirectAndInheritedAliasedImport {
}

@Configuration
class ChildConfigInheritingComposedImport extends BaseConfigWithDirectAndInheritedAliasedImport {
}

@Import([ChildConfigInheritingComposedImport, DisabledSharedImportWrapperConfiguration])
class ImportedConfigInheritingComposedImportSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(InheritedComposedFromConfigBaseConfiguration)
    static class NestedImporter {
    }

    void "an imported @Configuration subclass follows Spring's direct bytecode metadata and does not claim ownership of a shadowed @Inherited base import loaded via a nested @Configuration"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource') instanceof InheritedComposedFromConfigBaseMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class InterfaceImportedMessageSource extends StaticMessageSource {
}

@Configuration
class InterfaceImportedMessageSourceConfiguration {

    @Bean
    InterfaceImportedMessageSource messageSource() {
        new InterfaceImportedMessageSource()
    }
}

@Import(InterfaceImportedMessageSourceConfiguration)
interface SpecImportProvidingInterface {
}

@Import(SelectedConfiguration)
abstract class BaseSpecWithActiveImportForSkippedWrapperSpec extends Specification implements GrailsUnitTest {
}

@Import(DisabledSharedImportWrapperConfiguration)
class BaseSpecAndInterfaceImportsWithSkippedWrapperSpec extends BaseSpecWithActiveImportForSkippedWrapperSpec
        implements SpecImportProvidingInterface {

    void "active imports declared on a base spec and an implemented interface retain test ownership alongside a skipped wrapper"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource') instanceof InterfaceImportedMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import(SelectedConfiguration)
class ScopedTargetClassImportingSpec extends Specification implements GrailsUnitTest {

    void "a TARGET_CLASS scoped-proxy importing spec removes both proxy and target definitions while keeping imported beans usable"() {
        expect:
        applicationContext.active
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBeanNamesForType(ScopedTargetClassImportingSpec).length == 0
        !applicationContext.beanFactory.containsBeanDefinition(ScopedTargetClassImportingSpec.name)
        !applicationContext.beanFactory.containsBeanDefinition(
                ScopedProxyUtils.getTargetBeanName(ScopedTargetClassImportingSpec.name)
        )
    }
}

@Scope(value = 'singleton', proxyMode = ScopedProxyMode.INTERFACES)
@Import([SelectedConfiguration, CollaboratorObservingConfiguration])
class ScopedInterfacesImportingSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    @Configuration
    static class NestedCollaboratorCheckConfiguration {

        @Bean
        @ConditionalOnBean(SpecCollaborator)
        String nestedUsesCollaborator(SpecCollaborator collaborator) {
            collaborator.class.name
        }

        @Bean
        @ConditionalOnMissingBean(SpecCollaborator)
        String nestedFallback() {
            'nested-fallback'
        }
    }

    void "an INTERFACES scoped-proxy importing spec removes both proxy and target definitions before conditions evaluate"() {
        expect:
        applicationContext.active
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.containsBean('usesCollaborator')
        !applicationContext.containsBean('nestedUsesCollaborator')
        applicationContext.getBean('importedFallback') == 'imported-fallback'
        applicationContext.getBean('nestedFallback') == 'nested-fallback'
        applicationContext.getBeanNamesForType(ScopedInterfacesImportingSpec).length == 0
        !applicationContext.beanFactory.containsBeanDefinition(ScopedInterfacesImportingSpec.name)
        !applicationContext.beanFactory.containsBeanDefinition(
                ScopedProxyUtils.getTargetBeanName(ScopedInterfacesImportingSpec.name)
        )
    }
}

@Component('namedScopedImportedSpec')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import(SelectedConfiguration)
class NamedScopedTargetClassImportingSpec extends Specification implements GrailsUnitTest {

    void "a named stereotype scoped-proxy importing spec removes both custom-named proxy and target definitions"() {
        expect:
        applicationContext.active
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBeanNamesForType(NamedScopedTargetClassImportingSpec).length == 0
        !applicationContext.beanFactory.containsBeanDefinition('namedScopedImportedSpec')
        !applicationContext.beanFactory.containsBeanDefinition(
                ScopedProxyUtils.getTargetBeanName('namedScopedImportedSpec')
        )
        !applicationContext.beanFactory.containsBeanDefinition(NamedScopedTargetClassImportingSpec.name)
    }
}

@Scope(value = 'prototype', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import([ScopedProxyConfigClassImportConfiguration, ScopedProxyBeanMethodImportConfiguration])
class ScopedSpecWithScopedProxyImportsSpec extends Specification implements GrailsUnitTest {

    void "removing a scoped-proxy importing spec keeps legitimate imported scoped-proxy configurations and beans intact"() {
        expect:
        applicationContext.active
        applicationContext.getBean('scopedConfigClassBean') == 'from-scoped-config-class'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'scopedConfigClassBean')
        GrailsApplicationBuilder.isDeclaredByTest(
                applicationContext.beanFactory, ScopedProxyConfigClassImportConfiguration.name
        )
        applicationContext.getBean('messageSource') instanceof ScopedProxyActiveMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
        applicationContext.getBeanNamesForType(ScopedSpecWithScopedProxyImportsSpec).length == 0
        !applicationContext.beanFactory.containsBeanDefinition(ScopedSpecWithScopedProxyImportsSpec.name)
        !applicationContext.beanFactory.containsBeanDefinition(
                ScopedProxyUtils.getTargetBeanName(ScopedSpecWithScopedProxyImportsSpec.name)
        )
    }
}

@Configuration(proxyBeanMethods = false)
class CollidingBeanNameImportConfiguration {

    @Bean
    String greeting() {
        'hello'
    }

    @Bean
    String other() {
        'present'
    }
}

@Component('greeting')
@Import(CollidingBeanNameImportConfiguration)
class UnscopedCollidingStereotypeNameImportingSpec extends Specification implements GrailsUnitTest {

    void "an unscoped importing spec whose @Component name matches an imported bean does not displace the imported bean"() {
        expect:
        applicationContext.active
        applicationContext.getBean('other') == 'present'
        applicationContext.getBean('greeting') == 'hello'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'greeting')
        applicationContext.getBeanNamesForType(UnscopedCollidingStereotypeNameImportingSpec).length == 0
        applicationContext.getBeansOfType(BeanNameGenerator).isEmpty()
    }
}

@Component('greeting')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import(CollidingBeanNameImportConfiguration)
class ScopedTargetClassCollidingStereotypeNameImportingSpec extends Specification implements GrailsUnitTest {

    void "a TARGET_CLASS scoped-proxy importing spec whose @Component name matches an imported bean keeps both imported beans"() {
        expect:
        applicationContext.active
        applicationContext.getBean('other') == 'present'
        applicationContext.getBean('greeting') == 'hello'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'greeting')
        applicationContext.getBeanNamesForType(ScopedTargetClassCollidingStereotypeNameImportingSpec).length == 0
        !applicationContext.beanFactory.containsBeanDefinition(ScopedProxyUtils.getTargetBeanName('greeting'))
        applicationContext.getBeansOfType(BeanNameGenerator).isEmpty()
    }
}

@Component('greeting')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.INTERFACES)
@Import(CollidingBeanNameImportConfiguration)
class ScopedInterfacesCollidingStereotypeNameImportingSpec extends Specification implements GrailsUnitTest {

    void "an INTERFACES scoped-proxy importing spec whose @Component name matches an imported bean keeps both imported beans"() {
        expect:
        applicationContext.active
        applicationContext.getBean('other') == 'present'
        applicationContext.getBean('greeting') == 'hello'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'greeting')
        applicationContext.getBeanNamesForType(ScopedInterfacesCollidingStereotypeNameImportingSpec).length == 0
        !applicationContext.beanFactory.containsBeanDefinition(ScopedProxyUtils.getTargetBeanName('greeting'))
        applicationContext.getBeansOfType(BeanNameGenerator).isEmpty()
    }
}

@Component('messageSource')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import(ScopedProxyBeanMethodImportConfiguration)
class ScopedCollidingWithImportedScopedProxyBeanSpec extends Specification implements GrailsUnitTest {

    void "a scoped-proxy importing spec whose @Component name matches an imported scoped-proxy @Bean keeps the imported scoped proxy intact"() {
        expect:
        applicationContext.active
        applicationContext.getBean('messageSource') instanceof ScopedProxyActiveMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
        applicationContext.getBeanNamesForType(ScopedCollidingWithImportedScopedProxyBeanSpec).length == 0
        applicationContext.getBeansOfType(BeanNameGenerator).isEmpty()
    }
}

@Configuration(proxyBeanMethods = false)
class BeanNameGeneratorObservingImportConfiguration {

    @Bean
    @ConditionalOnBean(BeanNameGenerator)
    String sawBeanNameGenerator() {
        'unexpected'
    }

    @Bean
    @ConditionalOnMissingBean(BeanNameGenerator)
    String beanNameGeneratorFallback() {
        'fallback'
    }
}

@Component('greeting')
@Import([CollidingBeanNameImportConfiguration, BeanNameGeneratorObservingImportConfiguration])
class BeanNameGeneratorNotExposedToImportedConditionsSpec extends Specification implements GrailsUnitTest {

    void "temporary test registration does not expose a BeanNameGenerator to imported conditions"() {
        expect:
        applicationContext.active
        applicationContext.getBean('greeting') == 'hello'
        applicationContext.getBean('other') == 'present'
        !applicationContext.containsBean('sawBeanNameGenerator')
        applicationContext.getBean('beanNameGeneratorFallback') == 'fallback'
        applicationContext.getBeansOfType(BeanNameGenerator).isEmpty()
    }
}

class DistinctiveCustomBeanNameGenerator extends FullyQualifiedAnnotationBeanNameGenerator {

    @Override
    String generateBeanName(BeanDefinition definition, BeanDefinitionRegistry registry) {
        'customPrefix.' + super.generateBeanName(definition, registry)
    }
}

class DistinctiveCustomConfigurationBeanNameGenerator extends DistinctiveCustomBeanNameGenerator
        implements ConfigurationBeanNameGenerator {

    @Override
    String deriveBeanName(MethodMetadata beanMethod, String beanName) {
        beanName ?: beanMethod.methodName
    }
}

@Configuration(proxyBeanMethods = false)
class CustomBeanNameGeneratorObservingImportConfiguration {

    @Bean
    @ConditionalOnBean(DistinctiveCustomBeanNameGenerator)
    String sawDistinctiveGenerator() {
        'matched'
    }
}

@Configuration(proxyBeanMethods = false)
class CustomConfigurationBeanNameGeneratorObservingImportConfiguration {

    @Bean
    @ConditionalOnBean(DistinctiveCustomConfigurationBeanNameGenerator)
    String sawDistinctiveConfigurationGenerator() {
        'matched'
    }

    @Bean
    @ConditionalOnMissingBean(DistinctiveCustomConfigurationBeanNameGenerator)
    String missingDistinctiveConfigurationGenerator() {
        'unexpected'
    }
}

@Component('greeting')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import([CollidingBeanNameImportConfiguration, CustomBeanNameGeneratorObservingImportConfiguration])
class CustomBeanNameGeneratorCollidingSpec extends Specification implements GrailsUnitTest {
}

@Component('greeting')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import([CollidingBeanNameImportConfiguration, CustomConfigurationBeanNameGeneratorObservingImportConfiguration])
class CustomConfigurationBeanNameGeneratorCollidingSpec extends Specification implements GrailsUnitTest {
}

class PreExistingBeanNameGeneratorPreservedSpec extends Specification {

    void "a pre-existing CONFIGURATION_BEAN_NAME_GENERATOR singleton stays registered untouched and is delegated to during test imports"() {
        given:
        DistinctiveCustomBeanNameGenerator customGenerator = new DistinctiveCustomBeanNameGenerator()
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder() {
            @Override
            protected void prepareContext(ConfigurableApplicationContext applicationContext,
                    ConfigurableBeanFactory beanFactory) {
                super.prepareContext(applicationContext, beanFactory)
                beanFactory.registerSingleton(
                        AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR, customGenerator
                )
            }
        }
        builder.testClass = CustomBeanNameGeneratorCollidingSpec
        builder.configurationClasses = [] as Set<Class<?>>

        when:
        builder.build()
        ConfigurableApplicationContext context = (ConfigurableApplicationContext) builder.grailsApplication.mainContext

        then:
        context.active
        context.getBean('greeting') == 'hello'
        context.getBean('other') == 'present'
        context.getBean('sawDistinctiveGenerator') == 'matched'
        context.beanFactory.containsBeanDefinition('customPrefix.' + CollidingBeanNameImportConfiguration.name)
        context.getBeanNamesForType(CustomBeanNameGeneratorCollidingSpec).length == 0
        context.beanFactory.getSingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR).is(customGenerator)

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
    }

    void "a pre-existing concrete ConfigurationBeanNameGenerator singleton stays untouched for conditional bean matching"() {
        given:
        DistinctiveCustomConfigurationBeanNameGenerator customGenerator = new DistinctiveCustomConfigurationBeanNameGenerator()
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder() {
            @Override
            protected void prepareContext(ConfigurableApplicationContext applicationContext,
                    ConfigurableBeanFactory beanFactory) {
                super.prepareContext(applicationContext, beanFactory)
                beanFactory.registerSingleton(
                        AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR, customGenerator
                )
            }
        }
        builder.testClass = CustomConfigurationBeanNameGeneratorCollidingSpec
        builder.configurationClasses = [] as Set<Class<?>>

        when:
        builder.build()
        ConfigurableApplicationContext context = (ConfigurableApplicationContext) builder.grailsApplication.mainContext

        then:
        context.active
        context.getBean('greeting') == 'hello'
        context.getBean('other') == 'present'
        context.getBean('sawDistinctiveConfigurationGenerator') == 'matched'
        !context.containsBean('missingDistinctiveConfigurationGenerator')
        context.beanFactory.containsBeanDefinition('customPrefix.' + CollidingBeanNameImportConfiguration.name)
        context.getBeanNamesForType(CustomConfigurationBeanNameGeneratorCollidingSpec).length == 0
        context.beanFactory.getSingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR).is(customGenerator)

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
    }

    void "a ConfigurationClassPostProcessor beanNameGenerator property (#description) is preserved and delegated to"() {
        given:
        Object propertyValue = generatorPropertyValue
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder() {
            @Override
            protected void prepareContext(ConfigurableApplicationContext applicationContext,
                    ConfigurableBeanFactory beanFactory) {
                super.prepareContext(applicationContext, beanFactory)
                BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory
                registry.registerBeanDefinition('arbitraryGeneratorName', new RootBeanDefinition(DistinctiveCustomBeanNameGenerator))
                registry.getBeanDefinition(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME)
                        .propertyValues.add('beanNameGenerator', propertyValue)
            }
        }
        builder.testClass = ScopedTargetClassCollidingStereotypeNameImportingSpec
        builder.configurationClasses = [] as Set<Class<?>>

        when:
        builder.build()
        ConfigurableApplicationContext context = (ConfigurableApplicationContext) builder.grailsApplication.mainContext

        then:
        context.active
        context.getBean('greeting') == 'hello'
        context.getBean('other') == 'present'
        context.beanFactory.containsBeanDefinition('customPrefix.' + CollidingBeanNameImportConfiguration.name)
        context.getBeanNamesForType(ScopedTargetClassCollidingStereotypeNameImportingSpec).length == 0

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()

        where:
        description                     | generatorPropertyValue
        'RuntimeBeanReference by name'  | new RuntimeBeanReference('arbitraryGeneratorName')
        'RuntimeBeanReference by type'  | new RuntimeBeanReference(DistinctiveCustomBeanNameGenerator)
        'inline RootBeanDefinition'     | new RootBeanDefinition(DistinctiveCustomBeanNameGenerator)
        'inline BeanDefinitionHolder'   | new BeanDefinitionHolder(new RootBeanDefinition(DistinctiveCustomBeanNameGenerator), 'inlineGeneratorHolder')
    }
}

class DefaultSpecCollaborator implements SpecCollaborator {
}

class CollaboratorFallbackRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        if (((ListableBeanFactory) registry).getBeanNamesForType(SpecCollaborator).length == 0) {
            registry.registerBeanDefinition('fallbackCollaborator', new RootBeanDefinition(DefaultSpecCollaborator))
        }
    }
}

@Import(CollaboratorFallbackRegistrar)
class DirectRegistrarDoesNotSeePlainImportingSpecSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    void "a directly imported ImportBeanDefinitionRegistrar does not see the importing spec as a collaborator"() {
        expect:
        applicationContext.getBean('fallbackCollaborator') instanceof DefaultSpecCollaborator
        applicationContext.getBeanNamesForType(SpecCollaborator) == ['fallbackCollaborator'] as String[]
    }
}

@Component('namedCollaboratorSpec')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
@Import(CollaboratorFallbackRegistrar)
class DirectRegistrarDoesNotSeeNamedScopedImportingSpecSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    void "a directly imported ImportBeanDefinitionRegistrar does not see a named TARGET_CLASS scoped importing spec as a collaborator"() {
        expect:
        applicationContext.getBean('fallbackCollaborator') instanceof DefaultSpecCollaborator
        applicationContext.getBeanNamesForType(SpecCollaborator) == ['fallbackCollaborator'] as String[]
        !applicationContext.beanFactory.containsBeanDefinition('namedCollaboratorSpec')
        !applicationContext.beanFactory.containsBeanDefinition(ScopedProxyUtils.getTargetBeanName('namedCollaboratorSpec'))
    }
}

@Component('namedInterfacesCollaboratorSpec')
@Scope(value = 'singleton', proxyMode = ScopedProxyMode.INTERFACES)
@Import(CollaboratorFallbackRegistrar)
class DirectRegistrarDoesNotSeeInterfacesScopedImportingSpecSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    void "a directly imported ImportBeanDefinitionRegistrar does not see a named INTERFACES scoped importing spec as a collaborator"() {
        expect:
        applicationContext.getBean('fallbackCollaborator') instanceof DefaultSpecCollaborator
        applicationContext.getBeanNamesForType(SpecCollaborator) == ['fallbackCollaborator'] as String[]
        !applicationContext.beanFactory.containsBeanDefinition('namedInterfacesCollaboratorSpec')
        !applicationContext.beanFactory.containsBeanDefinition(ScopedProxyUtils.getTargetBeanName('namedInterfacesCollaboratorSpec'))
    }
}

class ImportingSpecNoBeanDefinitionOverridingSpec extends Specification {

    void "an @Import spec supplying messageSource (#description) starts with bean definition overriding disabled"() {
        given:
        String previous = System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING)
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'false')
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: specClass,
                configurationClasses: [] as Set<Class<?>>
        )

        when:
        builder.build()
        ConfigurableApplicationContext context = (ConfigurableApplicationContext) builder.grailsApplication.mainContext

        then:
        context.active
        !context.beanFactory.allowBeanDefinitionOverriding
        expectedMessageSourceClass.isInstance(context.getBean('messageSource'))

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
        if (previous == null) {
            System.clearProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING)
        } else {
            System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, previous)
        }

        where:
        description                      | specClass                                | expectedMessageSourceClass
        'imported @Bean configuration'   | ImportSelectorStandInOverrideSpec        | SelectorMessageSource
        'imported @Component class'      | ImportedComponentClassStandInOverrideSpec | ScannedMessageSource
        'imported @ComponentScan config' | ImportedComponentScanStandInOverrideSpec | ScannedMessageSource
        'ImportBeanDefinitionRegistrar'  | ImportRegistrarStandInOverrideSpec       | RegistrarMessageSource
        'BeanRegistrar'                  | ImportBeanRegistrarStandInOverrideSpec   | BeanRegistrarMessageSource
        'DeferredImportSelector'         | DeferredImportSelectorBehaviorSpec       | DeferredMessageSource
        'later-round registrar config'   | RegistrarRegisteredConfigurationLaterRoundSpec | LaterRoundRegistrarMessageSource
    }
}
