/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.grails.data.testing.tck.tests

import spock.lang.Requires

import grails.gorm.DetachedCriteria
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.JsonParityAddress
import org.apache.grails.data.testing.tck.domains.JsonParityAuthor
import org.apache.grails.data.testing.tck.domains.JsonParityDimensions
import org.apache.grails.data.testing.tck.domains.JsonParityItem
import org.apache.grails.data.testing.tck.domains.JsonPathChartSize
import org.apache.grails.data.testing.tck.support.JsonPathChart

/**
 * What each datastore that stores a property as JSON does beyond the behaviour chart of {@link JsonPathChart}: where
 * queries, paths through associations and embedded components, ordering, the criteria a path does not support, criteria
 * on a whole property, and how a value changed in place is stored. Each row gives what the datastores answer alike under
 * {@code all}, and what a datastore answers otherwise under its name: a list of names, a text, or the simple name of the
 * exception a query throws. A row whose control is an ordinary property shows what the datastore does without JSON.
 */
@Requires({ JsonPathChart.datastore() != null })
class JsonPropertyParitySpec extends GrailsDataTckSpec {

    @Override
    void setupSpec() {
        manager.registerDomainClasses(JsonParityItem, JsonParityAuthor)
    }

    static List<String> names(Object results) { ((results as List)*.getAt('name') as List<String>).sort() }
    static List<String> ordered(Object results) { ((results as List)*.getAt('name') as List<String>) }

    static void seed() {
        JsonParityAuthor oslo = new JsonParityAuthor(name: 'oslo', profile: [city: 'Oslo', visits: 3]).save(flush: true, failOnError: true)
        JsonParityAuthor rome = new JsonParityAuthor(name: 'rome', profile: [city: 'Rome']).save(flush: true, failOnError: true)
        new JsonParityItem(name: 'first', note: 'x', attributes: [color: 'red', size: 9, lines: [[code: 'a'], [code: 'b']]], tags: ['a', 'b'],
                dimensions: new JsonParityDimensions(width: 2, height: 1), author: oslo, address: new JsonParityAddress(city: 'Oslo', geo: [lat: 1.5]))
                .save(flush: true, failOnError: true)
        new JsonParityItem(name: 'second', attributes: [color: 'blue', size: 10, lines: [[code: 'b']]], tags: ['c'],
                dimensions: new JsonParityDimensions(width: 1, height: 1), author: rome, address: new JsonParityAddress(city: 'Rome', geo: [lat: 2.5]))
                .save(flush: true, failOnError: true)
        new JsonParityItem(name: 'third', address: new JsonParityAddress(city: 'Nowhere')).save(flush: true, failOnError: true)
        JsonParityItem.withSession { it.flush(); it.clear() }
    }

    static void flushAndClear() {
        JsonParityItem.withSession { it.flush(); it.clear() }
    }

    /**
     * The queries, each named after what it measures, of the items that {@link #seed()} saves.
     */
    static final List<List<Object>> QUERIES = [
            ['where attributes.color == red', { names(JsonParityItem.where { attributes.color == 'red' }.list()) }],
            ['where attributes.size > 9', { names(JsonParityItem.where { attributes.size > 9 }.list()) }],
            ['where tags[0] == a', { names(JsonParityItem.where { tags[0] == 'a' }.list()) }],
            ['where attributes.lines[1].code == b', { names(JsonParityItem.where { attributes.lines[1].code == 'b' }.list()) }],
            ['where dimensions.width > 1', { names(JsonParityItem.where { dimensions.width > 1 }.list()) }],
            ['where author { profile.city == Oslo }', { names(JsonParityItem.where { author { profile.city == 'Oslo' } }.list()) }],
            ['where author.profile.city == Oslo', { names(JsonParityItem.where { author.profile.city == 'Oslo' }.list()) }],
            ['where address.geo.lat == 1.5', { names(JsonParityItem.where { address.geo.lat == 1.5 }.list()) }],
            ['where address { geo.lat == 1.5 }', { names(JsonParityItem.where { address { geo.lat == 1.5 } }.list()) }],
            ['where address.city == Oslo (control)', { names(JsonParityItem.where { address.city == 'Oslo' }.list()) }],
            ['eq author.profile.city', { names(JsonParityItem.withCriteria { eq 'author.profile.city', 'Oslo' }) }],
            ['detached eq author.profile.city', { names(new DetachedCriteria(JsonParityItem).build { eq 'author.profile.city', 'Oslo' }.list()) }],
            ['createAlias author a; eq a.profile.city', { names(JsonParityItem.withCriteria { createAlias('author', 'a'); eq 'a.profile.city', 'Oslo' }) }],
            ['createAlias author author; eq author.profile.city', { names(JsonParityItem.withCriteria { createAlias('author', 'author'); eq 'author.profile.city', 'Oslo' }) }],
            ['author { eq profile.city }', { names(JsonParityItem.withCriteria { author { eq 'profile.city', 'Oslo' } }) }],
            ['detached author { eq profile.city }', { names(new DetachedCriteria(JsonParityItem).build { author { eq 'profile.city', 'Oslo' } }.list()) }],
            ['isNull author.profile.city', { names(JsonParityItem.withCriteria { isNull 'author.profile.city' }) }],
            ['eq author.name (control)', { names(JsonParityItem.withCriteria { eq 'author.name', 'oslo' }) }],
            ['order attributes.color', { ordered(JsonParityItem.withCriteria { isNotNull 'attributes.color'; order 'attributes.color' }) }],
            ['order attributes.color desc', { ordered(JsonParityItem.withCriteria { isNotNull 'attributes.color'; order 'attributes.color', 'desc' }) }],
            ['order attributes.size', { ordered(JsonParityItem.withCriteria { isNotNull 'attributes.size'; order 'attributes.size' }) }],
            ['order attributes.color with nulls', { ordered(JsonParityItem.withCriteria { order 'attributes.color' }) }],
            ['detached sort attributes.color', { ordered(new DetachedCriteria(JsonParityItem).build { isNotNull 'attributes.color' }.sort('attributes.color').list()) }],
            ['criteria list(sort: attributes.color)', { ordered(JsonParityItem.createCriteria().list(sort: 'attributes.color') { isNotNull 'attributes.color' }) }],
            ['list(sort: attributes.color)', { ordered(JsonParityItem.list(sort: 'attributes.color')) }],
            ['where list(sort: attributes.color)', { ordered(JsonParityItem.where { attributes.color != null }.list(sort: 'attributes.color')) }],
            ['order author.profile.city', { ordered(JsonParityItem.withCriteria { isNotNull 'author'; order 'author.profile.city', 'desc' }) }],
            ['rlike', { names(JsonParityItem.withCriteria { rlike 'attributes.color', '^r.d$' }) }],
            ['eq ignoreCase text', { names(JsonParityItem.withCriteria { eq 'attributes.color', 'RED', [ignoreCase: true] }) }],
            ['eq ignoreCase number', { names(JsonParityItem.withCriteria { eq 'attributes.size', 9, [ignoreCase: true] }) }],
            ['eqProperty path, name', { names(JsonParityItem.withCriteria { eqProperty 'attributes.color', 'name' }) }],
            ['eqProperty name, path', { names(JsonParityItem.withCriteria { eqProperty 'name', 'attributes.color' }) }],
            ['sizeEq tags[0]', { names(JsonParityItem.withCriteria { sizeEq 'tags[0]', 1 }) }],
            ['sizeEq attributes.lines', { names(JsonParityItem.withCriteria { sizeEq 'attributes.lines', 2 }) }],
            ['isEmpty attributes.lines', { names(JsonParityItem.withCriteria { isEmpty 'attributes.lines' }) }],
            ['projection property attributes.color', { (JsonParityItem.withCriteria { isNotNull 'attributes.color'; projections { property 'attributes.color' } } as List).collect { String.valueOf(it) }.sort() }],
            ['projection property attributes', { (JsonParityItem.withCriteria { isNotNull 'attributes'; projections { property 'attributes' } } as List).collect { it?.color }.sort() }],
            ['eq attributes same order', { names(JsonParityItem.withCriteria { eq 'attributes', [color: 'red', size: 9, lines: [[code: 'a'], [code: 'b']]] }) }],
            ['eq attributes other order', { names(JsonParityItem.withCriteria { eq 'attributes', [size: 9, color: 'red', lines: [[code: 'a'], [code: 'b']]] }) }],
            ['eq attributes subset', { names(JsonParityItem.withCriteria { eq 'attributes', [color: 'red'] }) }],
            ['eq tags list', { names(JsonParityItem.withCriteria { eq 'tags', ['a', 'b'] }) }],
            ['findAllByTags', { names(JsonParityItem.findAllByTags(['a', 'b'])) }],
            ['where tags == list', { names(JsonParityItem.where { tags == ['a', 'b'] }.list()) }],
            ['ne tags list', { names(JsonParityItem.withCriteria { ne 'tags', ['a', 'b'] }) }],
            ['in tags lists', { names(JsonParityItem.withCriteria { inList 'tags', [['a', 'b'], ['c']] }) }],
            ['author { eq profile same order }', { names(JsonParityItem.withCriteria { author { eq 'profile', [city: 'Oslo', visits: 3] } }) }],
            ['author { eq profile other order }', { names(JsonParityItem.withCriteria { author { eq 'profile', [visits: 3, city: 'Oslo'] } }) }],
            ['eq dimensions object', { names(JsonParityItem.withCriteria { eq 'dimensions', new JsonParityDimensions(width: 2, height: 1) }) }],
            ['eq address.geo.lat', { names(JsonParityItem.withCriteria { eq 'address.geo.lat', 1.5 }) }],
            ['address { eq geo.lat }', { names(JsonParityItem.withCriteria { address { eq 'geo.lat', 1.5 } }) }],
            ['detached eq address.geo.lat', { names(new DetachedCriteria(JsonParityItem).build { eq 'address.geo.lat', 1.5 }.list()) }],
            ['eq address.city (control)', { names(JsonParityItem.withCriteria { eq 'address.city', 'Oslo' }) }],
            ['address { eq city } (control)', { names(JsonParityItem.withCriteria { address { eq 'city', 'Oslo' } }) }],
            ['eq note null (control)', { names(JsonParityItem.withCriteria { eq 'note', null }) }],
            ['ne note null (control)', { names(JsonParityItem.withCriteria { ne 'note', null }) }],
            ['detached eq note null (control)', { names(new DetachedCriteria(JsonParityItem).build { eq 'note', null }.list()) }],
            ['eq attributes null (whole)', { names(JsonParityItem.withCriteria { eq 'attributes', null }) }],
            ['findAllByNote(null) (control)', { names(JsonParityItem.findAllByNote(null)) }],
            ['in attributes maps', { names(JsonParityItem.withCriteria { inList 'attributes', [[color: 'blue', size: 10, lines: [[code: 'b']]]] }) }],
            ['ne attributes map', { names(JsonParityItem.withCriteria { ne 'attributes', [color: 'blue', size: 10, lines: [[code: 'b']]] }) }],
            ['where address { city == Oslo } (control)', { names(JsonParityItem.where { address { city == 'Oslo' } }.list()) }],
            ['ne note x (control)', { names(JsonParityItem.withCriteria { ne 'note', 'x' }) }],
            ['detached sort attributes.size', { ordered(new DetachedCriteria(JsonParityItem).build { isNotNull 'attributes.size' }.sort('attributes.size').list()) }],
    ]

    /**
     * The ways of storing and changing a value, each named after what it measures.
     */
    static final List<List<Object>> STORAGE = [
            ['types in a map after reload', {
                JsonParityItem item = new JsonParityItem(name: 'typed', attributes: [date: new Date(0), kind: JsonPathChartSize.LARGE, amount: 1.25G,
                        whole: 2.0G, set: ['a', 'b'] as Set, long: 3000000000L, list: [1, 'a']]).save(flush: true, failOnError: true)
                flushAndClear()
                Map loaded = JsonParityItem.get(item.id).attributes
                loaded.collect { k, v -> "${k}=${v?.getClass()?.simpleName}:${v}" }.join('; ')
            }],
            ['dirty: isDirty() after in-place change', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); i.attributes.color = 'green'; i.isDirty() }],
            ['dirty: isDirty(attributes) after in-place change', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); i.attributes.color = 'green'; i.isDirty('attributes') }],
            ['dirty: isDirty(dimensions) after in-place change', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); i.dimensions.width = 7; i.isDirty('dimensions') }],
            ['dirty: dirtyPropertyNames after in-place change', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); i.attributes.color = 'green'; (i.dirtyPropertyNames as List).sort(false) }],
            ['dirty: getPersistentValue(attributes) after in-place change', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); i.attributes.color = 'green'; i.getPersistentValue('attributes')?.color }],
            ['dirty: hasChanged(attributes) after in-place change', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); i.attributes.color = 'green'; i.hasChanged('attributes') }],
            ['dirty: isDirty() untouched', { seed(); JsonParityItem i = JsonParityItem.findByName('first'); assert i.attributes.color; i.isDirty() }],
            ['in-place change written by flush without save', {
                seed()
                JsonParityItem item = JsonParityItem.findByName('first')
                item.attributes.color = 'green'
                item.tags << 'z'
                flushAndClear()
                JsonParityItem again = JsonParityItem.findByName('first')
                "color=${again.attributes.color} tags=${again.tags} version=${again.version}"
            }],
            ['in-place change written by save', {
                seed()
                JsonParityItem item = JsonParityItem.findByName('first')
                item.attributes.color = 'green'
                item.save(flush: true)
                flushAndClear()
                JsonParityItem again = JsonParityItem.findByName('first')
                "color=${again.attributes.color} version=${again.version}"
            }],
            ['in-place change of embedded json written by flush / save', {
                seed()
                JsonParityItem item = JsonParityItem.findByName('first')
                item.address.geo.lat = 9
                boolean dirty = item.isDirty()
                flushAndClear()
                JsonParityItem flushed = JsonParityItem.findByName('first')
                String afterFlush = "lat=${flushed.address.geo.lat} version=${flushed.version}"
                flushed.address.geo.lat = 8
                flushed.save(flush: true)
                flushAndClear()
                JsonParityItem saved = JsonParityItem.findByName('first')
                "dirty=${dirty} afterFlush: ${afterFlush} afterSave: lat=${saved.address.geo.lat} version=${saved.version}"
            }],
            ['untouched entity not updated by flush', {
                seed()
                JsonParityItem item = JsonParityItem.findByName('first')
                assert item.attributes.color == 'red' && item.dimensions.width == 2
                flushAndClear()
                "version=${JsonParityItem.findByName('first').version}"
            }],
            ['untouched entity, save(flush)', {
                seed()
                JsonParityItem item = JsonParityItem.findByName('first')
                item.save(flush: true)
                flushAndClear()
                "version=${JsonParityItem.findByName('first').version}"
            }],
            ['detached untouched save()', {
                new JsonParityItem(name: 'loose', attributes: [color: 'red'], tags: ['a']).save(flush: true, failOnError: true)
                flushAndClear()
                JsonParityItem item = JsonParityItem.findByName('loose')
                JsonParityItem.withSession { it.clear() }
                item.save(flush: true)
                flushAndClear()
                "version=${JsonParityItem.findByName('loose').version}"
            }],
            ['detached changed in place save()', {
                new JsonParityItem(name: 'loose', attributes: [color: 'red'], tags: ['a']).save(flush: true, failOnError: true)
                flushAndClear()
                JsonParityItem item = JsonParityItem.findByName('loose')
                JsonParityItem.withSession { it.clear() }
                item.attributes.color = 'green'
                item.save(flush: true)
                flushAndClear()
                JsonParityItem again = JsonParityItem.findByName('loose')
                "color=${again.attributes.color} version=${again.version}"
            }],
            ['detached untouched merge()', {
                new JsonParityItem(name: 'loose', attributes: [color: 'red'], tags: ['a']).save(flush: true, failOnError: true)
                flushAndClear()
                JsonParityItem item = JsonParityItem.findByName('loose')
                JsonParityItem.withSession { it.clear() }
                item.merge(flush: true)
                flushAndClear()
                "version=${JsonParityItem.findByName('loose').version}"
            }],
            ['saved value changed in place before next flush', {
                Map attributes = [color: 'red']
                JsonParityItem item = new JsonParityItem(name: 'kept', attributes: attributes).save(flush: true, failOnError: true)
                attributes.color = 'blue'
                JsonParityItem.withSession { it.flush() }
                JsonParityItem.withSession { it.clear() }
                JsonParityItem again = JsonParityItem.get(item.id)
                "color=${again.attributes.color} version=${again.version}"
            }],
    ]

    /**
     * What each datastore answers, by the name of a query or of a way of storing.
     */
    static final Map<String, Map<Object, String>> OUTCOMES = [
            ('where attributes.color == red'): [all: '[first]'],
            ('where attributes.size > 9'): [all: '[second]'],
            ('where tags[0] == a'): [all: '[first]'],
            ('where attributes.lines[1].code == b'): [all: '[first]'],
            ('where dimensions.width > 1'): [all: '[first]'],
            ('where author { profile.city == Oslo }'): [all: '[first]'],
            ('where author.profile.city == Oslo'): [all: 'thrown MissingMethodException'],
            ('where address.geo.lat == 1.5'): [all: 'thrown IllegalArgumentException'],
            ('where address { geo.lat == 1.5 }'): [all: '[first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('where address.city == Oslo (control)'): [all: '[first]'],
            ('eq author.profile.city'): [all: '[first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('detached eq author.profile.city'): [all: '[first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('createAlias author a; eq a.profile.city'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): 'thrown ConfigurationException', (JsonPathChart.IN_MEMORY): 'thrown MissingMethodException'],
            ('createAlias author author; eq author.profile.city'): [all: '[first]', (JsonPathChart.IN_MEMORY): 'thrown MissingMethodException'],
            ('author { eq profile.city }'): [all: '[first]'],
            ('detached author { eq profile.city }'): [all: '[first]'],
            ('isNull author.profile.city'): [all: '[]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('eq author.name (control)'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): '[first]', (JsonPathChart.IN_MEMORY): 'thrown IllegalArgumentException'],
            ('order attributes.color'): [all: '[second, first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('order attributes.color desc'): [all: '[first, second]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('order attributes.size'): [all: '[second, first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('order attributes.color with nulls'): [all: '[third, second, first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('detached sort attributes.color'): [all: '[second, first]', (JsonPathChart.HIBERNATE5_H2): 'thrown IllegalArgumentException'],
            ('criteria list(sort: attributes.color)'): [all: 'thrown IllegalArgumentException'],
            ('list(sort: attributes.color)'): [all: 'thrown IllegalArgumentException'],
            ('where list(sort: attributes.color)'): [all: 'thrown IllegalArgumentException'],
            ('order author.profile.city'): [all: '[second, first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('rlike'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): '[first]', (JsonPathChart.IN_MEMORY): 'thrown InvalidDataAccessResourceUsageException'],
            ('eq ignoreCase text'): [(JsonPathChart.HIBERNATE5_H2): 'thrown IllegalArgumentException', (JsonPathChart.HIBERNATE7_H2): '[first]', (JsonPathChart.IN_MEMORY): 'thrown MissingMethodException'],
            ('eq ignoreCase number'): [(JsonPathChart.HIBERNATE5_H2): 'thrown IllegalArgumentException', (JsonPathChart.HIBERNATE7_H2): '[first]', (JsonPathChart.IN_MEMORY): 'thrown MissingMethodException'],
            ('eqProperty path, name'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): 'thrown UnsupportedOperationException', (JsonPathChart.IN_MEMORY): 'thrown InvalidDataAccessResourceUsageException'],
            ('eqProperty name, path'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): 'thrown UnsupportedOperationException', (JsonPathChart.IN_MEMORY): 'thrown InvalidDataAccessResourceUsageException'],
            ('sizeEq tags[0]'): [(JsonPathChart.HIBERNATE5_H2): 'thrown MappingException', (JsonPathChart.HIBERNATE7_H2): 'thrown UnsupportedOperationException', (JsonPathChart.IN_MEMORY): 'thrown InvalidDataAccessResourceUsageException'],
            ('sizeEq attributes.lines'): [(JsonPathChart.HIBERNATE5_H2): 'thrown MappingException', (JsonPathChart.HIBERNATE7_H2): 'thrown UnsupportedOperationException', (JsonPathChart.IN_MEMORY): 'thrown InvalidDataAccessResourceUsageException'],
            ('isEmpty attributes.lines'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): 'thrown UnsupportedOperationException', (JsonPathChart.IN_MEMORY): 'thrown InvalidDataAccessResourceUsageException'],
            ('projection property attributes.color'): [(JsonPathChart.HIBERNATE5_H2): 'thrown QueryException', (JsonPathChart.HIBERNATE7_H2): 'thrown ConfigurationException', (JsonPathChart.IN_MEMORY): 'thrown MissingPropertyException'],
            ('projection property attributes'): [all: '[blue, red]'],
            ('eq attributes same order'): [all: '[first]'],
            ('eq attributes other order'): [all: '[]'],
            ('eq attributes subset'): [all: '[]'],
            ('eq tags list'): [all: '[first]'],
            ('findAllByTags'): [all: '[first]'],
            ('where tags == list'): [all: '[first]'],
            ('ne tags list'): [all: '[second, third]', (JsonPathChart.HIBERNATE5_H2): '[second]'],
            ('in tags lists'): [all: '[first, second]'],
            ('author { eq profile same order }'): [all: '[first]'],
            ('author { eq profile other order }'): [all: '[]', (JsonPathChart.IN_MEMORY): '[first]'],
            ('eq dimensions object'): [all: '[first]'],
            ('eq address.geo.lat'): [all: '[first]'],
            ('address { eq geo.lat }'): [all: '[first]', (JsonPathChart.HIBERNATE5_H2): 'thrown QueryException'],
            ('detached eq address.geo.lat'): [all: '[first]'],
            ('eq address.city (control)'): [all: '[first]'],
            ('address { eq city } (control)'): [all: '[first]'],
            ('eq note null (control)'): [(JsonPathChart.HIBERNATE5_H2): '[]', (JsonPathChart.HIBERNATE7_H2): 'thrown ConfigurationException', (JsonPathChart.IN_MEMORY): '[second, third]'],
            ('ne note null (control)'): [all: '[first]', (JsonPathChart.HIBERNATE5_H2): '[]'],
            ('detached eq note null (control)'): [(JsonPathChart.HIBERNATE5_H2): '[]', (JsonPathChart.HIBERNATE7_H2): 'thrown ConfigurationException', (JsonPathChart.IN_MEMORY): '[second, third]'],
            ('eq attributes null (whole)'): [(JsonPathChart.HIBERNATE5_H2): '[]', (JsonPathChart.HIBERNATE7_H2): 'thrown ConfigurationException', (JsonPathChart.IN_MEMORY): '[third]'],
            ('findAllByNote(null) (control)'): [all: '[second, third]'],
            ('in attributes maps'): [all: '[second]'],
            ('ne attributes map'): [all: '[first, third]', (JsonPathChart.HIBERNATE5_H2): '[first]'],
            ('where address { city == Oslo } (control)'): [all: '[first]'],
            ('ne note x (control)'): [all: '[second, third]', (JsonPathChart.HIBERNATE5_H2): '[]'],
            ('detached sort attributes.size'): [all: '[second, first]', (JsonPathChart.HIBERNATE5_H2): 'thrown IllegalArgumentException'],
            ('types in a map after reload'): [all: 'date=Integer:0; kind=String:LARGE; amount=Double:1.25; whole=Double:2.0; set=ArrayList:[a, b]; long=Long:3000000000; list=ArrayList:[1, a]'],
            ('dirty: isDirty() after in-place change'): [all: 'true', (JsonPathChart.IN_MEMORY): 'false'],
            ('dirty: isDirty(attributes) after in-place change'): [all: 'true', (JsonPathChart.IN_MEMORY): 'false'],
            ('dirty: isDirty(dimensions) after in-place change'): [all: 'true', (JsonPathChart.IN_MEMORY): 'false'],
            ('dirty: dirtyPropertyNames after in-place change'): [all: '[attributes]', (JsonPathChart.IN_MEMORY): '[]'],
            ('dirty: getPersistentValue(attributes) after in-place change'): [all: 'red', (JsonPathChart.IN_MEMORY): 'null'],
            ('dirty: hasChanged(attributes) after in-place change'): [all: 'false'],
            ('dirty: isDirty() untouched'): [all: 'false'],
            ('in-place change written by flush without save'): [all: 'color=green tags=[a, b, z] version=1', (JsonPathChart.IN_MEMORY): 'color=red tags=[a, b] version=0'],
            ('in-place change written by save'): [all: 'color=green version=1'],
            ('in-place change of embedded json written by flush / save'): [all: 'dirty=true afterFlush: lat=9 version=1 afterSave: lat=8 version=2', (JsonPathChart.IN_MEMORY): 'dirty=false afterFlush: lat=1.5 version=0 afterSave: lat=8 version=1'],
            ('untouched entity not updated by flush'): [all: 'version=0'],
            ('untouched entity, save(flush)'): [all: 'version=0', (JsonPathChart.IN_MEMORY): 'version=1'],
            ('detached untouched save()'): [all: 'version=1', (JsonPathChart.HIBERNATE7_H2): 'version=0'],
            ('detached changed in place save()'): [all: 'color=green version=1'],
            ('detached untouched merge()'): [all: 'version=0', (JsonPathChart.IN_MEMORY): 'version=1'],
            ('saved value changed in place before next flush'): [all: 'color=blue version=1', (JsonPathChart.IN_MEMORY): 'color=red version=0'],
    ].asImmutable()

    /**
     * @return what a call gives as text, or the simple name of the exception it throws
     */
    static String outcome(Closure call) {
        try {
            String.valueOf(call.call())
        } catch (Exception e) {
            "thrown ${e.getClass().simpleName}"
        }
    }

    static String expected(String measure) {
        Map<Object, String> outcomes = OUTCOMES[measure]
        outcomes.containsKey(JsonPathChart.datastore()) ? outcomes[JsonPathChart.datastore()] : outcomes.all
    }

    void '#measure gives #expected'() {
        given:
        seed()

        expect:
        outcome(call as Closure) == expected

        where:
        [measure, call] << QUERIES
        expected = expected(measure as String)
    }

    void 'stored: #measure gives #expected'() {
        expect:
        outcome(call as Closure) == expected

        where:
        [measure, call] << STORAGE
        expected = expected(measure as String)
    }
}
