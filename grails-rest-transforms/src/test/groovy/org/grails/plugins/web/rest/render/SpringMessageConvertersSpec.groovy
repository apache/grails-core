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

import com.fasterxml.jackson.annotation.JsonView
import groovy.json.JsonSlurper
import spock.lang.Specification

import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.AutowireCandidateQualifier
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Scope
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.StringHttpMessageConverter
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext
import org.springframework.web.context.support.GenericWebApplicationContext
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice

import grails.util.GrailsWebMockUtil
import org.grails.plugins.web.rest.render.json.DefaultJsonRenderer
import org.grails.web.converters.jackson.GrailsJsonMapperCustomizer
import org.grails.web.util.GrailsApplicationAttributes

class SpringMessageConvertersSpec extends Specification {

    private static final String HANDLER_ADAPTER = 'requestMappingHandlerAdapter'

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'the handler adapter is asked for until there is one, and then kept where it is a singleton'() {
        given: 'a context with a singleton adapter, besides an adapter of another name that is not one'
        def converter = new StringHttpMessageConverter()
        def adapter = adapterWith(converter)
        def context = new GenericApplicationContext()
        context.beanFactory.registerSingleton(HANDLER_ADAPTER, adapter)
        context.registerBean('otherHandlerAdapter', RequestMappingHandlerAdapter, scoped(BeanDefinition.SCOPE_PROTOTYPE))
        context.refresh()
        ObjectProvider<RequestMappingHandlerAdapter> provider = Mock()
        def holder = new SpringMessageConverters()
        holder.applicationContext = context
        holder.handlerAdapter = provider

        when: 'the converters are read before MVC is initialized'
        def before = holder.converters

        then:
        1 * provider.getIfAvailable() >> null
        before == []

        when:
        def first = holder.converters
        def second = holder.converters

        then:
        1 * provider.getIfAvailable() >> adapter
        first == [converter]
        second.is(first)

        when:
        first.add(converter)

        then:
        thrown(UnsupportedOperationException)

        cleanup:
        context.close()
    }

    void 'a #scope scoped handler adapter is resolved for each response'() {
        given:
        def context = webContext()
        def prefixes = ['A', 'B', 'C'].iterator()
        context.registerBean(HANDLER_ADAPTER, RequestMappingHandlerAdapter,
                { adapterWith(new PrefixingStringConverter(prefixes.next())) }, scoped(scope))
        context.registerBean(SpringMessageConverters)
        refresh(context)

        expect:
        (1..3).collect { respond(context) } == ['Abody', 'Bbody', 'Cbody']

        cleanup:
        context.close()

        where:
        scope << [WebApplicationContext.SCOPE_REQUEST, BeanDefinition.SCOPE_PROTOTYPE]
    }

    void 'a handler adapter bean method annotated with a request scope is resolved for each response'() {
        given:
        def context = new AnnotationConfigWebApplicationContext()
        context.register(RequestScopedAdapterConfiguration)
        refresh(context)

        expect:
        (1..3).collect { respond(context) } == ['Abody', 'Bbody', 'Cbody']

        cleanup:
        context.close()
    }

    void 'a handler adapter made anew by a factory bean is resolved for each response'() {
        given:
        def context = webContext()
        context.registerBean(HANDLER_ADAPTER, NewAdapterFactoryBean)
        context.registerBean(SpringMessageConverters)
        refresh(context)

        expect:
        (1..3).collect { respond(context) } == ['Abody', 'Bbody', 'Cbody']

        cleanup:
        context.close()
    }

    void 'a prototype adapter chosen over the singleton of the conventional name is resolved for each response'() {
        given:
        def context = webContext()
        def prefixes = ['A', 'B', 'C'].iterator()
        context.registerBean(HANDLER_ADAPTER, RequestMappingHandlerAdapter,
                { adapterWith(new PrefixingStringConverter('singleton')) })
        context.registerBean('primaryHandlerAdapter', RequestMappingHandlerAdapter,
                { adapterWith(new PrefixingStringConverter(prefixes.next())) },
                { BeanDefinition definition ->
                    definition.scope = BeanDefinition.SCOPE_PROTOTYPE
                    definition.primary = true
                    ((AbstractBeanDefinition) definition).addQualifier(
                            new AutowireCandidateQualifier(Qualifier, HANDLER_ADAPTER))
                } as BeanDefinitionCustomizer)
        context.registerBean(SpringMessageConverters)
        refresh(context)

        expect:
        (1..3).collect { respond(context) } == ['Abody', 'Bbody', 'Cbody']

        cleanup:
        context.close()
    }

    void 'a lazy singleton adapter the provider does not select is not created'() {
        given: 'a conventional adapter that fails to be created, and a primary one of another scope'
        def context = webContext()
        def prefixes = ['A', 'B', 'C'].iterator()
        context.registerBean(HANDLER_ADAPTER, RequestMappingHandlerAdapter,
                { throw new IllegalStateException('the lazy adapter is not to be created') },
                { BeanDefinition definition -> definition.lazyInit = true } as BeanDefinitionCustomizer)
        context.registerBean('primaryHandlerAdapter', RequestMappingHandlerAdapter,
                { adapterWith(new PrefixingStringConverter(prefixes.next())) },
                { BeanDefinition definition ->
                    definition.scope = BeanDefinition.SCOPE_PROTOTYPE
                    definition.primary = true
                    ((AbstractBeanDefinition) definition).addQualifier(
                            new AutowireCandidateQualifier(Qualifier, HANDLER_ADAPTER))
                } as BeanDefinitionCustomizer)
        context.registerBean(SpringMessageConverters)
        refresh(context)

        expect:
        (1..3).collect { respond(context) } == ['Abody', 'Bbody', 'Cbody']
        !context.beanFactory.containsSingleton(HANDLER_ADAPTER)

        cleanup:
        context.close()
    }

    void 'the singleton adapter of a parent context is kept'() {
        given:
        def first = new StringHttpMessageConverter()
        def parent = new GenericApplicationContext()
        parent.beanFactory.registerSingleton(HANDLER_ADAPTER, adapterWith(first))
        parent.refresh()
        def context = new GenericApplicationContext(parent)
        context.refresh()
        def holder = new SpringMessageConverters()
        holder.applicationContext = context
        holder.handlerAdapter = context.getBeanProvider(RequestMappingHandlerAdapter)

        expect:
        holder.converters == [first]

        when: 'the singleton is replaced'
        parent.beanFactory.destroySingleton(HANDLER_ADAPTER)
        parent.beanFactory.registerSingleton(HANDLER_ADAPTER, adapterWith(new StringHttpMessageConverter()))

        then: 'the one resolved is kept'
        holder.converters == [first]

        cleanup:
        context.close()
        parent.close()
    }

    void 'the entity handler is that of the adapter of the request, and is kept with a singleton adapter'() {
        given:
        def context = webContext()
        context.registerBean(HANDLER_ADAPTER, RequestMappingHandlerAdapter,
                { adapterWith(new StringHttpMessageConverter()) }, scoped(scope))
        context.registerBean(SpringMessageConverters)
        refresh(context)
        def holder = context.getBean(SpringMessageConverters)
        def returnType = new MethodParameter(SpringMessageConvertersSpec.getDeclaredMethod('entity'), -1)

        when:
        def handlers = (1..2).collect {
            GrailsWebMockUtil.bindMockWebRequest(context)
            holder.entityHandler(returnType)
        }

        then:
        handlers.every { it != null }
        handlers[0].is(handlers[1]) == same

        cleanup:
        context.close()

        where:
        scope                               | same
        BeanDefinition.SCOPE_SINGLETON      | true
        WebApplicationContext.SCOPE_REQUEST | false
    }

    void 'the converters follow the list of the adapter, also one that replaces it'() {
        given:
        def first = new StringHttpMessageConverter()
        def second = new StringHttpMessageConverter()
        def adapter = adapterWith(first)
        def holder = holderWith(adapter)

        expect:
        holder.converters == [first]

        when: 'the list is added to'
        adapter.messageConverters.add(second)

        then:
        holder.converters == [first, second]

        when: 'the list is replaced'
        adapter.messageConverters = [second]

        then:
        holder.converters == [second]
    }

    void 'the converters a web test slice sets apply while there is no adapter'() {
        given:
        def first = new StringHttpMessageConverter()
        def second = new StringHttpMessageConverter()
        def holder = holderWith(null)

        when:
        holder.setConverters([first])

        then:
        holder.converters == [first]

        when:
        holder.setConverters([second])

        then:
        holder.converters == [second]
    }

    void 'setting converters asks for the handler adapter again'() {
        given:
        def first = new StringHttpMessageConverter()
        def second = new StringHttpMessageConverter()
        def context = new GenericApplicationContext()
        context.beanFactory.registerSingleton(HANDLER_ADAPTER, adapterWith(first))
        context.refresh()
        def holder = new SpringMessageConverters()
        holder.applicationContext = context
        holder.handlerAdapter = context.getBeanProvider(RequestMappingHandlerAdapter)

        expect:
        holder.converters == [first]

        when: 'the singleton is replaced'
        context.beanFactory.destroySingleton(HANDLER_ADAPTER)
        context.beanFactory.registerSingleton(HANDLER_ADAPTER, adapterWith(second))

        then: 'the one resolved is kept'
        holder.converters == [first]

        when:
        holder.setConverters([])

        then:
        holder.converters == [second]

        cleanup:
        context.close()
    }

    void 'the holder of a context is found, where the context has one'() {
        given:
        def context = new GenericApplicationContext()
        context.registerBean(SpringMessageConverters)
        context.refresh()
        def without = new GenericApplicationContext()
        without.refresh()

        expect:
        SpringMessageConverters.findIn(context).is(context.getBean(SpringMessageConverters))
        SpringMessageConverters.findIn(context).is(context.getBean(SpringMessageConverters))
        SpringMessageConverters.findIn(without) == null
        SpringMessageConverters.findIn(null) == null

        cleanup:
        context.close()
        without.close()
    }

    void 'a refreshed context responds with the beans of its new bean factory'() {
        given:
        def context = new AnnotationConfigWebApplicationContext()
        context.register(FirstConfiguration)
        refresh(context)

        when:
        def before = SpringMessageConverters.findIn(context)

        then:
        before.is(context.getBean(SpringMessageConverters))
        respond(context) == 'Abody1'
        respond(context) == 'Abody1'

        when: 'the same context is refreshed with other beans'
        context.register(SecondConfiguration)
        context.refresh()
        def after = SpringMessageConverters.findIn(context)

        then:
        !after.is(before)
        after.is(context.getBean(SpringMessageConverters))
        respond(context) == 'Bbody2'
        respond(context) == 'Bbody2'

        cleanup:
        context.close()
    }

    void 'a holder is not looked up in a context without a bean factory, and is found once it has one'() {
        given:
        def context = new AnnotationConfigWebApplicationContext()
        context.servletContext = new MockServletContext()
        context.register(FirstConfiguration)

        when:
        SpringMessageConverters.findIn(context)

        then:
        thrown(IllegalStateException)

        when:
        context.refresh()

        then:
        SpringMessageConverters.findIn(context).is(context.getBean(SpringMessageConverters))

        when:
        context.close()
        SpringMessageConverters.findIn(context)

        then:
        thrown(IllegalStateException)
    }

    void 'the holder of a context that does not expose its bean factory is looked up each time'() {
        given:
        def first = new SpringMessageConverters()
        def second = new SpringMessageConverters()
        ObjectProvider<SpringMessageConverters> provider = Stub() {
            getIfAvailable() >>> [first, second]
        }
        ApplicationContext context = Stub() {
            getBeanProvider(SpringMessageConverters) >> provider
        }

        expect:
        SpringMessageConverters.findIn(context).is(first)
        SpringMessageConverters.findIn(context).is(second)
    }

    void 'a holder that is not a singleton is looked up each time'() {
        given:
        def context = new GenericApplicationContext()
        context.registerBean('springMessageConverters', SpringMessageConverters, scoped(BeanDefinition.SCOPE_PROTOTYPE))
        context.refresh()

        expect:
        !SpringMessageConverters.findIn(context).is(SpringMessageConverters.findIn(context))

        cleanup:
        context.close()
    }

    void 'a parent holder that is not a singleton is looked up each time where a child bean has its name'() {
        given:
        def parent = new GenericApplicationContext()
        parent.registerBean('springMessageConverters', SpringMessageConverters,
                { BeanDefinition definition ->
                    definition.scope = BeanDefinition.SCOPE_PROTOTYPE
                    definition.primary = true
                } as BeanDefinitionCustomizer)
        if (otherSingleton) {
            parent.registerBean('otherMessageConverters', SpringMessageConverters)
        }
        parent.refresh()
        def context = new GenericApplicationContext(parent)
        context.beanFactory.registerSingleton('springMessageConverters', 'a bean of another type')
        context.refresh()

        when:
        def holders = (1..3).collect { SpringMessageConverters.findIn(context) }

        then:
        holders.every { it != null }
        !holders[0].is(holders[1])
        !holders[1].is(holders[2])
        !holders[0].is(holders[2])

        cleanup:
        context.close()
        parent.close()

        where: 'the parent has only that holder, or also a singleton that is not chosen'
        otherSingleton << [false, true]
    }

    void 'the singleton holder of a parent context is found from its child'() {
        given:
        def parent = new GenericApplicationContext()
        parent.registerBean(SpringMessageConverters)
        parent.refresh()
        def context = new GenericApplicationContext(parent)
        context.refresh()

        expect:
        (1..2).every { SpringMessageConverters.findIn(context).is(parent.getBean(SpringMessageConverters)) }

        cleanup:
        context.close()
        parent.close()
    }

    void 'a closed context that keeps its bean factory has no holder to find'() {
        given:
        def context = new GenericApplicationContext()
        context.registerBean(SpringMessageConverters)
        context.refresh()

        expect: 'the holder is found, and found again'
        SpringMessageConverters.findIn(context).is(context.getBean(SpringMessageConverters))
        SpringMessageConverters.findIn(context).is(context.getBean(SpringMessageConverters))

        when:
        context.close()
        SpringMessageConverters.findIn(context)

        then:
        thrown(IllegalStateException)
    }

    void 'the view of an action applies where a subclass gives #advice as its advice, with the arguments #arguments'() {
        given:
        def context = webContext()
        context.registerBean('springMessageConverters', SpringMessageConverters,
                { new GivenAdviceMessageConverters(advice) })
        refresh(context)
        def renderer = new DefaultJsonRenderer<Object>(Object)
        renderer.useSpringJson = true
        renderer.grailsJsonMapperCustomizer = new GrailsJsonMapperCustomizer()
        def converter = new JacksonJsonHttpMessageConverter()
        renderer.springHttpMessageConvertersSupplier = { [converter] }
        def webRequest = GrailsWebMockUtil.bindMockWebRequest(context)
        webRequest.request.setAttribute(GrailsApplicationAttributes.CONTROLLER, new ViewedBookController())
        webRequest.actionName = 'show'

        when:
        renderer.render(new ViewedBook(title: 'Grails', pages: 10, notes: 'internal'),
                new ServletRenderContext(webRequest, arguments))

        then:
        new JsonSlurper().parseText(webRequest.response.contentAsString) == written

        cleanup:
        context.close()

        where: 'the converter is shared by responses, or is made for one with a projection'
        advice | arguments             | written
        []     | [:]                   | [title: 'Grails', pages: 10]
        null   | [:]                   | [title: 'Grails', pages: 10]
        []     | [excludes: ['pages']] | [title: 'Grails']
        null   | [excludes: ['pages']] | [title: 'Grails']
    }

    void 'the advice a subclass gives for each request applies to its response'() {
        given:
        def context = webContext()
        context.registerBean('springMessageConverters', RequestAdviceMessageConverters)
        refresh(context)
        context.getBean(SpringMessageConverters).setConverters([new PrefixingStringConverter('')])

        expect:
        ['1', '2', '3'].collect { respond(context, it) } == ['body1', 'body2', 'body3']

        cleanup:
        context.close()
    }

    void 'a response body handler is shared by the responses a converter writes in a type'() {
        given:
        def holder = new SpringMessageConverters()
        def converter = new StringHttpMessageConverter()
        def handler = holder.responseBodyHandler(converter, MediaType.APPLICATION_JSON)

        expect:
        holder.responseBodyHandler(converter, MediaType.APPLICATION_JSON).is(handler)
        !holder.responseBodyHandler(converter, MediaType.TEXT_PLAIN).is(handler)
        !holder.responseBodyHandler(new StringHttpMessageConverter(), MediaType.APPLICATION_JSON).is(handler)

        when:
        holder.setConverters([converter])

        then:
        !holder.responseBodyHandler(converter, MediaType.APPLICATION_JSON).is(handler)
    }

    void 'the handler cache counts distinct converter instances even when they compare equal'() {
        given:
        def holder = new SpringMessageConverters()
        List<HttpMessageConverter<?>> converters = (1..65).collect { new PrefixingStringConverter(it.toString()) }
        def handlers = converters.collect { holder.responseBodyHandler(it, MediaType.TEXT_PLAIN) }

        expect:
        holder.responseBodyHandler(converters.first(), MediaType.TEXT_PLAIN).is(handlers.first())
        holder.responseBodyHandler(converters[63], MediaType.TEXT_PLAIN).is(handlers[63])
        !holder.responseBodyHandler(converters.last(), MediaType.TEXT_PLAIN).is(handlers.last())
    }

    private static GenericWebApplicationContext webContext() {
        def context = new GenericWebApplicationContext()
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context
    }

    private static void refresh(context) {
        def servletContext = new MockServletContext()
        context.servletContext = servletContext
        context.refresh()
        servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context)
    }

    /** The body written in a new request with the first of the converters the context has for the request. */
    private static String respond(WebApplicationContext context, String suffix = null) {
        def webRequest = GrailsWebMockUtil.bindMockWebRequest(context)
        webRequest.currentRequest.setAttribute(RequestAdviceMessageConverters.SUFFIX, suffix)
        def converter = SpringMessageConverters.findIn(context).converters.first()
        SpringResponseBody.write('body', new ServletRenderContext(webRequest), converter, MediaType.TEXT_PLAIN)
        webRequest.response.contentAsString
    }

    private static BeanDefinitionCustomizer scoped(String scope) {
        { BeanDefinition definition -> definition.scope = scope } as BeanDefinitionCustomizer
    }

    @SuppressWarnings('unused')
    private static ResponseEntity<Object> entity() {
        null
    }

    private static RequestMappingHandlerAdapter adapterWith(HttpMessageConverter<?> converter) {
        def adapter = new RequestMappingHandlerAdapter()
        adapter.messageConverters = new ArrayList<HttpMessageConverter<?>>([converter])
        adapter
    }

    private SpringMessageConverters holderWith(RequestMappingHandlerAdapter adapter) {
        def holder = new SpringMessageConverters()
        holder.handlerAdapter = Stub(ObjectProvider) {
            getIfAvailable() >> adapter
        }
        holder
    }
}

@Configuration
class RequestScopedAdapterConfiguration {

    private final Iterator<String> prefixes = ['A', 'B', 'C'].iterator()

    @Bean
    SpringMessageConverters springMessageConverters() {
        new SpringMessageConverters()
    }

    @Bean
    @Scope('request')
    RequestMappingHandlerAdapter requestMappingHandlerAdapter() {
        new RequestMappingHandlerAdapter(messageConverters: [new PrefixingStringConverter(prefixes.next())])
    }
}

@Configuration
class FirstConfiguration {

    @Bean
    SpringMessageConverters springMessageConverters() {
        new SpringMessageConverters()
    }

    @Bean
    RequestMappingHandlerAdapter requestMappingHandlerAdapter() {
        new RequestMappingHandlerAdapter(messageConverters: [new PrefixingStringConverter('A')])
    }

    @Bean
    SuffixingResponseBodyAdvice suffixingAdvice() {
        new SuffixingResponseBodyAdvice('1')
    }
}

@Configuration
class SecondConfiguration {

    @Bean
    RequestMappingHandlerAdapter requestMappingHandlerAdapter() {
        new RequestMappingHandlerAdapter(messageConverters: [new PrefixingStringConverter('B')])
    }

    @Bean
    SuffixingResponseBodyAdvice suffixingAdvice() {
        new SuffixingResponseBodyAdvice('2')
    }
}

class NewAdapterFactoryBean implements FactoryBean<RequestMappingHandlerAdapter> {

    private final Iterator<String> prefixes = ['A', 'B', 'C'].iterator()

    @Override
    RequestMappingHandlerAdapter getObject() {
        new RequestMappingHandlerAdapter(messageConverters: [new PrefixingStringConverter(prefixes.next())])
    }

    @Override
    Class<?> getObjectType() {
        RequestMappingHandlerAdapter
    }

    @Override
    boolean isSingleton() {
        false
    }
}

/** Gives the advice of the current request. */
class RequestAdviceMessageConverters extends SpringMessageConverters {

    static final String SUFFIX = 'suffix'

    @Override
    List<Object> getResponseBodyAdvice() {
        def suffix = RequestContextHolder.currentRequestAttributes().getAttribute(SUFFIX, 0)
        [new SuffixingResponseBodyAdvice((String) suffix)] as List<Object>
    }
}

/** Gives the advice it is made with, which may be none. */
class GivenAdviceMessageConverters extends SpringMessageConverters {

    private final List<Object> given

    GivenAdviceMessageConverters(List<Object> given) {
        this.given = given
    }

    @Override
    List<Object> getResponseBodyAdvice() {
        given
    }
}

interface PublicView {
}

interface InternalView {
}

class ViewedBook {

    @JsonView(PublicView)
    String title

    @JsonView(PublicView)
    int pages

    @JsonView(InternalView)
    String notes
}

class ViewedBookController {

    @JsonView(PublicView)
    def show() {
    }
}

@ControllerAdvice
class SuffixingResponseBodyAdvice implements ResponseBodyAdvice<Object> {

    private final String suffix

    SuffixingResponseBodyAdvice(String suffix) {
        this.suffix = suffix
    }

    @Override
    boolean supports(MethodParameter returnType, Class converterType) {
        true
    }

    @Override
    Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                           Class selectedConverterType, ServerHttpRequest request, ServerHttpResponse response) {
        body + suffix
    }
}
