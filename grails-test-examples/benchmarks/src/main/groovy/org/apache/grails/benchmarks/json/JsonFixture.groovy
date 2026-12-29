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
package org.apache.grails.benchmarks.json

import groovy.transform.CompileStatic

import org.springframework.context.support.GenericApplicationContext

import grails.converters.JSON
import grails.core.DefaultGrailsApplication
import org.apache.grails.benchmarks.gorm.BenchmarkBook
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.web.converters.configuration.ConvertersConfigurationHolder
import org.grails.web.converters.configuration.ConvertersConfigurationInitializer

@CompileStatic
class JsonFixture implements AutoCloseable {

    private final GenericApplicationContext context = new GenericApplicationContext()
    final BookDto dto = new BookDto(title: 'Grails', author: 'Ada', pages: 1, published: true)
    final List<BenchmarkBook> books = []

    void initialize(boolean legacy) {
        def application = new DefaultGrailsApplication(BenchmarkBook)
        application.config.setAt('grails.converters.json.legacy', legacy)
        application.initialise()
        def mapping = new KeyValueMappingContext('json')
        mapping.addPersistentEntity(BenchmarkBook)
        context.beanFactory.registerSingleton('grailsDomainClassMappingContext', mapping)
        context.refresh()
        application.setApplicationContext(context)
        application.setMappingContext(mapping)
        if (!application.isArtefactOfType('Domain', BenchmarkBook.name)) {
            throw new IllegalStateException('BenchmarkBook must use domain marshalling')
        }
        new ConvertersConfigurationInitializer(grailsApplication: application).initialize()
        if (ConvertersConfigurationHolder.isLegacyJson() != legacy) {
            throw new IllegalStateException('Unexpected JSON renderer')
        }
        for (int i = 1; i <= 100; i++) {
            books.add(new BenchmarkBook(id: i as Long, title: 'Grails', author: 'Ada', pages: i, published: true))
        }
    }

    static String render(Object value) {
        (value as JSON).toString()
    }

    @Override
    void close() {
        ConvertersConfigurationHolder.clear()
        context.close()
    }

    @CompileStatic
    static class BookDto {
        String title
        String author
        int pages
        boolean published
    }
}
