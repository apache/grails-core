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

/**
 * The id length that MappingBuilder.orm gives an id sizes the id column, and the column that refers to it, the way the same
 * length in a mapping closure does, for every type of id and every other declaration that can size or type the id column.
 * The closure form is the oracle: each cell is declared once in each form and the two schemas must be the same.
 */
@Issue('https://github.com/apache/grails-core/issues/14497')
class IdentityLengthParitySpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {
    void setupSpec() {
        manager.domainClasses.addAll([ParStringNoneB, ParStringNoneC, ParStringNoneBRef, ParStringNoneCRef, ParStringMaxSizeB, ParStringMaxSizeC, ParStringSizeB, ParStringSizeC, ParStringInListB, ParStringInListC, ParStringEmptyInListB, ParStringEmptyInListC, ParStringWildcardSqlTypeB, ParStringWildcardSqlTypeC, ParUUIDNoneB, ParUUIDNoneC, ParUUIDNoneBRef, ParUUIDNoneCRef, ParUUIDInListB, ParUUIDInListC, ParLongNoneB, ParLongNoneC, ParLongNoneBRef, ParLongNoneCRef, ParLongInListB, ParLongInListC, ParEnumNoneB, ParEnumNoneC, ParEnumNoneBRef, ParEnumNoneCRef])
    }

    private String column(String entity, String column) {
        List row = manager.hibernateSession.createSQLQuery(
                "select data_type, character_maximum_length from information_schema.columns where replace(upper(table_name), '_', '') = '${entity.toUpperCase()}' and upper(column_name) = '${column}'"
        ).uniqueResult() as List
        row == null ? 'missing' : row.join(':')
    }

    @Unroll
    void "the id of a #type with #sizer is sized the same by MappingBuilder.orm and by a mapping closure"() {
        expect:
        column("Par${type}${sizer}C", 'ID') != 'missing'
        column("Par${type}${sizer}B", 'ID') == column("Par${type}${sizer}C", 'ID')

        where:
        type | sizer
        'String' | 'None'
        'String' | 'MaxSize'
        'String' | 'Size'
        'String' | 'InList'
        'String' | 'EmptyInList'
        'String' | 'WildcardSqlType'
        'UUID' | 'None'
        'UUID' | 'InList'
        'Long' | 'None'
        'Long' | 'InList'
        'Enum' | 'None'
    }

    @Unroll
    void "the foreign key to the id of a #type with #sizer is sized the same by both forms"() {
        expect:
        column("Par${type}${sizer}CRef", 'PARENT_ID') != 'missing'
        column("Par${type}${sizer}BRef", 'PARENT_ID') == column("Par${type}${sizer}CRef", 'PARENT_ID')

        where:
        type | sizer
        'String' | 'None'
        'UUID' | 'None'
        'Long' | 'None'
        'Enum' | 'None'
    }
}

@Entity
class ParStringNoneB {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParStringNoneBRef {
    ParStringNoneB parent
}

@Entity
class ParStringNoneC {
    String id

    static mapping = {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParStringNoneCRef {
    ParStringNoneC parent
}

@Entity
class ParStringMaxSizeB {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id maxSize: 40
    }
}

@Entity
class ParStringMaxSizeC {
    String id

    static mapping = {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id maxSize: 40
    }
}

@Entity
class ParStringSizeB {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id size: 1..30
    }
}

@Entity
class ParStringSizeC {
    String id

    static mapping = {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id size: 1..30
    }
}

@Entity
class ParStringInListB {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: ['abcdefghij']
    }
}

@Entity
class ParStringInListC {
    String id

    static mapping = {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: ['abcdefghij']
    }
}

@Entity
class ParStringEmptyInListB {
    String id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: []
    }
}

@Entity
class ParStringEmptyInListC {
    String id

    static mapping = {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: []
    }
}

@Entity
class ParStringWildcardSqlTypeB {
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
class ParStringWildcardSqlTypeC {
    String id
    String name

    static mapping = {
        '*'(sqlType: 'char(30)')
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParUUIDNoneB {
    UUID id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParUUIDNoneBRef {
    ParUUIDNoneB parent
}

@Entity
class ParUUIDNoneC {
    UUID id

    static mapping = {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParUUIDNoneCRef {
    ParUUIDNoneC parent
}

@Entity
class ParUUIDInListB {
    UUID id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: [UUID.fromString('123e4567-e89b-12d3-a456-426614174000')]
    }
}

@Entity
class ParUUIDInListC {
    UUID id

    static mapping = {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: [UUID.fromString('123e4567-e89b-12d3-a456-426614174000')]
    }
}

@Entity
class ParLongNoneB {
    Long id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParLongNoneBRef {
    ParLongNoneB parent
}

@Entity
class ParLongNoneC {
    Long id

    static mapping = {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParLongNoneCRef {
    ParLongNoneC parent
}

@Entity
class ParLongInListB {
    Long id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: [1L, 2L]
    }
}

@Entity
class ParLongInListC {
    Long id

    static mapping = {
        id generator: 'assigned', length: 20
    }

    static constraints = {
        id inList: [1L, 2L]
    }
}

enum ParColor { LONGER_NAME_HERE, B }

@Entity
class ParEnumNoneB {
    ParColor id

    static mapping = MappingBuilder.orm {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParEnumNoneBRef {
    ParEnumNoneB parent
}

@Entity
class ParEnumNoneC {
    ParColor id

    static mapping = {
        id generator: 'assigned', length: 20
    }
}

@Entity
class ParEnumNoneCRef {
    ParEnumNoneC parent
}
