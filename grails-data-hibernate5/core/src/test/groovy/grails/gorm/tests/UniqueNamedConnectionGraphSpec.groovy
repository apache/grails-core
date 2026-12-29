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
package grails.gorm.tests

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.Errors
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The {@code unique} constraint of everything a save on a named connection validates, a subclass, a cascaded child
 * and a change Hibernate finds at a flush, is checked on that connection, and a save through the default connection
 * made afterwards, or at the same time on another thread, is still checked on the default connection.
 */
@Issue('https://github.com/apache/grails-core/issues/16934')
class UniqueNamedConnectionGraphSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            'dataSource.url'      : 'jdbc:h2:mem:ucgDefault;LOCK_TIMEOUT=10000',
            'dataSource.dbCreate' : 'create-drop',
            'dataSource.dialect'  : H2Dialect.name,
            'dataSources.second'  : [url: 'jdbc:h2:mem:ucgSecond;LOCK_TIMEOUT=10000']
    ]), UcgBook, UcgAnimal, UcgDog, UcgAuthor, UcgTitle, UcgOverride, UcgEvented)

    void setup() {
        UcgBook.withNewTransaction {
            new UcgBook(name: 'onDefault').save(validate: false, flush: true)
            new UcgAnimal(tag: 'onDefault').save(validate: false, flush: true)
            new UcgTitle(title: 'onDefault').save(validate: false, flush: true)
        }
        UcgBook.second.withNewTransaction {
            new UcgBook(name: 'onSecond').second.save(validate: false, flush: true)
            new UcgBook(name: 'toRename').second.save(validate: false, flush: true)
            new UcgAnimal(tag: 'onSecond').second.save(validate: false, flush: true)
            new UcgTitle(title: 'onSecond').second.save(validate: false, flush: true)
        }
        UcgBook.hook = null
        UcgOverride.calls.clear()
    }

    void cleanup() {
        UcgBook.hook = null
        [UcgTitle, UcgAuthor, UcgBook, UcgDog, UcgAnimal, UcgOverride, UcgEvented].each { Class type ->
            String hql = "delete from ${type.simpleName}".toString()
            type.withNewTransaction { type.executeUpdate(hql) }
            type.second.withNewTransaction { type.second.executeUpdate(hql) }
        }
    }

    private static <T> T inBoth(Closure<T> work) {
        UcgBook.withNewTransaction { UcgBook.second.withNewTransaction { work.call() } }
    }

    private static UcgAuthor authorWith(String title) {
        UcgAuthor author = new UcgAuthor(name: 'author')
        author.addToTitles(new UcgTitle(title: title))
        author
    }

    private static List<String> names(boolean second) {
        second ? UcgBook.second.withNewSession { UcgBook.second.list()*.name.sort() } :
                UcgBook.withNewSession { UcgBook.list()*.name.sort() }
    }

    private static List<String> titles(boolean second) {
        second ? UcgTitle.second.withNewSession { UcgTitle.second.list()*.title.sort() } :
                UcgTitle.withNewSession { UcgTitle.list()*.title.sort() }
    }

    private static List<String> tags(boolean second) {
        second ? UcgAnimal.second.withNewSession { UcgAnimal.second.list()*.tag.sort() } :
                UcgAnimal.withNewSession { UcgAnimal.list()*.tag.sort() }
    }

    @Unroll
    void 'a #saved saved on the second connection with a value stored on the #holder connection is #outcome'() {
        when:
        Object result = inBoth { work.call(value) }

        then:
        (result != null) == accepted
        stored.call(true) == (accepted ? [value, 'onSecond'].sort() : ['onSecond'])
        stored.call(false) == ['onDefault']

        where:
        saved                 | holder    | work                                                  | stored                         || accepted
        'subclass'            | 'second'  | { String v -> new UcgDog(tag: v).second.save() }       | { boolean s -> tags(s) }       || false
        'subclass'            | 'default' | { String v -> new UcgDog(tag: v).second.save() }       | { boolean s -> tags(s) }       || true
        'cascaded child'      | 'second'  | { String v -> authorWith(v).second.save() }            | { boolean s -> titles(s) }     || false
        'cascaded child'      | 'default' | { String v -> authorWith(v).second.save() }            | { boolean s -> titles(s) }     || true

        value = holder == 'second' ? 'onSecond' : 'onDefault'
        outcome = accepted ? 'saved' : 'refused'
    }

    @Unroll
    void 'a change on the second connection to a value stored on the #holder connection, left to the flush, is #outcome'() {
        when:
        inBoth {
            UcgBook.second.findByName('toRename').name = value
        }

        then:
        names(true) == onSecond
        names(false) == ['onDefault']

        where:
        holder    | value       || onSecond                  | outcome
        'second'  | 'onSecond'  || ['onSecond', 'toRename']  | 'refused'
        'default' | 'onDefault' || ['onDefault', 'onSecond'] | 'saved'
    }

    void 'a duplicate the flush of the second connection finds is refused and the change of the default connection is saved'() {
        given:
        Long id = inBoth { authorWith('child').second.save(flush: true, failOnError: true).id }

        when:
        inBoth {
            UcgBook.list().find { UcgBook book -> book.name == 'onDefault' }.name = 'changed'
            UcgAuthor.second.get(id).titles.first().title = 'onSecond'
        }

        then:
        names(false) == ['changed']
        titles(true) == ['child', 'onSecond']
    }

    void 'a duplicate the flush of the second connection finds leaves the flush mode of the default session as it was'() {
        when:
        List modes = inBoth {
            Object before = UcgBook.withSession { Session session -> session.hibernateFlushMode }
            UcgBook.second.findByName('toRename').name = 'onSecond'
            UcgBook.second.withSession { Session session -> session.flush() }
            [before, UcgBook.withSession { Session session -> session.hibernateFlushMode }]
        }

        then:
        modes[1] == modes[0]
        names(true) == ['onSecond', 'toRename']
    }

    @Unroll
    void 'a cascaded insert on the second connection is validated with #state of the default connection'() {
        when:
        Object saved = work.call()

        then:
        saved != null
        titles(true) == ['fresh', 'onSecond']
        titles(false) == ['onDefault']

        where:
        state                              | work
        'no session'                       | { UcgAuthor.second.withNewTransaction { authorWith('fresh').second.save(flush: true) } }
        'a session and no transaction'     | { UcgBook.withNewSession { UcgAuthor.second.withNewTransaction { authorWith('fresh').second.save(flush: true) } } }
    }

    @Unroll
    void 'after a save on the second connection that #ended, a save through the default connection checks the default connection'() {
        when:
        List results = inBoth {
            first.call()
            [new UcgBook(name: 'onSecond').save(), new UcgBook(name: 'onDefault').save()]
        }

        then:
        results[0] != null
        results[1] == null
        names(false) == ['onDefault', 'onSecond']

        where:
        ended                   | first
        'was accepted'          | { new UcgBook(name: 'free').second.save() }
        'was refused'           | { new UcgBook(name: 'onSecond').second.save() }
        'threw in a validator'  | { UcgBook.hook = { throw new IllegalStateException('thrown by the validator') }; try { new UcgBook(name: 'free').second.save() } catch (IllegalStateException ignored) { } }
    }

    void 'the connection a save is given by name is used explicitly for the default connection too'() {
        when:
        List results = inBoth {
            [UcgBook.DEFAULT.save(new UcgBook(name: 'onSecond')), UcgBook.DEFAULT.save(new UcgBook(name: 'onDefault'))]
        }

        then:
        results[0] != null
        results[1] == null
        names(false) == ['onDefault', 'onSecond']
        names(true) == ['onSecond', 'toRename']
    }

    void 'a save on the second connection that is being validated on one thread does not move a save through the default connection on another thread'() {
        given:
        CountDownLatch inValidator = new CountDownLatch(1)
        CountDownLatch release = new CountDownLatch(1)
        Map<String, Object> results = [:].asSynchronized()

        when: 'the first thread waits inside the validation of a save on the second connection'
        Thread first = Thread.start {
            results.first = inBoth {
                UcgBook.hook = { inValidator.countDown(); release.await(10, TimeUnit.SECONDS) }
                new UcgBook(name: 'onDefault').second.save() != null
            }
        }
        boolean reached = inValidator.await(10, TimeUnit.SECONDS)
        Thread second = Thread.start {
            results.second = inBoth { new UcgBook(name: 'onSecond').save() != null }
        }
        second.join(15000)
        release.countDown()
        first.join(15000)

        then: 'each save was checked on its own connection'
        reached
        results == [first: true, second: true]
        names(false) == ['onDefault', 'onSecond']
        names(true) == ['onDefault', 'onSecond', 'toRename']
    }

    @Unroll
    void 'a managed update on the second connection, #path, runs the override of validate(Map) once'() {
        given:
        UcgOverride.second.withNewTransaction { new UcgOverride(code: 'original').second.save(validate: false, flush: true) }
        UcgOverride.calls.clear()

        when:
        UcgOverride.second.withNewTransaction {
            UcgOverride managed = UcgOverride.second.findByCode('original')
            managed.code = 'refused'
            if (explicitSave) {
                managed.second.save()
            }
        }

        then:
        UcgOverride.calls == ['refused']
        UcgOverride.second.withNewSession { UcgOverride.second.list()*.code } == ['original']

        where:
        path                    | explicitSave
        'alone'                 | false
        'with an explicit save' | true
    }

    @Unroll
    void 'a validator called from beforeInsert during a flush of the second connection checks the default connection, value stored on #holder: #found'() {
        given:
        List<Boolean> seen = []
        UcgEvented.onInsert = {
            UcgBook probe = new UcgBook(name: value)
            Errors errors = new BeanPropertyBindingResult(probe, 'probe')
            datastore.mappingContext.getEntityValidator(datastore.mappingContext.getPersistentEntity(UcgBook.name)).validate(probe, errors)
            seen << errors.hasErrors()
        }

        when:
        inBoth { new UcgEvented(label: 'evented').second.save(flush: true) }

        then:
        seen == [found]

        cleanup:
        UcgEvented.onInsert = null

        where:
        holder    | value       || found
        'second'  | 'onSecond'  || false
        'default' | 'onDefault' || true
    }
}

@Entity
class UcgBook {

    String name
    static Closure hook

    static constraints = {
        name(unique: true, validator: { String value, UcgBook book ->
            Closure once = UcgBook.hook
            if (once != null) {
                UcgBook.hook = null
                once.call()
            }
            true
        })
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UcgAnimal {

    String tag

    static constraints = {
        tag unique: true
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UcgDog extends UcgAnimal {

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UcgAuthor {

    String name
    static hasMany = [titles: UcgTitle]

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UcgTitle {

    String title
    static belongsTo = [author: UcgAuthor]

    static constraints = {
        title unique: true
        author nullable: true
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UcgOverride {

    String code
    static final List<String> calls = Collections.synchronizedList([])

    static constraints = {
        code unique: true
    }

    static mapping = {
        datasource(ConnectionSource.ALL)
    }

    boolean validate(Map args) {
        calls << code
        code != 'refused'
    }
}

@Entity
class UcgEvented {

    String label
    static Closure onInsert

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }

    void beforeInsert() {
        onInsert?.call()
    }
}
