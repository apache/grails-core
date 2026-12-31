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
package org.grails.web.taglib

import grails.core.DefaultGrailsApplication
import grails.gsp.TagLib
import org.grails.core.gsp.DefaultGrailsTagLibClass
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.taglib.NamespacedTagDispatcher
import org.grails.taglib.TagLibraryLookup
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.GenericWebApplicationContext
import spock.lang.Issue
import spock.lang.Specification
import spock.util.mop.ConfineMetaClassChanges

/**
 * Created by graemerocher on 13/05/14.
 */
class TagLibraryLookupSpec extends Specification {


    @Issue('GRAILS-11396')
    @ConfineMetaClassChanges([NamespacedTagDispatcher, OneTagLib, TwoTagLib])
    void "Test that TagLibraryLookup correctly registers namespace dispatchers"() {
        given:"A lookup instance"
            def lookup = new TagLibraryLookup()

            def application = new DefaultGrailsApplication([OneTagLib, TwoTagLib] as Class[], TagLibraryLookup.class.classLoader)
            application.initialise()
            def applicationContext = new GenericWebApplicationContext()

            applicationContext.defaultListableBeanFactory.registerSingleton(OneTagLib.name, new OneTagLib(tagLibraryLookup: lookup))
            applicationContext.defaultListableBeanFactory.registerSingleton(TwoTagLib.name, new TwoTagLib(tagLibraryLookup: lookup))
            applicationContext.defaultListableBeanFactory.registerSingleton("gspTagLibraryLookup", lookup)
            // instanceTagLibraryApi(TagLibraryApi, pluginManager)
            applicationContext.refresh()

            lookup.grailsApplication = application
            lookup.applicationContext = applicationContext
            lookup.afterPropertiesSet()

            def context = new MockServletContext()
            context.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, applicationContext)
            RequestContextHolder.setRequestAttributes(new GrailsWebRequest(new MockHttpServletRequest(), new MockHttpServletResponse(), context, applicationContext))

        when:"We lookup a namespace"
            def result = lookup.lookupNamespaceDispatcher("g").methodMissing("foo", [test:"me"])

        then:"the result is correct"
            result.toString() == "good"


        when: 'the closure field is reassigned after resolution'
            def tag = lookup.lookupTag('two', 'foo')
            applicationContext.getBean(TwoTagLib.name).foo = { Map attrs -> attrs.test }

        then:
            lookup.lookupTag('two', 'foo').is(tag)
            tag.closure().call([test: 'new']) == 'new'

        cleanup:"cleanup request context"
            RequestContextHolder.resetRequestAttributes()

    }

    void "returnObjectForTags applies to the tags of the libraries registered earlier in the namespace"() {
        given: "a stock lookup with two libraries that share a namespace"
            def lookup = new TagLibraryLookup()
            def applicationContext = new GenericWebApplicationContext()
            applicationContext.defaultListableBeanFactory.registerSingleton(BookCodeTagLib.name, new BookCodeTagLib(tagLibraryLookup: lookup))
            applicationContext.defaultListableBeanFactory.registerSingleton(BookNameTagLib.name, new BookNameTagLib(tagLibraryLookup: lookup))
            applicationContext.refresh()
            lookup.applicationContext = applicationContext
            lookup.registerTagLib(new DefaultGrailsTagLibClass(BookCodeTagLib))

        expect: "the setting of the first library does not return the object"
            !lookup.doesTagReturnObject("book", "code")
            !lookup.lookupTag("book", "code").returnsObject()

        when: "the second library declares the return value of both tags"
            lookup.registerTagLib(new DefaultGrailsTagLibClass(BookNameTagLib))

        then:
            lookup.doesTagReturnObject("book", "code")
            lookup.lookupTag("book", "code").returnsObject()
            lookup.lookupTag("book", "code").library() instanceof BookCodeTagLib
            lookup.lookupTag("book", "code").encodeAs().taglib == "none"
            lookup.lookupTag("book", "code").is(lookup.lookupTag("book", "code"))

        and: "a tag that no library declares is not registered by the setting"
            lookup.lookupTag("book", "missing") == null

        when: "the tags are rendered"
            def source = '<book:code/>|<book:name/>|${book.code([:])}'
            def engine = new GroovyPagesTemplateEngine()
            engine.tagLibraryLookup = lookup
            engine.afterPropertiesSet()
            def output = new StringWriter()
            engine.createTemplate(source, "bookTags").make().writeTo(output)

        then:
            output.toString() == "abc|def|abc"

        cleanup:
            applicationContext.close()
    }
}
@TagLib
class BookCodeTagLib {
    static namespace = "book"
    static defaultEncodeAs = "none"
    def code(Map attrs) { "abc" }
}
@TagLib
class BookNameTagLib {
    static namespace = "book"
    static returnObjectForTags = ["code", "name", "missing"]
    def name(Map attrs) { "def" }
}
@TagLib
class OneTagLib {
    def foo = { attrs ->
        out << two.foo(attrs)
    }
}
@TagLib
class TwoTagLib {
    static namespace = "two"
    def foo = { attrs ->
        out << "good"
    }
}
