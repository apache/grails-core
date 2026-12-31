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

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.springframework.dao.DataIntegrityViolationException
import spock.lang.Specification
import spock.lang.Unroll

/**
 * An embedded object has a column for each of its properties, also for one that has a formula in the mapping of its
 * class. Where that class is a domain class too, its own table reads the formula. Neither depends on which of the two
 * classes is bound first.
 */
class EmbeddedFormulaSpec extends Specification {

    @Unroll
    void 'a formula property keeps its column in an embedded object, #presence, of #hierarchy, with the #first class bound first'() {
        given:
        Class entity = classes.last()
        HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.hbm2ddl.halt_on_error': true,
                'dataSource.url': "jdbc:h2:mem:${entity.simpleName}${first.capitalize()}First;LOCK_TIMEOUT=10000"),
                (first == 'embedded' ? [EmbeddedFormulaPart] + classes : classes + [EmbeddedFormulaPart]) as Class[])

        when: 'an owner and an object of the embedded class itself are saved and read back'
        Long id = entity.withNewTransaction {
            def part = new EmbeddedFormulaPart(state: 'DONE', kind: FormulaState.DONE)
            def owner = holder ? entity.newInstance(holder: holder.newInstance(part: part)) : entity.newInstance(part: part)
            owner.save(flush: true, failOnError: true).id
        }
        List embedded = entity.withNewSession {
            def owner = entity.get(id)
            def part = holder ? owner.holder.part : owner.part
            [part.state, part.kind]
        }
        List own = EmbeddedFormulaPart.withNewTransaction {
            Long partId = new EmbeddedFormulaPart(state: 'DONE', kind: FormulaState.DONE).save(flush: true, failOnError: true).id
            EmbeddedFormulaPart.withSession { it.clear() }
            def part = EmbeddedFormulaPart.get(partId)
            [part.state, part.kind]
        }

        then: 'the embedded object reads what was stored'
        embedded == ['DONE', FormulaState.DONE]

        and: 'the class itself reads the formulas'
        own == ['ACTIVE', FormulaState.ACTIVE]

        cleanup:
        datastore?.close()

        where:
        presence   | hierarchy                 | classes                                            | holder                        | first
        'optional' | 'a root class'            | [EmbeddedFormulaOptionalRoot]                      | null                          | 'embedded'
        'optional' | 'single-table'            | [FormulaStatesBase, EmbeddedFormulaOptionalSingle] | null                          | 'embedded'
        'optional' | 'joined'                  | [FormulaRoot, EmbeddedFormulaOptionalJoined]       | null                          | 'embedded'
        'optional' | 'union'                   | [FormulaUnionRoot, EmbeddedFormulaOptionalUnion]   | null                          | 'embedded'
        'optional' | 'another embedded object' | [EmbeddedFormulaOptionalNested]                    | EmbeddedFormulaHolderOptional | 'embedded'
        'required' | 'a root class'            | [EmbeddedFormulaRequiredRoot]                      | null                          | 'embedded'
        'required' | 'single-table'            | [FormulaStatesBase, EmbeddedFormulaRequiredSingle] | null                          | 'embedded'
        'required' | 'joined'                  | [FormulaRoot, EmbeddedFormulaRequiredJoined]       | null                          | 'embedded'
        'required' | 'union'                   | [FormulaUnionRoot, EmbeddedFormulaRequiredUnion]   | null                          | 'embedded'
        'required' | 'another embedded object' | [EmbeddedFormulaRequiredNested]                    | EmbeddedFormulaHolderRequired | 'embedded'
        'optional' | 'a root class'            | [EmbeddedFormulaOptionalRoot]                      | null                          | 'embedding'
        'required' | 'a root class'            | [EmbeddedFormulaRequiredRoot]                      | null                          | 'embedding'
    }

    @Unroll
    void 'a required formula property left unset passes validation and fails the save, with the #first class bound first'() {
        given:
        HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.hbm2ddl.halt_on_error': true,
                'dataSource.url': "jdbc:h2:mem:embeddedFormulaUnset${first.capitalize()}First;LOCK_TIMEOUT=10000"),
                (first == 'embedded' ? [EmbeddedFormulaStrictPart, EmbeddedFormulaStrictOwner] :
                        [EmbeddedFormulaStrictOwner, EmbeddedFormulaStrictPart]) as Class[])

        expect: 'validation does not check a property with a formula'
        EmbeddedFormulaStrictOwner.withNewTransaction {
            new EmbeddedFormulaStrictOwner(part: new EmbeddedFormulaStrictPart(note: 'x')).validate()
        }

        when:
        EmbeddedFormulaStrictOwner.withNewTransaction {
            new EmbeddedFormulaStrictOwner(part: new EmbeddedFormulaStrictPart(note: 'x')).save(flush: true, failOnError: true)
        }

        then: 'its column does not take the missing value'
        thrown(DataIntegrityViolationException)

        cleanup:
        datastore?.close()

        where:
        first << ['embedded', 'embedding']
    }
}

@Entity
class EmbeddedFormulaPart {
    String state
    FormulaState kind

    static constraints = {
        state nullable: true
        kind nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
        kind formula: "'ACTIVE'"
    }
}

class EmbeddedFormulaHolderOptional {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

class EmbeddedFormulaHolderRequired {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class EmbeddedFormulaOptionalRoot {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class EmbeddedFormulaOptionalSingle extends FormulaStatesBase {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class EmbeddedFormulaOptionalJoined extends FormulaRoot {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class EmbeddedFormulaOptionalUnion extends FormulaUnionRoot {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class EmbeddedFormulaOptionalNested {
    EmbeddedFormulaHolderOptional holder
    static embedded = ['holder']

    static constraints = {
        holder nullable: true
    }
}

@Entity
class EmbeddedFormulaRequiredRoot {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class EmbeddedFormulaRequiredSingle extends FormulaStatesBase {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class EmbeddedFormulaRequiredJoined extends FormulaRoot {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class EmbeddedFormulaRequiredUnion extends FormulaUnionRoot {
    EmbeddedFormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class EmbeddedFormulaRequiredNested {
    EmbeddedFormulaHolderRequired holder
    static embedded = ['holder']

    static constraints = {
        holder nullable: false
    }
}

@Entity
class EmbeddedFormulaStrictPart {
    String state
    String note

    static constraints = {
        note nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class EmbeddedFormulaStrictOwner {
    EmbeddedFormulaStrictPart part
    static embedded = ['part']
}
