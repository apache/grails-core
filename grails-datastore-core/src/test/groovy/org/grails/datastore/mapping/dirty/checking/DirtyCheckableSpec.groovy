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
package org.grails.datastore.mapping.dirty.checking

import java.lang.reflect.Method

import groovy.transform.Generated
import groovy.transform.Sortable

import spock.lang.Issue
import spock.lang.Specification

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext

class DirtyCheckableSpec extends Specification {

    @Issue('https://github.com/apache/grails-data-mapping/issues/1231')
    def 'setting a field that implements Comparable dirty checks properly'() {

        given: 'a person'
        def person = new Person(name: 'John Doe')

        and: 'a blog post'
        def blogPost = new BlogPost(title: 'Hello World', content: 'some content')
        person.lastViewedPost = blogPost

        and: 'a second blog post is made'
        def anotherBlogPost = new BlogPost(title: blogPost.title, content: 'different content, same title')

        and: 'change list is reset'
        person.trackChanges()

        when: 'the lastViewedPost is set to something different'
        person.lastViewedPost = anotherBlogPost

        and: 'markDirty is called (normally would be weaved in by a DirtyCheckingTransformer)'
        person.markDirty('lastViewedPost', anotherBlogPost, blogPost)

        then:
        person.hasChanged()
        person.hasChanged('lastViewedPost')
        person.getOriginalValue('lastViewedPost').equals(blogPost)
    }

    def 'setting a field that is a boolean dirty checks properly'() {

        given: 'a class with a boolean property'
        def animal = new Animal()
        animal.trackChanges()

        when: 'a boolean property is changed'
        animal.barks = true
        animal.markDirty('barks', true, false)

        then: 'the property changed'
        animal.barks
        animal.hasChanged()
        animal.hasChanged('barks')

        when: 'it is set to false'
        animal.trackChanges() // reset
        animal.barks = false
        animal.markDirty('barks', false, true)

        then: 'the property changed'
        !animal.barks
        animal.hasChanged()
        animal.hasChanged('barks')

    }

    def 'an instance that only just started tracking has no changes'() {

        given: 'a tracked instance'
        def person = new Person(name: 'John Doe')
        person.trackChanges()

        expect:
        !person.hasChanged()
        !person.hasChanged('name')
        person.listDirtyPropertyNames().isEmpty()
        person.getOriginalValue('name') == null
    }

    def 'a change to one tracked instance is not seen by another'() {

        given: 'two tracked instances without changes'
        def first = new Person(name: 'First')
        def second = new Person(name: 'Second')
        first.trackChanges()
        second.trackChanges()

        when:
        first.markDirty('name', 'Changed', 'First')

        then:
        first.listDirtyPropertyNames() == ['name']
        first.getOriginalValue('name') == 'First'
        !second.hasChanged()
        second.listDirtyPropertyNames().isEmpty()
    }

    def 'marking a property without a new value records its current value'() {

        given:
        def person = new Person(name: 'John Doe')
        person.trackChanges()

        when:
        person.markDirty('name')

        then:
        person.hasChanged('name')
        !person.hasChanged('lastViewedPost')
        person.getOriginalValue('name') == 'John Doe'
    }

    def 'an unchanged value leaves a tracked instance clean'() {

        given:
        def person = new Person(name: 'John Doe')
        person.trackChanges()

        when:
        person.markDirty('name', 'John Doe')
        person.markDirty('name', 'John Doe', 'John Doe')

        then:
        !person.hasChanged()
    }

    def 'marking a clean instance dirty marks every property, until one is marked'() {

        given:
        def person = new Person(name: 'John Doe')
        person.trackChanges()

        when:
        person.markDirty()

        then:
        person.hasChanged()
        person.hasChanged('name')
        person.hasChanged('lastViewedPost')
        person.listDirtyPropertyNames().isEmpty()

        when:
        person.markDirty('name')

        then:
        person.listDirtyPropertyNames() == ['name']
        !person.hasChanged('lastViewedPost')
    }

    def 'tracking changes again discards the recorded ones'() {

        given:
        def person = new Person(name: 'John Doe')
        person.trackChanges()
        person.markDirty('name')

        when:
        person.trackChanges()

        then:
        !person.hasChanged()
        person.listDirtyPropertyNames().isEmpty()
    }

    def 'instances synced while clean see the changes made through either of them'() {

        given: 'a tracked instance synced with another, the way a proxy is with its target'
        def target = new Person(name: 'John Doe')
        def proxy = new Person(name: 'John Doe')
        target.trackChanges()
        target.syncChangedProperties(proxy)

        expect:
        !proxy.hasChanged()

        when:
        target.markDirty('name')

        then:
        proxy.listDirtyPropertyNames() == ['name']

        when:
        proxy.markDirty('lastViewedPost')

        then:
        target.listDirtyPropertyNames() == ['name', 'lastViewedPost']
    }

    def 'an instance that is not tracking records nothing'() {

        given:
        def person = new Person(name: 'John Doe')

        when:
        person.markDirty()
        person.markDirty('name')
        person.markDirty('name', 'Changed', 'John Doe')

        then:
        person.hasChanged()
        person.hasChanged('name')
        person.listDirtyPropertyNames().isEmpty()
        person.getOriginalValue('name') == null
    }

    def 'marking a property of a wholly dirty instance goes through an overridden trackChanges'() {

        given:
        def tracked = new TrackCounting(name: 'John Doe')
        tracked.trackChanges()
        tracked.markDirty()

        when:
        tracked.markDirty('name')

        then:
        tracked.trackCount == 2
        tracked.listDirtyPropertyNames() == ['name']

        when:
        tracked.trackChanges()
        tracked.markDirty()
        tracked.markDirty('name', 'Changed', 'John Doe')

        then:
        tracked.trackCount == 4
        tracked.listDirtyPropertyNames() == ['name']
        tracked.getOriginalValue('name') == 'John Doe'
    }

    def 'the dirty checking state of a clean instance shows later changes'() {

        given:
        def reflector = new KeyValueMappingContext('test').addPersistentEntity(CloneableItem).reflector
        def item = new CloneableItem(name: 'foo')
        item.trackChanges()

        when:
        def state = reflector.getDirtyCheckingState(item)

        then:
        state.isEmpty()

        when:
        item.markDirty('name')

        then:
        state == [name: 'foo']
        reflector.getDirtyCheckingState(item).is(state)
    }

    def 'a clone made while an instance is clean shares its changes'() {

        given:
        def item = new CloneableItem(name: 'foo')
        item.trackChanges()
        def copy = item.clone()

        when:
        item.markDirty('name')

        then:
        copy.listDirtyPropertyNames() == ['name']

        when:
        copy.trackChanges()

        then:
        !copy.hasChanged()
        item.hasChanged('name')
    }

    void 'test that all DirtyCheckable trait methods are marked as Generated'() {

        expect: 'all DirtyCheckable methods are marked as Generated on implementation class'
        DirtyCheckable.methods.each { Method traitMethod ->
            assert Animal.getMethod(traitMethod.name, traitMethod.parameterTypes).isAnnotationPresent(Generated)
        }
    }
}

class Animal implements DirtyCheckable {
    boolean barks
}

class TrackCounting implements DirtyCheckable {
    String name
    int trackCount

    @Override
    void trackChanges() {
        trackCount++
        DirtyCheckable.super.trackChanges()
    }
}

class CloneableItem implements DirtyCheckable, Cloneable {
    Long id
    String name

    @Override
    CloneableItem clone() {
        (CloneableItem) super.clone()
    }
}

class Person implements DirtyCheckable {
    String name
    BlogPost lastViewedPost
}

@Sortable(includes = ['title'])
class BlogPost {
    String title
    String content
}
