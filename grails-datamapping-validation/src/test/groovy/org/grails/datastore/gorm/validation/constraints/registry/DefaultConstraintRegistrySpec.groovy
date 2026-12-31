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
package org.grails.datastore.gorm.validation.constraints.registry

import org.springframework.context.support.StaticMessageSource
import spock.lang.Specification

import org.grails.datastore.gorm.validation.constraints.BlankConstraint
import org.grails.datastore.gorm.validation.constraints.factory.ConstraintFactory
import org.grails.datastore.gorm.validation.constraints.factory.DefaultConstraintFactory

class DefaultConstraintRegistrySpec extends Specification {

    def messageSource = new StaticMessageSource()
    def registry = new DefaultConstraintRegistry(messageSource)

    void "#description is counted and can be found"() {
        given:
        long count = registry.registrationCount
        int factories = registry.findConstraintFactories('blank').size()

        when:
        register(registry, new DefaultConstraintFactory(BlankConstraint, messageSource, [CharSequence]))

        then:
        registry.registrationCount == count + added
        registry.findConstraintFactories('blank').size() == factories + added
        registry.findConstraintFactories(BlankConstraint).size() == factories + added

        where:
        description                 | register                                                           || added
        'a constraint'              | { r, factory -> r.addConstraint(BlankConstraint) }                 || 1
        'a constraint for a type'   | { r, factory -> r.addConstraint(BlankConstraint, [CharSequence]) } || 1
        'a constraint factory'      | { r, factory -> r.addConstraintFactory(factory) }                  || 1
        'each of several factories' | { r, factory -> r.setConstraintFactories(factory, factory) }       || 2
    }

    void "looking up constraint factories is not counted as a registration"() {
        given:
        long count = registry.registrationCount

        when:
        List<ConstraintFactory> unknown = registry.findConstraintFactories('unknown')
        registry.findConstraintFactories('blank')

        then:
        unknown.empty
        registry.registrationCount == count
    }
}
