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
package org.grails.orm.hibernate.cfg

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import grails.gorm.transactions.Rollback
import spock.lang.Unroll

class RecognizedIdGeneratorSpec extends HibernateGormDatastoreSpec {

    @Override
    void setupSpec() {
        manager.registerDomainClasses(
                AutoIdGeneratorSpecEntity,
                UpperAutoIdGeneratorSpecEntity,
                SeqhiloIdGeneratorSpecEntity,
                GuidIdGeneratorSpecEntity,
                ForeignIdGeneratorSpecEntity,
                SelectIdGeneratorSpecEntity,
                MixedCaseAssignedIdGeneratorSpecEntity,
                MixedCaseSequenceIdGeneratorSpecEntity,
                UpperIncrementRenamedIdGeneratorSpecEntity,
                LowerIncrementRenamedIdGeneratorSpecEntity,
                LowerIncrementDefaultIdGeneratorSpecEntity,
                LowerIncrementQuotedIdGeneratorSpecEntity)
    }

    @Rollback
    @Unroll
    void "recognized GORM generator #generatorName is not treated as a custom class name"() {
        when:
        def saved = entity.save(flush: true)

        then:
        saved.id

        where:
        generatorName | entity
        'auto'        | new AutoIdGeneratorSpecEntity(name: 'auto')
        'AUTO'        | new UpperAutoIdGeneratorSpecEntity(name: 'AUTO')
        'seqhilo'     | new SeqhiloIdGeneratorSpecEntity(name: 'seqhilo')
        'guid'        | new GuidIdGeneratorSpecEntity(name: 'guid')
        'foreign'     | new ForeignIdGeneratorSpecEntity(name: 'foreign')
        'select'      | new SelectIdGeneratorSpecEntity(name: 'select')
    }

    @Rollback
    void "a mixed-case assigned generator uses the assigned identifier"() {
        when:
        MixedCaseAssignedIdGeneratorSpecEntity entity = new MixedCaseAssignedIdGeneratorSpecEntity(
                id: 17606L,
                name: 'assigned').save(flush: true)

        then:
        entity.id == 17606L
        MixedCaseAssignedIdGeneratorSpecEntity.get(17606L).name == 'assigned'
    }

    @Rollback
    void "a mixed-case sequence generator uses its mapped initial value"() {
        when:
        MixedCaseSequenceIdGeneratorSpecEntity entity = new MixedCaseSequenceIdGeneratorSpecEntity(
                name: 'sequence').save(flush: true)

        then:
        entity.id == 401L
        MixedCaseSequenceIdGeneratorSpecEntity.get(401L).name == 'sequence'
    }

    @Rollback
    @Unroll
    void "#generatorName increment generator uses the mapped identifier column"() {
        when:
        def first = firstEntity.save(flush: true)
        def second = secondEntity.save(flush: true)

        then:
        first.id == 1L
        second.id == 2L

        where:
        generatorName | firstEntity                                                     | secondEntity
        'INCREMENT'   | new UpperIncrementRenamedIdGeneratorSpecEntity(name: 'first')   | new UpperIncrementRenamedIdGeneratorSpecEntity(name: 'second')
        'increment'   | new LowerIncrementRenamedIdGeneratorSpecEntity(name: 'first')   | new LowerIncrementRenamedIdGeneratorSpecEntity(name: 'second')
        'increment'   | new LowerIncrementDefaultIdGeneratorSpecEntity(name: 'first')   | new LowerIncrementDefaultIdGeneratorSpecEntity(name: 'second')
        'increment'   | new LowerIncrementQuotedIdGeneratorSpecEntity(name: 'first')    | new LowerIncrementQuotedIdGeneratorSpecEntity(name: 'second')
    }
}

@Entity
class AutoIdGeneratorSpecEntity implements HibernateEntity<AutoIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'auto'
    }
}

@Entity
class UpperAutoIdGeneratorSpecEntity implements HibernateEntity<UpperAutoIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'AUTO'
    }
}

@Entity
class SeqhiloIdGeneratorSpecEntity implements HibernateEntity<SeqhiloIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'seqhilo'
    }
}

@Entity
class GuidIdGeneratorSpecEntity implements HibernateEntity<GuidIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'guid'
    }
}

@Entity
class ForeignIdGeneratorSpecEntity implements HibernateEntity<ForeignIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'foreign'
    }
}

@Entity
class SelectIdGeneratorSpecEntity implements HibernateEntity<SelectIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'select'
    }
}

@Entity
class MixedCaseAssignedIdGeneratorSpecEntity implements HibernateEntity<MixedCaseAssignedIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'Assigned'
    }
}

@Entity
class MixedCaseSequenceIdGeneratorSpecEntity implements HibernateEntity<MixedCaseSequenceIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'Sequence', params: [initial_value: 401]
    }
}

@Entity
class UpperIncrementRenamedIdGeneratorSpecEntity implements HibernateEntity<UpperIncrementRenamedIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'INCREMENT', column: 'book_pk'
    }
}

@Entity
class LowerIncrementRenamedIdGeneratorSpecEntity implements HibernateEntity<LowerIncrementRenamedIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'increment', column: 'lower_book_pk'
    }
}

@Entity
class LowerIncrementDefaultIdGeneratorSpecEntity implements HibernateEntity<LowerIncrementDefaultIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'increment'
    }
}

@Entity
class LowerIncrementQuotedIdGeneratorSpecEntity implements HibernateEntity<LowerIncrementQuotedIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: 'increment', column: '`select`'
    }
}
