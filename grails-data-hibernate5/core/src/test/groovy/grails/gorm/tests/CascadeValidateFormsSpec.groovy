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
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.validation.CascadeValidateType
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The mode that a mapping names for cascadeValidate decides, as a String, a GString or an enum constant alike, whether
 * validating an owner validates a child that is invalid. With {@code none} the owner is valid; with {@code owned} and
 * {@code dirty} the new child is validated, so the owner is invalid and a save writes nothing. A valid child is written
 * with its owner whatever the mode.
 */
@Issue('https://github.com/apache/grails-core/issues/17012')
class CascadeValidateFormsSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': 'jdbc:h2:mem:cvForms;LOCK_TIMEOUT=10000'.toString()]),
            CvfNoneStringOwner, CvfNoneStringPart, CvfNoneGStringOwner, CvfNoneGStringPart, CvfNoneEnumOwner, CvfNoneEnumPart, CvfOwnedStringOwner, CvfOwnedStringPart, CvfOwnedGStringOwner, CvfOwnedGStringPart, CvfOwnedEnumOwner, CvfOwnedEnumPart, CvfDirtyStringOwner, CvfDirtyStringPart, CvfDirtyGStringOwner, CvfDirtyGStringPart, CvfDirtyEnumOwner, CvfDirtyEnumPart)

    @Unroll
    void "an owner whose cascadeValidate is the mode #mode written as #form is validated as that mode says"() {
        when:
        boolean valid = ownerType.withNewSession {
            Object owner = ownerType.newInstance(name: 'o')
            owner.addToParts(partType.newInstance(label: 'bad'))
            owner.validate()
        }

        then:
        valid == expectedValid

        where:
        mode | form | ownerType | partType | expectedValid
        'none' | 'String' | CvfNoneStringOwner | CvfNoneStringPart | true
        'none' | 'GString' | CvfNoneGStringOwner | CvfNoneGStringPart | true
        'none' | 'Enum' | CvfNoneEnumOwner | CvfNoneEnumPart | true
        'owned' | 'String' | CvfOwnedStringOwner | CvfOwnedStringPart | false
        'owned' | 'GString' | CvfOwnedGStringOwner | CvfOwnedGStringPart | false
        'owned' | 'Enum' | CvfOwnedEnumOwner | CvfOwnedEnumPart | false
        'dirty' | 'String' | CvfDirtyStringOwner | CvfDirtyStringPart | false
        'dirty' | 'GString' | CvfDirtyGStringOwner | CvfDirtyGStringPart | false
        'dirty' | 'Enum' | CvfDirtyEnumOwner | CvfDirtyEnumPart | false
    }

    @Unroll
    void "saving an owner with an invalid child writes nothing when cascadeValidate is the mode #mode written as #form"() {
        when:
        Object owner = ownerType.newInstance(name: 'o')
        owner.addToParts(partType.newInstance(label: 'bad'))
        Object saved = ownerType.withNewTransaction { owner.save(failOnError: false, flush: true) }

        then:
        saved == null
        ownerType.withNewSession { ownerType.count() } == 0
        partType.withNewSession { partType.count() } == 0

        where:
        mode | form | ownerType | partType
        'owned' | 'String' | CvfOwnedStringOwner | CvfOwnedStringPart
        'owned' | 'GString' | CvfOwnedGStringOwner | CvfOwnedGStringPart
        'owned' | 'Enum' | CvfOwnedEnumOwner | CvfOwnedEnumPart
        'dirty' | 'String' | CvfDirtyStringOwner | CvfDirtyStringPart
        'dirty' | 'GString' | CvfDirtyGStringOwner | CvfDirtyGStringPart
        'dirty' | 'Enum' | CvfDirtyEnumOwner | CvfDirtyEnumPart
    }

    @Unroll
    void "saving an owner with a valid child writes both rows when cascadeValidate is the mode #mode written as #form"() {
        when:
        Object owner = ownerType.newInstance(name: 'o')
        owner.addToParts(partType.newInstance(label: 'ok'))
        Object saved = ownerType.withNewTransaction { owner.save(failOnError: true, flush: true) }

        then:
        saved != null
        ownerType.withNewSession { ownerType.count() } == 1
        partType.withNewSession { partType.count() } == 1

        cleanup:
        ownerType.withNewTransaction { partType.executeUpdate('delete from ' + partType.simpleName); ownerType.executeUpdate('delete from ' + ownerType.simpleName) }

        where:
        mode | form | ownerType | partType
        'none' | 'String' | CvfNoneStringOwner | CvfNoneStringPart
        'none' | 'GString' | CvfNoneGStringOwner | CvfNoneGStringPart
        'none' | 'Enum' | CvfNoneEnumOwner | CvfNoneEnumPart
        'owned' | 'String' | CvfOwnedStringOwner | CvfOwnedStringPart
        'owned' | 'GString' | CvfOwnedGStringOwner | CvfOwnedGStringPart
        'owned' | 'Enum' | CvfOwnedEnumOwner | CvfOwnedEnumPart
        'dirty' | 'String' | CvfDirtyStringOwner | CvfDirtyStringPart
        'dirty' | 'GString' | CvfDirtyGStringOwner | CvfDirtyGStringPart
        'dirty' | 'Enum' | CvfDirtyEnumOwner | CvfDirtyEnumPart
    }
}

@Entity
class CvfNoneStringOwner {
    String name
    static hasMany = [parts: CvfNoneStringPart]
    static mapping = {
        parts cascadeValidate: 'none'
    }
}

@Entity
class CvfNoneStringPart {
    String label
    static belongsTo = [owner: CvfNoneStringOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfNoneGStringOwner {
    String name
    static hasMany = [parts: CvfNoneGStringPart]
    static mapping = {
        parts cascadeValidate: "${'none'}"
    }
}

@Entity
class CvfNoneGStringPart {
    String label
    static belongsTo = [owner: CvfNoneGStringOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfNoneEnumOwner {
    String name
    static hasMany = [parts: CvfNoneEnumPart]
    static mapping = {
        parts cascadeValidate: CascadeValidateType.NONE
    }
}

@Entity
class CvfNoneEnumPart {
    String label
    static belongsTo = [owner: CvfNoneEnumOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfOwnedStringOwner {
    String name
    static hasMany = [parts: CvfOwnedStringPart]
    static mapping = {
        parts cascadeValidate: 'owned'
    }
}

@Entity
class CvfOwnedStringPart {
    String label
    static belongsTo = [owner: CvfOwnedStringOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfOwnedGStringOwner {
    String name
    static hasMany = [parts: CvfOwnedGStringPart]
    static mapping = {
        parts cascadeValidate: "${'owned'}"
    }
}

@Entity
class CvfOwnedGStringPart {
    String label
    static belongsTo = [owner: CvfOwnedGStringOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfOwnedEnumOwner {
    String name
    static hasMany = [parts: CvfOwnedEnumPart]
    static mapping = {
        parts cascadeValidate: CascadeValidateType.OWNED
    }
}

@Entity
class CvfOwnedEnumPart {
    String label
    static belongsTo = [owner: CvfOwnedEnumOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfDirtyStringOwner {
    String name
    static hasMany = [parts: CvfDirtyStringPart]
    static mapping = {
        parts cascadeValidate: 'dirty'
    }
}

@Entity
class CvfDirtyStringPart {
    String label
    static belongsTo = [owner: CvfDirtyStringOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfDirtyGStringOwner {
    String name
    static hasMany = [parts: CvfDirtyGStringPart]
    static mapping = {
        parts cascadeValidate: "${'dirty'}"
    }
}

@Entity
class CvfDirtyGStringPart {
    String label
    static belongsTo = [owner: CvfDirtyGStringOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}

@Entity
class CvfDirtyEnumOwner {
    String name
    static hasMany = [parts: CvfDirtyEnumPart]
    static mapping = {
        parts cascadeValidate: CascadeValidateType.DIRTY
    }
}

@Entity
class CvfDirtyEnumPart {
    String label
    static belongsTo = [owner: CvfDirtyEnumOwner]
    static constraints = {
        label validator: { it == 'ok' }
    }
}
