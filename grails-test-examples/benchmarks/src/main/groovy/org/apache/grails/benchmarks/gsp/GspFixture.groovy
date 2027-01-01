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
package org.apache.grails.benchmarks.gsp

import groovy.text.Template
import groovy.transform.CompileStatic

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.StaticWebApplicationContext
import org.springframework.web.servlet.View

import grails.core.DefaultGrailsApplication
import grails.util.GrailsWebMockUtil
import org.apache.grails.benchmarks.web.WebContextFixture
import org.grails.core.gsp.DefaultGrailsTagLibClass
import org.grails.encoder.impl.BasicCodecLookup
import org.grails.encoder.impl.HTMLEncoder
import org.grails.encoder.impl.RawCodec
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.plugins.sitemesh3.CaptureAwareContentProcessor
import org.grails.plugins.sitemesh3.GrailsSiteMeshView
import org.grails.plugins.sitemesh3.Sitemesh3LayoutTagLib
import org.grails.plugins.web.taglib.RenderSitemeshTagLib
import org.grails.taglib.TagLibraryLookup

@CompileStatic
class GspFixture implements AutoCloseable {

    final MockServletContext servletContext = WebContextFixture.createServletContext()
    private final StaticWebApplicationContext context = (StaticWebApplicationContext) WebContextFixture.applicationContext(servletContext)
    private final GroovyPagesTemplateEngine engine = new GroovyPagesTemplateEngine()

    void initialize() {
        def application = context.getBean(DefaultGrailsApplication)
        application.setApplicationContext(context)
        application.initialise()
        def codecs = new BasicCodecLookup()
        codecs.registerEncoder(new HTMLEncoder())
        codecs.registerCodecFactory(new RawCodec())
        context.beanFactory.registerSingleton('codecLookup', codecs)
        def lookup = new TagLibraryLookup(grailsApplication: application, applicationContext: context)
        for (Object library : [new BenchmarkTagLib(), new Sitemesh3LayoutTagLib(codecLookup: codecs),
                               new RenderSitemeshTagLib(codecLookup: codecs)]) {
            context.beanFactory.registerSingleton(library.class.name, library)
            lookup.registerTagLib(new DefaultGrailsTagLibClass(library.class))
        }
        GrailsWebMockUtil.bindMockWebRequest(context)
        engine.applicationContext = context
        engine.tagLibraryLookup = lookup
        engine.classLoader = getClass().classLoader
        engine.afterPropertiesSet()
    }

    Template compile(String text, String name) {
        engine.createTemplate(text, name)
    }

    View decoratedView() {
        View page = view(compile('<html><body><p>${title}</p></body></html>', 'book'))
        View layout = view(compile('<html><body><main><g:layoutBody/></main></body></html>', 'layout'))
        new GrailsSiteMeshView(page, new CaptureAwareContentProcessor(),
                { content, context -> ['/layouts/main'] as String[] }, servletContext,
                { name, locale -> layout })
    }

    private static View view(Template template) {
        { Map<String, ?> model, HttpServletRequest request, HttpServletResponse response ->
            response.contentType = 'text/html'
            template.make(model).writeTo(response.writer)
        } as View
    }

    @Override
    void close() {
        RequestContextHolder.resetRequestAttributes()
        context.close()
    }
}
