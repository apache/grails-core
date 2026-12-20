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
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.FilterType
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.Profile
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotationMetadata
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.config.TaskManagementConfigUtils
import org.springframework.stereotype.Component

import grails.compiler.beans.GrailsBeans
import grails.core.support.proxy.DefaultProxyHandler
import grails.testing.services.ServiceUnitTest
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
@Import(OrderInspectingRegistrar)
class ExplicitOrderSpecOrderMetadataSpec extends Specification implements GrailsUnitTest {

    void "a spec with an explicit @Order exposes its real order value to import callbacks"() {
        expect:
        applicationContext.getBean('recordedOrderMetadata').toString() == 'present:42'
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
