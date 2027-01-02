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
package org.grails.web.binding.bindable

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.text.SimpleDateFormat

import grails.core.GrailsApplication
import grails.web.databinding.DataBindingUtils
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.web.databinding.BindingIncludeLists

/**
 * Binds each class of {@link BindableMatrixFixtures} through each way an application binds, in both data binding modes,
 * and describes what was bound, so that a specification pins the result of every combination.
 *
 * <p>A row is {@code fixture|entry point|mode}. The value is every property path the fixture reads after the bind,
 * with the value it holds, so a property left out of the bind reads {@code null} (or its initial value). The
 * {@code lists} entry point describes the include list, the {@code bindable: true} names and the {@code bindable: false}
 * names Grails computes for the class instead.</p>
 *
 * <p>Set the environment variable {@code BINDABLE_MATRIX_RECORD} to a file to append every row with the value it
 * measured instead of checking it, which is how the expectations were written.</p>
 */
final class BindableMatrix {

    static final String DENY = 'deny'
    static final String PERMISSIVE = 'permissive'
    static final List<String> MODES = [PERMISSIVE, DENY]

    static final List<String> MAP_ENTRIES = ['utils', 'utils+include', 'utils+exclude', 'bindData', 'bindData+include',
                                             'bindData+exclude', 'lists']
    static final List<String> DOMAIN_ENTRIES = MAP_ENTRIES + ['domain', 'properties', 'constructor']
    static final List<String> COMMAND_ENTRIES = MAP_ENTRIES + ['command']

    static final Map<String, Map> FIXTURES = [
            BcBook               : [type: BcBook, domain: true,
                                    source: [title: 'v-title', isbn: 'v-isbn', summary: 'v-summary', price: '12.5',
                                             author: [name: 'v-name', internalCode: 'v-code'], secretNote: 'v-secret',
                                             dateCreated: BindableMatrixFixtures.DATE, lastUpdated: BindableMatrixFixtures.DATE,
                                             extra: 'v-extra', id: '7', version: '3', staticValue: 'v-static'],
                                    paths: ['title', 'isbn', 'summary', 'price', 'author.name', 'author.internalCode',
                                            'secretNote', 'dateCreated', 'lastUpdated', 'extra', 'id', 'version', 'staticValue']],
            BcAuthor             : [type: BcAuthor, domain: true,
                                    source: [name: 'v-name', internalCode: 'v-code'],
                                    paths: ['name', 'internalCode']],
            BcPublisher          : [type: BcPublisher, domain: true,
                                    source: [name: 'v-name', taxId: 'v-tax', address: [street: 'v-street', secretCode: 'v-code']],
                                    paths: ['name', 'taxId', 'address.street', 'address.secretCode']],
            BcArticle            : [type: BcArticle, domain: true,
                                    source: [code: 'v-code', notes: 'v-notes', baseOnly: 'v-base', headline: 'v-headline', slug: 'v-slug'],
                                    paths: ['code', 'notes', 'baseOnly', 'headline', 'slug']],
            BcImporter           : [type: BcImporter, domain: true,
                                    source: [isbn: 'v-isbn', summary: 'v-summary', title: 'v-title'],
                                    paths: ['isbn', 'summary', 'title']],
            BcShared             : [type: BcShared, domain: true,
                                    source: [name: 'v-name', code: 'v-code', other: 'v-other'],
                                    paths: ['name', 'code', 'other']],
            BcFormatted          : [type: BcFormatted, domain: true,
                                    source: [published: '2020-01-02', shout: 'quiet', hidden: 'v-hidden'],
                                    paths: ['published', 'shout', 'hidden']],
            BcTenanted           : [type: BcTenanted, domain: true,
                                    source: [tenantId: 'v-tenant', name: 'v-name', secret: 'v-secret'],
                                    paths: ['tenantId', 'name', 'secret']],
            BcDerived            : [type: BcDerived, domain: true,
                                    source: [name: 'v-name', computed: '5', hidden: 'v-hidden'],
                                    paths: ['name', 'computed', 'hidden']],
            BcSecondary          : [type: BcSecondary, domain: true,
                                    source: [name: 'v-name', secret: 'v-secret'],
                                    paths: ['name', 'secret']],
            BcNoConstraints      : [type: BcNoConstraints, domain: true,
                                    source: [name: 'v-name', other: 'v-other'],
                                    paths: ['name', 'other']],
            BcCommand            : [type: BcCommand, command: true,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note',
                                             nested: [value: 'v-value', hiddenValue: 'v-hidden']],
                                    paths: ['name', 'secret', 'note', 'nested.value', 'nested.hiddenValue']],
            BcSubCommand         : [type: BcSubCommand, command: true,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note', extra: 'v-extra',
                                             subSecret: 'v-sub', nested: [value: 'v-value', hiddenValue: 'v-hidden']],
                                    paths: ['name', 'secret', 'note', 'extra', 'subSecret', 'nested.value', 'nested.hiddenValue']],
            BcDirectSubCommand   : [type: BcDirectSubCommand, command: true,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note', extra: 'v-extra',
                                             subSecret: 'v-sub', nested: [value: 'v-value', hiddenValue: 'v-hidden']],
                                    paths: ['name', 'secret', 'note', 'extra', 'subSecret', 'nested.value', 'nested.hiddenValue']],
            BcImportingCommand   : [type: BcImportingCommand, command: true,
                                    source: [isbn: 'v-isbn', summary: 'v-summary', title: 'v-title'],
                                    paths: ['isbn', 'summary', 'title']],
            BcNested             : [type: BcNested,
                                    source: [value: 'v-value', hiddenValue: 'v-hidden'],
                                    paths: ['value', 'hiddenValue']],
            BcPlainPogo          : [type: BcPlainPogo,
                                    source: [name: 'v-name', secret: 'v-secret'],
                                    paths: ['name', 'secret']],
            BcClosurePogo        : [type: BcClosurePogo,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                                    paths: ['name', 'secret', 'note']],
            BcStaticMapPogo      : [type: BcStaticMapPogo,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                                    paths: ['name', 'secret', 'note']],
            BcInstanceMapPogo    : [type: BcInstanceMapPogo,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                                    paths: ['name', 'secret', 'note']],
            BcConstraintsMapPogo : [type: BcConstraintsMapPogo,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                                    paths: ['name', 'secret', 'note']],
            BcStaticGetterPogo   : [type: BcStaticGetterPogo,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                                    paths: ['name', 'secret', 'note']],
            BcMapValuesPogo      : [type: BcMapValuesPogo,
                                    source: [name: 'v-name', secret: 'v-secret', note: 'v-note', other: 'v-other'],
                                    paths: ['name', 'secret', 'note', 'other']],
            BcPropertyMissingPogo: [type: BcPropertyMissingPogo,
                                    source: [name: 'v-name', secret: 'v-secret'],
                                    paths: ['name', 'secret']],
    ]

    private BindableMatrix() {
    }

    /**
     * Every row of the fixtures named, as {@code fixture|entry point|mode}.
     */
    static List<String> rows(List<String> fixtureNames) {
        List<String> rows = []
        for (String fixtureName in fixtureNames) {
            Map fixture = FIXTURES[fixtureName]
            List<String> entries = fixture.domain ? DOMAIN_ENTRIES : fixture.command ? COMMAND_ENTRIES : MAP_ENTRIES
            for (String entry in entries) {
                for (String mode in MODES) {
                    rows << "${fixtureName}|${entry}|${mode}".toString()
                }
            }
        }
        rows
    }

    /**
     * Binds the row and describes the result.
     *
     * @param row the row, {@code fixture|entry point|mode}
     * @param grailsApplication the application, which the mode is configured on
     * @param controller the controller that binds the {@code bindData} and {@code command} rows, or null where there is none
     * @param params the request parameters of that controller
     */
    static String measure(String row, GrailsApplication grailsApplication, def controller, Map params) {
        List<String> parts = row.tokenize('|')
        String fixtureName = parts[0]
        String entry = parts[1]
        String mode = parts[2]
        Map fixture = FIXTURES[fixtureName]
        Class type = fixture.type
        Map source = fixture.source
        List<String> paths = fixture.paths
        withMode(grailsApplication, mode) {
            try {
                switch (entry) {
                    case 'lists':
                        return describeLists(type)
                    case 'utils':
                        return describe(bindFresh(type) { DataBindingUtils.bindObjectToInstance(it, copy(source)) }, paths)
                    case 'utils+include':
                        return describe(bindFresh(type) {
                            DataBindingUtils.bindObjectToInstance(it, copy(source), new ArrayList(source.keySet()), [], null)
                        }, paths)
                    case 'utils+exclude':
                        return describe(bindFresh(type) {
                            DataBindingUtils.bindObjectToInstance(it, copy(source), null, [paths[0]], null)
                        }, paths)
                    case 'domain':
                        return describe(bindFresh(type) {
                            DataBindingUtils.bindObjectToDomainInstance(persistentEntity(grailsApplication, type), it, copy(source))
                        }, paths)
                    case 'properties':
                        return describe(bindFresh(type) { it.properties = copy(source) }, paths)
                    case 'constructor':
                        return describe(type.newInstance(copy(source)), paths)
                    case 'bindData':
                        return describe(bindFresh(type) { controller.bindData(it, copy(source)) }, paths)
                    case 'bindData+include':
                        return describe(bindFresh(type) {
                            controller.bindData(it, copy(source), [include: new ArrayList(source.keySet())])
                        }, paths)
                    case 'bindData+exclude':
                        return describe(bindFresh(type) { controller.bindData(it, copy(source), [exclude: [paths[0]]]) }, paths)
                    case 'command':
                        params.clear()
                        params.putAll(flatten(source))
                        return describe(controller."bind${fixtureName}"().command, paths)
                    default:
                        throw new IllegalArgumentException("Unknown entry point [$entry]")
                }
            } catch (Throwable e) {
                return "threw ${e.getClass().name}: ${e.message}".toString()
            } finally {
                BcBook.staticValue = 'static'
            }
        }
    }

    /**
     * Checks a measured row against what it is expected to be, or, when recording, writes the row down.
     */
    static boolean check(String spec, String row, String actual, Map<String, String> expected) {
        String recordTo = System.getenv('BINDABLE_MATRIX_RECORD')
        if (recordTo) {
            Path file = Paths.get(recordTo)
            Files.writeString(file, "${spec}\t${row}\t${actual}\n".toString(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            return true
        }
        assert expected.containsKey(row)
        assert actual == expected[row]
        true
    }

    static <T> T withMode(GrailsApplication grailsApplication, String mode, Closure<T> block) {
        def config = grailsApplication.config
        config.grails.databinding.denyByDefault = mode == DENY
        DataBindingUtils.clearBindingCaches()
        try {
            return block.call()
        } finally {
            config.grails.databinding.denyByDefault = false
            DataBindingUtils.clearBindingCaches()
        }
    }

    static String describeLists(Class type) {
        "include=${BindingIncludeLists.propertyNames(type)} bindable=${BindingIncludeLists.bindablePropertyNames(type)} " +
                "unbindable=${BindingIncludeLists.unbindablePropertyNames(type)}"
    }

    static String describe(Object target, List<String> paths) {
        paths.collect { String path -> "${path}=${format(read(target, path))}" }.join(';')
    }

    private static Object bindFresh(Class type, Closure bind) {
        Object target = type.getDeclaredConstructor().newInstance()
        bind.call(target)
        target
    }

    private static PersistentEntity persistentEntity(GrailsApplication grailsApplication, Class type) {
        try {
            return grailsApplication.mappingContext.getPersistentEntity(type.name)
        } catch (Throwable ignored) {
            return null
        }
    }

    private static Object read(Object target, String path) {
        Object value = target
        for (String name in path.tokenize('.')) {
            if (value == null) {
                return null
            }
            value = value."$name"
        }
        value
    }

    private static String format(Object value) {
        if (value instanceof Date) {
            SimpleDateFormat format = new SimpleDateFormat('yyyy-MM-dd')
            format.timeZone = TimeZone.getTimeZone('UTC')
            return format.format((Date) value)
        }
        String.valueOf(value)
    }

    static Map copySource(Map source) {
        copy(source)
    }

    private static Map copy(Map source) {
        source.collectEntries { key, value -> [(key): value instanceof Map ? copy((Map) value) : value] }
    }

    private static Map flatten(Map source, String prefix = '') {
        Map flat = [:]
        source.each { key, value ->
            if (value instanceof Map) {
                flat.putAll(flatten((Map) value, "${prefix}${key}."))
            } else {
                flat["${prefix}${key}".toString()] = value instanceof Date ? value : String.valueOf(value)
            }
        }
        flat
    }
}
