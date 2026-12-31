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
package org.grails.plugins.web.rest.render

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.util.ConcurrentReferenceHashMap
import org.springframework.web.accept.ContentNegotiationManager
import org.springframework.web.accept.FixedContentNegotiationStrategy
import org.springframework.web.method.ControllerAdviceBean
import org.springframework.web.method.support.HandlerMethodReturnValueHandler
import org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor
import org.springframework.web.servlet.mvc.method.annotation.JsonViewResponseBodyAdvice
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter
import org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice

import org.grails.plugins.web.rest.render.json.GrailsMapperJsonConverter

/**
 * Resolves the message converters Spring MVC ends up configured with at response time.
 *
 * <p>Renderers need the same converter list, in the same order, that the handler adapter uses.
 * Injecting the adapter to read them forces the whole MVC infrastructure to be created from a
 * renderer bean, which risks circular dependencies and defeats lazy startup. A provider delays
 * that lookup until a response is written and works without deprecated MVC callbacks.</p>
 *
 * @since 9.0
 */
@CompileStatic
class SpringMessageConverters implements ApplicationContextAware {

    /** The response body advice Spring MVC adds where Jackson is present, as its configuration adds it to the adapter. */
    static final List<Object> DEFAULT_RESPONSE_BODY_ADVICE = List.<Object>of(new JsonViewResponseBodyAdvice())

    /** How many converters, and types of each, are kept; a response beyond that builds what it writes with. */
    private static final int MAX_CACHED = 64

    private static final String MVC_HANDLER_ADAPTER = 'requestMappingHandlerAdapter'

    /**
     * The singleton holder of each bean factory, weakly referenced, so that a response does not look it up. It is kept
     * for the bean factory rather than for the context, since a context that is refreshed may get a new one.
     */
    private static final Map<BeanFactory, SpringMessageConverters> HOLDERS =
            new ConcurrentReferenceHashMap<BeanFactory, SpringMessageConverters>(
                    16, ConcurrentReferenceHashMap.ReferenceType.WEAK)

    private ObjectProvider<RequestMappingHandlerAdapter> handlerAdapter

    /**
     * The adapter once the provider has one that is a singleton: until then, as before MVC is initialized or where the
     * adapter is of another scope, the provider is asked again.
     */
    private volatile RequestMappingHandlerAdapter resolvedHandlerAdapter

    private volatile AdapterConverters adapterConverters

    private final ConcurrentMap<ConverterKey, ConcurrentMap<MediaType, RequestResponseBodyMethodProcessor>> responseBodyHandlers =
            new ConcurrentHashMap<>()

    private final ConcurrentMap<JacksonJsonHttpMessageConverter, GrailsMapperJsonConverter> grailsConverters =
            new ConcurrentHashMap<>()

    /** The manager a slice without the handler adapter negotiates with, which a web unit test registers. */
    @Autowired(required = false)
    @Qualifier('mvcContentNegotiationManager')
    ObjectProvider<ContentNegotiationManager> contentNegotiationManager

    private volatile List<HttpMessageConverter<?>> converters = List.of()

    private volatile HttpEntityMethodProcessor sliceEntityHandler

    private ApplicationContext applicationContext

    private volatile List<Object> responseBodyAdvice

    /** Whether the advice stays the same, so that a handler may keep it: a subclass may give other advice each time. */
    private final boolean stableAdvice = getClass() == SpringMessageConverters

    ObjectProvider<RequestMappingHandlerAdapter> getHandlerAdapter() {
        return handlerAdapter
    }

    @Autowired(required = false)
    void setHandlerAdapter(@Qualifier(MVC_HANDLER_ADAPTER) ObjectProvider<RequestMappingHandlerAdapter> handlerAdapter) {
        this.handlerAdapter = handlerAdapter
        this.resolvedHandlerAdapter = null
        this.adapterConverters = null
    }

    /**
     * The holder a context declares, looked up once for each bean factory of the context where it is a singleton.
     *
     * @param context the context, which may be {@code null}
     * @return the holder, or {@code null} where the context has none
     */
    static SpringMessageConverters findIn(ApplicationContext context) {
        if (context == null) {
            return null
        }
        // a context that is not refreshed yet, or is closed, has none, and the lookup fails as that of any bean does
        ConfigurableListableBeanFactory beanFactory = activeBeanFactory(context)
        SpringMessageConverters holder = beanFactory != null ? HOLDERS.get(beanFactory) : null
        if (holder == null) {
            holder = context.getBeanProvider(SpringMessageConverters).getIfAvailable()
            if (holder != null && beanFactory != null && isSingletonHolder(beanFactory, holder)) {
                HOLDERS.put(beanFactory, holder)
            }
        }
        return holder
    }

    /**
     * Whether a holder is a singleton of the nearest bean factory that declares holders, which is the one the lookup
     * takes it from, and which declares no holder of another scope. The names are asked of that bean factory itself,
     * since a bean of its child may have the name of a holder.
     */
    private static boolean isSingletonHolder(ConfigurableListableBeanFactory beanFactory, SpringMessageConverters holder) {
        ConfigurableListableBeanFactory declaring = beanFactory
        while (declaring != null) {
            String[] names = declaring.getBeanNamesForType(SpringMessageConverters)
            if (names.length > 0) {
                return names.every { String name -> declaring.isSingleton(name) } &&
                        names.any { String name -> isCreatedSingleton(declaring, name, holder) }
            }
            declaring = parentOf(declaring)
        }
        return false
    }

    /** Whether a bean is the singleton of a name in a bean factory, without creating the singleton where it is not yet. */
    private static boolean isCreatedSingleton(ConfigurableListableBeanFactory beanFactory, String name, Object bean) {
        return beanFactory.containsSingleton(name) && beanFactory.getSingleton(name).is(bean)
    }

    /** The bean factory of a context, or {@code null} where the context is not active or does not expose it. */
    private static ConfigurableListableBeanFactory activeBeanFactory(ApplicationContext context) {
        if (context instanceof ConfigurableApplicationContext && ((ConfigurableApplicationContext) context).isActive()) {
            return ((ConfigurableApplicationContext) context).getBeanFactory()
        }
        return null
    }

    private static ConfigurableListableBeanFactory parentOf(ConfigurableListableBeanFactory beanFactory) {
        BeanFactory parent = beanFactory.getParentBeanFactory()
        return parent instanceof ConfigurableListableBeanFactory ? (ConfigurableListableBeanFactory) parent : null
    }

    @Override
    void setApplicationContext(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext
    }

    /**
     * The advice Spring MVC's handler adapter writes the body of a response with: the application's
     * {@code @ControllerAdvice} beans that are {@code ResponseBodyAdvice}, found as the adapter finds them, which apply to
     * the controllers they are for, ahead of the advice Spring MVC adds where Jackson is present.
     *
     * @return the advice, found when a response first needs it
     */
    List<Object> getResponseBodyAdvice() {
        List<Object> advice = responseBodyAdvice
        if (advice == null) {
            advice = []
            if (applicationContext != null) {
                for (ControllerAdviceBean adviceBean : ControllerAdviceBean.findAnnotatedBeans(applicationContext)) {
                    Class<?> beanType = adviceBean.beanType
                    if (beanType != null && ResponseBodyAdvice.isAssignableFrom(beanType)) {
                        advice.add(adviceBean)
                    }
                }
            }
            advice.addAll(DEFAULT_RESPONSE_BODY_ADVICE)
            advice = Collections.unmodifiableList(advice)
            responseBodyAdvice = advice
        }
        return advice
    }

    void setConverters(List<HttpMessageConverter<?>> converters) {
        // Lightweight web test slices have no MVC handler adapter. They supply their converters
        // here; production always uses the handler adapter's final list when it is available.
        this.converters = Collections.unmodifiableList(converters)
        this.sliceEntityHandler = null
        this.resolvedHandlerAdapter = null
        this.adapterConverters = null
        this.responseBodyHandlers.clear()
        this.grailsConverters.clear()
    }

    /**
     * @return the converters MVC is configured with, or an empty list before initialization; read
     * when a response is written so that every configurer's contribution is included
     */
    List<HttpMessageConverter<?>> getConverters() {
        RequestMappingHandlerAdapter adapter = resolveHandlerAdapter()
        if (adapter == null) {
            return converters
        }
        // the view follows changes to the adapter's list, so a new one is needed only where the list is replaced
        List<HttpMessageConverter<?>> source = adapter.messageConverters
        AdapterConverters cached = adapterConverters
        if (cached == null || !cached.source.is(source)) {
            cached = new AdapterConverters(source)
            adapterConverters = cached
        }
        return cached.unmodifiable
    }

    /**
     * The handler that writes a value with a converter, in a type, with the response body advice of the application. It
     * keeps no state of a response, so it is shared by the responses the converter writes in the type, as Spring MVC's
     * handler adapter shares its own. A subclass, whose advice may differ for each response, gets a new handler for each.
     *
     * @param converter the converter, which is not one made for a single response
     * @param type the type
     * @return the handler
     */
    RequestResponseBodyMethodProcessor responseBodyHandler(HttpMessageConverter<?> converter, MediaType type) {
        if (!stableAdvice) {
            return newResponseBodyHandler(converter, type, getResponseBodyAdvice())
        }
        ConverterKey key = new ConverterKey(converter)
        ConcurrentMap<MediaType, RequestResponseBodyMethodProcessor> byType = responseBodyHandlers.get(key)
        RequestResponseBodyMethodProcessor handler = byType != null ? byType.get(type) : null
        if (handler == null) {
            handler = newResponseBodyHandler(converter, type, getResponseBodyAdvice())
            if (byType == null && responseBodyHandlers.size() < MAX_CACHED) {
                responseBodyHandlers.putIfAbsent(key,
                        new ConcurrentHashMap<MediaType, RequestResponseBodyMethodProcessor>())
                byType = responseBodyHandlers.get(key)
            }
            if (byType != null && byType.size() < MAX_CACHED) {
                byType.put(type, handler)
            }
        }
        return handler
    }

    /**
     * @param converter the converter
     * @param type the type it writes in
     * @param advice the response body advice, which is the advice Spring MVC adds by default where there is none
     * @return a new handler that writes a value with the converter, in the type
     */
    static RequestResponseBodyMethodProcessor newResponseBodyHandler(HttpMessageConverter<?> converter, MediaType type,
                                                                     List<Object> advice) {
        List<HttpMessageConverter<?>> writers = new ArrayList<HttpMessageConverter<?>>(1)
        writers.add(converter)
        return new RequestResponseBodyMethodProcessor(
                writers, new ContentNegotiationManager(new FixedContentNegotiationStrategy(type)),
                advice ?: DEFAULT_RESPONSE_BODY_ADVICE)
    }

    /**
     * @param source an application's converter
     * @return the converter kept for it that writes with the Grails mapper, without a projection, or {@code null}
     */
    GrailsMapperJsonConverter getGrailsConverter(JacksonJsonHttpMessageConverter source) {
        return grailsConverters.get(source)
    }

    /**
     * Keeps the converter that writes with the Grails mapper derived from that of an application's converter.
     *
     * @param source the application's converter
     * @param derived the converter derived from it, without a projection
     */
    void keepGrailsConverter(JacksonJsonHttpMessageConverter source, GrailsMapperJsonConverter derived) {
        if (grailsConverters.size() < MAX_CACHED || grailsConverters.containsKey(source)) {
            grailsConverters.put(source, derived)
        }
    }

    /**
     * The handler Spring MVC writes a {@code ResponseEntity} a handler method returns with: the first of the handler
     * adapter's return value handlers that supports the return type, as the adapter selects it, which is built with
     * MVC's converters, content negotiation manager, {@code ResponseBodyAdvice} and {@code ErrorResponse.Interceptor}
     * beans. A slice without the adapter gets one built with its converters and content negotiation manager.
     *
     * @param returnType the return type the value is written as
     * @return the handler, or {@code null} where there are no converters
     */
    HandlerMethodReturnValueHandler entityHandler(MethodParameter returnType) {
        List<HandlerMethodReturnValueHandler> handlers = resolveHandlerAdapter()?.returnValueHandlers
        if (handlers != null) {
            return handlers.find { HandlerMethodReturnValueHandler handler -> handler.supportsReturnType(returnType) }
        }
        HttpEntityMethodProcessor handler = sliceEntityHandler
        if (handler == null && converters) {
            handler = entityHandler(converters, contentNegotiationManager?.getIfAvailable() ?: new ContentNegotiationManager())
            sliceEntityHandler = handler
        }
        return handler
    }

    /**
     * The handler Spring MVC writes a {@code ResponseEntity} with, built as its handler adapter builds it with the given
     * converters and content negotiation manager, without advice.
     *
     * @param converters the converters
     * @param contentNegotiationManager the content negotiation manager
     * @return the handler
     */
    static HttpEntityMethodProcessor entityHandler(List<HttpMessageConverter<?>> converters,
                                                   ContentNegotiationManager contentNegotiationManager) {
        return new HttpEntityMethodProcessor(converters, contentNegotiationManager)
    }

    private RequestMappingHandlerAdapter resolveHandlerAdapter() {
        RequestMappingHandlerAdapter adapter = resolvedHandlerAdapter
        if (adapter == null) {
            adapter = handlerAdapter?.getIfAvailable()
            if (adapter != null && isSingletonHandlerAdapter(adapter)) {
                resolvedHandlerAdapter = adapter
            }
        }
        return adapter
    }

    /**
     * Whether an adapter is the singleton of the conventional name, as Spring MVC's own is, rather than one of another
     * scope, or one that another bean the provider selects gives. The singleton is not created to tell, since it may be
     * a lazy one the provider did not select.
     */
    private boolean isSingletonHandlerAdapter(RequestMappingHandlerAdapter adapter) {
        ConfigurableListableBeanFactory declaring = activeBeanFactory(applicationContext)
        while (declaring != null && !declaring.containsLocalBean(MVC_HANDLER_ADAPTER)) {
            declaring = parentOf(declaring)
        }
        return declaring != null && isCreatedSingleton(declaring, MVC_HANDLER_ADAPTER, adapter)
    }

    /** A processor retains the exact converter it was built with, even if another converter compares equal. */
    @CompileStatic
    private static final class ConverterKey {

        private final HttpMessageConverter<?> converter

        ConverterKey(HttpMessageConverter<?> converter) {
            this.converter = converter
        }

        @Override
        boolean equals(Object other) {
            other instanceof ConverterKey && converter.is(((ConverterKey) other).converter)
        }

        @Override
        int hashCode() {
            System.identityHashCode(converter)
        }
    }

    @CompileStatic
    private static final class AdapterConverters {

        final List<HttpMessageConverter<?>> source

        final List<HttpMessageConverter<?>> unmodifiable

        AdapterConverters(List<HttpMessageConverter<?>> source) {
            this.source = source
            this.unmodifiable = Collections.unmodifiableList(source)
        }
    }
}
