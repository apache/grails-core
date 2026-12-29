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

package org.grails.datastore.gorm.mongo

import grails.persistence.Entity
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.springframework.dao.InvalidDataAccessResourceUsageException

/**
 * Verifies that a Map criterion value, such as the nested map Grails builds from a dotted
 * request parameter like {@code ?token.$ne=x}, cannot be used to inject MongoDB query operators
 * through the regular GORM query APIs.
 */
class MapCriterionValueSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    static final Map OPERATOR_MAP = ['$ne': 'x']

    void setupSpec() {
        manager.domainClasses.addAll([ApiToken])
    }

    void setup() {
        new ApiToken(token: 'secret', uses: 42, status: Status.ACTIVE,
                attributes: [plan: 'gold', nested: [size: 'large']],
                items: [[sku: 'A'], [sku: 'B']]).save(flush: true)
        manager.session.clear()
    }

    /**
     * On 7.0.x the TCK manager recreates every registered collection for each feature, and the
     * MongoDB test container runs with a 1024 file descriptor limit, so the query forms are checked
     * in a single feature rather than as unrolled rows. Any form that does not throw is reported by
     * its label.
     */
    void "Test every query form refuses a Map criterion value instead of matching every document"() {
        given: 'Every public query form that takes a criterion value, with a Map value'
        Map<String, Closure> queries = [
                'findWhere'               : { ApiToken.findWhere(token: OPERATOR_MAP) },
                'findAllWhere'            : { ApiToken.findAllWhere(token: OPERATOR_MAP) },
                'criteria eq'             : { ApiToken.createCriteria().get { eq('token', OPERATOR_MAP) } },
                'criteria ne'             : { ApiToken.createCriteria().list { ne('token', OPERATOR_MAP) } },
                'criteria inList'         : { ApiToken.createCriteria().list { inList('uses', [1, OPERATOR_MAP]) } },
                'criteria idEq'           : { ApiToken.createCriteria().get { idEq(OPERATOR_MAP) } },
                'where DSL on id'         : { def m = OPERATOR_MAP; ApiToken.where { id == m }.list() },
                'findById'                : { ApiToken.findById(OPERATOR_MAP) },
                'where DSL'               : { def m = OPERATOR_MAP; ApiToken.where { token == m }.list() },
                'dynamic finder Integer'  : { ApiToken.findAllByUses(['$gt': 41]) },
                'dynamic finder gt'       : { ApiToken.findAllByUsesGreaterThan(['$gt': 41]) },
                'dynamic finder ne'       : { ApiToken.findAllByUsesNotEqual(['$gt': 41]) },
                'Map property operator'   : { ApiToken.findWhere(attributes: ['$exists': true]) },
                'negated eq'              : { ApiToken.createCriteria().list { not { eq('token', OPERATOR_MAP) } } },
                'enum findWhere'          : { ApiToken.findWhere(status: OPERATOR_MAP) },
                'enum criteria eq'        : { ApiToken.createCriteria().list { eq('status', OPERATOR_MAP) } },
                'enum criteria ne'        : { ApiToken.createCriteria().list { ne('status', OPERATOR_MAP) } },
                'enum where DSL'          : { def m = OPERATOR_MAP; ApiToken.where { status == m }.list() },
                'enum dynamic finder'     : { ApiToken.findAllByStatus(OPERATOR_MAP) },
                'enum inList'             : { ApiToken.createCriteria().list { inList('status', [OPERATOR_MAP]) } },
                'enum negated eq'         : { ApiToken.createCriteria().list { not { eq('status', OPERATOR_MAP) } } },
        ]

        when: 'Each form is executed'
        List<String> notRefused = []
        queries.each { String label, Closure query ->
            try {
                query.call()
                notRefused << "$label (returned normally)".toString()
            } catch (InvalidDataAccessResourceUsageException ignored) {
                // expected
            } catch (Throwable t) {
                notRefused << "$label (threw ${t.class.simpleName})".toString()
            }
        }

        then: 'Every form is refused with InvalidDataAccessResourceUsageException'
        notRefused.empty
    }

    void "Test Map values without operator keys are sent as literal subdocument comparisons"() {
        expect: 'A dotted path into a Map property still matches'
        ApiToken.findWhere('attributes.nested': [size: 'large'])?.token == 'secret'
        ApiToken.createCriteria().get { eq('attributes.nested', [size: 'large']) } != null

        and: 'An array element match on a List property still matches'
        ApiToken.createCriteria().get { eq('items', [sku: 'A']) } != null
        ApiToken.createCriteria().get { eq('items', [sku: 'C']) } == null

        and: 'A map compared to a scalar property is a literal comparison that matches nothing'
        ApiToken.findWhere(token: [first: 'x']) == null
        ApiToken.findAllByUses([first: 1]).empty
    }

    void "Test enum values still query as before"() {
        expect:
        ApiToken.findWhere(status: Status.ACTIVE)?.token == 'secret'
        ApiToken.findWhere(status: Status.INACTIVE) == null
        ApiToken.findAllByStatusInList([Status.ACTIVE, Status.INACTIVE]).size() == 1
    }

    void "Test a dynamic finder on a String property converts a Map argument to a string"() {
        expect: "The map is stringified and does not match anything"
        ApiToken.findByToken(OPERATOR_MAP) == null
        ApiToken.findByToken('secret') != null
    }

    void "Test ordinary criterion values still match"() {
        expect:
        ApiToken.findWhere(token: 'secret')?.uses == 42
        ApiToken.findAllByUsesGreaterThan(41).size() == 1
        ApiToken.createCriteria().get { between('uses', 40, 45) } != null
        ApiToken.findWhere(attributes: [plan: 'gold', nested: [size: 'large']])?.token == 'secret'
        ApiToken.findWhere(attributes: [plan: 'gold']) == null
    }
}

@Entity
class ApiToken {
    String token
    Integer uses
    Status status
    Map attributes
    List items
}

enum Status {
    ACTIVE, INACTIVE
}
