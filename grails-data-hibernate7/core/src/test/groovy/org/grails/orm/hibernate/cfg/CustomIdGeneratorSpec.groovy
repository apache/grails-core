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
package org.grails.orm.hibernate.cfg

import java.util.Properties

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import grails.gorm.transactions.Rollback
import org.hibernate.boot.model.relational.Database
import org.hibernate.boot.model.relational.ExportableProducer
import org.hibernate.boot.model.relational.SqlStringGenerationContext
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.generator.GeneratorCreationContext
import org.hibernate.id.IdentifierGenerator
import org.hibernate.id.IdentityGenerator

class CustomIdGeneratorSpec extends HibernateGormDatastoreSpec {

    @Override
    void setupSpec() {
        manager.registerDomainClasses(CustomIdGeneratorSpecEntity, CustomIdentityGeneratorSpecEntity)
    }

    @Rollback
    void "a custom id generator class is configured and used to persist an entity"() {
        when:
        CustomIdGeneratorSpecEntity entity = new CustomIdGeneratorSpecEntity(name: 'custom').save(flush: true)

        then:
        entity.id == 17602L
        CustomIdGeneratorSpecEntity.get(entity.id).name == 'custom'
        !getPersistentEntity(CustomIdGeneratorSpecEntity).persistentClass.identifier.columns[0].identity
    }

    @Rollback
    void "a custom identity generator class creates an identity column and persists an entity"() {
        when:
        CustomIdentityGeneratorSpecEntity entity = new CustomIdentityGeneratorSpecEntity(name: 'identity').save(flush: true)

        then:
        entity.id
        CustomIdentityGeneratorSpecEntity.get(entity.id).name == 'identity'
        getPersistentEntity(CustomIdentityGeneratorSpecEntity).persistentClass.identifier.columns[0].identity
    }
}

@Entity
class CustomIdGeneratorSpecEntity implements HibernateEntity<CustomIdGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: CustomIdGeneratorSpecGenerator.name, params: [generatedId: '17602']
    }
}

class CustomIdGeneratorSpecGenerator implements IdentifierGenerator, ExportableProducer {

    private Long generatedId
    private boolean configured
    private boolean exportablesRegistered
    private boolean initialized

    @Override
    void configure(GeneratorCreationContext creationContext, Properties parameters) {
        generatedId = parameters.getProperty('generatedId') as Long
        configured = true
    }

    @Override
    void registerExportables(Database database) {
        assert configured
        exportablesRegistered = true
    }

    @Override
    void initialize(SqlStringGenerationContext context) {
        assert exportablesRegistered
        initialized = true
    }

    @Override
    Object generate(SharedSessionContractImplementor session, Object entity) {
        assert initialized
        generatedId
    }
}

@Entity
class CustomIdentityGeneratorSpecEntity implements HibernateEntity<CustomIdentityGeneratorSpecEntity> {
    Long id
    String name

    static mapping = {
        id generator: CustomIdentityGeneratorSpecGenerator.name
    }
}

class CustomIdentityGeneratorSpecGenerator extends IdentityGenerator {
}
