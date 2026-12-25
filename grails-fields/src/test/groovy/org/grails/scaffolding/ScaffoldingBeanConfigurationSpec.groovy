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
package org.grails.scaffolding

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.support.StaticMessageSource

import grails.persistence.Entity
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.scaffolding.markup.DomainMarkupRenderer
import org.grails.scaffolding.model.MocksDomain
import org.grails.web.mapping.DefaultLinkGenerator
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * Registers the bean configuration next to the beans of an application that it uses, and renders a domain class with
 * the markup renderer it defines.
 */
class ScaffoldingBeanConfigurationSpec extends Specification implements MocksDomain {

    @Shared
    @AutoCleanup
    AnnotationConfigApplicationContext applicationContext = new AnnotationConfigApplicationContext()

    void setupSpec() {
        applicationContext.beanFactory.registerSingleton('grailsDomainClassMappingContext', mappingContextOf(Book))
        applicationContext.beanFactory.registerSingleton('messageSource', new StaticMessageSource())
        applicationContext.beanFactory.registerSingleton('grailsLinkGenerator', new DefaultLinkGenerator('http://localhost:8080'))
        applicationContext.register(ScaffoldingBeanConfiguration)
        applicationContext.refresh()
    }

    void 'renders the form of a domain class, with an input for each property that follows its constraints'() {
        when:
        final form = domainMarkupRenderer.renderInput(book)

        then:
        form == '''\
            <fieldset class="form">
              <div class="fieldcontain required">
                <label for="title">Title
                  <span class="required-indicator">*</span>
                </label>
                <input required="" name="title" id="title" type="text" />
              </div>
              <div class="fieldcontain">
                <label for="pages">Pages</label>
                <input name="pages" id="pages" type="number" min="1" />
              </div>
              <div class="fieldcontain">
                <label for="available">Available</label>
                <input name="available" id="available" type="checkbox" />
              </div>
              <div class="fieldcontain">
                <label for="published">Published</label>
                <input name="published" id="published" type="date" placeholder="YYYY-MM-DD" />
              </div>
              <div class="fieldcontain">
                <label for="summary">Summary</label>
                <input name="summary" id="summary" type="text" maxlength="1000" />
              </div>
            </fieldset>'''.stripIndent()
    }

    void 'renders the show page of a domain class, with a label and the value of each property'() {
        when:
        final page = domainMarkupRenderer.renderOutput(book)

        then:
        page == '''\
            <ol class="property-list book">
              <li class="fieldcontain">
                <span id="title-label" class="property-label">Title</span>
                <div class="property-value" aria-labelledby="title-label">
                  <span>${book.title}</span>
                </div>
              </li>
              <li class="fieldcontain">
                <span id="pages-label" class="property-label">Pages</span>
                <div class="property-value" aria-labelledby="pages-label">
                  <span>${book.pages}</span>
                </div>
              </li>
              <li class="fieldcontain">
                <span id="available-label" class="property-label">Available</span>
                <div class="property-value" aria-labelledby="available-label">
                  <span>${book.available}</span>
                </div>
              </li>
              <li class="fieldcontain">
                <span id="published-label" class="property-label">Published</span>
                <div class="property-value" aria-labelledby="published-label">
                  <span>${book.published}</span>
                </div>
              </li>
              <li class="fieldcontain">
                <span id="summary-label" class="property-label">Summary</span>
                <div class="property-value" aria-labelledby="summary-label">
                  <span>${book.summary}</span>
                </div>
              </li>
            </ol>'''.stripIndent()
    }

    void 'renders the list of a domain class, with a column for its id and for each property'() {
        when:
        final list = domainMarkupRenderer.renderListOutput(book)

        then:
        list == '''\
            <table>
              <thead>
                <tr>
                  <th>Id</th>
                  <th>Title</th>
                  <th>Pages</th>
                  <th>Available</th>
                  <th>Published</th>
                  <th>Summary</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <td>
                    <span>${book.id}</span>
                  </td>
                  <td>
                    <span>${book.title}</span>
                  </td>
                  <td>
                    <span>${book.pages}</span>
                  </td>
                  <td>
                    <span>${book.available}</span>
                  </td>
                  <td>
                    <span>${book.published}</span>
                  </td>
                  <td>
                    <span>${book.summary}</span>
                  </td>
                </tr>
              </tbody>
            </table>'''.stripIndent()
    }

    private DomainMarkupRenderer getDomainMarkupRenderer() {
        applicationContext.getBean(DomainMarkupRenderer)
    }

    private PersistentEntity getBook() {
        applicationContext.getBean('grailsDomainClassMappingContext', MappingContext).getPersistentEntity(Book.name)
    }

    private MappingContext mappingContextOf(Class domainClass) {
        final mappingContext = new KeyValueMappingContext('test')
        mockDomainClass(mappingContext, domainClass)
        mappingContext
    }
}

@Entity
class Book {

    String title
    Integer pages
    Boolean available
    Date published
    String summary

    static constraints = {
        title(blank: false)
        pages(nullable: true, min: 1)
        available(nullable: true)
        published(nullable: true)
        summary(nullable: true, maxSize: 1000)
    }
}
