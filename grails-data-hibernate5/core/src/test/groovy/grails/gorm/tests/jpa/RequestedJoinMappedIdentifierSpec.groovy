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
package grails.gorm.tests.jpa

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.criteria.JoinType

import org.hibernate.Session
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.HibernateDatastore

/**
 * An update and a delete whose subquery requests a join type select the identifiers of the instances they write
 * first: those are the values of the mapped identifier, also for an entity whose identifier is {@code code} and that
 * has an ordinary property named {@code id}. The ordinary {@code id} of each record holds the identifier of the other
 * record, so a selection of the ordinary property writes the other record.
 *
 * <p>The same rows with Hibernate 5, each of which observes the value of the Hibernate 7 specification.
 */
class RequestedJoinMappedIdentifierSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore hibernateDatastore = new HibernateDatastore([
            'dataSource.url': 'jdbc:h2:mem:requestedJoinMappedIdentifier;LOCK_TIMEOUT=10000',
            'dataSource.dbCreate': 'create-drop',
            'hibernate.hbm2ddl.auto': 'create-drop'
    ], RequestedJoinMappedIdentifierRecord, RequestedJoinImplicitIdRecord, RequestedJoinMappedIdentifierCategory)

    @Shared
    PlatformTransactionManager transactionManager = hibernateDatastore.getTransactionManager()

    /**
     * The record with the label {@code target} has the identifier {@code selected}, and the subquery selects the
     * identifiers of the records with a category, which every record has: the write changes the record
     * {@code selected} and leaves {@code other} as it was, with and without the requested join of the subquery. This
     * is the result of GORM for Hibernate 5 on 7.0.x for each row: one record, {@code selected}.
     */
    @Rollback
    @Unroll
    void '#operation with a subquery of the identifiers and requestedJoin=#requestedJoin writes the record selected'() {
        given: 'the ordinary id of each record holds the identifier of the other record'
        RequestedJoinMappedIdentifierRecord.withSession { Session session ->
            RequestedJoinMappedIdentifierCategory category = new RequestedJoinMappedIdentifierCategory(code: 'category')
            session.persist(category)
            session.persist(new RequestedJoinMappedIdentifierRecord(code: 'selected', id: 'other', label: 'target', category: category))
            session.persist(new RequestedJoinMappedIdentifierRecord(code: 'other', id: 'selected', label: 'keep', category: category))
            session.flush()
            session.clear()
        }
        DetachedCriteria<RequestedJoinMappedIdentifierRecord> selectedCodes =
                new DetachedCriteria(RequestedJoinMappedIdentifierRecord).property('code')
        if (requestedJoin) {
            selectedCodes.join('category', JoinType.INNER)
        }
        DetachedCriteria<RequestedJoinMappedIdentifierRecord> query = new DetachedCriteria(RequestedJoinMappedIdentifierRecord).build {
            eq('label', 'target')
            inList('code', selectedCodes)
        }
        Map fixture = [
                identity: hibernateDatastore.mappingContext.getPersistentEntity(RequestedJoinMappedIdentifierRecord.name).identity.name,
                ordinaryIds: RequestedJoinMappedIdentifierRecord.list().collectEntries { [(it.code): it.id] },
                listed: query.list()*.code
        ]
        RequestedJoinMappedIdentifierRecord.withSession { Session session -> session.clear() }

        when:
        long changed = operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll()
        RequestedJoinMappedIdentifierRecord.withSession { Session session -> session.clear() }
        Map<String, String> labelsByCode = RequestedJoinMappedIdentifierRecord.list().collectEntries { [(it.code): it.label] }

        then: 'the record selected is written, and the record whose ordinary id is selected is not'
        fixture == [identity: 'code', ordinaryIds: [selected: 'other', other: 'selected'], listed: ['selected']]
        [count: changed, labelsByCode: labelsByCode] == [count: 1L, labelsByCode: expectedLabels]

        where:
        operation   | requestedJoin || expectedLabels
        'updateAll' | false         || [selected: 'changed', other: 'keep']
        'updateAll' | true          || [selected: 'changed', other: 'keep']
        'deleteAll' | false         || [other: 'keep']
        'deleteAll' | true          || [other: 'keep']
    }

    @Rollback
    void 'dynamic finders preserve an ordinary id property alongside a mapped identifier'() {
        given:
        RequestedJoinMappedIdentifierRecord.withSession { Session session ->
            session.persist(new RequestedJoinMappedIdentifierRecord(code: 'B', id: 'D'))
            session.persist(new RequestedJoinMappedIdentifierRecord(code: 'D', id: 'B'))
            session.flush()
            session.clear()
        }

        expect:
        RequestedJoinMappedIdentifierRecord.findAllByIdInList(['B'])*.code == ['D']
        RequestedJoinMappedIdentifierRecord.findAllByIdInRange('A'..'C')*.code == ['D']
        RequestedJoinMappedIdentifierRecord.findAllByIdNot('B')*.code == ['B']
    }

    @Rollback
    void 'dynamic finders preserve an ordinary id property with implicit Groovy accessors'() {
        given:
        RequestedJoinImplicitIdRecord.withSession { Session session ->
            session.persist(new RequestedJoinImplicitIdRecord(code: 'B', id: 'D'))
            session.persist(new RequestedJoinImplicitIdRecord(code: 'D', id: 'B'))
            session.flush()
            session.clear()
        }

        expect:
        RequestedJoinImplicitIdRecord.findAllByIdInList(['B'])*.code == ['D']
        RequestedJoinImplicitIdRecord.findAllByIdInRange('A'..'C')*.code == ['D']
        RequestedJoinImplicitIdRecord.findAllByIdNot('B')*.code == ['B']
    }
}

@Entity
@Table(name = 'requested_join_mapped_identifier_record')
class RequestedJoinMappedIdentifierRecord implements HibernateEntity<RequestedJoinMappedIdentifierRecord> {
    @Id
    String code

    @Column(name = 'ordinary_id')
    protected String id

    String getId() {
        return id
    }

    void setId(String id) {
        this.id = id
    }

    String label

    @ManyToOne
    RequestedJoinMappedIdentifierCategory category
}

@Entity
@Table(name = 'requested_join_implicit_id_record')
class RequestedJoinImplicitIdRecord implements HibernateEntity<RequestedJoinImplicitIdRecord> {
    @Id
    String code

    @Column(name = 'ordinary_id')
    String id
}

@Entity
@Table(name = 'requested_join_mapped_identifier_category')
class RequestedJoinMappedIdentifierCategory implements HibernateEntity<RequestedJoinMappedIdentifierCategory> {
    @Id
    String code
}
