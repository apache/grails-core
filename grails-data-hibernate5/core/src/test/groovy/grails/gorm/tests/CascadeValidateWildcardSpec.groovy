/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package grails.gorm.tests

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.mapping.MappingBuilder
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.validation.CascadeValidateType
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

/**
 * A mode that a property names itself decides over the default of every property, whatever the mapping that sets the
 * default writes: the default {@code none} as an enum constant is not read by the readers that bind a map, as before,
 * so an owner whose association names {@code default} still validates its new child.
 */
@Issue('https://github.com/apache/grails-core/issues/17012')
class CascadeValidateWildcardSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': 'jdbc:h2:mem:cvWildcard;LOCK_TIMEOUT=10000'.toString()]),
            CvwOwner, CvwPart, CvwConstrainedOwner, CvwConstrainedPart)

    void "an association that names default is validated as default beside a default of none written as an enum constant"() {
        expect:
        CvwOwner.withNewSession {
            CvwOwner owner = new CvwOwner(name: 'o')
            owner.addToParts(new CvwPart(label: 'bad'))
            !owner.validate()
        }
    }

    void "an association that names default is validated as default when its constraints are applied after its mapping"() {
        expect:
        CvwConstrainedOwner.withNewSession {
            CvwConstrainedOwner owner = new CvwConstrainedOwner(name: 'o')
            owner.addToParts(new CvwConstrainedPart(label: 'bad'))
            !owner.validate()
        }
    }
}

@Entity
class CvwOwner {
    String name
    static hasMany = [parts: CvwPart]
    static mapping = MappingBuilder.orm {
        '*'(cascadeValidate: CascadeValidateType.NONE)
        parts cascadeValidate: 'default'
    }
}

@Entity
class CvwPart {
    String label
    static belongsTo = [owner: CvwOwner]
    static constraints = {
        label validator: { String value -> value != 'bad' }
    }
}

@Entity
class CvwConstrainedOwner {
    String name
    static hasMany = [parts: CvwConstrainedPart]
    static mapping = MappingBuilder.orm {
        '*'(cascadeValidate: CascadeValidateType.NONE)
        parts cascadeValidate: 'default'
    }
    static constraints = {
        parts nullable: true
    }
}

@Entity
class CvwConstrainedPart {
    String label
    static belongsTo = [owner: CvwConstrainedOwner]
    static constraints = {
        label validator: { String value -> value != 'bad' }
    }
}
