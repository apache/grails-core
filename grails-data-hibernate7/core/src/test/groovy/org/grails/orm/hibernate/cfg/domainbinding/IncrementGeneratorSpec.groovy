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

package org.grails.orm.hibernate.cfg.domainbinding

import grails.gorm.annotation.Entity
import grails.gorm.tests.HibernateGormDatastoreSpec
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.cfg.HibernateSimpleIdentity
import org.grails.orm.hibernate.cfg.Mapping
import org.grails.orm.hibernate.cfg.PersistentEntityNamingStrategy
import org.grails.orm.hibernate.cfg.Table
import org.grails.orm.hibernate.cfg.domainbinding.generator.GrailsIncrementGenerator
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity
import org.hibernate.boot.model.relational.QualifiedTableName
import org.hibernate.boot.model.relational.SqlStringGenerationContext
import org.hibernate.generator.GeneratorCreationContext
import org.hibernate.id.IncrementGenerator
import org.hibernate.mapping.Column
import org.hibernate.mapping.Value

class IncrementGeneratorSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(
                EntityWithIncrement,
                IncrementVehicle,
                IncrementRover,
                IncrementSpaceship)
    }

    @Rollback
    void "test increment generator"() {
        when:
        def entity1 = new EntityWithIncrement(name: "test1").save(flush: true)
        def entity2 = new EntityWithIncrement(name: "test2").save(flush: true)

        then:
        entity1.id != null
        entity2.id != null
        entity2.id > entity1.id
    }

    @Rollback
    void "increment generator uses every concrete table in a table-per-concrete-class hierarchy"() {
        given:
        sessionFactory.currentSession.createNativeMutationQuery('''
            insert into increment_rover (vehicle_pk, version, name)
            values (40, 0, 'seed rover')
        ''').executeUpdate()

        when:
        IncrementSpaceship spaceship = new IncrementSpaceship(name: 'Heart of Gold').save(flush: true)

        then:
        spaceship.id == 41L
        IncrementSpaceship.get(41L).name == 'Heart of Gold'
    }

    @Rollback
    void 'an increment generator subclass can select and format its own seed table'() {
        given:
        def entity = getPersistentEntity(EntityWithIncrement)
        def root = entity.persistentClass.rootClass
        def context = Mock(GeneratorCreationContext) {
            getDatabase() >> datastore.metadata.database
            getRootClass() >> root
            getType() >> root.identifier.type
        }
        sessionFactory.currentSession.createNativeMutationQuery('''
            insert into increment_rover (vehicle_pk, version, name) values (80, 0, 'seed')
        ''').executeUpdate()

        when:
        def generator = new SeedTableIncrementGenerator(context, entity)

        then:
        generator.generate(sessionFactory.currentSession, new EntityWithIncrement()) == 81L
    }

    /**
     * Retrieve the live GrailsIncrementGenerator instance created by the datastore
     * during buildSessionFactory so we can call its protected methods directly.
     */
    private GrailsIncrementGenerator liveGenerator() {
        def persister = datastore.sessionFactory.getRuntimeMetamodels()
                .getMappingMetamodel()
                .findEntityDescriptor(EntityWithIncrement)
        persister.identifierGenerator as GrailsIncrementGenerator
    }

    void "resolveColumnName returns the bound physical identifier column"() {
        given:
        def gen = liveGenerator()
        def context = Mock(GeneratorCreationContext) {
            getValue() >> Mock(Value) {
                getColumns() >> [new Column('book_pk')]
            }
        }

        expect:
        gen.resolveColumnName(context, null) == 'book_pk'
    }

    void "resolveColumnName preserves explicit quoting from the bound identifier column"() {
        given:
        def gen = liveGenerator()
        def context = Mock(GeneratorCreationContext) {
            getValue() >> Mock(Value) {
                getColumns() >> [new Column('`select`')]
            }
        }

        expect:
        gen.resolveColumnName(context, null) == '`select`'
    }

    void "resolveColumnName falls back to the mapped identifier column"() {
        given:
        def gen = liveGenerator()
        def context = Mock(GeneratorCreationContext) {
            getValue() >> Mock(Value) {
                getColumns() >> []
            }
        }

        def mappedId = new HibernateSimpleIdentity()
        mappedId.setColumn('book_pk')

        expect:
        gen.resolveColumnName(context, mappedId) == 'book_pk'
    }

    void "resolveColumnName defaults to 'id' without a bound or mapped column"() {
        given:
        def gen = liveGenerator()
        def context = Mock(GeneratorCreationContext)

        expect:
        gen.resolveColumnName(context, null) == 'id'
    }

    void "buildParams includes catalog and schema from mapping table config"() {
        given:
        def gen = liveGenerator()
        def context = Mock(GeneratorCreationContext)

        def tableConfig = new Table()
        tableConfig.catalog = "myCatalog"
        tableConfig.schema = "mySchema"

        def mapping = new Mapping()
        mapping.table = tableConfig

        def domainClass = Mock(GrailsHibernatePersistentEntity)
        domainClass.getTableName(_ as PersistentEntityNamingStrategy) >> "my_table"
        domainClass.getHibernateMappedForm() >> mapping

        when:
        def params = gen.buildParams(context, null, domainClass, Mock(PersistentEntityNamingStrategy))

        then:
        params.getProperty('catalog') == 'myCatalog'
        params.getProperty('schema') == 'mySchema'
        params.getProperty(IncrementGenerator.TABLES) == "my_table"
    }
}

@Entity
class EntityWithIncrement {
    Long id
    String name
    static mapping = {
        id generator: 'increment'
    }
}

class SeedTableIncrementGenerator extends GrailsIncrementGenerator {

    SeedTableIncrementGenerator(GeneratorCreationContext context, GrailsHibernatePersistentEntity entity) {
        super(context, null, entity, null)
    }

    @Override
    protected Properties buildParams(GeneratorCreationContext context, HibernateSimpleIdentity mappedId,
                                     GrailsHibernatePersistentEntity entity, PersistentEntityNamingStrategy namingStrategy) {
        def params = super.buildParams(context, mappedId, entity, namingStrategy)
        params.setProperty(TABLES, 'rover')
        params.setProperty(COLUMN, 'vehicle_pk')
        params
    }

    @Override
    protected SqlStringGenerationContext buildSqlContext(GeneratorCreationContext context) {
        new SeedTableSqlContext(super.buildSqlContext(context))
    }

    private static class SeedTableSqlContext implements SqlStringGenerationContext {
        @Delegate SqlStringGenerationContext delegate

        SeedTableSqlContext(SqlStringGenerationContext delegate) {
            this.delegate = delegate
        }

        @Override
        String format(QualifiedTableName name) {
            delegate.format(new QualifiedTableName(name.catalogName, name.schemaName,
                    delegate.toIdentifier('increment_' + name.tableName.text)))
        }
    }
}

@Entity
abstract class IncrementVehicle {
    Long id
    String name

    static mapping = {
        table 'increment_vehicle'
        tablePerConcreteClass true
        id generator: 'INCREMENT', column: 'vehicle_pk'
    }
}

@Entity
class IncrementRover extends IncrementVehicle {
    static mapping = {
        table 'increment_rover'
    }
}

@Entity
class IncrementSpaceship extends IncrementVehicle {
    static mapping = {
        table 'increment_spaceship'
    }
}

