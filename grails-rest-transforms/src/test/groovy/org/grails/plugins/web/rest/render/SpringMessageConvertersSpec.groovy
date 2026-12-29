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

import spock.lang.Specification

import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.support.GenericApplicationContext
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.StringHttpMessageConverter
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter

class SpringMessageConvertersSpec extends Specification {

    void 'the handler adapter is asked for until there is one, and then kept'() {
        given:
        def converter = new StringHttpMessageConverter()
        def adapter = adapterWith(converter)
        ObjectProvider<RequestMappingHandlerAdapter> provider = Mock()
        def holder = new SpringMessageConverters()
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
        ObjectProvider<RequestMappingHandlerAdapter> provider = Stub() {
            getIfAvailable() >>> [adapterWith(first), adapterWith(second)]
        }
        def holder = new SpringMessageConverters()
        holder.handlerAdapter = provider

        expect:
        holder.converters == [first]
        holder.converters == [first]

        when:
        holder.setConverters([])

        then:
        holder.converters == [second]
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
