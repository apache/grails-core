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

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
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
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.Profile
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.ResourceLoader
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
