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
package org.grails.datastore.mapping.config.groovy

import org.grails.datastore.mapping.config.UniqueNulls
import org.grails.datastore.mapping.document.config.Attribute
import org.grails.datastore.mapping.document.config.Collection
import spock.lang.Specification

class DefaultMappingConfigurationBuilderSpec extends Specification {

    void "the unique constraint #unique marks the mapped property unique: #expected"() {
        // Neo4j creates a single-property database constraint from this flag, so the map form without a group has
        // to set it as `unique: true` does, and one member of a composite key must not
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        when:
        builder.evaluate {
            email index: true, unique: unique
        }
        TestAttribute email = builder.properties['email'] as TestAttribute

        then:
        email.unique == expected
        !email.uniqueWithinGroup

        and: 'the other settings of the property are bound as before'
        email.index

        where:
        unique                            || expected
        true                              || true
        [nulls: 'value']                  || true
        [nulls: 'skip', group: null]      || true
        [nulls: 'wildcard', group: []]    || true
        [group: 'region', nulls: 'value'] || false
    }

    void "mapping property in builder.properties is preserved when target.propertyConfigs has a different instance for the same key"() {
        // Exercises the changed code path in getProperties() directly. When
        // builder.properties (populated by the mapping closure via invokeMethod)
        // and target.propertyConfigs (populated by an alternate path such as
        // entity.property(name, map), or a constraint evaluator that writes
        // directly to propertyConfigs) both have an entry for the same key,
        // the builder's mapping-configured instance must win — otherwise
        // mapping-set fields like index=true and indexAttributes are silently
        // lost on the way out of getProperties().
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        and: "the mapping closure has configured 'name' with index:true"
        builder.evaluate {
            name index: true, indexAttributes: [unique: true]
        }
        TestAttribute mappingSet = builder.@properties['name'] as TestAttribute
        assert mappingSet.isIndex()
        assert mappingSet.indexAttributes == [unique: true]

        and: "an alternate path independently populates target.propertyConfigs for the same key"
        // Simulates: entity.property('name', [unique: true]) — direct Entity API,
        // or a constraint evaluator (e.g., ConstrainedPropertyBuilder) that
        // writes to propertyConfigs without entering invokeMethod.
        def constraintInstance = new TestAttribute()
        constraintInstance.unique = true
        entity.propertyConfigs['name'] = constraintInstance

        when:
        def properties = builder.getProperties()
        TestAttribute nameConfig = properties['name'] as TestAttribute

        then: "the mapping-configured instance wins (index and indexAttributes preserved)"
        nameConfig != null
        nameConfig.is(mappingSet)
        nameConfig.isIndex()
        nameConfig.indexAttributes == [unique: true]
    }

    void "target.propertyConfigs entries fill in for keys the mapping closure never touched"() {
        // The fix uses putIfAbsent semantics — propertyConfigs entries for keys
        // NOT present in builder.properties must still be carried through, so
        // that constraint-only configuration (validation rules, etc.) is not
        // dropped when the mapping closure didn't touch that property at all.
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        and: "the mapping closure touched 'name' but not 'email'"
        builder.evaluate {
            name index: true, indexAttributes: [unique: true]
        }

        and: "an alternate path populated propertyConfigs for the untouched 'email'"
        def emailFromConstraint = new TestAttribute()
        emailFromConstraint.unique = true
        entity.propertyConfigs['email'] = emailFromConstraint

        when:
        def properties = builder.getProperties()

        then: "'name' is still the mapping-configured instance"
        properties['name'] != null
        properties['name'].isIndex()

        and: "'email' is the propertyConfigs instance (not overwritten by an empty default)"
        properties['email'] != null
        properties['email'].is(emailFromConstraint)
        properties['email'].unique
    }

    void "constraints closure does not overwrite mapping properties (standard DSL flow)"() {
        // The original-bug-reproduction case: both closures go through the
        // builder's invokeMethod and reuse the same instance, so target.propertyConfigs
        // typically stays empty for this flow. Included as a regression guard
        // to ensure the standard mapping+constraints path keeps working.
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        when:
        builder.evaluate {
            name index: true, indexAttributes: [unique: true]
        }
        builder.evaluate {
            name unique: true
        }
        def properties = builder.getProperties()
        TestAttribute nameConfig = properties['name'] as TestAttribute

        then:
        nameConfig != null
        nameConfig.isIndex()
        nameConfig.indexAttributes == [unique: true]
        nameConfig.unique
    }

    void "constraints closure does not overwrite mapping properties when a '*' default is configured"() {
        // grails.gorm.default.constraints = { '*'(nullable: true) } is evaluated before the
        // domain class's own closures, so every later property entry starts from the '*'
        // default. Starting from it again on the constraints pass would discard what the
        // mapping pass configured.
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        when:
        builder.evaluate {
            '*'(nullable: true)
        }
        builder.evaluate {
            name index: true, indexAttributes: [unique: true]
        }
        builder.evaluate {
            name unique: true
        }
        TestAttribute nameConfig = builder.getProperties()['name'] as TestAttribute

        then:
        nameConfig.isIndex()
        nameConfig.indexAttributes == [unique: true]
        nameConfig.unique
        nameConfig.nullable
    }

    void "a property first configured after a '*' default starts from that default"() {
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        when:
        builder.evaluate {
            '*'(nullable: true)
        }
        builder.evaluate {
            name unique: true
        }
        TestAttribute nameConfig = builder.getProperties()['name'] as TestAttribute
        TestAttribute defaultConfig = builder.getProperties()['*'] as TestAttribute

        then:
        nameConfig.nullable
        nameConfig.unique

        and: "the default itself is not changed by the property built from it"
        !nameConfig.is(defaultConfig)
        !defaultConfig.unique
    }

    void "mapping properties survive when no constraint or propertyConfigs entry exists"() {
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        Closure mapping = {
            name index: true, indexAttributes: [unique: true]
        }

        when:
        builder.evaluate(mapping)
        def properties = builder.getProperties()
        TestAttribute nameConfig = properties['name'] as TestAttribute

        then:
        nameConfig != null
        nameConfig.isIndex()
        nameConfig.indexAttributes == [unique: true]
    }

    void "uniqueNulls with a name or a UniqueNulls selects the reading of nulls of the entity"() {
        expect:
        evaluate { uniqueNulls 'value' }.uniqueNulls == UniqueNulls.VALUE
        evaluate { uniqueNulls "${'Skip'}" }.uniqueNulls == UniqueNulls.SKIP
        evaluate { uniqueNulls UniqueNulls.DATABASE }.uniqueNulls == UniqueNulls.DATABASE
        evaluate { name index: true }.uniqueNulls == null
    }

    void "uniqueNulls that names no reading fails"() {
        when:
        evaluate { uniqueNulls 'sometimes' }

        then:
        IllegalArgumentException e = thrown()
        e.message.contains("'sometimes'")
    }

    void "uniqueNulls with a map configures a property named uniqueNulls in the mapping and in the constraints"() {
        given:
        def entity = new Collection()
        def builder = new DefaultMappingConfigurationBuilder(entity, TestAttribute)

        when: 'the mapping selects a reading and maps the property, and the constraints constrain it'
        builder.evaluate {
            uniqueNulls 'skip'
            uniqueNulls index: true
        }
        builder.evaluate {
            uniqueNulls nullable: true
        }
        TestAttribute config = builder.getProperties()['uniqueNulls'] as TestAttribute

        then:
        entity.uniqueNulls == UniqueNulls.SKIP
        config.isIndex()
        config.isNullable()
    }

    private static Collection evaluate(Closure mapping) {
        def entity = new Collection()
        new DefaultMappingConfigurationBuilder(entity, TestAttribute).evaluate(mapping)
        return entity
    }

    @groovy.transform.CompileStatic
    @groovy.transform.builder.Builder(builderStrategy = groovy.transform.builder.SimpleStrategy, prefix = '')
    static class TestAttribute extends Attribute {
        private Map indexAttributes

        Map getIndexAttributes() { indexAttributes }

        void setIndexAttributes(Map indexAttributes) {
            if (this.indexAttributes == null) {
                this.indexAttributes = indexAttributes
            } else {
                this.indexAttributes.putAll(indexAttributes)
            }
        }
    }
}
