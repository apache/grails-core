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
import grails.gorm.hibernate.mapping.MappingBuilder
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

@Issue('https://github.com/apache/grails-core/issues/14497')
class IdentityLengthSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([BuilderIdLength, ClosureIdLength, BuilderIdLengthWildcard, ClosureIdLengthWildcard,
                                      IdLengthThenColumn, IdLengthReferenced, IdLengthReferrer, IdLengthExplicitColumn,
                                      IdLengthLaterWildcard, IdLengthRenamed, IdLengthInvalid, IdLengthSharedMaxSize,
                                      IdLengthSqlType, IdLengthSqlTypeReferrer, IdLengthFraction, IdLengthFractionAboveOne, IdLengthFractionAboveTwenty,
                                      IdLengthWholeDecimal, IdLengthUuidInList, IdLengthEmptyInList])
    }

    private Map columnType(String table, String column) {
        List row = manager.hibernateSession.createSQLQuery(
                "select data_type, character_maximum_length from information_schema.columns where upper(table_name) = '${table}' and upper(column_name) = '${column}'"
        ).uniqueResult() as List
        [type: row[0], length: row[1] as int]
    }

    void 'the length given to the id in MappingBuilder.orm sizes the id column'() {
        expect:
        columnType('BUILDER_ID_LENGTH', 'ID').length == 20
    }

    void 'the length given to the id in a mapping closure sizes the id column'() {
        expect:
        columnType('CLOSURE_ID_LENGTH', 'ID').length == 20
    }

    void 'a wildcard SQL type still reaches the id when MappingBuilder.orm gives the id a length'() {
        expect:
        columnType('BUILDER_ID_LENGTH_WILDCARD', 'ID').type == columnType('BUILDER_ID_LENGTH_WILDCARD', 'NAME').type
        columnType('BUILDER_ID_LENGTH_WILDCARD', 'ID') == columnType('CLOSURE_ID_LENGTH_WILDCARD', 'ID')
    }

    void 'the id keeps one column, named as declared and sized as given'() {
        expect:
        columnType('ID_LENGTH_THEN_COLUMN', 'CUSTOM_ID').length == 20
    }

    void 'a column length declared for the id wins over the id length, whichever is declared first'() {
        expect:
        columnType('ID_LENGTH_EXPLICIT_COLUMN', 'IDENT').length == 40
    }

    void 'a wildcard declared after the id length still reaches the id'() {
        expect:
        columnType('ID_LENGTH_LATER_WILDCARD', 'ID').type == columnType('ID_LENGTH_LATER_WILDCARD', 'NAME').type
        columnType('ID_LENGTH_LATER_WILDCARD', 'ID').length == 30
    }

    void 'the length follows the id when it is renamed, and the first name is left alone'() {
        expect:
        columnType('ID_LENGTH_RENAMED', 'CODE').length == 20
        columnType('ID_LENGTH_RENAMED', 'OLD_CODE').length == 255
    }

    void 'a length that is not a positive int gives the id the default size'() {
        expect:
        columnType('ID_LENGTH_INVALID', 'ID').length == 255
    }

    void 'a maxSize constraint declared for the id sizes the column, not the id length'() {
        expect:
        columnType('ID_LENGTH_SHARED_MAX_SIZE', 'ID').length == 40
    }

    void 'an id with its own SQL type keeps that type and the foreign key to it is as wide as the key'() {
        expect:
        columnType('ID_LENGTH_SQL_TYPE', 'ID').length == 40
        columnType('ID_LENGTH_SQL_TYPE_REFERRER', 'PARENT_ID').length == 255
    }

    void 'a length that is a fraction of a whole number gives the id the default size'() {
        expect:
        columnType('ID_LENGTH_FRACTION', 'ID').length == 255
        columnType('ID_LENGTH_FRACTION_ABOVE_ONE', 'ID').length == 255
        columnType('ID_LENGTH_FRACTION_ABOVE_TWENTY', 'ID').length == 255
    }

    void 'a whole length written as a decimal sizes the id column'() {
        expect:
        columnType('ID_LENGTH_WHOLE_DECIMAL', 'ID').length == 20
    }

    void 'a list of values that cannot size the column leaves the id length in force'() {
        expect:
        columnType('ID_LENGTH_UUID_IN_LIST', 'ID').length == 40
        columnType('ID_LENGTH_EMPTY_IN_LIST', 'ID').length == 20
    }

    void 'a foreign key to an entity whose id has a length gets that length'() {
        expect:
        columnType('ID_LENGTH_REFERRER', 'REFERENCED_ID').length == 20
    }
}

@Entity
class BuilderIdLength {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ClosureIdLength {
    String id

    static mapping = {
        id generator: 'assigned', length: 20
    }
}

@Entity
class BuilderIdLengthWildcard {
    String id
    String name

    static mapping = MappingBuilder.orm {
        '*'(property {
            column {
                sqlType 'char(30)'
            }
        })
        id generator: 'assigned', length: 20
    }
}

@Entity
class ClosureIdLengthWildcard {
    String id
    String name

    static mapping = {
        '*'(sqlType: 'char(30)')
        id generator: 'assigned', length: 20
    }
}

@Entity
class IdLengthThenColumn {
    String id
    String name

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
        property('id') {
            column {
                name 'custom_id'
            }
        }
    }
}

@Entity
class IdLengthReferenced {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class IdLengthReferrer {
    IdLengthReferenced referenced
}

@Entity
class IdLengthExplicitColumn {
    String id

    static mapping = MappingBuilder.orm {
        property('id') {
            column {
                name 'ident'
                length 40
            }
        }
        id generator: 'assigned', length: 20
    }
}

@Entity
class IdLengthLaterWildcard {
    String id
    String name

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
        '*'(property {
            column {
                sqlType 'char(30)'
            }
        })
    }
}

@Entity
class IdLengthRenamed {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode', generator: 'assigned', length: 20
        id name: 'code'
    }
}

@Entity
class IdLengthInvalid {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 4294967297L
    }
}

@Entity
class IdLengthSharedMaxSize {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id maxSize: 40
    }
}

@Entity
class IdLengthSqlType {
    String id

    static mapping = MappingBuilder.orm {
        property('id') {
            column {
                sqlType 'varchar(40)'
            }
        }
        id generator: 'assigned', length: 20
    }
}

@Entity
class IdLengthSqlTypeReferrer {
    IdLengthSqlType parent
}

@Entity
class IdLengthFraction {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: new BigDecimal('0.99999999999999999999')
    }
}

@Entity
class IdLengthFractionAboveOne {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: new BigDecimal('1.00000000000000000001')
    }
}

@Entity
class IdLengthFractionAboveTwenty {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: new BigDecimal('20.00000000000000000001')
    }
}

@Entity
class IdLengthWholeDecimal {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: new BigDecimal('20.000')
    }
}

@Entity
class IdLengthUuidInList {
    UUID id

    static mapping = MappingBuilder.orm {
        property('id') {
            type 'uuid-char'
        }
        id generator: 'assigned', length: 40
    }

    static constraints = {
        id inList: [UUID.fromString('123e4567-e89b-12d3-a456-426614174000')]
    }
}

@Entity
class IdLengthEmptyInList {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: []
    }
}
