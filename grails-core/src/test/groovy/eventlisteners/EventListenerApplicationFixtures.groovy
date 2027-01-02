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
package eventlisteners

import groovy.transform.CompileStatic

import org.springframework.aop.framework.autoproxy.BeanNameAutoProxyCreator
import org.springframework.aop.scope.ScopedProxyUtils
import org.springframework.beans.factory.config.BeanDefinitionHolder
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.Lazy
import org.springframework.context.annotation.Scope
import org.springframework.context.event.EventListener
import org.springframework.context.event.EventListenerMethodProcessor
import org.springframework.core.annotation.Order
import org.springframework.core.type.AnnotationMetadata

import grails.boot.config.EventListenerBeanFilter
import grails.boot.config.GrailsAutoConfiguration

/**
 * The beans of the corpus whose definitions configuration classes cannot declare: a lazy bean whose methods name a
 * class its class loader cannot load, and a scoped proxy.
 */
class ListenerCorpusRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        RootBeanDefinition namingMissingType = new RootBeanDefinition(HidingClassLoader.listenerNamingMissingType())
        namingMissingType.lazyInit = true
        registry.registerBeanDefinition('listenerNamingMissingType', namingMissingType)

        RootBeanDefinition scoped = new RootBeanDefinition(ScopedListener)
        scoped.scope = 'prototype'
        BeanDefinitionHolder proxy = ScopedProxyUtils.createScopedProxy(new BeanDefinitionHolder(scoped, 'scopedListener'), registry, true)
        registry.registerBeanDefinition(proxy.beanName, proxy.beanDefinition)
    }
}

/** The corpus: a listener in each place Spring finds one, and beans Spring finds none on. */
@Configuration
@Import(ListenerCorpusRegistrar)
class ListenerCorpus {

    @EventListener
    void onPingFromConfiguration(Ping ping) {
        Calls.record('listenerCorpus', 'onPingFromConfiguration')
    }

    @Bean
    DirectListener directListener() {
        new DirectListener()
    }

    @Bean
    QuietBean quietBean() {
        new QuietBean()
    }

    @Bean
    InterfaceListener interfaceListener() {
        new InterfaceListener()
    }

    @Bean
    DefaultMethodListener defaultMethodListener() {
        new DefaultMethodListener()
    }

    @Bean
    SuperclassListener superclassListener() {
        new SuperclassListener()
    }

    @Bean
    OverridingListener overridingListener() {
        new OverridingListener()
    }

    @Bean
    TraitListener traitListener() {
        new TraitListener()
    }

    @Bean
    ComposedListener composedListener() {
        new ComposedListener()
    }

    @Bean
    DeepComposedListener deepComposedListener() {
        new DeepComposedListener()
    }

    @Bean
    TransactionalListener transactionalListener() {
        new TransactionalListener()
    }

    @Bean
    RepeatedListener repeatedListener() {
        new RepeatedListener()
    }

    @Bean
    BridgedListener bridgedListener() {
        new BridgedListener()
    }

    @Bean
    PingTypedListener typedListener() {
        new PingTypedListener()
    }

    @Bean
    StaticListener staticListener() {
        new StaticListener()
    }

    @Bean
    PrivateListener privateListener() {
        new PrivateListener()
    }

    @Bean
    ListenerSwitch listenerSwitch() {
        new ListenerSwitch()
    }

    @Bean
    ConditionalListener conditionalListener() {
        new ConditionalListener()
    }

    @Bean
    @Scope('prototype')
    PrototypeListener prototypeListener() {
        new PrototypeListener()
    }

    @Bean
    @Lazy
    LazyListener lazyListener() {
        new LazyListener()
    }

    @Bean
    ProductFactoryBean productFactory() {
        new ProductFactoryBean()
    }

    @Bean
    CountingInterceptor countingInterceptor() {
        new CountingInterceptor()
    }

    @Bean
    static BeanNameAutoProxyCreator proxiedBeansCreator() {
        BeanNameAutoProxyCreator creator = new BeanNameAutoProxyCreator()
        creator.setBeanNames('proxied*')
        creator.setInterceptorNames('countingInterceptor')
        creator
    }

    @Bean
    ProxiedInterfaceListener proxiedInterfaceListener() {
        new ProxiedInterfaceListener()
    }

    @Bean
    ProxiedClassListener proxiedClassListener() {
        new ProxiedClassListener()
    }

    @Bean
    @Lazy
    ListeningController listeningController() {
        new ListeningController()
    }

    @Bean
    QuietController quietController() {
        new QuietController()
    }

    @Bean
    ListeningService listeningService() {
        new ListeningService()
    }

    @Bean
    SpringAnnotatedController springAnnotatedController() {
        new SpringAnnotatedController()
    }
}

/** The application: the corpus, with a controller and a service among its artefacts. */
@Import(ListenerCorpus)
class ListenerApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [ListeningController, QuietController, ListeningService]
    }
}

/** Leaves out the listeners of {@link DirectListener}. */
@Order(1)
@CompileStatic
class DirectListenerExcludingFilter implements EventListenerBeanFilter {

    @Override
    boolean include(String beanName, Class<?> beanClass, boolean included) {
        Calls.ASKED.add(beanName)
        beanClass.is(DirectListener) ? false : included
    }
}

/** Registers the listeners of the controller, which the setting leaves out. */
@Order(2)
@CompileStatic
class ControllerIncludingFilter implements EventListenerBeanFilter {

    @Override
    boolean include(String beanName, Class<?> beanClass, boolean included) {
        beanClass.is(ListeningController) ? true : included
    }
}

/** Asked after {@link DirectListenerExcludingFilter}, registers the listeners of {@link DirectListener} again. */
@Order(3)
@CompileStatic
class DirectListenerIncludingFilter implements EventListenerBeanFilter {

    @Override
    boolean include(String beanName, Class<?> beanClass, boolean included) {
        beanClass.is(DirectListener) ? true : included
    }
}

@Configuration
class ExcludingFilters {

    @Bean
    DirectListenerExcludingFilter directListenerExcludingFilter() {
        new DirectListenerExcludingFilter()
    }

    @Bean
    ControllerIncludingFilter controllerIncludingFilter() {
        new ControllerIncludingFilter()
    }
}

/** Spring's processor, declared in its place by the application. */
class CustomEventListenerMethodProcessor extends EventListenerMethodProcessor {
}

@Configuration
class ReincludingFilter {

    @Bean
    DirectListenerIncludingFilter directListenerIncludingFilter() {
        new DirectListenerIncludingFilter()
    }
}
