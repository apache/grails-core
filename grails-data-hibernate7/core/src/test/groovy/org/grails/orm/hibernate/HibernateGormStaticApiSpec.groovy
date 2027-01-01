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

package org.grails.orm.hibernate

import java.lang.reflect.Modifier

import grails.gorm.tests.HibernateGormDatastoreSpec
import grails.gorm.annotation.Entity
import grails.gorm.tests.entities.Club
import net.bytebuddy.ByteBuddy
import net.bytebuddy.description.modifier.Visibility
import net.bytebuddy.dynamic.scaffold.MethodGraph
import net.bytebuddy.implementation.FixedValue
import net.bytebuddy.implementation.StubMethod
import org.apache.grails.data.testing.tck.domains.Book
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.query.Query as GormQuery
import org.grails.datastore.mapping.query.event.AbstractQueryEvent
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.orm.hibernate.query.HibernateQuery
import org.grails.orm.hibernate.query.MutationHqlQuery
import org.grails.orm.hibernate.query.SelectHqlQuery
import org.hibernate.Hibernate
import org.hibernate.jpa.AvailableHints
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener

class HibernateGormStaticApiSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(HibernateGormStaticApiEntity, HibernateGormStaticApiMappedPropertyEntity, Book, Club, HibernateGormStaticApiMultiTenantEntity)
    }

    void "Test that HibernateGormStaticApi uses the shared template from the datastore"() {
        given:
        def enhancer = manager.hibernateDatastore.gormEnhancer
        def api = enhancer.getStaticApi(HibernateGormStaticApiEntity, ConnectionSource.DEFAULT)

        expect:
        api.hibernateTemplate.is(manager.hibernateDatastore.getHibernateTemplate())
    }

    void "proxy test"() {
        given:
        def entity = new Club(name: "test").save(flush: true, failOnError: true)
        def entityId = entity.id
        manager.session.clear()

        when:
        def same = Club.proxy(entityId)

        then:
        same != null
        same.id == entityId
        !Hibernate.isInitialized(same)

        and: "the proxy is loaded on first access"
        same.name == 'test'
        Hibernate.isInitialized(same)
    }

    void "Test that get returns the correct instance"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.get(entity.id)

        then:
        instance.id == entity.id
        instance.name == 'test'
    }

    void "Test that read returns a read-only instance"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)
        def entityId = entity.id
        session.clear()

        when:
        def instance = HibernateGormStaticApiEntity.read(entityId.toString())

        then:
        manager.hibernateSession.isReadOnly(instance)
        !manager.hibernateSession.defaultReadOnly
        HibernateGormStaticApiEntity.get(entityId).is(instance)

        when:
        instance.name = "modified"
        session.flush()

        and: "the instance is reloaded from the database"
        session.clear()
        def reloadedInstance = HibernateGormStaticApiEntity.get(entityId)

        then:
        reloadedInstance.name == "test"
        !manager.hibernateSession.isReadOnly(reloadedInstance)
    }

    void 'read unwraps an existing proxy and ignores an unconvertible id'() {
        given:
        def id = new Club(name: 'Arsenal').save(flush: true, failOnError: true).id
        session.clear()
        def proxy = Club.load(id)

        when:
        def club = Club.read(id)

        then:
        Hibernate.isInitialized(proxy)
        club.is(Hibernate.unproxy(proxy))
        club.name == 'Arsenal'
        Club.read('invalid') == null
    }

    void "Test that load returns"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)
        session.clear()

        when:
        def instance = HibernateGormStaticApiEntity.load(entity.id)

        then:
        instance.id == entity.id
        instance.name == 'test'

    }

    void "Test that getAll returns all instances"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.getAll()

        then:
        instances.size() == 2
        instances.find { it.name == 'test1' }
        instances.find { it.name == 'test2' }
    }

    void "Test that getAll with a list of ids returns correct instances"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(failOnError: true)
        def e3 = new HibernateGormStaticApiEntity(name: "test3").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.getAll([e1.id, e3.id])

        then:
        instances.size() == 2
        instances.find { it.id == e1.id }
        instances.find { it.id == e3.id }
    }

    void "Test that count returns the correct number of instances"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def count = HibernateGormStaticApiEntity.count()

        then:
        count == 2
    }

    void "Test that exists returns true for an existing instance"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)

        when:
        def exists = HibernateGormStaticApiEntity.exists(entity.id)

        then:
        exists
    }

    void "Test that exists returns false for a non-existent instance"() {
        when:
        def exists = HibernateGormStaticApiEntity.exists(-1L)

        then:
        !exists
    }

    void "Test findWhere returns a single instance"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.findWhere(name: 'test1')

        then:
        instance.name == 'test1'
    }

    void "Test findAllWhere returns multiple instances"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.findAllWhere(name: 'test')

        then:
        instances.size() == 2
    }

    void "Test findWhere matches null values"() {
        given:
        new HibernateGormStaticApiEntity(name: "null-test", nullableName: null).save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "other", nullableName: "present").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.findWhere(nullableName: null)

        then:
        instance.name == 'null-test'
    }

    void "Test findAllWhere matches null values"() {
        given:
        new HibernateGormStaticApiEntity(name: "null-test-1", nullableName: null).save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "null-test-2", nullableName: null).save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "other", nullableName: "present").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.findAllWhere(nullableName: null)

        then:
        instances.size() == 2
        instances*.name.containsAll(['null-test-1', 'null-test-2'])
    }

    void "Test findWhere rejects unsafe property names"() {
        when:
        HibernateGormStaticApiEntity.findWhere(['name) or 1=1 or (name': 'test'])

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('not a valid property')
    }

    void "Test findAllWhere rejects unsafe null-valued property names"() {
        when:
        HibernateGormStaticApiEntity.findAllWhere(['nullableName) is null or 1=1 or (nullableName': null])

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('not a valid property')
    }

    void "Test findWhere rejects mapped column names"() {
        when:
        HibernateGormStaticApiMappedPropertyEntity.findWhere(name_col: 'test')

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('not a valid property')
    }

    void "Test #method #sort applies JPA hints from args"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "hint-test").save(flush: true, failOnError: true)
        def entityId = entity.id
        session.clear()

        when:
        def instance = query.call()
        instance.name = "modified"
        session.flush()

        and: "the instance is reloaded from the database"
        session.clear()
        def reloadedInstance = HibernateGormStaticApiEntity.get(entityId)

        then:
        reloadedInstance.name == "hint-test"

        where:
        method         | sort                               | query
        'findWhere'    | 'without a sort'                   | { HibernateGormStaticApiEntity.findWhere([name: 'hint-test'], [(AvailableHints.HINT_READ_ONLY): true]) }
        'findWhere'    | 'with a sort'                      | { HibernateGormStaticApiEntity.findWhere([name: 'hint-test'], [(AvailableHints.HINT_READ_ONLY): true, sort: 'name']) }
        'findWhere'    | 'with a sort, over readOnly false' | { HibernateGormStaticApiEntity.findWhere([name: 'hint-test'], [readOnly: false, (AvailableHints.HINT_READ_ONLY): true, sort: 'name']) }
        'findAllWhere' | 'with a sort'                      | { HibernateGormStaticApiEntity.findAllWhere([name: 'hint-test'], [(AvailableHints.HINT_READ_ONLY): true, sort: 'name']).first() }
    }

    void "Test findAll with HQL using named params"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.findAll("from HibernateGormStaticApiEntity where name like :pattern", [pattern: 'test%'])

        then:
        instances.size() == 2
    }

    void "Test findAll with plain String"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        String hql = "from HibernateGormStaticApiEntity where name = ?1"
        def results = HibernateGormStaticApiEntity.findAll(hql, ['test1'])

        then:
        results.size() == 1
        results[0].name == 'test1'
    }

    void "Test find with plain String"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        String hql = "from HibernateGormStaticApiEntity where name = :name"
        def result = HibernateGormStaticApiEntity.find(hql, [name: 'test2'])

        then:
        result.name == 'test2'
    }

    void "Test executeQuery with plain String"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when: "a plain String HQL query is executed (no params map required, as on Hibernate 5)"
        String hql = "select name from HibernateGormStaticApiEntity"
        def names = HibernateGormStaticApiEntity.executeQuery(hql)

        then: "the query runs and returns the projected values"
        names.size() == 2
        names.containsAll(['test1', 'test2'])
    }

    void "Test executeUpdate with plain String"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)

        when: "a plain String HQL update is executed"
        String hql = "update HibernateGormStaticApiEntity set name = 'updated'"
        int updated = HibernateGormStaticApiEntity.executeUpdate(hql)

        then: "the update runs and reports the affected row count"
        updated == 1
        HibernateGormStaticApiEntity.findByName('updated') != null
    }

    void "Test executeQuery with a GString binds interpolated values as parameters (injection-safe)"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when: "a GString carrying a SQL-injection-style value is interpolated into the query"
        String malicious = "missing' or '1'='1"
        def results = HibernateGormStaticApiEntity.executeQuery("from HibernateGormStaticApiEntity where name = ${malicious}")

        then: "the value is bound as a parameter rather than interpolated, so the injection matches no rows"
        results.isEmpty()
    }

    void "Test findAll and executeQuery with a subquery and no select clause"() {
        given:
        new HibernateGormStaticApiEntity(name: "Arsenal").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new Club(name: "Arsenal").save(flush: true, failOnError: true)

        when: "the select of the subquery is the only one in the query"
        String hql = "from HibernateGormStaticApiEntity where name in (select name from Club where name like :pattern)"
        def found = HibernateGormStaticApiEntity.findAll(hql, [pattern: 'A%'])
        def executed = HibernateGormStaticApiEntity.executeQuery(hql, [pattern: 'A%'])

        then: "the query is run as written and returns the entities"
        found*.name == ['Arsenal']
        executed*.name == ['Arsenal']
        executed.every { it instanceof HibernateGormStaticApiEntity }
    }

    void "Test executeUpdate with a subquery"() {
        given:
        new HibernateGormStaticApiEntity(name: "Arsenal").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new Club(name: "Arsenal").save(flush: true, failOnError: true)

        when:
        int updated = HibernateGormStaticApiEntity.executeUpdate(
                "update HibernateGormStaticApiEntity set nullableName = 'club' where name in (select name from Club)")
        int deleted = HibernateGormStaticApiEntity.executeUpdate(
                "delete from HibernateGormStaticApiEntity where name not in (select name from Club)")
        session.clear()

        then:
        updated == 1
        deleted == 1
        HibernateGormStaticApiEntity.list()*.nullableName == ['club']
    }

    void "Test executeUpdate with insert select"() {
        given:
        new HibernateGormStaticApiEntity(name: "Arsenal").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "Chelsea").save(flush: true, failOnError: true)

        when:
        int inserted = HibernateGormStaticApiEntity.executeUpdate("insert into Club (name) select name from HibernateGormStaticApiEntity")

        then:
        inserted == 2
        Club.list()*.name.sort() == ['Arsenal', 'Chelsea']
    }

    void "Test executeQuery with a subquery in the select clause"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new Club(name: "Arsenal").save(failOnError: true)
        new Club(name: "Chelsea").save(flush: true, failOnError: true)

        when:
        def rows = HibernateGormStaticApiEntity.executeQuery(
                "select name, (select count(*) from Club) from HibernateGormStaticApiEntity")

        then:
        rows.collect { it as List } == [['test', 2L]]
    }

    void "Test executeQuery with a comment before the select clause"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)

        expect:
        HibernateGormStaticApiEntity.executeQuery("/* the entity's (name) */ select name from HibernateGormStaticApiEntity") == ['test']
    }




    void "Test count"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "other").save(flush: true, failOnError: true)

        when:
        def count = HibernateGormStaticApiEntity.count()

        then:
        count == 3
    }


    void "TestwithSession"() {
        when:
        HibernateGormStaticApiEntity.withSession { s ->
            // In Hibernate 6, getIdentifier on a transient (not associated) instance throws TransientObjectException
            s.getIdentifier(new HibernateGormStaticApiEntity(name: "test"))
        }

        then:
        thrown(IllegalArgumentException)
    }

    void "Test withNewSession"() {
        given:
        new HibernateGormStaticApiEntity(name: "outer").save(flush: true, failOnError: true)

        when:
        session.clear()
        new HibernateGormStaticApiEntity(name: "inner").save(flush: true, failOnError: true)
        session.clear()

        def count = HibernateGormStaticApiEntity.count()

        then:
        count == 2
    }

    void "Test executeUpdate"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)
        def entityId = entity.id

        when:
        def updatedCount = HibernateGormStaticApiEntity.executeUpdate("update HibernateGormStaticApiEntity set name = :newName where name = :oldName", [newName: 'updated', oldName: 'test'])
        session.clear()
        def instance = HibernateGormStaticApiEntity.get(entityId)

        then:
        updatedCount == 1
        instance.name == 'updated'

        cleanup:
        HibernateGormStaticApiEntity.findAll().each { it.delete(flush: true) }
    }

    void "Test lock"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)
        session.clear()


        when:
        def newEntity = HibernateGormStaticApiEntity.lock(entity.id)


        then:
        entity.id == newEntity.id
    }

    void "Test that save does not flush immediately"() {
        when:
        def entity = new HibernateGormStaticApiEntity(name: "test")
        entity.save(failOnError: true)
        def found = HibernateGormStaticApiEntity.findWhere(name: 'test')

        then:
        "The instance is found in the session even without a flush"
        found != null
    }

    void "Test find with example returns matching instance"() {
        given:
        new HibernateGormStaticApiEntity(name: "alpha").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "beta").save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        def result = HibernateGormStaticApiEntity.find(new HibernateGormStaticApiEntity(name: "beta"))

        then:
        result != null
        result.name == "beta"
    }

    void "Test find with example returns null when no match"() {
        given:
        new HibernateGormStaticApiEntity(name: "alpha").save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        def result = HibernateGormStaticApiEntity.find(new HibernateGormStaticApiEntity(name: "nonexistent"))

        then:
        result == null
    }

    void "Test first method"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.first()

        then:
        instance.name == 'test1'
    }

    void "Test last method"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.last()

        then:
        instance.name == 'test2'
    }

    void "Test find with named parameters"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.find("from HibernateGormStaticApiEntity where name = :name", [name: 'test2'])

        then:
        instance.name == 'test2'
    }

    void "Test find with positional parameters"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instance = HibernateGormStaticApiEntity.find("from HibernateGormStaticApiEntity where name = ?1", ['test2'])

        then:
        instance.name == 'test2'
    }



    void "Test executeQuery with positional params"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def entities = HibernateGormStaticApiEntity.executeQuery("from HibernateGormStaticApiEntity h where h.name like ?1", ['test%'])

        then:
        entities.size() == 2
        entities.collect{ it.name}.containsAll(['test1', 'test2'])
    }

    void "Test executeQuery with named params"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def names = HibernateGormStaticApiEntity.executeQuery("select h.name from HibernateGormStaticApiEntity h where h.name like :name", [name: 'test%'],[:])

        then:
        names.size() == 2
        names.contains('test1')
        names.contains('test2')
    }

    void "Test executeQuery with parameters that are named by GStrings"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)
        String suffix = 'Name'
        Map params = [("the${suffix}"): 'test1', other: 'none']

        when:
        def names = HibernateGormStaticApiEntity.executeQuery("select h.name from HibernateGormStaticApiEntity h where h.name = :theName or h.name = :other", params, [:])

        then:
        names == ['test1']
        params.size() == 2
    }

    void "Test executeQuery applies a hint next to the other arguments"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()

        when:
        List<HibernateGormStaticApiEntity> entities = HibernateGormStaticApiEntity.executeQuery(
                "from HibernateGormStaticApiEntity h order by h.name", [:], [max: 1, (AvailableHints.HINT_READ_ONLY): true])

        then:
        entities*.name == ['test1']
        sessionFactory.currentSession.isReadOnly(entities[0])
    }

    void "Test #description publishes one event before and one after the query, both with the query that runs"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(flush: true, failOnError: true)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        call.call()

        then:
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(events[1].query)
        queryType.isInstance(events[0].query)
        events[0].query.entity.javaClass == HibernateGormStaticApiEntity
        ((PostQueryEvent) events[1]).results == results

        cleanup:
        listening = false

        where:
        description     | queryType        | results   | call
        'executeQuery'  | SelectHqlQuery   | ['test1'] | { HibernateGormStaticApiEntity.executeQuery('select h.name from HibernateGormStaticApiEntity h') }
        'count'         | SelectHqlQuery   | [1L]      | { HibernateGormStaticApiEntity.count() }
        'list'          | SelectHqlQuery   | []        | { HibernateGormStaticApiEntity.list(offset: 1) }
        'executeUpdate' | MutationHqlQuery | [1]       | { HibernateGormStaticApiEntity.executeUpdate("update HibernateGormStaticApiEntity set name = 'test2'") }
    }

    void "Test read(id) publishes one PreQueryEvent and one PostQueryEvent with the same query"() {
        given:
        def saved = new HibernateGormStaticApiEntity(name: 'read-events').save(flush: true, failOnError: true)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        def loaded = HibernateGormStaticApiEntity.read(saved.id)

        then:
        loaded.is(saved)
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(events[1].query)
        events[0].query instanceof HibernateQuery
        events[0].query.entity.javaClass == HibernateGormStaticApiEntity
        ((PostQueryEvent) events[1]).results == [saved]

        cleanup:
        listening = false
    }

    void "read(id) succeeds without an applicationEventPublisher"() {
        given:
        Serializable id = new Club(name: 'NoPublisher').save(flush: true, failOnError: true).id
        session.clear()
        HibernateDatastore datastoreWithoutPublisher = new HibernateDatastore(
                manager.hibernateDatastore.mappingContext,
                sessionFactory,
                manager.hibernateDatastore.connectionSources.baseConfiguration
        ) {
            @Override
            ConnectionSources getConnectionSources() {
                manager.hibernateDatastore.connectionSources
            }
        }
        HibernateGormStaticApi<Club> api = new HibernateGormStaticApi<>(
                Club,
                datastoreWithoutPublisher,
                [],
                Thread.currentThread().contextClassLoader,
                null
        )

        expect:
        datastoreWithoutPublisher.applicationEventPublisher == null

        when:
        Club loaded = api.read(id)

        then:
        loaded != null
        loaded.id == id
        loaded.name == 'NoPublisher'
        manager.hibernateSession.isReadOnly(loaded)
    }

    void "a session property that a listener sets for one read(id) is not visible to the next"() {
        given:
        Serializable id = Book.withNewTransaction {
            new Book(title: 'Emma', author: 'Jane Austen').save(flush: true, failOnError: true).id
        }
        List<AbstractQueryEvent> events = []
        List<Object> seenBefore = []
        List<Object> seenAfter = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                events << event
                if (event instanceof PreQueryEvent) {
                    seenBefore << event.query.session.getSessionProperty('read')
                    event.query.session.setSessionProperty('read', "read ${seenBefore.size()}".toString())
                }
                else {
                    seenAfter << event.query.session.getSessionProperty('read')
                }
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        List<String> titles = (1..2).collect { Book.withNewSession { Book.read(id).title } }

        then:
        titles == ['Emma', 'Emma']
        events*.class == [PreQueryEvent, PostQueryEvent, PreQueryEvent, PostQueryEvent]

        and: 'the two events of one read carry the same query'
        events[0].query.is(events[1].query)
        events[2].query.is(events[3].query)
        !events[0].query.is(events[2].query)

        and: 'the property reaches the second event of its own read only'
        seenBefore == [null, null]
        seenAfter == ['read 1', 'read 2']

        cleanup:
        listening = false
    }

    void "a listener that sets #pagination pages through the rows of a list but not through a count"() {
        given:
        List<Book> books = ['Emma', 'Persuasion', 'Sanditon', 'Lady Susan'].collect {
            new Book(title: it, author: 'Jane Austen').save(failOnError: true)
        }
        manager.session.flush()
        List<PostQueryEvent> completed = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                if (event instanceof PreQueryEvent) {
                    paginate.call(event.query)
                }
                else {
                    completed << event
                }
            }
        } as ApplicationListener<ApplicationEvent>)

        expect: 'the counts are those of all rows'
        Book.count() == 4
        Book.exists(books[0].id)
        !Book.exists(-1L)

        and: 'the queries of the counts report that they are not paged'
        completed*.results == [[4L], [1L], [0L]]
        completed*.query*.max == [-1, -1, -1]
        completed*.query*.offset == [0, 0, 0]

        and: 'the row queries are paged'
        Book.list(sort: 'title')*.title == titles
        Book.findAll('from Book b order by b.title')*.title == titles
        Book.executeQuery('select b.title from Book b order by b.title') == titles

        cleanup:
        listening = false

        where:
        pagination             | titles                                   | paginate
        'offset(1)'            | ['Lady Susan', 'Persuasion', 'Sanditon'] | { it.offset(1) }
        'max(0)'               | []                                       | { it.max(0) }
        'max(2) and offset(1)' | ['Lady Susan', 'Persuasion']             | { it.max(2).offset(1) }
    }

    void "a page of list publishes only the first event for its rows and both events for its total when a listener sets #pagination"() {
        given:
        ['Emma', 'Persuasion', 'Sanditon', 'Lady Susan'].each {
            new Book(title: it, author: 'Jane Austen').save(failOnError: true)
        }
        manager.session.flush()
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                events << event
                if (event instanceof PreQueryEvent) {
                    paginate.call(event.query)
                }
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        def page = Book.list(sort: 'title', max: 2)

        then: 'explicit max wins while listener offset still applies to the rows'
        page*.title == expectedTitles
        page.max == 2
        page.offset == expectedOffset
        events*.class == [PreQueryEvent]

        when:
        int total = page.totalCount

        then: 'the listener pagination does not apply to the total'
        total == 4
        events*.class == [PreQueryEvent, PreQueryEvent, PostQueryEvent]
        events.every { it.query.is(events[0].query) }
        ((PostQueryEvent) events[2]).results == [4L]

        when: 'the total is read again'
        total = page.totalCount

        then: 'it is not counted again'
        total == 4
        events.size() == 3

        cleanup:
        listening = false

        where:
        pagination  | paginate         | expectedTitles               | expectedOffset
        'offset(1)' | { it.offset(1) } | ['Lady Susan', 'Persuasion'] | 1
        'max(0)'    | { it.max(0) }    | ['Emma', 'Lady Susan']       | 0
    }

    void "executeQuery applies a PreQueryEvent listener's limit unless the caller supplies max"() {
        given:
        new Book(title: 'Emma', author: 'Jane Austen').save(failOnError: true)
        new Book(title: 'Persuasion', author: 'Jane Austen').save(flush: true, failOnError: true)
        String hql = 'from Book b order by b.title'
        boolean listening = true

        expect:
        Book.executeQuery(hql)*.title == ['Emma', 'Persuasion']

        when:
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof PreQueryEvent && event.query.entity.javaClass == Book) {
                event.query.max(1)
            }
        } as ApplicationListener<ApplicationEvent>)

        then:
        Book.executeQuery(hql)*.title == ['Emma']
        Book.executeQuery(hql, [:], [offset: 1])*.title == ['Persuasion']
        Book.executeQuery(hql, [:], [max: 2])*.title == ['Emma', 'Persuasion']

        cleanup:
        listening = false
    }

    void "list reports the pagination it applies when a listener sets max and offset"() {
        given:
        (1..6).each { new Book(title: "Book $it", author: 'Author').save(failOnError: true) }
        manager.session.flush()
        boolean listening = true
        PostQueryEvent completed
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                if (event instanceof PreQueryEvent) {
                    event.query.max(1)
                    event.query.offset(3)
                }
                else if (event instanceof PostQueryEvent) {
                    completed = event
                }
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        def page = Book.list(max: 5, offset: 0)

        then:
        page.size() == 5
        page.max == 5
        page.offset == 0

        when: 'without explicit max, list returns a plain list and the event carries the pagination'
        def limited = Book.list()

        then:
        limited.size() == 1
        completed.query.max == 1
        completed.query.offset == 3
        Book.list(sort: 'title')*.title == ['Book 4']

        cleanup:
        listening = false
    }

    void "Test findAll with positional parameters"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "other").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.findAll("from HibernateGormStaticApiEntity where name = ?1", ['test'])

        then:
        instances.size() == 2
    }

    void "Test findAll with example returns matching instances"() {
        given:
        new HibernateGormStaticApiEntity(name: "match").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "match").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "other").save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        def results = HibernateGormStaticApiEntity.findAll(new HibernateGormStaticApiEntity(name: "match"))

        then:
        results.size() == 2
        results.every { it.name == "match" }
    }

    void "Test findAll with empty example returns empty list"() {
        given:
        new HibernateGormStaticApiEntity(name: "a").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "b").save(flush: true, failOnError: true)
        manager.session.clear()

        when: "no non-null properties to constrain on"
        def results = HibernateGormStaticApiEntity.findAll(new HibernateGormStaticApiEntity())

        then: "findAllWhere with empty map returns null (by design guard)"
        results == null
    }

    void "Test getAll with long varargs"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(failOnError: true)
        def e3 = new HibernateGormStaticApiEntity(name: "test3").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.getAll(e1.id, e3.id)

        then:
        instances.size() == 2
        instances.find { it.id == e1.id }
        instances.find { it.id == e3.id }
    }

    void "Test getAll with empty list returns empty list"() {
        when:
        def instances = HibernateGormStaticApiEntity.getAll([])

        then:
        instances == []
    }

    void "Test getAll preserves input id order"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "first").save(failOnError: true)
        def e2 = new HibernateGormStaticApiEntity(name: "second").save(failOnError: true)
        def e3 = new HibernateGormStaticApiEntity(name: "third").save(flush: true, failOnError: true)

        when: "ids are requested in reverse order"
        def instances = HibernateGormStaticApiEntity.getAll([e3.id, e1.id, e2.id])

        then: "results are in the same order as the requested ids"
        instances.size() == 3
        instances[0].id == e3.id
        instances[1].id == e1.id
        instances[2].id == e2.id
    }

    void "Test getAll preserves input order for convertible ids"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "first").save(failOnError: true)
        def e2 = new HibernateGormStaticApiEntity(name: "second").save(failOnError: true)
        def e3 = new HibernateGormStaticApiEntity(name: "third").save(flush: true, failOnError: true)

        when: "ids are supplied as strings in reverse order"
        def instances = HibernateGormStaticApiEntity.getAll([e3.id.toString(), e1.id.toString(), e2.id.toString()])

        then: "results are ordered by the converted requested ids"
        instances.size() == 3
        instances[0].id == e3.id
        instances[1].id == e1.id
        instances[2].id == e2.id
    }

    void "Test getAll returns null in position for non-existent ids"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "exists").save(flush: true, failOnError: true)
        def missingId = e1.id + 9999L

        when:
        def instances = HibernateGormStaticApiEntity.getAll([e1.id, missingId])

        then:
        instances.size() == 2
        instances[0].id == e1.id
        instances[1] == null
    }

    void "Test getAll with duplicate ids returns entry at each position"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "dup").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.getAll([e1.id, e1.id])

        then:
        instances.size() == 2
        instances[0].id == e1.id
        instances[1].id == e1.id
    }

    void "Test list method"() {
        given:
        new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.list(sort: "name", order: "desc")

        then:
        instances.size() == 2
        instances[0].name == 'test2'
        instances[1].name == 'test1'
    }

    void "Test createCriteria"() {
        when:
        def criteria = HibernateGormStaticApiEntity.createCriteria()

        then:
        criteria != null
    }

    void "Test executeUpdate with named params"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)
        def entityId = entity.id

        when:
        def updatedCount = HibernateGormStaticApiEntity.executeUpdate("update HibernateGormStaticApiEntity set name = :newName where name = :oldName", [newName: 'updated', oldName: 'test'])
        session.clear()
        def instance = HibernateGormStaticApiEntity.get(entityId)

        then:
        updatedCount == 1
        instance.name == 'updated'

        cleanup:
        HibernateGormStaticApiEntity.withNewTransaction {
            HibernateGormStaticApiEntity.findAll().each { it.delete(flush: true) }
        }
    }

    void "Test executeUpdate with positional params"() {
        given:
        def entity = new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)
        def entityId = entity.id

        when:
        def updatedCount = HibernateGormStaticApiEntity.executeUpdate("update HibernateGormStaticApiEntity set name = ?1 where name = ?2", ['updated', 'test'])
        session.clear()
        def instance = HibernateGormStaticApiEntity.get(entityId)

        then:
        updatedCount == 1
        instance.name == 'updated'

        cleanup:
        HibernateGormStaticApiEntity.withNewTransaction {
            HibernateGormStaticApiEntity.findAll().each { it.delete(flush: true) }
        }
    }


    void "test simple sql query"() {

        given:
        setupTestData()

        when:"A static native SQL query with no user input"
        List<Club> results = Club.findAllWithSql("select * from club c order by c.name")

        then:"The results are correct"
        results.size() == 3
        results[0] instanceof Club
        Club club = results[0] as Club
        club.name == 'Arsenal'
    }

    void "test sql query with gstring parameters"() {
        given:
        setupTestData()

        when:"Some test data is saved"
        String p = "%l%"
        List<Club> results = Club.findAllWithSql("select * from club c where c.name like $p order by c.name")

        then:"The results are correct"
        results.size() == 2
    }

    void "test escape HQL in findAll with gstring"() {
        given:
        setupTestData()

        when:"A query is used that embeds a GString with a value that should be encoded for the query to succeed"
        String p = "%l%"
        List<Club> results = Club.findAll("from Club c where c.name like $p order by c.name")

        then:"Exception is thrown"
        results.size() == 2

        when:"A query that passes arguments is used"
        results = Club.findAll("from Club c where c.name like $p and c.name like :test order by c.name", [test:'%e%'])

        then:"The results are correct"
        results.size() == 2
        results[0] instanceof Club
        results.first().name == 'Arsenal'

    }

    void "test escape HQL in executeQuery with gstring"() {
        given:
        setupTestData()

        when:"A query is used that embeds a GString with a value that should be encoded for the query to succeed"
        String p = "%l%"
        List<Club> results = Club.executeQuery("from Club c where c.name like $p order by c.name")

        then:"The results are correct"
        results.size() == 2


        when:"A query that passes arguments is used"
        results = Club.executeQuery("from Club c where c.name like $p and c.name like :test order by c.name", [test:'%e%'],[:])

        then:"The results are correct"
        results.size() == 2
    }

    void "test escape HQL in find with gstring"() {
        given:
        setupTestData()

        when:"A query is used that embeds a GString with a value that should be encoded for the query to succeed"
        String p = "%chester%"
        Club c = Club.find("from Club c where c.name like $p order by c.name")

        then:"The results are correct"
        c != null
        c.name == "Manchester United"

        when:"A query that passes arguments is used"
        c = Club.find("from Club c where c.name like $p and c.name like :test order by c.name", [test:'%e%'])

        then:"The results are correct"
        c != null
        c.name == 'Manchester United'
    }

    // -------------------------------------------------------------------------
    // null-id guard branches
    // -------------------------------------------------------------------------

    void "get returns null for null id"() {
        expect:
        Club.get(null) == null
    }

    void "read returns null for null id"() {
        expect:
        Club.read(null) == null
    }

    void "load returns null for non-convertible id"() {
        expect: "String that can't be converted to Long makes convertIdentifier return null"
        Club.load("not-a-long") == null
    }

    void "proxy returns null for null id"() {
        expect:
        Club.proxy(null) == null
    }

    void "exists returns false for non-convertible id"() {
        expect:
        !Club.exists("not-a-long")
    }

    // -------------------------------------------------------------------------
    // first / last on empty table
    // -------------------------------------------------------------------------

    void "first returns null when table is empty"() {
        expect:
        Club.first() == null
    }

    void "last returns null when table is empty"() {
        expect:
        Club.last() == null
    }

    // -------------------------------------------------------------------------
    // findWhere / findAllWhere with empty map
    // -------------------------------------------------------------------------

    void "findWhere with empty queryMap returns null"() {
        expect:
        Club.findWhere([:]) == null
        Club.findWhere(null) == null
    }

    void "findAllWhere with empty queryMap returns null"() {
        expect:
        Club.findAllWhere([:]) == null
        Club.findAllWhere(null) == null
    }

    void "Test proxy returns null when id is null"() {
        expect:
        HibernateGormStaticApiEntity.proxy(null) == null
    }

    void "Test load returns null when id is null"() {
        expect:
        HibernateGormStaticApiEntity.load(null) == null
    }

    void "Test findWhere returns null when queryMap is null"() {
        expect:
        HibernateGormStaticApiEntity.findWhere(null) == null
    }

    void "Test findAllWhere returns null when queryMap is null"() {
        expect:
        HibernateGormStaticApiEntity.findAllWhere(null) == null
    }

    void "Test getAll with Iterable"() {
        given:
        def e1 = new HibernateGormStaticApiEntity(name: "test1").save(failOnError: true)
        def e2 = new HibernateGormStaticApiEntity(name: "test2").save(flush: true, failOnError: true)

        when:
        Iterable<Serializable> iterableIds = [e1.id, e2.id] as Set
        def instances = HibernateGormStaticApiEntity.getAll(iterableIds)

        then:
        instances.size() == 2
    }

    void "Test findAllWhere with queryMap and args"() {
        given:
        new HibernateGormStaticApiEntity(name: "test").save(failOnError: true)
        new HibernateGormStaticApiEntity(name: "test").save(flush: true, failOnError: true)

        when:
        def instances = HibernateGormStaticApiEntity.findAllWhere([name: 'test'], [max: 1])

        then:
        instances.size() == 1
    }

    // -------------------------------------------------------------------------
    // list with max — returns HibernatePagedResultList
    // -------------------------------------------------------------------------

    void "list with max parameter returns a HibernatePagedResultList"() {
        given:
        setupTestData()

        when:
        def result = Club.list(max: 2)

        then:
        result instanceof org.grails.orm.hibernate.query.HibernatePagedResultList
        result.size() <= 2
    }

    // -------------------------------------------------------------------------
    // convertIdentifier — convert throws (non-parseable String → Long)
    // -------------------------------------------------------------------------

    void "get with non-parseable String id returns null via convertIdentifier"() {
        expect: "conversion from 'notALong' to Long throws internally, returns null"
        Club.get("notALong") == null
    }

    // -------------------------------------------------------------------------
    // getQualifier — field set explicitly
    // -------------------------------------------------------------------------

    void "getQualifier returns the explicit qualifier when set in constructor"() {
        when:
        def api = new HibernateGormStaticApi<Club>(
                Club,
                manager.hibernateDatastore,
                [],
                Thread.currentThread().contextClassLoader,
                null,
                "secondary"
        )

        then:
        api.getQualifier() == "secondary"
    }

    void "subclass overriding legacy firePreQueryEvent() and firePostQueryEvent(Object) without @Override receives callbacks for count, read, exists, list, executeQuery and executeUpdate"() {
        given:
        ObservingBookApi api = new ObservingBookApi(manager.hibernateDatastore)
        List<AbstractQueryEvent> published = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                published << event
            }
        } as ApplicationListener<ApplicationEvent>)

        when: 'count runs on an empty table'
        Long emptyCount = api.count()

        then:
        emptyCount == 0L
        api.calls == ['before', 0L]
        published.isEmpty()

        when: 'a book exists and read, exists, list, executeQuery, and executeUpdate run'
        Book saved = new Book(title: 'Persuasion', author: 'Jane Austen').save(flush: true, failOnError: true)
        api.calls.clear()
        Book loaded = api.read(saved.id)
        boolean present = api.exists(saved.id)
        List<Book> listed = api.list()
        List<String> titles = api.executeQuery('select b.title from Book b')
        Integer updated = api.executeUpdate("update Book set title = 'Emma'")

        then:
        loaded.id == saved.id
        present
        listed*.id == [saved.id]
        titles == ['Persuasion']
        updated == 1
        api.calls == [
                'before', loaded,
                'before', 1L,
                'before', listed,
                'before', ['Persuasion'],
                'before', 1
        ]
        published.isEmpty()

        when: 'paged list runs'
        api.calls.clear()
        def paged = api.list(max: 1)

        then:
        paged.size() == 1
        api.calls == ['before']

        cleanup:
        listening = false
    }

    void "subclass overriding legacy hooks and calling super publishes each event once with the executing query"() {
        given:
        Book saved = new Book(title: 'Emma', author: 'Jane Austen').save(flush: true, failOnError: true)
        DelegatingLegacyBookApi api = new DelegatingLegacyBookApi(manager.hibernateDatastore)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        Long total = api.count()

        then:
        total == 1L
        api.calls == ['before', 1L]
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(events[1].query)
        events[0].query instanceof SelectHqlQuery
        ((PostQueryEvent) events[1]).results == [1L]

        when:
        events.clear()
        api.calls.clear()
        Book loaded = api.read(saved.id)

        then:
        loaded.id == saved.id
        api.calls == ['before', loaded]
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(events[1].query)
        events[0].query instanceof HibernateQuery
        ((PostQueryEvent) events[1]).results == [loaded]

        cleanup:
        listening = false
    }

    void "subclass overriding only one legacy hook still dispatches the non-overridden hook normally"() {
        given:
        new Book(title: 'Sanditon', author: 'Jane Austen').save(flush: true, failOnError: true)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)

        when: 'only firePreQueryEvent() is overridden without calling super'
        PreOnlyLegacyBookApi preOnlyApi = new PreOnlyLegacyBookApi(manager.hibernateDatastore)
        Long preCount = preOnlyApi.count()

        then:
        preCount == 1L
        preOnlyApi.calls == ['before']
        events*.class == [PostQueryEvent]
        events[0].query instanceof SelectHqlQuery
        ((PostQueryEvent) events[0]).results == [1L]

        when: 'only firePostQueryEvent(Object) is overridden without calling super'
        events.clear()
        PostOnlyLegacyBookApi postOnlyApi = new PostOnlyLegacyBookApi(manager.hibernateDatastore)
        Long postCount = postOnlyApi.count()

        then:
        postCount == 1L
        postOnlyApi.calls == [1L]
        events*.class == [PreQueryEvent]
        events[0].query instanceof SelectHqlQuery

        cleanup:
        listening = false
    }

    void "subclass overriding the Query-taking hooks receives the executing query and does not invoke legacy hooks"() {
        given:
        Book saved = new Book(title: 'Sense', author: 'Jane Austen').save(flush: true, failOnError: true)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)

        when: 'only the new hooks are overridden'
        QueryHookBookApi newApi = new QueryHookBookApi(manager.hibernateDatastore)
        Long total = newApi.count()

        then:
        total == 1L
        newApi.preQueries.size() == 1
        newApi.postQueries.size() == 1
        newApi.preQueries[0].is(newApi.postQueries[0])
        newApi.preQueries[0] instanceof SelectHqlQuery
        newApi.postResults == [1L]
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(newApi.preQueries[0])
        events[1].query.is(newApi.postQueries[0])

        when: 'both new and legacy hooks are overridden and the new hooks delegate to super'
        events.clear()
        DualHookBookApi dualApi = new DualHookBookApi(manager.hibernateDatastore)
        Book loaded = dualApi.read(saved.id)

        then:
        loaded.id == saved.id
        dualApi.calls == ['new-pre', 'new-post']
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(events[1].query)
        events[0].query instanceof HibernateQuery

        when: 'a subclass mixes new pre hook with legacy post hook'
        events.clear()
        MixedHookBookApi mixedApi = new MixedHookBookApi(manager.hibernateDatastore)
        Long mixedCount = mixedApi.count()

        then:
        mixedCount == 1L
        mixedApi.calls == ['new-pre', 'legacy-post:1']
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query.is(events[1].query)
        events[0].query instanceof SelectHqlQuery

        cleanup:
        listening = false
    }

    void "grandchild subclass inherits legacy hook dispatch from parent subclass"() {
        given:
        GrandchildObservingBookApi api = new GrandchildObservingBookApi(manager.hibernateDatastore)

        when:
        Long total = api.count()

        then:
        total == 0L
        api.calls == ['before', 0L]
    }

    void "subclass hooks still fire for read(id) and count() when applicationEventPublisher is null"() {
        given:
        Serializable id = new Book(title: 'Northanger', author: 'Jane Austen').save(flush: true, failOnError: true).id
        session.clear()
        HibernateDatastore datastoreWithoutPublisher = new HibernateDatastore(
                manager.hibernateDatastore.mappingContext,
                sessionFactory,
                manager.hibernateDatastore.connectionSources.baseConfiguration
        ) {
            @Override
            ConnectionSources getConnectionSources() {
                manager.hibernateDatastore.connectionSources
            }
        }
        ObservingBookApi legacyApi = new ObservingBookApi(datastoreWithoutPublisher)
        DelegatingLegacyBookApi delegatingApi = new DelegatingLegacyBookApi(datastoreWithoutPublisher)
        QueryHookBookApi queryHookApi = new QueryHookBookApi(datastoreWithoutPublisher)

        expect:
        datastoreWithoutPublisher.applicationEventPublisher == null

        when: 'legacy subclass runs read and count without a publisher'
        Book loadedLegacy = legacyApi.read(id)
        Long countLegacy = legacyApi.count()

        then:
        loadedLegacy != null
        loadedLegacy.id == id
        countLegacy == 1L
        legacyApi.calls == ['before', loadedLegacy, 'before', 1L]

        when: 'legacy subclass calling super runs read and count without a publisher'
        Book loadedDelegating = delegatingApi.read(id)
        Long countDelegating = delegatingApi.count()

        then:
        loadedDelegating != null
        countDelegating == 1L
        delegatingApi.calls == ['before', loadedDelegating, 'before', 1L]

        when: 'new-hook subclass runs read and count without a publisher'
        Book loadedNew = queryHookApi.read(id)
        Long countNew = queryHookApi.count()

        then:
        loadedNew != null
        countNew == 1L
        queryHookApi.preQueries.size() == 2
        queryHookApi.postQueries.size() == 2
        queryHookApi.preQueries[0] instanceof HibernateQuery
        queryHookApi.preQueries[0].is(queryHookApi.postQueries[0])
        queryHookApi.preQueries[1] instanceof SelectHqlQuery
        queryHookApi.preQueries[1].is(queryHookApi.postQueries[1])
        queryHookApi.postResults == [loadedNew, 1L]
    }

    void "private or non-void firePreQueryEvent and firePostQueryEvent helpers do not mask legacy subclass hooks"() {
        given:
        Book saved = new Book(title: 'Waverley', author: 'Walter Scott').save(flush: true, failOnError: true)
        Class<? extends DelegatingLegacyBookApi> privateNonVoidSubclass = new ByteBuddy()
                .subclass(DelegatingLegacyBookApi)
                .defineMethod('firePreQueryEvent', Object, Visibility.PRIVATE)
                .withParameters(GormQuery)
                .intercept(FixedValue.nullValue())
                .defineMethod('firePostQueryEvent', Object, Visibility.PRIVATE)
                .withParameters(GormQuery, Object)
                .intercept(FixedValue.nullValue())
                .make()
                .load(DelegatingLegacyBookApi.classLoader)
                .loaded
        Class<? extends DelegatingLegacyBookApi> privateVoidSubclass = new ByteBuddy()
                .with(MethodGraph.Empty.INSTANCE)
                .subclass(DelegatingLegacyBookApi)
                .defineMethod('firePreQueryEvent', Void.TYPE, Visibility.PRIVATE)
                .withParameters(GormQuery)
                .intercept(StubMethod.INSTANCE)
                .defineMethod('firePostQueryEvent', Void.TYPE, Visibility.PRIVATE)
                .withParameters(GormQuery, Object)
                .intercept(StubMethod.INSTANCE)
                .make()
                .load(DelegatingLegacyBookApi.classLoader)
                .loaded
        Class<? extends DelegatingLegacyBookApi> protectedNonVoidSubclass = new ByteBuddy()
                .subclass(DelegatingLegacyBookApi)
                .defineMethod('firePreQueryEvent', Object, Visibility.PROTECTED)
                .withParameters(GormQuery)
                .intercept(FixedValue.nullValue())
                .defineMethod('firePostQueryEvent', Object, Visibility.PROTECTED)
                .withParameters(GormQuery, Object)
                .intercept(FixedValue.nullValue())
                .make()
                .load(DelegatingLegacyBookApi.classLoader)
                .loaded
        List<DelegatingLegacyBookApi> apis = [
                privateNonVoidSubclass.getConstructor(HibernateDatastore).newInstance(manager.hibernateDatastore),
                privateVoidSubclass.getConstructor(HibernateDatastore).newInstance(manager.hibernateDatastore),
                protectedNonVoidSubclass.getConstructor(HibernateDatastore).newInstance(manager.hibernateDatastore)
        ]
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent && event.query.entity.javaClass == Book) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)

        expect:
        Modifier.isPrivate(privateNonVoidSubclass.getDeclaredMethod('firePreQueryEvent', GormQuery).modifiers)
        privateNonVoidSubclass.getDeclaredMethod('firePreQueryEvent', GormQuery).returnType == Object
        Modifier.isPrivate(privateVoidSubclass.getDeclaredMethod('firePreQueryEvent', GormQuery).modifiers)
        privateVoidSubclass.getDeclaredMethod('firePreQueryEvent', GormQuery).returnType == Void.TYPE
        Modifier.isProtected(protectedNonVoidSubclass.getDeclaredMethod('firePreQueryEvent', GormQuery).modifiers)
        protectedNonVoidSubclass.getDeclaredMethod('firePreQueryEvent', GormQuery).returnType == Object
        apis.each { DelegatingLegacyBookApi api ->
            events.clear()
            Long total = api.count()
            Book loaded = api.read(saved.id)
            assert total == 1L
            assert loaded.id == saved.id
            assert api.calls == ['before', 1L, 'before', loaded]
            assert events*.class == [PreQueryEvent, PostQueryEvent, PreQueryEvent, PostQueryEvent]
            assert events[0].query instanceof SelectHqlQuery
            assert events[0].query.is(events[1].query)
            assert events[2].query instanceof HibernateQuery
            assert events[2].query.is(events[3].query)
        }

        cleanup:
        listening = false
    }

    void "trait-provided legacy query event hook is detected on Groovy subclasses"() {
        given:
        TraitObservingBookApi api = new TraitObservingBookApi(manager.hibernateDatastore)

        when:
        Long total = api.count()

        then:
        total == 0L
        api.calls == ['trait-before', 0L]
    }

    void "re-entrant query inside legacy firePreQueryEvent preserves each query's active event context"() {
        given:
        Book saved = new Book(title: 'Mansfield', author: 'Jane Austen').save(failOnError: true)
        new Club(name: 'Arsenal').save(flush: true, failOnError: true)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)
        DelegatingLegacyClubApi clubApi = new DelegatingLegacyClubApi(manager.hibernateDatastore)
        ReentrantLegacyBookApi api = new ReentrantLegacyBookApi(manager.hibernateDatastore, clubApi, saved.id)

        when:
        Long total = api.count()

        then:
        total == 1L
        api.nestedClubCount == 1L
        api.nestedBook?.id == saved.id
        clubApi.calls == ['before', 1L]
        events*.class == [
                PreQueryEvent, PostQueryEvent,
                PreQueryEvent, PostQueryEvent,
                PreQueryEvent, PostQueryEvent
        ]
        events[0].query instanceof SelectHqlQuery
        events[0].query.entity.javaClass == Club
        events[1].query.entity.javaClass == Club
        events[0].query.is(events[1].query)
        events[2].query instanceof HibernateQuery
        events[2].query.entity.javaClass == Book
        events[3].query.entity.javaClass == Book
        events[2].query.is(events[3].query)
        events[4].query instanceof SelectHqlQuery
        events[4].query.entity.javaClass == Book
        events[5].query.entity.javaClass == Book
        events[4].query.is(events[5].query)

        cleanup:
        listening = false
    }

    void "exception thrown from legacy query event hook restores active event context for outer and subsequent queries"() {
        given:
        Book saved = new Book(title: 'Persuasion', author: 'Jane Austen').save(failOnError: true)
        new Club(name: 'Liverpool').save(flush: true, failOnError: true)
        List<AbstractQueryEvent> events = []
        boolean listening = true
        manager.hibernateDatastore.applicationEventPublisher.addApplicationListener({ ApplicationEvent event ->
            if (listening && event instanceof AbstractQueryEvent) {
                events << event
            }
        } as ApplicationListener<ApplicationEvent>)
        FailingLegacyBookApi failingBookApi = new FailingLegacyBookApi(manager.hibernateDatastore)

        when: 'a legacy firePreQueryEvent override throws at the top level'
        failingBookApi.failNextPre = true
        failingBookApi.count()

        then:
        IllegalStateException preEx = thrown()
        preEx.message == 'pre failure'
        events.isEmpty()

        when: 'a subsequent query runs on the same API'
        Book afterPreFailure = failingBookApi.read(saved.id)

        then:
        afterPreFailure.id == saved.id
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query instanceof HibernateQuery
        events[0].query.is(events[1].query)

        when: 'a legacy firePostQueryEvent override throws at the top level'
        events.clear()
        failingBookApi.failNextPost = true
        failingBookApi.count()

        then:
        IllegalStateException postEx = thrown()
        postEx.message == 'post failure'
        events*.class == [PreQueryEvent]
        events[0].query instanceof SelectHqlQuery

        when: 'a subsequent query runs after the post-hook failure'
        events.clear()
        Book afterPostFailure = failingBookApi.read(saved.id)

        then:
        afterPostFailure.id == saved.id
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query instanceof HibernateQuery
        events[0].query.is(events[1].query)

        when: 'a nested legacy pre-hook throws and the outer legacy hook catches it'
        events.clear()
        FailingLegacyClubApi failingClubApi = new FailingLegacyClubApi(manager.hibernateDatastore)
        failingClubApi.failNextPre = true
        CatchingNestedLegacyBookApi outerApi = new CatchingNestedLegacyBookApi(manager.hibernateDatastore, failingClubApi)
        Long outerCountAfterNestedPreFailure = outerApi.count()

        then:
        outerCountAfterNestedPreFailure == 1L
        outerApi.caughtException instanceof IllegalStateException
        outerApi.caughtException.message == 'club pre failure'
        events*.class == [PreQueryEvent, PostQueryEvent]
        events[0].query instanceof SelectHqlQuery
        events[0].query.entity.javaClass == Book
        events[0].query.is(events[1].query)

        when: 'a nested legacy post-hook throws and the outer legacy hook catches it'
        events.clear()
        failingClubApi.failNextPost = true
        outerApi.caughtException = null
        Long outerCountAfterNestedPostFailure = outerApi.count()

        then:
        outerCountAfterNestedPostFailure == 1L
        outerApi.caughtException instanceof IllegalStateException
        outerApi.caughtException.message == 'club post failure'
        events*.class == [PreQueryEvent, PreQueryEvent, PostQueryEvent]
        events[0].query instanceof SelectHqlQuery
        events[0].query.entity.javaClass == Club
        events[1].query instanceof SelectHqlQuery
        events[1].query.entity.javaClass == Book
        events[1].query.is(events[2].query)

        cleanup:
        listening = false
    }

    protected void setupTestData() {
        new Club(name: "Barcelona").save()
        new Club(name: "Arsenal").save()
        new Club(name: "Manchester United").save(flush: true)
    }
}

@Entity
class HibernateGormStaticApiEntity {
    String name
    String nullableName

    static constraints = {
        nullableName nullable: true
    }
}

@Entity
class HibernateGormStaticApiMappedPropertyEntity {
    String name

    static mapping = {
        name column: 'name_col'
    }
}

@Entity
class HibernateGormStaticApiMultiTenantEntity implements grails.gorm.MultiTenant<HibernateGormStaticApiMultiTenantEntity> {
    String name
}

class ObservingBookApi extends HibernateGormStaticApi<Book> {
    final List<Object> calls = []

    ObservingBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePreQueryEvent() {
        calls << 'before'
    }

    protected void firePostQueryEvent(Object result) {
        calls << result
    }
}

class GrandchildObservingBookApi extends ObservingBookApi {
    GrandchildObservingBookApi(HibernateDatastore datastore) {
        super(datastore)
    }
}

class DelegatingLegacyBookApi extends HibernateGormStaticApi<Book> {
    final List<Object> calls = []

    DelegatingLegacyBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePreQueryEvent() {
        calls << 'before'
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        calls << result
        super.firePostQueryEvent(result)
    }
}

class PreOnlyLegacyBookApi extends HibernateGormStaticApi<Book> {
    final List<Object> calls = []

    PreOnlyLegacyBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePreQueryEvent() {
        calls << 'before'
    }
}

class PostOnlyLegacyBookApi extends HibernateGormStaticApi<Book> {
    final List<Object> calls = []

    PostOnlyLegacyBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePostQueryEvent(Object result) {
        calls << result
    }
}

class QueryHookBookApi extends HibernateGormStaticApi<Book> {
    final List<GormQuery> preQueries = []
    final List<GormQuery> postQueries = []
    final List<Object> postResults = []

    QueryHookBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    @Override
    protected void firePreQueryEvent(GormQuery query) {
        preQueries << query
        super.firePreQueryEvent(query)
    }

    @Override
    protected void firePostQueryEvent(GormQuery query, Object result) {
        postQueries << query
        postResults << result
        super.firePostQueryEvent(query, result)
    }
}

class DualHookBookApi extends HibernateGormStaticApi<Book> {
    final List<String> calls = []

    DualHookBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    @Override
    protected void firePreQueryEvent(GormQuery query) {
        calls << 'new-pre'
        super.firePreQueryEvent(query)
    }

    @Override
    protected void firePostQueryEvent(GormQuery query, Object result) {
        calls << 'new-post'
        super.firePostQueryEvent(query, result)
    }

    protected void firePreQueryEvent() {
        calls << 'legacy-pre'
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        calls << 'legacy-post'
        super.firePostQueryEvent(result)
    }
}

class MixedHookBookApi extends HibernateGormStaticApi<Book> {
    final List<String> calls = []

    MixedHookBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    @Override
    protected void firePreQueryEvent(GormQuery query) {
        calls << 'new-pre'
        super.firePreQueryEvent(query)
    }

    protected void firePostQueryEvent(Object result) {
        calls << "legacy-post:${result}".toString()
        super.firePostQueryEvent(result)
    }
}

trait ObservingLegacyQueryHookTrait {
    final List<Object> calls = []

    void firePreQueryEvent() {
        calls << 'trait-before'
    }

    void firePostQueryEvent(Object result) {
        calls << result
    }
}

class TraitObservingBookApi extends HibernateGormStaticApi<Book> implements ObservingLegacyQueryHookTrait {
    TraitObservingBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }
}

class DelegatingLegacyClubApi extends HibernateGormStaticApi<Club> {
    final List<Object> calls = []

    DelegatingLegacyClubApi(HibernateDatastore datastore) {
        super(Club, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePreQueryEvent() {
        calls << 'before'
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        calls << result
        super.firePostQueryEvent(result)
    }
}

class ReentrantLegacyBookApi extends HibernateGormStaticApi<Book> {
    final DelegatingLegacyClubApi clubApi
    final Serializable recursiveBookId
    boolean nestedRunning
    Long nestedClubCount
    Book nestedBook

    ReentrantLegacyBookApi(HibernateDatastore datastore, DelegatingLegacyClubApi clubApi, Serializable recursiveBookId) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
        this.clubApi = clubApi
        this.recursiveBookId = recursiveBookId
    }

    protected void firePreQueryEvent() {
        if (!nestedRunning) {
            nestedRunning = true
            try {
                nestedClubCount = clubApi.count()
                nestedBook = read(recursiveBookId)
            }
            finally {
                nestedRunning = false
            }
        }
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        super.firePostQueryEvent(result)
    }
}

class FailingLegacyBookApi extends HibernateGormStaticApi<Book> {
    boolean failNextPre
    boolean failNextPost

    FailingLegacyBookApi(HibernateDatastore datastore) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePreQueryEvent() {
        if (failNextPre) {
            failNextPre = false
            throw new IllegalStateException('pre failure')
        }
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        if (failNextPost) {
            failNextPost = false
            throw new IllegalStateException('post failure')
        }
        super.firePostQueryEvent(result)
    }
}

class FailingLegacyClubApi extends HibernateGormStaticApi<Club> {
    boolean failNextPre
    boolean failNextPost

    FailingLegacyClubApi(HibernateDatastore datastore) {
        super(Club, datastore, [], Thread.currentThread().contextClassLoader, null)
    }

    protected void firePreQueryEvent() {
        if (failNextPre) {
            failNextPre = false
            throw new IllegalStateException('club pre failure')
        }
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        if (failNextPost) {
            failNextPost = false
            throw new IllegalStateException('club post failure')
        }
        super.firePostQueryEvent(result)
    }
}

class CatchingNestedLegacyBookApi extends HibernateGormStaticApi<Book> {
    final FailingLegacyClubApi clubApi
    Throwable caughtException

    CatchingNestedLegacyBookApi(HibernateDatastore datastore, FailingLegacyClubApi clubApi) {
        super(Book, datastore, [], Thread.currentThread().contextClassLoader, null)
        this.clubApi = clubApi
    }

    protected void firePreQueryEvent() {
        try {
            clubApi.count()
        }
        catch (IllegalStateException ex) {
            caughtException = ex
        }
        super.firePreQueryEvent()
    }

    protected void firePostQueryEvent(Object result) {
        super.firePostQueryEvent(result)
    }
}
