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

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import java.util.concurrent.Executor
import java.util.function.UnaryOperator

import jakarta.servlet.ServletContext

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.core.task.AsyncTaskExecutor
import org.springframework.core.task.TaskDecorator
import org.springframework.core.task.support.CompositeTaskDecorator
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

import grails.async.PromiseFactory
import grails.async.Promises
import grails.plugins.Plugin
import grails.async.web.WebPromises
import org.grails.async.factory.PromiseFactoryBuilder
import org.grails.async.factory.future.VirtualThreadPromiseFactory
import org.grails.plugins.web.async.mvc.AsyncActionResultTransformer

/**
 * Async support for the Grails 2.0. Doesn't do much right now, most logic handled
 * by the compile time transform.
 *
 * @author Graeme Rocher
 * @since 2.0
 */
@CompileStatic
@Slf4j
class ControllersAsyncGrailsPlugin extends Plugin {

    def grailsVersion = '8.0.0-SNAPSHOT > *'
    def loadAfter = ['controllers']

    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            registry.registerBean('asyncPromiseResponseActionResultTransformer', AsyncActionResultTransformer)
            registry.registerBean('grailsWebRequestTaskDecorator', TaskDecorator) {
                it.supplier { new GrailsWebRequestTaskDecorator() }
            }
            // Defined ahead of the listener, which has the same order, so Spring Boot still registers the filters first
            registry.registerBean('grailsJettyExceptionFilterRegistration', FilterRegistrationBean) {
                it.supplier { context -> new JettyExceptionFilter.Registration(context.beanProvider(ServletContext)) }
            }
            // Registered ahead of the other request listeners, so the container tells it last that a dispatch has ended,
            // once the listeners of the application, which can still use the request then, have been told
            registry.registerBean('grailsTaskRequestListener', ServletListenerRegistrationBean) {
                it.supplier {
                    new ServletListenerRegistrationBean<TaskRequestListener>(new TaskRequestListener()).tap {
                        order = Ordered.HIGHEST_PRECEDENCE
                    }
                }
            }
            registry.registerBean('grailsPromiseExecutor', AsyncTaskExecutor) {
                it.fallback()
                it.supplier { context ->
                    List<TaskDecorator> decorators = context.beanProvider(TaskDecorator).orderedStream().toList()
                    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor()
                    executor.threadNamePrefix = 'grails-promise-'
                    executor.corePoolSize = 8
                    if (decorators) {
                        executor.taskDecorator = new CompositeTaskDecorator(decorators)
                    }
                    return executor
                }
            }
            registry.registerBean('grailsPromiseFactory', PromiseFactory) {
                it.supplier { context ->
                    AsyncTaskExecutor executor
                    String executorName = 'applicationTaskExecutor'
                    try {
                        executor = context.bean('applicationTaskExecutor', AsyncTaskExecutor)
                    }
                    catch (NoSuchBeanDefinitionException missing) {
                        if (missing.beanName != 'applicationTaskExecutor') {
                            throw missing
                        }
                        executor = context.bean('grailsPromiseExecutor', AsyncTaskExecutor)
                        executorName = 'grailsPromiseExecutor'
                    }
                    CompositeTaskDecorator decorator = new CompositeTaskDecorator(context.beanProvider(TaskDecorator).orderedStream().toList())
                    UnaryOperator<Executor> decorateExecutor = (Executor owned) -> {
                        Executor decorated = (Runnable task) -> owned.execute(decorator.decorate(task))
                        return decorated
                    }
                    PromiseFactory promiseFactory = PromiseFactoryBuilder.build(executor, decorateExecutor)
                    String execution = promiseFactory instanceof VirtualThreadPromiseFactory ? 'owned virtual-thread executor' : executorName
                    log.debug('Created promise factory {} with {}', promiseFactory.class.name, execution)
                    Promises.setPromiseFactory(promiseFactory)
                    WebPromises.setPromiseFactory(promiseFactory)
                    return promiseFactory
                }
            }
        }
    }
}
