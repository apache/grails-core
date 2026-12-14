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

import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.type.AnnotationMetadata

import grails.compiler.beans.GrailsBeans
import grails.testing.services.ServiceUnitTest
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
