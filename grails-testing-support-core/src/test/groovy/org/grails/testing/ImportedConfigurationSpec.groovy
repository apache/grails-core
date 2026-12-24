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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.AbstractBeanDefinitionReader
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.FilterType
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportResource
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.Profile
import org.springframework.context.annotation.PropertySource
import org.springframework.context.annotation.PropertySources
import org.springframework.context.annotation.Scope
import org.springframework.context.annotation.ScopedProxyMode
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.Resource
import org.springframework.core.io.support.EncodedResource
import org.springframework.core.io.support.PropertySourceFactory
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.config.TaskManagementConfigUtils
import org.springframework.stereotype.Component

import grails.compiler.beans.GrailsBeans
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

    void "imported classes are not among the configuration classes, and neither the test class nor test-import markers stay registered"() {
        expect:
        configurationClasses*.simpleName == ['NestedConfiguration', 'BeansConfiguration']
        !applicationContext.beanFactory.containsBeanDefinition(ImportedConfigurationSpec.name)
        !applicationContext.beanFactory.containsBeanDefinition(GrailsApplicationBuilder.BeforeTestImports.name)
        !applicationContext.beanFactory.containsBeanDefinition(GrailsApplicationBuilder.AfterTestImports.name)
        !applicationContext.beanFactory.containsBeanDefinition(GrailsApplicationBuilder.name + '.testImports')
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

    void "a DeferredImportSelector runs last after ordinary configurations and auto-configurations, as in Spring"() {
        expect:
        applicationContext.getBean('deferredShared').toString() == 'deferred-imported'
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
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

    void "a component class nested in a configuration class still does not replace a harness stand-in when the spec has @Import"() {
        expect:
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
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

    void "a @ComponentScan on a nested configuration is not marked test-declared or allowed to replace a harness stand-in when the spec has @Import"() {
        expect:
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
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

class FallbackSpecCollaborator implements SpecCollaborator {
}

class DirectCollaboratorFallbackRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        if (((ConfigurableListableBeanFactory) registry).getBeanNamesForType(SpecCollaborator).length == 0) {
            registry.registerBeanDefinition('fallbackCollaborator', new RootBeanDefinition(FallbackSpecCollaborator))
        }
    }
}

@Import(DirectCollaboratorFallbackRegistrar)
class SpecHiddenFromDirectImportRegistrarsSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    @Configuration
    static class ConsumerConfiguration {

        @Bean
        String consumeCollaborator(SpecCollaborator collaborator) {
            collaborator.class.simpleName
        }
    }

    void "a directly imported ImportBeanDefinitionRegistrar does not see the specification as a SpecCollaborator bean"() {
        expect:
        applicationContext.getBean('consumeCollaborator') == FallbackSpecCollaborator.simpleName
    }
}

class DirectCollaboratorFallbackBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment environment) {
        if (!registry.containsBean(SpecCollaborator)) {
            registry.registerBean('fallbackBeanRegistrarCollaborator', FallbackSpecCollaborator)
        }
    }
}

@Import(DirectCollaboratorFallbackBeanRegistrar)
class SpecHiddenFromDirectBeanRegistrarSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    @Configuration
    static class ConsumerConfiguration {

        @Bean
        String consumeCollaborator(SpecCollaborator collaborator) {
            collaborator.class.simpleName
        }
    }

    void "a directly imported BeanRegistrar does not see the specification as a SpecCollaborator bean"() {
        expect:
        applicationContext.getBean('consumeCollaborator') == FallbackSpecCollaborator.simpleName
    }
}

class InMemoryGroovyClassLoaderImportSpec extends Specification {

    void "an in-memory GroovyClassLoader spec imports configurations from both the parent loader and its own child loader"() {
        given:
        ClassLoader parentLoader = SelectedConfiguration.classLoader
        GroovyClassLoader childLoader = new GroovyClassLoader(parentLoader)
        Class<?> localMessageSource = childLoader.parseClass('''
            package org.grails.testing.inmemory
            import org.springframework.context.support.StaticMessageSource
            class InMemoryMessageSource extends StaticMessageSource {
            }
        ''')
        Class<?> localConfig = childLoader.parseClass("""
            package org.grails.testing.inmemory
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration
            @Configuration
            class InMemoryImportedConfiguration {
                @Bean
                StringBuilder inMemoryGreeting() {
                    new StringBuilder('from-in-memory')
                }
                @Bean
                ${localMessageSource.name} messageSource() {
                    new ${localMessageSource.name}()
                }
            }
        """)
        Class<?> localSelectedConfig = childLoader.parseClass('''
            package org.grails.testing.inmemory
            import org.springframework.context.annotation.Bean
            import org.springframework.context.annotation.Configuration
            @Configuration
            class InMemorySelectedConfiguration {
                @Bean
                StringBuilder inMemorySelectedGreeting() {
                    new StringBuilder('from-in-memory-selector')
                }
            }
        ''')
        Class<?> localSelector = childLoader.parseClass("""
            package org.grails.testing.inmemory
            import org.springframework.context.annotation.ImportSelector
            import org.springframework.core.type.AnnotationMetadata
            class InMemorySelector implements ImportSelector {
                @Override
                String[] selectImports(AnnotationMetadata metadata) {
                    ['${localSelectedConfig.name}'] as String[]
                }
            }
        """)
        Class<?> localRegistrar = childLoader.parseClass('''
            package org.grails.testing.inmemory
            import org.springframework.beans.factory.support.BeanDefinitionRegistry
            import org.springframework.beans.factory.support.RootBeanDefinition
            import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
            import org.springframework.core.type.AnnotationMetadata
            class InMemoryRegistrar implements ImportBeanDefinitionRegistrar {
                @Override
                void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
                    RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
                    defn.constructorArgumentValues.addGenericArgumentValue('from-in-memory-registrar')
                    registry.registerBeanDefinition('inMemoryRegistrarGreeting', defn)
                }
            }
        ''')
        Class<?> specClass = childLoader.parseClass("""
            package org.grails.testing.inmemory
            import org.grails.testing.GrailsUnitTest
            import org.grails.testing.SelectedConfiguration
            import org.springframework.context.annotation.Import
            import spock.lang.Specification
            @Import([SelectedConfiguration, ${localConfig.name}, ${localSelector.name}, ${localRegistrar.name}])
            class DynamicallyParsedImportSpec extends Specification implements GrailsUnitTest {
            }
        """)
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: specClass,
                configurationClasses: [] as Set<Class<?>>
        )

        when: 'building while the thread context loader remains the parent loader'
        assert Thread.currentThread().contextClassLoader != childLoader
        builder.build()
        def mainContext = builder.grailsApplication.mainContext

        then:
        mainContext.getBean('selectedGreeting').toString() == 'selected'
        mainContext.getBean('inMemoryGreeting').toString() == 'from-in-memory'
        mainContext.getBean('inMemorySelectedGreeting').toString() == 'from-in-memory-selector'
        mainContext.getBean('inMemoryRegistrarGreeting').toString() == 'from-in-memory-registrar'
        localMessageSource.isInstance(mainContext.getBean('messageSource'))
        GrailsApplicationBuilder.isDeclaredByTest(mainContext.beanFactory, 'messageSource')

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
        childLoader.close()
    }
}

class TransitiveRegistrarMessageSource extends StaticMessageSource {
}

@Configuration('customTransitiveInner')
class TransitiveRegistrarInnerConfiguration {

    @Bean
    TransitiveRegistrarMessageSource messageSource() {
        new TransitiveRegistrarMessageSource()
    }

    @Bean
    StringBuilder grailsLinkGenerator() {
        new StringBuilder('registrar-link-generator')
    }
}

@Configuration
@Import([TransitiveRegistrarInnerConfiguration, CodecsConfiguration])
class TransitiveRegistrarWrapperConfiguration {
}

class WrapperRegisteringRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('transitiveWrapper', new RootBeanDefinition(TransitiveRegistrarWrapperConfiguration))
    }
}

@Import(WrapperRegisteringRegistrar)
class RegistrarTransitiveImportStandInSpec extends Specification implements GrailsUnitTest {

    void "beans from a configuration transitively imported by a registrar-registered wrapper replace stand-ins without claiming framework beans"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TransitiveRegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
        applicationContext.getBean('grailsLinkGenerator').toString() == 'registrar-link-generator'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'grailsLinkGenerator')
        applicationContext.getBean('codecLookup').getClass() == DefaultCodecLookup
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'codecLookup')
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'proxyHandler')
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'grailsApplication')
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

class DeepChainMessageSource extends StaticMessageSource {
}

@Configuration
class DeepChainLeafConfiguration {

    @Bean
    DeepChainMessageSource messageSource() {
        new DeepChainMessageSource()
    }
}

class DeepChainLeafRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        ConfigurableListableBeanFactory beanFactory = (ConfigurableListableBeanFactory) registry
        for (String name : registry.beanDefinitionNames) {
            beanFactory.getType(name)
        }
        RootBeanDefinition definition = new RootBeanDefinition(StringBuilder)
        definition.constructorArgumentValues.addGenericArgumentValue('deep-registrar-link-generator')
        registry.registerBeanDefinition('grailsLinkGenerator', definition)
    }
}

class DeepChainInnerSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeepChainLeafConfiguration.name, DeepChainLeafRegistrar.name] as String[]
    }
}

@Configuration
@Import(DeepChainInnerSelector)
class DeepChainHop2Configuration {
}

class DeepChainHop2Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepChainHop2', new RootBeanDefinition(DeepChainHop2Configuration))
    }
}

@Configuration
@Import(DeepChainHop2Registrar)
class DeepChainHop1Configuration {
}

class DeepChainHop1Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepChainHop1', new RootBeanDefinition(DeepChainHop1Configuration))
    }
}

@Import(DeepChainHop1Registrar)
class DeepRegistrarSelectorChainStandInSpec extends Specification implements GrailsUnitTest {

    Closure doWithConfig() {
        { config ->
            config['spring.main.allow-bean-definition-overriding'] = false
        }
    }

    void "beans from multi-hop registrar chains and selector-driven imports replace stand-ins even with bean overriding disabled"() {
        expect:
        applicationContext.getBean('messageSource') instanceof DeepChainMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
        applicationContext.getBean('grailsLinkGenerator').toString() == 'deep-registrar-link-generator'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'grailsLinkGenerator')
        !applicationContext.beanFactory.beanDefinitionNames.any { String name ->
            name.startsWith(GrailsApplicationBuilder.BeforeTestImports.name) ||
                    name.startsWith(GrailsApplicationBuilder.AfterTestImports.name) ||
                    name == GrailsApplicationBuilder.name + '.testImports'
        }
    }
}

@Configuration
class TransitiveFrameworkInnerConfiguration {

    @Bean
    StringBuilder frameworkTransitiveBean() {
        new StringBuilder('from-framework-transitive')
    }
}

@Configuration
class Round2FrameworkRegistrarConfiguration {

    @Bean
    StringBuilder frameworkRound2Bean() {
        new StringBuilder('from-framework-round2')
    }
}

class SimulatedFrameworkRound2Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('frameworkRound2Config', new RootBeanDefinition(Round2FrameworkRegistrarConfiguration))
    }
}

@Configuration
@Import([TransitiveFrameworkInnerConfiguration, SimulatedFrameworkRound2Registrar])
class SimulatedFrameworkOuterAutoConfiguration {
}

@Configuration
@Import(TransitiveFrameworkInnerConfiguration)
class RegistrarWrapperImportingFrameworkTransitiveConfiguration {

    @Bean
    TransitiveRegistrarMessageSource messageSource() {
        new TransitiveRegistrarMessageSource()
    }
}

class FrameworkTransitiveWrapperRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition(
                'frameworkTransitiveWrapper',
                new RootBeanDefinition(RegistrarWrapperImportingFrameworkTransitiveConfiguration)
        )
    }
}

@Import(FrameworkTransitiveWrapperRegistrar)
class RegistrarWrapperImportsFrameworkTransitiveTest implements GrailsUnitTest {
}

class RegistrarWrapperDoesNotClaimTransitiveFrameworkConfigSpec extends Specification {

    void "a registrar-created configuration that also imports a configuration transitively imported by a framework auto-configuration does not claim its beans"() {
        given:
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder() {
            @Override
            protected void prepareContext(
                    ConfigurableApplicationContext applicationContext,
                    ConfigurableBeanFactory beanFactory) {
                ((AnnotationConfigRegistry) applicationContext).register(SimulatedFrameworkOuterAutoConfiguration)
                super.prepareContext(applicationContext, beanFactory)
            }
        }
        builder.testClass = RegistrarWrapperImportsFrameworkTransitiveTest
        builder.configurationClasses = [] as Set<Class<?>>

        when:
        builder.build()
        def mainContext = builder.grailsApplication.mainContext

        then:
        mainContext.getBean('messageSource') instanceof TransitiveRegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(mainContext.beanFactory, 'messageSource')
        mainContext.getBean('frameworkTransitiveBean').toString() == 'from-framework-transitive'
        !GrailsApplicationBuilder.isDeclaredByTest(mainContext.beanFactory, 'frameworkTransitiveBean')
        mainContext.getBean('frameworkRound2Bean').toString() == 'from-framework-round2'
        !GrailsApplicationBuilder.isDeclaredByTest(mainContext.beanFactory, 'frameworkRound2Bean')

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
    }
}

@Import(SelectedConfiguration)
class SpecLocalBeanMethodIgnoredWithImportSpec extends Specification implements GrailsUnitTest {

    @Bean
    String localValue() {
        return 'local'
    }

    @Bean
    static String staticLocalValue() {
        return 'static-local'
    }

    void "a @Bean method on an importing spec is not discovered or left referencing the removed testImports factory"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.containsBean('localValue')
        !applicationContext.containsBean('staticLocalValue')
        !applicationContext.beanFactory.containsBeanDefinition(GrailsApplicationBuilder.name + '.testImports')
    }
}

@Component
@Import(SelectedConfiguration)
class ComponentSpecExcludesNestedConfigWithImportSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class ExcludedNestedConfiguration {

        @Bean
        String unused() {
            return 'unused'
        }
    }

    @Override
    Set<Class<?>> getConfigurationClasses() {
        [] as Set<Class<?>>
    }

    void "putting @Component on an importing spec does not bypass getConfigurationClasses() to register nested @Configuration classes"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.containsBean('unused')
        !applicationContext.beanFactory.containsBeanDefinition(ComponentSpecExcludesNestedConfigWithImportSpec.name)
    }
}

@Component
@Import(SelectedConfiguration)
abstract class ComponentBaseSpecWithExcludedNestedConfig extends Specification implements GrailsUnitTest {

    @Bean
    String baseLocalValue() {
        return 'base-local'
    }

    @Configuration
    static class BaseExcludedNestedConfiguration {

        @Bean
        String baseUnused() {
            return 'base-unused'
        }
    }
}

class ComponentSubclassExcludesBaseNestedConfigSpec extends ComponentBaseSpecWithExcludedNestedConfig {

    @Override
    Set<Class<?>> getConfigurationClasses() {
        [] as Set<Class<?>>
    }

    void "a @Component base spec's @Bean methods and excluded nested @Configuration classes are not discovered via @Import"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.containsBean('baseLocalValue')
        !applicationContext.containsBean('baseUnused')
    }
}

@Configuration
@Import(SelectedConfiguration)
class ConfigurationAnnotatedSpecIsolatedWithImportSpec extends Specification implements GrailsUnitTest {

    @Bean
    String localConfigBean() {
        return 'local-config-bean'
    }

    @Configuration
    static class ExcludedNestedFromConfigurationSpec {

        @Bean
        String nestedConfigUnused() {
            return 'nested-config-unused'
        }
    }

    @Override
    Set<Class<?>> getConfigurationClasses() {
        [] as Set<Class<?>>
    }

    void "putting @Configuration on an importing spec does not register its @Bean methods or excluded nested configurations"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.containsBean('localConfigBean')
        !applicationContext.containsBean('nestedConfigUnused')
    }
}

@ComponentScan(
        basePackageClasses = ScannedMessageSource,
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ScannedMessageSource)
)
@Import(SelectedConfiguration)
class ComponentScanOnSpecIgnoredWithImportSpec extends Specification implements GrailsUnitTest {

    void "@ComponentScan on an importing spec is not processed when discovering test @Import declarations"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
    }
}

class MemberInspectingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        importingClassMetadata.memberClassNames.findAll { String name ->
            name.endsWith('$SelectorPickedConfiguration')
        } as String[]
    }
}

@Component
@Import(MemberInspectingSelector)
class ComponentSpecPreservesMemberMetadataForSelectorSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class SelectorPickedConfiguration {

        @Bean
        StringBuilder pickedBySelector() {
            new StringBuilder('picked-from-member-metadata')
        }
    }

    @Configuration
    static class ExcludedSiblingNestedConfiguration {

        @Bean
        String excludedSibling() {
            return 'excluded'
        }
    }

    @Override
    Set<Class<?>> getConfigurationClasses() {
        [] as Set<Class<?>>
    }

    void "ImportSelector still sees the spec's real memberClassNames even while Spring skips member configuration discovery"() {
        expect:
        applicationContext.getBean('pickedBySelector').toString() == 'picked-from-member-metadata'
        !applicationContext.containsBean('excludedSibling')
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

@Configuration
class ImportedConfigImplementingSharedInterface implements SharedDefaultBeanInterface {
}

@Import(ImportedConfigImplementingSharedInterface)
class SharedInterfaceWithImportedConfigurationSpec extends Specification
        implements GrailsUnitTest, SharedDefaultBeanInterface {

    void "an imported configuration implementing an interface shared with the spec still registers its default @Bean method"() {
        expect:
        applicationContext.getBean('sharedInterfaceBean') == 'from-shared-interface'
    }
}

@Import(SelectedConfiguration)
class SpecImplementingDefaultBeanInterfaceAloneSpec extends Specification
        implements GrailsUnitTest, SharedDefaultBeanInterface {

    void "a default @Bean method on an interface implemented only by the importing spec is not registered"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        !applicationContext.containsBean('sharedInterfaceBean')
    }
}

@Configuration
class SelectorVerifiedMetadataConfiguration {

    @Bean
    StringBuilder selectorVerifiedMetadata() {
        new StringBuilder('selector-saw-full-metadata')
    }
}

class FullMetadataInspectingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        boolean sawComponentScan = importingClassMetadata.isAnnotated(ComponentScan.name) &&
                importingClassMetadata.getAnnotationAttributes(ComponentScan.name) != null
        boolean sawBeanMethod = importingClassMetadata.hasAnnotatedMethods(Bean.name) &&
                importingClassMetadata.getAnnotatedMethods(Bean.name).any { it.methodName == 'localHelperBean' }
        (sawComponentScan && sawBeanMethod) ? ([SelectorVerifiedMetadataConfiguration.name] as String[]) : ([] as String[])
    }
}

class FullMetadataInspectingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        boolean sawComponentScan = importingClassMetadata.isAnnotated(ComponentScan.name) &&
                importingClassMetadata.getAnnotationAttributes(ComponentScan.name) != null
        boolean sawBeanMethod = importingClassMetadata.hasAnnotatedMethods(Bean.name) &&
                importingClassMetadata.getAnnotatedMethods(Bean.name).any { it.methodName == 'localHelperBean' }
        RootBeanDefinition definition = new RootBeanDefinition(StringBuilder)
        definition.constructorArgumentValues.addGenericArgumentValue("scan=${sawComponentScan},bean=${sawBeanMethod}".toString())
        registry.registerBeanDefinition('inspectedSpecMetadata', definition)
    }
}

@ComponentScan(
        basePackageClasses = ScannedMessageSource,
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ScannedMessageSource)
)
@Import([SelectedConfiguration, FullMetadataInspectingSelector, FullMetadataInspectingRegistrar])
class CallbacksSeeUnfilteredSpecMetadataSpec extends Specification implements GrailsUnitTest {

    @Bean
    String localHelperBean() {
        return 'not-registered'
    }

    void "import callbacks still see unfiltered @ComponentScan and @Bean metadata while Spring skips discovering them on the spec"() {
        expect:
        applicationContext.getBean('selectorVerifiedMetadata').toString() == 'selector-saw-full-metadata'
        applicationContext.getBean('inspectedSpecMetadata').toString() == 'scan=true,bean=true'
        !applicationContext.containsBean('localHelperBean')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
    }
}

class SpecIgnoredPropertySourceFactory implements PropertySourceFactory {

    @Override
    org.springframework.core.env.PropertySource<?> createPropertySource(String name, EncodedResource resource) {
        new MapPropertySource(name ?: 'specIgnoredPs', ['spec.ignored.property': 'loaded'])
    }
}

class SpecIgnoredImportResourceReader extends AbstractBeanDefinitionReader {

    SpecIgnoredImportResourceReader(BeanDefinitionRegistry registry) {
        super(registry)
    }

    @Override
    int loadBeanDefinitions(Resource resource) {
        registry.registerBeanDefinition('fromSpecImportResource', new RootBeanDefinition(StringBuilder))
        1
    }
}

@Configuration
class SpecPropertyAndResourceMetadataVerifiedConfiguration {

    @Bean
    StringBuilder verifiedSpecPropertyAndResourceMetadata() {
        new StringBuilder('verified-property-and-resource-metadata')
    }
}

class PropertyAndResourceMetadataInspectingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        boolean sawPropertySources = importingClassMetadata.isAnnotated(PropertySources.name) &&
                importingClassMetadata.annotations.get(PropertySources).getAnnotationArray('value', PropertySource).length == 2
        boolean sawImportResource = importingClassMetadata.isAnnotated(ImportResource.name) &&
                importingClassMetadata.getAnnotationAttributes(ImportResource.name) != null
        (sawPropertySources && sawImportResource)
                ? ([SpecPropertyAndResourceMetadataVerifiedConfiguration.name] as String[])
                : ([] as String[])
    }
}

@PropertySource(value = 'classpath:org/grails/testing/GrailsUnitTest.class', factory = SpecIgnoredPropertySourceFactory)
@PropertySource(value = 'classpath:org/grails/testing/GrailsApplicationBuilder.class', factory = SpecIgnoredPropertySourceFactory)
@ImportResource(locations = 'classpath:org/grails/testing/GrailsUnitTest.class', reader = SpecIgnoredImportResourceReader)
@Import([SelectedConfiguration, PropertyAndResourceMetadataInspectingSelector])
class PropertySourceAndImportResourceOnSpecIgnoredSpec extends Specification implements GrailsUnitTest {

    void "repeatable @PropertySource and @ImportResource on an importing spec are ignored by Spring while remaining visible to import callbacks"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBean('verifiedSpecPropertyAndResourceMetadata').toString() == 'verified-property-and-resource-metadata'
        applicationContext.environment.getProperty('spec.ignored.property') == null
        !applicationContext.containsBean('fromSpecImportResource')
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

class InheritedMetadataReadingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Map<String, Object> attrs = importingClassMetadata.getAnnotationAttributes(EnableInheritedCountingRegistrar.name)
        RootBeanDefinition definition = new RootBeanDefinition(StringBuilder)
        definition.constructorArgumentValues.addGenericArgumentValue((attrs?.get('label') ?: 'missing').toString())
        registry.registerBeanDefinition('inheritedAnnotationLabel', definition)
    }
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

@Import([SelectedConfiguration, InheritedMetadataReadingRegistrar])
class InheritedRegistrarRunsOnceSpec extends BaseWithInheritedRegistrarSpec {

    void "a single @Inherited import annotation on a base spec runs its registrar once while callbacks on the child still see the inherited metadata"() {
        given:
        AnnotationConfigApplicationContext control = new AnnotationConfigApplicationContext(ControlInheritedChildConfiguration)

        expect:
        applicationContext.getBeanNamesForType(InheritedRegistrarMarker).length == 1
        applicationContext.getBean(InheritedRegistrarMarker) != null
        control.getBeanNamesForType(InheritedRegistrarMarker).length == 1
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBean('inheritedAnnotationLabel').toString() == 'from-base'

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

    void "a static nested @Configuration importing a custom messageSource keeps the harness StaticMessageSource"() {
        expect:
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@ConditionalOnBean(name = 'absentMarkerForDisabledImport')
@Import([SharedNestedMessageSourceConfiguration, OnlyViaDisabledTestImportConfiguration])
class DisabledSpecImportDoesNotClaimNestedSharedMessageSourceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a skipped conditional spec @Import does not claim a shared configuration loaded through a nested @Configuration"() {
        expect:
        !applicationContext.containsBean('onlyViaDisabledTestImport')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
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
class SkippedWrapperImportDoesNotClaimNestedSharedMessageSourceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedNestedMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a skipped conditional imported wrapper does not claim a shared configuration loaded through a nested @Configuration while active sibling imports still apply"() {
        expect:
        !applicationContext.containsBean('onlyViaDisabledTestImport')
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class FactoryMethodRegistrarMessageSource extends StaticMessageSource {

    static FactoryMethodRegistrarMessageSource create() {
        new FactoryMethodRegistrarMessageSource()
    }
}

class FactoryMethodMessageSourceRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition definition = new RootBeanDefinition(FactoryMethodRegistrarMessageSource)
        definition.factoryMethodName = 'create'
        registry.registerBeanDefinition('messageSource', definition)
    }
}

@Configuration
@Import(FactoryMethodMessageSourceRegistrar)
class SharedFactoryMethodRegistrarConfiguration {
}

@Configuration
@ConditionalOnBean(name = 'absentMarkerForDisabledImport')
@Import(SharedFactoryMethodRegistrarConfiguration)
class DisabledFactoryMethodRegistrarWrapperConfiguration {
}

@Import([DisabledFactoryMethodRegistrarWrapperConfiguration, SelectedConfiguration])
class SkippedWrapperDoesNotClaimFactoryMethodRegistrarBeanSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedFactoryMethodRegistrarConfiguration)
    static class NestedImporter {
    }

    void "a skipped wrapper does not claim a registrar factory-method bean loaded through a nested @Configuration"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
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

class ScopedProxySkippedMessageSource extends StaticMessageSource {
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

@Configuration
class SharedScopedProxyMessageSourceConfiguration {

    @Bean
    @Scope(value = 'singleton', proxyMode = ScopedProxyMode.TARGET_CLASS)
    ScopedProxySkippedMessageSource messageSource() {
        new ScopedProxySkippedMessageSource()
    }
}

@Configuration
@ConditionalOnBean(name = 'absentMarkerForDisabledImport')
@Import(SharedScopedProxyMessageSourceConfiguration)
class DisabledScopedProxyWrapperConfiguration {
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

@Import([DisabledScopedProxyWrapperConfiguration, SelectedConfiguration])
class SkippedScopedProxyWrapperDoesNotClaimNestedBeanSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(SharedScopedProxyMessageSourceConfiguration)
    static class NestedImporter {
    }

    void "a skipped wrapper does not claim a scoped-proxy @Bean loaded through a nested @Configuration"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        !GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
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

    void "a direct @Import shadowing a composed @AliasFor import does not claim a shared configuration loaded only through a nested @Configuration"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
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

    void "an imported @Configuration subclass follows Spring's direct bytecode metadata and does not claim a shadowed @Inherited base import loaded via a nested @Configuration"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'selectedGreeting')
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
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
