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

import java.util.function.Supplier

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.rest.render.AbstractRenderer
import grails.rest.render.RenderContext
import grails.rest.render.Renderer
import grails.rest.render.RendererRegistry
import grails.rest.render.hal.HalJsonCollectionRenderer
import grails.rest.render.hal.HalJsonRenderer
import grails.rest.render.json.JsonRenderer
import grails.web.mapping.LinkGenerator
import grails.rest.render.errors.ValidationProblemDetailFactory
import grails.web.mime.MimeType
import grails.web.render.NamedJsonRenderer
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.plugins.web.rest.render.json.DefaultJsonRenderer
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.env.MapPropertySource
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.Errors
import grails.util.GrailsWebMockUtil
import org.grails.gsp.io.GroovyPageScriptSource
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.util.GrailsApplicationAttributes
import org.springframework.beans.factory.support.StaticListableBeanFactory
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.servlet.ModelAndView
import spock.lang.Specification

class DefaultRendererRegistrySpec extends Specification {

    void 'converters come from the final MVC adapter without a deprecated configurer callback'() {
        given:
        def context = new AnnotationConfigApplicationContext()
        def converter = new org.springframework.http.converter.StringHttpMessageConverter()
        context.registerBean('requestMappingHandlerAdapter', org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter) {
            new org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter().tap {
                messageConverters = [converter]
            }
        }
        context.registerBean(SpringMessageConverters)
        context.refresh()

        expect:
        context.getBean(SpringMessageConverters).converters == [converter]

        cleanup:
        context.close()
    }

    void 'an application renderer for Object keeps precedence over the default JSON renderer'() {
        given:
        def custom = Stub(Renderer) {
            getTargetType() >> Object
            getMimeTypes() >> ([MimeType.JSON] as MimeType[])
        }
        def registry = new DefaultRendererRegistry()

        when: 'Spring injects the renderer beans before the registry initializes'
        registry.setRenderers([custom] as Renderer[])
        registry.initialize()

        then:
        registry.findRenderer(MimeType.JSON, 'value').is(custom)
        registry.findRenderer(MimeType.TEXT_JSON, 'value') instanceof DefaultJsonRenderer
    }

    void 'a fallback renderer bean is consulted after the renderers for the class and its interfaces'() {
        given:
        def fallback = Stub(Renderer, additionalInterfaces: [FallbackRenderer]) {
            getTargetType() >> Object
            getMimeTypes() >> ([MimeType.XML] as MimeType[])
        }
        def forInterface = Stub(Renderer) {
            getTargetType() >> CharSequence
            getMimeTypes() >> ([MimeType.XML] as MimeType[])
        }
        def registry = new DefaultRendererRegistry()
        registry.setRenderers([fallback, forInterface] as Renderer[])
        registry.initialize()

        expect:
        registry.findRenderer(MimeType.XML, 'value').is(forInterface)
        registry.findRenderer(MimeType.XML, 42).is(fallback)
    }

    void 'a fallback renderer bean for a type the registry renders itself replaces the registry default, as a container one does'() {
        given:
        def fallback = Stub(Renderer, additionalInterfaces: [FallbackRenderer]) {
            getTargetType() >> Object
            getMimeTypes() >> ([MimeType.JSON, MimeType.ALL] as MimeType[])
        }
        def registry = new DefaultRendererRegistry()

        when: 'Spring injects the renderer beans before the registry initializes'
        registry.setRenderers([fallback] as Renderer[])
        registry.initialize()

        then:
        registry.findRenderer(MimeType.JSON, 42).is(fallback)
        registry.findRenderer(MimeType.ALL, 42).is(fallback)

        and: 'the registry defaults for the other types stay'
        registry.findRenderer(MimeType.TEXT_JSON, 42) instanceof DefaultJsonRenderer
    }

    void 'a renderer added as a default once the registry is initialized replaces the fallback renderer bean'() {
        given:
        def fallback = Stub(Renderer, additionalInterfaces: [FallbackRenderer]) {
            getTargetType() >> Object
            getMimeTypes() >> ([MimeType.XML] as MimeType[])
        }
        def later = Stub(Renderer) {
            getTargetType() >> Object
            getMimeTypes() >> ([MimeType.XML] as MimeType[])
        }
        def registry = new DefaultRendererRegistry()
        registry.setRenderers([fallback] as Renderer[])
        registry.initialize()

        when:
        registry.addDefaultRenderer(later)

        then:
        registry.findRenderer(MimeType.XML, 42).is(later)
    }

    void 'a fallback container renderer added for several component types before the registry initializes answers for each'() {
        given:
        def fallback = Stub(Renderer, additionalInterfaces: [FallbackRenderer]) {
            getTargetType() >> List
            getMimeTypes() >> ([MimeType.XML] as MimeType[])
        }
        def registry = new DefaultRendererRegistry()

        when:
        registry.addContainerRenderer(String, fallback)
        registry.addContainerRenderer(Integer, fallback)
        registry.initialize()

        then:
        registry.findContainerRenderer(MimeType.XML, List, ['a']).is(fallback)
        registry.findContainerRenderer(MimeType.XML, List, [1]).is(fallback)
    }

    void 'the default JSON renderer finds the views of a GSP locator created after the registry'() {
        given:
        def beanFactory = new StaticListableBeanFactory()
        def registry = new DefaultRendererRegistry()
        registry.groovyPageLocatorProvider = beanFactory.getBeanProvider(GrailsConventionGroovyPageLocator)
        registry.initialize()
        beanFactory.addBean('groovyPageLocator', Stub(GrailsConventionGroovyPageLocator) {
            findViewForFormat('book', 'show', 'json') >> Stub(GroovyPageScriptSource)
        })
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.controllerName = 'book'
        webRequest.actionName = 'show'

        when:
        registry.findRenderer(MimeType.JSON, [title: 'Grails']).render([title: 'Grails'], new ServletRenderContext(webRequest))

        then:
        ((ModelAndView) webRequest.currentRequest.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW)).viewName == 'show'

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'a JSON renderer bean takes the registry settings it does not set itself'() {
        given:
        def holder = new SpringMessageConverters()
        def namedRenderer = Stub(NamedJsonRenderer)
        def registry = new DefaultRendererRegistry(useSpringJson: true, springMessageConverters: holder,
                namedJsonRenderer: namedRenderer)
        def bean = new JsonRenderer<String>(String)
        def legacyBean = new DefaultJsonRenderer<Integer>(Integer).tap { useSpringJson = false }

        when: 'Spring injects the renderer beans'
        registry.setRenderers([bean, legacyBean] as Renderer[])
        registry.initialize()

        then:
        bean.useSpringJson
        bean.namedJsonRenderer.is(namedRenderer)
        bean.springHttpMessageConvertersSupplier != null
        bean.legacyFallbackReported.is(registry.findRenderer(MimeType.JSON, new Object()).legacyFallbackReported)
        bean.problemFallbackReported.is(registry.findRenderer(MimeType.JSON, new Object()).problemFallbackReported)
        !bean.problemFallbackReported.is(bean.legacyFallbackReported)
        bean.springFallbacksReported.is(registry.findRenderer(MimeType.JSON, new Object()).springFallbacksReported)

        and: 'a renderer that chose its path keeps it'
        !legacyBean.useSpringJson
    }

    void 'a JSON renderer added to the registry directly takes its settings too'() {
        given:
        def namedRenderer = Stub(NamedJsonRenderer)
        def registry = new DefaultRendererRegistry(useSpringJson: true, springMessageConverters: new SpringMessageConverters(),
                namedJsonRenderer: namedRenderer)
        registry.initialize()
        def defaultRenderer = new DefaultJsonRenderer<Object>(Object, MimeType.JSON)
        def containerRenderer = new DefaultJsonRenderer<List>(List, MimeType.JSON)

        when:
        registry.addDefaultRenderer(defaultRenderer)
        registry.addContainerRenderer(String, containerRenderer)

        then:
        [defaultRenderer, containerRenderer].every { DefaultJsonRenderer renderer ->
            renderer.useSpringJson && renderer.namedJsonRenderer.is(namedRenderer) &&
                    renderer.springHttpMessageConvertersSupplier != null
        }
        registry.findRenderer(MimeType.JSON, new Object()).is(defaultRenderer)
        registry.findContainerRenderer(MimeType.JSON, List, ['a']).is(containerRenderer)
    }

    void 'renderer beans that use the registry start in an application that allows no circular references'() {
        given: 'the registry is given every renderer bean, and a HAL and a JSON renderer bean use the registry'
        LinkGenerator linkGenerator = Stub(LinkGenerator)
        def context = new AnnotationConfigApplicationContext()
        context.allowCircularReferences = false
        context.registerBean('grailsApplication', GrailsApplication, { new DefaultGrailsApplication() } as Supplier<GrailsApplication>)
        context.registerBean('grailsLinkGenerator', LinkGenerator, { linkGenerator } as Supplier<LinkGenerator>)
        context.registerBean('grailsDomainClassMappingContext', MappingContext, { new KeyValueMappingContext('test') } as Supplier<MappingContext>)
        context.registerBean('messageSource', StaticMessageSource)
        context.registerBean('urlHalRenderer', HalJsonRenderer, URL)
        context.registerBean('uriJsonRenderer', JsonRenderer, URI)
        context.registerBean('rendererRegistry', DefaultRendererRegistry)

        when:
        context.refresh()

        then: 'the registry has the renderers'
        RendererRegistry registry = context.getBean('rendererRegistry', RendererRegistry)
        registry.findRenderer(MimeType.HAL_JSON, new URL('https://grails.apache.org')).is(context.getBean('urlHalRenderer'))
        registry.findRenderer(MimeType.JSON, new URI('https://grails.apache.org')).is(context.getBean('uriJsonRenderer'))

        and: 'the renderers have the registry'
        context.getBean('urlHalRenderer', HalJsonRenderer).rendererRegistry.is(registry)
        context.getBean('uriJsonRenderer', JsonRenderer).rendererRegistry.is(registry)

        cleanup:
        context.close()
    }

    void 'a renderer keeps the registry it is given'() {
        given:
        def given = new DefaultRendererRegistry()
        def context = new AnnotationConfigApplicationContext()
        context.registerBean('grailsApplication', GrailsApplication, { new DefaultGrailsApplication() } as Supplier<GrailsApplication>)
        context.registerBean('rendererRegistry', DefaultRendererRegistry)
        context.registerBean('uriJsonRenderer', JsonRenderer, URI)
        context.refresh()
        JsonRenderer renderer = context.getBean('uriJsonRenderer', JsonRenderer)

        when:
        renderer.rendererRegistry = given

        then:
        renderer.rendererRegistry.is(given)
        new HalJsonRenderer(URL).tap { rendererRegistry = given }.rendererRegistry.is(given)

        and: 'a renderer built outside the application context has none until it is given one'
        new JsonRenderer(URI).rendererRegistry == null

        cleanup:
        context.close()
    }

    void 'validation errors negotiate the problem JSON media type'() {
        given:
        def registry = new DefaultRendererRegistry()
        registry.initialize()
        def errors = new BeanPropertyBindingResult(new Object(), 'book')

        expect:
        registry.findContainerRenderer(DefaultJsonRenderer.PROBLEM_JSON, Errors, errors) instanceof DefaultJsonRenderer
    }

    void "Test the registry resolves grails.converters.encoding from the environment"() {
        given: "an application context whose environment configures a non-default encoding"
            def context = new AnnotationConfigApplicationContext()
            context.environment.propertySources.addFirst(
                    new MapPropertySource('test', ['grails.converters.encoding': 'ISO-8859-1']))
            context.registerBean(PropertySourcesPlaceholderConfigurer)
            context.registerBean(DefaultRendererRegistry)
            context.refresh()

        when: "the registry bean is created"
            def registry = context.getBean(DefaultRendererRegistry)

        then: "the encoding is driven by the environment, not the property default"
            registry.encoding == 'ISO-8859-1'

        and: "the default renderers it creates inherit it"
            registry.findRenderer(MimeType.HTML, new URL('https://grails.apache.org')).encoding == 'ISO-8859-1'
            registry.findRenderer(MimeType.JSON, new URL('https://grails.apache.org')).encoding == 'ISO-8859-1'

        cleanup:
            context.close()
    }

    void "Test the registry propagates its configured encoding to the default renderers"() {
        given: "a registry configured with a non-default encoding"
            def registry = new DefaultRendererRegistry()
            registry.encoding = 'ISO-8859-1'
            registry.initialize()

        expect: "every default renderer stamps content types with that encoding"
            registry.findRenderer(MimeType.HTML, new URL('https://grails.apache.org')).encoding == 'ISO-8859-1'
            registry.findRenderer(MimeType.JSON, new URL('https://grails.apache.org')).encoding == 'ISO-8859-1'
            registry.findRenderer(MimeType.XML, new URL('https://grails.apache.org')) == null
    }

    void 'Spring JSON rendering uses the converters configured by MVC in their established order'() {
        given:
        def first = Stub(HttpMessageConverter)
        def second = Stub(HttpMessageConverter)
        def holder = new SpringMessageConverters()
        holder.setConverters([first, second])
        def registry = new DefaultRendererRegistry(springMessageConverters: holder, useSpringJson: true)
        registry.initialize()

        when:
        def renderer = registry.findRenderer(MimeType.JSON, new URL('https://grails.apache.org'))

        then:
        renderer.useSpringJson
        renderer.springHttpMessageConvertersSupplier.get() == [first, second]
    }

    void 'an application supplied validation problem factory reaches the error renderers'() {
        given: "an application that opts in to exposing rejected values"
        def factory = new ValidationProblemDetailFactory(true)
        def registry = new DefaultRendererRegistry(validationProblemDetailFactory: factory)
        registry.initialize()
        def errors = new BeanPropertyBindingResult(new Object(), 'book')

        expect: "both the default JSON renderer and the errors container renderer use it"
        registry.findRenderer(MimeType.JSON, new URL('https://grails.apache.org'))
                .validationProblemDetailFactory.is(factory)
        registry.findContainerRenderer(MimeType.JSON, Errors, errors)
                .validationProblemDetailFactory.is(factory)
    }

    void 'converters are resolved when a response is written, not when the registry is built'() {
        given: "a holder that MVC has not populated yet, as during bean creation"
        def holder = new SpringMessageConverters()
        def registry = new DefaultRendererRegistry(springMessageConverters: holder, useSpringJson: true)

        when: "the registry initializes before MVC has contributed any converter"
        registry.initialize()
        def renderer = registry.findRenderer(MimeType.JSON, new URL('https://grails.apache.org'))

        then: "nothing was captured at build time"
        renderer.springHttpMessageConvertersSupplier.get() == []

        when: "MVC finishes configuring the converters"
        def converter = Stub(HttpMessageConverter)
        holder.setConverters([converter])

        then: "the already-built renderer sees them"
        renderer.springHttpMessageConvertersSupplier.get() == [converter]
    }

    void 'a converter added to the lightweight test slice list is still seen'() {
        given: 'the fallback list used by a slice without a handler adapter'
        def early = Stub(HttpMessageConverter)
        def late = Stub(HttpMessageConverter)
        def installed = [early]
        def holder = new SpringMessageConverters()
        holder.setConverters(installed)

        when: 'the slice adds another converter'
        installed << late

        then: "rendering sees the final list, not a snapshot taken too early"
        holder.converters == [early, late]
    }

    void 'the JSON renderer receives Spring JSON setting #setting as #enabled'() {
        given:
        def context = new AnnotationConfigApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('test', setting))
        context.registerBean(PropertySourcesPlaceholderConfigurer)
        context.registerBean(DefaultRendererRegistry)
        context.refresh()

        expect:
        context.getBean(DefaultRendererRegistry)
                .findRenderer(MimeType.JSON, new URL('https://grails.apache.org')).useSpringJson == enabled

        cleanup:
        context.close()

        where:
        setting                                       | enabled
        [:]                                           | false
        ['grails.web.rendering.json.spring': 'false']  | false
        ['grails.web.rendering.json.spring': 'true']   | true
    }

    void "Test that registering a HAL collection renderer works"() {
        given:"A registry with a specific renderer"
            def registry = new DefaultRendererRegistry()

        when:"A HAL collection renderer is specified"
            registry.addRenderer(new HalJsonCollectionRenderer(URL))
            def list = new LinkedList()
            list << new URL("https://grails.apache.org")
        then:"The renderer is available"
            registry.findContainerRenderer(MimeType.HAL_JSON, LinkedList, list) != null

}
    void "Test that the registry returns an appropriate render for a container type"() {
        when:"A registry with a specific renderer"
            def registry = new DefaultRendererRegistry()
            registry.initialize()


        then:"XML renderers are not installed by the core registry"
            !registry.findContainerRenderer(MimeType.XML, Errors, new BeanPropertyBindingResult("foo", "bar"))
            !registry.findContainerRenderer(MimeType.XML, List, new URL("https://grails.apache.org"))

        when:"A collection renderer is specified"
            registry.addContainerRenderer(URL, new AbstractRenderer(List, MimeType.XML) {
                @Override
                void render(Object object, RenderContext context) {
                    //To change body of implemented methods use File | Settings | File Templates.
                }
            })
            List<URL> list =  [new URL("https://grails.apache.org")]

        then:"A renderer is found"
            registry.findContainerRenderer(MimeType.XML, List, new URL("https://grails.apache.org"))
            registry.findContainerRenderer(MimeType.XML, List, list)
    }

    void "Test that registry returns appropriate renderer for type"() {
        given:"A registry with a specific renderer"
            def registry = new DefaultRendererRegistry()
            registry.initialize()
            def mimeType = new MimeType("text/xml", 'xml')
            registry.addRenderer(new AbstractRenderer(URL,mimeType) {
                @Override
                void render(Object object, RenderContext context) {

                }
            })

        expect:"A renderer is found"
            registry.findRenderer(mimeType, URL)
            registry.findRenderer(mimeType, URL).mimeTypes.contains mimeType
            registry.findRenderer(mimeType, new URL("https://grails.apache.org"))
            registry.findRenderer(mimeType, new URL("https://grails.apache.org")).mimeTypes.contains mimeType
    }

    void "Test that registry returns appropriate renderer for subclass"() {
        given:"A registry with a specific renderer"
            def registry = new DefaultRendererRegistry()
            registry.initialize()
            def mimeType = new MimeType("text/xml", 'xml')
            registry.addRenderer(new AbstractRenderer(CharSequence,mimeType) {
                @Override
                void  render(Object object, RenderContext context) {

                }
            })

        expect:"A renderer is found"
            registry.findRenderer(mimeType, "foo")
            registry.findRenderer(mimeType, "foo").mimeTypes.contains mimeType

            registry.findRenderer(mimeType, String)
            registry.findRenderer(mimeType, String).mimeTypes.contains mimeType
    }

    void "Test that registry fallbacks to a default renderer if none found"() {
        given:"A registry with a specific renderer"
            def registry = new DefaultRendererRegistry()
            registry.initialize()
            def mimeType = new MimeType("text/xml", 'xml')
            registry.addDefaultRenderer(new AbstractRenderer(Object,mimeType) {
                @Override
                void  render(Object object, RenderContext context) {

                }
            })

        expect:"A renderer is found"
            registry.findRenderer(mimeType, String)
            registry.findRenderer(mimeType, String).mimeTypes.contains mimeType
            registry.findRenderer(mimeType, "foo")
            registry.findRenderer(mimeType, "foo").mimeTypes.contains mimeType
    }
}
