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
import java.lang.annotation.Repeatable
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.Supplier

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.AbstractBeanDefinitionReader
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.EnvironmentAware
import org.springframework.context.ResourceLoaderAware
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.DependsOn
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportResource
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.Profile
import org.springframework.context.annotation.PropertySource
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.Order
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.io.support.DefaultPropertySourceFactory
import org.springframework.core.io.support.EncodedResource
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.core.type.AnnotationMetadata
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.config.TaskManagementConfigUtils
import org.springframework.stereotype.Component

import grails.compiler.beans.GrailsBeans
import grails.testing.services.ServiceUnitTest
import org.grails.plugins.codecs.CodecsConfiguration
import spock.lang.Specification

class ImportedMessageSource extends StaticMessageSource {
}

/** Shared beans, declared with the beans DSL on a configuration class of their own. */
@GrailsBeans
@Configuration
class ImportedGreetings {

    def beans = {
        bean('importedGreeting', StringBuilder) { new StringBuilder('imported') }
        bean('sharedWithInheritedImport', StringBuilder) { new StringBuilder('test class') }
        bean('sharedWithBeansBlock', StringBuilder) { new StringBuilder('imported') }
        bean('sharedWithNestedClass', StringBuilder) { new StringBuilder('imported') }
        bean('messageSource', ImportedMessageSource)
        bean('importedHelper', GreetingHelper)
    }
}

@Configuration
class TraitImportedConfiguration {

    @Bean
    StringBuilder traitGreeting() { new StringBuilder('trait') }

    @Bean
    StringBuilder sharedWithTraitImport() { new StringBuilder('trait') }
}

@Configuration
class ExtendingTraitImportedConfiguration {

    @Bean
    StringBuilder extendingTraitGreeting() { new StringBuilder('extending trait') }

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

@Import([ImportedGreetings, CountingRegistrar, GreetingSelector])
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

    void "an ImportSelector and an ImportBeanDefinitionRegistrar work as they do on a configuration class"() {
        expect:
        applicationContext.getBean('selectedGreeting').toString() == 'selected'
        applicationContext.getBeanNamesForType(RegistrarMarker).length > 0
    }

    void "a class imported twice, by the test and by its trait, is applied once"() {
        expect: 'the registrar ran once'
        applicationContext.getBeanNamesForType(RegistrarMarker).length == 1
    }

    void "the later import wins a shared name: the test's over a base test's, a trait's over the trait it extends"() {
        expect:
        applicationContext.getBean('sharedWithInheritedImport').toString() == 'test class'
        applicationContext.getBean('sharedWithTraitImport').toString() == 'extending trait'
    }

    void "a nested configuration class and the beans block win a name they share with an imported class"() {
        expect:
        applicationContext.getBean('sharedWithNestedClass').toString() == 'nested class'
        applicationContext.getBean('sharedWithBeansBlock').toString() == 'beans block'
    }

    void "an imported bean replaces a stand-in for a framework bean, as one the test declares does"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ImportedMessageSource
    }

    void "imported classes are not among the configuration classes, which stay the nested ones"() {
        expect:
        configurationClasses*.simpleName == ['NestedConfiguration', 'BeansConfiguration']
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

class ImportViaTraitServiceSpec extends Specification implements ServiceUnitTest<ImportedGreetingService>, ImportedGreetingsTrait {

    void "a testing trait and a trait importing shared beans combine"() {
        expect: 'the service under test is wired with the imported bean'
        service.importedHelper.text == 'hello'
    }
}

@Import(ImportedGreetings)
trait ImportedGreetingsTrait {
}

@EnableAsync
class EnableAsyncOnSpecSpec extends Specification implements GrailsUnitTest {

    void "@EnableAsync on a test class gives AsyncConfigurationSelector and ProxyAsyncConfiguration the test's metadata"() {
        expect:
        applicationContext.containsBean(TaskManagementConfigUtils.ASYNC_ANNOTATION_PROCESSOR_BEAN_NAME)
    }
}

@EnableAsync
trait AsyncEnabledTrait {
}

class EnableAsyncOnTraitSpec extends Specification implements GrailsUnitTest, AsyncEnabledTrait {

    void "@EnableAsync on a trait gives AsyncConfigurationSelector and ProxyAsyncConfiguration the trait's metadata"() {
        expect:
        applicationContext.containsBean(TaskManagementConfigUtils.ASYNC_ANNOTATION_PROCESSOR_BEAN_NAME)
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([MetadataCapturingSelector, MetadataCapturingRegistrar, MetadataCapturingImportAwareConfiguration])
@interface EnableMetadataCapture {
    String label()
}

class MetadataCapturingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        Map<String, Object> attributes = importingClassMetadata.getAnnotationAttributes(EnableMetadataCapture.name)
        assert attributes != null
        assert attributes['label'] == 'from-trait'
        assert importingClassMetadata.className == MetadataCaptureTrait.name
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

@EnableMetadataCapture(label = 'from-trait')
trait MetadataCaptureTrait {
}

class OriginatingImportMetadataSpec extends Specification implements GrailsUnitTest, MetadataCaptureTrait {

    void "ImportSelector, ImportBeanDefinitionRegistrar and ImportAware receive the declaring trait's metadata"() {
        expect:
        applicationContext.getBean('selectedByMetadataGreeting').toString() == 'selected-with-metadata'
        applicationContext.getBean('capturedByRegistrar').toString() == "${MetadataCaptureTrait.name}:from-trait"
        applicationContext.getBean('capturedByImportAware').toString() == "${MetadataCaptureTrait.name}:from-trait"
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

class DeferredMessageSource extends StaticMessageSource {
}

@Configuration
class DeferredSelectedMessageSourceConfiguration {

    @Bean
    DeferredMessageSource messageSource() {
        new DeferredMessageSource()
    }
}

class DeferredMessageSourceSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeferredSelectedMessageSourceConfiguration.name] as String[]
    }
}

@Import(DeferredMessageSourceSelector)
class DeferredImportSelectorStandInOverrideSpec extends Specification implements GrailsUnitTest {

    void "a bean selected by a DeferredImportSelector replaces a stand-in and is marked test-declared"() {
        expect:
        applicationContext.getBean('messageSource') instanceof DeferredMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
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

@ConfigurationProperties('alpha')
class AlphaProps {
    String name = 'alpha'
}

@ConfigurationProperties('beta')
class BetaProps {
    String name = 'beta'
}

@EnableConfigurationProperties(AlphaProps)
trait AlphaPropsTrait {
}

@EnableConfigurationProperties(BetaProps)
class DistinctComposedMetadataRegistrarSpec extends Specification implements GrailsUnitTest, AlphaPropsTrait {

    void "two declarations using the same metadata-dependent registrar with different attributes both run"() {
        expect:
        applicationContext.getBean(AlphaProps).name == 'alpha'
        applicationContext.getBean(BetaProps).name == 'beta'
    }
}

@Configuration
class ListedImportAwareConfiguration implements ImportAware {

    private String importingClassName

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        this.importingClassName = importMetadata.className
    }

    @Bean
    StringBuilder listedImportAwareOrigin() {
        new StringBuilder(importingClassName ?: 'missing')
    }
}

@Import(ListedImportAwareConfiguration)
class ImportAwareInConfigurationClassesSpec extends Specification implements GrailsUnitTest {

    Set<Class<?>> getConfigurationClasses() {
        [ListedImportAwareConfiguration] as Set<Class<?>>
    }

    void "an imported ImportAware configuration also returned from getConfigurationClasses still receives import metadata"() {
        expect:
        applicationContext.getBean('listedImportAwareOrigin').toString() == ImportAwareInConfigurationClassesSpec.name
        applicationContext.getBeansOfType(ListedImportAwareConfiguration).size() == 1
    }
}

class TransitiveRegistrarMessageSource extends StaticMessageSource {
}

@Configuration
class TransitiveRegistrarInnerConfiguration {

    @Bean
    TransitiveRegistrarMessageSource messageSource() {
        new TransitiveRegistrarMessageSource()
    }
}

@Configuration
@Import(TransitiveRegistrarInnerConfiguration)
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

    void "a bean from a configuration transitively imported by a registrar-registered wrapper replaces a stand-in"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TransitiveRegistrarMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Configuration
class DeferredPrecedenceImportedConfiguration {

    @Bean
    StringBuilder deferredShared() {
        new StringBuilder('deferred-imported')
    }
}

class DeferredPrecedenceSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeferredPrecedenceImportedConfiguration.name] as String[]
    }
}

@Import(DeferredPrecedenceSelector)
class DeferredImportVsOrderedNestedConfigurationSpec extends Specification implements GrailsUnitTest {

    @Order(1)
    @Configuration
    static class OrderedNestedConfiguration {

        @Bean
        StringBuilder deferredShared() {
            new StringBuilder('ordered-nested')
        }
    }

    void "an @Order-annotated nested @Configuration wins over a DeferredImportSelector's configuration"() {
        expect:
        applicationContext.getBean('deferredShared').toString() == 'ordered-nested'
    }
}

@Profile('never-active-profile')
@Configuration
class InactiveProfileConfigurationA {
    @Bean
    StringBuilder inactiveA() { new StringBuilder('a') }
}

@Profile('never-active-profile')
@Configuration
class InactiveProfileConfigurationB {
    @Bean
    StringBuilder inactiveB() { new StringBuilder('b') }
}

@Import(InactiveProfileConfigurationA)
trait InactiveProfileImportTrait {
}

@Import(InactiveProfileConfigurationB)
class InactiveImportsKeepFrameworkAutoConfigSpec extends Specification implements GrailsUnitTest, InactiveProfileImportTrait {

    void "inactive imported configurations do not suppress deferred framework auto-configurations"() {
        expect:
        !applicationContext.containsBean('inactiveA')
        !applicationContext.containsBean('inactiveB')
        applicationContext.containsBean('codecLookup')
    }
}

interface SpecCollaborator {
}

@Configuration
class ConditionalOnSpecCollaboratorConfiguration {

    @Bean
    @ConditionalOnBean(SpecCollaborator)
    StringBuilder usesCollaborator(SpecCollaborator collaborator) {
        new StringBuilder(collaborator.toString())
    }
}

@Import(ConditionalOnSpecCollaboratorConfiguration)
class SyntheticHolderIsolationSpec extends Specification implements GrailsUnitTest, SpecCollaborator {

    void "synthetic import holders do not match @ConditionalOnBean for interfaces implemented by the spec"() {
        expect:
        !applicationContext.containsBean('usesCollaborator')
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

class OverlapRegistrarMarker {
}

class OverlapCountingRegistrar implements ImportBeanDefinitionRegistrar {

    private static int runs

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("overlapMarker${++runs}".toString(), new RootBeanDefinition(OverlapRegistrarMarker))
    }
}

@Configuration
class OverlapExtraConfiguration {

    @Bean
    StringBuilder overlapExtra() {
        new StringBuilder('extra')
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([OverlapCountingRegistrar, OverlapExtraConfiguration])
@interface EnableOverlapImports {
}

@Import(OverlapCountingRegistrar)
trait DirectOverlapRegistrarTrait {
}

@EnableOverlapImports
class PartiallyOverlappingComposedImportSpec extends Specification implements GrailsUnitTest, DirectOverlapRegistrarTrait {

    void "partially overlapping composed @Import skips the duplicate registrar while still importing the new configuration"() {
        expect:
        applicationContext.getBeanNamesForType(OverlapRegistrarMarker).length == 1
        applicationContext.getBean('overlapExtra').toString() == 'extra'
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([])
@interface UseTestConfigs {
    @AliasFor(annotation = Import, attribute = 'value')
    Class<?>[] value() default []
}

@Configuration
class AliasForImportedConfiguration {

    @Bean
    StringBuilder aliasForGreeting() {
        new StringBuilder('aliased')
    }
}

@UseTestConfigs([AliasForImportedConfiguration])
class AliasForComposedImportSpec extends Specification implements GrailsUnitTest {

    void "a composed annotation using @AliasFor(annotation = Import) registers its target configuration"() {
        expect:
        applicationContext.getBean('aliasForGreeting').toString() == 'aliased'
    }
}

@Configuration
class ProfileGuardedTargetConfiguration {

    @Bean
    StringBuilder profileGuardedGreeting() {
        new StringBuilder('active-spec')
    }
}

@Profile('inactive-trait-profile')
@Import(ProfileGuardedTargetConfiguration)
trait InactiveProfileDeduplicationTrait {
}

@Import(ProfileGuardedTargetConfiguration)
class InactiveTraitDoesNotConsumeActiveImportSpec extends Specification implements GrailsUnitTest, InactiveProfileDeduplicationTrait {

    void "an inactive @Profile trait does not consume an import declared on the active spec"() {
        expect:
        applicationContext.getBean('profileGuardedGreeting').toString() == 'active-spec'
    }
}

class OrderInspectingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Map<String, Object> attrs = importingClassMetadata.getAnnotationAttributes(Order.name)
        String report = "${importingClassMetadata.hasAnnotation(Order.name)}:${attrs?.get('value')}".toString()
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue(report)
        registry.registerBeanDefinition('observedOrder', defn)
    }
}

@Import(OrderInspectingRegistrar)
class UnorderedSpecOrderMetadataSpec extends Specification implements GrailsUnitTest {

    void "an unordered spec exposes no fabricated @Order attribute to import callbacks"() {
        expect:
        applicationContext.getBean('observedOrder').toString() == 'false:null'
    }
}

@Order(42)
@Import(OrderInspectingRegistrar)
class ExplicitOrderSpecOrderMetadataSpec extends Specification implements GrailsUnitTest {

    void "a spec with an explicit @Order exposes its real order value to import callbacks"() {
        expect:
        applicationContext.getBean('observedOrder').toString() == 'true:42'
    }
}

@Configuration
class UnrelatedExtraConfiguration {

    @Bean
    StringBuilder extraMarker() { new StringBuilder('extra') }
}

@Order(-1)
@Configuration
class OrderedFlagConfiguration {

    @Bean
    StringBuilder flag() { new StringBuilder('flag') }
}

@Configuration
class FlagObserverConfiguration {

    @Bean
    @ConditionalOnBean(name = 'flag')
    StringBuilder observed() { new StringBuilder('observed') }
}

@Import(UnrelatedExtraConfiguration)
class DeferredConfigurationOrderPreservationSpec extends Specification implements GrailsUnitTest {

    @Override
    Set<Class<?>> getConfigurationClasses() {
        new LinkedHashSet<Class<?>>([FlagObserverConfiguration, OrderedFlagConfiguration])
    }

    void "deferred test configuration classes preserve @Order sorting when the spec also has @Import"() {
        expect:
        applicationContext.getBean('flag').toString() == 'flag'
        applicationContext.getBean('observed').toString() == 'observed'
    }
}

@Configuration
class MetaDefaultsConfiguration {

    @Bean
    StringBuilder marker() { new StringBuilder('defaults') }
}

@Configuration
class DirectCustomConfiguration {

    @Bean
    StringBuilder marker() { new StringBuilder('custom') }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(MetaDefaultsConfiguration)
@interface EnableMetaDefaults {
}

@EnableMetaDefaults
@Import(DirectCustomConfiguration)
class MetaImportBeforeDirectImportPrecedenceSpec extends Specification implements GrailsUnitTest {

    void "direct @Import wins over meta-annotated @Import on the same specification"() {
        expect:
        applicationContext.getBean('marker').toString() == 'custom'
    }
}

@ConfigurationProperties('marker.alpha')
class MarkerAlphaProps {
    String value = 'alpha'
}

@ConfigurationProperties('marker.beta')
class MarkerBetaProps {
    String value = 'beta'
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@EnableConfigurationProperties(MarkerAlphaProps)
@interface EnableAlphaPropsMarker {
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@EnableConfigurationProperties(MarkerBetaProps)
@interface EnableBetaPropsMarker {
}

@EnableAlphaPropsMarker
trait MarkerAlphaPropsTrait {
}

@EnableBetaPropsMarker
class MarkerOverComposedRegistrarMetadataSpec extends Specification implements GrailsUnitTest, MarkerAlphaPropsTrait {

    void "marker annotations without attributes preserve distinct intermediate composed registrar metadata"() {
        expect:
        applicationContext.getBean(MarkerAlphaProps).value == 'alpha'
        applicationContext.getBean(MarkerBetaProps).value == 'beta'
    }
}

class AttributedOverlapMarker {
}

class AttributedOverlapCountingRegistrar implements ImportBeanDefinitionRegistrar {

    private static int runs

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("attributedOverlapMarker${++runs}".toString(), new RootBeanDefinition(AttributedOverlapMarker))
    }
}

@Configuration
class AttributedOverlapExtraConfiguration {

    @Bean
    StringBuilder attributedOverlapExtra() { new StringBuilder('extra') }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([AttributedOverlapCountingRegistrar, AttributedOverlapExtraConfiguration])
@interface EnableAttributedOverlap {
    String label() default 'test'
}

@Import(AttributedOverlapCountingRegistrar)
trait DirectAttributedOverlapTrait {
}

@EnableAttributedOverlap
class AttributedComposedRegistrarOverlapSpec extends Specification implements GrailsUnitTest, DirectAttributedOverlapTrait {

    void "attributed composed annotation overlapping a trait's direct registrar import runs the registrar once"() {
        expect:
        applicationContext.getBeanNamesForType(AttributedOverlapMarker).length == 1
        applicationContext.getBean('attributedOverlapExtra').toString() == 'extra'
    }
}

class SameSpecOverlapMarker {
}

class SameSpecOverlapCountingRegistrar implements ImportBeanDefinitionRegistrar {

    private static int runs

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("sameSpecOverlapMarker${++runs}".toString(), new RootBeanDefinition(SameSpecOverlapMarker))
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([SameSpecOverlapCountingRegistrar, AttributedOverlapExtraConfiguration])
@interface EnableSameSpecAttributedOverlap {
    String label() default 'test'
}

@Import(SameSpecOverlapCountingRegistrar)
@EnableSameSpecAttributedOverlap
class SameSpecDirectAndComposedRegistrarOverlapSpec extends Specification implements GrailsUnitTest {

    void "direct and attributed composed registrar imports on the same spec run the registrar once"() {
        expect:
        applicationContext.getBeanNamesForType(SameSpecOverlapMarker).length == 1
        applicationContext.getBean('attributedOverlapExtra').toString() == 'extra'
    }
}

class DeepLeafMessageSource extends StaticMessageSource {
}

@Configuration
class DeepLeafMessageSourceConfiguration {

    @Bean
    DeepLeafMessageSource messageSource() { new DeepLeafMessageSource() }
}

@Configuration
@Import(DeepLeafMessageSourceConfiguration)
class DeepWrapper1Configuration {
}

class DeepWrapper1Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepWrapper1', new RootBeanDefinition(DeepWrapper1Configuration))
    }
}

@Configuration
@Import(DeepWrapper1Registrar)
class DeepWrapper2Configuration {
}

class DeepWrapper2Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepWrapper2', new RootBeanDefinition(DeepWrapper2Configuration))
    }
}

@Configuration
@Import(DeepWrapper2Registrar)
class DeepWrapper3Configuration {
}

class DeepWrapper3Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepWrapper3', new RootBeanDefinition(DeepWrapper3Configuration))
    }
}

@Import(DeepWrapper3Registrar)
class DeepRegistrarChainStandInSpec extends Specification implements GrailsUnitTest {

    void "a multi-hop registrar chain's leaf bean replaces a harness stand-in"() {
        expect:
        applicationContext.getBean('messageSource') instanceof DeepLeafMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

class NeverPresentBean {
}

@Configuration
class RegisterBeanGuardedConfigA {
    @Bean
    StringBuilder guardedA() { new StringBuilder('a') }
}

@Configuration
class RegisterBeanGuardedConfigB {
    @Bean
    StringBuilder guardedB() { new StringBuilder('b') }
}

@Configuration
class RegisterBeanGuardedConfigC {
    @Bean
    StringBuilder guardedC() { new StringBuilder('c') }
}

@Configuration
class RegisterBeanGuardedConfigD {
    @Bean
    StringBuilder guardedD() { new StringBuilder('d') }
}

@ConditionalOnBean(NeverPresentBean)
@Import(RegisterBeanGuardedConfigA)
trait RegisterBeanInactiveTrait1 {
}

@ConditionalOnBean(NeverPresentBean)
@Import(RegisterBeanGuardedConfigB)
trait RegisterBeanInactiveTrait2 {
}

@ConditionalOnBean(NeverPresentBean)
@Import(RegisterBeanGuardedConfigC)
trait RegisterBeanInactiveTrait3 {
}

@ConditionalOnBean(NeverPresentBean)
@Import(RegisterBeanGuardedConfigD)
class RegisterBeanConditionInactiveSourcesKeepAutoConfigSpec extends Specification
        implements GrailsUnitTest, RegisterBeanInactiveTrait1, RegisterBeanInactiveTrait2, RegisterBeanInactiveTrait3 {

    void "sources skipped by REGISTER_BEAN conditions do not suppress deferred framework auto-configurations"() {
        expect:
        !applicationContext.containsBean('guardedA')
        !applicationContext.containsBean('guardedB')
        !applicationContext.containsBean('guardedC')
        !applicationContext.containsBean('guardedD')
        applicationContext.containsBean('codecLookup')
    }
}

@Configuration
class RegisterBeanSharedTargetConfiguration {

    @Bean
    StringBuilder registerBeanSharedTarget() { new StringBuilder('active-spec-target') }
}

@ConditionalOnBean(NeverPresentBean)
@Import(RegisterBeanSharedTargetConfiguration)
trait RegisterBeanInactiveSharedImportTrait {
}

@Import(RegisterBeanSharedTargetConfiguration)
class RegisterBeanConditionTraitDoesNotConsumeActiveImportSpec extends Specification
        implements GrailsUnitTest, RegisterBeanInactiveSharedImportTrait {

    void "a trait skipped by a REGISTER_BEAN condition does not prevent an active spec from importing the same configuration"() {
        expect:
        applicationContext.getBean('registerBeanSharedTarget').toString() == 'active-spec-target'
    }
}

@Component
class ComponentBeanPostProcessorFixture implements BeanPostProcessor {
}

class ComponentBeanPostProcessorRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('componentPostProcessorFixture', new RootBeanDefinition(ComponentBeanPostProcessorFixture))
    }
}

@Import(ComponentBeanPostProcessorRegistrar)
class RegistrarComponentBeanPostProcessorTerminationSpec extends Specification implements GrailsUnitTest {

    void "a registrar-created @Component BeanPostProcessor does not loop configuration parsing"() {
        expect:
        applicationContext.getBean('componentPostProcessorFixture') instanceof ComponentBeanPostProcessorFixture
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'componentPostProcessorFixture')
    }
}

class LeafTypeLookupRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        String[] stringBeans = ((ConfigurableListableBeanFactory) registry).getBeanNamesForType(String)
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue("lookup-ok-${stringBeans.length}".toString())
        registry.registerBeanDefinition('leafTypeLookupResult', defn)
    }
}

@Configuration
@Import(LeafTypeLookupRegistrar)
class DeepTypeLookupLeafConfiguration {
}

class DeepTypeLookupWrapper1Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepTypeLookupWrapper1', new RootBeanDefinition(DeepTypeLookupLeafConfiguration))
    }
}

@Configuration
@Import(DeepTypeLookupWrapper1Registrar)
class DeepTypeLookupWrapper2Configuration {
}

class DeepTypeLookupWrapper2Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepTypeLookupWrapper2', new RootBeanDefinition(DeepTypeLookupWrapper2Configuration))
    }
}

@Configuration
@Import(DeepTypeLookupWrapper2Registrar)
class DeepTypeLookupWrapper3Configuration {
}

class DeepTypeLookupWrapper3Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('deepTypeLookupWrapper3', new RootBeanDefinition(DeepTypeLookupWrapper3Configuration))
    }
}

@Import(DeepTypeLookupWrapper3Registrar)
class DeepRegistrarChainTypeLookupSpec extends Specification implements GrailsUnitTest {

    void "a leaf registrar in a multi-level chain can call getBeanNamesForType without hitting virtual gate tails"() {
        expect:
        applicationContext.getBean('leafTypeLookupResult').toString().startsWith('lookup-ok-')
    }
}

class ProbeRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        Map<String, Object> attrs = metadata.getAnnotationAttributes(EnableProbe.name)
        String label = attrs ? (String) attrs.label : 'direct'
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue(label)
        registry.registerBeanDefinition('probeResult', defn)
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(ProbeRegistrar)
@interface EnableProbe {
    String label() default 'default'
}

@ConditionalOnBean(NeverPresentBean)
@Import(ProbeRegistrar)
trait InactiveDirectProbeTrait {
}

@EnableProbe(label = 'current')
class InactiveTraitDoesNotConsumeComposedRegistrarSpec extends Specification
        implements GrailsUnitTest, InactiveDirectProbeTrait {

    void "an inactive trait's direct registrar import does not consume an active spec's composed registrar import"() {
        expect:
        applicationContext.getBean('probeResult').toString() == 'current'
    }
}

@Configuration
class SiblingDefaultsConfiguration {

    @Bean
    StringBuilder siblingMarker() { new StringBuilder('defaults') }
}

@Configuration
class SiblingOverridesConfiguration {

    @Bean
    StringBuilder siblingMarker() { new StringBuilder('overrides') }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(SiblingDefaultsConfiguration)
@interface UseSiblingDefaults {
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(SiblingOverridesConfiguration)
@interface UseSiblingOverrides {
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@UseSiblingOverrides
@interface SiblingOverridesWrapper {
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@UseSiblingDefaults
@SiblingOverridesWrapper
@interface CombinedSiblingImports {
}

@CombinedSiblingImports
class SiblingComposedImportOrderSpec extends Specification implements GrailsUnitTest {

    void "later deeper sibling meta-annotation wins over earlier shallower sibling meta-annotation"() {
        expect:
        applicationContext.getBean('siblingMarker').toString() == 'overrides'
    }
}

class EnvironmentCtorRegistrar implements ImportBeanDefinitionRegistrar {

    private final Environment environment

    EnvironmentCtorRegistrar(Environment environment) {
        this.environment = environment
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue(environment != null ? 'env-injected' : 'missing')
        registry.registerBeanDefinition('ctorRegistrarBean', defn)
    }
}

@Import(EnvironmentCtorRegistrar)
class RegistrarConstructorInjectionSpec extends Specification implements GrailsUnitTest {

    void "an imported registrar with a Spring-supported Environment constructor is instantiated cleanly"() {
        expect:
        applicationContext.getBean('ctorRegistrarBean').toString() == 'env-injected'
    }
}

class ImportAwareBeanRegistrar implements BeanRegistrar, ImportAware {

    private AnnotationMetadata importMetadata

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        this.importMetadata = importMetadata
    }

    @Override
    void register(BeanRegistry registry, Environment env) {
        String className = importMetadata.className
        registry.registerBean('awareBeanRegistrarResult', StringBuilder) { spec ->
            spec.supplier { new StringBuilder(className) }
        }
    }
}

@Import(ImportAwareBeanRegistrar)
class ImportAwareBeanRegistrarSpec extends Specification implements GrailsUnitTest {

    void "an imported BeanRegistrar implementing ImportAware receives setImportMetadata before register"() {
        expect:
        applicationContext.getBean('awareBeanRegistrarResult').toString() == ImportAwareBeanRegistrarSpec.name
    }
}

class ProfileDeduplicatedMarker {
}

class ProfileDeduplicatedMarkerRegistrar implements ImportBeanDefinitionRegistrar {

    private static int count

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("profileDedupMarker${++count}".toString(), new RootBeanDefinition(ProfileDeduplicatedMarker))
    }
}

class ProfileDeduplicatedSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [ProfileDeduplicatedMarkerRegistrar.name] as String[]
    }
}

@Profile('!never-active-profile')
@Import(ProfileDeduplicatedSelector)
trait ActiveProfileSelectorTrait {
}

@Import(ProfileDeduplicatedSelector)
class ActiveProfileSharedSelectorSpec extends Specification implements GrailsUnitTest, ActiveProfileSelectorTrait {

    void "an active @Profile trait and spec sharing an ImportSelector run the selector once"() {
        expect:
        applicationContext.getBeanNamesForType(ProfileDeduplicatedMarker).length == 1
    }
}

class DirectFirstOrderRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue('first')
        registry.registerBeanDefinition('directVsSelectorMarker', defn)
    }
}

class SelectorSecondOrderRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuffer)
        defn.constructorArgumentValues.addGenericArgumentValue('second')
        registry.registerBeanDefinition('directVsSelectorMarker', defn)
    }
}

class SecondOrderRegistrarSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [SelectorSecondOrderRegistrar.name] as String[]
    }
}

@Import([DirectFirstOrderRegistrar, SecondOrderRegistrarSelector])
class DirectRegistrarBeforeSelectorRegistrarSpec extends Specification implements GrailsUnitTest {

    void "a direct registrar runs before a later selector-produced registrar so the later registrar wins"() {
        expect:
        applicationContext.getBean('directVsSelectorMarker') instanceof StringBuffer
        applicationContext.getBean('directVsSelectorMarker').toString() == 'second'
    }
}

class PhaseBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment env) {
        registry.registerBean('phaseMarker', StringBuffer) { spec ->
            spec.supplier { new StringBuffer('bean-registrar') }
        }
    }
}

class PhaseImportBeanDefinitionRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue('import-registrar')
        registry.registerBeanDefinition('phaseMarker', defn)
    }
}

@Import([PhaseBeanRegistrar, PhaseImportBeanDefinitionRegistrar])
class MixedRegistrarRegistrationPhasesSpec extends Specification implements GrailsUnitTest {

    void "ImportBeanDefinitionRegistrar runs in an earlier phase than BeanRegistrar so BeanRegistrar wins"() {
        expect:
        applicationContext.getBean('phaseMarker') instanceof StringBuffer
        applicationContext.getBean('phaseMarker').toString() == 'bean-registrar'
    }
}

class SpecialAnnotatedBppMessageSource extends StaticMessageSource {
}

class SpecialMessageSourceRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('messageSource', new RootBeanDefinition(SpecialAnnotatedBppMessageSource))
    }
}

@Component
@Import(SpecialMessageSourceRegistrar)
class AnnotatedBppWithImport implements BeanPostProcessor {
}

class AnnotatedBppWrapperRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('annotatedBppWithImport', new AnnotatedGenericBeanDefinition(AnnotatedBppWithImport))
    }
}

@Import(AnnotatedBppWrapperRegistrar)
class AnnotatedBeanPostProcessorImportStandInSpec extends Specification implements GrailsUnitTest {

    void "an AnnotatedGenericBeanDefinition BeanPostProcessor with @Import is parsed before test definitions finalize"() {
        expect:
        applicationContext.getBean('messageSource') instanceof SpecialAnnotatedBppMessageSource
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'messageSource')
    }
}

@Configuration
class RepeatableDefaultsConfiguration {

    @Bean
    StringBuilder repeatableMarker() { new StringBuilder('defaults') }
}

@Configuration
class RepeatableExtraConfiguration {

    @Bean
    StringBuilder repeatableExtra() { new StringBuilder('extra') }
}

@Configuration
class RepeatableCustomConfiguration {

    @Bean
    StringBuilder repeatableMarker() { new StringBuilder('custom') }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@interface RepeatableUses {
    RepeatableUse[] value()
}

@Repeatable(RepeatableUses)
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import([])
@interface RepeatableUse {
    @AliasFor(annotation = Import, attribute = 'value')
    Class<?>[] value() default []
}

@RepeatableUse(RepeatableDefaultsConfiguration)
@RepeatableUse(RepeatableExtraConfiguration)
@Import(RepeatableCustomConfiguration)
class RepeatableComposedImportPrecedenceSpec extends Specification implements GrailsUnitTest {

    void "a specification's direct @Import wins over repeatable composed @Import annotations"() {
        expect:
        applicationContext.getBean('repeatableMarker').toString() == 'custom'
        applicationContext.getBean('repeatableExtra').toString() == 'extra'
    }
}

class AwareOrderCheckingRegistrar implements ImportBeanDefinitionRegistrar, BeanFactoryAware, EnvironmentAware {

    private BeanFactory beanFactory
    private String observedOrder

    @Override
    void setBeanFactory(BeanFactory beanFactory) {
        this.beanFactory = beanFactory
    }

    @Override
    void setEnvironment(Environment environment) {
        if (this.beanFactory == null) {
            throw new NullPointerException('BeanFactoryAware must run before EnvironmentAware')
        }
        this.observedOrder = 'beanFactory-before-environment'
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue(observedOrder)
        registry.registerBeanDefinition('awareOrderResult', defn)
    }
}

@Import(AwareOrderCheckingRegistrar)
class RegistrarAwareCallbackOrderSpec extends Specification implements GrailsUnitTest {

    void "BeanFactoryAware runs before EnvironmentAware on imported registrars"() {
        expect:
        applicationContext.getBean('awareOrderResult').toString() == 'beanFactory-before-environment'
    }
}

class DualSelectorTargetRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue('from-selector')
        registry.registerBeanDefinition('dualSelectorResult', defn)
    }
}

class DualSelectorAndImportRegistrar implements ImportSelector, ImportBeanDefinitionRegistrar {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DualSelectorTargetRegistrar.name] as String[]
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        // should not be invoked because ImportSelector takes precedence over ImportBeanDefinitionRegistrar
    }
}

class DualBeanRegistrarAndImportRegistrar implements BeanRegistrar, ImportBeanDefinitionRegistrar {

    @Override
    void register(BeanRegistry registry, Environment env) {
        registry.registerBean('dualRegistrarResult', StringBuilder) { spec ->
            spec.supplier { new StringBuilder('from-bean-registrar') }
        }
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue('from-import-registrar')
        registry.registerBeanDefinition('dualRegistrarResult', defn)
    }
}

@Import([DualSelectorAndImportRegistrar, DualBeanRegistrarAndImportRegistrar])
class MultiInterfaceCallbackPrecedenceSpec extends Specification implements GrailsUnitTest {

    void "callback dispatch follows Spring precedence: ImportSelector > BeanRegistrar > ImportBeanDefinitionRegistrar"() {
        expect:
        applicationContext.getBean('dualSelectorResult').toString() == 'from-selector'
        applicationContext.getBean('dualRegistrarResult').toString() == 'from-bean-registrar'
    }
}

class ConditionalMissingBeanSelectorMarker {
}

class ConditionalMissingBeanSelectorRegistrar implements ImportBeanDefinitionRegistrar {

    private static int count

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("condMissingSelMarker${++count}".toString(), new RootBeanDefinition(ConditionalMissingBeanSelectorMarker))
    }
}

class ConditionalMissingBeanMarkerSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [ConditionalMissingBeanSelectorRegistrar.name] as String[]
    }
}

@ConditionalOnMissingBean(name = 'unrelatedMissingBeanForSelector')
@Import(ConditionalMissingBeanMarkerSelector)
trait ActiveConditionalOnMissingBeanSelectorTrait {
}

@Import(ConditionalMissingBeanMarkerSelector)
class ActiveConditionalOnMissingBeanSharedSelectorSpec extends Specification
        implements GrailsUnitTest, ActiveConditionalOnMissingBeanSelectorTrait {

    void "an active @ConditionalOnMissingBean trait and spec sharing an ImportSelector run the selector's registrar once"() {
        expect:
        applicationContext.getBeanNamesForType(ConditionalMissingBeanSelectorMarker).length == 1
    }
}

class LaterConditionalDirectMarker {
}

class LaterConditionalCountingImportRegistrar implements ImportBeanDefinitionRegistrar {

    private static int count

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("laterCondImportMarker${++count}".toString(), new RootBeanDefinition(LaterConditionalDirectMarker))
    }
}

class LaterConditionalBeanMarker {
}

class LaterConditionalCountingBeanRegistrar implements BeanRegistrar {

    private static int count

    @Override
    void register(BeanRegistry registry, Environment env) {
        registry.registerBean("laterCondBeanMarker${++count}".toString(), LaterConditionalBeanMarker)
    }
}

@Import([LaterConditionalCountingImportRegistrar, LaterConditionalCountingBeanRegistrar])
trait UnconditionalDirectRegistrarsTrait {
}

@ConditionalOnMissingBean(name = 'unrelatedMissingBeanForLaterSpec')
@Import([LaterConditionalCountingImportRegistrar, LaterConditionalCountingBeanRegistrar])
class LaterConditionalSourceDeduplicatesClaimedRegistrarsSpec extends Specification
        implements GrailsUnitTest, UnconditionalDirectRegistrarsTrait {

    @Configuration
    static class ConsumerConfig {
        @Bean
        String checkMarkers(LaterConditionalDirectMarker directMarker, LaterConditionalBeanMarker beanMarker) {
            "${directMarker != null}:${beanMarker != null}"
        }
    }

    void "a later conditional spec does not re-run registrars already claimed by an earlier unconditional trait"() {
        expect:
        applicationContext.getBean('checkMarkers') == 'true:true'
        applicationContext.getBeanNamesForType(LaterConditionalDirectMarker).length == 1
        applicationContext.getBeanNamesForType(LaterConditionalBeanMarker).length == 1
    }
}

class DynamicFlagSetterRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('dynamicConditionFlag', new RootBeanDefinition(String))
    }
}

class NoDynamicFlagCondition implements Condition {

    @Override
    boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        !context.registry.containsBeanDefinition('dynamicConditionFlag')
    }
}

class DynamicConditionImportMarker {
}

class DynamicConditionImportRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('dynamicCondImportMarker', new RootBeanDefinition(DynamicConditionImportMarker))
    }
}

class DynamicConditionBeanMarker {
}

class DynamicConditionBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment env) {
        registry.registerBean('dynamicCondBeanMarker', DynamicConditionBeanMarker)
    }
}

class DynamicConditionSelectorMarker {
}

class DynamicConditionSelectorRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('dynamicCondSelectorMarker', new RootBeanDefinition(DynamicConditionSelectorMarker))
    }
}

class DynamicConditionSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DynamicConditionSelectorRegistrar.name] as String[]
    }
}

@Import(DynamicFlagSetterRegistrar)
trait DynamicFlagSetterTrait {
}

@Conditional(NoDynamicFlagCondition)
@Import([DynamicConditionImportRegistrar, DynamicConditionBeanRegistrar, DynamicConditionSelector])
trait DynamicConditionFlippedTrait {
}

@Import([DynamicConditionImportRegistrar, DynamicConditionBeanRegistrar, DynamicConditionSelector])
class OrdinaryConditionChangingAtRegisterBeanSpec extends Specification
        implements GrailsUnitTest, DynamicFlagSetterTrait, DynamicConditionFlippedTrait {

    void "an ordinary Condition that matches at parse time and fails at registration does not suppress the spec's imports"() {
        expect:
        applicationContext.getBean(DynamicConditionImportMarker) != null
        applicationContext.getBean(DynamicConditionBeanMarker) != null
        applicationContext.getBean(DynamicConditionSelectorMarker) != null
    }
}

class DefaultResourceLoaderBeanRegistrar implements BeanRegistrar, ResourceLoaderAware {

    private ResourceLoader loader = new DefaultResourceLoader()

    @Override
    void setResourceLoader(ResourceLoader resourceLoader) {
        this.loader = resourceLoader
    }

    @Override
    void register(BeanRegistry registry, Environment env) {
        String description = loader.getResource('classpath:nonexistent').description
        registry.registerBean('defaultLoaderBeanRegistrarResult', StringBuilder) { spec ->
            spec.supplier { new StringBuilder(description) }
        }
    }
}

@ConditionalOnBean(NeverPresentBean)
@Import(DefaultResourceLoaderBeanRegistrar)
trait InactiveBeanRegistrarResourceLoaderTrait {
}

@Import(DefaultResourceLoaderBeanRegistrar)
class OverlappingBeanRegistrarKeepsDefaultResourceLoaderSpec extends Specification
        implements GrailsUnitTest, InactiveBeanRegistrarResourceLoaderTrait {

    void "an overlapping BeanRegistrar delegate does not overwrite a default ResourceLoader with null"() {
        expect:
        applicationContext.getBean('defaultLoaderBeanRegistrarResult').toString().contains('nonexistent')
    }
}

class LoadMemberImportedSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        importingClassMetadata.memberClassNames.findAll { String name -> name.endsWith('$Imported') } as String[]
    }
}

@Import(LoadMemberImportedSelector)
class SelectorReadsMemberClassNamesSpec extends Specification implements GrailsUnitTest {

    static class Imported {
        @Bean
        StringBuilder memberImportedNamed() { new StringBuilder('from-member') }
    }

    @Configuration
    static class ConsumerConfig {
        @Bean
        String consumeMember(StringBuilder memberImportedNamed) {
            memberImportedNamed.toString()
        }
    }

    void "an ImportSelector receives the declaring spec's real memberClassNames"() {
        expect:
        applicationContext.getBean('consumeMember') == 'from-member'
    }
}

@Configuration
class MultiHopFromImportConfig {

    @Bean
    StringBuffer multiHopNamed() { new StringBuffer('from-import') }
}

class MultiHopAddConfigRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('multiHopFromImportConfig', new RootBeanDefinition(MultiHopFromImportConfig))
    }
}

@Configuration
@Import(MultiHopAddConfigRegistrar)
class MultiHopWrapperConfig {
}

class MultiHopAddWrapperRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('multiHopWrapperConfig', new RootBeanDefinition(MultiHopWrapperConfig))
    }
}

@Import(MultiHopAddWrapperRegistrar)
class MultiHopImportedRegistrarBeforeNestedConfigSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class NestedOwnConfig {
        @Bean
        StringBuilder multiHopNamed() { new StringBuilder('from-nested') }

        @Bean
        String processMultiHop(StringBuilder multiHopNamed) {
            multiHopNamed.toString()
        }
    }

    void "a multi-hop registrar chain from @Import completes before the test's own nested configuration"() {
        expect:
        applicationContext.getBean('multiHopNamed') instanceof StringBuilder
        applicationContext.getBean('processMultiHop') == 'from-nested'
    }
}

@Configuration
class ConflictingFromImportConfig {

    @Bean
    StringBuffer ownOverlapNamed() { new StringBuffer('from-import') }
}

class SelectNestedOwnConfigSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [NestedConfigReachedViaSelectorSpec.OwnConfig.name] as String[]
    }
}

@Import([SelectNestedOwnConfigSelector, ConflictingFromImportConfig])
class NestedConfigReachedViaSelectorSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class OwnConfig {
        @Bean
        StringBuilder ownOverlapNamed() { new StringBuilder('from-nested') }

        @Bean
        String processOwn(StringBuilder ownOverlapNamed) {
            ownOverlapNamed.toString()
        }
    }

    void "a nested @Configuration also returned by an ImportSelector retains its override precedence over imported configs"() {
        expect:
        applicationContext.getBean('ownOverlapNamed') instanceof StringBuilder
        applicationContext.getBean('processOwn') == 'from-nested'
        applicationContext.getBeanNamesForType(OwnConfig).length == 1
    }
}

@Configuration
class ConflictingAwareFromImportConfig {

    @Bean
    StringBuffer ownAwareNamed() { new StringBuffer('from-import') }
}

@Import([NestedImportAwareConfigPrecedenceSpec.OwnAwareConfig, ConflictingAwareFromImportConfig])
class NestedImportAwareConfigPrecedenceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class OwnAwareConfig implements ImportAware {
        AnnotationMetadata capturedMetadata

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.capturedMetadata = importMetadata
        }

        @Bean
        StringBuilder ownAwareNamed() { new StringBuilder('from-nested-aware') }

        @Bean
        String processOwnAware(StringBuilder ownAwareNamed) {
            "${ownAwareNamed}:${capturedMetadata?.className}"
        }
    }

    void "a directly imported ImportAware nested @Configuration keeps nested override precedence, receives metadata, and has one instance"() {
        expect:
        applicationContext.getBean('ownAwareNamed') instanceof StringBuilder
        applicationContext.getBean('processOwnAware') == "from-nested-aware:${NestedImportAwareConfigPrecedenceSpec.name}"
        applicationContext.getBeanNamesForType(OwnAwareConfig).length == 1
    }
}

// --- Regression coverage for shared selector execution count, custom DeferredImportSelector.Group,
//     and fallback ordering when a conditional trait is skipped ---

class CountingSelectorBean {
}

class CountingSelectorRegistrar implements ImportBeanDefinitionRegistrar {

    private static final AtomicInteger REG_COUNT = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("countingSelBean${REG_COUNT.incrementAndGet()}".toString(),
                new RootBeanDefinition(CountingSelectorBean))
    }
}

class CountingActiveProfileSelector implements ImportSelector {

    static final AtomicInteger CALLS = new AtomicInteger()

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        CALLS.incrementAndGet()
        [CountingSelectorRegistrar.name] as String[]
    }
}

@Profile('!never-active-counting')
@Import(CountingActiveProfileSelector)
trait CountingActiveProfileSelectorTrait {
}

@Import(CountingActiveProfileSelector)
class SharedSelectorRunsOnceWithActiveProfileSpec extends Specification
        implements GrailsUnitTest, CountingActiveProfileSelectorTrait {

    void "a shared ImportSelector on an active @Profile trait and spec executes selectImports once"() {
        expect:
        applicationContext.getBeanNamesForType(CountingSelectorBean).length == 1
        CountingActiveProfileSelector.CALLS.get() == 1
    }
}

class CountingMissingBeanSelectorBean {
}

class CountingMissingBeanSelectorRegistrar implements ImportBeanDefinitionRegistrar {

    private static final AtomicInteger REG_COUNT = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("countingMissingSelBean${REG_COUNT.incrementAndGet()}".toString(),
                new RootBeanDefinition(CountingMissingBeanSelectorBean))
    }
}

class CountingMissingBeanSelector implements ImportSelector {

    static final AtomicInteger CALLS = new AtomicInteger()

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        CALLS.incrementAndGet()
        [CountingMissingBeanSelectorRegistrar.name] as String[]
    }
}

@ConditionalOnMissingBean(name = 'unrelatedMissingBeanCountingSel')
@Import(CountingMissingBeanSelector)
trait CountingMissingBeanSelectorTrait {
}

@Import(CountingMissingBeanSelector)
class SharedSelectorRunsOnceWithConditionalOnMissingBeanSpec extends Specification
        implements GrailsUnitTest, CountingMissingBeanSelectorTrait {

    void "a shared ImportSelector on an active @ConditionalOnMissingBean trait and spec executes selectImports once"() {
        expect:
        applicationContext.getBeanNamesForType(CountingMissingBeanSelectorBean).length == 1
        CountingMissingBeanSelector.CALLS.get() == 1
    }
}

class GroupedDeferredMarker {
}

class GroupedDeferredRegistrar implements ImportBeanDefinitionRegistrar {

    private static final AtomicInteger REG_COUNT = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition("groupedDeferredMarker${REG_COUNT.incrementAndGet()}".toString(),
                new RootBeanDefinition(GroupedDeferredMarker))
    }
}

class SharedGroupedDeferredSelector implements DeferredImportSelector {

    static final AtomicInteger GROUP_PROCESS_CALLS = new AtomicInteger()

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [GroupedDeferredRegistrar.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        SharedGroup
    }

    static class SharedGroup implements DeferredImportSelector.Group {

        private final List<DeferredImportSelector.Group.Entry> entries = []

        @Override
        void process(AnnotationMetadata metadata, DeferredImportSelector selector) {
            GROUP_PROCESS_CALLS.incrementAndGet()
            for (String name : selector.selectImports(metadata)) {
                entries.add(new DeferredImportSelector.Group.Entry(metadata, name))
            }
        }

        @Override
        Iterable<DeferredImportSelector.Group.Entry> selectImports() {
            entries
        }
    }
}

@ConditionalOnMissingBean(name = 'unrelatedMissingBeanGroupedDeferred')
@Import(SharedGroupedDeferredSelector)
trait ActiveConditionalGroupedDeferredTrait {
}

@Import(SharedGroupedDeferredSelector)
class SharedGroupedDeferredSelectorRunsOnceSpec extends Specification
        implements GrailsUnitTest, ActiveConditionalGroupedDeferredTrait {

    void "a shared DeferredImportSelector with a custom Group runs once when an active conditional trait and spec both import it"() {
        expect:
        applicationContext.getBeanNamesForType(GroupedDeferredMarker).length == 1
        SharedGroupedDeferredSelector.GROUP_PROCESS_CALLS.get() == 1
    }
}

@Configuration
class FallbackDefaultNamedConfig {

    @Bean
    StringBuilder fallbackOrderedNamed() { new StringBuilder('from-shared-selector') }
}

@Configuration
class FallbackCustomNamedConfig {

    @Bean
    StringBuffer fallbackOrderedNamed() { new StringBuffer('from-later-sibling') }
}

class FallbackOrderedSharedSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [FallbackDefaultNamedConfig.name] as String[]
    }
}

@ConditionalOnBean(name = 'missingForFallbackOrderedSelector')
@Import(FallbackOrderedSharedSelector)
trait SkippedFallbackOrderedSelectorTrait {
}

@Import([FallbackOrderedSharedSelector, FallbackCustomNamedConfig])
class SkippedTraitFallbackPreservesSiblingDeclarationOrderSpec extends Specification
        implements GrailsUnitTest, SkippedFallbackOrderedSelectorTrait {

    void "when a skipped conditional trait defers a shared selector to the spec, later sibling imports still override it"() {
        expect:
        applicationContext.getBean('fallbackOrderedNamed') instanceof StringBuffer
        applicationContext.getBean('fallbackOrderedNamed').toString() == 'from-later-sibling'
    }
}

// --- Regression coverage for DeferredImportSelector reaching nested @Configuration and Own with @Import ---

@Configuration
class DeferredConflictingFromImportConfig {

    @Bean
    StringBuffer deferredOwnNamed() { new StringBuffer('from-import') }
}

class DeferredSelectNestedOwnSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [NestedConfigReachedViaDeferredSelectorSpec.OwnConfig.name] as String[]
    }
}

class OwnConfigCountingImportRegistrar implements ImportBeanDefinitionRegistrar {

    static final AtomicInteger CALLS = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        CALLS.incrementAndGet()
        registry.registerBeanDefinition("ownImportedMarker${CALLS.get()}".toString(), new RootBeanDefinition(String))
    }
}

@Import([DeferredSelectNestedOwnSelector, DeferredConflictingFromImportConfig])
class NestedConfigReachedViaDeferredSelectorSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(OwnConfigCountingImportRegistrar)
    static class OwnConfig {

        @Bean
        StringBuilder deferredOwnNamed() { new StringBuilder('from-nested-deferred') }

        @Bean
        String processDeferredOwn(StringBuilder deferredOwnNamed) {
            deferredOwnNamed.toString()
        }
    }

    void "a nested @Configuration returned by a DeferredImportSelector retains nested override precedence and runs its own @Import once"() {
        expect:
        applicationContext.getBean('deferredOwnNamed') instanceof StringBuilder
        applicationContext.getBean('processDeferredOwn') == 'from-nested-deferred'
        applicationContext.getBeanNamesForType(OwnConfig).length == 1
        OwnConfigCountingImportRegistrar.CALLS.get() == 1
    }
}

// --- Regression coverage for Wrapper @Configuration @Import(Spec.Own) ---

class WrapperOwnMarker {
}

@Configuration
@Import(WrapperImportingNestedConfigSpec.Own)
class WrapperImportingOwnConfig {
}

@Import(WrapperImportingOwnConfig)
class WrapperImportingNestedConfigSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own {

        @Bean
        WrapperOwnMarker wrapperOwnMarker() { new WrapperOwnMarker() }
    }

    @Configuration
    static class Consumer {

        @Bean
        String wrapperOwnResult(WrapperOwnMarker wrapperOwnMarker) {
            wrapperOwnMarker != null ? 'ok' : 'missing'
        }
    }

    void "a wrapper @Configuration importing a nested test @Configuration preserves the nested configuration's @Bean methods"() {
        expect:
        applicationContext.getBean('wrapperOwnResult') == 'ok'
        applicationContext.getBeanNamesForType(Own).length == 1
    }
}

// --- Regression coverage for skipped conditional trait + active spec sharing DeferredImportSelector returning Spec.Own ---

class SkippedDeferredOwnMarker {
}

class SharedDeferredReturningOwnSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [SkippedDeferredSelectorNestedBeansSpec.Own.name] as String[]
    }
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@interface TestImportKey {
    String value()
}

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@interface TestEnableFlag {
    String value()
}

@ConditionalOnBean(name = 'missingForSkippedDeferredOwn')
@TestImportKey('skipped-trait')
@Import(SharedDeferredReturningOwnSelector)
trait SkippedDeferredOwnTrait {
}

@TestImportKey('active-spec')
@Import(SharedDeferredReturningOwnSelector)
class SkippedDeferredSelectorNestedBeansSpec extends Specification
        implements GrailsUnitTest, SkippedDeferredOwnTrait {

    @Configuration
    static class Own implements ImportAware {

        String capturedKey

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.capturedKey = importMetadata.getAnnotationAttributes(TestImportKey.name)?.get('value') as String
        }

        @Bean
        SkippedDeferredOwnMarker skippedDeferredOwnMarker() { new SkippedDeferredOwnMarker() }
    }

    @Configuration
    static class Consumer {

        @Bean
        String skippedDeferredResult(SkippedDeferredOwnMarker skippedDeferredOwnMarker, Own own) {
            "${skippedDeferredOwnMarker != null}:${own.capturedKey}"
        }
    }

    void "a skipped conditional trait sharing a DeferredImportSelector that returns a nested config still registers nested beans with spec metadata"() {
        expect:
        applicationContext.getBean('skippedDeferredResult') == 'true:active-spec'
        applicationContext.getBeanNamesForType(Own).length == 1
    }
}

// --- Regression coverage for conditional selector exclusionFilter scoping ---

class EarlierSiblingMarker {
}

@Configuration
class NeededSiblingConfig {

    @Bean
    EarlierSiblingMarker earlierSiblingMarker() { new EarlierSiblingMarker() }
}

class ExcludingEarlierSiblingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        new String[0]
    }

    @Override
    Predicate<String> getExclusionFilter() {
        { String className -> className == NeededSiblingConfig.name } as Predicate<String>
    }
}

@Profile('!never-sibling-exclusion')
@Import([NeededSiblingConfig, ExcludingEarlierSiblingSelector])
class ActiveProfileSelectorExclusionFilterScopingSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Consumer {

        @Bean
        String checkSibling(EarlierSiblingMarker marker) {
            marker != null ? 'present' : 'missing'
        }
    }

    void "an active @Profile selector's exclusionFilter does not remove an earlier explicit sibling import"() {
        expect:
        applicationContext.getBean('checkSibling') == 'present'
    }
}

@ConditionalOnMissingBean(name = 'unrelatedMissingForSiblingExclusion')
@Import([NeededSiblingConfig, ExcludingEarlierSiblingSelector])
class ConditionalOnMissingBeanSelectorExclusionFilterScopingSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Consumer {

        @Bean
        String checkSibling(EarlierSiblingMarker marker) {
            marker != null ? 'present' : 'missing'
        }
    }

    void "a @ConditionalOnMissingBean selector's exclusionFilter does not remove an earlier explicit sibling import"() {
        expect:
        applicationContext.getBean('checkSibling') == 'present'
    }
}

// --- Regression coverage for nested selector exclusionFilter propagating to transitive configuration imports ---

class TransitiveExclusionMarker {

    final String origin

    TransitiveExclusionMarker(String origin) {
        this.origin = origin
    }
}

@Configuration
class ExcludedLeafConfig {

    @Bean
    TransitiveExclusionMarker leafMarker() { new TransitiveExclusionMarker('leaf') }
}

class LeafImportingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [ExcludedLeafConfig.name] as String[]
    }
}

@Configuration
@Import(LeafImportingSelector)
class BundleImportingLeafSelectorConfig {
}

class InnerExcludingLeafSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [BundleImportingLeafSelectorConfig.name] as String[]
    }

    @Override
    Predicate<String> getExclusionFilter() {
        { String className -> className == ExcludedLeafConfig.name } as Predicate<String>
    }
}

class OuterDelegatingToInnerSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [InnerExcludingLeafSelector.name] as String[]
    }
}

@Profile('!never-nested-exclusion')
@Import(OuterDelegatingToInnerSelector)
class NestedSelectorExclusionFilterTransitiveSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class OwnMarkerConfig {

        @Bean
        TransitiveExclusionMarker ownMarker() { new TransitiveExclusionMarker('own') }

        @Bean
        String checkSingleMarker(TransitiveExclusionMarker marker) {
            marker.origin
        }
    }

    void "a nested selector's exclusionFilter still applies to transitive imports of a selected configuration"() {
        expect:
        applicationContext.getBean('checkSingleMarker') == 'own'
        applicationContext.getBeanNamesForType(TransitiveExclusionMarker).length == 1
    }
}

@ConditionalOnMissingBean(name = 'unrelatedMissingForNestedExclusion')
@Import(OuterDelegatingToInnerSelector)
class ConditionalNestedSelectorExclusionFilterTransitiveSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class OwnMarkerConfig {

        @Bean
        TransitiveExclusionMarker ownMarker() { new TransitiveExclusionMarker('own') }

        @Bean
        String checkSingleMarker(TransitiveExclusionMarker marker) {
            marker.origin
        }
    }

    void "a nested selector's exclusionFilter under @ConditionalOnMissingBean applies to transitive configuration imports"() {
        expect:
        applicationContext.getBean('checkSingleMarker') == 'own'
        applicationContext.getBeanNamesForType(TransitiveExclusionMarker).length == 1
    }
}

// --- Regression coverage for imported nested @Configuration that also implements BeanRegistrar / ImportSelector ---

class DualCallbackMarker {

    final String detail

    DualCallbackMarker(String detail) {
        this.detail = detail
    }
}

@TestImportKey('dual-bean-registrar')
@Import(NestedConfigImplementingBeanRegistrarSpec.Own)
class NestedConfigImplementingBeanRegistrarSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own implements BeanRegistrar, ImportAware {

        private AnnotationMetadata importMetadata

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.importMetadata = importMetadata
        }

        @Override
        void register(BeanRegistry registry, Environment env) {
            String key = importMetadata?.getAnnotationAttributes(TestImportKey.name)?.get('value') as String
            registry.registerBean('dualRegistrarMarker', DualCallbackMarker) { spec ->
                spec.supplier { new DualCallbackMarker(key) }
            }
        }

        @Bean
        String ownConfigMethod() { 'from-own-bean-method' }
    }

    @Configuration
    static class Consumer {

        @Bean
        String checkDual(DualCallbackMarker marker, String ownConfigMethod) {
            "${marker.detail}:${ownConfigMethod}"
        }
    }

    void "a nested @Configuration that also implements BeanRegistrar and ImportAware executes both its registrar and its @Bean methods"() {
        expect:
        applicationContext.getBean('checkDual') == 'dual-bean-registrar:from-own-bean-method'
    }
}

class DualSelectorProducedRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        String key = metadata.getAnnotationAttributes(TestImportKey.name)?.get('value') as String
        RootBeanDefinition defn = new RootBeanDefinition(DualCallbackMarker)
        defn.constructorArgumentValues.addGenericArgumentValue(key)
        registry.registerBeanDefinition('dualSelectorMarker', defn)
    }
}

@TestImportKey('dual-import-selector')
@Import(NestedConfigImplementingImportSelectorSpec.Own)
class NestedConfigImplementingImportSelectorSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own implements ImportSelector {

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            [DualSelectorProducedRegistrar.name] as String[]
        }

        @Bean
        String ownSelectorConfigMethod() { 'from-selector-own-bean' }
    }

    @Configuration
    static class Consumer {

        @Bean
        String checkDualSelector(DualCallbackMarker marker, String ownSelectorConfigMethod) {
            "${marker.detail}:${ownSelectorConfigMethod}"
        }
    }

    void "a nested @Configuration that also implements ImportSelector executes both selectImports and its @Bean methods"() {
        expect:
        applicationContext.getBean('checkDualSelector') == 'dual-import-selector:from-selector-own-bean'
    }
}

// --- Regression coverage for EnvironmentAware before ImportAware and single ImportAware invocation ---

@TestImportKey('spec-env-aware')
@Import(EnvironmentAwareBeforeImportAwareSpec.Own)
class EnvironmentAwareBeforeImportAwareSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own implements EnvironmentAware, ImportAware {

        private Environment environment
        final AtomicInteger importMetadataCalls = new AtomicInteger()
        String observedAtImportMetadata

        @Override
        void setEnvironment(Environment environment) {
            this.environment = environment
        }

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            importMetadataCalls.incrementAndGet()
            if (environment == null) {
                throw new NullPointerException('EnvironmentAware must run before ImportAware')
            }
            String key = importMetadata.getAnnotationAttributes(TestImportKey.name)?.get('value') as String
            this.observedAtImportMetadata = "env-ready:${key}"
        }
    }

    void "ImportAware receives metadata after EnvironmentAware and only once"() {
        given:
        Own own = applicationContext.getBean(Own)

        expect:
        own.observedAtImportMetadata == 'env-ready:spec-env-aware'
        own.importMetadataCalls.get() == 1
    }
}

@TestImportKey('outer-spec')
@Import(NestedAlsoImportsAwareConfigSpec.Own)
class NestedAlsoImportsAwareConfigSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own implements EnvironmentAware, ImportAware {

        private Environment environment
        final AtomicInteger importMetadataCalls = new AtomicInteger()
        String observedKey

        @Override
        void setEnvironment(Environment environment) {
            this.environment = environment
        }

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            importMetadataCalls.incrementAndGet()
            if (environment == null) {
                throw new NullPointerException('EnvironmentAware must run before ImportAware')
            }
            this.observedKey = importMetadata.getAnnotationAttributes(TestImportKey.name)?.get('value') as String
        }
    }

    @Configuration
    @TestImportKey('nested-importer')
    @Import(Own)
    static class SecondNested {
    }

    void "when both the spec and another nested @Configuration import an ImportAware config, setImportMetadata runs once after EnvironmentAware"() {
        given:
        Own own = applicationContext.getBean(Own)

        expect:
        own.importMetadataCalls.get() == 1
        own.observedKey == 'nested-importer'
    }
}

// --- Regression coverage for transitively selected ImportAware config receiving Wrapper metadata ---

class WrapperSelectingOwnSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [TransitiveWrapperImportAwareSpec.Own.name] as String[]
    }
}

@Configuration
@TestImportKey('wrapper')
@Import(WrapperSelectingOwnSelector)
class TransitiveImportAwareWrapper {
}

@Import(TransitiveImportAwareWrapper)
class TransitiveWrapperImportAwareSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own implements ImportAware {

        String capturedKey

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.capturedKey = importMetadata.getAnnotationAttributes(TestImportKey.name).get('value') as String
        }
    }

    void "a transitively selected ImportAware nested config receives its selecting wrapper's metadata"() {
        expect:
        applicationContext.getBean(Own).capturedKey == 'wrapper'
    }
}

class ProfileWrapperSelectingOwnSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [ActiveProfileTransitiveWrapperImportAwareSpec.Own.name] as String[]
    }
}

@Configuration
@TestImportKey('profile-wrapper')
@Import(ProfileWrapperSelectingOwnSelector)
class ProfileTransitiveImportAwareWrapper {
}

@Profile('!never-transitive-aware')
@Import(ProfileTransitiveImportAwareWrapper)
class ActiveProfileTransitiveWrapperImportAwareSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own implements ImportAware {

        String capturedKey

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.capturedKey = importMetadata.getAnnotationAttributes(TestImportKey.name).get('value') as String
        }
    }

    void "under an active @Profile, a transitively selected ImportAware nested config still receives its wrapper's metadata"() {
        expect:
        applicationContext.getBean(Own).capturedKey == 'profile-wrapper'
    }
}

// --- Regression coverage for last-applicable-importer precedence (Spec over Trait, and fallback to Trait when Spec is skipped) ---

@TestImportKey('trait-key')
@Import(SpecImportAwareOverridesTraitSpec.Own)
trait TraitImportingOwnDirectly {
}

@TestEnableFlag('enabled')
@TestImportKey('spec-key')
@Import(SpecImportAwareOverridesTraitSpec.Own)
class SpecImportAwareOverridesTraitSpec extends Specification
        implements GrailsUnitTest, TraitImportingOwnDirectly {

    @Configuration
    static class Own implements ImportAware {

        String capturedEnable
        String capturedKey

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.capturedEnable = importMetadata.getAnnotationAttributes(TestEnableFlag.name).get('value') as String
            this.capturedKey = importMetadata.getAnnotationAttributes(TestImportKey.name).get('value') as String
        }
    }

    void "a specification's later @Import of a nested ImportAware config overrides an earlier trait's import metadata"() {
        given:
        Own own = applicationContext.getBean(Own)

        expect:
        own.capturedEnable == 'enabled'
        own.capturedKey == 'spec-key'
    }
}

@TestImportKey('surviving-trait-key')
@Import(SkippedSpecImportAwareFallsBackToTraitSpec.Own)
trait SurvivingTraitImportingOwn {
}

@ConditionalOnBean(name = 'missingForSkippedSpecImportAware')
@TestImportKey('skipped-spec-key')
@Import(SkippedSpecImportAwareFallsBackToTraitSpec.Own)
class SkippedSpecImportAwareFallsBackToTraitSpec extends Specification
        implements GrailsUnitTest, SurvivingTraitImportingOwn {

    @Configuration
    static class Own implements ImportAware {

        String capturedKey

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.capturedKey = importMetadata.getAnnotationAttributes(TestImportKey.name).get('value') as String
        }
    }

    void "when a specification's later conditional @Import is skipped, a nested ImportAware config receives the surviving trait's metadata"() {
        expect:
        applicationContext.getBean(Own).capturedKey == 'surviving-trait-key'
    }
}

// --- Regression coverage for full interfaceNames, superClassName, and method metadata on import callbacks ---

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface CallbackFlagMethod {
}

interface CustomMarkerInterface {
}

abstract class BaseMetadataInspectingSpec extends Specification {
}

class MetadataFallbackMarker {

    final String origin

    MetadataFallbackMarker(String origin) {
        this.origin = origin
    }
}

@Configuration
class MetadataMissingFallbackConfig {

    @Bean
    MetadataFallbackMarker fallbackMarker() { new MetadataFallbackMarker('fallback') }
}

class FullMetadataCheckingSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        boolean hasCustomInterface = metadata.interfaceNames.contains(CustomMarkerInterface.name)
        boolean hasExpectedSuperclass = metadata.hasSuperClass() && metadata.superClassName == BaseMetadataInspectingSpec.name
        boolean hasFlagMethod = metadata.hasAnnotatedMethods(CallbackFlagMethod.name) &&
                !metadata.getAnnotatedMethods(CallbackFlagMethod.name).isEmpty() &&
                metadata.declaredMethods.any { it.methodName == 'flaggedSpecMethod' }
        (hasCustomInterface && hasExpectedSuperclass && hasFlagMethod) ?
                new String[0] : [MetadataMissingFallbackConfig.name] as String[]
    }
}

class FullMetadataCheckingDeferredSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        boolean ok = metadata.interfaceNames.contains(CustomMarkerInterface.name) &&
                metadata.superClassName == BaseMetadataInspectingSpec.name &&
                metadata.hasAnnotatedMethods(CallbackFlagMethod.name)
        ok ? new String[0] : [MetadataMissingFallbackConfig.name] as String[]
    }
}

class FullMetadataCheckingRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        String summary = "${metadata.interfaceNames.contains(CustomMarkerInterface.name)}:" +
                "${metadata.superClassName == BaseMetadataInspectingSpec.name}:" +
                "${metadata.hasAnnotatedMethods(CallbackFlagMethod.name)}"
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue(summary)
        registry.registerBeanDefinition('registrarObservedMetadata', defn)
    }
}

@Configuration
class FullMetadataCheckingImportAwareConfig implements ImportAware {

    String observedSummary

    @Override
    void setImportMetadata(AnnotationMetadata metadata) {
        this.observedSummary = "${metadata.interfaceNames.contains(CustomMarkerInterface.name)}:" +
                "${metadata.superClassName == BaseMetadataInspectingSpec.name}:" +
                "${metadata.hasAnnotatedMethods(CallbackFlagMethod.name)}"
    }
}

@Import([
        FullMetadataCheckingSelector,
        FullMetadataCheckingDeferredSelector,
        FullMetadataCheckingRegistrar,
        FullMetadataCheckingImportAwareConfig
])
class FullDeclaringMetadataCallbacksSpec extends BaseMetadataInspectingSpec
        implements GrailsUnitTest, CustomMarkerInterface {

    @CallbackFlagMethod
    void flaggedSpecMethod() {
    }

    @Configuration
    static class OwnConfig {

        @Bean
        MetadataFallbackMarker ownMarker() { new MetadataFallbackMarker('own') }

        @Bean
        String checkSingleMarker(MetadataFallbackMarker marker) {
            marker.origin
        }
    }

    void "import selectors, deferred selectors, registrars, and ImportAware configs receive complete interface, superclass, and method metadata"() {
        expect:
        applicationContext.getBean('checkSingleMarker') == 'own'
        applicationContext.getBeanNamesForType(MetadataFallbackMarker).length == 1
        applicationContext.getBean('registrarObservedMetadata').toString() == 'true:true:true'
        applicationContext.getBean(FullMetadataCheckingImportAwareConfig).observedSummary == 'true:true:true'
    }
}

// --- Regression coverage for confirmed conditional fallback source not failing on beans it already registered ---

class SelfConditionBean {
}

class SelfConditionFallbackBean {
}

@Configuration
class SelfConditionPrimaryConfig {

    @Bean
    SelfConditionBean selfConditionBean() { new SelfConditionBean() }
}

@Configuration
class SelfConditionFallbackConfig {

    @Bean
    SelfConditionFallbackBean selfConditionFallbackBean() { new SelfConditionFallbackBean() }
}

class SelfConditionSharedSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        [SelfConditionFallbackConfig.name] as String[]
    }
}

@ConditionalOnBean(name = 'missingForSelfConditionFallback')
@Import(SelfConditionSharedSelector)
trait SkippedSelfConditionFallbackTrait {
}

@ConditionalOnMissingBean(SelfConditionBean)
@Import([SelfConditionPrimaryConfig, SelfConditionSharedSelector])
class ConfirmedFallbackDoesNotReevaluateSelfRegisteredConditionSpec extends Specification
        implements GrailsUnitTest, SkippedSelfConditionFallbackTrait {

    void "a conditional spec whose fallback selector runs in a second pass is not skipped due to beans it registered in pass 1"() {
        expect:
        applicationContext.getBean(SelfConditionBean) != null
        applicationContext.getBean(SelfConditionFallbackBean) != null
    }
}

// --- Regression coverage for cross-phase already-parsed configuration identity ---

class SharedPhaseCountingRegistrar implements ImportBeanDefinitionRegistrar {

    static final AtomicInteger CALLS = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        int count = CALLS.incrementAndGet()
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue("call-${count}".toString())
        registry.registerBeanDefinition("sharedCountingBean${count}".toString(), defn)
    }
}

@Configuration
@Import(SharedPhaseCountingRegistrar)
class SharedCrossPhaseConfig implements ImportAware {

    String importedByClassName

    @Override
    void setImportMetadata(AnnotationMetadata importMetadata) {
        this.importedByClassName = importMetadata.className
    }
}

@Configuration(proxyBeanMethods = false)
@Import(SharedCrossPhaseConfig)
final class FinalLiteSharedCrossPhaseConfig {
}

@Import([SharedCrossPhaseConfig, FinalLiteSharedCrossPhaseConfig])
class SharedConfigurationParsedOnceAcrossPhasesSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import([SharedCrossPhaseConfig, FinalLiteSharedCrossPhaseConfig])
    static class Other {
    }

    void "a shared @Configuration imported by both spec and nested config runs its @Import registrar once"() {
        given:
        SharedPhaseCountingRegistrar.CALLS.set(0)

        expect:
        applicationContext.getBean('sharedCountingBean1').toString() == 'call-1'
        SharedPhaseCountingRegistrar.CALLS.get() == 1
        applicationContext.getBean(SharedCrossPhaseConfig).importedByClassName == Other.name
        applicationContext.getBean(FinalLiteSharedCrossPhaseConfig) != null
    }
}

class RegistrarWrapperSharedCountingRegistrar implements ImportBeanDefinitionRegistrar {

    static final AtomicInteger CALLS = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        CALLS.incrementAndGet()
    }
}

@Configuration
@Import(RegistrarWrapperSharedCountingRegistrar)
class RegistrarWrapperSharedTargetConfig {
}

@Configuration
@Import(RegistrarWrapperSharedTargetConfig)
class RegistrarRegisteredWrapperConfig {
}

class RegisterWrapperInPhase2Registrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('phase2Wrapper', new RootBeanDefinition(RegistrarRegisteredWrapperConfig))
    }
}

@Import(RegistrarWrapperSharedTargetConfig)
class RegistrarRegisteredWrapperSharedImportParsedOnceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(RegisterWrapperInPhase2Registrar)
    static class NestedWrapperTrigger {
    }

    void "a Phase 2 registrar-registered wrapper importing an already-parsed configuration does not re-run its registrar"() {
        given:
        RegistrarWrapperSharedCountingRegistrar.CALLS.set(0)

        expect:
        applicationContext.containsBean('phase2Wrapper')
        RegistrarWrapperSharedCountingRegistrar.CALLS.get() == 1
    }
}

// --- Regression coverage for inactive nested config not blocking @ConditionalOnMissingBean in Phase 1 ---

class InactiveNestedFallbackMarker {

    final String source

    InactiveNestedFallbackMarker(String source) {
        this.source = source
    }
}

@Configuration
class InactiveNestedFallbackConfig {

    @Bean
    @ConditionalOnMissingBean(InactiveNestedConfigurationNotVisibleToImportFallbackSpec.Own)
    InactiveNestedFallbackMarker suppliedMarker() {
        new InactiveNestedFallbackMarker('fallback')
    }
}

@Import([InactiveNestedConfigurationNotVisibleToImportFallbackSpec.Own, InactiveNestedFallbackConfig])
class InactiveNestedConfigurationNotVisibleToImportFallbackSpec extends Specification implements GrailsUnitTest {

    @Profile('never-active-nested-profile')
    @Configuration
    static class Own {
    }

    void "an inactive nested @Configuration is not visible to an imported @ConditionalOnMissingBean"() {
        expect:
        applicationContext.getBean(InactiveNestedFallbackMarker).source == 'fallback'
        applicationContext.getBeanNamesForType(Own).length == 0
    }
}

// --- Regression coverage for registrar-registered nested config preserving custom bean name ---

class ManualOwnMarker {

    final String detail

    ManualOwnMarker(String detail) {
        this.detail = detail
    }
}

class ManualRootBeanNestedConfigRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('manual', new RootBeanDefinition(RegistrarManualNestedConfigNamePreservedSpec.Own))
    }
}

@Import(ManualRootBeanNestedConfigRegistrar)
class RegistrarManualNestedConfigNamePreservedSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own {

        @Bean
        ManualOwnMarker manualOwnMarker() { new ManualOwnMarker('from-manual-root') }
    }

    @Configuration
    static class Consumer {

        @Bean
        @DependsOn('manual')
        String checkManual(ManualOwnMarker actual) {
            actual.detail
        }
    }

    void "a registrar-registered RootBeanDefinition for a nested @Configuration keeps its custom bean name"() {
        expect:
        applicationContext.containsBeanDefinition('manual')
        applicationContext.getBean('checkManual') == 'from-manual-root'
    }
}

class ManualByNameNestedConfigRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        GenericBeanDefinition defn = new GenericBeanDefinition()
        defn.beanClassName = RegistrarByNameNestedConfigPreservedSpec.Own.name
        registry.registerBeanDefinition('manualByName', defn)
    }
}

@Import(ManualByNameNestedConfigRegistrar)
class RegistrarByNameNestedConfigPreservedSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own {

        @Bean
        ManualOwnMarker manualByNameMarker() { new ManualOwnMarker('from-manual-by-name') }
    }

    @Configuration
    static class Consumer {

        @Bean
        @DependsOn('manualByName')
        String checkManualByName(ManualOwnMarker actual) {
            actual.detail
        }
    }

    void "a registrar-registered GenericBeanDefinition by class name for a nested @Configuration keeps its custom bean name"() {
        expect:
        applicationContext.containsBeanDefinition('manualByName')
        applicationContext.getBean('checkManualByName') == 'from-manual-by-name'
    }
}

// --- Regression coverage for sequential batching preserving trait-before-spec, registrar, exclusionFilter, and Group order ---

class EmptyBatchOrderSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        new String[0]
    }
}

@Configuration
class MiddleTraitOrderConfigA {

    @Bean
    StringBuilder batchOrderMarker() { new StringBuilder('middle-trait-A') }
}

@Configuration
class SpecOrderConfigB {

    @Bean
    StringBuilder batchOrderMarker() { new StringBuilder('spec-B') }
}

@ConditionalOnBean(NeverPresentBean)
@Import(EmptyBatchOrderSelector)
trait SkippedBatchOrderTrait {
}

@Import([EmptyBatchOrderSelector, MiddleTraitOrderConfigA])
trait MiddleBatchOrderTrait {
}

@Import(SpecOrderConfigB)
class SkippedTraitSharedSelectorPreservesMiddleTraitBeforeSpecOrderSpec extends Specification
        implements GrailsUnitTest, SkippedBatchOrderTrait, MiddleBatchOrderTrait {

    void "a middle trait sharing a selector with a skipped trait still runs before the spec so the spec's import wins"() {
        expect:
        applicationContext.getBean('batchOrderMarker').toString() == 'spec-B'
    }
}

@Configuration
class NeededByRegistrarConfig {

    @Bean
    StringBuilder needed() { new StringBuilder('present') }
}

class SelectNeededConfigSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [NeededByRegistrarConfig.name] as String[]
    }
}

class ReadNeededDefinitionRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        boolean found = registry.containsBeanDefinition('needed') && registry.getBeanDefinition('needed') != null
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue(found ? 'saw-needed' : 'missing-needed')
        registry.registerBeanDefinition('readNeededResult', defn)
    }
}

@ConditionalOnBean(NeverPresentBean)
@Import(SelectNeededConfigSelector)
trait SkippedNeedSelectorTrait {
}

@Import([ReadNeededDefinitionRegistrar, SelectNeededConfigSelector])
class SkippedTraitSharedSelectorRunsBeforeSpecRegistrarSpec extends Specification
        implements GrailsUnitTest, SkippedNeedSelectorTrait {

    void "a shared selector deferred from a skipped trait still runs before the spec's own registrar sees its beans"() {
        expect:
        applicationContext.getBean('readNeededResult').toString() == 'saw-needed'
    }
}

@Configuration
class BatchExcludedLeafConfig {

    @Bean
    StringBuilder batchExcludedLeafBean() { new StringBuilder('should-be-excluded') }
}

class ExcludeLeafFilterSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        new String[0]
    }

    @Override
    Predicate<String> getExclusionFilter() {
        { String name -> name == BatchExcludedLeafConfig.name } as Predicate<String>
    }
}

class EmptyFilterChainSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        new String[0]
    }
}

class GetExcludedLeafSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [BatchExcludedLeafConfig.name] as String[]
    }
}

@ConditionalOnBean(NeverPresentBean)
@Import(EmptyFilterChainSelector)
trait SkippedExclusionFilterTrait {
}

@Import([ExcludeLeafFilterSelector, EmptyFilterChainSelector, GetExcludedLeafSelector])
class SkippedTraitSharedSelectorPreservesExclusionFilterSpec extends Specification
        implements GrailsUnitTest, SkippedExclusionFilterTrait {

    void "an earlier selector's exclusionFilter still applies to later selectors in the same spec when a skipped trait shares a middle selector"() {
        expect:
        !applicationContext.containsBean('batchExcludedLeafBean')
    }
}

@Configuration
class PreferredGroupedConfig {

    @Bean
    StringBuilder groupedWinner() { new StringBuilder('preferred') }
}

@Configuration
class AlternateGroupedConfig {

    @Bean
    StringBuilder groupedWinner() { new StringBuilder('alternate') }

    @Bean
    StringBuilder alternateOnly() { new StringBuilder('should-not-register') }
}

class FirstEntryWinsDeferredGroup implements DeferredImportSelector.Group {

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

@Order(1)
class PreferredGroupedDeferredSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [PreferredGroupedConfig.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        FirstEntryWinsDeferredGroup
    }
}

@Order(2)
class AlternateGroupedDeferredSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [AlternateGroupedConfig.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        FirstEntryWinsDeferredGroup
    }
}

@ConditionalOnBean(NeverPresentBean)
@Import(PreferredGroupedDeferredSelector)
trait SkippedPreferredGroupedTrait {
}

@Import([PreferredGroupedDeferredSelector, AlternateGroupedDeferredSelector])
class SkippedTraitSharedGroupedDeferredSelectorKeepsGroupAndOrderSpec extends Specification
        implements GrailsUnitTest, SkippedPreferredGroupedTrait {

    void "a shared DeferredImportSelector deferred from a skipped trait stays in the same Group and @Order set as sibling selectors"() {
        expect:
        applicationContext.getBean('groupedWinner').toString() == 'preferred'
        !applicationContext.containsBean('alternateOnly')
    }
}

class MultiSharedRegistrarRecorder {

    static final List<String> ORDER = []
}

class SharedOrderRegistrar1 implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        MultiSharedRegistrarRecorder.ORDER.add('reg1')
    }
}

class MiddleOrderRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        MultiSharedRegistrarRecorder.ORDER.add('middle')
    }
}

class SharedOrderRegistrar2 implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        MultiSharedRegistrarRecorder.ORDER.add('reg2')
    }
}

@ConditionalOnBean(NeverPresentBean)
@Import([SharedOrderRegistrar1, SharedOrderRegistrar2])
trait SkippedTwoSharedRegistrarsTrait {
}

@Import([SharedOrderRegistrar1, MiddleOrderRegistrar, SharedOrderRegistrar2])
class SkippedTraitMultipleSharedRegistrarsPreserveOrderSpec extends Specification
        implements GrailsUnitTest, SkippedTwoSharedRegistrarsTrait {

    void "multiple registrars shared with a skipped trait all run in exact declaration order"() {
        given:
        MultiSharedRegistrarRecorder.ORDER.clear()

        when:
        applicationContext

        then:
        MultiSharedRegistrarRecorder.ORDER == ['reg1', 'middle', 'reg2']
    }
}

// --- Regression coverage for zero/negative net bean-definition count multi-hop registrar draining ---

class DrainedMarker {

    final String origin

    DrainedMarker(String origin) {
        this.origin = origin
    }
}

@Configuration
class ZeroNetEndConfig {

    @Bean
    DrainedMarker drainedMarker() { new DrainedMarker('from-end') }
}

class ZeroNetEndRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('zeroNetEnd', new RootBeanDefinition(ZeroNetEndConfig))
    }
}

@Configuration
@ConditionalOnBean(NeverPresentBean)
class ZeroNetInactiveConfig {
}

@Configuration
@Import(ZeroNetEndRegistrar)
class ZeroNetNextConfig {
}

class ZeroNetFirstRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('zeroNetInactive', new RootBeanDefinition(ZeroNetInactiveConfig))
        registry.registerBeanDefinition('zeroNetNext', new RootBeanDefinition(ZeroNetNextConfig))
    }
}

@Import(ZeroNetFirstRegistrar)
class MultiHopRegistrarZeroNetCountDrainsBeforeNestedBackupSpec extends Specification implements GrailsUnitTest {

    @Order(1)
    @Configuration
    static class Backup {

        @Bean
        @ConditionalOnMissingBean(DrainedMarker)
        DrainedMarker drainedMarker() { new DrainedMarker('from-backup') }
    }

    void "a later registrar round whose removed inactive config offsets its added config still drains before nested @ConditionalOnMissingBean"() {
        expect:
        applicationContext.getBean(DrainedMarker).origin == 'from-end'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'drainedMarker')
    }
}

@Import(ZeroNetFirstRegistrar)
class MultiHopRegistrarZeroNetCountWithoutNestedConfigSpec extends Specification implements GrailsUnitTest {

    void "a zero-net-count multi-hop registrar chain drains and marks its leaf beans DECLARED_BY_TEST even without nested configuration"() {
        expect:
        applicationContext.getBean(DrainedMarker).origin == 'from-end'
        GrailsApplicationBuilder.isDeclaredByTest(applicationContext.beanFactory, 'drainedMarker')
    }
}

// --- Regression coverage for cross-phase @PropertySource precedence and duplicate-name merging ---

@Configuration
@PropertySource('classpath:org/grails/testing/ps-default.properties')
class DefaultsPropertySourceConfig {
}

@Import(DefaultsPropertySourceConfig)
class NestedPropertySourceOverridesImportedPropertySourceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @PropertySource('classpath:org/grails/testing/ps-override.properties')
    static class Own {

        @Bean
        @ConditionalOnProperty(name = 'test.ps.enabled', havingValue = 'true')
        String psEnabledBean() { 'enabled-by-nested' }
    }

    void "a nested @Configuration @PropertySource overrides an imported @Configuration @PropertySource before @ConditionalOnProperty"() {
        expect:
        applicationContext.getBean('psEnabledBean') == 'enabled-by-nested'
        applicationContext.environment.getProperty('test.ps.onlyDefault') == 'from-default'
    }
}

@Configuration
@PropertySource(name = 'shared-ps', value = 'classpath:org/grails/testing/ps-default.properties')
class SharedNamedDefaultsPropertySourceConfig {
}

@Import(SharedNamedDefaultsPropertySourceConfig)
class SharedNamedPropertySourceAndDoWithConfigPrecedenceSpec extends Specification implements GrailsUnitTest {

    @Override
    Closure doWithConfig() {
        { config ->
            config['test.ps.configWin'] = 'from-doWithConfig'
        }
    }

    @Configuration
    @PropertySource(name = 'shared-ps', value = 'classpath:org/grails/testing/ps-override.properties')
    static class Own {

        @Bean
        @ConditionalOnProperty(name = 'test.ps.enabled', havingValue = 'true')
        String sharedNamedEnabledBean() { 'enabled-by-shared-name' }
    }

    void "same-named @PropertySource across phases merges into CompositePropertySource while doWithConfig stays highest precedence"() {
        expect:
        applicationContext.getBean('sharedNamedEnabledBean') == 'enabled-by-shared-name'
        applicationContext.environment.getProperty('test.ps.onlyDefault') == 'from-default'
        applicationContext.environment.getProperty('test.ps.configWin') == 'from-doWithConfig'
    }
}

// --- Regression coverage for ordered getConfigurationClasses() with @Import ---

@Configuration
class DummyOrderedTestImport {
}

class HasNeedBeanCondition implements Condition {

    @Override
    boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        context.registry.containsBeanDefinition('need')
    }
}

@Order(1)
@Configuration('need')
class OrderedNeedConfiguration {
}

@Order(2)
@Configuration
@Conditional(HasNeedBeanCondition)
class OrderedObserverConfiguration {

    @Bean
    String observedNeedBean() { 'observed-need' }
}

@Import(DummyOrderedTestImport)
class OrderedConfigurationClassesWithImportEvaluatedInOrderSpec extends Specification implements GrailsUnitTest {

    @Override
    Set<Class<?>> getConfigurationClasses() {
        new LinkedHashSet<Class<?>>([OrderedObserverConfiguration, OrderedNeedConfiguration])
    }

    void "explicit @Order on getConfigurationClasses() is honored when @Import is also present"() {
        expect:
        applicationContext.getBean('observedNeedBean') == 'observed-need'
    }
}

// --- Regression coverage for unified DeferredImportSelector ordering and grouping across conditional batches ---

@Configuration
class DelayedBatchNamedConfig {

    @Bean
    StringBuilder delayedBatchNamed() { new StringBuilder('from-delayed') }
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
    StringBuffer delayedBatchNamed() { new StringBuffer('from-later-ordinary') }
}

@ConditionalOnMissingBean(name = 'absentForBatchDeferred')
@Import([DelayedBatchNamedSelector, NoopSharedBatchRegistrar])
trait ActiveConditionalTraitWithDeferredAndSharedRegistrar {
}

@Import([NoopSharedBatchRegistrar, LaterOrdinaryBatchConfig])
class ActiveConditionalTraitDeferredImportRunsAfterLaterSpecImportSpec extends Specification
        implements GrailsUnitTest, ActiveConditionalTraitWithDeferredAndSharedRegistrar {

    @Configuration
    static class Consumer {

        @Bean
        String checkDelayedWins(StringBuilder delayedBatchNamed) {
            delayedBatchNamed.toString()
        }
    }

    void "an active conditional trait's DeferredImportSelector runs after a later spec's ordinary imports"() {
        expect:
        applicationContext.getBean('checkDelayedWins') == 'from-delayed'
    }
}

@Configuration
class CrossBatchOrder1Config {

    @Bean
    StringBuilder crossBatchGroupedWinner() { new StringBuilder('spec-order-1') }
}

@Configuration
class CrossBatchOrder2Config {

    @Bean
    StringBuilder crossBatchGroupedWinner() { new StringBuilder('trait-order-2') }

    @Bean
    StringBuilder crossBatchTraitOnly() { new StringBuilder('should-be-filtered') }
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
class TraitOrder2GroupedDeferred implements DeferredImportSelector {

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

class NoopSharedGroupBatchRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    }
}

@ConditionalOnMissingBean(name = 'absentForCrossBatchGroup')
@Import([TraitOrder2GroupedDeferred, NoopSharedGroupBatchRegistrar])
trait ActiveConditionalTraitWithGroupedDeferred {
}

@Import([NoopSharedGroupBatchRegistrar, SpecOrder1GroupedDeferred])
class ActiveConditionalTraitDeferredImportSharesGroupWithSpecSpec extends Specification
        implements GrailsUnitTest, ActiveConditionalTraitWithGroupedDeferred {

    void "an active conditional trait's DeferredImportSelector shares a custom Group and @Order cycle with the spec"() {
        expect:
        applicationContext.getBean('crossBatchGroupedWinner').toString() == 'spec-order-1'
        !applicationContext.containsBean('crossBatchTraitOnly')
    }
}

// --- Regression coverage for inherited @Bean methods on nested @Configuration extending an already-imported superclass ---

class InheritedSuperclassMark {

    final String label

    InheritedSuperclassMark(String label) {
        this.label = label
    }
}

@Configuration
class SharedBaseWithConditionalBean {

    @Bean
    @ConditionalOnBean(name = 'onlyInPhase2')
    InheritedSuperclassMark inheritedMark() {
        new InheritedSuperclassMark(helperValue())
    }

    String helperValue() {
        'from-base'
    }
}

@Import(SharedBaseWithConditionalBean)
class NestedConfigurationSubclassInheritsBeansFromAlreadyImportedSuperclassSpec extends Specification
        implements GrailsUnitTest {

    @Configuration('onlyInPhase2')
    static class Own extends SharedBaseWithConditionalBean {

        @Override
        String helperValue() {
            'from-subclass'
        }

        @Bean
        String checkInheritedMark(InheritedSuperclassMark inheritedMark) {
            inheritedMark.label
        }
    }

    void "a nested @Configuration extending an already-imported superclass inherits its @Bean methods and overrides"() {
        expect:
        applicationContext.getBean('checkInheritedMark') == 'from-subclass'
    }
}

// --- Regression coverage for keeping live resolved beanClass on hidden lambda and separate-classloader RootBeanDefinitions ---

class HiddenLambdaAndSeparateLoaderRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        Function<Object, Object> identityFn = Function.identity()
        RootBeanDefinition lambdaDef = new RootBeanDefinition(identityFn.getClass())
        lambdaDef.instanceSupplier = ({ -> identityFn } as Supplier<Object>)
        registry.registerBeanDefinition('hiddenLambdaBean', lambdaDef)

        GroovyClassLoader isolatedLoader = new GroovyClassLoader(HiddenLambdaAndSeparateLoaderRegistrar.classLoader)
        Class<?> isolatedClass = isolatedLoader.parseClass('class IsolatedLoaderTarget { String tag = "isolated-ok" }')
        Object isolatedInstance = isolatedClass.getDeclaredConstructor().newInstance()
        RootBeanDefinition isolatedDef = new RootBeanDefinition(isolatedClass)
        isolatedDef.instanceSupplier = ({ -> isolatedInstance } as Supplier<Object>)
        registry.registerBeanDefinition('isolatedLoaderBean', isolatedDef)
    }
}

class Phase2TypeLookupAndBeanClassInspectRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        String[] stringNames = ((ConfigurableListableBeanFactory) registry).getBeanNamesForType(String)
        Class<?> liveLambdaClass = ((RootBeanDefinition) registry.getBeanDefinition('hiddenLambdaBean')).beanClass
        Class<?> liveIsolatedClass = ((RootBeanDefinition) registry.getBeanDefinition('isolatedLoaderBean')).beanClass
        RootBeanDefinition resultDef = new RootBeanDefinition(StringBuilder)
        resultDef.constructorArgumentValues.addGenericArgumentValue(
                "${stringNames != null}:${liveLambdaClass != null}:${liveIsolatedClass.simpleName}".toString()
        )
        registry.registerBeanDefinition('liveClassInspectionResult', resultDef)
    }
}

@Import(HiddenLambdaAndSeparateLoaderRegistrar)
class RegistrarLiveBeanClassPreservedForHiddenLambdaAndSeparateClassLoaderSpec extends Specification
        implements GrailsUnitTest {

    @Configuration
    @Import(Phase2TypeLookupAndBeanClassInspectRegistrar)
    static class NestedInspector {
    }

    void "live RootBeanDefinition beanClass references stay intact for hidden lambdas and separate classloaders during parsing"() {
        expect:
        applicationContext.getBean('liveClassInspectionResult').toString() == 'true:true:IsolatedLoaderTarget'
    }
}

// --- Regression coverage for preserving registrar insertion order across mixed AnnotatedGenericBeanDefinition and RootBeanDefinition ---

@Configuration
class LeftMixedRegistrarConfig {

    @Bean
    StringBuffer mixedOrderNamed() { new StringBuffer('left') }
}

@Configuration
class RightMixedRegistrarConfig {

    @Bean
    StringBuilder mixedOrderNamed() { new StringBuilder('right') }
}

class MixedAnnotatedAndRootConfigRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('leftMixedConfig', new AnnotatedGenericBeanDefinition(LeftMixedRegistrarConfig))
        registry.registerBeanDefinition('rightMixedConfig', new RootBeanDefinition(RightMixedRegistrarConfig))
    }
}

@Import(MixedAnnotatedAndRootConfigRegistrar)
class RegistrarMixedAnnotatedAndRootConfigOrderPreservedSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Consumer {

        @Bean
        String checkRightWins(StringBuilder mixedOrderNamed) {
            mixedOrderNamed.toString()
        }
    }

    void "a registrar registering an AnnotatedGenericBeanDefinition followed by a RootBeanDefinition preserves insertion order"() {
        expect:
        applicationContext.getBean('checkRightWins') == 'right'
    }
}

// --- Regression coverage for preserving parentName on registrar-created AnnotatedGenericBeanDefinition ---

class ParentInheritedService {

    final String value

    ParentInheritedService(String value) {
        this.value = value
    }
}

class ParentChildAnnotatedRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition base = new RootBeanDefinition(ParentInheritedService)
        base.setAbstract(true)
        base.constructorArgumentValues.addGenericArgumentValue('inherited')
        registry.registerBeanDefinition('baseParentService', base)

        AnnotatedGenericBeanDefinition child = new AnnotatedGenericBeanDefinition(ParentInheritedService)
        child.parentName = 'baseParentService'
        registry.registerBeanDefinition('childAnnotatedService', child)
    }
}

@Import(ParentChildAnnotatedRegistrar)
class RegistrarAnnotatedChildDefinitionKeepsParentNameSpec extends Specification implements GrailsUnitTest {

    void "a registrar-created AnnotatedGenericBeanDefinition preserves its parentName and inherited constructor arguments"() {
        expect:
        applicationContext.getBean('childAnnotatedService', ParentInheritedService).value == 'inherited'
    }
}

// --- Regression coverage for deferring registrar-registered AnnotatedGenericBeanDefinition for nested @Configuration ---

@Configuration
class OtherManualOverrideConfig {

    @Bean
    StringBuilder annotatedManualNamed() { new StringBuilder('from-other') }
}

class AnnotatedManualNestedConfigRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('manualAnnotatedOwn',
                new AnnotatedGenericBeanDefinition(RegistrarAnnotatedNestedConfigDeferredUntilPhase2Spec.Own))
        registry.registerBeanDefinition('otherManualConfig', new RootBeanDefinition(OtherManualOverrideConfig))
    }
}

@Import(AnnotatedManualNestedConfigRegistrar)
class RegistrarAnnotatedNestedConfigDeferredUntilPhase2Spec extends Specification implements GrailsUnitTest {

    @Configuration
    static class Own {

        @Bean
        StringBuffer annotatedManualNamed() { new StringBuffer('from-own') }

        @Bean
        String checkAnnotatedOwnWins(StringBuffer annotatedManualNamed) {
            annotatedManualNamed.toString()
        }
    }

    void "an AnnotatedGenericBeanDefinition registered for a nested @Configuration is deferred until Phase 2 so it overrides earlier imports"() {
        expect:
        applicationContext.containsBeanDefinition('manualAnnotatedOwn')
        applicationContext.getBean('checkAnnotatedOwnWins') == 'from-own'
    }
}

// --- Regression coverage for draining registrar-created lite static member config when a skipped holder offsets count ---

class MemberDrainMark {

    final String origin

    MemberDrainMark(String origin) {
        this.origin = origin
    }
}

@Configuration
class DummyMemberDrainConfig {
}

@ConditionalOnBean(name = 'neverForMemberDrain')
@Import(DummyMemberDrainConfig)
trait SkippedMemberDrainTrait {
}

class RegisterSpecLiteMemberRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('nestedLite',
                new AnnotatedGenericBeanDefinition(RegistrarMemberLiteConfigDrainsWhenSkippedHolderOffsetsCountSpec.Lite))
    }
}

@Import(RegisterSpecLiteMemberRegistrar)
class RegistrarMemberLiteConfigDrainsWhenSkippedHolderOffsetsCountSpec extends Specification
        implements GrailsUnitTest, SkippedMemberDrainTrait {

    static class Lite {

        @Bean
        MemberDrainMark memberDrainMark() { new MemberDrainMark('from-lite-member') }
    }

    @Configuration
    static class Consumer {

        @Bean
        String checkLiteMember(MemberDrainMark memberDrainMark) {
            memberDrainMark.origin
        }
    }

    void "a registrar-created lite member configuration drains and registers its @Bean methods even when a skipped holder offsets bean count"() {
        expect:
        applicationContext.getBean('checkLiteMember') == 'from-lite-member'
    }
}

// --- Regression coverage for programmatic addLast property-source precedence ---

class ProgrammaticPropertySourceRegistrar implements ImportBeanDefinitionRegistrar, EnvironmentAware {

    private Environment environment

    @Override
    void setEnvironment(Environment environment) {
        this.environment = environment
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        ConfigurableEnvironment configurable = (ConfigurableEnvironment) environment
        configurable.propertySources.addLast(new MapPropertySource('userDefaults', ['prog.ps.enabled': 'true']))
        configurable.propertySources.addLast(new MapPropertySource('libraryDefaults', [
                'prog.ps.enabled': 'false',
                'test.ps.enabled': 'false'
        ]))
    }
}

@Import([DefaultsPropertySourceConfig, ProgrammaticPropertySourceRegistrar])
class ProgrammaticAddLastPropertySourcePrecedencePreservedSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @PropertySource('classpath:org/grails/testing/ps-override.properties')
    static class Own {
    }

    void "programmatic addLast property sources preserve normal first-added precedence and do not override @PropertySource"() {
        expect:
        applicationContext.environment.getProperty('prog.ps.enabled') == 'true'
        applicationContext.environment.getProperty('test.ps.enabled') == 'true'
    }
}

// --- Regression coverage for preserving supplied getConfigurationClasses() registration order without @Import ---

class HasNonImportNeedCondition implements Condition {

    @Override
    boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        context.registry.containsBeanDefinition('nonImportNeed')
    }
}

@Order(10)
@Configuration('nonImportNeed')
class NonImportNeedConfiguration {
}

@Order(1)
@Configuration
@Conditional(HasNonImportNeedCondition)
class NonImportObserverConfiguration {

    @Bean
    String nonImportObservedBean() { 'observed-without-import' }
}

@Configuration
class NonImportConsumerConfiguration {

    @Bean
    String checkNonImportObserved(String nonImportObservedBean) {
        nonImportObservedBean
    }
}

class NonImportConfigurationClassesPreserveSuppliedRegistrationOrderSpec extends Specification
        implements GrailsUnitTest {

    @Override
    Set<Class<?>> getConfigurationClasses() {
        new LinkedHashSet<Class<?>>([
                NonImportNeedConfiguration,
                NonImportObserverConfiguration,
                NonImportConsumerConfiguration
        ])
    }

    void "a spec without @Import preserves the supplied getConfigurationClasses() registration order"() {
        expect:
        applicationContext.getBean('checkNonImportObserved') == 'observed-without-import'
    }
}

// --- Regression coverage for Thread 1: DeferredImportSelector exclusionFilter on subsequent ordinary imports ---

class DeferredFilterMark {

    final String origin

    DeferredFilterMark(String origin) {
        this.origin = origin
    }
}

@Configuration
class DeferredFilteredExtraConfig {

    @Bean
    DeferredFilterMark extraMark() { new DeferredFilterMark('extra') }
}

class DeferredFilterExcludingExtra implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        new String[0]
    }

    @Override
    Predicate<String> getExclusionFilter() {
        { String name -> name == DeferredFilteredExtraConfig.name } as Predicate<String>
    }
}

class ImmediateSelectingExtra implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeferredFilteredExtraConfig.name] as String[]
    }
}

class SharedDeferredFilterRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    }
}

@ConditionalOnMissingBean(name = 'absentForDeferredFilter')
@Import([DeferredFilterExcludingExtra, ImmediateSelectingExtra, SharedDeferredFilterRegistrar])
trait ActiveTraitWithDeferredExclusionFilter {
}

@Import(SharedDeferredFilterRegistrar)
class ActiveConditionalTraitDeferredExclusionFilterAppliesToImmediateSelectorSpec extends Specification
        implements GrailsUnitTest, ActiveTraitWithDeferredExclusionFilter {

    @Configuration
    static class Own {

        @Bean
        DeferredFilterMark ownMark() { new DeferredFilterMark('own') }

        @Bean
        String checkSingleMark(DeferredFilterMark mark) {
            mark.origin
        }
    }

    void "a deferred selector's exclusion filter on an active conditional trait still filters subsequent ordinary selectors"() {
        expect:
        applicationContext.getBean('checkSingleMark') == 'own'
    }
}

// --- Regression coverage for Thread 2: Direct and selector-produced DeferredImportSelectors sharing one Group ---

class DirectIndirectGroupMark {

    final String origin

    DirectIndirectGroupMark(String origin) {
        this.origin = origin
    }
}

@Configuration
class DirectOrder1GroupConfig {

    @Bean
    DirectIndirectGroupMark firstGroupMark() { new DirectIndirectGroupMark('first') }
}

@Configuration
class IndirectOrder2GroupConfig {

    @Bean
    DirectIndirectGroupMark secondGroupMark() { new DirectIndirectGroupMark('second') }
}

class DirectIndirectFirstEntryGroup implements DeferredImportSelector.Group {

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

@Order(1)
class DirectOrder1DeferredSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DirectOrder1GroupConfig.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        DirectIndirectFirstEntryGroup
    }
}

@Order(2)
class IndirectOrder2DeferredSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [IndirectOrder2GroupConfig.name] as String[]
    }

    @Override
    Class<? extends DeferredImportSelector.Group> getImportGroup() {
        DirectIndirectFirstEntryGroup
    }
}

class IndirectReturningOrder2DeferredSelector implements ImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [IndirectOrder2DeferredSelector.name] as String[]
    }
}

class SharedDirectIndirectRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    }
}

@ConditionalOnMissingBean(name = 'absentForDirectIndirectGroup')
@Import([DirectOrder1DeferredSelector, IndirectReturningOrder2DeferredSelector, SharedDirectIndirectRegistrar])
trait ActiveTraitWithDirectAndIndirectDeferredSelectors {
}

@Import(SharedDirectIndirectRegistrar)
class ActiveConditionalTraitDirectAndIndirectDeferredSelectorsShareGroupSpec extends Specification
        implements GrailsUnitTest, ActiveTraitWithDirectAndIndirectDeferredSelectors {

    @Configuration
    static class Consumer {

        @Bean
        String checkSingleGroupMark(DirectIndirectGroupMark mark) {
            mark.origin
        }
    }

    void "direct and selector-produced DeferredImportSelectors on an active conditional trait participate in one Group"() {
        expect:
        applicationContext.getBean('checkSingleGroupMark') == 'first'
    }
}

// --- Regression coverage for Thread 3: Deferred ImportBeanDefinitionRegistrar runs before BeanRegistrar ---

class OrdinaryPhaseBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment env) {
        registry.registerBean('deferredPhaseNamed', StringBuffer) { spec ->
            spec.supplier { new StringBuffer('from-bean-registrar') }
        }
    }
}

class DeferredSelectedImportBdRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition defn = new RootBeanDefinition(StringBuilder)
        defn.constructorArgumentValues.addGenericArgumentValue('from-import-bd-registrar')
        registry.registerBeanDefinition('deferredPhaseNamed', defn)
    }
}

class DelayedImportRegistrarSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        [DeferredSelectedImportBdRegistrar.name] as String[]
    }
}

class SharedRegistrarPhaseNoop implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    }
}

@ConditionalOnMissingBean(name = 'absentForRegistrarPhase')
@Import([OrdinaryPhaseBeanRegistrar, DelayedImportRegistrarSelector, SharedRegistrarPhaseNoop])
trait ActiveTraitWithBeanRegistrarAndDeferredImportRegistrar {
}

@Import(SharedRegistrarPhaseNoop)
class ActiveConditionalTraitDeferredRegistrarRunsBeforeBeanRegistrarSpec extends Specification
        implements GrailsUnitTest, ActiveTraitWithBeanRegistrarAndDeferredImportRegistrar {

    @Configuration
    static class Consumer {

        @Bean
        String checkBeanRegistrarWins(StringBuffer deferredPhaseNamed) {
            deferredPhaseNamed.toString()
        }
    }

    void "a DeferredImportSelector's ImportBeanDefinitionRegistrar runs before the same source's BeanRegistrar"() {
        expect:
        applicationContext.getBean('checkBeanRegistrarWins') == 'from-bean-registrar'
    }
}

// --- Regression coverage for Thread 4: @ImportResource and @PropertySource loaded once on active conditional trait ---

class ResourceCountMark {

    final int index

    ResourceCountMark(int index) {
        this.index = index
    }
}

class CountingBeanDefinitionReader extends AbstractBeanDefinitionReader {

    static final AtomicInteger LOAD_COUNT = new AtomicInteger()

    CountingBeanDefinitionReader(BeanDefinitionRegistry registry) {
        super(registry)
    }

    @Override
    int loadBeanDefinitions(Resource resource) {
        int count = LOAD_COUNT.incrementAndGet()
        RootBeanDefinition defn = new RootBeanDefinition(ResourceCountMark)
        defn.constructorArgumentValues.addGenericArgumentValue(count)
        registry.registerBeanDefinition("resourceCountMark${count}".toString(), defn)
        1
    }
}

class CountingPropertySourceFactory extends DefaultPropertySourceFactory {

    static final AtomicInteger CALLS = new AtomicInteger()

    @Override
    org.springframework.core.env.PropertySource<?> createPropertySource(String name, EncodedResource resource) {
        CALLS.incrementAndGet()
        super.createPropertySource(name, resource)
    }
}

class EmptyDeferredResourceSelector implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata importingClassMetadata) {
        new String[0]
    }
}

class SharedResourceCountRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
    }
}

@ConditionalOnMissingBean(name = 'absentForResourceCount')
@Import([EmptyDeferredResourceSelector, SharedResourceCountRegistrar])
@ImportResource(locations = 'classpath:org/grails/testing/ps-default.properties', reader = CountingBeanDefinitionReader)
@PropertySource(value = 'classpath:org/grails/testing/ps-default.properties', factory = CountingPropertySourceFactory)
trait ActiveTraitWithImportResourceAndPropertySource {
}

@Import(SharedResourceCountRegistrar)
class ActiveConditionalTraitImportResourceAndPropertySourceLoadedOnceSpec extends Specification
        implements GrailsUnitTest, ActiveTraitWithImportResourceAndPropertySource {

    @Configuration
    static class Consumer {

        @Bean
        String checkSingleResourceMark(ResourceCountMark mark) {
            "mark-${mark.index}"
        }
    }

    void "an active conditional trait's @ImportResource and @PropertySource are loaded once"() {
        given:
        CountingBeanDefinitionReader.LOAD_COUNT.set(0)
        CountingPropertySourceFactory.CALLS.set(0)

        expect:
        applicationContext.getBean('checkSingleResourceMark') == 'mark-1'
        CountingPropertySourceFactory.CALLS.get() == 1
    }
}

// --- Regression coverage for Thread 5: Lazy RootBeanDefinition with unresolvable optional method return type ---

class OptionalSignatureBeanFactory {

    static Class<?> compileOptionalSignatureService() {
        GroovyClassLoader compileLoader = new GroovyClassLoader(OptionalSignatureBeanFactory.classLoader)
        compileLoader.parseClass('class MissingOptionalDependency {}')
        byte[] serviceBytes = null
        GroovyClassLoader captureLoader = new GroovyClassLoader(compileLoader) {
            @Override
            protected ClassCollector createCollector(org.codehaus.groovy.control.CompilationUnit unit,
                                                     org.codehaus.groovy.control.SourceUnit su) {
                new ClassCollector(new InnerLoader(this), unit, su) {
                    @Override
                    protected Class<?> createClass(byte[] code, org.codehaus.groovy.ast.ClassNode classNode) {
                        if (classNode.name == 'OptionalSignatureService') {
                            serviceBytes = code
                        }
                        super.createClass(code, classNode)
                    }
                }
            }
        }
        captureLoader.parseClass('class OptionalSignatureService { MissingOptionalDependency maybe() { null } }')
        // Define OptionalSignatureService in a loader where MissingOptionalDependency is NOT present
        GroovyClassLoader runtimeLoader = new GroovyClassLoader(OptionalSignatureBeanFactory.classLoader)
        runtimeLoader.defineClass('OptionalSignatureService', serviceBytes)
    }
}

class LazyOptionalSignatureRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        Class<?> optionalService = OptionalSignatureBeanFactory.compileOptionalSignatureService()
        RootBeanDefinition defn = new RootBeanDefinition(optionalService)
        defn.lazyInit = true
        registry.registerBeanDefinition('optionalSignatureService', defn)
    }
}

class LazyRootBeanDefinitionWithOptionalSignatureNoImportSpec extends Specification implements GrailsUnitTest {

    @Configuration(proxyBeanMethods = false)
    @Import(LazyOptionalSignatureRegistrar)
    static class Own {

        @Bean
        String optionalSignatureCheck() { 'refreshed-ok' }
    }

    void "a lazy RootBeanDefinition with an optional absent return type does not fail candidate inspection without spec @Import"() {
        expect:
        applicationContext.getBean('optionalSignatureCheck') == 'refreshed-ok'
        applicationContext.containsBeanDefinition('optionalSignatureService')
    }
}

@Import(DummyOrderedTestImport)
class LazyRootBeanDefinitionWithOptionalSignatureWithImportSpec extends Specification implements GrailsUnitTest {

    @Configuration(proxyBeanMethods = false)
    @Import(LazyOptionalSignatureRegistrar)
    static class Own {

        @Bean
        String optionalSignatureCheck() { 'refreshed-with-import-ok' }
    }

    void "a lazy RootBeanDefinition with an optional absent return type does not fail candidate inspection with spec @Import"() {
        expect:
        applicationContext.getBean('optionalSignatureCheck') == 'refreshed-with-import-ok'
        applicationContext.containsBeanDefinition('optionalSignatureService')
    }
}

// --- Regression coverage for Thread 6: Second definition of already-parsed full @Configuration retains CGLIB interception ---

class AlreadyParsedSingletonItem {
}

@Configuration
class AlreadyParsedFullConfig {

    @Bean
    AlreadyParsedSingletonItem alreadyParsedSingletonItem() {
        new AlreadyParsedSingletonItem()
    }
}

class SecondFullConfigDefinitionRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('secondFullConfig', new RootBeanDefinition(AlreadyParsedFullConfig))
    }
}

@Import(AlreadyParsedFullConfig)
class SecondDefinitionOfAlreadyParsedFullConfigRetainsSingletonInterceptionSpec extends Specification
        implements GrailsUnitTest {

    @Configuration
    @Import(SecondFullConfigDefinitionRegistrar)
    static class Nested {
    }

    void "a second RootBeanDefinition of an already-parsed full @Configuration is enhanced and returns the managed singleton"() {
        given:
        AlreadyParsedFullConfig second = applicationContext.getBean('secondFullConfig', AlreadyParsedFullConfig)
        AlreadyParsedSingletonItem managed = applicationContext.getBean('alreadyParsedSingletonItem', AlreadyParsedSingletonItem)

        expect:
        second.alreadyParsedSingletonItem().is(managed)
    }
}

// --- Regression coverage for Thread 7: Repeated @PropertySource name keeps next distinct source highest precedence ---

class RepeatedPsDisabledMarker {

    final String origin

    RepeatedPsDisabledMarker(String origin) {
        this.origin = origin
    }
}

@Configuration
@PropertySource(name = 'a', value = 'classpath:org/grails/testing/ps-default.properties')
@PropertySource(name = 'b', value = 'classpath:org/grails/testing/ps-override.properties')
class RepeatedPsDefaultsConfig {
}

@Import(RepeatedPsDefaultsConfig)
class RepeatedPropertySourceNameKeepsNextDistinctSourceHighestPrecedenceSpec extends Specification
        implements GrailsUnitTest {

    @Configuration
    @PropertySource(name = 'a', value = 'classpath:org/grails/testing/ps-default.properties')
    @PropertySource(name = 'c', value = 'classpath:org/grails/testing/ps-default.properties')
    static class Own {

        @Bean
        @ConditionalOnProperty(name = 'test.ps.enabled', havingValue = 'false')
        RepeatedPsDisabledMarker disabledMarker() {
            new RepeatedPsDisabledMarker('from-c-over-b')
        }

        @Bean
        String checkDisabledMarker(RepeatedPsDisabledMarker disabledMarker) {
            disabledMarker.origin
        }
    }

    void "a repeated @PropertySource name does not lower the precedence of the next distinct @PropertySource below earlier phases"() {
        expect:
        applicationContext.getBean('checkDisabledMarker') == 'from-c-over-b'
        applicationContext.environment.getProperty('test.ps.enabled') == 'false'
    }
}
