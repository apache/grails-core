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

package org.grails.orm.hibernate.cfg.domainbinding.generator

import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.orm.hibernate.cfg.PersistentEntityNamingStrategy
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity
import org.grails.orm.hibernate.cfg.HibernateSimpleIdentity
import org.hibernate.MappingException
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.generator.GeneratorCreationContext
import org.hibernate.id.IdentifierGenerator
import spock.lang.Subject

class GrailsSequenceWrapperSpec extends HibernateGormDatastoreSpec {

    @Subject
    GrailsSequenceWrapper wrapper = new GrailsSequenceWrapper()

    def "should delegate to GrailsSequenceGeneratorEnum"() {
        given:
        def context = Mock(GeneratorCreationContext)
        def mappedId = Mock(HibernateSimpleIdentity)
        def domainClass = Mock(GrailsHibernatePersistentEntity)
        def jdbcEnvironment = Mock(JdbcEnvironment)
        def namingStrategy = Mock(PersistentEntityNamingStrategy)

        // Setup minimal mocks for assigned generator which is simple to instantiate
        context.getProperty() >> null 

        when:
        def generator = wrapper.getGenerator("assigned", context, mappedId, domainClass, jdbcEnvironment, namingStrategy)

        then:
        generator instanceof org.hibernate.generator.Assigned
    }

    def "should resolve a mixed-case built-in generator name"() {
        given:
        def context = Mock(GeneratorCreationContext)

        when:
        def generator = wrapper.getGenerator(
                "AsSiGnEd",
                context,
                Mock(HibernateSimpleIdentity),
                Mock(GrailsHibernatePersistentEntity),
                Mock(JdbcEnvironment),
                Mock(PersistentEntityNamingStrategy))

        then:
        generator instanceof org.hibernate.generator.Assigned
    }

    def "should reject a custom generator class that does not implement Generator"() {
        given:
        def context = Mock(GeneratorCreationContext) {
            getServiceRegistry() >> serviceRegistry
        }

        when:
        wrapper.getGenerator(
                String.name,
                context,
                Mock(HibernateSimpleIdentity),
                Mock(GrailsHibernatePersistentEntity),
                Mock(JdbcEnvironment),
                Mock(PersistentEntityNamingStrategy))

        then:
        MappingException e = thrown()
        e.message == "Custom id generator class [${String.name}] does not implement [org.hibernate.generator.Generator]"
    }

    def "should reject a custom generator class without a default constructor"() {
        given:
        def context = Mock(GeneratorCreationContext) {
            getServiceRegistry() >> serviceRegistry
        }

        when:
        wrapper.getGenerator(
                CustomGeneratorWithoutDefaultConstructor.name,
                context,
                Mock(HibernateSimpleIdentity),
                Mock(GrailsHibernatePersistentEntity),
                Mock(JdbcEnvironment),
                Mock(PersistentEntityNamingStrategy))

        then:
        MappingException e = thrown()
        e.message == "Custom id generator class [${CustomGeneratorWithoutDefaultConstructor.name}] has no default constructor"
    }

    def "should report a custom generator constructor failure"() {
        given:
        def context = Mock(GeneratorCreationContext) {
            getServiceRegistry() >> serviceRegistry
        }

        when:
        wrapper.getGenerator(
                FailingCustomGeneratorConstructor.name,
                context,
                Mock(HibernateSimpleIdentity),
                Mock(GrailsHibernatePersistentEntity),
                Mock(JdbcEnvironment),
                Mock(PersistentEntityNamingStrategy))

        then:
        MappingException e = thrown()
        e.message == "Could not instantiate custom id generator class [${FailingCustomGeneratorConstructor.name}]"
        e.cause instanceof java.lang.reflect.InvocationTargetException
    }
}

class CustomGeneratorWithoutDefaultConstructor implements IdentifierGenerator {
    CustomGeneratorWithoutDefaultConstructor(String ignored) {
    }

    @Override
    Object generate(SharedSessionContractImplementor session, Object entity) {
        1L
    }
}

class FailingCustomGeneratorConstructor implements IdentifierGenerator {
    FailingCustomGeneratorConstructor() {
        throw new IllegalStateException('constructor failed')
    }

    @Override
    Object generate(SharedSessionContractImplementor session, Object entity) {
        1L
    }
}
