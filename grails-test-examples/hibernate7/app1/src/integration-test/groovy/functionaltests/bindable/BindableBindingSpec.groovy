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
package functionaltests.bindable

import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.text.SimpleDateFormat

import groovy.transform.CompileStatic

import spock.lang.Specification
import spock.lang.Unroll

import grails.core.GrailsApplication
import grails.gorm.transactions.Rollback
import grails.testing.mixin.integration.Integration
import grails.web.databinding.DataBindingUtils
import org.apache.grails.core.testing.support.ConstructedThrowables
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.web.databinding.BindingIncludeLists

/**
 * Pins what each way of binding binds for the domain classes of the {@code functionaltests.bindable} package, in both
 * data binding modes, as the running application maps and validates them, and that the {@code bindable} names Grails
 * computes for every domain class of the application are those its constraints block declares.
 *
 * <p>A row is {@code class|entry point|mode}; its value is every property path the class reads after the bind, with the
 * value it holds. Set {@code BINDABLE_MATRIX_RECORD} to a file to append each measured row to it instead of checking it.</p>
 */
@Rollback
@Integration
class BindableBindingSpec extends Specification {

    static final Date DATE = new Date(86400000L)

    static final Map<String, Map> FIXTURES = [
            BindableBook         : [type: BindableBook,
                                    source: [title: 'v-title', isbn: 'v-isbn', summary: 'v-summary', price: '12.5',
                                             author: [name: 'v-name', internalCode: 'v-code'], secretNote: 'v-secret',
                                             dateCreated: DATE, lastUpdated: DATE, id: '7', version: '3'],
                                    paths: ['title', 'isbn', 'summary', 'price', 'author.name', 'author.internalCode',
                                            'secretNote', 'dateCreated', 'lastUpdated', 'id', 'version']],
            BindableAuthor       : [type: BindableAuthor, source: [name: 'v-name', internalCode: 'v-code'],
                                    paths: ['name', 'internalCode']],
            BindablePublisher    : [type: BindablePublisher,
                                    source: [name: 'v-name', taxId: 'v-tax', address: [street: 'v-street', secretCode: 'v-code']],
                                    paths: ['name', 'taxId', 'address.street', 'address.secretCode']],
            BindableArticle      : [type: BindableArticle,
                                    source: [code: 'v-code', notes: 'v-notes', baseOnly: 'v-base', headline: 'v-headline', slug: 'v-slug'],
                                    paths: ['code', 'notes', 'baseOnly', 'headline', 'slug']],
            BindableImporter     : [type: BindableImporter, source: [isbn: 'v-isbn', summary: 'v-summary', title: 'v-title'],
                                    paths: ['isbn', 'summary', 'title']],
            BindableShared       : [type: BindableShared, source: [name: 'v-name', code: 'v-code', other: 'v-other'],
                                    paths: ['name', 'code', 'other']],
            BindableDerived      : [type: BindableDerived, source: [name: 'v-name', computed: '5', hidden: 'v-hidden'],
                                    paths: ['name', 'computed', 'hidden']],
            BindableNoConstraints: [type: BindableNoConstraints, source: [name: 'v-name', other: 'v-other'],
                                    paths: ['name', 'other']],
            BindableCommand      : [type: BindableCommand, source: [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                                    paths: ['name', 'secret', 'note'], command: true],
    ]

    static final List<String> ENTRIES = ['utils', 'utils+include', 'utils+exclude', 'domain', 'properties', 'constructor', 'lists']
    static final List<String> COMMAND_ENTRIES = ['utils', 'utils+include', 'utils+exclude', 'lists']

    static final Map<String, String> EXPECTED = [
            'BindableBook|utils|permissive': 'title=v-title;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|utils|deny': 'title=null;isbn=null;summary=v-summary;price=12.5;author.name=null;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|utils+include|permissive': 'title=v-title;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=1970-01-02;lastUpdated=1970-01-02;id=7;version=3',
            'BindableBook|utils+include|deny': 'title=v-title;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=1970-01-02;lastUpdated=1970-01-02;id=7;version=3',
            'BindableBook|utils+exclude|permissive': 'title=null;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|utils+exclude|deny': 'title=null;isbn=null;summary=v-summary;price=12.5;author.name=null;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|domain|permissive': 'title=v-title;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|domain|deny': 'title=null;isbn=null;summary=v-summary;price=12.5;author.name=null;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|properties|permissive': 'title=v-title;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|properties|deny': 'title=null;isbn=null;summary=v-summary;price=12.5;author.name=null;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|constructor|permissive': 'title=v-title;isbn=null;summary=v-summary;price=12.5;author.name=v-name;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|constructor|deny': 'title=null;isbn=null;summary=v-summary;price=12.5;author.name=null;author.internalCode=null;secretNote=null;dateCreated=null;lastUpdated=null;id=null;version=null',
            'BindableBook|lists|permissive': 'include=[summary, price, author, author_*, author.*, title] bindable=[summary, price, author, author_*, author.*] unbindable=[isbn, reviewers, secretNote]',
            'BindableBook|lists|deny': 'include=[summary, price, author, author_*, author.*] bindable=[summary, price, author, author_*, author.*] unbindable=[isbn, reviewers, secretNote]',
            'BindableAuthor|utils|permissive': 'name=v-name;internalCode=null',
            'BindableAuthor|utils|deny': 'name=null;internalCode=null',
            'BindableAuthor|utils+include|permissive': 'name=v-name;internalCode=null',
            'BindableAuthor|utils+include|deny': 'name=v-name;internalCode=null',
            'BindableAuthor|utils+exclude|permissive': 'name=null;internalCode=null',
            'BindableAuthor|utils+exclude|deny': 'name=null;internalCode=null',
            'BindableAuthor|domain|permissive': 'name=v-name;internalCode=null',
            'BindableAuthor|domain|deny': 'name=null;internalCode=null',
            'BindableAuthor|properties|permissive': 'name=v-name;internalCode=null',
            'BindableAuthor|properties|deny': 'name=null;internalCode=null',
            'BindableAuthor|constructor|permissive': 'name=v-name;internalCode=null',
            'BindableAuthor|constructor|deny': 'name=null;internalCode=null',
            'BindableAuthor|lists|permissive': 'include=[name] bindable=[] unbindable=[internalCode]',
            'BindableAuthor|lists|deny': 'include=[] bindable=[] unbindable=[internalCode]',
            'BindablePublisher|utils|permissive': 'name=v-name;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|utils|deny': 'name=null;taxId=null;address.street=null;address.secretCode=null',
            'BindablePublisher|utils+include|permissive': 'name=v-name;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|utils+include|deny': 'name=v-name;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|utils+exclude|permissive': 'name=null;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|utils+exclude|deny': 'name=null;taxId=null;address.street=null;address.secretCode=null',
            'BindablePublisher|domain|permissive': 'name=v-name;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|domain|deny': 'name=null;taxId=null;address.street=null;address.secretCode=null',
            'BindablePublisher|properties|permissive': 'name=v-name;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|properties|deny': 'name=null;taxId=null;address.street=null;address.secretCode=null',
            'BindablePublisher|constructor|permissive': 'name=v-name;taxId=null;address.street=v-street;address.secretCode=null',
            'BindablePublisher|constructor|deny': 'name=null;taxId=null;address.street=null;address.secretCode=null',
            'BindablePublisher|lists|permissive': 'include=[address, address_*, address.*, name] bindable=[address, address_*, address.*] unbindable=[taxId]',
            'BindablePublisher|lists|deny': 'include=[address, address_*, address.*] bindable=[address, address_*, address.*] unbindable=[taxId]',
            'BindableArticle|utils|permissive': 'code=v-code;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|utils|deny': 'code=v-code;notes=v-notes;baseOnly=null;headline=null;slug=null',
            'BindableArticle|utils+include|permissive': 'code=v-code;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|utils+include|deny': 'code=v-code;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|utils+exclude|permissive': 'code=null;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|utils+exclude|deny': 'code=null;notes=v-notes;baseOnly=null;headline=null;slug=null',
            'BindableArticle|domain|permissive': 'code=v-code;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|domain|deny': 'code=v-code;notes=v-notes;baseOnly=null;headline=null;slug=null',
            'BindableArticle|properties|permissive': 'code=v-code;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|properties|deny': 'code=v-code;notes=v-notes;baseOnly=null;headline=null;slug=null',
            'BindableArticle|constructor|permissive': 'code=v-code;notes=v-notes;baseOnly=null;headline=v-headline;slug=null',
            'BindableArticle|constructor|deny': 'code=v-code;notes=v-notes;baseOnly=null;headline=null;slug=null',
            'BindableArticle|lists|permissive': 'include=[notes, code, headline] bindable=[code, notes] unbindable=[baseOnly, slug]',
            'BindableArticle|lists|deny': 'include=[notes, code] bindable=[code, notes] unbindable=[baseOnly, slug]',
            'BindableImporter|utils|permissive': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|utils|deny': 'isbn=null;summary=v-summary;title=null',
            'BindableImporter|utils+include|permissive': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|utils+include|deny': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|utils+exclude|permissive': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|utils+exclude|deny': 'isbn=null;summary=v-summary;title=null',
            'BindableImporter|domain|permissive': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|domain|deny': 'isbn=null;summary=v-summary;title=null',
            'BindableImporter|properties|permissive': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|properties|deny': 'isbn=null;summary=v-summary;title=null',
            'BindableImporter|constructor|permissive': 'isbn=null;summary=v-summary;title=v-title',
            'BindableImporter|constructor|deny': 'isbn=null;summary=v-summary;title=null',
            'BindableImporter|lists|permissive': 'include=[summary, isbn, title] bindable=[summary] unbindable=[isbn]',
            'BindableImporter|lists|deny': 'include=[summary] bindable=[summary] unbindable=[isbn]',
            'BindableShared|utils|permissive': 'name=null;code=v-code;other=v-other',
            'BindableShared|utils|deny': 'name=null;code=v-code;other=null',
            'BindableShared|utils+include|permissive': 'name=null;code=v-code;other=v-other',
            'BindableShared|utils+include|deny': 'name=null;code=v-code;other=v-other',
            'BindableShared|utils+exclude|permissive': 'name=null;code=v-code;other=v-other',
            'BindableShared|utils+exclude|deny': 'name=null;code=v-code;other=null',
            'BindableShared|domain|permissive': 'name=null;code=v-code;other=v-other',
            'BindableShared|domain|deny': 'name=null;code=v-code;other=null',
            'BindableShared|properties|permissive': 'name=null;code=v-code;other=v-other',
            'BindableShared|properties|deny': 'name=null;code=v-code;other=null',
            'BindableShared|constructor|permissive': 'name=null;code=v-code;other=v-other',
            'BindableShared|constructor|deny': 'name=null;code=v-code;other=null',
            'BindableShared|lists|permissive': 'include=[other, code] bindable=[code] unbindable=[name]',
            'BindableShared|lists|deny': 'include=[code] bindable=[code] unbindable=[name]',
            'BindableDerived|utils|permissive': 'name=v-name;computed=null;hidden=null',
            'BindableDerived|utils|deny': 'name=null;computed=null;hidden=null',
            'BindableDerived|utils+include|permissive': 'name=v-name;computed=null;hidden=null',
            'BindableDerived|utils+include|deny': 'name=v-name;computed=null;hidden=null',
            'BindableDerived|utils+exclude|permissive': 'name=null;computed=null;hidden=null',
            'BindableDerived|utils+exclude|deny': 'name=null;computed=null;hidden=null',
            'BindableDerived|domain|permissive': 'name=v-name;computed=null;hidden=null',
            'BindableDerived|domain|deny': 'name=null;computed=null;hidden=null',
            'BindableDerived|properties|permissive': 'name=v-name;computed=null;hidden=null',
            'BindableDerived|properties|deny': 'name=null;computed=null;hidden=null',
            'BindableDerived|constructor|permissive': 'name=v-name;computed=null;hidden=null',
            'BindableDerived|constructor|deny': 'name=null;computed=null;hidden=null',
            'BindableDerived|lists|permissive': 'include=[name] bindable=[] unbindable=[computed, hidden]',
            'BindableDerived|lists|deny': 'include=[] bindable=[] unbindable=[computed, hidden]',
            'BindableNoConstraints|utils|permissive': 'name=v-name;other=v-other',
            'BindableNoConstraints|utils|deny': 'name=null;other=null',
            'BindableNoConstraints|utils+include|permissive': 'name=v-name;other=v-other',
            'BindableNoConstraints|utils+include|deny': 'name=v-name;other=v-other',
            'BindableNoConstraints|utils+exclude|permissive': 'name=null;other=v-other',
            'BindableNoConstraints|utils+exclude|deny': 'name=null;other=null',
            'BindableNoConstraints|domain|permissive': 'name=v-name;other=v-other',
            'BindableNoConstraints|domain|deny': 'name=null;other=null',
            'BindableNoConstraints|properties|permissive': 'name=v-name;other=v-other',
            'BindableNoConstraints|properties|deny': 'name=null;other=null',
            'BindableNoConstraints|constructor|permissive': 'name=v-name;other=v-other',
            'BindableNoConstraints|constructor|deny': 'name=null;other=null',
            'BindableNoConstraints|lists|permissive': 'include=[other, name] bindable=[] unbindable=[]',
            'BindableNoConstraints|lists|deny': 'include=[] bindable=[] unbindable=[]',
            'BindableCommand|utils|permissive': 'name=v-name;secret=null;note=v-note',
            'BindableCommand|utils|deny': 'name=null;secret=null;note=v-note',
            'BindableCommand|utils+include|permissive': 'name=v-name;secret=null;note=v-note',
            'BindableCommand|utils+include|deny': 'name=v-name;secret=null;note=v-note',
            'BindableCommand|utils+exclude|permissive': 'name=null;secret=null;note=v-note',
            'BindableCommand|utils+exclude|deny': 'name=null;secret=null;note=v-note',
            'BindableCommand|lists|permissive': 'include=[note, name] bindable=[note] unbindable=[secret]',
            'BindableCommand|lists|deny': 'include=[note] bindable=[note] unbindable=[secret]'
    ]

    GrailsApplication grailsApplication

    @Unroll
    void 'binding #row'() {
        when:
        String actual = measure(row)

        then:
        check(row, actual)

        where:
        row << rows()
    }

    void 'the bindable names of every domain class are those its constraints block declares'() {
        expect:
        grailsApplication.mappingContext.persistentEntities.each { PersistentEntity entity ->
            Class type = entity.javaClass
            Map evaluated = BindingIncludeLists.evaluateConstrainedProperties(type)
            assert BindingIncludeLists.unbindablePropertyNames(type) ==
                    BindingIncludeLists.propertyNamesWithBindableValue(evaluated, false)*.toString()
            assert BindingIncludeLists.bindablePropertyNames(type) ==
                    BindingIncludeLists.propertyNamesWithBindableValue(evaluated, true)
        }
    }

    @Unroll
    void 'binding the domain class #name once its bindable constraints were read throws nothing in finding them, as they are read from its validator'() {
        given: 'a bind creates the validator of the entity, if validation has not, and the constraints read are then forgotten'
        bindAll(name)
        DataBindingUtils.clearBindingCaches()

        when:
        ConstructedThrowables first = bindAllCounting(name)
        ConstructedThrowables second = bindAllCounting(name)

        then: 'evaluating the constraints block again would throw a missing method exception for each of its constraints'
        lookupThrowables(first) == []
        lookupThrowables(second) == []

        where:
        name << FIXTURES.findAll { !it.value.command && !(it.key in ['BindablePublisher', 'BindableDerived']) }.keySet().toList()
    }

    void 'binding a domain class with a derived property evaluates its constraints block once, as its validator holds none for that property'() {
        given:
        bindAll('BindableDerived')
        DataBindingUtils.clearBindingCaches()

        when:
        ConstructedThrowables first = bindAllCounting('BindableDerived')
        ConstructedThrowables second = bindAllCounting('BindableDerived')

        then: 'each of the three constraints of the block throws a missing method exception as it is evaluated'
        lookupThrowables(first).size() == 3
        lookupThrowables(second) == []
    }

    void 'binding a domain class that embeds a class no datastore maps evaluates the constraints block of that class once'() {
        given:
        bindAll('BindablePublisher')
        DataBindingUtils.clearBindingCaches()

        when:
        ConstructedThrowables first = bindAllCounting('BindablePublisher')
        ConstructedThrowables second = bindAllCounting('BindablePublisher')

        then: 'the one constraint of the embedded class throws a missing method exception as it is evaluated'
        lookupThrowables(first).size() == 1
        lookupThrowables(second) == []
    }

    private static List<String> lookupThrowables(ConstructedThrowables thrown) {
        thrown.descriptions.findAll { String description ->
            description.startsWith(MissingPropertyException.name) || description.startsWith(MissingMethodException.name) ||
                    description.contains('MissingPropertyExceptionNoStack') || description.contains('MissingMethodExceptionNoStack') ||
                    description =~ /at (org\.grails\.web\.databinding\.(BindableConstraints|MetaClassLookups|BindingIncludeLists)|grails\.web\.databinding\.DataBindingUtils\.(get|add)\w*PropertyNames)/
        }
    }

    private static void bindAll(String name) {
        Map fixture = FIXTURES[name]
        Map source = copy(fixture.source)
        DataBindingUtils.bindObjectToInstance(((Class) fixture.type).getDeclaredConstructor().newInstance(), source,
                new ArrayList(source.keySet()), [], null)
    }

    @CompileStatic
    private static ConstructedThrowables bindAllCounting(String name) {
        Map fixture = FIXTURES[name]
        Map source = copy((Map) fixture.source)
        Object target = ((Class) fixture.type).getDeclaredConstructor().newInstance()
        List include = new ArrayList(source.keySet())
        ConstructedThrowables.during {
            DataBindingUtils.bindObjectToInstance(target, source, include, [], null)
        }
    }

    private static List<String> rows() {
        List<String> rows = []
        FIXTURES.each { String name, Map fixture ->
            for (String entry in (fixture.command ? COMMAND_ENTRIES : ENTRIES)) {
                for (String mode in ['permissive', 'deny']) {
                    rows << "${name}|${entry}|${mode}".toString()
                }
            }
        }
        rows
    }

    private String measure(String row) {
        List<String> parts = row.tokenize('|')
        Map fixture = FIXTURES[parts[0]]
        String entry = parts[1]
        Class type = fixture.type
        List<String> paths = fixture.paths
        grailsApplication.config.grails.databinding.denyByDefault = parts[2] == 'deny'
        DataBindingUtils.clearBindingCaches()
        try {
            switch (entry) {
                case 'lists':
                    return "include=${BindingIncludeLists.propertyNames(type)} bindable=${BindingIncludeLists.bindablePropertyNames(type)} " +
                            "unbindable=${BindingIncludeLists.unbindablePropertyNames(type)}"
                case 'constructor':
                    return describe(type.newInstance(copy(fixture.source)), paths)
                default:
                    Object target = type.getDeclaredConstructor().newInstance()
                    Map source = copy(fixture.source)
                    switch (entry) {
                        case 'utils':
                            DataBindingUtils.bindObjectToInstance(target, source)
                            break
                        case 'utils+include':
                            DataBindingUtils.bindObjectToInstance(target, source, new ArrayList(source.keySet()), [], null)
                            break
                        case 'utils+exclude':
                            DataBindingUtils.bindObjectToInstance(target, source, null, [paths[0]], null)
                            break
                        case 'domain':
                            DataBindingUtils.bindObjectToDomainInstance(
                                    grailsApplication.mappingContext.getPersistentEntity(type.name), target, source)
                            break
                        case 'properties':
                            target.properties = source
                            break
                    }
                    return describe(target, paths)
            }
        } catch (Throwable e) {
            return "threw ${e.getClass().name}: ${e.message}".toString()
        } finally {
            grailsApplication.config.grails.databinding.denyByDefault = false
            DataBindingUtils.clearBindingCaches()
        }
    }

    private static boolean check(String row, String actual) {
        String recordTo = System.getenv('BINDABLE_MATRIX_RECORD')
        if (recordTo) {
            Files.writeString(Paths.get(recordTo), "EXPECTED\t${row}\t${actual}\n".toString(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            return true
        }
        assert EXPECTED.containsKey(row)
        assert actual == EXPECTED[row]
        true
    }

    private static String describe(Object target, List<String> paths) {
        paths.collect { String path ->
            Object value = target
            for (String name in path.tokenize('.')) {
                value = value == null ? null : value."$name"
            }
            "${path}=${value instanceof Date ? formatDate((Date) value) : value}"
        }.join(';')
    }

    private static String formatDate(Date date) {
        SimpleDateFormat format = new SimpleDateFormat('yyyy-MM-dd')
        format.timeZone = TimeZone.getTimeZone('UTC')
        format.format(date)
    }

    private static Map copy(Map source) {
        source.collectEntries { key, value -> [(key): value instanceof Map ? copy((Map) value) : value] }
    }
}
