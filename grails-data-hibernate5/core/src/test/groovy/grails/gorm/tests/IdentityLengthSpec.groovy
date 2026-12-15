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
import spock.lang.Unroll

@Issue('https://github.com/apache/grails-core/issues/14497')
class IdentityLengthSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([BuilderIdLength, ClosureIdLength, BuilderIdLengthWildcard, ClosureIdLengthWildcard,
                                      IdLengthThenColumn, ColumnThenIdLength, IdLengthThenSqlType,
                                      IdLengthThenName, NameThenIdLength, ColumnNameThenIdLengthThenName, IdLengthThenColumnNameThenName,
                                      InheritedLengthColumn, InheritedBaseLengthColumn, IdLengthReferenced, IdLengthReferrer] + RENAME_CLASSES)
    }

    private int idColumnLength(String table) {
        manager.hibernateSession.createSQLQuery(
                "select character_maximum_length from information_schema.columns where upper(table_name) = '${table}' and upper(column_name) = 'ID'"
        ).uniqueResult() as int
    }

    void 'the length given to the id in MappingBuilder.orm sizes the id column'() {
        expect:
        idColumnLength('BUILDER_ID_LENGTH') == 20
    }

    void 'the length given to the id in a mapping closure sizes the id column'() {
        expect:
        idColumnLength('CLOSURE_ID_LENGTH') == 20
    }

    private Map columnType(String table, String column) {
        List row = manager.hibernateSession.createSQLQuery(
                "select data_type, character_maximum_length from information_schema.columns where upper(table_name) = '${table}' and upper(column_name) = '${column}'"
        ).uniqueResult() as List
        [type: row[0], length: row[1] as int]
    }

    void 'a wildcard SQL type still reaches the id when MappingBuilder.orm gives the id a length'() {
        expect: 'the id takes the type every other column takes, as it does with the mapping closure'
        columnType('BUILDER_ID_LENGTH_WILDCARD', 'ID').type == columnType('BUILDER_ID_LENGTH_WILDCARD', 'NAME').type
        columnType('BUILDER_ID_LENGTH_WILDCARD', 'ID') == columnType('CLOSURE_ID_LENGTH_WILDCARD', 'ID')
    }

    private List<String> columnNames(String table) {
        manager.hibernateSession.createSQLQuery(
                "select column_name from information_schema.columns where upper(table_name) = '${table}' order by column_name"
        ).list() as List<String>
    }

    @Unroll
    void 'the id of #table keeps one column, named custom_id and #lengthText, when the length and a later declaration both reach it'() {
        expect:
        columnNames(table) == ['CUSTOM_ID', 'NAME', 'VERSION']
        columnType(table, 'CUSTOM_ID').length == length

        where:
        table                          | length
        'ID_LENGTH_THEN_COLUMN'        | 20
        'COLUMN_THEN_ID_LENGTH'        | 20
        lengthText = "sized ${length}"
    }

    void 'a foreign key to an entity whose id has a length gets that length'() {
        expect:
        columnType('ID_LENGTH_REFERRER', 'REFERENCED_ID').length == 20
    }

    void 'a later declaration of the id that gives no name keeps the id column and its length'() {
        expect:
        columnNames('ID_LENGTH_THEN_SQL_TYPE') == ['ID', 'NAME', 'VERSION']
        columnType('ID_LENGTH_THEN_SQL_TYPE', 'ID').type == 'CHARACTER'
    }

    // the identifier is named, sized and renamed in any order, and a property mapping sits on the old name, on the new one or nowhere:
    // the length sizes the column of the final identifier unless its declaration sets its own, and the mapping of every other property
    // stays as it was declared
    private static final List<Class> RENAME_CLASSES = [
            IdRenameLenThenRenameOld,
            IdRenameLenThenRenameNew,
            IdRenameLenThenRenameNone,
            IdRenameRenameThenLenOld,
            IdRenameRenameThenLenNew,
            IdRenameRenameThenLenNone,
            IdRenameLenFirstOld,
            IdRenameLenFirstNew,
            IdRenameLenFirstNone
    ]

    @Unroll
    void 'the length of the id sizes the column of the final identifier and no other: #order, with the property mapped #mapped'() {
        expect:
        columnNames(table) == expectedNames
        columnType(table, idColumn).length == idLength
        columnType(table, otherColumn).length == otherLength

        where:
        [order, mapped] << [['LenThenRename', 'RenameThenLen', 'LenFirst'], ['Old', 'New', 'None']].combinations()
        table = 'ID_RENAME_' + order.replaceAll(/([a-z])([A-Z])/, '$1_$2').toUpperCase() + '_' + mapped.toUpperCase()
        idColumn = mapped == 'New' ? 'CUSTOM_CODE' : 'CODE'
        // a length that the declaration of the column sets itself stays, as for any other property
        idLength = mapped == 'New' ? 30 : 20
        otherColumn = mapped == 'Old' ? 'LEGACY_CODE' : 'OLD_CODE'
        otherLength = mapped == 'Old' ? 40 : 255
        expectedNames = ([idColumn, otherColumn, 'VERSION'] as List).sort()
    }

    void 'a length given to the id moves with the name a later call gives the id'() {
        expect: 'the id is code, and its column has the length, whichever call came first'
        columnNames('ID_LENGTH_THEN_NAME') == ['CODE', 'VERSION']
        columnType('ID_LENGTH_THEN_NAME', 'CODE').length == 20
        columnNames('NAME_THEN_ID_LENGTH') == ['CODE', 'VERSION']
        columnType('NAME_THEN_ID_LENGTH', 'CODE').length == 20
    }

    void 'a length given to the id reaches a destination property that is configured already, whichever call came first'() {
        expect: 'one identifier column, named custom_code and sized 20'
        columnNames('COLUMN_NAME_THEN_ID_LENGTH_THEN_NAME') == ['CUSTOM_CODE', 'VERSION']
        columnType('COLUMN_NAME_THEN_ID_LENGTH_THEN_NAME', 'CUSTOM_CODE').length == 20
        columnNames('ID_LENGTH_THEN_COLUMN_NAME_THEN_NAME') == ['CUSTOM_CODE', 'VERSION']
        columnType('ID_LENGTH_THEN_COLUMN_NAME_THEN_NAME', 'CUSTOM_CODE').length == 20
    }

    void 'a length given in a child mapping reaches the one identifier column that a base mapping declares (the mappings of a hierarchy apply from the child to the base)'() {
        expect: 'one identifier column, named as the base says, sized by the child'
        columnNames('INHERITED_LENGTH_COLUMN') == ['IDENT', 'VERSION']
        columnType('INHERITED_LENGTH_COLUMN', 'IDENT').length == 20
        columnNames('INHERITED_BASE_LENGTH_COLUMN') == ['IDENT', 'VERSION']
        columnType('INHERITED_BASE_LENGTH_COLUMN', 'IDENT').length == 20
    }

    void 'a wildcard SQL type still reaches the id when the mapping closure gives the id a length'() {
        expect:
        columnType('CLOSURE_ID_LENGTH_WILDCARD', 'ID').type == columnType('CLOSURE_ID_LENGTH_WILDCARD', 'NAME').type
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
class ColumnThenIdLength {
    String id
    String name

    static mapping = MappingBuilder.orm {
        property('id') {
            column {
                name 'custom_id'
            }
        }
        id generator: 'assigned', length: 20
    }
}

@Entity
class IdLengthThenSqlType {
    String id
    String name

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
        property('id') {
            column {
                sqlType 'char(20)'
            }
        }
    }
}

@Entity
class IdLengthThenName {
    String code

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
        id name: 'code'
    }
}

@Entity
class NameThenIdLength {
    String code

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', name: 'code'
        id length: 20
    }
}

@Entity
class ColumnNameThenIdLengthThenName {
    String code

    static mapping = MappingBuilder.orm {
        property('code') {
            column {
                name 'custom_code'
            }
        }
        id generator: 'assigned', length: 20
        id name: 'code'
    }
}

@Entity
class IdLengthThenColumnNameThenName {
    String code

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
        property('code') {
            column {
                name 'custom_code'
            }
        }
        id name: 'code'
    }
}

@Entity
class IdRenameLenThenRenameOld {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode'
        property('oldCode') {
            column {
                name 'legacy_code'
                length 40
            }
        }
        id length: 20
        id name: 'code', generator: 'assigned'
    }
}

@Entity
class IdRenameLenThenRenameNew {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode'
        property('code') {
            column {
                name 'custom_code'
                length 30
            }
        }
        id length: 20
        id name: 'code', generator: 'assigned'
    }
}

@Entity
class IdRenameLenThenRenameNone {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode'
        id length: 20
        id name: 'code', generator: 'assigned'
    }
}

@Entity
class IdRenameRenameThenLenOld {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode'
        property('oldCode') {
            column {
                name 'legacy_code'
                length 40
            }
        }
        id name: 'code', generator: 'assigned'
        id length: 20
    }
}

@Entity
class IdRenameRenameThenLenNew {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode'
        property('code') {
            column {
                name 'custom_code'
                length 30
            }
        }
        id name: 'code', generator: 'assigned'
        id length: 20
    }
}

@Entity
class IdRenameRenameThenLenNone {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id name: 'oldCode'
        id name: 'code', generator: 'assigned'
        id length: 20
    }
}

@Entity
class IdRenameLenFirstOld {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id length: 20
        property('oldCode') {
            column {
                name 'legacy_code'
                length 40
            }
        }
        id name: 'code', generator: 'assigned'
    }
}

@Entity
class IdRenameLenFirstNew {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id length: 20
        property('code') {
            column {
                name 'custom_code'
                length 30
            }
        }
        id name: 'code', generator: 'assigned'
    }
}

@Entity
class IdRenameLenFirstNone {
    String code
    String oldCode

    static mapping = MappingBuilder.orm {
        id length: 20
        id name: 'code', generator: 'assigned'
    }
}

abstract class InheritedColumnBase {
    static mapping = MappingBuilder.orm {
        property('id') { column { name 'ident' } }
    }
}

@Entity
class InheritedLengthColumn extends InheritedColumnBase {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

abstract class InheritedLengthBase {
    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class InheritedBaseLengthColumn extends InheritedLengthBase {
    String id

    static mapping = MappingBuilder.orm {
        property('id') { column { name 'ident' } }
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
