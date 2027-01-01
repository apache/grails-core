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
package grails.plugin.scaffolding

import org.springframework.context.ApplicationContext
import org.springframework.context.support.StaticApplicationContext
import spock.lang.Specification

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.util.Environment
import grails.util.Holders
import org.grails.datastore.gorm.GormEntity

class DomainServiceLocatorSpec extends Specification {

    void setup() {
        assert !Environment.isDevelopmentMode(): 'the locator caches only outside development mode'
        Holders.clear()
        DomainServiceLocator.clear()
    }

    void cleanup() {
        DomainServiceLocator.clear()
        Holders.clear()
    }

    void 'a service is looked up once per application context'() {
        given: 'an application whose context holds a service for the domain class'
        StaticApplicationContext context = contextWith(new GormService<LocatorBook>(LocatorBook, false))
        useApplication(context)

        when:
        GormService<LocatorBook> first = DomainServiceLocator.resolve(LocatorBook)

        and: 'the bean is removed from the context, which a second scan would notice'
        context.defaultListableBeanFactory.destroySingleton('locatorBookService')

        then: 'the second lookup answers from the cache'
        DomainServiceLocator.resolve(LocatorBook).is(first)
    }

    void 'a new application context is a cache miss, without clear()'() {
        given: 'two contexts, as two unit test specs build, each with its own service for the same domain class'
        GormService<LocatorBook> firstService = new GormService<>(LocatorBook, false)
        GormService<LocatorBook> secondService = new GormService<>(LocatorBook, false)

        when: 'the first application resolves the service'
        useApplication(contextWith(firstService))
        GormService<LocatorBook> fromFirst = DomainServiceLocator.resolve(LocatorBook)

        and: 'a second application takes its place'
        useApplication(contextWith(secondService))
        GormService<LocatorBook> fromSecond = DomainServiceLocator.resolve(LocatorBook)

        then: 'each resolves the service of its own context'
        fromFirst.is(firstService)
        fromSecond.is(secondService)
    }

    void 'a refreshed main context of the same application is a cache miss'() {
        given:
        GrailsApplication application = useApplication(contextWith(new GormService<LocatorBook>(LocatorBook, false)))
        DomainServiceLocator.resolve(LocatorBook)

        and: 'the application gets a new main context'
        GormService<LocatorBook> refreshed = new GormService<>(LocatorBook, false)
        application.mainContext = contextWith(refreshed)

        expect:
        DomainServiceLocator.resolve(LocatorBook).is(refreshed)
    }

    void 'clear() makes the next lookup scan the context again'() {
        given:
        StaticApplicationContext context = contextWith(new GormService<LocatorBook>(LocatorBook, false))
        useApplication(context)
        DomainServiceLocator.resolve(LocatorBook)

        and: 'the bean is replaced in the same context'
        GormService<LocatorBook> replacement = new GormService<>(LocatorBook, false)
        context.defaultListableBeanFactory.destroySingleton('locatorBookService')
        context.defaultListableBeanFactory.registerSingleton('locatorBookService', replacement)

        expect: 'the cached service until the cache is cleared'
        !DomainServiceLocator.resolve(LocatorBook).is(replacement)

        when:
        DomainServiceLocator.clear()

        then:
        DomainServiceLocator.resolve(LocatorBook).is(replacement)
    }

    void 'a context with no service for the domain class is refused, and nothing is cached'() {
        given:
        StaticApplicationContext context = contextWith()
        useApplication(context)

        when:
        DomainServiceLocator.resolve(LocatorBook)

        then:
        IllegalStateException e = thrown()
        e.message == "No GormService bean found for domain ${LocatorBook.name}. Scanned 0 GormService beans."

        when: 'the service is added to the same context'
        GormService<LocatorBook> added = new GormService<>(LocatorBook, false)
        context.defaultListableBeanFactory.registerSingleton('locatorBookService', added)

        then:
        DomainServiceLocator.resolve(LocatorBook).is(added)
    }

    void 'a context with two services for the domain class is refused'() {
        given:
        StaticApplicationContext context = contextWith(new GormService<LocatorBook>(LocatorBook, false))
        context.defaultListableBeanFactory.registerSingleton('otherBookService', new GormService<LocatorBook>(LocatorBook, true))
        useApplication(context)

        when:
        DomainServiceLocator.resolve(LocatorBook)

        then:
        IllegalStateException e = thrown()
        e.message.startsWith("Multiple GormService beans match domain ${LocatorBook.name}: ")
        e.message.contains('locatorBookService')
        e.message.contains('otherBookService')
    }

    void 'a service referencing its application context is cached per context and does not leak across contexts'() {
        given:
        StaticApplicationContext firstContext = new StaticApplicationContext()
        GormService<LocatorBook> firstService = new ContextHoldingGormService(firstContext)
        firstContext.defaultListableBeanFactory.registerSingleton('locatorBookService', firstService)
        firstContext.refresh()

        StaticApplicationContext secondContext = new StaticApplicationContext()
        GormService<LocatorBook> secondService = new ContextHoldingGormService(secondContext)
        secondContext.defaultListableBeanFactory.registerSingleton('locatorBookService', secondService)
        secondContext.refresh()

        when:
        useApplication(firstContext)
        GormService<LocatorBook> resolvedFirst = DomainServiceLocator.resolve(LocatorBook)
        GormService<LocatorBook> resolvedFirstAgain = DomainServiceLocator.resolve(LocatorBook)

        and:
        useApplication(secondContext)
        GormService<LocatorBook> resolvedSecond = DomainServiceLocator.resolve(LocatorBook)

        then:
        resolvedFirst.is(firstService)
        resolvedFirstAgain.is(firstService)
        resolvedSecond.is(secondService)
    }

    void 'multiple domain classes in the same context are cached independently and cleared together'() {
        given:
        StaticApplicationContext context = new StaticApplicationContext()
        GormService<LocatorBook> bookService = new GormService<>(LocatorBook, false)
        GormService<LocatorAuthor> authorService = new GormService<>(LocatorAuthor, false)
        context.defaultListableBeanFactory.registerSingleton('locatorBookService', bookService)
        context.defaultListableBeanFactory.registerSingleton('locatorAuthorService', authorService)
        context.refresh()
        useApplication(context)

        when:
        GormService<LocatorBook> resolvedBook = DomainServiceLocator.resolve(LocatorBook)
        GormService<LocatorAuthor> resolvedAuthor = DomainServiceLocator.resolve(LocatorAuthor)
        context.defaultListableBeanFactory.destroySingleton('locatorBookService')
        context.defaultListableBeanFactory.destroySingleton('locatorAuthorService')

        then:
        resolvedBook.is(bookService)
        resolvedAuthor.is(authorService)
        DomainServiceLocator.resolve(LocatorBook).is(bookService)
        DomainServiceLocator.resolve(LocatorAuthor).is(authorService)

        when:
        DomainServiceLocator.clear()
        DomainServiceLocator.resolve(LocatorBook)

        then:
        thrown(IllegalStateException)
    }

    private static StaticApplicationContext contextWith(GormService<LocatorBook> service = null) {
        StaticApplicationContext context = new StaticApplicationContext()
        if (service != null) {
            context.defaultListableBeanFactory.registerSingleton('locatorBookService', service)
        }
        context.refresh()
        context
    }

    private static GrailsApplication useApplication(StaticApplicationContext context) {
        GrailsApplication application = new DefaultGrailsApplication()
        application.mainContext = context
        Holders.grailsApplication = application
        application
    }
}

class LocatorBook implements GormEntity<LocatorBook> {
    String title
}

class LocatorAuthor implements GormEntity<LocatorAuthor> {
    String name
}

class ContextHoldingGormService extends GormService<LocatorBook> {

    final ApplicationContext heldContext

    ContextHoldingGormService(ApplicationContext heldContext) {
        super(LocatorBook, false)
        this.heldContext = heldContext
    }
}
