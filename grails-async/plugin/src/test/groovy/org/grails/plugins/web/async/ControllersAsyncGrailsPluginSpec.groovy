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
package org.grails.plugins.web.async

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import jakarta.servlet.Filter
import jakarta.servlet.ServletContext
import jakarta.servlet.ServletRequestListener

import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.boot.web.servlet.ServletContextInitializer
import org.springframework.boot.web.servlet.ServletContextInitializerBeans
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean
import org.springframework.core.Ordered
import org.springframework.core.env.StandardEnvironment
import org.springframework.mock.env.MockEnvironment
import org.springframework.core.task.AsyncTaskExecutor
import org.springframework.core.task.TaskDecorator
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.support.TaskExecutorAdapter
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.context.support.GenericApplicationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.beans.factory.BeanCreationException
import org.springframework.beans.factory.BeanNotOfRequiredTypeException

import grails.async.PromiseFactory
import grails.async.Promises
import grails.async.web.StreamItemRenderer
import grails.async.web.WebPromises
import grails.events.bus.EventBus
import org.grails.events.bus.spring.EventBusFactoryBean
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.plugins.web.async.mvc.AsyncActionResultTransformer
import org.grails.plugins.web.async.mvc.DefaultStreamItemRenderer
import org.grails.plugins.web.async.mvc.JacksonStreamItemRenderer
import org.grails.plugins.web.async.mvc.PublisherActionResultTransformer
import reactor.core.publisher.Flux

import spock.lang.Issue
import spock.lang.Specification

class ControllersAsyncGrailsPluginSpec extends Specification {

    void cleanup() {
        grails.async.Promises.promiseFactory = null
        grails.async.web.WebPromises.promiseFactory = null
    }

    void "beanRegistrar registers the async promise beans"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()

        when:
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)

        then:
        beanFactory.getBeanDefinition('asyncPromiseResponseActionResultTransformer').beanClassName == AsyncActionResultTransformer.name
        beanFactory.getBeanDefinition('grailsPromiseFactory').beanClassName == PromiseFactory.name
        beanFactory.getBeanDefinition('grailsWebRequestTaskDecorator').beanClassName == TaskDecorator.name
        beanFactory.getBeanDefinition('grailsPromiseExecutor').fallback
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the exception filter goes ahead of the filters and leaves the initializers of the application after them'() {
        given: 'a filter registration and an initializer of another kind of the application'
        final beanFactory = new DefaultListableBeanFactory()
        beanFactory.registerSingleton('servletContext', new MockServletContext())
        final applicationFilter = new FilterRegistrationBean<Filter>({ request, response, chain -> chain.doFilter(request, response) } as Filter)
        beanFactory.registerSingleton('applicationFilter', applicationFilter)
        final applicationInitializer = { ServletContext servletContext -> } as ServletContextInitializer
        beanFactory.registerSingleton('applicationInitializer', applicationInitializer)
        final registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)

        when: 'Spring Boot puts the initializers in the order it runs them'
        final initializers = new ServletContextInitializerBeans(beanFactory).toList()
        final exceptionFilter = beanFactory.getBean('grailsJettyExceptionFilterRegistration')

        then: 'the exception filter is registered first, and the initializer once the filters are'
        initializers.indexOf(exceptionFilter) == 0
        initializers.indexOf(applicationFilter) < initializers.indexOf(applicationInitializer)

        and: 'the container is not Jetty'
        !exceptionFilter.enabled
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the request listener goes ahead of the listeners of the application, so the container tells it last that a dispatch has ended'() {
        given: 'a listener registration of the application ordered ahead of those whose order is not set, and a listener bean'
        final beanFactory = new DefaultListableBeanFactory()
        beanFactory.registerSingleton('servletContext', new MockServletContext())
        final applicationListener = new ServletListenerRegistrationBean<ServletRequestListener>(new ServletRequestListener() {}).tap {
            order = 0
        }
        beanFactory.registerSingleton('applicationListener', applicationListener)
        final applicationListenerBean = new ServletRequestListener() {}
        beanFactory.registerSingleton('applicationListenerBean', applicationListenerBean)
        final registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)

        when: 'Spring Boot puts the initializers in the order it runs them'
        final initializers = new ServletContextInitializerBeans(beanFactory).toList()
        final listeners = initializers.findAll { it instanceof ServletListenerRegistrationBean }*.listener

        then: 'the listener of the plugin is registered first'
        listeners.size() == 3
        listeners[0] instanceof TaskRequestListener
        listeners[1].is(applicationListener.listener)
        listeners[2].is(applicationListenerBean)

        and: 'the exception filter is still registered ahead of it'
        initializers.indexOf(beanFactory.getBean('grailsJettyExceptionFilterRegistration')) == 0
    }

    void "beanRegistrar registers the beans that stream a Publisher as server-sent events"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()

        when:
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)

        then:
        beanFactory.getBeanDefinition('publisherActionResultTransformer').beanClassName == PublisherActionResultTransformer.name
        beanFactory.getBeanDefinition('defaultStreamItemRenderer').beanClassName == DefaultStreamItemRenderer.name
        beanFactory.getBeanDefinition('jacksonStreamItemRenderer').beanClassName == JacksonStreamItemRenderer.name
        beanFactory.getBean('publisherActionResultTransformer', PublisherActionResultTransformer).timeout == null
    }

    void "the streaming beans are not registered when grails.async.streaming.enabled is false"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def environment = new MockEnvironment().withProperty(ControllersAsyncGrailsPlugin.STREAMING_ENABLED, 'false')
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()

        when:
        new BeanRegistryAdapter(beanFactory, environment, registrar.getClass()).register(registrar)

        then:
        !beanFactory.containsBeanDefinition('publisherActionResultTransformer')
        !beanFactory.containsBeanDefinition('defaultStreamItemRenderer')
        !beanFactory.containsBeanDefinition('jacksonStreamItemRenderer')
        beanFactory.containsBeanDefinition('asyncPromiseResponseActionResultTransformer')
    }

    void "the transformer streams through every renderer in order with the configured timeout"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def environment = new MockEnvironment().withProperty(ControllersAsyncGrailsPlugin.STREAMING_TIMEOUT, '2m')
        beanFactory.registerSingleton('shoutingStreamItemRenderer', new ShoutingStreamItemRenderer())
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, environment, registrar.getClass()).register(registrar)
        def request = new MockHttpServletRequest(new MockServletContext())
        request.asyncSupported = true
        def response = new MockHttpServletResponse()
        def webRequest = new GrailsWebRequest(request, response, request.servletContext)

        when:
        PublisherActionResultTransformer transformer = beanFactory.getBean('publisherActionResultTransformer', PublisherActionResultTransformer)
        transformer.transformActionResult(webRequest, '/stream/index', Flux.just('hi', [count: 1]))

        then:
        transformer.timeout == Duration.ofMinutes(2)
        response.contentAsString == 'data: HI\n\ndata: {"count":1}\n\nevent: complete\ndata: \n\n'
    }

    void "a renderer that is not Ordered, registered after the plugin's beans, still wins over the built-in ones"() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)
        StreamItemRenderer unordered = { Object item -> item instanceof Map ? 'a map' : null } as StreamItemRenderer
        beanFactory.registerSingleton('applicationStreamItemRenderer', unordered)
        def request = new MockHttpServletRequest(new MockServletContext())
        request.asyncSupported = true
        def response = new MockHttpServletResponse()
        def webRequest = new GrailsWebRequest(request, response, request.servletContext)

        when:
        PublisherActionResultTransformer transformer = beanFactory.getBean('publisherActionResultTransformer', PublisherActionResultTransformer)
        transformer.transformActionResult(webRequest, '/stream/index', Flux.just([count: 1], 'text', 7))

        then: 'the map goes to the application renderer, the rest to the built-in ones'
        response.contentAsString == 'data: a map\n\ndata: text\n\ndata: 7\n\nevent: complete\ndata: \n\n'
    }

    static class ShoutingStreamItemRenderer implements StreamItemRenderer, Ordered {

        @Override
        String render(Object item) {
            item instanceof CharSequence ? item.toString().toUpperCase() : null
        }

        @Override
        int getOrder() {
            Ordered.HIGHEST_PRECEDENCE
        }

    }

    void 'promise factory uses the application task executor'() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        AsyncTaskExecutor executor = new TaskExecutorAdapter(new SyncTaskExecutor())
        beanFactory.registerSingleton('applicationTaskExecutor', executor)
        beanFactory.registerSingleton('taskScheduler', new ThreadPoolTaskScheduler())
        beanFactory.registerSingleton('otherExecutor', new TaskExecutorAdapter(new SyncTaskExecutor()))
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)

        when:
        PromiseFactory promiseFactory = beanFactory.getBean('grailsPromiseFactory', PromiseFactory)

        then:
        promiseFactory.createPromise { Thread.currentThread() }.get().is(Thread.currentThread())
    }

    void 'promise factory uses a managed fallback executor when Boot does not provide one'() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        beanFactory.registerSingleton('taskScheduler', new ThreadPoolTaskScheduler())
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)

        when:
        PromiseFactory promiseFactory = beanFactory.getBean('grailsPromiseFactory', PromiseFactory)
        Thread worker = promiseFactory.createPromise { Thread.currentThread() }.get()

        then:
        worker.name.startsWith('grails-promise-')

        cleanup:
        beanFactory.destroySingletons()
    }

    void 'fallback executes dependent promises concurrently'() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)
        def factory = beanFactory.getBean('grailsPromiseFactory', PromiseFactory)
        def released = new CountDownLatch(1)

        when:
        def first = factory.createPromise { released.await(5, TimeUnit.SECONDS) }
        def second = factory.createPromise { released.countDown() }

        then:
        first.get(10, TimeUnit.SECONDS)
        second.get(10, TimeUnit.SECONDS) == null

        cleanup:
        released.countDown()
        beanFactory.destroySingletons()
    }

    void 'virtual thread opt-in retains composed decorators and asynchronous events'() {
        given:
        String previous = System.getProperty('grails.async.promiseFactory')
        System.setProperty('grails.async.promiseFactory', 'virtual-thread')
        def context = new GenericApplicationContext()
        def decorated = new AtomicInteger()
        TaskDecorator custom = (Runnable task) -> {
            Runnable work = () -> {
                decorated.incrementAndGet()
                task.run()
            }
            return work
        }
        context.beanFactory.registerSingleton('customDecorator', custom)
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(context.defaultListableBeanFactory, context.environment, registrar.class).register(registrar)
        context.registerBean('eventBus', EventBusFactoryBean)
        context.refresh()
        def factory = context.getBean('grailsPromiseFactory', PromiseFactory)
        def servletContext = new MockServletContext()
        def request = new MockHttpServletRequest(servletContext)
        request.asyncSupported = true
        RequestContextHolder.setRequestAttributes(new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext))
        def delivered = new LinkedBlockingQueue<List>()
        context.getBean('eventBus', EventBus).on('test') {
            delivered.add([Thread.currentThread().isVirtual(), GrailsWebRequest.lookup() != null])
        }

        expect:
        Promises.task { Thread.currentThread().isVirtual() && GrailsWebRequest.lookup() != null }.get(5, TimeUnit.SECONDS)
        WebPromises.task { Thread.currentThread().isVirtual() && GrailsWebRequest.lookup() != null }.get(5, TimeUnit.SECONDS)

        when:
        context.getBean('eventBus', EventBus).notify('test', 'value')

        then:
        delivered.poll(5, TimeUnit.SECONDS) == [true, true]
        decorated.get() >= 3

        when:
        context.close()
        factory.createPromise { 1 }

        then:
        thrown(RejectedExecutionException)

        cleanup:
        context.close()
        RequestContextHolder.resetRequestAttributes()
        if (previous == null) {
            System.clearProperty('grails.async.promiseFactory')
        }
        else {
            System.setProperty('grails.async.promiseFactory', previous)
        }
    }

    void 'a mistyped named application executor fails visibly instead of silently falling back'() {
        given:
        def beanFactory = new DefaultListableBeanFactory()
        beanFactory.registerSingleton('applicationTaskExecutor', new SyncTaskExecutor())
        def registrar = new ControllersAsyncGrailsPlugin().beanRegistrar()
        new BeanRegistryAdapter(beanFactory, new StandardEnvironment(), registrar.class).register(registrar)

        when:
        beanFactory.getBean('grailsPromiseFactory')

        then:
        def failure = thrown(BeanCreationException)
        failure.mostSpecificCause instanceof BeanNotOfRequiredTypeException

        cleanup:
        beanFactory.destroySingletons()
    }
}
