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

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The session of a tenant schema holds the classes of every connection that are not multi tenant, and GORM registers
 * those under the default connection only: an instance of one that is saved through a tenant is validated, and its
 * {@code unique} constraint checked, as it was before a validation followed the connection of its session.
 */
@Issue('https://github.com/apache/grails-core/issues/16934')
class SchemaTenantSharedEntityValidationSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            (Settings.SETTING_DB_CREATE)                  : 'create-drop',
            'dataSource.url'                              : "jdbc:h2:mem:stsev${System.nanoTime()};LOCK_TIMEOUT=10000",
            'grails.gorm.multiTenancy.mode'               : 'SCHEMA',
            'grails.gorm.multiTenancy.tenantResolverClass': KnownTenantsResolver.name
    ]), StsOwner, StsTarget, StsPlainOwner, StsPlainTarget, StsRoot, StsSub)

    private static StsOwner ownerWith(String target) {
        StsOwner owner = new StsOwner(name: 'owner')
        owner.addToTargets(new StsTarget(name: target))
        owner
    }

    private static StsPlainOwner plainOwnerWith(String target) {
        StsPlainOwner owner = new StsPlainOwner(name: 'owner')
        owner.addToTargets(new StsPlainTarget(name: target))
        owner
    }

    @Unroll
    void 'a tenant saves #saved'() {
        expect:
        StsPlainTarget.withNewTransaction { StsOwner.withNewTransaction { work.call() } } == result

        where:
        saved                                                              | work                                                                                                                                  || result
        'a child of every connection with a unique value'                  | { ownerWith('free').save(flush: true) != null }                                                                                       || true
        'no child of every connection with a value that is taken'          | { ownerWith('taken').save(flush: true); ownerWith('taken').save(flush: true) != null }                                                || false
        'a child of every connection that has no unique constraint'        | { plainOwnerWith('child').save(flush: true) != null }                                                                                 || true
        'a change of a managed child of every connection at the flush'     | { Long id = plainOwnerWith('child').save(flush: true).id; StsPlainOwner.get(id).targets.first().name = 'changed'; StsPlainOwner.withSession { it.flush() }; StsPlainOwner.get(id).targets.first().name } || 'changed'
        'a multi tenant subclass of a root of every connection'            | { new StsSub(name: 'free').save(flush: true) != null }                                                                                || true
        'no multi tenant subclass with a value of the root that is taken'  | { new StsSub(name: 'taken').save(flush: true); new StsSub(name: 'taken').save(flush: true) != null }                                  || false
    }
}

@Entity
class StsOwner implements MultiTenant<StsOwner> {

    String name
    static hasMany = [targets: StsTarget]
}

@Entity
class StsTarget {

    String name
    static belongsTo = [owner: StsOwner]

    static constraints = {
        name unique: true
        owner nullable: true
    }

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class StsPlainOwner implements MultiTenant<StsPlainOwner> {

    String name
    static hasMany = [targets: StsPlainTarget]
}

@Entity
class StsPlainTarget {

    String name
    static belongsTo = [owner: StsPlainOwner]

    static constraints = {
        owner nullable: true
    }

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class StsRoot {

    String name

    static constraints = {
        name unique: true
    }

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class StsSub extends StsRoot implements MultiTenant<StsSub> {
}
