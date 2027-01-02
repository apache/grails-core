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
package org.grails.web.binding.bindable

import grails.databinding.BindUsing
import grails.databinding.BindingFormat
import grails.gorm.MultiTenant
import grails.gorm.validation.DefaultConstrainedProperty
import grails.persistence.Entity
import grails.validation.ConstrainedDelegate
import grails.validation.Validateable
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry

/**
 * The classes the data binding matrix binds, one for each way a class can declare which of its properties may be bound.
 */
final class BindableMatrixFixtures {

    static final Date DATE = new Date(86400000L)

    private BindableMatrixFixtures() {
    }

    static DefaultConstrainedProperty constrained(Class owner, String propertyName, Class propertyType, Object bindable) {
        def constrainedProperty = new DefaultConstrainedProperty(owner, propertyName, propertyType, new DefaultConstraintRegistry())
        if (bindable != null) {
            constrainedProperty.addMetaConstraint('bindable', bindable)
        }
        constrainedProperty
    }
}

@Entity
class BcBook {
    String title
    String isbn
    String summary
    BigDecimal price
    BcAuthor author
    String secretNote
    Date dateCreated
    Date lastUpdated
    def extra
    static String staticValue = 'static'

    static hasMany = [reviewers: BcAuthor]
    static transients = ['secretNote']

    static constraints = {
        title nullable: true
        isbn bindable: false, nullable: true
        summary bindable: true, nullable: true
        price bindable: true, nullable: true
        author bindable: true, nullable: true
        reviewers bindable: false
        secretNote bindable: false, nullable: true
        extra bindable: true, nullable: true
    }
}

@Entity
class BcAuthor {
    String name
    String internalCode

    static constraints = {
        name nullable: true
        internalCode bindable: false, nullable: true
    }
}

@Entity
class BcPublisher {
    String name
    String taxId
    BcAddress address

    static embedded = ['address']

    static constraints = {
        name nullable: true
        taxId bindable: false, nullable: true
        address bindable: true, nullable: true
    }
}

class BcAddress {
    String street
    String secretCode

    static constraints = {
        secretCode bindable: false
    }
}

@Entity
abstract class BcBaseContent {
    String code
    String notes
    String baseOnly

    static constraints = {
        code bindable: false, nullable: true
        notes bindable: true, nullable: true
        baseOnly bindable: false, nullable: true
    }
}

@Entity
class BcArticle extends BcBaseContent {
    String headline
    String slug

    static constraints = {
        headline nullable: true
        slug bindable: false, nullable: true
        code bindable: true, nullable: true
    }
}

@Entity
class BcImporter {
    String isbn
    String summary
    String title

    static constraints = {
        importFrom BcBook, include: ['isbn', 'summary']
        title nullable: true
    }
}

@Entity
class BcShared {
    String name
    String code
    String other

    static constraints = {
        name shared: 'bcShared', bindable: false
        code bindable: true
        other nullable: true
    }
}

@Entity
class BcFormatted {
    @BindingFormat('yyyy-MM-dd')
    Date published
    @BindUsing({ obj, source -> source['shout']?.toString()?.toUpperCase() })
    String shout
    String hidden

    static constraints = {
        published bindable: false, nullable: true
        shout bindable: true, nullable: true
        hidden bindable: false, nullable: true
    }
}

@Entity
class BcTenanted implements MultiTenant<BcTenanted> {
    String tenantId
    String name
    String secret

    static constraints = {
        tenantId nullable: true
        name nullable: true
        secret bindable: false, nullable: true
    }
}

@Entity
class BcDerived {
    String name
    Integer computed
    String hidden

    static mapping = {
        computed formula: 'LENGTH(NAME)'
    }

    static constraints = {
        name nullable: true
        computed bindable: false, nullable: true
        hidden bindable: false, nullable: true
    }
}

@Entity
class BcSecondary {
    String name
    String secret

    static mapping = {
        datasource 'secondary'
    }

    static constraints = {
        name nullable: true
        secret bindable: false, nullable: true
    }
}

@Entity
class BcNoConstraints {
    String name
    String other
}

class BcCommand implements Validateable {
    String name
    String secret
    String note
    BcNested nested

    static constraints = {
        secret bindable: false
        note bindable: true
        nested bindable: true, nullable: true
    }
}

class BcNested {
    String value
    String hiddenValue

    static constraints = {
        hiddenValue bindable: false
    }
}

class BcSubCommand extends BcCommand {
    String extra
    String subSecret

    static constraints = {
        subSecret bindable: false
        extra bindable: true
    }
}

class BcDirectSubCommand extends BcCommand implements Validateable {
    String extra
    String subSecret

    static constraints = {
        subSecret bindable: false
        extra bindable: true
    }
}

class BcImportingCommand implements Validateable {
    String isbn
    String summary
    String title

    static constraints = {
        importFrom BcBook
    }
}

class BcPlainPogo {
    String name
    String secret
}

class BcClosurePogo {
    String name
    String secret
    String note

    static constraints = {
        secret bindable: false
        note bindable: true
    }
}

class BcStaticMapPogo {
    String name
    String secret
    String note

    static Map constraints = [
            secret: BindableMatrixFixtures.constrained(BcStaticMapPogo, 'secret', String, false),
            note  : BindableMatrixFixtures.constrained(BcStaticMapPogo, 'note', String, true)
    ]
}

class BcInstanceMapPogo {
    String name
    String secret
    String note

    Map constraints = [
            secret: new ConstrainedDelegate(BindableMatrixFixtures.constrained(BcInstanceMapPogo, 'secret', String, false)),
            note  : new ConstrainedDelegate(BindableMatrixFixtures.constrained(BcInstanceMapPogo, 'note', String, true))
    ]
}

class BcConstraintsMapPogo {
    String name
    String secret
    String note

    Map constraintsMap = [
            secret: BindableMatrixFixtures.constrained(BcConstraintsMapPogo, 'secret', String, false),
            note  : BindableMatrixFixtures.constrained(BcConstraintsMapPogo, 'note', String, true)
    ]
}

class BcStaticGetterPogo {
    String name
    String secret
    String note

    static Map getConstraintsMap() {
        [secret: BindableMatrixFixtures.constrained(BcStaticGetterPogo, 'secret', String, false),
         note  : BindableMatrixFixtures.constrained(BcStaticGetterPogo, 'note', String, 'true')]
    }
}

class BcMapValuesPogo {
    String name
    String secret
    String note
    String other

    static Map constraints = [
            secret: [metaConstraints: [bindable: false]],
            note  : [bindable: false],
            other : new BcMetaConstraintHolder(value: false)
    ]
}

class BcMetaConstraintHolder {
    Object value

    Object getMetaConstraintValue(String name) {
        name == 'bindable' ? value : null
    }
}

class BcPropertyMissingPogo {
    String name
    String secret

    def propertyMissing(String propertyName) {
        if (propertyName == 'constraints') {
            return [secret: BindableMatrixFixtures.constrained(BcPropertyMissingPogo, 'secret', String, false)]
        }
        throw new MissingPropertyException(propertyName, BcPropertyMissingPogo)
    }
}

class BcBasePogo {
    String name
}

class BcChildPogo extends BcBasePogo {
    String secret
}
